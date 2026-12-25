package app.openhikes.core.rust

import app.openhikes.core.gpx.DocumentGpxSink
import app.openhikes.core.gpx.GpxDocument
import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportSource
import app.openhikes.core.gpx.GpxExportTrack
import app.openhikes.core.gpx.GpxExporter
import app.openhikes.core.gpx.GpxParseContext
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * The export domain end to end on the host JVM: the real Rust writer ([RustGpxExporter]), the
 * chunked [DocumentGpxSink] into an in-memory document, and the real Rust parser to read the bytes
 * back. Needs the host build of `openhikes-ffi` (`native/target/debug`); without it the tests are
 * skipped, not passed.
 */
class RustGpxExportThroughDocumentSinkTest {

    @Before
    fun requireHostLibrary() {
        assumeTrue("host openhikes_ffi library not built; see RustGpxExporterTest", HostLibrary.available)
    }

    private class MemoryDocument(var size: Long? = 0L, private val failAfterBytes: Int? = null) : GpxDocument {
        val buffer = ByteArrayOutputStream()
        var deleted = false
        var opened = false

        override fun sizeBytes() = if (deleted) null else size

        override fun openForWrite(): OutputStream {
            opened = true
            buffer.reset()
            return object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (failAfterBytes != null && buffer.size() + len > failAfterBytes) throw IOException("provider failed")
                    buffer.write(b, off, len)
                }
            }
        }

        override fun delete(): Boolean {
            deleted = true
            return true
        }
    }

    private fun route(count: Int, paused: Set<Int> = emptySet()) = List(count) {
        RouteCoordinate(
            latitude = 47.7 + it * 1e-4,
            longitude = 12.8 + it * 1e-4,
            altitudeMeters = 800.0 + it,
            timestampSeconds = 1_718_181_000.0 + it * 5,
            isPauseBoundary = it in paused,
        )
    }

    private fun exporter(track: GpxExportTrack) = GpxExporter(
        source = object : GpxExportSource {
            override suspend fun load(hikeId: String) = track
        },
        serializer = RustGpxExporter(),
    )

    private fun track(count: Int, paused: Set<Int> = emptySet(), places: List<ImportedPlace> = emptyList()) =
        GpxExportTrack("h", "Loop", "desc", "me", "a, b", 1_718_181_000_000L, route(count, paused), emptyList(), places)

    private fun parse(bytes: ByteArray) =
        RustGpxParser().parse(bytes, GpxParseContext(1_900_000_000.0, 0)).tracks.single()

    @Test
    fun aLargeTrackIsWrittenInSmallChunksAndReadsBackIdentically() = runBlocking<Unit> {
        val original = track(4_000, paused = setOf(1_000))
        val document = MemoryDocument()

        val result = exporter(original).export("h", DocumentGpxSink(document, chunkBytes = 1_000))

        assertThat(document.buffer.size()).isEqualTo(result.byteCount)
        assertThat(result.byteCount).isGreaterThan(100_000)
        val back = parse(document.buffer.toByteArray())
        assertThat(back.route).hasSize(4_000)
        assertThat(back.route.map { it.isPauseBoundary }.indexOf(true)).isEqualTo(1_000)
        assertThat(back.route.first().latitude).isEqualTo(original.route.first().latitude)
        assertThat(back.route.last().altitudeMeters).isEqualTo(original.route.last().altitudeMeters)
    }

    @Test
    fun osmProvenanceSurvivesTheWholeChain() = runBlocking<Unit> {
        val document = MemoryDocument()
        val place = ImportedPlace(47.7001, 12.8001, "Hut", "Summit", "note", "way", 77L)

        exporter(track(5, places = listOf(place))).export("h", DocumentGpxSink(document))

        val back = parse(document.buffer.toByteArray()).places.single()
        assertThat(back.osmElementType).isEqualTo("way")
        assertThat(back.osmElementId).isEqualTo(77L)
    }

    @Test
    fun aProviderFailureHalfWayIsAWriteFailureAndTheEmptyDestinationIsRemoved() = runBlocking<Unit> {
        val document = MemoryDocument(failAfterBytes = 5_000)

        val error = assertThrows(GpxExportException::class.java) {
            runBlocking { exporter(track(2_000)).export("h", DocumentGpxSink(document, chunkBytes = 1_000)) }
        }

        assertThat(error.failure).isEqualTo(GpxExportFailure.WRITE_FAILED)
        assertThat(document.deleted).isTrue()
    }

    @Test
    fun aFailureHalfWayNeverDeletesADestinationThatAlreadyHadContent() = runBlocking<Unit> {
        val document = MemoryDocument(size = 12L, failAfterBytes = 5_000)

        assertThrows(GpxExportException::class.java) {
            runBlocking { exporter(track(2_000)).export("h", DocumentGpxSink(document, chunkBytes = 1_000)) }
        }

        assertThat(document.deleted).isFalse()
    }

    @Test
    fun aTrackTheWriterRefusesLeavesNothingBehindAndWritesNothing() = runBlocking<Unit> {
        val document = MemoryDocument()
        val bad = track(5, places = listOf(ImportedPlace(47.7, 12.8, "P", null, "", "poi", 5L)))

        val error = assertThrows(GpxExportException::class.java) {
            runBlocking { exporter(bad).export("h", DocumentGpxSink(document)) }
        }

        assertThat(error.failure).isEqualTo(GpxExportFailure.INVALID_DATA)
        assertThat(document.opened).isFalse()
        assertThat(document.deleted).isTrue()
    }
}

/** Points JNA at the host build of `openhikes-ffi`, if there is one, before any binding is touched. */
private object HostLibrary {
    val available: Boolean = run {
        val dir = File(System.getProperty("user.dir"), "native/target/debug")
        val library = listOf("openhikes_ffi.dll", "libopenhikes_ffi.so", "libopenhikes_ffi.dylib")
            .map { File(dir, it) }.firstOrNull { it.isFile }
        if (library != null) System.setProperty("jna.library.path", dir.absolutePath)
        library != null
    }
}
