package app.openhikes.core.location

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.openhikes.core.model.AutoPauseWatch
import app.openhikes.core.model.HikeFormatters
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrackJournal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Android Foreground Service for live GPS tracking and crash-resilient recording.
 */
class LocationTrackingService : Service() {

    companion object {
        const val CHANNEL_ID = "openhikes_tracking_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "app.openhikes.action.START"
        const val ACTION_PAUSE = "app.openhikes.action.PAUSE"
        const val ACTION_RESUME = "app.openhikes.action.RESUME"
        const val ACTION_STOP = "app.openhikes.action.STOP"

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

        private val _activeHikeId = MutableStateFlow<String?>(null)
        val activeHikeId: StateFlow<String?> = _activeHikeId.asStateFlow()

        private val _elapsedSeconds = MutableStateFlow(0.0)
        val elapsedSeconds: StateFlow<Double> = _elapsedSeconds.asStateFlow()

        private val _distanceMeters = MutableStateFlow(0.0)
        val distanceMeters: StateFlow<Double> = _distanceMeters.asStateFlow()
    }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private lateinit var locationEngine: LocationEngine
    private var trackJournal: TrackJournal? = null
    private val autoPauseWatch = AutoPauseWatch()
    private var trackingJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        locationEngine = LocationEngine(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val hikeId = intent.getStringExtra("hike_id") ?: "active_recording"
                startTracking(hikeId)
            }
            ACTION_STOP -> stopTracking()
        }
        return START_STICKY
    }

    private fun startTracking(hikeId: String) {
        _isRecording.value = true
        _activeHikeId.value = hikeId

        val journalFile = File(filesDir, "journals/$hikeId.bin")
        trackJournal = TrackJournal(journalFile)

        val notification = buildNotification(0.0, 0.0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        trackingJob?.cancel()
        trackingJob = serviceScope.launch {
            locationEngine.locationUpdates().collect { coord ->
                autoPauseWatch.evaluate(coord)
                trackJournal?.appendFix(coord)
                // Update live stats in StateFlows
            }
        }
    }

    private fun stopTracking() {
        trackingJob?.cancel()
        _isRecording.value = false
        _activeHikeId.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(distanceMeters: Double, seconds: Double): Notification {
        val distStr = HikeFormatters.formatDistance(distanceMeters)
        val timeStr = HikeFormatters.formatDuration(seconds)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Recording Hike")
            .setContentText("$distStr • $timeStr")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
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
        serviceScope.cancel()
        super.onDestroy()
    }
}
