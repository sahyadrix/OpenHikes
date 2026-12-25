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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GpxImportControllerTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private fun controller(parser: GpxParser, store: GpxImportStore) =
        GpxImportController(GpxImporter(parser, store), scope)

    private suspend fun GpxImportController.await(predicate: (GpxImportState) -> Boolean): GpxImportState =
        withTimeout(10_000) { state.first(predicate) }

    private val oneTrack = { ImportedGpx(listOf(track()), 0) }

    @Test
    fun startsIdle() {
        assertThat(controller(FakeParser(oneTrack), FakeStore()).state.value).isEqualTo(GpxImportState.Idle)
    }

    @Test
    fun aSuccessfulImportEndsCompletedWithTheSummaryAndWritesOnce() = runBlocking<Unit> {
        val store = FakeStore()
        val controller = controller(FakeParser(oneTrack), store)

        assertThat(controller.start(FakeSource())).isTrue()
        val done = controller.await { it is GpxImportState.Completed } as GpxImportState.Completed

        assertThat(done.summary.hikes).hasSize(1)
        assertThat(store.calls).isEqualTo(1)
    }

    @Test
    fun aFailureEndsFailedWithTheTypedReasonAndNothingIsWritten() = runBlocking<Unit> {
        val store = FakeStore()
        val controller = controller(FakeParser { throw GpxImportException(GpxImportFailure.TOO_SHORT) }, store)

        controller.start(FakeSource())
        val failed = controller.await { it is GpxImportState.Failed } as GpxImportState.Failed

        assertThat(failed.failure).isEqualTo(GpxImportFailure.TOO_SHORT)
        assertThat(store.calls).isEqualTo(0)
    }

    @Test
    fun aSecondImportWhileOneRunsIsRefusedSoNothingIsPersistedTwice() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val store = FakeStore()
        val controller = controller(FakeParser { gate.await(10, TimeUnit.SECONDS); oneTrack() }, store)

        assertThat(controller.start(FakeSource())).isTrue()
        controller.await { it == GpxImportState.Parsing }
        assertThat(controller.start(FakeSource())).isFalse()
        assertThat(controller.beginSelection()).isFalse()

        gate.countDown()
        controller.await { it is GpxImportState.Completed }
        assertThat(store.calls).isEqualTo(1)
    }

    @Test
    fun cancellingWhileParsingLeavesNoRecord() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val store = FakeStore()
        val controller = controller(FakeParser { gate.await(10, TimeUnit.SECONDS); oneTrack() }, store)

        controller.start(FakeSource())
        controller.await { it == GpxImportState.Parsing }
        assertThat(controller.cancel()).isTrue()
        gate.countDown()

        assertThat(controller.await { it == GpxImportState.Cancelled }).isEqualTo(GpxImportState.Cancelled)
        assertThat(store.calls).isEqualTo(0)
        assertThat(store.written).isEmpty()
    }

    @Test
    fun cancelOnAnIdleControllerDoesNothing() {
        val controller = controller(FakeParser(oneTrack), FakeStore())
        assertThat(controller.cancel()).isFalse()
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
    }

    @Test
    fun theWriteIsNotAbandonedHalfWayAndCancelIsRefusedDuringIt() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<GpxHikeDraft>()
        val store = object : GpxImportStore {
            override suspend fun insertAll(drafts: List<GpxHikeDraft>) {
                release.await()
                writes += drafts
            }
        }
        val controller = controller(FakeParser(oneTrack), store)

        controller.start(FakeSource())
        controller.await { it == GpxImportState.Persisting }
        assertThat(controller.cancel()).isFalse()
        release.complete(Unit)

        controller.await { it is GpxImportState.Completed }
        assertThat(writes).hasSize(1)
    }

    @Test
    fun aStoreFailureEndsFailedNotSaved() = runBlocking<Unit> {
        val controller = controller(FakeParser(oneTrack), FakeStore(failure = IllegalStateException("x")))
        controller.start(FakeSource())
        val failed = controller.await { it is GpxImportState.Failed } as GpxImportState.Failed
        assertThat(failed.failure).isEqualTo(GpxImportFailure.NOT_SAVED)
    }

    @Test
    fun theSelectionLifecycle() {
        val controller = controller(FakeParser(oneTrack), FakeStore())

        assertThat(controller.beginSelection()).isTrue()
        assertThat(controller.state.value).isEqualTo(GpxImportState.Selecting)
        // A second tap while the picker is open does not open a second picker.
        assertThat(controller.beginSelection()).isFalse()

        controller.selectionCancelled()
        assertThat(controller.state.value).isEqualTo(GpxImportState.Cancelled)

        controller.acknowledge()
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
    }

    @Test
    fun aDismissedResultReturnsToIdleAndAnotherImportMayStart() = runBlocking<Unit> {
        val store = FakeStore()
        val controller = controller(FakeParser(oneTrack), store)
        controller.start(FakeSource())
        controller.await { it is GpxImportState.Completed }

        controller.acknowledge()
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)

        assertThat(controller.start(FakeSource())).isTrue()
        controller.await { it is GpxImportState.Completed }
        assertThat(store.calls).isEqualTo(2)
    }

    @Test
    fun acknowledgeDoesNotTouchARunningImport() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val controller = controller(FakeParser { gate.await(10, TimeUnit.SECONDS); oneTrack() }, FakeStore())
        controller.start(FakeSource())
        controller.await { it == GpxImportState.Parsing }

        controller.acknowledge()
        assertThat(controller.state.value).isEqualTo(GpxImportState.Parsing)
        gate.countDown()
        controller.await { it is GpxImportState.Completed }
    }

    @Test
    fun noStateHoldsTheFileBytes() = runBlocking<Unit> {
        val controller = controller(FakeParser(oneTrack), FakeStore())
        controller.start(FakeSource(bytes = ByteArray(100_000) { 1 }))
        val done = controller.await { it is GpxImportState.Completed } as GpxImportState.Completed
        // The summary is ids, names and counts: nothing there can be the 100 KB input.
        assertThat(done.summary.toString().length).isLessThan(2_000)
    }
}
