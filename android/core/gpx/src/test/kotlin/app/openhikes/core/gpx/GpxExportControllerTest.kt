package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset

class GpxExportControllerTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private fun controller(
        source: GpxExportSource = FakeExportSource(),
        serializer: GpxSerializer = FakeSerializer(),
    ) = GpxExportController(GpxExporter(source, serializer, zone = { ZoneOffset.UTC }), scope)

    private suspend fun GpxExportController.await(predicate: (GpxExportState) -> Boolean): GpxExportState =
        withTimeout(10_000) { state.first(predicate) }

    @Test
    fun startsIdle() {
        assertThat(controller().state.value).isEqualTo(GpxExportState.Idle)
    }

    @Test
    fun aSuccessfulExportEndsCompletedWithTheResultAndWritesOnce() = runBlocking<Unit> {
        val sink = RecordingSink()
        val controller = controller()

        assertThat(controller.start("h1", sink)).isTrue()
        val done = controller.await { it is GpxExportState.Completed } as GpxExportState.Completed

        assertThat(done.result.fileName).isEqualTo("Thumsee Loop-2024-06-12.gpx")
        assertThat(done.result.pointCount).isEqualTo(3)
        assertThat(sink.calls).isEqualTo(1)
    }

    @Test
    fun aFailureEndsFailedWithTheTypedReasonAndNothingIsWritten() = runBlocking<Unit> {
        val sink = RecordingSink()
        val controller = controller(source = FakeExportSource { exportTrack(points = 1) })

        controller.start("h1", sink)
        val failed = controller.await { it is GpxExportState.Failed } as GpxExportState.Failed

        assertThat(failed.failure).isEqualTo(GpxExportFailure.TOO_SHORT)
        assertThat(sink.calls).isEqualTo(0)
    }

    @Test
    fun aSinkFailureEndsFailedWriteFailed() = runBlocking<Unit> {
        val controller = controller()
        controller.start("h1", RecordingSink { _, _ -> throw IOException("full") })
        val failed = controller.await { it is GpxExportState.Failed } as GpxExportState.Failed
        assertThat(failed.failure).isEqualTo(GpxExportFailure.WRITE_FAILED)
    }

    @Test
    fun anUnexpectedSerializerExceptionStillEndsFailedNotStuckRunning() = runBlocking<Unit> {
        val controller = controller(serializer = FakeSerializer { throw IllegalStateException("boom") })
        controller.start("h1", RecordingSink())
        val failed = controller.await { it is GpxExportState.Failed } as GpxExportState.Failed
        assertThat(failed.failure).isEqualTo(GpxExportFailure.SERIALIZATION_FAILED)
    }

    @Test
    fun aSecondExportWhileOneRunsIsRefused() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val sink = RecordingSink { _, _ -> release.await() }
        val controller = controller()

        assertThat(controller.start("h1", sink)).isTrue()
        controller.await { it == GpxExportState.Writing }
        assertThat(controller.start("h2", RecordingSink())).isFalse()

        release.complete(Unit)
        controller.await { it is GpxExportState.Completed }
        assertThat(sink.calls).isEqualTo(1)
    }

    @Test
    fun cancellingWhileWritingEndsCancelledAndTheSinkSawTheCancellation() = runBlocking<Unit> {
        val inWrite = CompletableDeferred<Unit>()
        val cleanedUp = CompletableDeferred<Unit>()
        val sink = RecordingSink { _, _ ->
            inWrite.complete(Unit)
            try {
                CompletableDeferred<Unit>().await()
            } finally {
                cleanedUp.complete(Unit)
            }
        }
        val controller = controller()

        controller.start("h1", sink)
        withTimeout(10_000) { inWrite.await() }
        assertThat(controller.cancel()).isTrue()

        assertThat(controller.await { it == GpxExportState.Cancelled }).isEqualTo(GpxExportState.Cancelled)
        withTimeout(10_000) { cleanedUp.await() }
        assertThat(sink.written).isEmpty()
    }

    @Test
    fun cancelOnAnIdleControllerDoesNothing() {
        val controller = controller()
        assertThat(controller.cancel()).isFalse()
        assertThat(controller.state.value).isEqualTo(GpxExportState.Idle)
    }

    @Test
    fun aDismissedResultReturnsToIdleAndAnotherExportMayStart() = runBlocking<Unit> {
        val sink = RecordingSink()
        val controller = controller()
        controller.start("h1", sink)
        controller.await { it is GpxExportState.Completed }

        controller.acknowledge()
        assertThat(controller.state.value).isEqualTo(GpxExportState.Idle)

        assertThat(controller.start("h1", sink)).isTrue()
        controller.await { it is GpxExportState.Completed }
        assertThat(sink.calls).isEqualTo(2)
    }

    @Test
    fun aFailedStateIsDismissable() = runBlocking<Unit> {
        val controller = controller(source = FakeExportSource { exportTrack(points = 0) })
        controller.start("h1", RecordingSink())
        controller.await { it is GpxExportState.Failed }
        controller.acknowledge()
        assertThat(controller.state.value).isEqualTo(GpxExportState.Idle)
    }

    @Test
    fun acknowledgeDoesNotTouchARunningExport() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val controller = controller()
        controller.start("h1", RecordingSink { _, _ -> release.await() })
        controller.await { it == GpxExportState.Writing }

        controller.acknowledge()
        assertThat(controller.state.value).isEqualTo(GpxExportState.Writing)
        release.complete(Unit)
        controller.await { it is GpxExportState.Completed }
    }

    @Test
    fun noStateHoldsTheFileBytes() = runBlocking<Unit> {
        val header = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"OpenHikes\">\n"
        val big = (header + "x".repeat(100_000) + "</gpx>\n").toByteArray()
        val controller = controller(serializer = FakeSerializer { big })
        controller.start("h1", RecordingSink())
        val done = controller.await { it is GpxExportState.Completed } as GpxExportState.Completed
        assertThat(done.result.byteCount).isEqualTo(big.size)
        assertThat(done.toString().length).isLessThan(500)
    }
}
