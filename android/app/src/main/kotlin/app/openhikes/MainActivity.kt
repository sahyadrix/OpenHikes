package app.openhikes

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.designsystem.OpenHikesTheme
import app.openhikes.core.designsystem.ThemeMode
import app.openhikes.core.designsystem.liquidGlass
import app.openhikes.core.location.LocationTrackingService
import app.openhikes.feature.library.LibraryScreen
import app.openhikes.feature.map.MapScreen
import app.openhikes.feature.recorder.RecorderHud
import kotlinx.coroutines.flow.collectLatest

class MainActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val isExpanded = windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded

            var themeMode by remember { mutableStateOf(ThemeMode.GLASS) }
            val isRecording by LocationTrackingService.isRecording.collectAsState()
            val distance by LocationTrackingService.distanceMeters.collectAsState()
            val elapsed by LocationTrackingService.elapsedSeconds.collectAsState()

            var hikes by remember { mutableStateOf<List<HikeEntity>>(emptyList()) }
            val db = (application as OpenHikesApplication).database

            LaunchedEffect(Unit) {
                db.hikeDao().getAllHikes().collectLatest {
                    hikes = it
                }
            }

            OpenHikesTheme(themeMode = themeMode) {
                Scaffold { innerPadding ->
                    if (isExpanded) {
                        // Tablet / Wide Landscape Side Panel Layout (MapSidePanel)
                        Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                            Box(modifier = Modifier.weight(1.2f).fillMaxHeight()) {
                                MapScreen(
                                    onStartRecording = { startRecording() }
                                )
                                if (isRecording) {
                                    RecorderHud(
                                        distanceMeters = distance,
                                        durationSeconds = elapsed,
                                        isPaused = false,
                                        onPauseResume = {},
                                        onStop = { stopRecording() },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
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
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                MapScreen(
                                    onStartRecording = { startRecording() }
                                )
                                if (isRecording) {
                                    RecorderHud(
                                        distanceMeters = distance,
                                        durationSeconds = elapsed,
                                        isPaused = false,
                                        onPauseResume = {},
                                        onStop = { stopRecording() },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun startRecording() {
        val intent = Intent(this, LocationTrackingService::class.java).apply {
            action = LocationTrackingService.ACTION_START
            putExtra("hike_id", "hike_${System.currentTimeMillis()}")
        }
        startService(intent)
    }

    private fun stopRecording() {
        val intent = Intent(this, LocationTrackingService::class.java).apply {
            action = LocationTrackingService.ACTION_STOP
        }
        startService(intent)
    }
}
