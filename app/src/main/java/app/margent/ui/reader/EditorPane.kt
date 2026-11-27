package app.margent.ui.reader

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.margent.core.model.AnchorStatus
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import app.margent.settings.ReaderSettings
import app.margent.ui.AppIcons

/**
 * SPEC.md → Edit mode: a full-screen text field on the source (TextFieldState, undo/redo,
 * optional monospace). Annotated spans keep a faint tint; their offsets follow every change.
 * Saving writes back through SAF after a conflict check.
 */
@Composable
fun EditorPane(vm: ReaderViewModel, doc: LoadedDocument, settings: ReaderSettings) {
    val state = vm.editState ?: return
    val dirty by vm.dirty.collectAsStateWithLifecycle()
    val issue by vm.saveIssue.collectAsStateWithLifecycle()
    val notes by vm.editAnnotations.collectAsStateWithLifecycle()
    var confirmLeave by remember { mutableStateOf(false) }
    // Edit mode starts with the cursor at the selected unit, focused, so keys go to the text.
    val focus = remember { FocusRequester() }
    LaunchedEffect(state) { runCatching { focus.requestFocus() } }
    val noteColor = settings.noteColor.takeIf { it != 0 }?.let { androidx.compose.ui.graphics.Color(it) } ?: MaterialTheme.colorScheme.tertiary
    val tint = noteColor.copy(alpha = (0.07f * settings.highlightStrength).coerceAtMost(0.85f))
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) vm.saveAsCopy(uri)
    }

    androidx.activity.compose.BackHandler { if (dirty) confirmLeave = true else vm.leaveEdit() }

    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (dirty) confirmLeave = true else vm.leaveEdit() }) { Icon(AppIcons.Back, contentDescription = "Back to review") }
                Text(
                    (if (dirty) "● " else "") + doc.title,
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                )
                IconButton(onClick = { vm.undo() }, enabled = state.undoState.canUndo) { Icon(AppIcons.Undo, contentDescription = "Undo") }
                IconButton(onClick = { vm.redo() }, enabled = state.undoState.canRedo) { Icon(AppIcons.Redo, contentDescription = "Redo") }
                FilledIconButton(onClick = { vm.save() }, enabled = dirty) { Icon(AppIcons.Check, contentDescription = "Save") }
            }
        }
        val spans = notes.filter { it.status == AnchorStatus.ANCHORED }.map { it.target.span }
        BasicTextField(
            state = state,
            modifier = Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp, vertical = 12.dp).focusRequester(focus),
            textStyle = rawStyle(settings.rawMonospace).let { it.copy(fontSize = it.fontSize * settings.textScale) },
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            outputTransformation = OutputTransformation {
                for (s in spans) {
                    if (s.start < s.end && s.end <= length) addStyle(SpanStyle(background = tint), s.start, s.end)
                }
            },
        )
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Unsaved changes") },
            text = { Text("Save them before leaving edit mode?") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; vm.save() }) { Text("Save") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmLeave = false; vm.leaveEdit() }) { Text("Discard") }
                    TextButton(onClick = { confirmLeave = false }) { Text("Stay") }
                }
            },
        )
    }
    when (issue) {
        ReaderViewModel.SaveIssue.CONFLICT -> AlertDialog(
            onDismissRequest = vm::dismissSaveIssue,
            title = { Text("The file changed on disk") },
            text = { Text("Someone or something changed ${doc.title} since you opened it.") },
            confirmButton = { TextButton(onClick = { vm.dismissSaveIssue(); vm.save(overwrite = true) }) { Text("Overwrite") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.dismissSaveIssue(); saveAs.launch(doc.title) }) { Text("Save as copy") }
                    TextButton(onClick = vm::dismissSaveIssue) { Text("Cancel") }
                }
            },
        )
        ReaderViewModel.SaveIssue.NOT_WRITABLE -> AlertDialog(
            onDismissRequest = vm::dismissSaveIssue,
            title = { Text("Cannot write to the original") },
            text = { Text("Margent has no write access to this file. Save a copy instead?") },
            confirmButton = { TextButton(onClick = { vm.dismissSaveIssue(); saveAs.launch(doc.title) }) { Text("Save as copy") } },
            dismissButton = { TextButton(onClick = vm::dismissSaveIssue) { Text("Cancel") } },
        )
        null -> Unit
    }
}
