package app.margent.ui.start

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.margent.data.DocumentEntity
import java.text.DateFormat
import java.util.Date

@Composable
fun StartScreen(
    recents: List<DocumentEntity>,
    message: String?,
    onOpenFile: () -> Unit,
    onFromClipboard: () -> Unit,
    onOpenRecent: (Long) -> Unit,
    onForget: (Long) -> Unit,
    onSettings: () -> Unit,
    onImport: () -> Unit,
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 16.dp)) {
            Text("Margent", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onSettings) { Text("Settings") }
        }
        Spacer(Modifier.size(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onOpenFile) { Text("Open file") }
            OutlinedButton(onClick = onFromClipboard) { Text("New from clipboard") }
        }
        TextButton(onClick = onImport, modifier = Modifier.padding(top = 4.dp)) { Text("Import a review bundle (.zip)") }
        if (message != null) {
            Spacer(Modifier.size(12.dp))
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.size(24.dp))
        Text("Recent", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        if (recents.isEmpty()) {
            Text(
                "Nothing yet. Open a Markdown or text file, share one to Margent from another app, or paste from the clipboard.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(recents, key = { it.id }) { doc ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpenRecent(doc.id) }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(doc.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(doc.lastOpenedAt)) +
                                if (doc.localPath != null) " · copy in app" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { onForget(doc.id) }) { Text("✕") }
                }
                HorizontalDivider()
            }
        }
    }
}
