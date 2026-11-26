package app.margent.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.margent.core.note.NoteState

/**
 * The note sheet (SPEC.md → Note mode): excerpt and unit kind, the note text (1–6 lines),
 * clips, and a row with the EN/HU chip, the mic state, and Cancel / Delete / Save.
 * [voiceSlot] holds the mic indicator and clip list (M3); [fieldModifier] lets the voice
 * layer attach its hold-to-dictate gesture to the text field.
 */
@Composable
fun NoteSheet(
    draft: NoteDraft,
    state: NoteState,
    onText: (String) -> Unit,
    onLanguage: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onSheetTop: (Float) -> Unit,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    voiceSlot: @Composable () -> Unit = {},
    clipsSlot: @Composable () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(state) {
        if (state == NoteState.KEYBOARD) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }
    Surface(
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { onSheetTop(it.positionInRoot().y) },
    ) {
        Column(
            Modifier.imePadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(draft.kindLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.padding(start = 8.dp))
                Text(
                    draft.target.exact.replace('\n', ' ').take(80),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // The cursor starts at the end; text changed from outside (dictation) also moves it there.
            var field by remember(draft.id) { mutableStateOf(TextFieldValue(draft.text, TextRange(draft.text.length))) }
            if (field.text != draft.text) field = TextFieldValue(draft.text, TextRange(draft.text.length))
            OutlinedTextField(
                value = field,
                onValueChange = {
                    field = it
                    onText(it.text)
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).then(fieldModifier),
                minLines = 1,
                maxLines = 6,
                placeholder = { Text("Note") },
                readOnly = state == NoteState.VOICE_HELD || state == NoteState.FINISHING,
                supportingText = if (draft.partial.isNotEmpty()) {
                    { Text(draft.partial, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)) }
                } else {
                    null
                },
            )
            clipsSlot()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (lang in listOf("en", "hu")) {
                    FilterChip(
                        selected = draft.language == lang,
                        onClick = { onLanguage(lang) },
                        label = { Text(lang.uppercase()) },
                        enabled = state.canSave,
                    )
                }
                voiceSlot()
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onCancel, enabled = state.canSave) { Text("Cancel") }
                if (draft.existing != null) TextButton(onClick = onDelete, enabled = state.canSave) { Text("Delete") }
                Button(onClick = onSave, enabled = state.canSave) { Text("Save") }
            }
        }
    }
}
