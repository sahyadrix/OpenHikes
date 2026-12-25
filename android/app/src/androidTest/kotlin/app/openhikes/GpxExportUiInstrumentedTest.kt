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
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.espresso.intent.matcher.IntentMatchers.hasExtra
import androidx.test.espresso.intent.matcher.IntentMatchers.hasType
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
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Per-hike "Export GPX…" through the real MainActivity: the button, the Storage Access Framework
 * CreateDocument picker (its result is stubbed with Espresso-Intents, since no test can drive the
 * system UI), progress, success and failure feedback, cancellation and Activity recreation.
 *
 * Rows come from the app's real Room database; the exported file goes through the real Rust writer
 * and the real ContentResolver sink into a provider in the test APK, and is read back with the real
 * Rust parser. Every hike and session these tests add is removed again.
 */
@RunWith(AndroidJUnit4::class)
class GpxExportUiInstrumentedTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
    private val resolver: ContentResolver = app.contentResolver
    private val controller get() = app.gpxExportController
    private var scenario: ActivityScenario<MainActivity>? = null
    private var intentsInitialized = false
    private val addedIds = mutableListOf<String>()

    @Before
    fun setUp() {
        awaitIdleController()
        controller.acknowledge()
        resolver.call(TestGpxSinkProvider.doc("x"), "reset", null, null)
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
        resolver.call(TestGpxSinkProvider.doc("x"), "reset", null, null)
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

    /** Newest first in the library, so the row is at the top of the list. */
    private fun seedImported(name: String, points: Int = 6): HikeEntity = runBlocking {
        val id = "ui-export-" + UUID.randomUUID()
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
        val id = "ui-export-" + UUID.randomUUID()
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
        val id = "ui-export-" + UUID.randomUUID()
        addedIds += id
        val hike = HikeEntity(id = id, name = name, createdAt = System.currentTimeMillis() + 60_000, summary = "", durationSeconds = 0.0)
        app.database.hikeDao().insertHike(hike)
        hike
    }

    private fun allHikes(): List<HikeEntity> = runBlocking { app.database.hikeDao().getAllHikes().first() }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java))
    }

    private fun stubPicker(result: Uri?) {
        Intents.init()
        intentsInitialized = true
        val response = if (result == null) {
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        } else {
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(result))
        }
        intending(hasAction(Intent.ACTION_CREATE_DOCUMENT)).respondWith(response)
    }

    private fun waitForText(text: String, timeoutMs: Long = 30_000) {
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The phone layout rests with the list below the fold; drag the sheet up until the row is on screen. */
    private fun tapExport(hike: HikeEntity) {
        val tag = LibraryTestTags.exportButton(hike.id)
        awaitRow(tag)
        repeat(4) {
            if (compose.onAllNodesWithTagDisplayed(tag)) return@repeat
            compose.onRoot().performTouchInput { swipeUp(startY = height - 135.dp.toPx(), endY = height * 0.2f, durationMillis = 400) }
            compose.waitForIdle()
        }
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    /** Waits until Room's list has reached the Activity and the hike row is composed. */
    private fun awaitRow(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTagDisplayed(tag: String): Boolean = try {
        onNodeWithTag(tag).assertIsDisplayed()
        true
    } catch (_: AssertionError) {
        false
    }

    private fun expectedName(hike: HikeEntity) = GpxExportFileName.of(hike.name, hike.createdAt)

    private fun parse(bytes: ByteArray) =
        RustGpxParser().parse(bytes, GpxParseContext(nowEpochSeconds = 1_800_000_000.0, localUtcOffsetSeconds = 0))

    // ---- the picker --------------------------------------------------------------------------

    @Test
    fun exportIsOfferedForAnImportedHikeAndOpensCreateDocumentWithTheDeterministicName() {
        val hike = seedImported("Thumsee loop")
        stubPicker(null)
        launch()

        tapExport(hike)

        intended(
            allOf(
                hasAction(Intent.ACTION_CREATE_DOCUMENT),
                hasType("application/gpx+xml"),
                hasExtra(Intent.EXTRA_TITLE, expectedName(hike)),
            ),
        )
    }

    @Test
    fun exportIsOfferedForARecordedHikeToo() {
        val hike = seedRecorded()
        stubPicker(null)
        launch()

        tapExport(hike)

        intended(allOf(hasAction(Intent.ACTION_CREATE_DOCUMENT), hasExtra(Intent.EXTRA_TITLE, expectedName(hike))))
    }

    @Test
    fun theSuggestedNameIsAFileNameNotAPath() {
        val hike = seedImported("a/b\\c:d*e")
        stubPicker(null)
        launch()

        tapExport(hike)

        val name = expectedName(hike)
        assertThat(name).endsWith(".gpx")
        assertThat(name).doesNotContainMatch("[/\\\\:*]")
        intended(hasExtra(Intent.EXTRA_TITLE, name))
    }

    @Test
    fun dismissingThePickerExportsNothingAndLeavesTheControllerIdle() {
        val hike = seedImported("Cancelled walk")
        stubPicker(null)
        launch()

        tapExport(hike)

        compose.waitForIdle()
        Thread.sleep(800)
        assertThat(controller.state.value).isEqualTo(GpxExportState.Idle)
        // No document was ever created, so there is nothing to clean up.
    }

    // ---- successful exports ------------------------------------------------------------------

    @Test
    fun anImportedHikeIsWrittenToThePickedDocumentAndReadsBackWithItsPlaceAndProvenance() {
        val hike = seedImported("Written walk")
        val doc = SinkDoc(resolver)
        stubPicker(doc.uri)
        launch()

        tapExport(hike)

        waitForText("Exported")
        compose.onNodeWithTag(LibraryTestTags.EXPORT_STATUS).assertIsDisplayed()
        val parsed = parse(doc.bytes).tracks.single()
        assertThat(parsed.name).isEqualTo("Written walk")
        assertThat(parsed.description).isEqualTo("Described")
        assertThat(parsed.route).hasSize(6)
        assertThat(parsed.places.single().osmElementId).isEqualTo(4242L)
        assertThat(controller.state.value).isInstanceOf(GpxExportState.Completed::class.java)
    }

    @Test
    fun aRecordedHikeIsWrittenToThePickedDocumentAndReadsBack() {
        val hike = seedRecorded(points = 9)
        val doc = SinkDoc(resolver)
        stubPicker(doc.uri)
        launch()

        tapExport(hike)

        waitForText("Exported")
        assertThat(parse(doc.bytes).tracks.single().route).hasSize(9)
    }

    @Test
    fun dismissingTheResultCardReturnsTheControllerToIdle() {
        val hike = seedImported("Dismissed card")
        stubPicker(SinkDoc(resolver).uri)
        launch()
        tapExport(hike)
        waitForText("Exported")

        compose.onNodeWithTag(LibraryTestTags.EXPORT_DISMISS).performClick()

        compose.waitUntil(5_000) { controller.state.value == GpxExportState.Idle }
    }

    // ---- failures ----------------------------------------------------------------------------

    @Test
    fun aHikeWithNoPointsShowsAnActionableErrorAndLeavesNoFile() {
        val hike = seedEmpty("Empty walk")
        val doc = SinkDoc(resolver)
        stubPicker(doc.uri)
        launch()

        tapExport(hike)

        waitForText(GpxExportFailure.NO_POINTS.message)
        waitForText(GpxExportFailure.NO_POINTS.recovery)
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aDestinationThatRefusesWritesShowsAnAccessError() {
        val hike = seedImported("Refused walk")
        val doc = SinkDoc(resolver, "readonly=1")
        stubPicker(doc.uri)
        launch()

        tapExport(hike)

        waitForText(GpxExportFailure.ACCESS_DENIED.message)
        assertThat(doc.length).isAtMost(0L)
    }

    @Test
    fun aWriteFailureIsReportedHonestlyIncludingThePossiblePartialFile() {
        val hike = seedImported("Broken write", points = 6_000)
        val doc = SinkDoc(resolver, "failafter=20000&nodelete=1")
        stubPicker(doc.uri)
        launch()

        tapExport(hike)

        waitForText(GpxExportFailure.WRITE_FAILED.message)
        waitForText("If a partial file was left at the destination, delete it.")
        // This provider cannot delete, so the partial file really is there: the card did not lie.
        assertThat(doc.exists).isTrue()
    }

    // ---- state, recreation and double taps ---------------------------------------------------

    @Test
    fun progressIsVisibleWhileExportingAndCancelLeavesNoFile() {
        val hike = seedImported("Cancelled export", points = 3_000)
        val doc = SinkDoc(resolver, "delay=8000")
        stubPicker(doc.uri)
        launch()

        tapExport(hike)
        waitForText("Writing GPX file")
        compose.onNodeWithTag(LibraryTestTags.EXPORT_CANCEL).performClick()

        waitForText("Export cancelled")
        compose.waitUntil(30_000) { controller.state.value == GpxExportState.Cancelled }
        // The write was blocked before a byte went out, so the empty placeholder is ours to remove.
        compose.waitUntil(30_000) { !doc.exists }
    }

    @Test
    fun recreatingTheActivityDuringAnExportNeitherStopsNorRepeatsIt() {
        val hike = seedImported("Recreated export", points = 3_000)
        val doc = SinkDoc(resolver, "delay=2500")
        stubPicker(doc.uri)
        launch()

        tapExport(hike)
        waitForText("Writing GPX file")
        scenario!!.recreate()

        waitForText("Exported")
        Thread.sleep(1_000)
        assertThat(parse(doc.bytes).tracks.single().route).hasSize(3_000)
        // The picker was opened once; recreation did not launch it or start a second export.
        intended(hasAction(Intent.ACTION_CREATE_DOCUMENT), Intents.times(1))
    }

    @Test
    fun aSecondExportCannotStartWhileOneIsRunning() {
        val hike = seedImported("Busy export", points = 3_000)
        val doc = SinkDoc(resolver, "delay=3000")
        stubPicker(doc.uri)
        launch()

        tapExport(hike)
        waitForText("Writing GPX file")
        runCatching { tapExport(hike) }

        waitForText("Exported")
        intended(hasAction(Intent.ACTION_CREATE_DOCUMENT), Intents.times(1))
    }


    @Test
    fun theLibraryStillShowsAndImportStillWorksAlongsideExport() {
        val hike = seedImported("Neighbour")
        stubPicker(null)
        launch()

        compose.onNodeWithTag(LibraryTestTags.IMPORT_BUTTON).assertIsDisplayed()
        tapExport(hike)
        compose.onNodeWithTag(LibraryTestTags.IMPORT_BUTTON).assertIsDisplayed()
    }
}
