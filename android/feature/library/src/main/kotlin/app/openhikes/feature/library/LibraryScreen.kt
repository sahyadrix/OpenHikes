package app.openhikes.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.designsystem.liquidGlass
import app.openhikes.core.gpx.GpxImportState
import app.openhikes.core.gpx.GpxPlaceLimit
import app.openhikes.core.gpx.isRunning
import app.openhikes.core.model.HikeFormatters

/** Test tags of the GPX import controls. */
object LibraryTestTags {
    const val IMPORT_BUTTON = "import_gpx_button"
    const val IMPORT_STATUS = "import_gpx_status"
    const val IMPORT_CANCEL = "import_gpx_cancel"
    const val IMPORT_DISMISS = "import_gpx_dismiss"
}

/**
 * Hike Library list screen with totals summary and the GPX import control.
 *
 * @param importState what the GPX import is doing; the screen holds no file data.
 */
@Composable
fun LibraryScreen(
    hikes: List<HikeEntity>,
    onSelectHike: (String) -> Unit,
    modifier: Modifier = Modifier,
    importState: GpxImportState = GpxImportState.Idle,
    onImportGpx: () -> Unit = {},
    onCancelImport: () -> Unit = {},
    onDismissImport: () -> Unit = {}
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LibraryTotalsCard(
                hikes = hikes,
                importEnabled = importState != GpxImportState.Selecting && !importState.isRunning,
                onImportGpx = onImportGpx
            )
        }

        if (importState.hasFeedback) {
            item {
                ImportStatusCard(
                    state = importState,
                    onCancel = onCancelImport,
                    onDismiss = onDismissImport
                )
            }
        }

        items(hikes, key = { it.id }) { hike ->
            HikeRowCard(
                hike = hike,
                onClick = { onSelectHike(hike.id) }
            )
        }
    }
}

private val GpxImportState.hasFeedback: Boolean
    get() = isRunning || this is GpxImportState.Completed ||
        this is GpxImportState.Failed || this == GpxImportState.Cancelled

@Composable
fun LibraryTotalsCard(
    hikes: List<HikeEntity>,
    importEnabled: Boolean = true,
    onImportGpx: () -> Unit = {}
) {
    val totalSeconds = hikes.sumOf { it.durationSeconds }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(shape = RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Library Totals",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "${hikes.size} Hikes • ${HikeFormatters.formatDuration(totalSeconds)} active",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            TextButton(
                onClick = onImportGpx,
                enabled = importEnabled,
                modifier = Modifier.testTag(LibraryTestTags.IMPORT_BUTTON)
            ) { Text("Import GPX") }
        }
    }
}

/** Progress, result or failure of the GPX import. Messages say what happened and what to do next. */
@Composable
fun ImportStatusCard(
    state: GpxImportState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val isError = state is GpxImportState.Failed
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(shape = RoundedCornerShape(16.dp))
            .padding(16.dp)
            .testTag(LibraryTestTags.IMPORT_STATUS)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = state.headline(),
                style = MaterialTheme.typography.titleSmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
            state.detail()?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (state.isRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                // The write is one transaction and is finished, not abandoned, so it has no Cancel.
                if (state != GpxImportState.Persisting) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag(LibraryTestTags.IMPORT_CANCEL)
                    ) { Text("Cancel") }
                }
            } else {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(LibraryTestTags.IMPORT_DISMISS)
                ) { Text("Dismiss") }
            }
        }
    }
}

private fun GpxImportState.headline(): String = when (this) {
    GpxImportState.Reading -> "Reading GPX file…"
    GpxImportState.Parsing -> "Parsing GPX file…"
    GpxImportState.Validating -> "Checking the route…"
    GpxImportState.Persisting -> "Saving…"
    is GpxImportState.Completed -> if (summary.hikes.size == 1) "Imported 1 hike" else "Imported ${summary.hikes.size} hikes"
    is GpxImportState.Failed -> failure.message
    GpxImportState.Cancelled -> "Import cancelled"
    else -> ""
}

private fun GpxImportState.detail(): String? = when (this) {
    is GpxImportState.Completed -> buildString {
        append(summary.hikes.joinToString("\n") { hike ->
            "${hike.name} — ${HikeFormatters.formatDistance(hike.distanceMeters)}"
        })
        if (summary.unplacedWaypoints > 0) {
            val count = summary.unplacedWaypoints
            append("\n$count waypoint${if (count == 1) "" else "s"} not on any track ${if (count == 1) "was" else "were"} left out.")
        }
        if (summary.placesPastLimit > 0) {
            val count = summary.placesPastLimit
            append("\n$count place${if (count == 1) "" else "s"} past the ${GpxPlaceLimit.MAXIMUM_PLACES}-place limit ${if (count == 1) "was" else "were"} left out.")
        }
    }
    is GpxImportState.Failed -> failure.recovery
    GpxImportState.Cancelled -> "Nothing was saved."
    else -> null
}

@Composable
fun HikeRowCard(
    hike: HikeEntity,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(shape = RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = hike.name,
                style = MaterialTheme.typography.titleMedium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (hike.summary.isNotBlank()) {
                    Text(
                        text = hike.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // An imported route with no timestamps has no duration; showing 0 would be invented.
                if (hike.durationSeconds > 0.0) {
                    Text(
                        text = HikeFormatters.formatDuration(hike.durationSeconds),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
