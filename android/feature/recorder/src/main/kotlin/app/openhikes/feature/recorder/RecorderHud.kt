package app.openhikes.feature.recorder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.ButtonRole
import app.openhikes.core.designsystem.RoleButton
import app.openhikes.core.designsystem.liquidGlass
import app.openhikes.core.model.HikeFormatters

/**
 * Live Recording HUD overlay with active stats and Stop/Pause controls.
 */
@Composable
fun RecorderHud(
    distanceMeters: Double,
    durationSeconds: Double,
    isPaused: Boolean,
    onPauseResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .padding(20.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                StatColumn(
                    label = "Distance",
                    value = HikeFormatters.formatDistance(distanceMeters)
                )
                StatColumn(
                    label = "Time",
                    value = HikeFormatters.formatDuration(durationSeconds)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoleButton(
                    text = if (isPaused) "Resume" else "Pause",
                    onClick = onPauseResume,
                    role = ButtonRole.SECONDARY
                )
                RoleButton(
                    text = "Stop",
                    onClick = onStop,
                    role = ButtonRole.DESTRUCTIVE
                )
            }
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
