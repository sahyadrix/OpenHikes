package app.openhikes

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.database.RoomGpxImportStore
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportState
import app.openhikes.core.gpx.GpxHikeDraft
import app.openhikes.core.gpx.GpxRetention
import app.openhikes.core.gpx.GpxShareStaging
import app.openhikes.core.gpx.GpxStorageUsage
import app.openhikes.core.gpx.isRunning
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.UUID

/**
 * The approved retention preference, fixed cache limits, manual cleanup and symbolic-link handling,
 * on a real device and the real application object: real SharedPreferences, real Room, the real Rust
 * writer, the real private cache and the real FileProvider. Nothing here is mocked.
 */
@RunWith(AndroidJUnit4::class)
class GpxSharePolicyInstrumentedTest {

    private val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
    private val root = GpxShareIntents.stagingRoot(app)
    private val settings get() = app.gpxShareSettings
    private val controller get() = app.gpxExportController
    private val share get() = app.gpxShare

    private var originalRetention = GpxRetention.DEFAULT
    private val addedIds = mutableListOf<String>()
    private val extraFiles = mutableListOf<File>()
    private val preferenceFiles = mutableListOf<String>()

    @Before
    fun setUp() {
        originalRetention = settings.current
        awaitIdle()
        controller.acknowledge()
        root.deleteRecursively()
    }

    @After
    fun tearDown() {
        awaitIdle()
        share.take()
        controller.acknowledge()
        settings.select(originalRetention)
        runBlocking { addedIds.forEach { app.database.hikeDao().deleteHikeById(it) } }
        // A test may have replaced the staging root with a link; remove the link, never its target's contents.
        if (Files.isSymbolicLink(root.toPath())) Files.delete(root.toPath())
        root.deleteRecursively()
        extraFiles.forEach { it.deleteRecursively() }
        preferenceFiles.forEach { app.deleteSharedPreferences(it) }
    }

    private fun awaitIdle() = runBlocking { withTimeout(60_000) { controller.state.first { !it.isRunning } } }

    private fun seedHike(): String = runBlocking {
        val id = "policy-" + UUID.randomUUID()
        addedIds += id
        RoomGpxImportStore(app.database).insertAll(
            listOf(
                GpxHikeDraft(
                    id = id, name = "Policy walk", createdAtMs = System.currentTimeMillis() + 60_000, durationSeconds = 25.0,
                    distanceMeters = 50.0, summary = "50 m", description = null, author = null, keywords = null,
                    route = List(6) { RouteCoordinate(47.0 + it * 1e-4, 11.0 + it * 1e-4, 500.0 + it, 1_700_000_000.0 + it * 5.0) },
                    places = emptyList(), photographs = emptyList(),
                ),
            ),
        )
        id
    }

    /** Shares and returns the staged directory name once the chooser hand-off is ready. */
    private fun shareAndTake(hikeId: String): String = runBlocking {
        assertThat(share.share(hikeId)).isTrue()
        withTimeout(60_000) { share.pending.first { it != null } }
        val staged = share.take()!!
        controller.acknowledge()
        withTimeout(10_000) { controller.state.first { it == GpxExportState.Idle } }
        staged.directoryName
    }

    private fun newPreferenceName(): String = ("policy_test_" + UUID.randomUUID().toString().take(8)).also { preferenceFiles += it }

    private fun rawPreferences(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)

    // ---- retention preference ----------------------------------------------------------------

    @Test
    fun aFreshPreferenceReadsAsOneHourAndWritesNothing() {
        val name = newPreferenceName()

        assertThat(SharedPreferencesGpxRetentionStore(app, name).read()).isEqualTo(GpxRetention.ONE_HOUR)
        assertThat(rawPreferences(name).contains(SharedPreferencesGpxRetentionStore.KEY_HOURS)).isFalse()
    }

