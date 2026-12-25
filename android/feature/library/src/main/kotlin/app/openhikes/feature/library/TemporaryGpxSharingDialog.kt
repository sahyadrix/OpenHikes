package app.openhikes.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.openhikes.core.designsystem.liquidGlass
import app.openhikes.core.gpx.GpxPurgeResult
import app.openhikes.core.gpx.GpxRetention
import app.openhikes.core.gpx.GpxStorageUsage
import java.util.Locale

/** Test tags of Privacy & Storage → Temporary GPX sharing. */
object PrivacyStorageTestTags {
    const val ENTRY = "privacy_storage_entry"
    const val DIALOG = "privacy_storage_dialog"
    const val USAGE = "temporary_gpx_usage"
    const val CLEAR = "temporary_gpx_clear"
    const val CLEAR_CONFIRM = "temporary_gpx_clear_confirm"
    const val CLEAR_CANCEL = "temporary_gpx_clear_cancel"
    const val CLEAR_RESULT = "temporary_gpx_clear_result"
    const val CLOSE = "privacy_storage_close"

    /** The radio row of one retention option. */
    fun retention(option: GpxRetention) = "temporary_gpx_retention_${option.hours}h"
}

/** What the last manual cleanup did, in words the person can act on. */
data class TemporaryGpxCleanupOutcome(val message: String, val isError: Boolean)

/** Words for a finished manual cleanup. Nothing here names a file, a path or a coordinate. */
fun GpxPurgeResult.toOutcome(): TemporaryGpxCleanupOutcome = when {
    failed > 0 -> TemporaryGpxCleanupOutcome(
        "Removed $deleted temporary GPX ${files(deleted)}, but $failed couldn’t be removed. OpenHikes will try again later.",
        isError = true,
    )
    deleted == 0 && kept > 0 -> TemporaryGpxCleanupOutcome(
        "Nothing was removed: $kept ${files(kept)} ${if (kept == 1) "is" else "are"} still being prepared for sharing.",
        isError = false,
    )
    deleted == 0 -> TemporaryGpxCleanupOutcome("There were no temporary GPX files to remove.", isError = false)
    kept > 0 -> TemporaryGpxCleanupOutcome(
        "Removed $deleted temporary GPX ${files(deleted)}. $kept still being prepared ${if (kept == 1) "was" else "were"} kept.",
        isError = false,
    )
    else -> TemporaryGpxCleanupOutcome("Removed $deleted temporary GPX ${files(deleted)}.", isError = false)
}

private fun files(count: Int) = if (count == 1) "file" else "files"

/** Storage in the binary units the app's own 256 MiB limit uses. */
fun formatTemporaryStorage(bytes: Long, locale: Locale = Locale.getDefault()): String = when {
    bytes < 1024L -> "$bytes bytes"
    bytes < 1024L * 1024L -> String.format(locale, "%.1f KiB", bytes / 1024.0)
    else -> String.format(locale, "%.1f MiB", bytes / (1024.0 * 1024.0))
}

/** “1 hour” / “4 hours”, with the default marked. */
fun GpxRetention.label(): String {
    val unit = if (hours == 1) "hour" else "hours"
    return "$hours $unit" + if (this == GpxRetention.DEFAULT) " (Default)" else ""
}

/**
 * Privacy & Storage → Temporary GPX sharing: how long shared GPX files are kept, how much temporary
 * storage they use, and a way to clear it. Stateless apart from the clear confirmation; the caller owns
 * the preference, the usage reading and the cleanup, so this holds no file data.
 *
 * A change of [retention] applies to GPX files shared from now on; files already prepared keep the
 * time they were created with. The 50-file and 256 MiB limits are fixed and deliberately not shown as
 * settings. Exports saved with Export GPX… are never touched.
 */
@Composable
fun TemporaryGpxSharingDialog(
    retention: GpxRetention,
    onRetentionSelected: (GpxRetention) -> Unit,
    usage: GpxStorageUsage?,
    cleanupOutcome: TemporaryGpxCleanupOutcome?,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .liquidGlass(shape = RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                .padding(20.dp)
                .verticalScroll(rememberScrollState())
                .testTag(PrivacyStorageTestTags.DIALOG),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Privacy & Storage",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Temporary GPX sharing",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "When you tap Share GPX, OpenHikes keeps a private copy of the file for the app you share it with. " +
                    "Files you save with Export GPX… are never removed by this.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = "Keep shared GPX files for",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Column(modifier = Modifier.selectableGroup()) {
                GpxRetention.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = option == retention,
                                onClick = { onRetentionSelected(option) },
                                role = Role.RadioButton
                            )
                            .testTag(PrivacyStorageTestTags.retention(option)),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = option == retention, onClick = null)
                        Text(
                            text = option.label(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = 12.dp)
                        )
                    }
                }
            }
            Text(
                text = "A change applies to files shared from now on. Files already prepared keep the time they were created with. " +
                    "Cleanup only runs while OpenHikes is open.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = "Temporary storage in use",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = usage?.let { "${it.fileCount} ${files(it.fileCount)}, ${formatTemporaryStorage(it.totalBytes)}" }
                    ?: "Checking…",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag(PrivacyStorageTestTags.USAGE)
            )

            cleanupOutcome?.let {
                Text(
                    text = it.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (it.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(PrivacyStorageTestTags.CLEAR_RESULT)
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    onClick = { confirming = true },
                    enabled = usage != null && usage.fileCount > 0,
                    modifier = Modifier.testTag(PrivacyStorageTestTags.CLEAR)
                ) { Text("Clear temporary GPX files") }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(PrivacyStorageTestTags.CLOSE)
                ) { Text("Done") }
            }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Clear temporary GPX files?") },
            text = {
                Text(
                    "This removes the private copies OpenHikes made for sharing. A file being prepared right now is kept. " +
                        "An app that is still reading a file you shared may no longer be able to open it. " +
                        "Files you saved with Export GPX… and your hikes are not affected."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        onClear()
                    },
                    modifier = Modifier.testTag(PrivacyStorageTestTags.CLEAR_CONFIRM)
                ) { Text("Clear") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirming = false },
                    modifier = Modifier.testTag(PrivacyStorageTestTags.CLEAR_CANCEL)
                ) { Text("Cancel") }
            }
        )
    }
}
