package app.openhikes.core.location

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-wide access to the recording, shared by the Activity and the foreground service.
 *
 * [LocationTrackingService] can be created by the system into a process that has no Activity, so it
 * cannot be handed its collaborators; the Application installs the [controller] in `onCreate`,
 * before any component of the process runs.
 */
object RecordingRuntime {
    @Volatile
    var controller: RecordingController? = null

    /** Lives as long as the process: work that must outlast the service or an Activity. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
