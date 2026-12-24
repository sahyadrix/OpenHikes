package app.openhikes

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.designsystem.OpenHikesTheme
import app.openhikes.core.designsystem.ThemeMode
import app.openhikes.core.designsystem.liquidGlass
import app.openhikes.core.location.LocationAccess
import app.openhikes.core.location.LocationTrackingService
import app.openhikes.core.location.RecordingPermissions
import app.openhikes.core.location.RecordingRuntime
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingError
import app.openhikes.core.model.RecordingStatus
import app.openhikes.feature.library.LibraryScreen
import app.openhikes.feature.map.MapScreen
import app.openhikes.feature.recorder.RecorderHud
import app.openhikes.feature.recorder.userMessage
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as OpenHikesApplication
        val geoRepository = app.geoRepository
        val recordingController = app.recordingController

        setContent {
            val context = LocalContext.current
            val windowSizeClass = calculateWindowSizeClass(this)
            val isExpanded = windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded

            var themeMode by remember { mutableStateOf(ThemeMode.GLASS) }
            // The recording lives in the process-wide controller, so this is the same session after
            // an Activity recreation, and after returning from the background.
            val recording by recordingController.state.collectAsState()
            val referenceDistance by geoRepository.lastCalculatedDistance.collectAsState()

            var hikes by remember { mutableStateOf<List<HikeEntity>>(emptyList()) }
            val db = app.database

            // The command waiting for permissions, kept across the permission dialogs and recreation.
            var pendingCommand by rememberSaveable { mutableStateOf<String?>(null) }
            var permissionProblem by remember { mutableStateOf<LocationAccess?>(null) }
            var canRetryPermission by remember { mutableStateOf(false) }
            var deniedCommand by remember { mutableStateOf(LocationTrackingService.ACTION_START) }
            var notificationAsked by rememberSaveable { mutableStateOf(false) }

            fun send(command: String) {
                pendingCommand = null
                LocationTrackingService.sendCommand(context, command)
            }

            val notificationLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (!granted) {
                    Toast.makeText(
                        context,
                        "Notifications are off, so the recording notification won’t be shown. Recording still works.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                pendingCommand?.let { send(it) }
            }

            fun continueAfterLocation(command: String) {
                if (!RecordingPermissions.isNotificationAllowed(context) && !notificationAsked) {
                    notificationAsked = true
                    pendingCommand = command
                    notificationLauncher.launch(RecordingPermissions.NOTIFICATION_PERMISSION)
                } else {
                    send(command)
                }
            }

            val locationLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { result ->
                val access = RecordingPermissions.classify(
                    fineGranted = result[android.Manifest.permission.ACCESS_FINE_LOCATION] == true,
                    coarseGranted = result[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
                )
                val command = pendingCommand
                if (access == LocationAccess.PRECISE && command != null) {
                    continueAfterLocation(command)
                } else {
                    command?.let { deniedCommand = it }
                    pendingCommand = null
                    canRetryPermission = shouldShowRequestPermissionRationale(
                        android.Manifest.permission.ACCESS_FINE_LOCATION
                    ) || access == LocationAccess.APPROXIMATE_ONLY
                    permissionProblem = access
                }
            }

            fun requestRecording(command: String) {
                if (RecordingPermissions.locationAccess(context) == LocationAccess.PRECISE) {
                    continueAfterLocation(command)
                } else {
                    pendingCommand = command
                    locationLauncher.launch(RecordingPermissions.LOCATION_PERMISSIONS)
                }
            }

            LaunchedEffect(Unit) {
                db.hikeDao().getAllHikes().collectLatest {
                    hikes = it
                }
            }

            LaunchedEffect(Unit) {
                // Execute deterministic geographic calculation via Rust core -> UniFFI -> GeoEngine -> State
                geoRepository.calculateDistance(REFERENCE_START, REFERENCE_END)
            }

            // A failed start has no HUD to show it in.
            LaunchedEffect(recording.error, recording.status) {
                val error = recording.error
                if (error != null && recording.status == RecordingStatus.IDLE) {
                    Toast.makeText(context, error.userMessage(), Toast.LENGTH_LONG).show()
                }
            }

            val recordingHud: @Composable (Modifier) -> Unit = { hudModifier ->
                if (recording.status != RecordingStatus.IDLE) {
                    val waitingForFix = recording.status == RecordingStatus.RECORDING &&
                        recording.acceptedPointCount == 0 && recording.error == null
                    RecorderHud(
                        distanceMeters = recording.distanceMeters,
                        durationSeconds = recording.elapsedSeconds,
                        isPaused = recording.status == RecordingStatus.PAUSED,
                        onPauseResume = {
                            if (recording.canResume) {
                                requestRecording(LocationTrackingService.ACTION_RESUME)
                            } else if (recording.canPause) {
                                send(LocationTrackingService.ACTION_PAUSE)
                            }
                        },
                        onStop = { send(LocationTrackingService.ACTION_STOP) },
                        modifier = hudModifier,
                        acceptedPoints = recording.acceptedPointCount,
                        accuracyMeters = recording.horizontalAccuracyMeters,
                        message = recording.error?.userMessage()
                            ?: "Recovered recording — resume or stop it.".takeIf { recording.isRecovered }
                            ?: "Waiting for GPS fix…".takeIf { waitingForFix }
                    )
                }
            }

            OpenHikesTheme(themeMode = themeMode) {
                permissionProblem?.let { access ->
                    AlertDialog(
                        onDismissRequest = { permissionProblem = null },
                        title = { Text("Location permission needed") },
                        text = {
                            Text(
                                if (access == LocationAccess.APPROXIMATE_ONLY) {
                                    "Only approximate location was allowed. Recording a hike needs precise " +
                                        "location. Allow “Precise” in the permission prompt or in Settings."
                                } else {
                                    "OpenHikes needs precise location to record your hike. Recording only " +
                                        "runs after you tap Record, and the app keeps showing a notification while it does."
                                }
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                permissionProblem = null
                                if (canRetryPermission) {
                                    pendingCommand = deniedCommand
                                    locationLauncher.launch(RecordingPermissions.LOCATION_PERMISSIONS)
                                } else {
                                    openAppSettings()
                                }
                            }) { Text(if (canRetryPermission) "Try again" else "Open Settings") }
                        },
                        dismissButton = {
                            TextButton(onClick = { permissionProblem = null }) { Text("Not now") }
                        }
                    )
                }

                Scaffold { innerPadding ->
                    if (isExpanded) {
                        // Tablet / Wide Landscape Side Panel Layout (MapSidePanel)
                        Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                            Box(modifier = Modifier.weight(1.2f).fillMaxHeight()) {
                                MapScreen(
                                    onStartRecording = { requestRecording(LocationTrackingService.ACTION_START) },
                                    isRecordingActive = recording.status != RecordingStatus.IDLE
                                )
                                recordingHud(Modifier.fillMaxWidth())
                            }
                            Box(
                                modifier = Modifier
                                    .weight(0.8f)
                                    .fillMaxHeight()
                                    .liquidGlass(shape = RoundedCornerShape(0.dp))
                            ) {
                                LibraryScreen(
                                    hikes = hikes,
                                    onSelectHike = {}
                                )
                            }
                        }
                    } else {
                        // Phone Portrait Bottom Sheet Layout (MapSheet)
                        val bottomSheetScaffoldState = rememberBottomSheetScaffoldState()

                        BottomSheetScaffold(
                            scaffoldState = bottomSheetScaffoldState,
                            sheetContent = {
                                Box(modifier = Modifier.fillMaxHeight(0.6f)) {
                                    LibraryScreen(
                                        hikes = hikes,
                                        onSelectHike = {}
                                    )
                                }
                            },
                            sheetPeekHeight = 160.dp,
                            modifier = Modifier.padding(innerPadding)
                        ) { sheetPadding ->
                            // The padding keeps the Record button above the peeking sheet.
                            Box(modifier = Modifier.fillMaxSize().padding(sheetPadding)) {
                                MapScreen(
                                    onStartRecording = { requestRecording(LocationTrackingService.ACTION_START) },
                                    isRecordingActive = recording.status != RecordingStatus.IDLE
                                )
                                recordingHud(Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Permissions can be withdrawn while the app is away. Android normally ends the process
        // when that happens; this covers the case where it does not.
        val controller = RecordingRuntime.controller ?: return
        if (controller.state.value.status == RecordingStatus.RECORDING &&
            RecordingPermissions.locationAccess(this) != LocationAccess.PRECISE
        ) {
            RecordingRuntime.scope.launch { controller.fail(RecordingError.PERMISSION_REVOKED) }
        }
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        )
    }

    companion object {
        /** Reference landmark start coordinate (Koenigssee trailhead). */
        val REFERENCE_START = GeoCoordinate(47.5858, 12.9892)

        /** Reference landmark destination coordinate (Rinnkendlsteig). */
        val REFERENCE_END = GeoCoordinate(47.5458, 12.9692)
    }
}
