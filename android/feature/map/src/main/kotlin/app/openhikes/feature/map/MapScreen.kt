package app.openhikes.feature.map

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.openhikes.core.designsystem.ButtonRole
import app.openhikes.core.designsystem.RoleButton
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

private const val DEFAULT_STYLE_URI = "https://demotiles.maplibre.org/style.json"
private const val TAG = "MapScreen"

/**
 * Topographic Map Screen wrapping MapLibre with OpenHikes Glass overlays.
 */
@Composable
fun MapScreen(
    onStartRecording: () -> Unit,
    modifier: Modifier = Modifier,
    isRecordingActive: Boolean = false
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val mapLibreReady = remember(context) { ensureMapLibreInitialized(context) }
    val mapState: MapStateViewModel = viewModel()

    Box(modifier = modifier.fillMaxSize()) {
        if (mapLibreReady) {
            val mapView = remember(context) {
                MapView(context).apply {
                    getMapAsync { map ->
                        map.setStyle(Style.Builder().fromUri(DEFAULT_STYLE_URI))
                    }
                }
            }

            DisposableEffect(lifecycleOwner, mapView) {
                mapState.attach(mapView)
                var isCreated = false
                var isStarted = false
                var isResumed = false

                val lifecycleObserver = LifecycleEventObserver { _, event ->
                    if (mapView.isDestroyed) return@LifecycleEventObserver
                    when (event) {
                        Lifecycle.Event.ON_CREATE -> {
                            if (!isCreated) {
                                // Must run before the surface is created: MapView applies the
                                // bundle when its map is initialised.
                                mapView.onCreate(mapState.restoredMapState)
                                isCreated = true
                            }
                        }
                        Lifecycle.Event.ON_START -> {
                            if (!isStarted) {
                                mapView.onStart()
                                isStarted = true
                            }
                        }
                        Lifecycle.Event.ON_RESUME -> {
                            if (!isResumed) {
                                mapView.onResume()
                                isResumed = true
                            }
                        }
                        Lifecycle.Event.ON_PAUSE -> {
                            if (isResumed) {
                                mapView.onPause()
                                isResumed = false
                            }
                        }
                        Lifecycle.Event.ON_STOP -> {
                            if (isStarted) {
                                mapView.onStop()
                                isStarted = false
                            }
                        }
                        Lifecycle.Event.ON_DESTROY -> {
                            mapState.detach(mapView)
                            mapView.onDestroy()
                            isResumed = false
                            isStarted = false
                            isCreated = false
                        }
                        Lifecycle.Event.ON_ANY -> Unit
                    }
                }

                val appContext = context.applicationContext
                val componentCallbacks = object : ComponentCallbacks {
                    override fun onConfigurationChanged(newConfig: Configuration) = Unit
                    override fun onLowMemory() {
                        if (!mapView.isDestroyed) {
                            mapView.onLowMemory()
                        }
                    }
                }

                lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
                appContext.registerComponentCallbacks(componentCallbacks)

                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
                    appContext.unregisterComponentCallbacks(componentCallbacks)
                    if (!mapView.isDestroyed) {
                        if (isResumed) {
                            mapView.onPause()
                            isResumed = false
                        }
                        if (isStarted) {
                            mapView.onStop()
                            isStarted = false
                        }
                        mapState.detach(mapView)
                        mapView.onDestroy()
                    }
                }
            }

            // MapLibre native view container
            AndroidView(
                factory = { mapView },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Map failed to initialize",
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }

        // Floating Action Capsule on the leading/bottom edge. Starting is only valid while idle.
        if (!isRecordingActive) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RoleButton(
                    text = "Record",
                    onClick = onStartRecording,
                    role = ButtonRole.PRIMARY
                )
            }
        }
    }
}

private fun ensureMapLibreInitialized(context: Context): Boolean {
    if (MapLibre.hasInstance()) return true
    return try {
        MapLibre.getInstance(context.applicationContext)
        MapLibre.hasInstance()
    } catch (t: Throwable) {
        Log.e(TAG, "MapLibre initialization failed in MapScreen", t)
        false
    }
}
