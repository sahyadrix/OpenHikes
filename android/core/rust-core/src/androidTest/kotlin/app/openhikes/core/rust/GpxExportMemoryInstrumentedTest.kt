package app.openhikes.core.rust

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportSizeBound
import app.openhikes.core.gpx.GpxExportSource
import app.openhikes.core.gpx.GpxExportTrack
import app.openhikes.core.gpx.GpxExporter
import app.openhikes.core.gpx.GpxImportLimits
import app.openhikes.core.gpx.GpxSerializer
import app.openhikes.core.gpx.GpxSink
import app.openhikes.core.gpx.ImportedPhotograph
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * What the real export chain costs in memory on a device: the Rust writer builds one in-memory String,
 * UniFFI copies it to a Kotlin String, and Kotlin copies that to the UTF-8 bytes. Nothing streams.
 *
 * Peaks are sampled every few milliseconds from the Java heap and from the native heap
 * ([Debug.getNativeHeapAllocatedSize], which includes Rust's allocations), so they are a close lower
 * bound of the true peak, not an exact figure. They are logged under `GpxExportMemory`; the assertions
 * are only the invariants the app depends on: complete output, an explicit refusal when too large, and
 * nothing written for a refused export.
 */
@RunWith(AndroidJUnit4::class)
class GpxExportMemoryInstrumentedTest {

    private fun track(points: Int) = GpxExportTrack(
        hikeId = "memory", name = "Memory walk", description = null, author = null, keywords = null,
        dateMs = 1_700_000_000_000L,
        route = List(points) {
            RouteCoordinate(
                latitude = 47.0 + it * 1e-6,
                longitude = 11.0 + it * 1e-6,
                altitudeMeters = 500.0 + (it % 700) * 0.37,
                timestampSeconds = 1_700_000_000.0 + it,
            )
        },
    )

    private class Peaks(val javaBytes: Long, val nativeBytes: Long, val millis: Long)

    private fun <T> measured(label: String, block: () -> T): Pair<T, Peaks> {
        System.gc()
        val javaBase = usedJava()
        val nativeBase = Debug.getNativeHeapAllocatedSize()
        val javaPeak = AtomicLong(0)
        val nativePeak = AtomicLong(0)
        val running = AtomicBoolean(true)
        val sampler = thread(isDaemon = true) {
            while (running.get()) {
                javaPeak.set(maxOf(javaPeak.get(), usedJava() - javaBase))
                nativePeak.set(maxOf(nativePeak.get(), Debug.getNativeHeapAllocatedSize() - nativeBase))
                Thread.sleep(2)
            }
        }
        val start = System.nanoTime()
        val result = try {
            block()
        } finally {
            running.set(false)
            sampler.join()
        }
        val peaks = Peaks(javaPeak.get(), nativePeak.get(), (System.nanoTime() - start) / 1_000_000)
        Log.i(TAG, "$label java_peak_mib=${peaks.javaBytes / MIB} native_peak_mib=${peaks.nativeBytes / MIB} ms=${peaks.millis}")
        return result to peaks
    }

    private fun usedJava() = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    @Test
    fun aTrackUnderTheFileLimitIsWrittenWholeAndItsMemoryIsMeasured() {
        val (bytes, peaks) = measured("100000 points") { RustGpxExporter().serialize(track(100_000)) }

        Log.i(TAG, "100000 points output_mib=${bytes.size / MIB}.${bytes.size % MIB * 10 / MIB}")
        assertThat(bytes.size).isLessThan(GpxImportLimits.MAX_FILE_SIZE_BYTES)
        assertThat(String(bytes, 0, 5, Charsets.UTF_8)).isEqualTo("<?xml")
        assertThat(String(bytes, bytes.size - 7, 7, Charsets.UTF_8)).isEqualTo("</gpx>\n")
        // The chain cannot cost less than the document itself.
        assertThat(peaks.javaBytes + peaks.nativeBytes).isGreaterThan(bytes.size.toLong())
    }

    /** Counts how often the real writer was reached, so an early refusal is observable. */
    private class CountingSerializer : GpxSerializer {
        var calls = 0
        override fun serialize(track: GpxExportTrack): ByteArray {
            calls++
            return RustGpxExporter().serialize(track)
        }
    }

    private class Run(val failure: GpxExportFailure?, val earlyRefusal: Boolean, val bytesWritten: Long, val peaks: Peaks)

    /** One export of an already-built [track] through the real pipeline; the track itself is not part of the measurement. */
    private fun exported(label: String, track: GpxExportTrack): Run {
        val written = AtomicLong(0)
        val sink = GpxSink { _, bytes -> written.addAndGet(bytes.size.toLong()) }
        val serializer = CountingSerializer()
        val source = object : GpxExportSource {
            override suspend fun load(hikeId: String) = track
        }
        val (failure, peaks) = measured(label) {
            try {
                runBlocking { GpxExporter(source, serializer).export("memory", sink) }
                null
            } catch (e: GpxExportException) {
                e.failure
            }
        }
        val early = failure == GpxExportFailure.TOO_LARGE && serializer.calls == 0
        Log.i(TAG, "$label failure=$failure early_refusal=$early written_bytes=${written.get()}")
        return Run(failure, early, written.get(), peaks)
    }

    @Test
    fun theLargestLegalTrackWithElevationAndTimeIsRefusedBeforeSerializationAndNothingIsWritten() {
        val run = exported("500000 points ele+time", track(GpxImportLimits.MAX_POINT_COUNT))

        assertThat(run.failure).isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(run.earlyRefusal).isTrue()
        assertThat(run.bytesWritten).isEqualTo(0L)
    }

    @Test
    fun aTrackBetweenTheRealLimitAndTheProvableMinimumIsStillRefusedAfterSerializationNeverTruncated() {
        // ~135 bytes per point: the real document passes 32 MiB near 249,000 points, but the provable
        // minimum (131 bytes per point) only does near 256,000, so this size is refused by the exact check.
        val run = exported("250000 points ele+time", track(250_000))

        assertThat(run.failure).isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(run.bytesWritten).isEqualTo(0L)
    }

    @Test
    fun aTrackWithElevationAndTimeUnderTheLimitIsExportedWhole() {
        val run = exported("100000 points ele+time", track(100_000))

        assertThat(run.failure).isNull()
        assertThat(run.earlyRefusal).isFalse()
        assertThat(run.bytesWritten).isGreaterThan(0L)
    }

    @Test
    fun theMaximumPointCountWithoutElevationOrTimeIsNotRefusedEarlyAndIsExportedWhole() {
        // 500,000 bare points: smallest possible document ~23.5 MB, real ~24.5 MB: valid, so it must pass.
        val bare = GpxExportTrack(
            hikeId = "memory", name = "Memory walk", description = null, author = null, keywords = null,
            dateMs = 1_700_000_000_000L,
            route = List(GpxImportLimits.MAX_POINT_COUNT) { RouteCoordinate(47.0 + it * 1e-6, 11.0 + it * 1e-6) },
        )
        val run = exported("500000 points bare", bare)

        assertThat(run.failure).isNull()
        assertThat(run.bytesWritten).isLessThan(GpxImportLimits.MAX_FILE_SIZE_BYTES.toLong() + 1)
        assertThat(run.bytesWritten).isGreaterThan(GpxExportSizeBound.minimumBytes(bare) - 1)
    }

    @Test
    fun theProvableMinimumNeverExceedsTheRealDocumentForAnyKindOfContent() {
        val text = "Gipfel & <Hütte> \"a\" 'b' 日本語 \uD83E\uDD7E \u0001 \uFFFE"
        val base = track(50).copy(name = text, description = text, author = text, keywords = text)
        val tracks = listOf(
            "plain" to base,
            "no metadata" to base.copy(description = null, author = null, keywords = null),
            "bare points" to base.copy(route = List(40) { RouteCoordinate(0.0, 0.0) }),
            "pauses" to base.copy(route = List(40) { RouteCoordinate(47.0, 11.0, 500.0, 1_700_000_000.0 + it, isPauseBoundary = it % 7 == 0) }),
            "non-finite elevation" to base.copy(route = List(10) { RouteCoordinate(47.0, 11.0, Double.NaN, null) }),
            "extremes" to base.copy(route = List(10) { RouteCoordinate(-90.0, -180.0, -1.0e9, 1.0e9) }),
            "places and photographs" to base.copy(
                places = listOf(
                    ImportedPlace(47.0, 11.0, "", null, ""),
                    ImportedPlace(47.0, 11.0, "Hütte", "Shelter", text, "node", 1L),
                    ImportedPlace(47.0, 11.0, "Quelle", "Water", "", "way", 1_234_567_890_123L),
                ),
                photographs = listOf(ImportedPhotograph(47.0, 11.0, 1_700_000_000.0), ImportedPhotograph(-47.5, -11.5, 5.0)),
            ),
        )
        for ((label, candidate) in tracks) {
            val real = RustGpxExporter().serialize(candidate).size.toLong()
            val bound = GpxExportSizeBound.minimumBytes(candidate)
            Log.i(TAG, "bound $label minimum=$bound real=$real")
            assertThat(bound).isAtMost(real)
        }
    }

    @Test
    fun memoryAndTimeOfThePreviousLateRefusalAreMeasuredForComparison() {
        // The path before the pre-check: serialize straight away, then refuse on the size of the bytes.
        for (points in listOf(250_000, GpxImportLimits.MAX_POINT_COUNT)) {
            val built = track(points)
            val (bytes, peaks) = measured("$points points WITHOUT pre-check (serialize then size check)") {
                // GpxExporter maps an OutOfMemoryError while serializing to TOO_LARGE; -1 stands for that here.
                try {
                    RustGpxExporter().serialize(built).size
                } catch (e: OutOfMemoryError) {
                    -1
                }
            }
            Log.i(TAG, "$points points WITHOUT pre-check output_bytes=$bytes (-1 = OutOfMemoryError) java_peak_mib=${peaks.javaBytes / MIB} native_peak_mib=${peaks.nativeBytes / MIB}")
            assertThat(bytes == -1 || bytes > GpxImportLimits.MAX_FILE_SIZE_BYTES).isTrue()
        }
    }

    private companion object {
        const val TAG = "GpxExportMemory"
        const val MIB = 1024L * 1024L
    }
}
