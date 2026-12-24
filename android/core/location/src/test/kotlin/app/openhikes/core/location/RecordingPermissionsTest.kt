package app.openhikes.core.location

import app.openhikes.core.model.RecordingError
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingPermissionsTest {

    @Test
    fun fineLocationAllowsRecordingWhetherOrNotCoarseWasGranted() {
        assertThat(RecordingPermissions.classify(fineGranted = true, coarseGranted = true))
            .isEqualTo(LocationAccess.PRECISE)
        assertThat(RecordingPermissions.classify(fineGranted = true, coarseGranted = false))
            .isEqualTo(LocationAccess.PRECISE)
    }

    @Test
    fun approximateOnlyIsDistinguishedFromDenied() {
        assertThat(RecordingPermissions.classify(fineGranted = false, coarseGranted = true))
            .isEqualTo(LocationAccess.APPROXIMATE_ONLY)
        assertThat(RecordingPermissions.classify(fineGranted = false, coarseGranted = false))
            .isEqualTo(LocationAccess.NONE)
    }

    @Test
    fun onlyPreciseAccessMayStartRecording() {
        assertThat(RecordingPermissions.errorFor(LocationAccess.PRECISE)).isNull()
        assertThat(RecordingPermissions.errorFor(LocationAccess.APPROXIMATE_ONLY))
            .isEqualTo(RecordingError.PERMISSION_DENIED)
        assertThat(RecordingPermissions.errorFor(LocationAccess.NONE)).isEqualTo(RecordingError.PERMISSION_DENIED)
    }

    @Test
    fun notificationPermissionIsRequiredFromAndroid13() {
        assertThat(RecordingPermissions.needsNotificationPermission(sdkInt = 32)).isFalse()
        assertThat(RecordingPermissions.needsNotificationPermission(sdkInt = 33)).isTrue()
        assertThat(RecordingPermissions.needsNotificationPermission(sdkInt = 35)).isTrue()
    }

    @Test
    fun backgroundLocationIsNeverRequested() {
        assertThat(RecordingPermissions.LOCATION_PERMISSIONS.toList()).containsExactly(
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
        )
    }
}