    @Test
    fun everyChoiceIsPersistedToDiskAndReadBackByANewStore() {
        val name = newPreferenceName()
        for (option in GpxRetention.entries) {
            SharedPreferencesGpxRetentionStore(app, name).write(option)

            assertThat(SharedPreferencesGpxRetentionStore(app, name).read()).isEqualTo(option)
        }
        // On disk, not only in memory: the XML file of the preference holds the last value.
        val file = File(app.applicationInfo.dataDir, "shared_prefs/$name.xml")
        val deadline = System.currentTimeMillis() + 10_000
        while (!(file.exists() && file.readText().contains("value=\"8\"")) && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertThat(file.readText()).contains("value=\"8\"")
    }

    @Test
    fun anInvalidStoredValueIsCoercedSafelyAndTheCorrectedValueIsWrittenBack() {
        val expected = mapOf(
            Int.MIN_VALUE to GpxRetention.ONE_HOUR, -3 to GpxRetention.ONE_HOUR, 0 to GpxRetention.ONE_HOUR,
            3 to GpxRetention.TWO_HOURS, 5 to GpxRetention.FOUR_HOURS, 7 to GpxRetention.FOUR_HOURS,
            9 to GpxRetention.EIGHT_HOURS, 24 to GpxRetention.EIGHT_HOURS, Int.MAX_VALUE to GpxRetention.EIGHT_HOURS,
        )
        for ((stored, retention) in expected) {
            val name = newPreferenceName()
            rawPreferences(name).edit().putInt(SharedPreferencesGpxRetentionStore.KEY_HOURS, stored).commit()

            assertThat(SharedPreferencesGpxRetentionStore(app, name).read()).isEqualTo(retention)
            assertThat(rawPreferences(name).getInt(SharedPreferencesGpxRetentionStore.KEY_HOURS, -1)).isEqualTo(retention.hours)
        }
    }

    @Test
    fun aValueOfTheWrongTypeReadsAsTheDefaultAndIsReplaced() {
        val name = newPreferenceName()
        rawPreferences(name).edit().putString(SharedPreferencesGpxRetentionStore.KEY_HOURS, "forever").commit()

        assertThat(SharedPreferencesGpxRetentionStore(app, name).read()).isEqualTo(GpxRetention.ONE_HOUR)
        assertThat(rawPreferences(name).getInt(SharedPreferencesGpxRetentionStore.KEY_HOURS, -1)).isEqualTo(1)
    }

    @Test
    fun theApplicationSettingIsBackedByTheAppPreferenceFile() {
        settings.select(GpxRetention.FOUR_HOURS)

        assertThat(SharedPreferencesGpxRetentionStore(app).read()).isEqualTo(GpxRetention.FOUR_HOURS)
    }

    // ---- retention applied to real shares ----------------------------------------------------

    @Test
    fun aChangeAppliesToNewSharesOnlyAndNeverMovesAnExistingOne() {
        val hike = seedHike()
        settings.select(GpxRetention.FOUR_HOURS)
        val first = shareAndTake(hike)
        settings.select(GpxRetention.EIGHT_HOURS)
        val second = shareAndTake(hike)

        assertThat(first).matches("s\\d+-4-.+")
        assertThat(second).matches("s\\d+-8-.+")
        assertThat(File(root, first).isDirectory).isTrue()
        assertThat(File(root, second).isDirectory).isTrue()
    }

    @Test
    fun anExistingShareKeepsItsOwnExpiryAcrossARestartAndALaterPreferenceChange() {
        val hike = seedHike()
        settings.select(GpxRetention.TWO_HOURS)
        val name = shareAndTake(hike)
        val created = name.removePrefix("s").substringBefore('-').toLong()
        settings.select(GpxRetention.EIGHT_HOURS)

        // A new staging object over the same directory is what a restarted process has.
        val twoHours = GpxRetention.TWO_HOURS.ttlMs
        val restarted = GpxShareStaging(root, retention = { settings.current }, clockMs = { created + twoHours - 1 })
        assertThat(restarted.purgeExpired().deleted).isEqualTo(0)
        val expired = GpxShareStaging(root, retention = { settings.current }, clockMs = { created + twoHours })
        assertThat(expired.purgeExpired().deleted).isEqualTo(1)
        assertThat(File(root, name).exists()).isFalse()
    }

    // ---- capacity through the real app -------------------------------------------------------

    @Test
    fun theFiftyFileLimitRefusesAShareWithATypedErrorAndDeletesNothing() {
        val hike = seedHike()
        val filler = GpxShareStaging(root)
        repeat(GpxShareStaging.MAX_ENTRIES) { filler.release(filler.reserve("Filler-$it.gpx", 1L)) }

        assertThat(share.share(hike)).isTrue()
        val failed = runBlocking {
            withTimeout(60_000) { controller.state.first { it is GpxExportState.Failed } } as GpxExportState.Failed
        }

        assertThat(failed.failure).isEqualTo(GpxExportFailure.SHARE_CACHE_FULL)
        assertThat(failed.failure.recovery).contains("clear temporary GPX files")
        assertThat(share.pending.value).isNull()
        assertThat(root.list()!!.size).isEqualTo(50)
    }

    @Test
    fun theRealDeviceReportsUsableSpaceTheShareCheckCanTrust() {
        root.mkdirs()

        assertThat(root.usableSpace).isGreaterThan(GpxShareStaging.FREE_SPACE_MARGIN_BYTES)
    }

    // ---- manual cleanup through the real app -------------------------------------------------

    @Test
    fun clearingRemovesStagedFilesAndTouchesNothingElse() {
        val filler = GpxShareStaging(root)
        val staged = filler.reserve("Walk-2024-06-12.gpx", 5L).also { it.file.writeText("hello"); filler.release(it) }
        val unrelatedCache = File(app.cacheDir, "unrelated-" + System.nanoTime() + ".tmp").apply { writeText("keep") }
        val permanentExport = File(app.filesDir, "permanent-" + System.nanoTime() + ".gpx").apply { writeText("a hike the user saved") }
        extraFiles += listOf(unrelatedCache, permanentExport)

        assertThat(runBlocking { share.temporaryUsage() }).isEqualTo(GpxStorageUsage(fileCount = 1, totalBytes = 5L))
        val result = runBlocking { share.clearTemporaryFiles() }

        assertThat(result.deleted).isEqualTo(1)
        assertThat(result.failed).isEqualTo(0)
        assertThat(staged.file.exists()).isFalse()
        assertThat(runBlocking { share.temporaryUsage() }).isEqualTo(GpxStorageUsage(0, 0L))
        assertThat(unrelatedCache.readText()).isEqualTo("keep")
        assertThat(permanentExport.readText()).isEqualTo("a hike the user saved")
    }

    // ---- symbolic links on a real Android file system ----------------------------------------

    private fun preciousDirectory(): Pair<File, File> {
        val outside = File(app.filesDir, "precious-" + System.nanoTime()).apply { mkdirs() }
        extraFiles += outside
        return outside to File(outside, "hike.gpx").apply { writeText("a hike the user saved") }
    }

    @Test
    fun aLinkInsideTheDirectoryIsRemovedByEveryCleanupAndNeverFollowed() {
        val (outside, precious) = preciousDirectory()
        root.mkdirs()
        val staging = GpxShareStaging(root)
        val cleanups = listOf<() -> Unit>({ staging.purgeExpired() }, { staging.clearAll() }, { runBlocking { share.clearTemporaryFiles() } })
        for (cleanup in cleanups) {
            val link = File(root, "link-" + System.nanoTime())
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            assertThat(Files.isSymbolicLink(link.toPath())).isTrue()

            cleanup()

            assertThat(Files.isSymbolicLink(link.toPath())).isFalse()
            assertThat(link.exists()).isFalse()
            assertThat(precious.readText()).isEqualTo("a hike the user saved")
        }
    }

    @Test
    fun aLinkNestedInAShareDirectoryIsNotFollowedWhenTheShareIsRemoved() {
        val (outside, precious) = preciousDirectory()
        val staging = GpxShareStaging(root)
        val staged = staging.reserve("Walk-2024-06-12.gpx", 1L)
        staged.file.writeText("x")
        Files.createSymbolicLink(File(staged.file.parentFile, "nested").toPath(), outside.toPath())
        staging.release(staged)

        assertThat(staging.clearAll().deleted).isEqualTo(1)

        assertThat(precious.readText()).isEqualTo("a hike the user saved")
        assertThat(staged.file.parentFile!!.exists()).isFalse()
    }

    @Test
    fun aStagingRootThatIsALinkIsNeverListedDeletedFromOrWrittenInto() {
        val (outside, precious) = preciousDirectory()
        val bait = File(outside, "s0-1-looks-ours").apply { mkdirs() }
        root.deleteRecursively()
        Files.createSymbolicLink(root.toPath(), outside.toPath())
        val hike = seedHike()

        assertThat(GpxShareStaging(root).purgeExpired().deleted).isEqualTo(0)
        assertThat(runBlocking { share.clearTemporaryFiles() }.deleted).isEqualTo(0)
        assertThat(share.share(hike)).isTrue()
        val failed = runBlocking {
            withTimeout(60_000) { controller.state.first { it is GpxExportState.Failed } } as GpxExportState.Failed
        }

        assertThat(failed.failure).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
        assertThat(precious.readText()).isEqualTo("a hike the user saved")
        assertThat(bait.exists()).isTrue()
        assertThat(outside.list()!!.toSet()).containsExactly("hike.gpx", "s0-1-looks-ours")
    }

    @Test
    fun theProviderNeverServesAFileThroughALinkThatLeavesItsDirectory() {
        // A link planted inside the shareable directory that points at the Room database.
        val database = app.getDatabasePath("openhikes.db")
        val staging = GpxShareStaging(root)
        val staged = staging.reserve("Leak-2024-06-12.gpx", 1L)
        Files.createSymbolicLink(staged.file.toPath(), database.toPath())

        assertThrows(IllegalArgumentException::class.java) { GpxShareIntents.uriFor(app, staged.file) }

        val crafted = Uri.parse("content://${GpxShareIntents.authority(app)}/gpx_exports/${staged.directoryName}/${staged.fileName}")
        val refused = runCatching { app.contentResolver.openInputStream(crafted)!!.use { it.read() } }.exceptionOrNull()
        assertThat(refused is SecurityException || refused is FileNotFoundException).isTrue()
        staging.delete(staged)
        assertThat(database.exists()).isTrue()
    }
}
