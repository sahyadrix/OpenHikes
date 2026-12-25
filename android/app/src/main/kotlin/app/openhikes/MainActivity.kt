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
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.designsystem.OpenHikesTheme
import app.openhikes.core.designsystem.ThemeMode
import app.openhikes.core.designsystem.liquidGlass
import app.openhikes.core.gpx.GpxExportFileName
import app.openhikes.core.gpx.GpxExportState
import app.openhikes.core.gpx.GpxImportState
import app.openhikes.core.gpx.GpxStorageUsage
import app.openhikes.core.gpx.isRunning
import app.openhikes.core.location.LocationAccess
import app.openhikes.core.location.LocationTrackingService
import app.openhikes.core.location.RecordingPermissions
import app.openhikes.core.location.RecordingRuntime
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingError
import app.openhikes.core.model.RecordingStatus
import app.openhikes.feature.library.LibraryScreen
import app.openhikes.feature.library.TemporaryGpxCleanupOutcome
import app.openhikes.feature.library.TemporaryGpxSharingDialog
import app.openhikes.feature.library.toOutcome
import app.openhikes.feature.map.MapScreen
import app.openhikes.feature.recorder.RecorderHud
import app.openhikes.feature.recorder.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** True once the intent that started this Activity has been acted on; saved, so recreation does not repeat it. */
    private var launchIntentHandled = false

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as OpenHikesApplication
        val geoRepository = app.geoRepository
        val recordingController = app.recordingController
        val gpxImportController = app.gpxImportController
        val gpxExportController = app.gpxExportController
        val gpxShare = app.gpxShare
        val gpxShareSettings = app.gpxShareSettings

        launchIntentHandled = savedInstanceState?.getBoolean(STATE_LAUNCH_INTENT_HANDLED) == true
        if (!launchIntentHandled) {
            launchIntentHandled = true
            // Reopening the task from Recents replays the original intent; that is not a new request.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                handleIncomingGpx(intent)
            }
        }

        setContent {
            val context = LocalContext.current
            val windowSizeClass = calculateWindowSizeClass(this)
            val isExpanded = windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded

            var themeMode by remember { mutableStateOf(ThemeMode.GLASS) }
            // The recording lives in the process-wide controller, so this is the same session after
            // an Activity recreation, and after returning from the background.
            val recording by recordingController.state.collectAsState()
            val referenceDistance by geoRepository.lastCalculatedDistance.collectAsState()

            val db = app.database
            val hikesFlow = remember(db) { db.hikeDao().getAllHikes() }
            val hikes by hikesFlow.collectAsState(
                initial = emptyList(),
                context = Dispatchers.Main.immediate
            )
            val importState by gpxImportController.state.collectAsState()

            // The Storage Access Framework picker: no storage permission, a content:// URI back.
            val gpxPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri == null) {
                    gpxImportController.selectionCancelled()
                } else if (!gpxImportController.start(ContentResolverGpxSource(context.contentResolver, uri))) {
                    Toast.makeText(context, IMPORT_BUSY, Toast.LENGTH_SHORT).show()
                }
            }
            val onImportGpx: () -> Unit = {
                if (gpxImportController.beginSelection()) {
                    gpxPicker.launch(GPX_MIME_TYPES)
                }
            }

            // Export: the person picks where the file goes (Storage Access Framework, no permission),
            // and the chosen hike is kept across the picker and an Activity recreation. The export
            // itself runs in the process-wide controller, never in this Activity.
            val exportState by gpxExportController.state.collectAsState()
            var exportHikeId by rememberSaveable { mutableStateOf<String?>(null) }
            val exportPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument(GPX_EXPORT_MIME_TYPE)
            ) { uri ->
                val hikeId = exportHikeId
                exportHikeId = null
                when {
                    uri == null -> Toast.makeText(context, EXPORT_CANCELLED, Toast.LENGTH_SHORT).show()
                    hikeId == null -> Toast.makeText(context, EXPORT_LOST_HIKE, Toast.LENGTH_LONG).show()
                    // The application context's resolver: the export outlives this Activity.
                    !gpxShare.startDocumentExport(hikeId, ContentResolverGpxSink(app.contentResolver, uri)) ->
                        Toast.makeText(context, EXPORT_BUSY, Toast.LENGTH_SHORT).show()
                    else -> Unit
                }
            }
            val onExportGpx: (String) -> Unit = { hikeId ->
                val hike = hikes.firstOrNull { it.id == hikeId }
                if (hike != null && exportHikeId == null && !exportState.isRunning) {
                    exportHikeId = hikeId
                    exportPicker.launch(GpxExportFileName.of(hike.name, hike.createdAt))
                }
            }

            // Share GPX: the same export pipeline into the private cache, then the system Sharesheet.
            val sharing by gpxShare.sharing.collectAsState()
            val onShareGpx: (String) -> Unit = { hikeId ->
                if (hikes.any { it.id == hikeId } && exportHikeId == null && !exportState.isRunning) {
                    if (!gpxShare.share(hikeId)) Toast.makeText(context, EXPORT_BUSY, Toast.LENGTH_SHORT).show()
                }
            }
            // The staged file is handed over exactly once (take), and only once the Activity is
            // started, so a recreation or a background finish cannot open the chooser twice or unseen.
            val pendingShare by gpxShare.pending.collectAsState()
            LaunchedEffect(pendingShare) {
                if (pendingShare == null) return@LaunchedEffect
                lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                val staged = gpxShare.take() ?: return@LaunchedEffect
                // Opening the chooser is all this knows: nothing reports what the receiving app does with the file.
                when (GpxShareIntents.launch(this@MainActivity, staged)) {
                    GpxShareOutcome.CHOOSER_OPENED -> Unit
                    GpxShareOutcome.NO_RECIPIENT -> {
                        gpxShare.discard(staged)
                        Toast.makeText(context, SHARE_NO_RECIPIENT, Toast.LENGTH_LONG).show()
                    }
                    GpxShareOutcome.FAILED -> {
                        gpxShare.discard(staged)
                        Toast.makeText(context, SHARE_FAILED, Toast.LENGTH_LONG).show()
                    }
                }
                gpxExportController.acknowledge()
            }

            // Privacy & Storage: how long shared GPX files are kept, what they use, and clearing them.
            var showPrivacyStorage by rememberSaveable { mutableStateOf(false) }
            val shareRetention by gpxShareSettings.retention.collectAsState()
            var temporaryUsage by remember { mutableStateOf<GpxStorageUsage?>(null) }
            var cleanupOutcome by remember { mutableStateOf<TemporaryGpxCleanupOutcome?>(null) }
            val storageScope = rememberCoroutineScope()
            LaunchedEffect(showPrivacyStorage) {
                if (showPrivacyStorage) {
                    cleanupOutcome = null
                    temporaryUsage = null
                    temporaryUsage = gpxShare.temporaryUsage()
                }
            }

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
                if (showPrivacyStorage) {
                    TemporaryGpxSharingDialog(
                        retention = shareRetention,
                        onRetentionSelected = { gpxShareSettings.select(it) },
                        usage = temporaryUsage,
                        cleanupOutcome = cleanupOutcome,
                        onClear = {
                            storageScope.launch {
                                cleanupOutcome = gpxShare.clearTemporaryFiles().toOutcome()
                                temporaryUsage = gpxShare.temporaryUsage()
                            }
                        },
                        onDismiss = { showPrivacyStorage = false }
                    )
                }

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
                                    onSelectHike = {},
                                    importState = importState,
                                    onImportGpx = onImportGpx,
                                    onCancelImport = { gpxImportController.cancel() },
                                    onDismissImport = { gpxImportController.acknowledge() },
                                    exportState = exportState,
                                    exportEnabled = exportHikeId == null,
                                    onExportGpx = onExportGpx,
                                    onCancelExport = { gpxExportController.cancel() },
                                    onDismissExport = { gpxExportController.acknowledge() },
                                    sharing = sharing,
                                    onShareGpx = onShareGpx,
                                    onOpenPrivacyStorage = { showPrivacyStorage = true }
                                )
                            }
                        }
                    } else {
                        // Phone Portrait Bottom Sheet Layout (MapSheet)
                        val bottomSheetScaffoldState = rememberBottomSheetScaffoldState()

                        // The result card is a row of the library list, which a peeking sheet hides.
                        // Open the sheet when an import starts or ends so its progress and outcome are seen.
                        val importFeedbackKey = when {
                            importState.isRunning -> "running"
                            importState is GpxImportState.Completed -> "completed"
                            importState is GpxImportState.Failed -> "failed"
                            importState == GpxImportState.Cancelled -> "cancelled"
                            else -> null
                        }
                        LaunchedEffect(importFeedbackKey) {
                            if (importFeedbackKey != null) bottomSheetScaffoldState.bottomSheetState.expand()
                        }
                        // Same for the export's progress card.
                        val exportFeedbackKey = when {
                            exportState.isRunning -> "running"
                            exportState is GpxExportState.Completed -> if (sharing) null else "completed"
                            exportState is GpxExportState.Failed -> "failed"
                            exportState == GpxExportState.Cancelled -> "cancelled"
                            else -> null
                        }
                        LaunchedEffect(exportFeedbackKey) {
                            if (exportFeedbackKey != null) bottomSheetScaffoldState.bottomSheetState.expand()
                        }

                        BottomSheetScaffold(
                            scaffoldState = bottomSheetScaffoldState,
                            sheetContent = {
                                Box(modifier = Modifier.fillMaxHeight(0.6f)) {
                                    LibraryScreen(
                                        hikes = hikes,
                                        onSelectHike = {},
                                        importState = importState,
                                        onImportGpx = onImportGpx,
                                        onCancelImport = { gpxImportController.cancel() },
                                        onDismissImport = { gpxImportController.acknowledge() },
                                        exportState = exportState,
                                        exportEnabled = exportHikeId == null,
                                        onExportGpx = onExportGpx,
                                        onCancelExport = { gpxExportController.cancel() },
                                        onDismissExport = { gpxExportController.acknowledge() },
                                        sharing = sharing,
                                        onShareGpx = onShareGpx,
                                        onOpenPrivacyStorage = { showPrivacyStorage = true }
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LAUNCH_INTENT_HANDLED, launchIntentHandled)
    }

    /** singleTop: a GPX shared or opened while the app is open arrives here, as a new intent, exactly once. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The new intent is handled here and now; getIntent() stays the launch intent, which
        // launchIntentHandled already guards against being replayed after recreation.
        handleIncomingGpx(intent)
    }

    /**
     * Imports the document of an incoming ACTION_SEND (the URI is `EXTRA_STREAM`) or ACTION_VIEW (the
     * URI is the intent data, as a file manager opens a GPX). The MIME type only routed the intent
     * here; the Rust parser decides whether the content is GPX. Only `content://` is accepted, and
     * no storage permission is requested: the sender grants read access to that one URI.
     */
    private fun handleIncomingGpx(incoming: Intent?) {
        val uri = when (incoming?.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(incoming, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> incoming?.data
            else -> return
        }
        if (uri == null || uri.scheme != "content") {
            Toast.makeText(this, "This share doesn’t include a GPX file OpenHikes can read.", Toast.LENGTH_LONG).show()
            return
        }
        val controller = (application as OpenHikesApplication).gpxImportController
        if (!controller.start(ContentResolverGpxSource(contentResolver, uri))) {
            Toast.makeText(this, IMPORT_BUSY, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStart() {
        super.onStart()
        // A safe moment to drop shared GPX files whose retention has run out; off the main thread.
        (application as OpenHikesApplication).gpxShare.purgeExpiredAsync()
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
        private const val STATE_LAUNCH_INTENT_HANDLED = "launch_intent_handled"
        private const val IMPORT_BUSY = "An import is already in progress."
        private const val EXPORT_BUSY = "An export is already in progress."
        private const val SHARE_NO_RECIPIENT = "No app on this device can receive a GPX file to share."
        private const val SHARE_FAILED = "The GPX file couldn’t be shared. Try again."
        private const val EXPORT_CANCELLED = "Export cancelled. Nothing was saved."
        private const val EXPORT_LOST_HIKE = "OpenHikes lost track of which hike to export. Choose Export GPX again."

        /** What the file is created as. Providers may still pick their own extension; the content is GPX 1.1. */
        private const val GPX_EXPORT_MIME_TYPE = "application/gpx+xml"

        /** What providers call a GPX file: the picker shows all of these and the content is checked by Rust. */
        private val GPX_MIME_TYPES = arrayOf(
            "application/gpx+xml",
            "application/xml",
            "text/xml",
            "application/octet-stream"
        )

        /** Reference landmark start coordinate (Koenigssee trailhead). */
        val REFERENCE_START = GeoCoordinate(47.5858, 12.9892)

        /** Reference landmark destination coordinate (Rinnkendlsteig). */
        val REFERENCE_END = GeoCoordinate(47.5458, 12.9692)
    }
}
