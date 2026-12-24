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
import app.openhikes.core.model.RecordingError
import kotlin.math.roundToInt

/** User-facing explanation of a recording problem. */
fun RecordingError.userMessage(): String = when (this) {
    RecordingError.PERMISSION_DENIED -> "Precise location permission is required to record a hike."
    RecordingError.PERMISSION_REVOKED -> "Location permission was removed, so recording is paused."
    RecordingError.LOCATION_DISABLED -> "GPS is turned off. Turn on location to keep recording."
    RecordingError.NO_GPS_SIGNAL -> "Waiting for a GPS signal…"
    RecordingError.STORAGE_FAILURE -> "Couldn’t save recording data. Points are kept and saving is retried."
    RecordingError.SERVICE_FAILURE -> "Recording stopped unexpectedly and was paused. Resume to continue."
}

/**
 * Live Recording HUD overlay with active stats and Stop/Pause controls.
 *
 * Every figure is passed in from the recording state; nothing is computed here.
 */
@Composable
fun RecorderHud(
    distanceMeters: Double,
    durationSeconds: Double,
    isPaused: Boolean,
    onPauseResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    acceptedPoints: Int = 0,
    accuracyMeters: Float? = null,
    message: String? = null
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                StatColumn(
                    label = "GPS points",
                    value = acceptedPoints.toString()
                )
                StatColumn(
                    label = "Accuracy",
                    value = accuracyMeters?.let { "±${it.roundToInt()} m" } ?: "—"
                )
            }

            if (message != null) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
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
