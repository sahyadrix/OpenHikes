package app.openhikes.feature.details

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.designsystem.ButtonRole
import app.openhikes.core.designsystem.RoleButton
import app.openhikes.core.designsystem.liquidGlass
import app.openhikes.core.model.HikeFormatters

/**
 * Detailed Hike Inspection Screen with Elevation Profile Chart and GPX export.
 */
@Composable
fun HikeDetailScreen(
    hike: HikeEntity,
    elevationPoints: List<Double>,
    onExportGpx: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = hike.name,
            style = MaterialTheme.typography.headlineMedium
        )

        // Elevation Profile Chart Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .liquidGlass(shape = RoundedCornerShape(16.dp))
                .padding(16.dp)
        ) {
            if (elevationPoints.isNotEmpty()) {
                ElevationChart(points = elevationPoints)
            } else {
                Text(
                    text = "No elevation data recorded",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Summary Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(shape = RoundedCornerShape(16.dp))
                .padding(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Statistics",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Duration: ${HikeFormatters.formatDuration(hike.durationSeconds)}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        // Action Buttons
        RoleButton(
            text = "Export GPX",
            onClick = onExportGpx,
            role = ButtonRole.SECONDARY,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ElevationChart(points: List<Double>) {
    val primaryColor = MaterialTheme.colorScheme.primary

    Canvas(modifier = Modifier.fillMaxSize()) {
        if (points.size < 2) return@Canvas

        val minVal = points.minOrNull() ?: 0.0
        val maxVal = points.maxOrNull() ?: 1.0
        val range = (maxVal - minVal).coerceAtLeast(1.0)

        val path = Path()
        val stepX = size.width / (points.size - 1)

        points.forEachIndexed { i, alt ->
            val normY = ((alt - minVal) / range).toFloat()
            val x = i * stepX
            val y = size.height - (normY * size.height)

            if (i == 0) {
                path.moveTo(x, y)
            } else {
                path.lineTo(x, y)
            }
        }

        drawPath(
            path = path,
            color = primaryColor,
            style = Stroke(width = 3.dp.toPx())
        )
    }
}
