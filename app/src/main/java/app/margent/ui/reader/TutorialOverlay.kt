package app.margent.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** What the tutorial watches to know that a step was done (SPEC.md → Tutorial). */
data class TutorialSignals(
    val sentence: Int,
    val wordMode: Boolean,
    val isRange: Boolean,
    val noteOpen: Boolean,
    val voiceHeld: Boolean,
    val noteCount: Int,
    val rendered: Boolean,
    val notesListOpen: Boolean,
    val rangeEnabled: Boolean,
)

/** One hands-on step: its text, and when it counts as done given where the step started. */
private class Step(
    val text: String,
    /** A Next button, for steps that may be impossible here (no microphone) or only informative. */
    val next: String? = null,
    val done: (start: TutorialSignals, now: TutorialSignals, seen: MutableSet<String>) -> Boolean,
)

private fun steps(rangeEnabled: Boolean): List<Step> = listOf(
    Step("Scroll slowly. The highlighted sentence follows the line in the middle of the screen.") { s, n, _ ->
        kotlin.math.abs(n.sentence - s.sentence) >= 2
    },
    Step("Drag sideways to step through the words of the sentence. Drag up or down to return to sentences.") { _, n, _ ->
        n.wordMode
    },
    Step("Tap anywhere to write a note on the selected word or sentence.") { _, n, _ -> n.noteOpen },
    Step("Type a few words and tap ✓ to save. The flag sets the note's language.") { s, n, _ ->
        !n.noteOpen && n.noteCount > s.noteCount
    },
    Step("Hold your finger still on the text to dictate a note; release to stop. Then save or cancel it.", next = "Skip this step") { _, n, seen ->
        if (n.voiceHeld) seen += "held"
        "held" in seen && !n.noteOpen
    },
    Step("Tap ‹› in the top bar to see the Markdown source. If the bar is hidden, scroll up a little.") { _, n, _ -> !n.rendered },
    Step("Tap the eye to return to the rendered view.") { _, n, _ -> n.rendered },
    Step("Open ⋮ → Notes to see all your notes. Tapping one jumps to it.") { _, n, seen ->
        if (n.notesListOpen) seen += "open"
        "open" in seen && !n.notesListOpen
    },
    if (rangeEnabled) {
        Step("Ranges: while scrolling with one finger, rest a second finger on the screen. The selection grows into a range.") { _, n, _ ->
            n.isRange
        }
    } else {
        Step(
            "Ranges: switch on Settings → Reading → Range selection to select several sentences at once with a second finger.",
            next = "Next",
        ) { _, _, _ -> false }
    },
    Step("⋮ → Share review sends the document with your notes to a colleague or to Claude. That's it!", next = "Done") { _, _, _ -> false },
)

/**
 * The hands-on tutorial over the practice document (SPEC.md → Tutorial): one instruction at a
 * time, advancing when the gesture is done. Finishing, or skipping after a confirmation,
 * calls [onComplete].
 */
@Composable
fun TutorialOverlay(signals: TutorialSignals, onComplete: () -> Unit, modifier: Modifier = Modifier) {
    val all = remember(signals.rangeEnabled) { steps(signals.rangeEnabled) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    var start by remember { mutableStateOf(signals) }
    val seen = remember(index) { mutableSetOf<String>() }
    var confirmSkip by remember { mutableStateOf(false) }
    val step = all.getOrNull(index) ?: return

    fun advance() {
        if (index == all.lastIndex) onComplete() else index++
    }

    LaunchedEffect(index) { start = signals }
    LaunchedEffect(signals, index) {
        if (step.done(start, signals, seen)) advance()
    }

    // The Notes list is full-screen: the card would cover its first entries. It stays composed
    // (keeping its step) and shows again when the list closes.
    if (signals.notesListOpen) return

    Surface(
        modifier = modifier.statusBarsPadding().padding(top = 64.dp, start = 12.dp, end = 12.dp).fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Text(
                "Tutorial · ${index + 1} of ${all.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                step.text,
                Modifier.padding(top = 4.dp, end = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                if (index < all.lastIndex) TextButton(onClick = { confirmSkip = true }) { Text("Skip tutorial") }
                Spacer(Modifier.weight(1f))
                step.next?.let { label -> FilledTonalButton(onClick = ::advance) { Text(label) } }
            }
        }
    }

    if (confirmSkip) {
        AlertDialog(
            onDismissRequest = { confirmSkip = false },
            title = { Text("Skip the tutorial?") },
            text = { Text("You can start it again in Settings.") },
            confirmButton = { TextButton(onClick = { confirmSkip = false; onComplete() }) { Text("Skip") } },
            dismissButton = { TextButton(onClick = { confirmSkip = false }) { Text("Continue") } },
        )
    }
}
