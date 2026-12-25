package app.openhikes

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.database.RoomGpxImportStore
import app.openhikes.core.database.RoomRecordingStore
import app.openhikes.core.database.SessionPoint
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportFileName
import app.openhikes.core.gpx.GpxExportState
import app.openhikes.core.gpx.GpxHikeDraft
import app.openhikes.core.gpx.GpxParseContext
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.gpx.isRunning
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.rust.RustGpxParser
import app.openhikes.feature.library.LibraryTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Per-hike "Share GPX" through the real MainActivity: the button, the real export pipeline (Room,
 * the Rust writer) into the real private cache, the FileProvider URI and the chooser intent that
 * is launched (its result is stubbed with Espresso-Intents, since no test drives the system UI).
 *
 * Opening the chooser is all these tests can say: they do not claim any app received the file.
 * Every hike, session and staged file these tests add is removed again.
 */
@RunWith(AndroidJUnit4::class)
class GpxShareUiInstrumentedTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
    private val resolver: ContentResolver = app.contentResolver
    private val controller get() = app.gpxExportController
    private val stagingRoot = GpxShareIntents.stagingRoot(app)
    private var scenario: ActivityScenario<MainActivity>? = null
    private var intentsInitialized = false
    private val addedIds = mutableListOf<String>()

    @Before
    fun setUp() {
        awaitIdleController()
        controller.acknowledge()
        stagingRoot.deleteRecursively()
    }

    @After
    fun tearDown() {
        scenario?.close()
        awaitIdleController()
        controller.acknowledge()
        if (intentsInitialized) Intents.release()
        runBlocking {
            addedIds.forEach {
                app.database.hikeDao().deleteHikeById(it)
                app.database.recordingDao().deleteSession(it)
            }
        }
        stagingRoot.deleteRecursively()
    }

    private fun awaitIdleController() = runBlocking {
        withTimeout(60_000) { controller.state.first { !it.isRunning } }
    }

    private fun line(count: Int) = List(count) {
        RouteCoordinate(
            latitude = 47.0 + it * 1e-4,
            longitude = 11.0 + it * 1e-4,
            altitudeMeters = 500.0 + it,
            timestampSeconds = 1_700_000_000.0 + it * 5.0,
        )
    }

    private fun seedImported(name: String, points: Int = 6): HikeEntity = runBlocking {
        val id = "ui-share-" + UUID.randomUUID()
        addedIds += id
        RoomGpxImportStore(app.database).insertAll(
            listOf(
                GpxHikeDraft(
                    id = id, name = name, createdAtMs = System.currentTimeMillis() + 60_000, durationSeconds = 25.0,
                    distanceMeters = 50.0, summary = "50 m", description = "Described", author = "Author", keywords = "k1, k2",
                    route = line(points),
                    places = listOf(ImportedPlace(47.0002, 11.0002, "Hut", null, "", "node", 4242L)),
                    photographs = emptyList(),
                ),
            ),
        )
        app.database.hikeDao().getHikeById(id)!!
    }

    private fun seedRecorded(points: Int = 8): HikeEntity = runBlocking {
        val id = "ui-share-" + UUID.randomUUID()
        addedIds += id
        val store = RoomRecordingStore(app.database)
        val startedAt = System.currentTimeMillis() + 60_000
        val route = line(points)
        store.createSession(id, startedAt)
        store.appendPoints(id, RecordingStatus.RECORDING, route.mapIndexed { i, c -> SessionPoint(i, c) }, 40_000, 90.0, route.size)
        store.finalizeSession(id, startedAt + 40_000, 40_000, 90.0, route.size, emptyList())
        app.database.hikeDao().getHikeById(id)!!
    }

    private fun seedEmpty(name: String): HikeEntity = runBlocking {
        val id = "ui-share-" + UUID.randomUUID()
        addedIds += id
        val hike = HikeEntity(id = id, name = name, createdAt = System.currentTimeMillis() + 60_000, summary = "", durationSeconds = 0.0)
        app.database.hikeDao().insertHike(hike)
        hike
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java))
    }

    /** The chooser is answered "cancelled", as when the person dismisses it. */
    private fun stubChooser() {
        Intents.init()
        intentsInitialized = true
        intending(hasAction(Intent.ACTION_CHOOSER)).respondWith(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
    }

    private fun choosers(): List<Intent> = Intents.getIntents().filter { it.action == Intent.ACTION_CHOOSER }

    private fun awaitChoosers(count: Int) {
        compose.waitUntil(30_000) { choosers().size >= count }
    }

    private fun waitForText(text: String, timeoutMs: Long = 30_000) {
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        repeat(4) {
            if (displayed(tag)) return@repeat
            compose.onRoot().performTouchInput { swipeUp(startY = height - 135.dp.toPx(), endY = height * 0.2f, durationMillis = 400) }
            compose.waitForIdle()
        }
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    private fun displayed(tag: String): Boolean = try {
        compose.onNodeWithTag(tag).assertIsDisplayed()
        true
    } catch (_: AssertionError) {
        false
    }

    private fun parse(bytes: ByteArray) =
        RustGpxParser().parse(bytes, GpxParseContext(nowEpochSeconds = 1_800_000_000.0, localUtcOffsetSeconds = 0))

    /** The share intent inside the chooser that was launched. */
    private fun sendIntentOf(chooser: Intent): Intent = chooser.getParcelableExtra(Intent.EXTRA_INTENT)!!

    private fun stagedFiles(): List<File> = stagingRoot.walkTopDown().filter { it.isFile }.toList()

    // ---- the action --------------------------------------------------------------------------

    @Test
    fun shareIsOfferedForAnImportedHikeAndOpensTheChooserWithAReadOnlyUriForTheRustWrittenFile() {
        val hike = seedImported("Thumsee loop")
        stubChooser()
        launch()

        tap(LibraryTestTags.shareButton(hike.id))
        awaitChoosers(1)

        val chooser = choosers().single()
        val send = sendIntentOf(chooser)
        val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertThat(send.type).isEqualTo("application/gpx+xml")
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo(GpxShareIntents.authority(app))
        assertThat(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)

        // The URI resolves through the provider (own app: no grant needed) to the Rust writer's file.
        val bytes = resolver.openInputStream(uri)!!.use { it.readBytes() }
        val track = parse(bytes).tracks.single()
        assertThat(track.name).isEqualTo("Thumsee loop")
        assertThat(track.route).hasSize(6)
        assertThat(track.places.single().osmElementId).isEqualTo(4242L)
        assertThat(stagedFiles().single().name).isEqualTo(GpxExportFileName.of(hike.name, hike.createdAt))
    }

    @Test
    fun shareIsOfferedForARecordedHikeToo() {
        val hike = seedRecorded(points = 9)
        stubChooser()
        launch()

        tap(LibraryTestTags.shareButton(hike.id))
        awaitChoosers(1)

        val uri = sendIntentOf(choosers().single()).getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertThat(parse(resolver.openInputStream(uri)!!.use { it.readBytes() }).tracks.single().route).hasSize(9)
    }

    @Test
    fun noExportedCardAppearsAndTheControllerReturnsToIdleOnceTheChooserIsOpen() {
        val hike = seedImported("Quiet share")
        stubChooser()
        launch()

        tap(LibraryTestTags.shareButton(hike.id))
        awaitChoosers(1)

        compose.waitUntil(10_000) { controller.state.value == GpxExportState.Idle }
        assertThat(compose.onAllNodesWithTag(LibraryTestTags.EXPORT_STATUS).fetchSemanticsNodes()).isEmpty()
        assertThat(compose.onAllNodesWithText("saved to the location you chose", substring = true).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun aHikeWithNoPointsShowsAnActionableErrorOpensNoChooserAndStagesNothing() {
        val hike = seedEmpty("Empty walk")
        stubChooser()
        launch()

        tap(LibraryTestTags.shareButton(hike.id))

        waitForText(GpxExportFailure.NO_POINTS.message)
        waitForText(GpxExportFailure.NO_POINTS.recovery)
        Thread.sleep(500)
        assertThat(choosers()).isEmpty()
        assertThat(stagedFiles()).isEmpty()
    }

    @Test
    fun dismissingAShareErrorReturnsToIdle() {
        val hike = seedEmpty("Empty again")
        stubChooser()
        launch()
        tap(LibraryTestTags.shareButton(hike.id))
        waitForText(GpxExportFailure.NO_POINTS.message)

        compose.onNodeWithTag(LibraryTestTags.EXPORT_DISMISS).performClick()

        compose.waitUntil(5_000) { controller.state.value == GpxExportState.Idle }
    }

    @Test
    fun recreatingTheActivityNeverOpensTheChooserTwice() {
        val hike = seedImported("Recreated share", points = 3_000)
        stubChooser()
        launch()

        tap(LibraryTestTags.shareButton(hike.id))
        scenario!!.recreate()
        awaitChoosers(1)
        scenario!!.recreate()
        Thread.sleep(1_500)

        assertThat(choosers()).hasSize(1)
        assertThat(stagedFiles()).hasSize(1)
    }

    @Test
    fun theOtherLibraryActionsAreStillThereBesideShare() {
        val hike = seedImported("Neighbours")
        stubChooser()
        launch()

        tap(LibraryTestTags.shareButton(hike.id))
        awaitChoosers(1)

        compose.onNodeWithTag(LibraryTestTags.IMPORT_BUTTON).assertIsDisplayed()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(LibraryTestTags.exportButton(hike.id)).fetchSemanticsNodes().isNotEmpty() }
    }
}
