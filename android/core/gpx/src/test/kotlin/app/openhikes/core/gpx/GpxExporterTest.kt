package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class GpxExporterTest {

    private fun exporter(source: GpxExportSource = FakeExportSource(), serializer: GpxSerializer = FakeSerializer()) =
        GpxExporter(source, serializer, zone = { ZoneOffset.UTC })

    private fun failureOf(block: suspend () -> Unit): GpxExportFailure =
        assertThrows(GpxExportException::class.java) { runBlocking { block() } }.failure

    @Test
    fun aHikeIsLoadedSerializedAndWrittenOnceUnderItsDatedName() = runBlocking<Unit> {
        val source = FakeExportSource { exportTrack(places = places(2), photographs = listOf(ImportedPhotograph(47.0, 11.0, 5.0))) }
        val serializer = FakeSerializer()
        val sink = RecordingSink()

        val result = exporter(source, serializer).export("h1", sink)

        assertThat(source.calls).isEqualTo(1)
        assertThat(serializer.calls).isEqualTo(1)
        assertThat(sink.written).hasSize(1)
        assertThat(sink.written.single().first).isEqualTo("Thumsee Loop-2024-06-12.gpx")
        assertThat(sink.written.single().second).isEqualTo(VALID_DOCUMENT)
        assertThat(result).isEqualTo(
            GpxExportResult("Thumsee Loop-2024-06-12.gpx", "Thumsee Loop", VALID_DOCUMENT.size, 3, 2, 1),
        )
    }

    @Test
    fun theSerializerReceivesTheHikeAsLoadedWithNothingAddedOrDropped() = runBlocking<Unit> {
        val loaded = exportTrack(
            route = listOf(point(47.0, 11.0), point(47.1, 11.0, ele = 12.5, time = 99.0, pause = true)),
            places = listOf(ImportedPlace(47.0, 11.0, "Hut", "Shelter", "n", "way", 42L)),
        )
        val serializer = FakeSerializer()

        exporter(FakeExportSource { loaded }, serializer).export("h1", RecordingSink())

        assertThat(serializer.last).isSameInstanceAs(loaded)
    }

    @Test
    fun stagesAreReportedInOrder() = runBlocking<Unit> {
        val stages = mutableListOf<GpxExportStage>()
        exporter().export("h1", RecordingSink()) { stages += it }
        assertThat(stages).containsExactly(
            GpxExportStage.LOADING, GpxExportStage.VALIDATING, GpxExportStage.SERIALIZING, GpxExportStage.WRITING,
        ).inOrder()
    }

    @Test
    fun anInvalidHikeIsRefusedBeforeAnythingIsSerializedOrWritten() {
        val serializer = FakeSerializer()
        val sink = RecordingSink()
        val cases = mapOf(
            exportTrack(route = emptyList()) to GpxExportFailure.NO_POINTS,
            exportTrack(points = 1) to GpxExportFailure.TOO_SHORT,
            exportTrack(route = listOf(point(99.0, 0.0), point(1.0, 1.0))) to GpxExportFailure.INVALID_DATA,
        )
        for ((track, expected) in cases) {
            assertThat(failureOf { exporter(FakeExportSource { track }, serializer).export("h1", sink) }).isEqualTo(expected)
        }
        assertThat(serializer.calls).isEqualTo(0)
        assertThat(sink.calls).isEqualTo(0)
    }

    @Test
    fun aSourceFailureIsTypedAndNothingIsWritten() {
        val sink = RecordingSink()
        assertThat(failureOf { exporter(FakeExportSource { throw GpxExportException(GpxExportFailure.NOT_FOUND) }).export("x", sink) })
            .isEqualTo(GpxExportFailure.NOT_FOUND)
        assertThat(failureOf { exporter(FakeExportSource { throw IllegalStateException("db") }).export("x", sink) })
            .isEqualTo(GpxExportFailure.READ_FAILED)
        assertThat(sink.calls).isEqualTo(0)
    }

    @Test
    fun serializerFailuresKeepTheirTypeAndAnythingElseIsSerializationFailed() {
        fun run(error: Throwable): GpxExportFailure = failureOf {
            exporter(serializer = FakeSerializer { throw error }).export("h1", RecordingSink())
        }
        assertThat(run(GpxExportException(GpxExportFailure.ENGINE_UNAVAILABLE))).isEqualTo(GpxExportFailure.ENGINE_UNAVAILABLE)
        assertThat(run(GpxExportException(GpxExportFailure.INVALID_DATA))).isEqualTo(GpxExportFailure.INVALID_DATA)
        assertThat(run(RuntimeException("x"))).isEqualTo(GpxExportFailure.SERIALIZATION_FAILED)
        assertThat(run(OutOfMemoryError())).isEqualTo(GpxExportFailure.TOO_LARGE)
    }

    @Test
    fun theTypedFailureCarriesItsCauseButNeverTheDataInItsMessage() {
        val cause = IllegalStateException("47.123456,11.654321")
        val error = assertThrows(GpxExportException::class.java) {
            runBlocking { exporter(FakeExportSource { throw cause }).export("h1", RecordingSink()) }
        }
        assertThat(error.cause).isSameInstanceAs(cause)
        assertThat(error.message).isEqualTo("READ_FAILED")
    }

    @Test
    fun outputThatIsEmptyCutOffOrNotGpxIsNeverWritten() {
        val sink = RecordingSink()
        val bad = listOf(
            ByteArray(0),
            VALID_DOCUMENT.copyOf(VALID_DOCUMENT.size - 3),
            "<gpx/>".toByteArray(),
            "not xml at all".toByteArray(),
        )
        for (output in bad) {
            assertThat(failureOf { exporter(serializer = FakeSerializer { output }).export("h1", sink) })
                .isEqualTo(GpxExportFailure.SERIALIZATION_FAILED)
        }
        assertThat(sink.calls).isEqualTo(0)
    }

    @Test
    fun outputBiggerThanTheImporterAcceptsIsTooLargeAndNotWritten() {
        val sink = RecordingSink()
        val huge = ByteArray(GpxImportLimits.MAX_FILE_SIZE_BYTES + 1)
        assertThat(failureOf { exporter(serializer = FakeSerializer { huge }).export("h1", sink) })
            .isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(sink.calls).isEqualTo(0)
    }

    @Test
    fun sinkFailuresAreTyped() {
        fun run(error: Throwable): GpxExportFailure = failureOf {
            exporter().export("h1", RecordingSink { _, _ -> throw error })
        }
        assertThat(run(IOException("full"))).isEqualTo(GpxExportFailure.WRITE_FAILED)
        assertThat(run(SecurityException("revoked"))).isEqualTo(GpxExportFailure.ACCESS_DENIED)
        assertThat(run(IllegalArgumentException("provider"))).isEqualTo(GpxExportFailure.WRITE_FAILED)
        assertThat(run(GpxExportException(GpxExportFailure.ACCESS_DENIED))).isEqualTo(GpxExportFailure.ACCESS_DENIED)
    }

    @Test
    fun cancellationDuringTheWriteReachesTheSinkAndPropagatesAsCancellation() = runBlocking<Unit> {
        val inWrite = CompletableDeferred<Unit>()
        var sinkSawCancellation = false
        val sink = RecordingSink { _, _ ->
            inWrite.complete(Unit)
            try {
                CompletableDeferred<Unit>().await()
            } catch (e: CancellationException) {
                sinkSawCancellation = true
                throw e
            }
        }

        val job = async(start = CoroutineStart.DEFAULT) { exporter().export("h1", sink) }
        withTimeout(10_000) { inWrite.await() }
        job.cancelAndJoin()

        assertThat(job.isCancelled).isTrue()
        assertThat(sinkSawCancellation).isTrue()
        assertThat(sink.written).isEmpty()
    }

    @Test
    fun cancellationDuringSerializationStopsBeforeTheDestinationIsTouched() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val sink = RecordingSink()
        val serializer = FakeSerializer {
            entered.complete(Unit)
            gate.await(10, TimeUnit.SECONDS)
            VALID_DOCUMENT
        }

        val job = async { exporter(serializer = serializer).export("h1", sink) }
        withTimeout(10_000) { entered.await() }
        job.cancel()
        gate.countDown()
        job.join()

        assertThat(job.isCancelled).isTrue()
        assertThat(sink.calls).isEqualTo(0)
    }
}
