package app.margent.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.margent.core.cursor.DragAxis
import app.margent.core.cursor.DragClassifier
import app.margent.core.cursor.RawChunks
import app.margent.core.cursor.StepAccumulator
import app.margent.core.cursor.cursorAt
import app.margent.core.cursor.sentenceAt
import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.Sentence
import app.margent.core.model.Span
import app.margent.core.note.NoteEvent
import app.margent.core.note.NoteState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import app.margent.settings.ReaderSettings
import app.margent.ui.AppIcons
import app.margent.ui.LanguageMenu
import app.margent.core.diff.CriticMarkup
import app.margent.ui.flag
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Voice entry points, provided by the voice layer (M3). Reading mode: long press starts a
 * voice note on the selected unit, release ends the take.
 */
interface VoiceHooks {
    fun startFromUnit()
    fun release()

    /** Modifier for the note field: hold to dictate (append). */
    @Composable
    fun fieldModifier(): Modifier = Modifier

    @Composable
    fun Indicator() {}

    @Composable
    fun Clips() {}

    object None : VoiceHooks {
        override fun startFromUnit() = Unit
        override fun release() = Unit
    }
}

@Composable
fun ReaderScreen(
    vm: ReaderViewModel,
    settings: ReaderSettings,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    voice: VoiceHooks = VoiceHooks.None,
    /** The note sheet's buttons were swiped to the right (true) or left (false). */
    onSheetSide: (Boolean) -> Unit = {},
    extraMenu: @Composable (close: () -> Unit) -> Unit = {},
    /** SPEC.md → Tutorial: this is the practice document and the tutorial is pending. */
    tutorial: Boolean = false,
    onTutorialDone: () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val note by vm.note.collectAsStateWithLifecycle()
    val noteState by vm.noteState.collectAsStateWithLifecycle()
    val undo by vm.undo.collectAsStateWithLifecycle()
    val annotations by vm.annotations.collectAsStateWithLifecycle()
    val clips by vm.clips.collectAsStateWithLifecycle()
    val rendered by vm.rendered.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var barVisible by remember { mutableStateOf(true) }
    LaunchedEffect(message) {
        if (message != null) {
            kotlinx.coroutines.delay(3_500)
            vm.clearMessage()
        }
    }
    val readyDoc = (state as? ReaderState.Ready)?.doc
    if (mode == ReaderViewModel.Mode.EDIT && readyDoc != null) {
        Box(Modifier.fillMaxSize()) {
            EditorPane(vm, readyDoc, settings)
            MessageLine(message, Modifier.align(Alignment.BottomCenter))
        }
        return
    }
    var showInfo by remember { mutableStateOf(false) }
    var showNotes by remember { mutableStateOf(false) }
    var confirmAccept by remember { mutableStateOf(false) }
    val changeView by vm.changeView.collectAsStateWithLifecycle()
    var sheetTop by remember { mutableFloatStateOf(0f) }
    var focusRequest by remember { mutableStateOf<Pair<Int, Int?>?>(null) }

    // Back = Cancel in note mode; closes the Notes list; otherwise leaves the reader.
    BackHandler(enabled = note != null) { vm.cancelNote() }
    BackHandler(enabled = note == null && showNotes) { showNotes = false }

    Box(Modifier.fillMaxSize()) {
        when (val s = state) {
            ReaderState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is ReaderState.Failed -> Text(
                "Cannot open this document: ${s.message}",
                Modifier.align(Alignment.Center).padding(24.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            is ReaderState.Ready -> UnitReader(
                vm = vm,
                doc = s.doc,
                adapter = remember(s.doc, rendered, settings.rawMonospace, settings.wideTables) {
                    if (rendered && s.doc.document != null) RenderedAdapter(s.doc, settings.wideTables) else RawAdapter(s.doc, settings.rawMonospace)
                },
                settings = settings,
                annotations = annotations,
                note = note,
                sheetTop = sheetTop,
                focusRequest = focusRequest,
                onFocusDone = { focusRequest = null },
                onBarVisible = { barVisible = it },
                onTap = { if (vm.openNote()) barVisible = false },
                onLongPress = {
                    if (vm.openNote(NoteEvent.LONG_PRESS_UNIT)) {
                        barVisible = false
                        voice.startFromUnit()
                    }
                },
                onLongPressRelease = voice::release,
            )
        }
        val ready = (state as? ReaderState.Ready)?.doc
        TopBar(
            visible = barVisible && note == null,
            title = ready?.title ?: "",
            language = ready?.entity?.languageOverride,
            detected = ready?.language,
            onBack = onBack,
            onLanguage = vm::setLanguage,
            rendered = if (ready?.document != null && ready.isMarkdown) rendered else null,
            onRendered = vm::setRendered,
            // SPEC.md → Diffs: a document with Claude's changes is accepted before editing.
            onEdit = if (ready != null && !ready.tooLarge) ({ if (ready.hasChanges) confirmAccept = true else vm.enterEdit() }) else null,
            changeView = if (ready?.hasChanges == true) changeView else null,
            onChangeView = vm::setChangeView,
            onNotes = { showNotes = true },
            onSettings = onOpenSettings,
            onInfo = { showInfo = true },
            extraMenu = extraMenu,
        )
        note?.let { draft ->
            NoteSheet(
                draft = draft,
                state = noteState,
                onText = vm::editText,
                onLanguage = vm::setNoteLanguage,
                onCancel = vm::cancelNote,
                onSave = vm::saveNote,
                onDelete = vm::deleteNote,
                onSheetTop = { sheetTop = it },
                buttonsRight = settings.sheetButtonsRight,
                onButtonsSide = onSheetSide,
                modifier = Modifier.align(Alignment.BottomCenter),
                fieldModifier = voice.fieldModifier(),
                voiceSlot = { voice.Indicator() },
                clipsSlot = { voice.Clips() },
            )
        }
        if (note == null && undo != null) {
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                    Text("Note discarded", Modifier.weight(1f), color = MaterialTheme.colorScheme.inverseOnSurface)
                    TextButton(onClick = vm::undoCancel) { Text("Undo", color = MaterialTheme.colorScheme.inversePrimary) }
                }
            }
        }
        if (showNotes) {
            NotesList(
                annotations = annotations,
                clips = clips,
                onOpen = { a ->
                    showNotes = false
                    val unit = vm.unitOf(a)
                    if (unit != null && a.status == AnchorStatus.ANCHORED) {
                        vm.select(unit.first, unit.second, vm.lastSentenceOf(a) ?: unit.first)
                        focusRequest = unit
                    } else {
                        vm.openExisting(a)
                    }
                },
                onClose = { showNotes = false },
            )
        }
        if (showInfo && ready != null) InfoDialog(ready, annotations.size) { showInfo = false }
        if (confirmAccept) {
            AlertDialog(
                onDismissRequest = { confirmAccept = false },
                title = { Text("Accept Claude's changes and edit?") },
                text = { Text("The marked changes are applied (deletions removed, additions kept) and the document is saved that way. Your notes stay on their text.") },
                confirmButton = { TextButton(onClick = { confirmAccept = false; vm.acceptChangesAndEdit() }) { Text("Accept and edit") } },
                dismissButton = { TextButton(onClick = { confirmAccept = false }) { Text("Cancel") } },
            )
        }
        // SPEC.md → Crash safety: unsaved edits left by a crash are offered back on opening.
        val recovery by vm.editRecovery.collectAsStateWithLifecycle()
        recovery?.let { r ->
            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(r.savedAt))
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Unsaved edits") },
                text = { Text("Margent closed while you were editing this document. Restore the edits you made (last kept at $time)?") },
                confirmButton = { TextButton(onClick = vm::restoreRecoveredEdits) { Text("Restore") } },
                dismissButton = { TextButton(onClick = vm::discardRecoveredEdits) { Text("Discard") } },
            )
        }
        if (note == null && undo == null) MessageLine(message, Modifier.align(Alignment.BottomCenter))
        if (tutorial && state is ReaderState.Ready) {
            val sel by vm.selection.collectAsStateWithLifecycle()
            TutorialOverlay(
                signals = TutorialSignals(
                    sentence = sel.sentence,
                    wordMode = sel.wordMode,
                    isRange = sel.isRange,
                    noteOpen = note != null,
                    voiceHeld = noteState == NoteState.VOICE_HELD,
                    noteCount = annotations.size,
                    rendered = rendered,
                    notesListOpen = showNotes,
                    rangeEnabled = settings.rangeSelection,
                ),
                onComplete = onTutorialDone,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

/** A short-lived message at the bottom (re-anchoring results, Saved). */
@Composable
private fun MessageLine(message: String?, modifier: Modifier) {
    if (message == null) return
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface,
        shape = MaterialTheme.shapes.small,
        modifier = modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth(),
    ) {
        Text(message, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.inverseOnSurface)
    }
}

@Composable
private fun TopBar(
    visible: Boolean,
    title: String,
    language: String?,
    detected: String?,
    onBack: () -> Unit,
    onLanguage: (String?) -> Unit,
    /** Rendered (true) / Raw (false) switch; null when only the raw view exists. */
    rendered: Boolean?,
    onRendered: (Boolean) -> Unit,
    /** Review → Edit; null when editing is not possible (over 1 MB). */
    onEdit: (() -> Unit)?,
    /** SPEC.md → Diffs: the current view when the document has CriticMarkup changes, else null. */
    changeView: CriticMarkup.View? = null,
    onChangeView: (CriticMarkup.View) -> Unit = {},
    onNotes: () -> Unit,
    onSettings: () -> Unit,
    onInfo: () -> Unit,
    extraMenu: @Composable (close: () -> Unit) -> Unit,
) {
    val offset by animateFloatAsState(if (visible) 0f else -1f, tween(180), label = "bar")
    var menu by remember { mutableStateOf(false) }
    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationY = offset * size.height },
    ) {
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = "Back to documents") }
            Text(
                title,
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
            )
            if (onEdit != null) IconButton(onClick = onEdit) { Icon(AppIcons.Edit, contentDescription = "Edit the source") }
            if (rendered != null) {
                // The icon shows the view a tap switches to.
                IconButton(onClick = { onRendered(!rendered) }) {
                    if (rendered) {
                        Icon(AppIcons.Code, contentDescription = "Show the raw source")
                    } else {
                        Icon(AppIcons.Visibility, contentDescription = "Show rendered")
                    }
                }
            }
            if (changeView != null) {
                Box {
                    var open by remember { mutableStateOf(false) }
                    val labels = listOf(CriticMarkup.View.DIFF to "Diff", CriticMarkup.View.EDITED to "Edited", CriticMarkup.View.ORIGINAL to "Original")
                    TextButton(onClick = { open = true }) { Text(labels.first { it.first == changeView }.second) }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        for ((v, label) in labels) {
                            DropdownMenuItem(
                                text = { Text(label) },
                                trailingIcon = { if (v == changeView) Icon(AppIcons.Check, contentDescription = "Selected") },
                                onClick = {
                                    open = false
                                    onChangeView(v)
                                },
                            )
                        }
                    }
                }
            }
            // Language (SPEC.md → Language): a dropdown; a guessed language is marked "auto".
            Box {
                var languages by remember { mutableStateOf(false) }
                TextButton(onClick = { languages = true }) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(flag(language ?: detected ?: "en"), style = MaterialTheme.typography.titleMedium)
                        if (language == null) Text("auto", style = MaterialTheme.typography.labelSmall)
                    }
                }
                LanguageMenu(
                    expanded = languages,
                    onDismiss = { languages = false },
                    current = language,
                    autoLabel = "Auto (guess from the text)",
                    onPick = {
                        languages = false
                        onLanguage(it)
                    },
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(AppIcons.More, contentDescription = "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Notes") }, onClick = { menu = false; onNotes() })
                    extraMenu { menu = false }
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; onSettings() })
                    DropdownMenuItem(text = { Text("Document info") }, onClick = { menu = false; onInfo() })
                }
            }
        }
    }
}

@Composable
private fun InfoDialog(doc: LoadedDocument, notes: Int, onDismiss: () -> Unit) {
    val words = doc.sentences.sumOf { it.words.size }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(doc.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${doc.source.length} characters · ${doc.sentences.size} sentences · $words words · $notes notes")
                Text("Language: ${flag(doc.language)} ${app.margent.core.lang.Languages.englishName(doc.language)}${if (doc.entity.languageOverride == null) " (guessed)" else " (set by you)"}")
                Text("Segmentation: ${doc.buildMs} ms")
                Text(
                    if (doc.entity.localPath != null) "Stored as a copy in the app" else "Opened from its original location",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
}
