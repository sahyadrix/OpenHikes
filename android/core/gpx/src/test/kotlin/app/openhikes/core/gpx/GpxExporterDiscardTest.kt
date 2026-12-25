package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The exporter tells the sink when the export ended before the destination was written to, so a
 * picker-created empty document can be removed. After the write has started the sink owns cleanup.
 */
class GpxExporterDiscardTest {

    private class CountingSink(private val onDiscard: () -> Unit = {}) : GpxSink {
        var writes = 0
            private set
        var discards = 0
            private set

        override suspend fun write(fileName: String, bytes: ByteArray) {
            writes++
        }

        override suspend fun discard() {
            discards++
            onDiscard()
        }
    }

    private fun exporter(source: GpxExportSource = FakeExportSource(), serializer: GpxSerializer = FakeSerializer()) =
        GpxExporter(source, serializer, zone = { ZoneOffset.UTC })

    private fun failureOf(block: suspend () -> Unit): GpxExportFailure =
        assertThrows(GpxExportException::class.java) { runBlocking { block() } }.failure

    @Test
    fun aSuccessfulExportNeverDiscards() = runBlocking<Unit> {
        val sink = CountingSink()
        exporter().export("h1", sink)
        assertThat(sink.writes).isEqualTo(1)
        assertThat(sink.discards).isEqualTo(0)
    }

    @Test
    fun aHikeThatFailsValidationDiscardsTheDestinationAndWritesNothing() {
        val sink = CountingSink()
        val failure = failureOf { exporter(FakeExportSource { exportTrack(points = 1) }).export("h1", sink) }

        assertThat(failure).isEqualTo(GpxExportFailure.TOO_SHORT)
        assertThat(sink.writes).isEqualTo(0)
        assertThat(sink.discards).isEqualTo(1)
    }

    @Test
    fun aMissingHikeDiscardsTheDestination() {
        val sink = CountingSink()
        val failure = failureOf {
            exporter(FakeExportSource { throw GpxExportException(GpxExportFailure.NOT_FOUND) }).export("gone", sink)
        }

        assertThat(failure).isEqualTo(GpxExportFailure.NOT_FOUND)
        assertThat(sink.discards).isEqualTo(1)
    }

    @Test
    fun aSerializerFailureDiscardsTheDestination() {
        val sink = CountingSink()
        val failure = failureOf {
            exporter(serializer = FakeSerializer { throw GpxExportException(GpxExportFailure.ENGINE_UNAVAILABLE) }).export("h1", sink)
        }

        assertThat(failure).isEqualTo(GpxExportFailure.ENGINE_UNAVAILABLE)
        assertThat(sink.discards).isEqualTo(1)
    }

    @Test
    fun aWriteFailureIsLeftToTheSinkAndNeverDiscardsAgain() {
        val sink = object : GpxSink {
            var discards = 0

            override suspend fun write(fileName: String, bytes: ByteArray) = throw IOException("full")

            override suspend fun discard() {
                discards++
            }
        }

        val failure = failureOf { exporter().export("h1", sink) }

        assertThat(failure).isEqualTo(GpxExportFailure.WRITE_FAILED)
        assertThat(sink.discards).isEqualTo(0)
    }

    @Test
    fun cancellingBeforeTheWriteDiscardsTheDestinationOnce() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        val sink = CountingSink()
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
        assertThat(sink.writes).isEqualTo(0)
        // Cleanup ran although the coroutine was already cancelled.
        assertThat(sink.discards).isEqualTo(1)
    }

    @Test
    fun aSinkThatFailsToDiscardNeverHidesTheExportsOwnFailure() {
        val sink = CountingSink(onDiscard = { throw IllegalStateException("provider exploded") })

        val failure = failureOf { exporter(FakeExportSource { exportTrack(route = emptyList()) }).export("h1", sink) }

        assertThat(failure).isEqualTo(GpxExportFailure.NO_POINTS)
        assertThat(sink.discards).isEqualTo(1)
    }
}
