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

class GpxShareStagingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hour = GpxShareStaging.DEFAULT_TTL_MS
    private var now = 10 * hour

    private fun root() = File(tmp.root, GpxShareStaging.DIRECTORY_NAME)

    private fun staging(newId: () -> String = { java.util.UUID.randomUUID().toString() }) =
        GpxShareStaging(root(), clockMs = { now }, newId = newId)

    /** A staged-looking share directory whose files were last touched [ageMs] ago. */
    private fun stagedEntry(name: String, ageMs: Long): File {
        val directory = File(root(), name).apply { mkdirs() }
        val file = File(directory, "Walk-2024-06-12.gpx").apply { writeText("x") }
        file.setLastModified(now - ageMs)
        directory.setLastModified(now - ageMs)
        return directory
    }

    // ---- unique, safe names ------------------------------------------------------------------

    @Test
    fun everyShareGetsItsOwnDirectoryUnderTheDedicatedRoot() {
        val staging = staging()

        val a = staging.reserve("Walk-2024-06-12.gpx", 1L)
        val b = staging.reserve("Walk-2024-06-12.gpx", 1L)

        assertThat(a.directoryName).isNotEqualTo(b.directoryName)
        assertThat(a.file.parentFile).isNotEqualTo(b.file.parentFile)
        assertThat(a.file.parentFile!!.parentFile!!.canonicalFile).isEqualTo(root().canonicalFile)
        assertThat(root().name).isEqualTo("gpx-exports")
    }

    @Test
    fun theUserFacingNameIsPreservedExactlyIncludingNonAscii() {
        val staged = staging().reserve("Zugspitze Überschreitung – Höhenweg-2024-06-12.gpx", 1L)

        assertThat(staged.fileName).isEqualTo("Zugspitze Überschreitung – Höhenweg-2024-06-12.gpx")
        assertThat(staged.file.name).isEqualTo(staged.fileName)
    }

    @Test
    fun namesThatCouldEscapeTheShareDirectoryAreRefusedAndNothingIsCreated() {
        val staging = staging()
        val hostile = listOf(
            "../evil.gpx", "..\\evil.gpx", "a/b.gpx", "a\\b.gpx", "/abs.gpx", "C:evil.gpx", "..", ".", "",
            "no-extension", "x.txt", "bad\u0000name.gpx", "line\nbreak.gpx", "a".repeat(300) + ".gpx",
        )

        for (name in hostile) {
            val failure = assertThrows("'$name' must be refused", GpxExportException::class.java) { staging.reserve(name, 1L) }
            assertThat(failure.failure).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
        }

        assertThat(root().list()?.toList().orEmpty()).isEmpty()
        assertThat(tmp.root.list()!!.toList() - "gpx-exports").isEmpty()
    }

    @Test
    fun aGeneratedDirectoryNameThatIsAPathIsRefused() {
        for (id in listOf("..", "../x", "a/b", "")) {
            val staging = staging(newId = { id })
            assertThrows(GpxExportException::class.java) { staging.reserve("Walk-2024-06-12.gpx", 1L) }
        }
        assertThat(tmp.root.list()!!.toList() - "gpx-exports").isEmpty()
    }

    @Test
    fun anExistingDirectoryIsNeverReused() {
        val staging = staging(newId = { "fixed" })
        staging.reserve("Walk-2024-06-12.gpx", 1L)

        assertThrows(GpxExportException::class.java) { staging.reserve("Walk-2024-06-12.gpx", 1L) }
    }

    @Test
    fun isSafeFileNameAcceptsWhatTheExportNamerProduces() {
        assertThat(GpxShareStaging.isSafeFileName(GpxExportFileName.of("a/b\\c:d*e", 1_718_181_000_000L))).isTrue()
        assertThat(GpxShareStaging.isSafeFileName(GpxExportFileName.of("", 0L))).isTrue()
    }

    // ---- cleanup -----------------------------------------------------------------------------

    @Test
    fun anEntryOlderThanOneHourIsDeletedAndAYoungerOneIsKept() {
        stagedEntry("old", ageMs = hour + 1)
        stagedEntry("exactly", ageMs = hour)
        stagedEntry("young", ageMs = hour - 60_000)
        stagedEntry("fresh", ageMs = 0)

        val result = staging().purgeExpired()

        assertThat(result).isEqualTo(GpxPurgeResult(deleted = 2, kept = 2, failed = 0))
        assertThat(root().list()!!.toSet()).containsExactly("young", "fresh")
    }

    @Test
    fun anActiveShareIsKeptEvenWhenItIsOldAndIsPurgeableOnceReleased() {
        val staging = staging(newId = { "active" })
        val staged = staging.reserve("Walk-2024-06-12.gpx", 1L)
        staged.file.writeText("x")
        stagedEntry("stale", ageMs = 5 * hour)
        now += 5 * hour

        val result = staging.purgeExpired()

        assertThat(result.deleted).isEqualTo(1)
        assertThat(staged.file.exists()).isTrue()

        staging.release(staged)
        assertThat(staging.purgeExpired().deleted).isEqualTo(1)
        assertThat(staged.file.exists()).isFalse()
    }

    @Test
    fun aRestartedProcessKeepsRecentSharesAndDeletesOldOnesWithNoMemoryOfThem() {
        stagedEntry("from-before-restart-old", ageMs = 3 * hour)
        stagedEntry("from-before-restart-recent", ageMs = 10 * 60_000)

        // A new instance: nothing is held, only the files' ages are known.
        val afterRestart = GpxShareStaging(root(), clockMs = { now })
        val result = afterRestart.purgeExpired()

        assertThat(result.deleted).isEqualTo(1)
        assertThat(root().list()!!.toSet()).containsExactly("from-before-restart-recent")
    }

    @Test
    fun anEntryWhoseNewestFileIsYoungIsNotExpiredEvenIfItsDirectoryIsOld() {
        val directory = stagedEntry("mixed", ageMs = 3 * hour)
        File(directory, "late.gpx").apply { writeText("x"); setLastModified(now - 1_000) }
        directory.setLastModified(now - 3 * hour)

        assertThat(staging().purgeExpired().deleted).isEqualTo(0)
        assertThat(directory.exists()).isTrue()
    }

    @Test
    fun aTimestampFarInTheFutureCountsAsExpiredSoClockChangesCannotPinFilesForever() {
        stagedEntry("future", ageMs = -3 * hour)
        stagedEntry("slightly-ahead", ageMs = -60_000)

        staging().purgeExpired()

        assertThat(root().list()!!.toSet()).containsExactly("slightly-ahead")
    }

    @Test
    fun purgeOnlyTouchesTheDedicatedDirectoryNeverUnrelatedCacheOrUserFiles() {
        val unrelatedCacheFile = File(tmp.root, "image_cache.bin").apply { writeText("keep"); setLastModified(now - 9 * hour) }
        val unrelatedDir = File(tmp.root, "http").apply { mkdirs() }
        val userDocument = File(tmp.root, "My Hike.gpx").apply { writeText("mine"); setLastModified(now - 9 * hour) }
        stagedEntry("old", ageMs = 3 * hour)

        staging().purgeExpired()

        assertThat(unrelatedCacheFile.exists()).isTrue()
        assertThat(unrelatedDir.exists()).isTrue()
        assertThat(userDocument.readText()).isEqualTo("mine")
        assertThat(File(root(), "old").exists()).isFalse()
    }

    @Test
    fun purgingAMissingRootIsHarmless() {
        assertThat(staging().purgeExpired()).isEqualTo(GpxPurgeResult(0, 0, 0))
    }

    @Test
    fun aSymbolicLinkIsRemovedAndNeverFollowedOutOfTheDirectory() {
        val outside = File(tmp.root, "outside").apply { mkdirs() }
        val precious = File(outside, "precious.gpx").apply { writeText("keep me") }
        root().mkdirs()
        val link = File(root(), "link")
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (e: Exception) {
            assumeTrue("Symbolic links cannot be created here: ${e.javaClass.simpleName}", false)
        }
        outside.setLastModified(now - 5 * hour)
        precious.setLastModified(now - 5 * hour)

        staging().purgeExpired()

        assertThat(precious.readText()).isEqualTo("keep me")
        assertThat(Files.isSymbolicLink(link.toPath())).isFalse()
    }

    @Test
    fun aDeletionFailureIsCountedNotThrownAndRetriedByTheNextPurge() {
        val directory = stagedEntry("locked", ageMs = 3 * hour)
        val file = File(directory, "Walk-2024-06-12.gpx")
        // On Windows an open handle blocks deletion; elsewhere a read-only directory does.
        val handle = FileOutputStream(file, true)
        val windows = System.getProperty("os.name").lowercase().contains("win")
        if (!windows) directory.setWritable(false)
        try {
            assumeTrue("Deletion could not be blocked here", windows || !runningAsRoot())

            val blocked = staging().purgeExpired()

            assertThat(blocked.failed).isEqualTo(1)
            assertThat(blocked.deleted).isEqualTo(0)
            assertThat(directory.exists()).isTrue()
        } finally {
            handle.close()
            directory.setWritable(true)
        }

        val retried = staging().purgeExpired()

        assertThat(retried.deleted).isEqualTo(1)
        assertThat(directory.exists()).isFalse()
    }

    @Test
    fun deleteRemovesOneShareAndReportsSuccess() {
        val staging = staging()
        val staged = staging.reserve("Walk-2024-06-12.gpx", 1L)
        staged.file.writeText("x")

        assertThat(staging.delete(staged)).isTrue()

        assertThat(staged.file.parentFile!!.exists()).isFalse()
        assertThat(staging.delete(staged)).isTrue()
    }

    private fun runningAsRoot(): Boolean = System.getProperty("user.name") == "root"
}
