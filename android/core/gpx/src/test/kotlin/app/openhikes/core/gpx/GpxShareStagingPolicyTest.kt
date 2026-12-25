package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The approved temporary-sharing policy: per-file retention measured from creation, the fixed
 * 50-file / 256 MiB capacity, and manual cleanup. Real files in a temporary directory, injected clock.
 */
class GpxShareStagingPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hour = 60L * 60L * 1000L
    private val mib = 1024L * 1024L
    private var now = 100 * hour
    private var retention = GpxRetention.DEFAULT
    private var usable = Long.MAX_VALUE

    private fun root() = File(tmp.root, GpxShareStaging.DIRECTORY_NAME)

    private fun staging() = GpxShareStaging(
        root(),
        retention = { retention },
        clockMs = { now },
        usableSpaceBytes = { usable },
    )

    private fun failureOf(block: () -> Unit): GpxExportFailure =
        assertThrows(GpxExportException::class.java) { block() }.failure

    private fun GpxShareStaging.share(name: String = "Walk-2024-06-12.gpx", size: Long = 1L, text: String = "x"): StagedGpx {
        val staged = reserve(name, size)
        staged.file.writeText(text)
        release(staged)
        return staged
    }

    private fun entries() = root().list()?.toList().orEmpty()

    // ---- retention: measured from creation, per file -----------------------------------------

    @Test
    fun aNewShareKeepsForTheSelectedRetentionAndNotOneMomentLonger() {
        for (option in GpxRetention.entries) {
            tmp.root.deleteRecursively(); tmp.root.mkdirs()
            retention = option
            val staging = staging()
            val staged = staging.share()

            now += option.ttlMs - 1
            assertThat(staging.purgeExpired().deleted).isEqualTo(0)
            assertThat(staged.file.exists()).isTrue()

            now += 1
            assertThat(staging.purgeExpired().deleted).isEqualTo(1)
            assertThat(staged.file.exists()).isFalse()
        }
    }

    @Test
    fun raisingTheRetentionNeverExtendsAFileThatWasAlreadyStaged() {
        retention = GpxRetention.ONE_HOUR
        val staging = staging()
        val before = staging.share()
        retention = GpxRetention.EIGHT_HOURS
        val after = staging.share("Later-2024-06-12.gpx")

        now += hour
        staging.purgeExpired()

        assertThat(before.file.exists()).isFalse()
        assertThat(after.file.exists()).isTrue()
    }

    @Test
    fun loweringTheRetentionNeverShortensAFileThatWasAlreadyStaged() {
        retention = GpxRetention.EIGHT_HOURS
        val staging = staging()
        val before = staging.share()
        retention = GpxRetention.ONE_HOUR

        now += 7 * hour
        staging.purgeExpired()
        assertThat(before.file.exists()).isTrue()

        now += hour
        staging.purgeExpired()
        assertThat(before.file.exists()).isFalse()
    }

    @Test
    fun aRestartDoesNotResetTheExpiry() {
        retention = GpxRetention.FOUR_HOURS
        val staged = staging().share()
        now += 3 * hour

        // A new instance with nothing in memory, and the file's own timestamps made fresh again.
        val afterRestart = staging()
        staged.file.setLastModified(now)
        staged.file.parentFile!!.setLastModified(now)
        assertThat(afterRestart.purgeExpired().deleted).isEqualTo(0)

        now += hour
        assertThat(afterRestart.purgeExpired().deleted).isEqualTo(1)
        assertThat(staged.file.exists()).isFalse()
    }

    @Test
    fun theExpiryComesFromTheCreationTimeNotFromLaterFileActivity() {
        val staged = staging().share()
        now += 2 * hour
        staged.file.setLastModified(now)
        staged.file.parentFile!!.setLastModified(now)

        assertThat(staging().purgeExpired().deleted).isEqualTo(1)
    }

    @Test
    fun anUnsupportedOrFutureStampFallsBackToTheOneHourRuleOrExpires() {
        File(root(), "s${now - 3 * hour}-3-unsupported").apply { mkdirs() }.also { age(it, 3 * hour) }
        File(root(), "s${now - 3 * hour}-9-unsupported").apply { mkdirs() }.also { age(it, 3 * hour) }
        File(root(), "s${now + 40 * hour}-8-wrong-clock").apply { mkdirs() }.also { age(it, 0) }
        File(root(), "s${now - 60_000}-8-fine").apply { mkdirs() }.also { age(it, 60_000) }

        staging().purgeExpired()

        assertThat(entries().toSet()).containsExactly("s${now - 60_000}-8-fine")
    }

    private fun age(directory: File, ageMs: Long) {
        directory.setLastModified(now - ageMs)
    }

    // ---- capacity: 50 files -------------------------------------------------------------------

    @Test
    fun fiftyFilesAreAcceptedAndTheFiftyFirstIsRefusedWithATypedError() {
        val staging = staging()
        repeat(GpxShareStaging.MAX_ENTRIES) { staging.share("Walk-$it.gpx") }
        assertThat(entries()).hasSize(50)

        assertThat(failureOf { staging.reserve("One-too-many.gpx", 1L) }).isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)

        // Nothing recent was deleted to make room, and no directory was created for the refused one.
        assertThat(entries()).hasSize(50)
    }

    @Test
    fun anActivePreparationCountsTowardsTheLimitAndIsNeverDeleted() {
        val staging = staging()
        val active = staging.reserve("Active-2024-06-12.gpx", 1L)
        repeat(GpxShareStaging.MAX_ENTRIES - 1) { staging.share("Walk-$it.gpx") }

        assertThat(failureOf { staging.reserve("Next.gpx", 1L) }).isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)
        assertThat(active.file.parentFile!!.exists()).isTrue()
        assertThat(staging.clearAll().kept).isEqualTo(1)
        assertThat(active.file.parentFile!!.exists()).isTrue()
    }

    @Test
    fun expiredFilesAreRemovedBeforeTheLimitIsChecked() {
        val staging = staging()
        repeat(GpxShareStaging.MAX_ENTRIES) { staging.share("Walk-$it.gpx") }

        now += hour
        val fresh = staging.reserve("Fresh-2024-06-12.gpx", 1L)

        assertThat(entries()).containsExactly(fresh.directoryName)
    }

    @Test
    fun theLimitDoesNotDeleteUnexpiredFilesEvenWhenOneMinuteShort() {
        val staging = staging()
        repeat(GpxShareStaging.MAX_ENTRIES) { staging.share("Walk-$it.gpx") }

        now += hour - 1

        assertThat(failureOf { staging.reserve("Next.gpx", 1L) }).isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)
        assertThat(entries()).hasSize(50)
    }

    // ---- capacity: 256 MiB --------------------------------------------------------------------

    @Test
    fun exactlyTheLimitIsAcceptedAndOneByteMoreIsRefused() {
        assertThat(GpxShareStaging.MAX_TOTAL_BYTES).isEqualTo(256 * mib)
        val staging = staging()

        val exact = staging.reserve("Exact.gpx", GpxShareStaging.MAX_TOTAL_BYTES)
        assertThat(exact.file.parentFile!!.exists()).isTrue()
        assertThat(failureOf { staging.reserve("Plus-one.gpx", 1L) }).isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)

        staging.delete(exact)
        assertThat(failureOf { staging.reserve("Too-big.gpx", GpxShareStaging.MAX_TOTAL_BYTES + 1) })
            .isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)
        assertThat(entries()).isEmpty()
    }

    @Test
    fun stagedBytesAlreadyOnDiskCountTowardsTheLimit() {
        val staging = staging()
        staging.share(text = "x".repeat(10_000))

        staging.reserve("Fits.gpx", GpxShareStaging.MAX_TOTAL_BYTES - 10_000).also { staging.delete(it) }
        assertThat(failureOf { staging.reserve("Over.gpx", GpxShareStaging.MAX_TOTAL_BYTES - 9_999) })
            .isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)
    }

    @Test
    fun theProposedFileIsIncludedInTheSizeCheck() {
        val staging = staging()
        staging.reserve("Big.gpx", 200 * mib)

        assertThat(failureOf { staging.reserve("Second.gpx", 57 * mib) }).isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)
        assertThat(staging.reserve("Second.gpx", 56 * mib).file.parentFile!!.exists()).isTrue()
    }

    @Test
    fun expiredBytesAreFreedBeforeTheSizeCheck() {
        val staging = staging()
        staging.share(text = "x".repeat(1_000))
        assertThat(failureOf { staging.reserve("Full.gpx", GpxShareStaging.MAX_TOTAL_BYTES) })
            .isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)

        now += hour
        staging.reserve("Full.gpx", GpxShareStaging.MAX_TOTAL_BYTES)

        assertThat(entries()).hasSize(1)
    }

    // ---- device storage -----------------------------------------------------------------------

    @Test
    fun theFixedLimitIsNotAPromiseThatTheDeviceHasTheSpace() {
        val size = 10 * mib
        val staging = staging()

        usable = size + GpxShareStaging.FREE_SPACE_MARGIN_BYTES - 1
        assertThat(failureOf { staging.reserve("Walk.gpx", size) }).isEqualTo(GpxExportFailure.SHARE_DEVICE_STORAGE_LOW)
        assertThat(entries()).isEmpty()

        usable = size + GpxShareStaging.FREE_SPACE_MARGIN_BYTES
        assertThat(staging.reserve("Walk.gpx", size).file.parentFile!!.exists()).isTrue()
    }

    @Test
    fun aDeviceWithNoFreeSpaceRefusesEvenATinyFile() {
        usable = 0
        assertThat(failureOf { staging().reserve("Walk.gpx", 1L) }).isEqualTo(GpxExportFailure.SHARE_DEVICE_STORAGE_LOW)
    }

    // ---- concurrency --------------------------------------------------------------------------

    private fun <T> race(threads: Int, task: (Int) -> T): List<Result<T>> {
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        try {
            val futures = (0 until threads).map { index ->
                pool.submit<Result<T>> {
                    ready.countDown()
                    go.await()
                    runCatching { task(index) }
                }
            }
            ready.await(10, TimeUnit.SECONDS)
            go.countDown()
            return futures.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun concurrentSharesCannotOvershootTheFileLimit() {
        val staging = staging()

        val results = race(120) { staging.reserve("Walk-$it.gpx", 1L) }

        assertThat(results.count { it.isSuccess }).isEqualTo(50)
        assertThat(results.filter { it.isFailure }.map { (it.exceptionOrNull() as GpxExportException).failure }.toSet())
            .containsExactly(GpxExportFailure.SHARE_CACHE_FULL)
        assertThat(entries()).hasSize(50)
    }

    @Test
    fun concurrentSharesCannotOvershootTheSizeLimit() {
        val staging = staging()

        val results = race(20) { staging.reserve("Walk-$it.gpx", 40 * mib) }

        // 6 x 40 MiB = 240 MiB fits, a 7th would be 280 MiB.
        assertThat(results.count { it.isSuccess }).isEqualTo(6)
        assertThat(entries()).hasSize(6)
    }

    @Test
    fun concurrentPurgesAndSharesNeverDeleteAnActivePreparation() {
        val staging = staging()
        val active = staging.reserve("Active-2024-06-12.gpx", 1L)
        now += 20 * hour
        val failures = AtomicInteger()

        race(40) { index ->
            if (index % 2 == 0) staging.purgeExpired() else staging.clearAll()
            if (!active.file.parentFile!!.exists()) failures.incrementAndGet()
        }

        assertThat(failures.get()).isEqualTo(0)
        assertThat(active.file.parentFile!!.exists()).isTrue()
    }

    // ---- manual cleanup -----------------------------------------------------------------------

    @Test
    fun clearingRemovesExpiredAndUnexpiredFilesButKeepsAnActivePreparation() {
        val staging = staging()
        val older = staging.share("Older.gpx")
        now += hour / 2
        val recent = staging.share("Recent.gpx")
        val active = staging.reserve("Active.gpx", 1L)

        val result = staging.clearAll()

        assertThat(result).isEqualTo(GpxPurgeResult(deleted = 2, kept = 1, failed = 0))
        assertThat(older.file.exists()).isFalse()
        assertThat(recent.file.exists()).isFalse()
        assertThat(active.file.parentFile!!.exists()).isTrue()
    }

    @Test
    fun clearingNeverTouchesUnrelatedCacheOrPermanentExports() {
        val unrelatedCache = File(tmp.root, "image_cache.bin").apply { writeText("keep") }
        val unrelatedDirectory = File(tmp.root, "http").apply { mkdirs() }.also { File(it, "a.bin").writeText("keep") }
        val sibling = File(tmp.root, "gpx-exports-evil").apply { mkdirs() }.also { File(it, "x.gpx").writeText("keep") }
        val permanent = File(tmp.root, "documents").apply { mkdirs() }.let { File(it, "My Hike-2024-06-12.gpx") }
            .apply { writeText("a hike the user saved") }
        val staging = staging()
        staging.share()

        val result = staging.clearAll()

        assertThat(result.deleted).isEqualTo(1)
        assertThat(unrelatedCache.readText()).isEqualTo("keep")
        assertThat(File(unrelatedDirectory, "a.bin").readText()).isEqualTo("keep")
        assertThat(File(sibling, "x.gpx").readText()).isEqualTo("keep")
        assertThat(permanent.readText()).isEqualTo("a hike the user saved")
    }

    @Test
    fun clearingAnEmptyOrMissingDirectoryIsHarmless() {
        assertThat(staging().clearAll()).isEqualTo(GpxPurgeResult(0, 0, 0))
        root().mkdirs()
        assertThat(staging().clearAll()).isEqualTo(GpxPurgeResult(0, 0, 0))
    }

    @Test
    fun aDeletionFailureIsCountedNotThrownAndRetriedLater() {
        val staging = staging()
        val staged = staging.share()
        val windows = System.getProperty("os.name").lowercase().contains("win")
        val handle = FileOutputStream(staged.file, true)
        if (!windows) staged.file.parentFile!!.setWritable(false)
        try {
            assumeTrue("Deletion could not be blocked here", windows || System.getProperty("user.name") != "root")

            val blocked = staging.clearAll()

            assertThat(blocked.failed).isEqualTo(1)
            assertThat(blocked.deleted).isEqualTo(0)
            assertThat(staged.file.exists()).isTrue()
        } finally {
            handle.close()
            staged.file.parentFile!!.setWritable(true)
        }

        assertThat(staging.clearAll().deleted).isEqualTo(1)
        assertThat(staged.file.exists()).isFalse()
    }

    @Test
    fun aFailedExpiredDeletionIsRetriedByTheNextPurge() {
        val staging = staging()
        val staged = staging.share()
        now += hour
        val windows = System.getProperty("os.name").lowercase().contains("win")
        val handle = FileOutputStream(staged.file, true)
        if (!windows) staged.file.parentFile!!.setWritable(false)
        try {
            assumeTrue("Deletion could not be blocked here", windows || System.getProperty("user.name") != "root")
            assertThat(staging.purgeExpired().failed).isEqualTo(1)
        } finally {
            handle.close()
            staged.file.parentFile!!.setWritable(true)
        }

        assertThat(staging.purgeExpired().deleted).isEqualTo(1)
    }

    // ---- usage --------------------------------------------------------------------------------

    @Test
    fun usageCountsStagedFilesAndTheirBytes() {
        val staging = staging()
        assertThat(staging.usage()).isEqualTo(GpxStorageUsage(0, 0L))

        staging.share("A.gpx", text = "x".repeat(1_000))
        staging.share("B.gpx", text = "y".repeat(2_500))

        assertThat(staging.usage()).isEqualTo(GpxStorageUsage(fileCount = 2, totalBytes = 3_500L))
        staging.clearAll()
        assertThat(staging.usage()).isEqualTo(GpxStorageUsage(0, 0L))
    }

    // ---- symbolic links -----------------------------------------------------------------------

    private fun symlinkOrSkip(link: File, target: File) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath())
        } catch (e: Exception) {
            assumeTrue("Symbolic links cannot be created here: ${e.javaClass.simpleName}", false)
        }
    }

    private fun outsideTarget(): Pair<File, File> {
        val outside = File(tmp.root, "outside").apply { mkdirs() }
        val precious = File(outside, "precious.gpx").apply { writeText("a hike the user saved") }
        return outside to precious
    }

    @Test
    fun aLinkInsideTheDirectoryIsRemovedByEveryCleanupAndNeverFollowed() {
        val (outside, precious) = outsideTarget()
        root().mkdirs()
        val staging = staging()
        for (cleanup in listOf<(GpxShareStaging) -> Unit>({ it.purgeExpired() }, { it.clearAll() })) {
            val link = File(root(), "link-${System.nanoTime()}")
            symlinkOrSkip(link, outside)
            cleanup(staging)
            assertThat(Files.isSymbolicLink(link.toPath())).isFalse()
            assertThat(precious.readText()).isEqualTo("a hike the user saved")
        }
    }

    @Test
    fun aLinkIsNotCountedAsStorage() {
        val (outside, _) = outsideTarget()
        root().mkdirs()
        symlinkOrSkip(File(root(), "link"), outside)

        assertThat(staging().usage().totalBytes).isEqualTo(0L)
    }

    @Test
    fun aLinkedRootIsNeverListedDeletedFromOrStagedInto() {
        val (outside, precious) = outsideTarget()
        File(outside, "s${now}-1-looks-ours").mkdirs()
        symlinkOrSkip(root(), outside)
        val staging = staging()
        now += 20 * hour

        assertThat(staging.purgeExpired()).isEqualTo(GpxPurgeResult(0, 0, 0))
        assertThat(staging.clearAll()).isEqualTo(GpxPurgeResult(0, 0, 0))
        assertThat(staging.usage()).isEqualTo(GpxStorageUsage(0, 0L))
        assertThat(failureOf { staging.reserve("Walk.gpx", 1L) }).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
        assertThat(precious.readText()).isEqualTo("a hike the user saved")
        assertThat(File(outside, "s${now - 20 * hour}-1-looks-ours").exists()).isTrue()
    }

    @Test
    fun aLinkNestedInsideAShareIsNotFollowedWhenTheShareIsDeleted() {
        val (outside, precious) = outsideTarget()
        val staging = staging()
        val staged = staging.share()
        symlinkOrSkip(File(staged.file.parentFile, "nested-link"), outside)

        assertThat(staging.clearAll().deleted).isEqualTo(1)

        assertThat(precious.readText()).isEqualTo("a hike the user saved")
    }
}
