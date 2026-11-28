package app.margent.ui.reader

import android.app.Application
import android.os.SystemClock
import app.margent.lang.LanguageDetector
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.margent.app
import app.margent.core.cursor.RawChunks
import app.margent.core.cursor.SentenceHysteresis
import app.margent.core.cursor.WordPos
import app.margent.core.cursor.WordStepper
import app.margent.core.model.Document
import app.margent.core.model.Sentence
import app.margent.core.model.Span
import app.margent.core.segment.DocumentBuilder
import app.margent.core.segment.SentenceRules
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import app.margent.core.anchor.EditTransformer
import app.margent.core.anchor.ReAnchorer
import app.margent.core.anchor.Replace
import app.margent.core.model.AnchorStatus
import app.margent.data.SaveResult
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationMatching
import app.margent.core.model.AnnotationTarget
import app.margent.core.model.UnitKind
import app.margent.core.note.NoteEvent
import app.margent.core.note.NoteMachine
import app.margent.core.note.NoteState
import app.margent.core.note.NoteText
import app.margent.core.voice.VoiceLevel
import app.margent.voice.TakeResult
import app.margent.voice.TranscribeWorker
import app.margent.voice.VoiceTake
import app.margent.data.Clip
import app.margent.data.DocumentEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Everything the raw view needs, built off the main thread. */
class LoadedDocument(
    val entity: DocumentEntity,
    val source: String,
    val chunks: List<Span>,
    /** Null when the document is too large for units (SPEC.md → Size limits). */
    val document: Document?,
    val sentences: List<Sentence>,
    val language: String,
    val buildMs: Long,
    /** Where images resolve (a document from a zip); null for a single file. */
    val bundle: app.margent.data.BundleRef? = null,
) {
    val tooLarge: Boolean get() = document == null
    val title: String get() = entity.displayName
    val isMarkdown: Boolean get() = !entity.displayName.lowercase().endsWith(".txt")
}

sealed interface ReaderState {
    data object Loading : ReaderState
    data class Failed(val message: String) : ReaderState
    class Ready(val doc: LoadedDocument) : ReaderState
}

/** The note being edited in the note sheet. */
data class NoteDraft(
    val target: AnnotationTarget,
    /** Sentence / Word / Table / Image … for the sheet's excerpt line. */
    val kindLabel: String,
    val existing: Annotation?,
    val text: String,
    val language: String,
    val clips: List<Clip> = emptyList(),
    val originalClips: List<Clip> = emptyList(),
    /** Live partial transcript, shown inline in a quieter colour until final (M3). */
    val partial: String = "",
    val id: String = existing?.id ?: UUID.randomUUID().toString(),
)

/** The selection is a pure function of scroll (sentence mode) or of drag steps (word mode). */
data class Selection(val sentence: Int = -1, val word: WordPos? = null) {
    val wordMode: Boolean get() = word != null
}

class ReaderViewModel(app: Application, private val documentId: Long) : AndroidViewModel(app) {
    private val container = app.app
    private val _state = MutableStateFlow<ReaderState>(ReaderState.Loading)
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    /** Rendered review (true) or Raw review (false); Markdown opens rendered. */
    private val _rendered = MutableStateFlow(true)
    val rendered: StateFlow<Boolean> = _rendered.asStateFlow()

    fun setRendered(on: Boolean) {
        _rendered.value = on
    }

    private val _selection = MutableStateFlow(Selection())
    val selection: StateFlow<Selection> = _selection.asStateFlow()

    /** Hysteresis threshold in px, set by the screen from 4 dp. */
    var hysteresis = SentenceHysteresis(12f)
        private set

    fun setHysteresisPx(px: Float) {
        hysteresis = SentenceHysteresis(px).also { if (_selection.value.sentence >= 0) it.reset(_selection.value.sentence) }
    }

