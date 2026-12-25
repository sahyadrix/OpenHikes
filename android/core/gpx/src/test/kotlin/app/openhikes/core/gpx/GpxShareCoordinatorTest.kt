package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GpxShareCoordinatorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private val root get() = File(tmp.root, GpxShareStaging.DIRECTORY_NAME)
    private val hour = GpxShareStaging.DEFAULT_TTL_MS

    private class Rig(
        val controller: GpxExportController,
        val coordinator: GpxShareCoordinator,
        val staging: GpxShareStaging,
    )

    private fun rig(
        source: GpxExportSource = FakeExportSource(),
        serializer: GpxSerializer = FakeSerializer(),
    ): Rig {
        val controller = GpxExportController(GpxExporter(source, serializer, zone = { ZoneOffset.UTC }), scope)
        val staging = GpxShareStaging(root)
        return Rig(controller, GpxShareCoordinator(controller, staging, scope), staging)
    }

    private suspend fun Rig.awaitTerminal(): GpxExportState =
        withTimeout(10_000) { controller.state.first { it is GpxExportState.Completed || it is GpxExportState.Failed || it == GpxExportState.Cancelled } }

    private suspend fun Rig.awaitPending(): StagedGpx =
        withTimeout(10_000) { coordinator.pending.first { it != null } }!!

    private fun awaitCondition(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not reached" }
            Thread.sleep(20)
        }
    }

    private fun entries() = root.list()?.toList().orEmpty()

    // ---- a successful share ------------------------------------------------------------------

    @Test
    fun aShareWritesTheRustSerializedBytesToAPrivateFileAndPublishesItOnce() = runBlocking<Unit> {
        val rig = rig()

        assertThat(rig.coordinator.share("h1")).isTrue()
        val staged = rig.awaitPending()

        assertThat(rig.coordinator.sharing.value).isTrue()
        assertThat(staged.fileName).isEqualTo("Thumsee Loop-2024-06-12.gpx")
        assertThat(staged.file.readBytes()).isEqualTo(VALID_DOCUMENT)
        assertThat(staged.file.parentFile!!.parentFile!!.canonicalFile).isEqualTo(root.canonicalFile)
        assertThat(rig.controller.state.value).isInstanceOf(GpxExportState.Completed::class.java)
    }

    @Test
    fun theSerializerThatProducesTheBytesIsTheOneInjectedNeverAKotlinWriter() = runBlocking<Unit> {
        val serializer = FakeSerializer()
        val rig = rig(serializer = serializer)

        rig.coordinator.share("h1")
        rig.awaitPending()

        assertThat(serializer.calls).isEqualTo(1)
        assertThat(serializer.last!!.hikeId).isEqualTo("h1")
    }

    @Test
    fun takeHandsTheFileToExactlyOneCallerSoARecreatedActivityCannotLaunchItTwice() = runBlocking<Unit> {
        val rig = rig()
        rig.coordinator.share("h1")
        val published = rig.awaitPending()

        val first = rig.coordinator.take()
        val second = rig.coordinator.take()

        assertThat(first).isEqualTo(published)
        assertThat(second).isNull()
        assertThat(rig.coordinator.pending.value).isNull()
        // Taking does not delete: the receiver may still be about to read it. Age decides now.
        assertThat(published.file.exists()).isTrue()
        assertThat(rig.staging.purgeExpired().deleted).isEqualTo(0)
    }

    @Test
    fun aTakenShareIsNotRepublishedWhenTheCompletedStateIsObservedAgain() = runBlocking<Unit> {
        val rig = rig()
        rig.coordinator.share("h1")
        rig.awaitPending()
        rig.coordinator.take()

        // A second collector of the same state, as after a recreation, adds nothing.
        Thread.sleep(300)

        assertThat(rig.coordinator.pending.value).isNull()
    }

    @Test
    fun aSecondShareWhileOneIsRunningIsRefusedAndStagesNothingExtra() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val rig = rig(serializer = FakeSerializer { gate.await(10, TimeUnit.SECONDS); VALID_DOCUMENT })

        assertThat(rig.coordinator.share("h1")).isTrue()
        assertThat(rig.coordinator.share("h2")).isFalse()
        assertThat(rig.coordinator.startDocumentExport("h3", RecordingSink())).isFalse()
        gate.countDown()
        rig.awaitPending()

        assertThat(entries()).hasSize(1)
    }

    // ---- failures and cancellation -----------------------------------------------------------

    @Test
    fun aHikeThatCannotBeExportedFailsTypedAndLeavesNothingStaged() = runBlocking<Unit> {
        val rig = rig(source = FakeExportSource { exportTrack(points = 1) })

        rig.coordinator.share("h1")
        val state = rig.awaitTerminal()

        assertThat((state as GpxExportState.Failed).failure).isEqualTo(GpxExportFailure.TOO_SHORT)
        assertThat(rig.coordinator.pending.value).isNull()
        assertThat(entries()).isEmpty()
    }

    @Test
    fun aSerializerFailureLeavesNothingStaged() = runBlocking<Unit> {
        val rig = rig(serializer = FakeSerializer { throw GpxExportException(GpxExportFailure.SERIALIZATION_FAILED) })

        rig.coordinator.share("h1")
        rig.awaitTerminal()

        assertThat(rig.coordinator.pending.value).isNull()
        assertThat(entries()).isEmpty()
    }

    @Test
    fun aStagingFailureIsReportedAsShareStagingFailedAndLeavesNoFile() = runBlocking<Unit> {
        File(root.path).writeText("a file where the directory must be")
        val rig = rig()

        rig.coordinator.share("h1")
        val state = rig.awaitTerminal()

        assertThat((state as GpxExportState.Failed).failure).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
        assertThat(rig.coordinator.pending.value).isNull()
    }

    @Test
    fun cancellingBeforeTheWriteStagesNothingAndPublishesNothing() = runBlocking<Unit> {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val rig = rig(serializer = FakeSerializer {
            entered.countDown()
            gate.await(10, TimeUnit.SECONDS)
            VALID_DOCUMENT
        })

        rig.coordinator.share("h1")
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(rig.controller.cancel()).isTrue()
        gate.countDown()

        assertThat(rig.awaitTerminal()).isEqualTo(GpxExportState.Cancelled)
        Thread.sleep(200)
        assertThat(rig.coordinator.pending.value).isNull()
        assertThat(entries()).isEmpty()
    }

    // ---- replacing, discarding, ordinary exports --------------------------------------------

    @Test
    fun startingAnotherShareDropsAFileThatWasNeverTaken() = runBlocking<Unit> {
        val rig = rig()
        rig.coordinator.share("h1")
        val first = rig.awaitPending()
        rig.controller.acknowledge()

        rig.coordinator.share("h1")
        val second = withTimeout(10_000) { rig.coordinator.pending.first { it != null && it != first } }!!

        awaitCondition { !first.file.exists() }
        assertThat(second.file.exists()).isTrue()
    }

    @Test
    fun discardDeletesAFileThatCouldNotBeLaunched() = runBlocking<Unit> {
        val rig = rig()
        rig.coordinator.share("h1")
        rig.awaitPending()
        val staged = rig.coordinator.take()!!

        rig.coordinator.discard(staged)

        awaitCondition { !staged.file.parentFile!!.exists() }
    }

    @Test
    fun anOrdinaryDocumentExportIsNotASharePublishesNothingAndStagesNothing() = runBlocking<Unit> {
        val rig = rig()
        val sink = RecordingSink()

        assertThat(rig.coordinator.startDocumentExport("h1", sink)).isTrue()
        rig.awaitTerminal()

        assertThat(rig.coordinator.sharing.value).isFalse()
        assertThat(rig.coordinator.pending.value).isNull()
        assertThat(sink.calls).isEqualTo(1)
        assertThat(entries()).isEmpty()
    }

    @Test
    fun anOrdinaryExportAfterAShareDoesNotRepublishTheOldFile() = runBlocking<Unit> {
        val rig = rig()
        rig.coordinator.share("h1")
        rig.awaitPending()
        rig.coordinator.take()
        rig.controller.acknowledge()

        rig.coordinator.startDocumentExport("h1", RecordingSink())
        rig.awaitTerminal()
        Thread.sleep(200)

        assertThat(rig.coordinator.pending.value).isNull()
        assertThat(rig.coordinator.sharing.value).isFalse()
    }

    // ---- cleanup -----------------------------------------------------------------------------

    @Test
    fun startingAShareSweepsExpiredFilesFromEarlierRunsButKeepsRecentOnes() = runBlocking<Unit> {
        val old = File(root, "old-run").apply { mkdirs() }
        File(old, "Old-2024-01-01.gpx").writeText("x")
        val recent = File(root, "recent-run").apply { mkdirs() }
        File(recent, "Recent-2024-01-01.gpx").writeText("x")
        val longAgo = System.currentTimeMillis() - 3 * hour
        old.listFiles()!!.forEach { it.setLastModified(longAgo) }
        old.setLastModified(longAgo)
        val rig = rig()

        rig.coordinator.share("h1")
        rig.awaitPending()

        awaitCondition { !old.exists() }
        assertThat(recent.exists()).isTrue()
    }

    @Test
    fun theCacheStaysBoundedByAgeNotByTheNumberOfShares() = runBlocking<Unit> {
        // Many shares an hour apart: each sweep removes what the previous ones left.
        var now = System.currentTimeMillis()
        val staging = GpxShareStaging(root, clockMs = { now })
        repeat(20) { index ->
            val staged = staging.reserve("Walk-$index.gpx", 1L)
            staged.file.writeText("x")
            staging.release(staged)
            now += 2 * hour
            staging.purgeExpired()
        }

        assertThat(root.list()!!.toList().size).isAtMost(1)
    }

    @Test
    fun completingTheLifecycleWithoutAnyCallbackStillEndsWithTheFileGoneByAge() = runBlocking<Unit> {
        // No "share finished" signal exists: only the clock removes the file.
        var now = System.currentTimeMillis()
        val staging = GpxShareStaging(root, clockMs = { now })
        val sink = StagedGpxSink(staging)
        sink.write("Walk-2024-06-12.gpx", VALID_DOCUMENT)
        val staged = sink.staged!!
        staging.release(staged)

        now += hour - 1
        staging.purgeExpired()
        assertThat(staged.file.exists()).isTrue()

        now += hour
        staging.purgeExpired()
        assertThat(staged.file.exists()).isFalse()
    }

}
