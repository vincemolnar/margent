package app.margent.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** Settings → Tutorial (SPEC.md → Tutorial): on until completed or skipped, then off. */
@Composable
fun TutorialSection(pending: Boolean, onPending: (Boolean) -> Unit, onStart: () -> Unit) {
    Section("Tutorial")
    Toggle("Show the tutorial when Margent starts (until you complete it)", pending, onPending)
    OutlinedButton(onClick = onStart) { Text("Start the tutorial now") }
    Text(
        "It runs on a practice document, so your own files and notes stay untouched.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
