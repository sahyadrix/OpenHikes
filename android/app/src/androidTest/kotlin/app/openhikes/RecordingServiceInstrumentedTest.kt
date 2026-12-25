package app.openhikes

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.location.LocationTrackingService
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingError
import app.openhikes.core.model.RecordingState
import app.openhikes.core.model.RecordingStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The recording on a real device or emulator: the foreground service, Android's LocationManager,
 * the Rust distance engine, Room and the Activity, together.
 *
 * GPS is **simulated** with a `LocationManager` test provider (the position is injected, not
 * received from satellites). This verifies the app's handling of fixes, not receiver quality.
 */
@RunWith(AndroidJUnit4::class)
class RecordingServiceInstrumentedTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
    private val controller get() = app.recordingController
    private val state: RecordingState get() = controller.state.value
    private lateinit var locationManager: LocationManager
    private var mockInstalled = false
    private var lastInjectAt = 0L
    private var baselineSessions = emptySet<String>()

    @Before
    fun setUp() {
        shell("pm grant ${app.packageName} ${Manifest.permission.ACCESS_FINE_LOCATION}")
        shell("pm grant ${app.packageName} ${Manifest.permission.ACCESS_COARSE_LOCATION}")
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        shell("appops set ${app.packageName} android:mock_location allow")

        // A recovered or leftover session would break the premise of every test: start from IDLE.
        runBlocking { controller.restore() }
        if (state.status != RecordingStatus.IDLE) {
            LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_STOP)
            waitFor("leftover session stopped") { state.status == RecordingStatus.IDLE }
        }
        // IDLE is published before the service has unregistered its location listener. A listener
        // still registered here would make this test's "listener is registered" wait pass early.
        waitFor("previous GPS listener released") { !gpsListenerRegistered() }
        baselineSessions = queryIds("SELECT id FROM recording_sessions").toSet()

        locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        @Suppress("DEPRECATION")
        run {
            try { locationManager.removeTestProvider(LocationManager.GPS_PROVIDER) } catch (_: Exception) {}
            locationManager.addTestProvider(
                LocationManager.GPS_PROVIDER, false, false, false, false, true, true, true,
                Criteria.POWER_LOW, Criteria.ACCURACY_FINE,
            )
        }
        locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        mockInstalled = true
    }

    @After
    fun tearDown() {
        if (state.status != RecordingStatus.IDLE) {
            LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_STOP)
            runCatching { waitFor("session stopped") { state.status == RecordingStatus.IDLE } }
        }
        // Do not remove the test provider while the service still listens to it.
        runCatching { waitFor("GPS listener released") { !gpsListenerRegistered() } }
        if (mockInstalled) {
            runCatching { locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false) }
            runCatching { locationManager.removeTestProvider(LocationManager.GPS_PROVIDER) }
        }
        shell("input keyevent KEYCODE_WAKEUP")
        // The hikes these tests created are not the user's: remove them and their points.
        val db = app.database.openHelper.writableDatabase
        for (id in queryIds("SELECT id FROM recording_sessions") - baselineSessions) {
            db.execSQL("DELETE FROM hikes WHERE id = ?", arrayOf(id))
            db.execSQL("DELETE FROM recording_sessions WHERE id = ?", arrayOf(id))
        }
    }

    @Test
    fun startingRecordingRunsAForegroundServiceWithANotification() {
        start()

        assertThat(LocationTrackingService.isRunning).isTrue()
        waitFor("recording notification") { recordingNotificationPresent() }
        val dump = shell("dumpsys activity services ${app.packageName}")
        assertThat(dump).contains("LocationTrackingService")
        assertThat(dump).contains("isForeground=true")
    }

    @Test
    fun injectedFixesAreRecordedAndTheRustEngineMeasuresTheDistance() {
        assertThat(app.geoEngine.isNativeAvailable).isTrue()
        start()
        val fixes = (0..5).map { inject(it) }
        waitFor("six accepted points") { state.acceptedPointCount == 6 }

        val expected = (1..5).sumOf { app.geoEngine.calculateDistance(fixes[it - 1], fixes[it]) }
        assertThat(state.distanceMeters).isWithin(1e-6).of(expected)
        assertThat(state.distanceMeters).isWithin(1.0).of(55.6) // 5 legs of 1e-4 degrees of latitude
        assertThat(state.horizontalAccuracyMeters).isEqualTo(5f)
        assertThat(state.currentLocation).isNotNull()
        assertThat(state.elapsedSeconds).isGreaterThan(5.0)
        assertThat(state.error).isNull()
    }

    @Test
    fun pausingStopsDistanceAndResumingContinuesTheSameSession() {
        start()
        (0..2).forEach { inject(it) }
        waitFor("three points") { state.acceptedPointCount == 3 }
        val sessionId = state.sessionId
        val distance = state.distanceMeters

        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_PAUSE)
        waitFor("paused") { state.status == RecordingStatus.PAUSED }
        val elapsedAtPause = state.elapsedSeconds
        // Location capture is off while paused, so these fixes reach nobody.
        (3..4).forEach { inject(it) }
        Thread.sleep(1500)
        assertThat(state.acceptedPointCount).isEqualTo(3)
        assertThat(state.distanceMeters).isEqualTo(distance)
        assertThat(state.elapsedSeconds).isWithin(0.01).of(elapsedAtPause)

        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_RESUME)
        waitFor("recording again") { state.status == RecordingStatus.RECORDING }
        awaitGpsListener()
        assertThat(state.sessionId).isEqualTo(sessionId)
        // The device has "moved" while paused: the first fix after the resume is a new run.
        (10..12).forEach { inject(it) }
        waitFor("points after resume") { state.acceptedPointCount == 6 }
        assertThat(state.distanceMeters).isGreaterThan(distance)
        // Two legs after the resume; none across the gap.
        assertThat(state.distanceMeters).isWithin(1.0).of(distance + 2 * 11.12)
    }

    @Test
    fun stoppingFinalizesTheSessionStopsTheServiceAndRemovesTheNotification() {
        start()
        (0..2).forEach { inject(it) }
        waitFor("three points") { state.acceptedPointCount == 3 }
        val sessionId = requireNotNull(state.sessionId)

        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_STOP)
        waitFor("idle") { state.status == RecordingStatus.IDLE }
        waitFor("service stopped") { !LocationTrackingService.isRunning }
        waitFor("notification removed") { !recordingNotificationPresent() }

        assertThat(queryIds("SELECT id FROM hikes WHERE id = '$sessionId'")).containsExactly(sessionId)
        assertThat(queryIds("SELECT id FROM recording_sessions WHERE status = 'FINALIZED' AND id = '$sessionId'"))
            .containsExactly(sessionId)
        assertThat(
            queryIds("SELECT session_id FROM recording_points WHERE session_id = '$sessionId'"),
        ).hasSize(3)
        // Nothing left to recover.
        runBlocking { assertThat(controller.restore()).isFalse() }
    }

    @Test
    fun recordingKeepsCapturingWithTheScreenOff() {
        start()
        inject(0)
        waitFor("first point") { state.acceptedPointCount == 1 }

        shell("input keyevent KEYCODE_SLEEP")
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        waitFor("screen off") { !power.isInteractive }
        (1..4).forEach { inject(it) }
        waitFor("points while the screen was off") { state.acceptedPointCount == 5 }
        assertThat(power.isInteractive).isFalse()
        assertThat(state.status).isEqualTo(RecordingStatus.RECORDING)
        assertThat(state.distanceMeters).isGreaterThan(40.0)
    }

    @Test
    fun recordingKeepsCapturingWhileTheActivityIsInTheBackground() {
        start()
        inject(0)
        waitFor("first point") { state.acceptedPointCount == 1 }

        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED) // stopped, not visible
        (1..3).forEach { inject(it) }
        waitFor("points in the background") { state.acceptedPointCount == 4 }

        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Pause").assertIsDisplayed()
        composeTestRule.onNodeWithText("4").assertIsDisplayed()
    }

    @Test
    fun recordingStateSurvivesActivityRecreationAndTheHudReflectsIt() {
        // The user's path: tap Record (permissions are granted), then use the HUD.
        composeTestRule.onNodeWithText("Record").performClick()
        waitFor("recording started from the UI") { state.status == RecordingStatus.RECORDING }
        awaitGpsListener()
        val sessionId = state.sessionId

        (0..2).forEach { inject(it) }
        waitFor("three points") { state.acceptedPointCount == 3 }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Pause").assertIsDisplayed()
        composeTestRule.onNodeWithText("GPS points").assertIsDisplayed()

        composeTestRule.activityRule.scenario.recreate()
        composeTestRule.waitForIdle()
        assertThat(state.status).isEqualTo(RecordingStatus.RECORDING)
        assertThat(state.sessionId).isEqualTo(sessionId)
        assertThat(state.acceptedPointCount).isEqualTo(3)
        composeTestRule.onNodeWithText("Pause").assertIsDisplayed()

        // The recreated Activity is wired to the same session: Pause, Resume, Stop work from it.
        composeTestRule.onNodeWithText("Pause").performClick()
        waitFor("paused from the UI") { state.status == RecordingStatus.PAUSED }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Resume").assertIsDisplayed()
        composeTestRule.onNodeWithText("Resume").performClick()
        waitFor("resumed from the UI") { state.status == RecordingStatus.RECORDING }
        assertThat(state.sessionId).isEqualTo(sessionId)

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Stop").performClick()
        waitFor("stopped from the UI") { state.status == RecordingStatus.IDLE }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()
    }

    @Test
    fun theSystemEndingTheServiceMidRecordingLeavesAResumablePausedSession() {
        start()
        (0..1).forEach { inject(it) }
        waitFor("two points") { state.acceptedPointCount == 2 }
        val sessionId = state.sessionId

        app.stopService(Intent(app, LocationTrackingService::class.java))

        waitFor("paused after service end") { state.status == RecordingStatus.PAUSED }
        assertThat(state.error).isEqualTo(RecordingError.SERVICE_FAILURE)
        assertThat(state.sessionId).isEqualTo(sessionId)
        assertThat(state.acceptedPointCount).isEqualTo(2)

        // The hiker can carry on.
        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_RESUME)
        waitFor("resumed") { state.status == RecordingStatus.RECORDING }
        assertThat(state.error).isNull()
    }

    @Test
    fun invalidTransitionsAreRefused() {
        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_PAUSE)
        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_STOP)
        Thread.sleep(500)
        assertThat(state.status).isEqualTo(RecordingStatus.IDLE)

        start()
        // START while recording must not create a second session.
        val sessionId = state.sessionId
        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_START)
        Thread.sleep(1000)
        assertThat(state.sessionId).isEqualTo(sessionId)
        assertThat(state.status).isEqualTo(RecordingStatus.RECORDING)
    }

    // --- helpers -------------------------------------------------------------------------------

    private fun start() {
        LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_START)
        waitFor("recording started") { state.status == RecordingStatus.RECORDING }
        awaitGpsListener()
    }

    /**
     * Waits until the service has registered its GPS location listener with the system.
     *
     * `RECORDING` is published when the controller starts the session, but the service registers
     * its listener asynchronously afterwards. A test provider's fix is not replayed to listeners
     * registered later, so a fix injected in between is silently lost (`dumpsys location` shows
     * "received location" a few milliseconds before "+registration" and no "delivered"). Waiting
     * for the real registration makes the injection deterministic without a fixed delay.
     */
    private fun awaitGpsListener() = waitFor("service's GPS listener registered") { gpsListenerRegistered() }

    /** True while this app holds a location request on the GPS provider, per `dumpsys location`. */
    private fun gpsListenerRegistered(): Boolean {
        val registration = Regex("""(?m)^\s+\d+/${Regex.escape(app.packageName)}/\w+ Request\[""")
        return registration.containsMatchIn(shell("dumpsys location"))
    }

    /**
     * Injects the GPS fix [index] (1e-4 degrees of latitude, about 11 m, per index; 3 s apart in
     * fix time) and returns its coordinate. Real time is paced above LocationManager's minimum
     * update interval so no fix is coalesced away.
     */
    private fun inject(index: Int): GeoCoordinate {
        val wait = lastInjectAt + 1200 - SystemClock.elapsedRealtime()
        if (wait > 0) Thread.sleep(wait)
        val fixLatitude = 47.0 + index * 1e-4
        val location = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = fixLatitude
            longitude = 11.0
            altitude = 1500.0
            accuracy = 5f
            time = BASE_FIX_TIME_MS + index * 3000L
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        locationManager.setTestProviderLocation(LocationManager.GPS_PROVIDER, location)
        lastInjectAt = SystemClock.elapsedRealtime()
        return GeoCoordinate(fixLatitude, 11.0)
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out waiting for: $what (state=$state)")
    }

    private fun recordingNotificationPresent(): Boolean {
        val manager = app.getSystemService(NotificationManager::class.java)
        return manager.activeNotifications.any { it.id == LocationTrackingService.NOTIFICATION_ID }
    }

    private fun queryIds(sql: String): List<String> =
        app.database.openHelper.readableDatabase.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
    }

    private companion object {
        const val BASE_FIX_TIME_MS = 1_700_000_000_000L
    }
}
