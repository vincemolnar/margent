package app.margent.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationMatching
import app.margent.core.model.UnitKind
import app.margent.data.Clip

/**
 * SPEC.md → Chrome: all annotations in document order; tapping one scrolls its unit to the
 * focus line and selects it. Orphaned annotations are listed under "Detached notes".
 */
@Composable
fun NotesList(
    annotations: List<Annotation>,
    clips: List<Clip>,
    onOpen: (Annotation) -> Unit,
    onClose: () -> Unit,
) {
    var pendingOnly by remember { mutableStateOf(false) }
    val pendingIds = clips.filter { it.transcriptStatus == "PENDING" }.map { it.annotationId }.toSet()
    val ordered = AnnotationMatching.documentOrder(annotations).filter { !pendingOnly || it.id in pendingIds }
    val anchored = ordered.filter { it.status == AnchorStatus.ANCHORED }
    val detached = ordered.filter { it.status == AnchorStatus.ORPHANED }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                androidx.compose.material3.IconButton(onClick = onClose) {
                    androidx.compose.material3.Icon(app.margent.ui.AppIcons.Back, contentDescription = "Back")
                }
                Text("Notes (${annotations.size})", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (pendingIds.isNotEmpty()) {
                    FilterChip(selected = pendingOnly, onClick = { pendingOnly = !pendingOnly }, label = { Text("Pending transcript") })
                }
            }
            if (ordered.isEmpty()) {
                Text(
                    "No notes yet. Tap while reading to add one.",
                    Modifier.padding(20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(Modifier.fillMaxWidth()) {
                items(anchored, key = { it.id }) { a -> NoteRow(a, clips.count { it.annotationId == a.id }, a.id in pendingIds) { onOpen(a) } }
                if (detached.isNotEmpty()) {
                    item {
                        Text(
                            "Detached notes",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 4.dp),
                        )
                    }
                    items(detached, key = { it.id }) { a -> NoteRow(a, clips.count { it.annotationId == a.id }, a.id in pendingIds) { onOpen(a) } }
                }
            }
        }
    }
}

@Composable
private fun NoteRow(a: Annotation, clipCount: Int, pending: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            (if (a.target.unitKind == UnitKind.WORD) "Word · " else "") + "“" + a.target.exact.replace('\n', ' ') + "”",
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (a.text.isNotBlank()) Text(a.text, style = MaterialTheme.typography.bodyLarge)
        val extras = buildList {
            if (clipCount > 0) add("$clipCount clip${if (clipCount > 1) "s" else ""}")
            if (pending) add("⏱ transcript pending")
            add(app.margent.ui.flag(a.language))
        }
        Text(extras.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
    }
    HorizontalDivider()
}