    private fun load(languageOverride: String? = null, keepOverride: Boolean = false) {
        viewModelScope.launch {
            try {
                val opened = container.documents.load(documentId)
                val override = if (keepOverride) languageOverride else opened.entity.languageOverride
                val extra = container.settings.settings.value.extraAbbreviations
                val loaded = withContext(Dispatchers.Default) {
                    val t0 = SystemClock.elapsedRealtime()
                    val tooLarge = opened.text.toByteArray(Charsets.UTF_8).size > MAX_BYTES
                    val doc = if (tooLarge) {
                        null
                    } else {
                        // SPEC.md → Language: the reader's choice, else Android's on-device detector.
                        val language = override ?: LanguageDetector.guess(getApplication(), opened.text)
                        DocumentBuilder(container.segmenter, SentenceRules(extra)).build(opened.text, opened.isMarkdown, language)
                    }
                    LoadedDocument(
                        entity = opened.entity.copy(languageOverride = override),
                        source = opened.text,
                        chunks = RawChunks.split(opened.text),
                        document = doc,
                        sentences = doc?.sentencesFor(raw = true).orEmpty(),
                        language = doc?.language ?: override ?: "en",
                        buildMs = SystemClock.elapsedRealtime() - t0,
                        bundle = opened.bundle,
                    )
                }
                if (opened.changedOutside) reAnchorAfterExternalEdit(opened.text)
                val previous = (_state.value as? ReaderState.Ready)?.doc
                _onlineAllowed.value = loaded.entity.allowOnlineStt
                currentSha = loaded.entity.contentSha256
                _state.value = ReaderState.Ready(loaded)
                pendingCursor?.let { at ->
                    pendingCursor = null
                    if (loaded.sentences.isNotEmpty()) {
                        val idx = app.margent.core.cursor.sentenceAt(loaded.sentences, at)
                        _selection.value = Selection(idx)
                        hysteresis.reset(idx)
                    }
                    return@launch
                }
                // Re-segmenting (language switch) keeps the reader on the same text.
                if (previous != null && _selection.value.sentence >= 0 && loaded.sentences.isNotEmpty()) {
                    val offset = previous.sentences.getOrNull(_selection.value.sentence)?.start ?: 0
                    val idx = app.margent.core.cursor.sentenceAt(loaded.sentences, offset)
                    _selection.value = Selection(idx)
                    hysteresis.reset(idx)
                }
            } catch (e: Exception) {
                _state.value = ReaderState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** null = automatic (guess from the text). */
    fun setLanguage(language: String?) {
        viewModelScope.launch {
            container.documents.setLanguage(documentId, language)
            load(language, keepOverride = true)
        }
    }

    private fun sentences(): List<Sentence> = (_state.value as? ReaderState.Ready)?.doc?.sentences.orEmpty()

    // ── Sentence mode ────────────────────────────────────────────────────────

    /** The reading cursor moved into [sentence] after [scrollPos] px of scroll. */
    fun onCursor(scrollPos: Float, sentence: Int) {
        if (sentence < 0 || _selection.value.wordMode || _noteState.value.inNoteMode) return
        val selected = hysteresis.update(scrollPos, sentence)
        if (selected != _selection.value.sentence) _selection.value = Selection(selected)
    }

    /**
     * Scrolling came to rest with the cursor in [sentence]: hysteresis only damps flicker
     * while moving, so at rest the selection follows the focus line (a fling passes sentences
     * too fast for the 4 dp rule, and may stop abruptly at the end of the document).
     */
    fun settleCursor(sentence: Int) {
        if (sentence < 0 || _selection.value.wordMode || _noteState.value.inNoteMode) return
        hysteresis.reset(sentence)
        if (sentence != _selection.value.sentence) _selection.value = Selection(sentence)
    }

    // ── Word mode ────────────────────────────────────────────────────────────

    /** Applies [steps] word steps (positive = forward). Returns true when the sentence changed. */
    fun stepWords(steps: Int): Boolean {
        val s = sentences()
        if (s.isEmpty() || steps == 0 || _noteState.value.inNoteMode) return false
        val current = _selection.value
        val startSentence = current.sentence.coerceIn(0, s.size - 1)
        var pos = current.word ?: WordStepper.enter(s, startSentence, forward = steps > 0)
        val remaining = if (current.word == null) steps - (if (steps > 0) 1 else -1) else steps
        pos = WordStepper.steps(s, pos, remaining)
        _selection.value = Selection(pos.sentence, pos)
        return pos.sentence != current.sentence
    }

    /** A vertical drag ends word mode; the sentence of the current word stays selected. */
    fun exitWordMode() {
        val current = _selection.value
        if (!current.wordMode || _noteState.value.inNoteMode) return
        _selection.value = Selection(current.sentence)
        hysteresis.reset(current.sentence)
    }

    /** After a programmatic scroll: restart hysteresis on the selected sentence. */
    fun resetHysteresis() {
        val s = _selection.value.sentence
        if (s >= 0) hysteresis.reset(s)
    }

    /** Selects a unit directly (Notes list), in word mode when [word] is given. */
    fun select(sentence: Int, word: Int?) {
        _selection.value = if (word == null) Selection(sentence) else Selection(sentence, WordPos(sentence, word))
        hysteresis.reset(sentence)
    }

    // ── Notes (SPEC.md → Note mode) ──────────────────────────────────────────

    val annotations: StateFlow<List<Annotation>> = container.annotations.forDocument(documentId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val clips: StateFlow<List<Clip>> = container.annotations.clipsForDocument(documentId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _note = MutableStateFlow<NoteDraft?>(null)
    val note: StateFlow<NoteDraft?> = _note.asStateFlow()

    private val _noteState = MutableStateFlow(NoteState.READING)
    val noteState: StateFlow<NoteState> = _noteState.asStateFlow()

    /** A cancelled draft with typed or dictated text, restorable for 5 s. */
    private val _undo = MutableStateFlow<NoteDraft?>(null)
    val undo: StateFlow<NoteDraft?> = _undo.asStateFlow()
    private var undoJob: Job? = null

    private val prefs = app.getSharedPreferences("note-language", android.content.Context.MODE_PRIVATE)

    fun transition(event: NoteEvent): Boolean {
        val next = NoteMachine.next(_noteState.value, event) ?: return false
        _noteState.value = next
        return true
    }

    /** The unit under the selection, as an annotation target, or null when nothing is selected. */
    private fun selectedTarget(doc: LoadedDocument): Pair<AnnotationTarget, String>? {
        val sel = _selection.value
        val s = doc.sentences.getOrNull(sel.sentence) ?: return null
        val word = sel.word?.takeIf { it.word >= 0 }?.let { s.words.getOrNull(it.word) }
        return if (word != null) {
            AnnotationTarget.of(doc.source, UnitKind.WORD, word.start, word.end) to "Word"
        } else {
            AnnotationTarget.of(doc.source, UnitKind.SENTENCE, s.start, s.end) to kindLabel(s.kind)
        }
    }

    /** Opens the note for exactly the selected unit: the existing one on that span, or a new one. */
    fun openNote(event: NoteEvent = NoteEvent.TAP_UNIT): Boolean {
        val doc = (_state.value as? ReaderState.Ready)?.doc ?: return false
        if (_noteState.value != NoteState.READING) return false
        val (target, label) = selectedTarget(doc) ?: return false
        val existing = annotations.value.firstOrNull {
            it.status == AnchorStatus.ANCHORED && it.target.unitKind == target.unitKind &&
                AnnotationMatching.sameSpan(doc.source, it.target.span, target.span)
        }
        val language = existing?.language ?: prefs.getString("doc-$documentId", null) ?: doc.language
        startDraft(NoteDraft(target, label, existing, existing?.text.orEmpty(), language))
        return transition(event)
    }

    /** Opens an existing annotation from the Notes list. */
    fun openExisting(a: Annotation) {
        if (_noteState.value != NoteState.READING) return
        startDraft(NoteDraft(a.target, if (a.target.unitKind == UnitKind.WORD) "Word" else "Sentence", a, a.text, a.language))
        transition(NoteEvent.TAP_UNIT)
    }

    private fun startDraft(draft: NoteDraft) {
        _undo.value = null
        _note.value = draft
        val existing = draft.existing ?: return
        viewModelScope.launch {
            val clips = container.annotations.clips(existing.id)
            _note.value = _note.value?.takeIf { it.existing?.id == existing.id }?.copy(clips = clips, originalClips = clips)
        }
    }

    fun editText(text: String) {
        _note.value = _note.value?.copy(text = text)
    }

    fun setNoteLanguage(language: String) {
        _note.value = _note.value?.copy(language = language)
        prefs.edit().putString("doc-$documentId", language).apply()
    }

    fun updateDraft(transform: (NoteDraft) -> NoteDraft) {
        _note.value = _note.value?.let(transform)
    }

    /** Save; empty text and no clips deletes the note (SPEC.md → Note mode). */
    fun saveNote() {
        val draft = _note.value ?: return
        if (!_noteState.value.canSave) return
        val docId = documentId
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            if (draft.text.isBlank() && draft.clips.isEmpty()) {
                draft.existing?.let { container.annotations.delete(it.id) }
            } else {
                val a = Annotation(
                    id = draft.existing?.id ?: draft.id,
                    target = draft.target,
                    text = draft.text.trim(),
                    language = draft.language,
                    status = AnchorStatus.ANCHORED,
                    createdAt = draft.existing?.createdAt ?: now,
                    modifiedAt = now,
                )
                container.annotations.save(docId, a, draft.clips)
                if (draft.clips.any { it.transcriptStatus == "PENDING" }) TranscribeWorker.enqueue(getApplication())
            }
        }
        closeNote(NoteEvent.SAVE)
    }

    fun deleteNote() {
        val draft = _note.value ?: return
        if (!_noteState.value.canSave) return
        draft.existing?.let { viewModelScope.launch { container.annotations.delete(it.id) } }
        closeNote(NoteEvent.SAVE)
    }

    /** Cancel (also Back): discards changes; typed or dictated text stays restorable for 5 s. */
    fun cancelNote() {
        val draft = _note.value ?: return
        if (!_noteState.value.canSave) return
        val changed = draft.text != (draft.existing?.text ?: "") || draft.clips != draft.originalClips
        // Clips recorded in this draft and not saved are discarded with it.
        val newClips = draft.clips.filter { c -> draft.originalClips.none { it.id == c.id } }
        closeNote(NoteEvent.CANCEL)
        if (changed) {
            _undo.value = draft
            undoJob?.cancel()
            undoJob = viewModelScope.launch {
                delay(5_000)
                if (_undo.value === draft) {
                    _undo.value = null
                    for (c in newClips) container.annotations.clipFile(c.annotationId, c.id).delete()
                }
            }
        }
    }

    fun undoCancel() {
        val draft = _undo.value ?: return
        if (_noteState.value != NoteState.READING) return
        _undo.value = null
        undoJob?.cancel()
        _note.value = draft
        transition(NoteEvent.TAP_UNIT)
    }

    // ── Voice (SPEC.md → Speech recognition) ─────────────────────────────────

    private var take: VoiceTake? = null
    private val _voiceLevel = MutableStateFlow<VoiceLevel?>(null)
    val voiceLevel: StateFlow<VoiceLevel?> = _voiceLevel.asStateFlow()
    private val _recordingSince = MutableStateFlow<Long?>(null)
    val recordingSince: StateFlow<Long?> = _recordingSince.asStateFlow()

    private val _onlineAllowed = MutableStateFlow(true)
    val onlineAllowed: StateFlow<Boolean> = _onlineAllowed.asStateFlow()

    fun setOnlineAllowed(allow: Boolean) {
        _onlineAllowed.value = allow
        viewModelScope.launch { container.documents.setAllowOnline(documentId, allow) }
    }

    /**
     * Starts a take: from the unit's long press (the note opened in VOICE_HELD) or from holding
     * the note field (HOLD_FIELD). Returns false when nothing was started.
     */
    fun startVoice(fromField: Boolean): Boolean {
        val draft = _note.value ?: return false
        if (fromField && !transition(NoteEvent.HOLD_FIELD)) return false
        if (_noteState.value != NoteState.VOICE_HELD) return false
        val clipId = UUID.randomUUID().toString()
        val file = container.annotations.clipFile(draft.id, clipId)
        val vs = container.voiceSettings
        val choice = vs.choice()
        val lang = draft.language
        _voiceLevel.value = null
        _recordingSince.value = android.os.SystemClock.elapsedRealtime()
        take = VoiceTake(
            context = getApplication(),
            choice = choice,
            language = lang,
            onlineAllowed = _onlineAllowed.value,
            keepAudio = vs.state.value.keepAudio,
            knownLevel = vs.level(choice.key, lang),
            languageSwitch = vs.state.value.languageSwitch,
            switchLanguages = listOfNotNull((_state.value as? ReaderState.Ready)?.doc?.language),
            clipFile = file,
            scope = viewModelScope,
            onPartial = { p -> updateDraft { it.copy(partial = p) } },
            onSegment = { seg -> updateDraft { it.copy(text = NoteText.appendDictation(it.text, seg), partial = "") } },
            onLevel = { level ->
                _voiceLevel.value = level
                if (level != VoiceLevel.L3) vs.recordLevel(choice.key, lang, level)
            },
            onDone = { result -> onTakeDone(clipId, lang, result) },
        ).also { it.start() }
        container.stopActiveVoice = ::releaseVoice
        return true
    }

    /** Finger up (or the app went to the background): Finishing until the final text lands. */
    fun releaseVoice() {
        if (_noteState.value != NoteState.VOICE_HELD) return
        transition(NoteEvent.RELEASE)
        _recordingSince.value = null
        take?.release() ?: onTakeDone("", "", null)
    }

    /** The take could not start (no microphone permission): settle in Idle. */
    fun abortVoiceStart() {
        if (_noteState.value == NoteState.VOICE_HELD) transition(NoteEvent.RELEASE)
        _recordingSince.value = null
        if (_noteState.value == NoteState.FINISHING) transition(NoteEvent.FINAL_TEXT)
    }

    private fun onTakeDone(clipId: String, language: String, result: TakeResult?) {
        take = null
        if (container.stopActiveVoice == ::releaseVoice) container.stopActiveVoice = null
        if (result?.clip != null) {
            updateDraft { d ->
                val clip = Clip(
                    id = clipId,
                    annotationId = d.id,
                    fileName = result.clip.name,
                    durationMs = result.durationMs,
                    transcript = result.transcript,
                    language = language,
                    level = result.level.name,
                    transcriptStatus = when {
                        result.pending -> "PENDING"
                        result.failed -> "FAILED"
                        else -> "DONE"
                    },
                    createdAt = System.currentTimeMillis(),
                    position = d.clips.size,
                )
                d.copy(clips = d.clips + clip, partial = "")
            }
        } else {
            updateDraft { it.copy(partial = "") }
        }
        if (_noteState.value == NoteState.FINISHING) transition(NoteEvent.FINAL_TEXT)
    }

    fun removeClip(clipId: String) {
        container.clipPlayer.stop()
        updateDraft { d -> d.copy(clips = d.clips.filter { it.id != clipId }.mapIndexed { i, c -> c.copy(position = i) }) }
    }

    override fun onCleared() {
        take?.release()
        container.clipPlayer.stop()
    }

    private fun closeNote(event: NoteEvent) {
        transition(event)
        _note.value = null
        _noteState.value = NoteState.READING
    }

    private fun kindLabel(kind: Sentence.Kind): String = when (kind) {
        Sentence.Kind.SENTENCE -> "Sentence"
        Sentence.Kind.HEADING -> "Heading"
        Sentence.Kind.CODE -> "Code block"
        Sentence.Kind.TABLE -> "Table"
        Sentence.Kind.TABLE_ROW -> "Table row"
        Sentence.Kind.IMAGE -> "Image"
        Sentence.Kind.HTML -> "HTML"
        Sentence.Kind.FRONT_MATTER -> "Front matter"
        Sentence.Kind.MATH -> "Formula"
    }

    /** The sentence (and word) of the unit an annotation sits on, if it matches one. */
    fun unitOf(a: Annotation): Pair<Int, Int?>? {
        val doc = (_state.value as? ReaderState.Ready)?.doc ?: return null
        val src = doc.source
        val idx = app.margent.core.cursor.sentenceAt(doc.sentences, a.target.start)
        val s = doc.sentences.getOrNull(idx) ?: return null
        return if (a.target.unitKind == UnitKind.WORD) {
            val w = s.words.indexOfFirst { AnnotationMatching.sameSpan(src, it.span, a.target.span) }
            if (w >= 0) idx to w else idx to null
        } else {
            idx to null
        }
    }

    // ── External edits and edit mode (SPEC.md → Edit mode, External edits) ────

    private val _message = MutableStateFlow<String?>(null)
    /** A one-off message for the snackbar line (re-anchoring results, save errors). */
    val message: StateFlow<String?> = _message.asStateFlow()

    fun clearMessage() {
        _message.value = null
    }

    /** Content hash at the last open or save: the conflict check compares the file on disk to it. */
    private var currentSha: String = ""

    /** The file changed outside the app: re-anchor every note against the new text. */
    private suspend fun reAnchorAfterExternalEdit(text: String) {
        val all = container.annotations.all(documentId)
        if (all.isEmpty()) return
        val results = withContext(Dispatchers.Default) {
            all.map { if (it.status == AnchorStatus.ORPHANED) ReAnchorer.Result(it, ReAnchorer.How.ORPHANED) else ReAnchorer.reAnchor(it, text) }
        }
        container.annotations.saveAll(documentId, results.map { it.annotation })
        val moved = results.count { it.how == ReAnchorer.How.EXACT || it.how == ReAnchorer.How.FUZZY }
        val detached = results.count { it.how == ReAnchorer.How.ORPHANED && it.annotation.status == AnchorStatus.ORPHANED } -
            all.count { it.status == AnchorStatus.ORPHANED }
        if (moved > 0 || detached > 0) {
            _message.value = "The file changed outside Margent: $moved note(s) re-anchored" +
                if (detached > 0) ", $detached detached (see Notes)" else ""
        }
    }

    enum class Mode { REVIEW, EDIT }

    private val _mode = MutableStateFlow(Mode.REVIEW)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    /** The editor's text state; non-null in edit mode. */
    var editState: TextFieldState? = null
        private set
    private var editBase = ""
    private var editJob: Job? = null

    /** Annotations transformed live while editing; persisted on Save. */
    private val _editAnnotations = MutableStateFlow<List<Annotation>>(emptyList())
    val editAnnotations: StateFlow<List<Annotation>> = _editAnnotations.asStateFlow()

    private val _dirty = MutableStateFlow(false)
    val dirty: StateFlow<Boolean> = _dirty.asStateFlow()

    enum class SaveIssue { CONFLICT, NOT_WRITABLE }

    private val _saveIssue = MutableStateFlow<SaveIssue?>(null)
    val saveIssue: StateFlow<SaveIssue?> = _saveIssue.asStateFlow()

    fun dismissSaveIssue() {
        _saveIssue.value = null
    }

    /** Edit mode on the source, with the cursor at the selected unit. */
    fun enterEdit() {
        val doc = (_state.value as? ReaderState.Ready)?.doc ?: return
        if (doc.tooLarge || _noteState.value.inNoteMode) return
        val at = doc.sentences.getOrNull(_selection.value.sentence)?.start ?: 0
        val state = TextFieldState(doc.source, TextRange(at))
        editState = state
        editBase = doc.source
        cleanText = doc.source
        _editAnnotations.value = annotations.value
        _dirty.value = false
        _mode.value = Mode.EDIT
        editJob?.cancel()
        editJob = viewModelScope.launch {
            snapshotFlow { state.text.toString() }.collect { onEdited(it) }
        }
    }

    /** The text as last written to disk; unsaved changes are anything different from it. */
    private var cleanText = ""

    private fun onEdited(text: String) {
        val r = Replace.between(editBase, text) ?: return
        _editAnnotations.value = EditTransformer.apply(_editAnnotations.value, r, text)
        editBase = text
        _dirty.value = text != cleanText
    }

    fun undo() = editState?.undoState?.undo()
    fun redo() = editState?.undoState?.redo()

    /** Writes the edited text back; on success the transformed annotations are saved too. */
    fun save(overwrite: Boolean = false) {
        val state = editState ?: return
        val text = state.text.toString()
        viewModelScope.launch {
            when (val r = container.documents.save(documentId, text, currentSha, overwrite)) {
                is SaveResult.Saved -> afterSave(r.sha256, text)
                SaveResult.Conflict -> _saveIssue.value = SaveIssue.CONFLICT
                SaveResult.NotWritable -> _saveIssue.value = SaveIssue.NOT_WRITABLE
            }
        }
    }

    fun saveAsCopy(target: android.net.Uri) {
        val state = editState ?: return
        val text = state.text.toString()
        _saveIssue.value = null
        viewModelScope.launch {
            when (val r = container.documents.saveAsCopy(documentId, text, target)) {
                is SaveResult.Saved -> afterSave(r.sha256, text)
                else -> _message.value = "Could not write the copy."
            }
        }
    }

    private suspend fun afterSave(sha: String, text: String) {
        currentSha = sha
        _saveIssue.value = null
        container.annotations.saveAll(documentId, _editAnnotations.value)
        savedText = text
        cleanText = text
        _dirty.value = editState?.text?.toString() != text
        _message.value = "Saved"
    }

    /** The text as last saved during this edit session; the reader re-segments from it. */
    private var savedText: String? = null

    /**
     * Leaves edit mode. Saved changes are re-segmented in the background; unsaved ones are
     * dropped (the caller asks first). The unit at the editor's cursor becomes the selection.
     */
    fun leaveEdit() {
        val state = editState
        val cursor = state?.selection?.start ?: 0
        editJob?.cancel()
        editState = null
        _mode.value = Mode.REVIEW
        _dirty.value = false
        if (savedText != null) {
            savedText = null
            pendingCursor = cursor
            load()
        }
    }

    /** After re-segmenting, select the sentence at this source offset. */
    private var pendingCursor: Int? = null

    // Last in the class: every property above is initialised before loading starts.
    init {
        load()
    }

    companion object {
        /** SPEC.md → Size limits: above 1 MB, raw view without units. */
        const val MAX_BYTES = 1_048_576

        fun factory(app: Application, id: Long) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(app, id) as T
        }
    }
}
