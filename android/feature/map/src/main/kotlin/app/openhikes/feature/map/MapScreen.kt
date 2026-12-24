package app.openhikes.feature.map

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.openhikes.core.designsystem.ButtonRole
import app.openhikes.core.designsystem.RoleButton
import app.openhikes.core.designsystem.liquidGlass
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * Topographic Map Screen wrapping MapLibre with OpenHikes Glass overlays.
 */
@Composable
fun MapScreen(
    onStartRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // MapLibre native view container
        AndroidView(
            factory = { context ->
                MapView(context).apply {
                    getMapAsync { map ->
                        map.setStyle(Style.Builder().fromUri("https://demotiles.maplibre.org/style.json"))
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Floating Action Capsule on the leading/bottom edge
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
