package app.openhikes

import android.app.UiAutomation
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MapLibreStartupInstrumentedTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun applicationInitializesMapLibreOnceWithoutError() {
        val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()

        assertThat(app.isMapLibreInitialized).isTrue()
        assertThat(app.mapLibreInitError).isNull()
        assertThat(MapLibre.hasInstance()).isTrue()

        var firstInstance: MapLibre? = null
        var secondInstance: MapLibre? = null
        composeTestRule.runOnUiThread {
            firstInstance = MapLibre.getInstance(app)
            secondInstance = MapLibre.getInstance(app)
        }
        assertThat(secondInstance).isSameInstanceAs(firstInstance)
    }

    @Test
    fun mainActivityDisplaysMapScreenWithInitializedMapView() {
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()

        var foundMapView: MapView? = null
        composeTestRule.activityRule.scenario.onActivity { activity ->
            foundMapView = findViewOfType(activity.window.decorView, MapView::class.java)
        }

        val mapView = requireNotNull(foundMapView) { "Expected a MapView in MainActivity hierarchy" }
        assertThat(mapView.isDestroyed).isFalse()

        val mapReadyLatch = CountDownLatch(1)
        composeTestRule.runOnUiThread {
            mapView.getMapAsync {
                mapReadyLatch.countDown()
            }
        }

        assertThat(mapReadyLatch.await(15, TimeUnit.SECONDS)).isTrue()
        composeTestRule.activityRule.scenario.onActivity {
            assertThat(mapView.width).isGreaterThan(0)
            assertThat(mapView.height).isGreaterThan(0)
        }
    }

    @Test
    fun mapViewSurvivesBackgroundForegroundTransitions() {
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()

        val scenario = composeTestRule.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()

        var mapViewAfterResume: MapView? = null
        scenario.onActivity { activity ->
            mapViewAfterResume = findViewOfType(activity.window.decorView, MapView::class.java)
        }
        assertThat(mapViewAfterResume).isNotNull()
        assertThat(mapViewAfterResume!!.isDestroyed).isFalse()
    }

    @Test
    fun mapViewSurvivesActivityRecreationWithoutCrash() {
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()

        val scenario = composeTestRule.activityRule.scenario
        var initialMapView: MapView? = null
        scenario.onActivity { activity ->
            initialMapView = findViewOfType(activity.window.decorView, MapView::class.java)
        }
        assertThat(initialMapView).isNotNull()

        scenario.recreate()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Record").assertIsDisplayed()
        assertThat(MapLibre.hasInstance()).isTrue()

        var recreatedMapView: MapView? = null
        scenario.onActivity { activity ->
            recreatedMapView = findViewOfType(activity.window.decorView, MapView::class.java)
        }
        assertThat(recreatedMapView).isNotNull()
        assertThat(recreatedMapView).isNotSameInstanceAs(initialMapView)
        assertThat(recreatedMapView!!.isDestroyed).isFalse()
    }

    @Test
    fun twoFingerPinchChangesCameraZoomAndMapStaysInteractive() {
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()

        var mapView: MapView? = null
        composeTestRule.activityRule.scenario.onActivity { activity ->
            mapView = findViewOfType(activity.window.decorView, MapView::class.java)
        }
        val view = requireNotNull(mapView) { "Expected a MapView in MainActivity hierarchy" }

        var map: MapLibreMap? = null
        val styleLoaded = CountDownLatch(1)
        composeTestRule.runOnUiThread {
            view.getMapAsync { readyMap ->
                map = readyMap
                readyMap.getStyle { styleLoaded.countDown() }
            }
        }
        assertThat(styleLoaded.await(30, TimeUnit.SECONDS)).isTrue()
        val readyMap = requireNotNull(map)

        fun zoom(): Double {
            var z = Double.NaN
            composeTestRule.runOnUiThread { z = readyMap.cameraPosition.zoom }
            return z
        }

        val location = IntArray(2)
        composeTestRule.runOnUiThread { view.getLocationOnScreen(location) }
        val centerX = location[0] + view.width / 2f
        val centerY = location[1] + view.height * 0.35f

        val zoomBefore = zoom()

        // Fingers move apart (pinch out): the camera must zoom in.
        pinch(centerX, centerY, startHalfSpan = 60f, endHalfSpan = 360f)
        composeTestRule.waitForIdle()
        Thread.sleep(SETTLE_MS)
        val zoomAfterPinchOut = zoom()
        assertThat(zoomAfterPinchOut).isGreaterThan(zoomBefore + MIN_ZOOM_DELTA)

        // Fingers move together (pinch in): the camera must zoom out.
        pinch(centerX, centerY, startHalfSpan = 360f, endHalfSpan = 60f)
        composeTestRule.waitForIdle()
        Thread.sleep(SETTLE_MS)
        val zoomAfterPinchIn = zoom()
        Log.i(TAG, "pinch zoom: before=$zoomBefore afterPinchOut=$zoomAfterPinchOut afterPinchIn=$zoomAfterPinchIn")
        assertThat(zoomAfterPinchIn).isLessThan(zoomAfterPinchOut - MIN_ZOOM_DELTA)

        // The map is still interactive: a one-finger drag moves the camera target.
        var targetBefore: Double = Double.NaN
        composeTestRule.runOnUiThread { targetBefore = readyMap.cameraPosition.target?.longitude ?: Double.NaN }
        drag(centerX + 250f, centerY, centerX - 250f, centerY)
        composeTestRule.waitForIdle()
        Thread.sleep(SETTLE_MS)
        var targetAfter: Double = Double.NaN
        composeTestRule.runOnUiThread { targetAfter = readyMap.cameraPosition.target?.longitude ?: Double.NaN }
        assertThat(targetAfter).isNotEqualTo(targetBefore)

        composeTestRule.onNodeWithText("Record").assertIsDisplayed()
        assertThat(view.isDestroyed).isFalse()
    }

    @Test
    fun cameraIsRestoredAfterActivityRecreation() {
        val (_, map) = awaitStyledMap()
        val before = setCamera(map, TEST_CAMERA)
        assertThat(before.zoom).isWithin(CAMERA_ZOOM_TOLERANCE).of(TEST_CAMERA.zoom)

        composeTestRule.activityRule.scenario.recreate()

        val (view, restoredMap) = awaitStyledMap()
        assertCameraRestored(before, readCamera(restoredMap))
        assertMapStillInteractive(view, restoredMap)
    }

    @Test
    fun cameraIsRestoredAfterRepeatedActivityRecreation() {
        val (_, map) = awaitStyledMap()
        val before = setCamera(map, TEST_CAMERA)

        repeat(3) {
            composeTestRule.activityRule.scenario.recreate()
            val (_, restoredMap) = awaitStyledMap()
            assertCameraRestored(before, readCamera(restoredMap))
            assertThat(mapViewCount()).isEqualTo(1)
        }
    }

    @Test
    fun cameraIsPreservedAcrossBackgroundForeground() {
        val (_, map) = awaitStyledMap()
        val before = setCamera(map, TEST_CAMERA)

        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        val (view, resumedMap) = awaitStyledMap()
        assertCameraRestored(before, readCamera(resumedMap))
        assertMapStillInteractive(view, resumedMap)
    }

    @Test
    fun cameraIsPreservedAcrossOrientationChangesAndRecreationInLandscape() {
        val (_, portraitMap) = awaitStyledMap()
        val portraitCamera = setCamera(portraitMap, TEST_CAMERA)

        // Portrait -> landscape: MainActivity switches layout branch, so the MapView is rebuilt.
        setRotation(UiAutomation.ROTATION_FREEZE_90)
        val (landscapeView, landscapeMap) = awaitStyledMap()
        assertCameraRestored(portraitCamera, readCamera(landscapeMap))
        assertThat(mapViewCount()).isEqualTo(1)

        // Recreate while in landscape with a different camera.
        val landscapeCamera = setCamera(landscapeMap, TEST_CAMERA_LANDSCAPE)
        composeTestRule.activityRule.scenario.recreate()
        val (recreatedView, recreatedMap) = awaitStyledMap()
        assertCameraRestored(landscapeCamera, readCamera(recreatedMap))
        assertMapStillInteractive(recreatedView, recreatedMap)
        assertThat(landscapeView.isDestroyed || landscapeView !== recreatedView).isTrue()

        // Landscape -> portrait.
        val afterInteraction = readCamera(recreatedMap)
        setRotation(UiAutomation.ROTATION_FREEZE_0)
        val (backView, backMap) = awaitStyledMap()
        assertCameraRestored(afterInteraction, readCamera(backMap))
        assertMapStillInteractive(backView, backMap)
    }



    /**
     * Injects a genuine two-pointer gesture through the instrumentation input pipeline.
     *
     * MapLibre ignores a scale gesture slower than `maplibre_minimum_scale_speed` (0.6dp/ms),
     * judged from the event timestamps. Injecting each event takes tens of milliseconds, so the
     * events are stamped [EVENT_INTERVAL_MS] apart to model a normal finger speed.
     */
    private fun pinch(cx: Float, cy: Float, startHalfSpan: Float, endHalfSpan: Float) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis() - (PINCH_STEPS + 3) * EVENT_INTERVAL_MS
        var eventIndex = 0

        fun send(action: Int, span: Float, pointerCount: Int) {
            val properties = Array(pointerCount) { id ->
                MotionEvent.PointerProperties().apply {
                    this.id = id
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(pointerCount) { id ->
                MotionEvent.PointerCoords().apply {
                    x = if (id == 0) cx - span else cx + span
                    y = cy
                    pressure = 1f
                    size = 1f
                }
            }
            val event = MotionEvent.obtain(
                downTime, downTime + eventIndex++ * EVENT_INTERVAL_MS, action, pointerCount, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            instrumentation.sendPointerSync(event)
            event.recycle()
        }

        send(MotionEvent.ACTION_DOWN, startHalfSpan, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), startHalfSpan, 2)
        for (step in 1..PINCH_STEPS) {
            val span = startHalfSpan + (endHalfSpan - startHalfSpan) * step / PINCH_STEPS
            send(MotionEvent.ACTION_MOVE, span, 2)
            Thread.sleep(STEP_DELAY_MS)
        }
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), endHalfSpan, 2)
        send(MotionEvent.ACTION_UP, endHalfSpan, 1)
    }

    private fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()

        fun send(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
        }

        send(MotionEvent.ACTION_DOWN, fromX, fromY)
        for (step in 1..PINCH_STEPS) {
            send(
                MotionEvent.ACTION_MOVE,
                fromX + (toX - fromX) * step / PINCH_STEPS,
                fromY + (toY - fromY) * step / PINCH_STEPS,
            )
            Thread.sleep(STEP_DELAY_MS)
        }
        send(MotionEvent.ACTION_UP, toX, toY)
    }

    private fun <T : View> findViewOfType(root: View, targetClass: Class<T>): T? {
        if (targetClass.isInstance(root)) {
            return targetClass.cast(root)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val match = findViewOfType(root.getChildAt(i), targetClass)
                if (match != null) return match
            }
        }
        return null
    }

    private data class Camera(
        val lat: Double,
        val lng: Double,
        val zoom: Double,
        val bearing: Double,
        val tilt: Double,
    )

    private fun countViewsOfType(root: View, targetClass: Class<out View>): Int {
        var count = if (targetClass.isInstance(root)) 1 else 0
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) count += countViewsOfType(root.getChildAt(i), targetClass)
        }
        return count
    }

    private fun mapViewCount(): Int {
        var count = -1
        composeTestRule.activityRule.scenario.onActivity { count = countViewsOfType(it.window.decorView, MapView::class.java) }
        return count
    }

    /** Waits for the current Activity to host a live MapView and for its map and style to be ready. */
    private fun awaitStyledMap(): Pair<MapView, MapLibreMap> {
        composeTestRule.waitForIdle()
        val deadline = SystemClock.uptimeMillis() + READY_TIMEOUT_MS
        var view: MapView? = null
        while (view == null && SystemClock.uptimeMillis() < deadline) {
            composeTestRule.activityRule.scenario.onActivity {
                view = findViewOfType(it.window.decorView, MapView::class.java)?.takeUnless { v -> v.isDestroyed }
            }
            if (view == null) Thread.sleep(100)
        }
        val mapView = requireNotNull(view) { "Expected a live MapView in MainActivity hierarchy" }

        var map: MapLibreMap? = null
        val styleLoaded = CountDownLatch(1)
        composeTestRule.runOnUiThread {
            mapView.getMapAsync { readyMap ->
                map = readyMap
                readyMap.getStyle { styleLoaded.countDown() }
            }
        }
        assertThat(styleLoaded.await(READY_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue()
        return mapView to requireNotNull(map)
    }

    private fun readCamera(map: MapLibreMap): Camera {
        var camera: Camera? = null
        composeTestRule.runOnUiThread {
            val p = map.cameraPosition
            camera = Camera(p.target!!.latitude, p.target!!.longitude, p.zoom, p.bearing, p.tilt)
        }
        return requireNotNull(camera)
    }

    /** Moves the camera to [target] and returns the camera MapLibre actually reports afterwards. */
    private fun setCamera(map: MapLibreMap, target: Camera): Camera {
        composeTestRule.runOnUiThread {
            map.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(target.lat, target.lng))
                        .zoom(target.zoom)
                        .bearing(target.bearing)
                        .tilt(target.tilt)
                        .build(),
                ),
            )
        }
        return readCamera(map)
    }

    private fun assertCameraRestored(expected: Camera, actual: Camera) {
        // A reset camera is the MapLibre default (0,0 at zoom ~0.56); fail loudly if so.
        assertThat(actual.zoom).isGreaterThan(expected.zoom - 1.0)
        assertThat(actual.lat).isWithin(CAMERA_LATLNG_TOLERANCE).of(expected.lat)
        assertThat(actual.lng).isWithin(CAMERA_LATLNG_TOLERANCE).of(expected.lng)
        assertThat(actual.zoom).isWithin(CAMERA_ZOOM_TOLERANCE).of(expected.zoom)
        assertThat(actual.bearing).isWithin(CAMERA_ANGLE_TOLERANCE).of(expected.bearing)
        assertThat(actual.tilt).isWithin(CAMERA_ANGLE_TOLERANCE).of(expected.tilt)
    }

    private fun assertMapStillInteractive(view: MapView, map: MapLibreMap) {
        assertThat(view.isDestroyed).isFalse()
        assertThat(mapViewCount()).isEqualTo(1)
        val location = IntArray(2)
        composeTestRule.runOnUiThread { view.getLocationOnScreen(location) }
        val centerX = location[0] + view.width / 2f
        val centerY = location[1] + view.height * 0.35f
        val before = readCamera(map)
        drag(centerX + 250f, centerY, centerX - 250f, centerY)
        composeTestRule.waitForIdle()
        Thread.sleep(SETTLE_MS)
        val after = readCamera(map)
        assertThat(after.lng).isNotEqualTo(before.lng)
    }

    private fun setRotation(rotation: Int) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(rotation)
        // Wait until the Activity reports the matching orientation, then let Compose settle.
        val wantLandscape = rotation == UiAutomation.ROTATION_FREEZE_90 || rotation == UiAutomation.ROTATION_FREEZE_270
        val deadline = SystemClock.uptimeMillis() + READY_TIMEOUT_MS
        var landscape = !wantLandscape
        while (landscape != wantLandscape && SystemClock.uptimeMillis() < deadline) {
            composeTestRule.activityRule.scenario.onActivity {
                landscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            if (landscape != wantLandscape) Thread.sleep(100)
        }
        assertThat(landscape).isEqualTo(wantLandscape)
        composeTestRule.waitForIdle()
    }

    @After
    fun restorePortraitRotation() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.apply {
            setRotation(UiAutomation.ROTATION_FREEZE_0)
            setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }


    private companion object {
        const val TAG = "PinchTest"
        const val PINCH_STEPS = 25
        const val STEP_DELAY_MS = 20L
        const val EVENT_INTERVAL_MS = 10L
        const val SETTLE_MS = 800L
        const val MIN_ZOOM_DELTA = 0.5
        const val READY_TIMEOUT_MS = 30_000L
        const val CAMERA_LATLNG_TOLERANCE = 1e-4
        const val CAMERA_ZOOM_TOLERANCE = 1e-3
        const val CAMERA_ANGLE_TOLERANCE = 0.1
        val TEST_CAMERA = Camera(lat = 47.0, lng = 8.0, zoom = 6.5, bearing = 45.0, tilt = 30.0)
        val TEST_CAMERA_LANDSCAPE = Camera(lat = -33.5, lng = 151.2, zoom = 4.25, bearing = 120.0, tilt = 15.0)
    }
}
