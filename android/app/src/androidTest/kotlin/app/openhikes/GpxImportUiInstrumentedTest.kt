package app.openhikes

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.espresso.intent.matcher.IntentMatchers.hasExtra
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.gpx.GpxImportFailure
import app.openhikes.core.gpx.GpxImportState
import app.openhikes.core.gpx.isRunning
import app.openhikes.feature.library.LibraryTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * GPX import through the real MainActivity: the Import GPX control, the Storage Access Framework
 * document picker (its result is stubbed with Espresso-Intents, since no test can drive the system
 * UI), progress and failure feedback, Activity recreation, and incoming ACTION_SEND shares and
 * ACTION_VIEW opens.
 *
 * Parsing is the real Rust library and persistence is the app's real Room database; every hike
 * these tests add is removed again, and the user's other hikes are never touched.
 */
@RunWith(AndroidJUnit4::class)
class GpxImportUiInstrumentedTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
    private val controller get() = app.gpxImportController
    private var scenario: ActivityScenario<MainActivity>? = null
    private var hikesBefore: Set<String> = emptySet()
    private var intentsInitialized = false

    private fun allHikes(): List<HikeEntity> = runBlocking { app.database.hikeDao().getAllHikes().first() }

    @Before
    fun setUp() {
        awaitIdleController()
        controller.acknowledge()
        hikesBefore = allHikes().map { it.id }.toSet()
    }

    @After
    fun tearDown() {
        scenario?.close()
        awaitIdleController()
        controller.acknowledge()
        if (intentsInitialized) Intents.release()
        // Remove only what the test added.
        runBlocking {
            allHikes().filter { it.id !in hikesBefore }.forEach { app.database.hikeDao().deleteHikeById(it.id) }
        }
    }

    private fun awaitIdleController() = runBlocking {
        withTimeout(30_000) { controller.state.first { !it.isRunning } }
    }

    private fun added(): List<HikeEntity> = allHikes().filter { it.id !in hikesBefore }

    private fun launch(intent: Intent? = null) {
        val launchIntent = intent ?: Intent(app, MainActivity::class.java)
        scenario = ActivityScenario.launch(launchIntent)
    }

    private fun stubPicker(result: Uri?) {
        Intents.init()
        intentsInitialized = true
        val response = if (result == null) {
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        } else {
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(result))
        }
        intending(hasAction(Intent.ACTION_OPEN_DOCUMENT)).respondWith(response)
    }

    private fun waitForText(text: String, timeoutMs: Long = 30_000) {
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tapImport() {
        compose.onNodeWithTag(LibraryTestTags.IMPORT_BUTTON).assertIsDisplayed().assertIsEnabled().performClick()
    }

    /** The real path of a share to an open app: the system delivers it to the singleTop Activity as onNewIntent. */
    private fun deliverToRunningApp(intent: Intent) {
        scenario!!.onActivity { it.startActivity(Intent(intent)) }
    }

    private fun shareIntent(uri: Uri?, type: String = "application/gpx+xml") =
        Intent(app, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            this.type = type
            if (uri != null) putExtra(Intent.EXTRA_STREAM, uri)
        }

    // region document picker

    @Test
    fun theImportActionIsVisibleAndOpensTheSystemDocumentPickerWithGpxTypes() {
        stubPicker(null)
        launch()

        tapImport()

        intended(
            allOf(
                hasAction(Intent.ACTION_OPEN_DOCUMENT),
                hasExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("application/gpx+xml", "application/xml", "text/xml", "application/octet-stream"),
                ),
            ),
        )
    }

    @Test
    fun dismissingThePickerCreatesNoRecordAndSaysSo() {
        stubPicker(null)
        launch()

        tapImport()

        waitForText("Import cancelled")
        assertThat(controller.state.value).isEqualTo(GpxImportState.Cancelled)
        assertThat(added()).isEmpty()
        compose.onNodeWithTag(LibraryTestTags.IMPORT_DISMISS).performClick()
        compose.waitUntil(5_000) { controller.state.value == GpxImportState.Idle }
    }

    @Test
    fun aPickedGpxFileIsImportedAndShownInTheLibraryWithItsStatistics() {
        stubPicker(TestGpxProvider.asset("real/ThumseeTwoDays.gpx"))
        launch()

        tapImport()

        waitForText("Imported 2 hikes")
        val imported = added()
        assertThat(imported.map { it.name }).containsExactly("Thumsee Day 1", "Thumsee Day 2")
        assertThat(imported.all { it.distanceMeters != null && it.distanceMeters!! > 400.0 }).isTrue()
        // The names and the distance appear in the library list and in the result card.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Thumsee Day 2", substring = true).fetchSemanticsNodes().size >= 2
        }
        compose.onNodeWithTag(LibraryTestTags.IMPORT_STATUS).assertIsDisplayed()
    }

    @Test
    fun importLeavesEveryExistingHikeUnchanged() {
        val existing = HikeEntity(id = "ui-test-existing", name = "My earlier walk", createdAt = 1L, summary = "3 km", durationSeconds = 90.0)
        runBlocking { app.database.hikeDao().insertHike(existing) }
        try {
            stubPicker(TestGpxProvider.asset("real/ThumseeLoopFast.gpx"))
            launch()
            tapImport()
            waitForText("Imported 1 hike")

            assertThat(runBlocking { app.database.hikeDao().getHikeById(existing.id) }).isEqualTo(existing)
        } finally {
            runBlocking { app.database.hikeDao().deleteHikeById(existing.id) }
        }
    }

    @Test
    fun aMalformedFileShowsAnActionableErrorAndStoresNothing() {
        stubPicker(TestGpxProvider.asset("hostile/truncated_mid_tag.gpx"))
        launch()

        tapImport()

        waitForText(GpxImportFailure.UNREADABLE.message)
        waitForText(GpxImportFailure.UNREADABLE.recovery)
        assertThat(added()).isEmpty()
    }

    @Test
    fun anOversizedFileShowsTheSizeErrorAndStoresNothing() {
        stubPicker(TestGpxProvider.bytes(33L * 1024 * 1024, "nosize=1"))
        launch()

        tapImport()

        waitForText(GpxImportFailure.TOO_LARGE.message)
        assertThat(added()).isEmpty()
    }

    @Test
    fun aRevokedDocumentShowsAnAccessError() {
        stubPicker(TestGpxProvider.asset("real/ThumseeTwoDays.gpx", "revoked=1"))
        launch()

        tapImport()

        waitForText(GpxImportFailure.ACCESS_DENIED.message)
        assertThat(added()).isEmpty()
    }

    @Test
    fun cancellingARunningImportFromTheUiLeavesNoRecord() {
        stubPicker(TestGpxProvider.asset("real/ThumseeTwoDays.gpx", "delay=5000"))
        launch()

        tapImport()
        waitForText("Reading GPX file")
        compose.onNodeWithTag(LibraryTestTags.IMPORT_CANCEL).performClick()

        waitForText("Import cancelled")
        assertThat(added()).isEmpty()
    }

    // endregion

    // region Activity recreation

    @Test
    fun recreatingTheActivityDuringAnImportNeitherStopsNorRepeatsIt() {
        stubPicker(TestGpxProvider.asset("real/ThumseeTwoDays.gpx", "delay=2500"))
        launch()

        tapImport()
        waitForText("Reading GPX file")
        scenario!!.recreate()

        waitForText("Imported 2 hikes")
        // Give a duplicate import time to show up if recreation had started one.
        Thread.sleep(1_500)
        assertThat(added()).hasSize(2)
    }

    @Test
    fun recreatingTheActivityAfterTheImportKeepsTheResultAndDoesNotImportAgain() {
        stubPicker(TestGpxProvider.asset("real/ThumseeLoopFast.gpx"))
        launch()
        tapImport()
        waitForText("Imported 1 hike")

        scenario!!.recreate()

        waitForText("Imported 1 hike")
        Thread.sleep(1_000)
        assertThat(added()).hasSize(1)
    }

    // endregion

    // region incoming shares

    @Test
    fun aSharedGpxFileIsImportedWhenTheAppIsStartedByTheShare() {
        launch(shareIntent(TestGpxProvider.asset("real/ThumseeTwoDays.gpx")))

        waitForText("Imported 2 hikes")
        assertThat(added().map { it.name }).containsExactly("Thumsee Day 1", "Thumsee Day 2")
    }

    @Test
    fun aShareIsNotImportedAgainWhenTheActivityIsRecreated() {
        launch(shareIntent(TestGpxProvider.asset("real/ThumseeLoopFast.gpx")))
        waitForText("Imported 1 hike")

        scenario!!.recreate()
        scenario!!.recreate()

        Thread.sleep(1_500)
        assertThat(added()).hasSize(1)
    }

    @Test
    fun aShareArrivingWhileTheAppIsOpenIsImported() {
        launch()
        val second = shareIntent(TestGpxProvider.asset("real/ThumseeLoopFast.gpx"), "application/octet-stream")

        deliverToRunningApp(second)

        waitForText("Imported 1 hike")
        assertThat(added()).hasSize(1)
    }

    @Test
    fun providersThatLabelGpxAsXmlOrOctetStreamAreAccepted() {
        for ((index, type) in listOf("application/xml", "text/xml", "application/octet-stream").withIndex()) {
            if (index == 0) launch()
            awaitIdleController()
            controller.acknowledge()
            val intent = shareIntent(TestGpxProvider.asset("synthetic/loop.gpx"), type)
            deliverToRunningApp(intent)
            compose.waitUntil(30_000) { added().size == index + 1 }
        }
        assertThat(added()).hasSize(3)
    }

    @Test
    fun aSharedFileThatIsNotGpxFailsSafelyWhateverItsMimeType() {
        launch(shareIntent(TestGpxProvider.asset("hostile/not_text.bin"), "application/octet-stream"))

        waitForText(GpxImportFailure.UNREADABLE.message)
        assertThat(added()).isEmpty()
    }

    @Test
    fun aSharedFileUriIsNeverRead() {
        launch(shareIntent(Uri.parse("file:///data/data/app.openhikes/databases/openhikes.db")))

        Thread.sleep(1_000)
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
        assertThat(added()).isEmpty()
    }

    @Test
    fun aShareWithNoStreamIsIgnoredWithoutCrashing() {
        launch(shareIntent(null))

        Thread.sleep(500)
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
        assertThat(added()).isEmpty()
    }

    @Test
    fun normalStartupIsUnaffected() {
        launch()
        compose.onNodeWithTag(LibraryTestTags.IMPORT_BUTTON).assertIsDisplayed()
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
    }

    // endregion

    // region ACTION_VIEW (a file manager opening a GPX)

    private fun viewIntent(uri: Uri?, type: String? = "application/gpx+xml") =
        Intent(app, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            if (uri != null) setDataAndType(uri, type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    @Test
    fun aGpxOpenedFromAFileManagerIsImportedWhenTheAppIsStartedByIt() {
        launch(viewIntent(TestGpxProvider.asset("real/ThumseeTwoDays.gpx")))

        waitForText("Imported 2 hikes")
        assertThat(added().map { it.name }).containsExactly("Thumsee Day 1", "Thumsee Day 2")
    }

    @Test
    fun aViewIsNotImportedAgainWhenTheActivityIsRecreated() {
        launch(viewIntent(TestGpxProvider.asset("real/ThumseeLoopFast.gpx")))
        waitForText("Imported 1 hike")

        scenario!!.recreate()
        scenario!!.recreate()

        Thread.sleep(1_500)
        assertThat(added()).hasSize(1)
    }

    @Test
    fun aViewArrivingWhileTheAppIsOpenIsImported() {
        launch()

        deliverToRunningApp(viewIntent(TestGpxProvider.asset("real/ThumseeLoopFast.gpx"), "application/octet-stream"))

        waitForText("Imported 1 hike")
        assertThat(added()).hasSize(1)
    }

    @Test
    fun aViewOfAnIntentReplayedFromRecentsIsNotAnotherImport() {
        launch(
            viewIntent(TestGpxProvider.asset("real/ThumseeLoopFast.gpx"))
                .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY),
        )

        Thread.sleep(1_500)
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
        assertThat(added()).isEmpty()
    }

    @Test
    fun viewedFilesLabelledAsXmlOrOctetStreamAreAccepted() {
        for ((index, type) in listOf("application/xml", "text/xml", "application/octet-stream").withIndex()) {
            if (index == 0) launch()
            awaitIdleController()
            controller.acknowledge()
            deliverToRunningApp(viewIntent(TestGpxProvider.asset("synthetic/loop.gpx"), type))
            compose.waitUntil(30_000) { added().size == index + 1 }
        }
        assertThat(added()).hasSize(3)
    }

    @Test
    fun aViewedFileThatIsNotGpxIsRefusedByTheRustParserWhateverItsMimeType() {
        launch(viewIntent(TestGpxProvider.asset("hostile/not_text.bin"), "application/gpx+xml"))

        waitForText(GpxImportFailure.UNREADABLE.message)
        assertThat(added()).isEmpty()
    }

    @Test
    fun aViewedMalformedGpxStoresNothing() {
        launch(viewIntent(TestGpxProvider.asset("hostile/truncated_mid_tag.gpx")))

        waitForText(GpxImportFailure.UNREADABLE.message)
        assertThat(added()).isEmpty()
    }

    @Test
    fun aViewWhoseUriPermissionWasRevokedShowsAnAccessError() {
        launch(viewIntent(TestGpxProvider.asset("real/ThumseeTwoDays.gpx", "revoked=1")))

        waitForText(GpxImportFailure.ACCESS_DENIED.message)
        assertThat(added()).isEmpty()
    }

    @Test
    fun aViewedFileUriIsNeverRead() {
        launch(viewIntent(Uri.parse("file:///data/data/app.openhikes/databases/openhikes.db")))

        Thread.sleep(1_000)
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
        assertThat(added()).isEmpty()
    }

    @Test
    fun aViewWithNoDataIsIgnoredWithoutCrashing() {
        launch(viewIntent(null))

        Thread.sleep(500)
        assertThat(controller.state.value).isEqualTo(GpxImportState.Idle)
        assertThat(added()).isEmpty()
    }

    @Test
    fun theManifestOffersGpxViewForContentUrisOnly() {
        val pm = app.packageManager
        fun handlers(uri: Uri, type: String) = pm.queryIntentActivities(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).setPackage(app.packageName),
            0,
        ).map { it.activityInfo.name }

        for (type in listOf("application/gpx+xml", "application/xml", "text/xml", "application/octet-stream")) {
            assertThat(handlers(TestGpxProvider.asset("synthetic/loop.gpx"), type))
                .contains(MainActivity::class.java.name)
        }
        assertThat(handlers(Uri.parse("file:///sdcard/Download/track.gpx"), "application/gpx+xml")).isEmpty()
        assertThat(handlers(TestGpxProvider.asset("synthetic/loop.gpx"), "image/png")).isEmpty()
    }

    @Test
    fun noStoragePermissionIsRequested() {
        @Suppress("DEPRECATION")
        val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toList()

        assertThat(requested).containsNoneOf(
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
        )
    }

    // endregion

}
