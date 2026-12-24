package app.openhikes.core.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.openhikes.core.model.RecordingError

/** What the user has allowed for location. */
enum class LocationAccess {
    /** Precise location: GPS recording can run. */
    PRECISE,

    /** Only approximate location: too coarse to record a track, and GPS cannot be used. */
    APPROXIMATE_ONLY,

    NONE,
}

/**
 * Runtime permission rules for recording. Background location is deliberately not requested: the
 * session is always started by the user while the app is visible, and a foreground service of type
 * `location` keeps receiving fixes after the app is backgrounded or the screen is off.
 */
object RecordingPermissions {

    /** Requested together, as Android 12+ requires, so the user may choose precise or approximate. */
    val LOCATION_PERMISSIONS: Array<String> = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    const val NOTIFICATION_PERMISSION: String = "android.permission.POST_NOTIFICATIONS"

    fun classify(fineGranted: Boolean, coarseGranted: Boolean): LocationAccess = when {
        fineGranted -> LocationAccess.PRECISE
        coarseGranted -> LocationAccess.APPROXIMATE_ONLY
        else -> LocationAccess.NONE
    }

    fun locationAccess(context: Context): LocationAccess = classify(
        fineGranted = isGranted(context, Manifest.permission.ACCESS_FINE_LOCATION),
        coarseGranted = isGranted(context, Manifest.permission.ACCESS_COARSE_LOCATION),
    )

    /** Notifications need a runtime permission from Android 13 (API 33). */
    fun needsNotificationPermission(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= 33

    /** Whether the recording notification can be shown. Recording still works without it. */
    fun isNotificationAllowed(context: Context): Boolean =
        !needsNotificationPermission() || isGranted(context, NOTIFICATION_PERMISSION)

    /** The error to report when [access] does not allow recording, or `null` when it does. */
    fun errorFor(access: LocationAccess): RecordingError? =
        if (access == LocationAccess.PRECISE) null else RecordingError.PERMISSION_DENIED

    private fun isGranted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
