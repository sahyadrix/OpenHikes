package app.openhikes

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.location.LocationAccess
import app.openhikes.core.location.LocationTrackingService
import app.openhikes.core.location.RecordingPermissions
import app.openhikes.core.model.RecordingError
import app.openhikes.core.model.RecordingStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Recording without location permission. Revoking a granted permission ends the app's process, so
 * this cannot revoke it itself: it is run after `adb shell pm revoke app.openhikes
 * android.permission.ACCESS_FINE_LOCATION` (and COARSE) and is skipped when the permission is held.
 */
@RunWith(AndroidJUnit4::class)
class RecordingPermissionDeniedInstrumentedTest {

    @Test
    fun startWithoutLocationPermissionIsRefusedAndNothingIsRecorded() {
        val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
        assumeTrue(
            "Run with the location permission revoked (see class comment)",
            RecordingPermissions.locationAccess(app) == LocationAccess.NONE,
        )

        ActivityScenario.launch(MainActivity::class.java).use {
            LocationTrackingService.sendCommand(app, LocationTrackingService.ACTION_START)

            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (app.recordingController.state.value.error == null && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(100)
            }
            val state = app.recordingController.state.value
            assertThat(state.error).isEqualTo(RecordingError.PERMISSION_DENIED)
            assertThat(state.status).isEqualTo(RecordingStatus.IDLE)
            assertThat(state.acceptedPointCount).isEqualTo(0)
            assertThat(state.sessionId).isNull()
            Thread.sleep(500)
            assertThat(LocationTrackingService.isRunning).isFalse()
        }
    }
}
