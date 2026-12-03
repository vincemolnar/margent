package app.margent.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.margent.core.export.ExportOptions
import app.margent.data.DocumentEntity
import app.margent.data.ExportService.ReviewFormat

/** SPEC.md → Export → Trigger: options, then Share or Save to…. */
@Composable
fun ExportDialog(
    hasImages: Boolean,
    hasAudio: Boolean,
    hasDetached: Boolean,
    hasEdits: Boolean,
    onDismiss: () -> Unit,
    onShare: (ExportOptions) -> Unit,
    onSaveTo: (ExportOptions) -> Unit,
) {
    var snapshot by remember { mutableStateOf(true) }
    var audio by remember { mutableStateOf(true) }
    var orphaned by remember { mutableStateOf(true) }
    var images by remember { mutableStateOf(true) }
    var edits by remember { mutableStateOf(true) }
    // SPEC.md → Edit tracking: an option with nothing to include is disabled (and off).
    val options = ExportOptions(
        snapshot, audio && hasAudio, orphaned && hasDetached,
        includeImages = images && hasImages, includeEdits = edits && hasEdits,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export notes") },
        text = {
            Column {
                Check("Include document snapshot", snapshot) { snapshot = it }
                Check("Include audio", audio && hasAudio, enabled = hasAudio) { audio = it }
                Check("Include detached notes", orphaned && hasDetached, enabled = hasDetached) { orphaned = it }
                // Images and the edits diff travel with the snapshot (images' paths are relative to it).
                Check("Include images", images && hasImages && snapshot, enabled = hasImages && snapshot) { images = it }
                Check("Include my edits", edits && hasEdits && snapshot, enabled = hasEdits && snapshot) { edits = it }
            }
        },
        confirmButton = { TextButton(onClick = { onShare(options) }) { Text("Share") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onSaveTo(options) }) { Text("Save to…") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun Check(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange, enabled = enabled)
        Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
    }
}

/**
 * SPEC.md → Sharing back: Annotated Markdown (default), Notes only, or Bundle, with an optional
 * instruction for Claude. A source that already contains CriticMarkup switches to Notes only.
 */
@Composable
fun ShareReviewDialog(
    hasCriticMarkup: Boolean,
    instruction: String,
    onDismiss: () -> Unit,
    onShare: (ReviewFormat, String) -> Unit,
    onCopy: (ReviewFormat, String) -> Unit,
) {
    var format by remember { mutableStateOf(if (hasCriticMarkup) ReviewFormat.NOTES_ONLY else ReviewFormat.ANNOTATED) }
    var text by remember { mutableStateOf(instruction) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share review") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((f, label) in listOf(
                    ReviewFormat.ANNOTATED to "Annotated Markdown (notes inline)",
                    ReviewFormat.NOTES_ONLY to "Notes only (fewer tokens)",
                    ReviewFormat.BUNDLE to "Bundle (zip with audio)",
                )) {
                    val enabled = !(hasCriticMarkup && f == ReviewFormat.ANNOTATED)
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = format == f, enabled = enabled) { format = f },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = format == f, onClick = null, enabled = enabled)
                        Text(label, Modifier.padding(start = 8.dp))
                    }
                }
                if (hasCriticMarkup) {
                    Text(
                        "This document already contains CriticMarkup ({== … ==}), so notes inline would be ambiguous: Notes only is used instead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (format != ReviewFormat.BUNDLE) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Instruction for Claude (optional)") },
                        placeholder = { Text("Revise per these notes; change nothing else.") },
                        minLines = 2,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onShare(format, text) }) { Text("Share") } },
        dismissButton = {
            Row {
                if (format != ReviewFormat.BUNDLE) TextButton(onClick = { onCopy(format, text) }) { Text("Copy review") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/**
 * SPEC.md → Import step 2: no known document has the bundle's content; pick one, or open the
 * bundled document as a copy.
 */
@Composable
fun ImportTargetDialog(
    originalName: String,
    recents: List<DocumentEntity>,
    hasSnapshot: Boolean,
    onPick: (Long) -> Unit,
    onOpenSnapshot: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import into which document?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("No open document has exactly the text of “$originalName”. Notes are re-anchored by their quotes.")
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(recents, key = { it.id }) { d ->
                        Text(d.displayName, Modifier.fillMaxWidth().clickable { onPick(d.id) }.padding(vertical = 10.dp))
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { if (hasSnapshot) TextButton(onClick = onOpenSnapshot) { Text("Open the bundled copy") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
