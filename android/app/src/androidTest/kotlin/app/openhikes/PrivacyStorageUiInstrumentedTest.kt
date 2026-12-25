package app.openhikes

import android.content.Intent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.gpx.GpxExportState
import app.openhikes.core.gpx.GpxRetention
import app.openhikes.core.gpx.GpxShareStaging
import app.openhikes.core.gpx.isRunning
import app.openhikes.feature.library.PrivacyStorageTestTags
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

/**
 * Privacy & Storage → Temporary GPX sharing through the real MainActivity: the entry, the four
 * retention choices, the real usage reading and the confirmed manual cleanup against the real
 * private cache. Unrelated cache files and a permanent export stand-in must survive every clear.
 */
@RunWith(AndroidJUnit4::class)
class PrivacyStorageUiInstrumentedTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
    private val root = GpxShareIntents.stagingRoot(app)
    private val settings get() = app.gpxShareSettings
    private val controller get() = app.gpxExportController
    private var scenario: ActivityScenario<MainActivity>? = null
    private var originalRetention = GpxRetention.DEFAULT
    private val bystanders = mutableListOf<File>()

    @Before
    fun setUp() {
        originalRetention = settings.current
        settings.select(GpxRetention.DEFAULT)
        runBlocking { withTimeout(60_000) { controller.state.first { !it.isRunning } } }
        controller.acknowledge()
        root.deleteRecursively()
    }

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { withTimeout(60_000) { controller.state.first { it == GpxExportState.Idle || !it.isRunning } } }
        settings.select(originalRetention)
        root.deleteRecursively()
        bystanders.forEach { it.deleteRecursively() }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java))
    }

    private fun stageOne(): File {
        val staging = GpxShareStaging(root, retention = { settings.current })
        val staged = staging.reserve("Walk-2024-06-12.gpx", 11L)
        staged.file.writeText("hello world")
        staging.release(staged)
        return staged.file
    }

    private fun bystander(file: File): File {
        file.parentFile!!.mkdirs()
        file.writeText("keep me")
        bystanders += file
        return file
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

    private fun open() {
        tap(PrivacyStorageTestTags.ENTRY)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(PrivacyStorageTestTags.DIALOG).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun selected(option: GpxRetention): Boolean =
        compose.onNodeWithTag(PrivacyStorageTestTags.retention(option)).fetchSemanticsNode()
            .config[SemanticsProperties.Selected]

    @Test
    fun theFourChoicesAreShownAsRadioButtonsWithOneHourSelectedByDefault() {
        launch()
        open()

        GpxRetention.entries.forEach { option ->
            val node = compose.onNodeWithTag(PrivacyStorageTestTags.retention(option)).fetchSemanticsNode()
            assertThat(node.config[SemanticsProperties.Role]).isEqualTo(Role.RadioButton)
        }
        assertThat(GpxRetention.entries.map { it.hours }).containsExactly(1, 2, 4, 8).inOrder()
        waitForText("1 hour (Default)")
        assertThat(selected(GpxRetention.ONE_HOUR)).isTrue()
        assertThat(selected(GpxRetention.TWO_HOURS)).isFalse()
    }

    @Test
    fun choosingARetentionPersistsItAndSaysItAppliesToFutureSharesOnly() {
        launch()
        open()

        compose.onNodeWithTag(PrivacyStorageTestTags.retention(GpxRetention.FOUR_HOURS)).performClick()

        compose.waitUntil(5_000) { selected(GpxRetention.FOUR_HOURS) }
        assertThat(settings.current).isEqualTo(GpxRetention.FOUR_HOURS)
        assertThat(SharedPreferencesGpxRetentionStore(app).read()).isEqualTo(GpxRetention.FOUR_HOURS)
        waitForText("A change applies to files shared from now on.")
    }

    @Test
    fun theFixedCacheLimitsAreNeverShownAsSettings() {
        launch()
        open()
        waitForText("Temporary storage in use")

        assertThat(compose.onAllNodesWithText("256", substring = true).fetchSemanticsNodes()).isEmpty()
        assertThat(compose.onAllNodesWithText("50 files", substring = true).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun usageIsReadFromTheRealCacheAndTheClearButtonIsOffWhenThereIsNothingToClear() {
        launch()
        open()
        waitForText("0 files, 0 bytes")
        compose.onNodeWithTag(PrivacyStorageTestTags.CLEAR).assertIsDisplayed()
        assertThat(compose.onNodeWithTag(PrivacyStorageTestTags.CLEAR).fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)).isTrue()
    }

    @Test
    fun clearingNeedsConfirmationAndCancelKeepsTheFile() {
        val staged = stageOne()
        launch()
        open()
        waitForText("1 file, 11 bytes")

        compose.onNodeWithTag(PrivacyStorageTestTags.CLEAR).performClick()
        compose.onNodeWithTag(PrivacyStorageTestTags.CLEAR_CANCEL).performClick()

        compose.waitForIdle()
        assertThat(staged.exists()).isTrue()
        assertThat(compose.onAllNodesWithTag(PrivacyStorageTestTags.CLEAR_RESULT).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun confirmedClearRemovesTheSharedFilesAndReportsItWithoutTouchingOtherFiles() {
        val staged = stageOne()
        val unrelatedCache = bystander(File(app.cacheDir, "unrelated/keep.txt"))
        val permanent = bystander(File(app.filesDir, "exports/Permanent.gpx"))
        launch()
        open()
        waitForText("1 file, 11 bytes")

        compose.onNodeWithTag(PrivacyStorageTestTags.CLEAR).performClick()
        compose.onNodeWithTag(PrivacyStorageTestTags.CLEAR_CONFIRM).performClick()

        waitForText("Removed 1 temporary GPX file.")
        waitForText("0 files, 0 bytes")
        assertThat(staged.exists()).isFalse()
        assertThat(unrelatedCache.exists()).isTrue()
        assertThat(permanent.exists()).isTrue()
    }
}
