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
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportState
import app.openhikes.core.gpx.GpxImportState
import app.openhikes.core.gpx.GpxPlaceLimit
import app.openhikes.core.gpx.isRunning
import app.openhikes.core.model.HikeFormatters

/** Test tags of the GPX import and export controls. */
object LibraryTestTags {
    const val IMPORT_BUTTON = "import_gpx_button"
    const val IMPORT_STATUS = "import_gpx_status"
    const val IMPORT_CANCEL = "import_gpx_cancel"
    const val IMPORT_DISMISS = "import_gpx_dismiss"
    const val EXPORT_STATUS = "export_gpx_status"
    const val EXPORT_CANCEL = "export_gpx_cancel"
    const val EXPORT_DISMISS = "export_gpx_dismiss"

    /** The per-hike Export GPX… action of the hike with this id. */
    fun exportButton(hikeId: String) = "export_gpx_button_$hikeId"

    /** The per-hike Share GPX action of the hike with this id. */
    fun shareButton(hikeId: String) = "share_gpx_button_$hikeId"
}

/**
 * Hike Library list screen with totals summary and the GPX import and export controls.
 *
 * @param importState what the GPX import is doing; the screen holds no file data.
 * @param exportState what the GPX export is doing; likewise holds no file data.
 * @param exportEnabled false while an export runs or its destination is being chosen, so two cannot overlap.
 * @param onExportGpx asks to export the hike with this id; the caller opens the document picker.
 * @param sharing true when [exportState] belongs to a Share GPX (Sharesheet), so it is worded as one.
 * @param onShareGpx asks to share the hike with this id; the caller prepares the file and opens the Sharesheet.
 */
@Composable
fun LibraryScreen(
    hikes: List<HikeEntity>,
    onSelectHike: (String) -> Unit,
    modifier: Modifier = Modifier,
    importState: GpxImportState = GpxImportState.Idle,
    onImportGpx: () -> Unit = {},
    onCancelImport: () -> Unit = {},
    onDismissImport: () -> Unit = {},
    exportState: GpxExportState = GpxExportState.Idle,
    exportEnabled: Boolean = true,
    onExportGpx: (String) -> Unit = {},
    onCancelExport: () -> Unit = {},
    onDismissExport: () -> Unit = {},
    sharing: Boolean = false,
    onShareGpx: (String) -> Unit = {},
    onOpenPrivacyStorage: () -> Unit = {}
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
                onImportGpx = onImportGpx,
                onOpenPrivacyStorage = onOpenPrivacyStorage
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

        // A finished share has no card: the Sharesheet opening is the result, and nothing is "saved".
        if (exportState.hasFeedback && !(sharing && exportState is GpxExportState.Completed)) {
            item {
                ExportStatusCard(
                    state = exportState,
                    onCancel = onCancelExport,
                    onDismiss = onDismissExport,
                    sharing = sharing
                )
            }
        }

        items(hikes, key = { it.id }) { hike ->
            HikeRowCard(
                hike = hike,
                onClick = { onSelectHike(hike.id) },
                exportEnabled = exportEnabled && !exportState.isRunning,
                onExportGpx = { onExportGpx(hike.id) },
                onShareGpx = { onShareGpx(hike.id) }
            )
        }
    }
}

private val GpxExportState.hasFeedback: Boolean
    get() = isRunning || this is GpxExportState.Completed ||
        this is GpxExportState.Failed || this == GpxExportState.Cancelled

private val GpxImportState.hasFeedback: Boolean
    get() = isRunning || this is GpxImportState.Completed ||
        this is GpxImportState.Failed || this == GpxImportState.Cancelled

@Composable
fun LibraryTotalsCard(
    hikes: List<HikeEntity>,
    importEnabled: Boolean = true,
    onImportGpx: () -> Unit = {},
    onOpenPrivacyStorage: () -> Unit = {}
) {
    val totalSeconds = hikes.sumOf { it.durationSeconds }

    Column(modifier = Modifier.fillMaxWidth()) {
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
        // The smallest entry point to Privacy & Storage; there is no Settings screen yet. Below the
        // card, not in it, so the card keeps the height the sheet's resting position was designed around.
        TextButton(
            onClick = onOpenPrivacyStorage,
            modifier = Modifier.align(Alignment.End).testTag(PrivacyStorageTestTags.ENTRY)
        ) { Text("Privacy & Storage") }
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

/**
 * Progress, result or failure of the GPX export. Same card as the import's, so the two read alike.
 * With [sharing] the wording is that of a share: nothing is saved to a location, and no outcome of
 * the receiving app is claimed.
 */
@Composable
fun ExportStatusCard(
    state: GpxExportState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    sharing: Boolean = false
) {
    val isError = state is GpxExportState.Failed
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(shape = RoundedCornerShape(16.dp))
            .padding(16.dp)
            .testTag(LibraryTestTags.EXPORT_STATUS)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = state.headline(sharing),
                style = MaterialTheme.typography.titleSmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
            state.detail(sharing)?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (state.isRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag(LibraryTestTags.EXPORT_CANCEL)
                ) { Text("Cancel") }
            } else {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(LibraryTestTags.EXPORT_DISMISS)
                ) { Text("Dismiss") }
            }
        }
    }
}

private fun GpxExportState.headline(sharing: Boolean): String = when (this) {
    GpxExportState.Loading -> "Reading hike…"
    GpxExportState.Validating -> "Checking the route…"
    GpxExportState.Serializing -> "Creating GPX file…"
    GpxExportState.Writing -> if (sharing) "Preparing GPX file to share…" else "Writing GPX file…"
    is GpxExportState.Completed -> "Exported “${result.hikeName}”"
    is GpxExportState.Failed -> failure.message
    GpxExportState.Cancelled -> if (sharing) "Share cancelled" else "Export cancelled"
    else -> ""
}

private fun GpxExportState.detail(sharing: Boolean): String? = if (sharing) shareDetail() else exportDetail()

private fun GpxExportState.shareDetail(): String? = when (this) {
    is GpxExportState.Failed -> failure.recovery
    GpxExportState.Cancelled -> "No GPX file was shared."
    else -> null
}

private fun GpxExportState.exportDetail(): String? = when (this) {
    is GpxExportState.Completed -> {
        val points = "${result.pointCount} track point${if (result.pointCount == 1) "" else "s"}"
        "$points saved to the location you chose, as ${result.fileName}. The app you chose may have renamed it."
    }
    // A provider may not be able to remove a half-written file, and cannot always say so.
    is GpxExportState.Failed -> if (failure == GpxExportFailure.WRITE_FAILED) {
        "${failure.recovery} If a partial file was left at the destination, delete it."
    } else {
        failure.recovery
    }
    GpxExportState.Cancelled -> "No GPX file was exported. If a partial file was left at the destination, delete it."
    else -> null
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
    onClick: () -> Unit,
    exportEnabled: Boolean = true,
    onExportGpx: () -> Unit = {},
    onShareGpx: () -> Unit = {}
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onShareGpx,
                    enabled = exportEnabled,
                    modifier = Modifier.testTag(LibraryTestTags.shareButton(hike.id))
                ) { Text("Share GPX") }
                TextButton(
                    onClick = onExportGpx,
                    enabled = exportEnabled,
                    modifier = Modifier.testTag(LibraryTestTags.exportButton(hike.id))
                ) { Text("Export GPX…") }
            }
        }
    }
}
