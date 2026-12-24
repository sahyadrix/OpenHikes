package app.openhikes.core.location

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.model.HikeFormatters
import app.openhikes.core.model.RecordingError
import app.openhikes.core.model.RecordingState
import app.openhikes.core.model.RecordingStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service (type `location`) that keeps GPS capture alive while the app is in the
 * background or the screen is off. It is the executor of the recording, not its owner: all state
 * lives in [RecordingController], which the UI observes directly.
 *
 * Platform limits this design accepts rather than hides:
 * - The service is started only by an explicit user action while the app is visible; Android 12+
 *   forbids starting a location foreground service from the background, so it is never restarted
 *   after the system kills the process ([START_NOT_STICKY]). A killed recording is restored from
 *   the database as PAUSED when the app is next opened.
 * - OEM battery managers may still kill a foreground service; whatever was checkpointed survives.
 * - If the user withdraws the location permission Android ends the process; same recovery path.
 */
class LocationTrackingService : Service() {

    companion object {
        const val CHANNEL_ID = "openhikes_tracking_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "app.openhikes.action.START"
        const val ACTION_PAUSE = "app.openhikes.action.PAUSE"
        const val ACTION_RESUME = "app.openhikes.action.RESUME"
        const val ACTION_STOP = "app.openhikes.action.STOP"

        private const val TAG = "LocationTrackingService"

        private val running = AtomicBoolean(false)

        /** Whether a service instance is, or is about to be, capturing for the controller. */
        val isRunning: Boolean get() = running.get()

        /**
         * Sends a recording command from the UI. START and RESUME need the service (they start
         * location capture); PAUSE and STOP without a live service are applied to the controller
         * directly, which is the case for a session restored after the process ended.
         */
        fun sendCommand(context: Context, action: String) {
            val controller = RecordingRuntime.controller ?: return
            val needsService = action == ACTION_START || action == ACTION_RESUME
            if (!needsService && !running.get()) {
                RecordingRuntime.scope.launch {
                    if (action == ACTION_STOP) controller.stop() else controller.pause()
                }
                return
            }
            // A location foreground service cannot even start without location permission
            // (Android throws), so the denial is reported here, before any service is started.
            if (needsService && RecordingPermissions.locationAccess(context) != LocationAccess.PRECISE) {
                RecordingRuntime.scope.launch { controller.fail(RecordingError.PERMISSION_DENIED) }
                return
            }
            if (needsService) running.set(true)
            val intent = Intent(context, LocationTrackingService::class.java).setAction(action)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // E.g. ForegroundServiceStartNotAllowedException when the app is not visible.
                Log.e(TAG, "Could not start the recording service for $action", e)
                if (needsService) running.set(false)
                RecordingRuntime.scope.launch { controller.fail(RecordingError.SERVICE_FAILURE) }
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commands = Channel<String>(Channel.UNLIMITED)
    private lateinit var locationEngine: LocationEngine
    private var captureJob: Job? = null
    private var tickerJob: Job? = null
    private var notificationJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        locationEngine = LocationEngine(this)
        createNotificationChannel()
        // One consumer, so commands run strictly in the order they were sent.
        serviceScope.launch {
            for (action in commands) handle(action)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running.set(true)
        val controller = RecordingRuntime.controller
        try {
            // A service started with startForegroundService must call startForeground promptly,
            // whatever it is then asked to do.
            enterForeground(controller?.state?.value ?: RecordingState())
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            controller?.let { RecordingRuntime.scope.launch { it.fail(RecordingError.SERVICE_FAILURE) } }
            shutdown()
            return START_NOT_STICKY
        }

        val action = intent?.action
        if (controller == null || action == null) {
            shutdown()
            return START_NOT_STICKY
        }
        observeNotification(controller)
        commands.trySend(action)
        return START_NOT_STICKY
    }

    private suspend fun handle(action: String) {
        val controller = RecordingRuntime.controller ?: return shutdown()
        when (action) {
            ACTION_START -> {
                if (!hasLocationAccess(controller)) return shutdown()
                if (controller.start()) {
                    beginCapture(controller)
                } else if (controller.state.value.status != RecordingStatus.RECORDING) {
                    shutdown()
                }
            }
            ACTION_RESUME -> {
                if (!hasLocationAccess(controller)) return shutdown()
                if (controller.resume()) beginCapture(controller) else if (!controller.state.value.canPause) shutdown()
            }
            ACTION_PAUSE -> {
                if (controller.pause()) endCapture()
            }
            ACTION_STOP -> {
                endCapture()
                if (controller.stop()) shutdown()
            }
            else -> if (controller.state.value.status == RecordingStatus.IDLE) shutdown()
        }
    }

    /** Refuses to capture without precise location; reports the denial through the controller. */
    private suspend fun hasLocationAccess(controller: RecordingController): Boolean {
        if (RecordingPermissions.locationAccess(this) == LocationAccess.PRECISE) return true
        controller.fail(RecordingError.PERMISSION_DENIED)
        return false
    }

    private fun beginCapture(controller: RecordingController) {
        captureJob?.cancel()
        tickerJob?.cancel()
        captureJob = serviceScope.launch {
            try {
                locationEngine.locationEvents().collect { event ->
                    when (event) {
                        is LocationEvent.Fix -> controller.onFix(event.coordinate)
                        is LocationEvent.ProviderEnabledChanged -> controller.onProviderEnabledChanged(event.enabled)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                Log.w(TAG, "Location permission withdrawn while recording", e)
                controller.fail(RecordingError.PERMISSION_REVOKED)
            } catch (e: Exception) {
                Log.e(TAG, "Location capture failed", e)
                controller.fail(RecordingError.SERVICE_FAILURE)
            }
        }
        tickerJob = serviceScope.launch {
            while (isActive && controller.state.value.status == RecordingStatus.RECORDING) {
                delay(1000L)
                controller.onTick()
            }
            // The session was paused from outside (a failure, a revoked permission): GPS must not
            // keep running for a recording that is no longer capturing.
            if (isActive) captureJob?.cancel()
        }
    }

    /** Stops GPS updates (and their battery cost); the session itself is untouched. */
    private fun endCapture() {
        captureJob?.cancel()
        tickerJob?.cancel()
        captureJob = null
        tickerJob = null
    }

    private fun shutdown() {
        endCapture()
        // Before the notification is removed, or a late state change would post it again.
        notificationJob?.cancel()
        notificationJob = null
        running.set(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun observeNotification(controller: RecordingController) {
        if (notificationJob != null) return
        notificationJob = serviceScope.launch {
            controller.state
                .filter { it.status != RecordingStatus.IDLE }
                .map { buildNotificationContent(it) }
                .distinctUntilChanged()
                .collect { (title, text) ->
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, buildNotification(title, text))
                }
        }
    }

    private fun enterForeground(state: RecordingState) {
        val (title, text) = buildNotificationContent(state)
        val notification = buildNotification(title, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotificationContent(state: RecordingState): Pair<String, String> {
        val title = if (state.status == RecordingStatus.PAUSED) "Recording paused" else "Recording hike"
        val stats = "${HikeFormatters.formatDistance(state.distanceMeters)} • " +
            HikeFormatters.formatDuration(state.elapsedSeconds)
        val note = when (state.error) {
            RecordingError.LOCATION_DISABLED -> " • GPS is off"
            RecordingError.NO_GPS_SIGNAL -> " • Waiting for GPS"
            RecordingError.STORAGE_FAILURE -> " • Storage problem"
            null -> if (state.status == RecordingStatus.RECORDING && state.acceptedPointCount == 0) " • Waiting for GPS" else ""
            else -> " • Paused by an error"
        }
        return title to stats + note
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hiking Live Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows live hiking recording status and duration"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running.set(false)
        serviceScope.cancel()
        // If the system ended the service while a session was capturing, the state must not go on
        // claiming that it is. Checkpointed data is kept; the hiker can resume or stop.
        RecordingRuntime.controller?.let { controller ->
            if (controller.state.value.status == RecordingStatus.RECORDING) {
                RecordingRuntime.scope.launch { controller.fail(RecordingError.SERVICE_FAILURE) }
            }
        }
        super.onDestroy()
    }
}
