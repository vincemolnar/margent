package app.margent.ui.reader

import android.app.Application
import android.os.SystemClock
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
import app.margent.data.DocumentEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
) {
    val tooLarge: Boolean get() = document == null
    val title: String get() = entity.displayName
}

sealed interface ReaderState {
    data object Loading : ReaderState
    data class Failed(val message: String) : ReaderState
    class Ready(val doc: LoadedDocument) : ReaderState
}

/** The selection is a pure function of scroll (sentence mode) or of drag steps (word mode). */
data class Selection(val sentence: Int = -1, val word: WordPos? = null) {
    val wordMode: Boolean get() = word != null
}

class ReaderViewModel(app: Application, private val documentId: Long) : AndroidViewModel(app) {
    private val container = app.app
    private val _state = MutableStateFlow<ReaderState>(ReaderState.Loading)
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    private val _selection = MutableStateFlow(Selection())
    val selection: StateFlow<Selection> = _selection.asStateFlow()

    /** Hysteresis threshold in px, set by the screen from 4 dp. */
    var hysteresis = SentenceHysteresis(12f)
        private set

    init {
        load()
    }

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
                        DocumentBuilder(container.segmenter, SentenceRules(extra)).build(opened.text, opened.isMarkdown, override)
                    }
                    LoadedDocument(
                        entity = opened.entity.copy(languageOverride = override),
                        source = opened.text,
                        chunks = RawChunks.split(opened.text),
                        document = doc,
                        sentences = doc?.sentencesFor(raw = true).orEmpty(),
                        language = doc?.language ?: override ?: "en",
                        buildMs = SystemClock.elapsedRealtime() - t0,
                    )
                }
                val previous = (_state.value as? ReaderState.Ready)?.doc
                _state.value = ReaderState.Ready(loaded)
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
        if (sentence < 0 || _selection.value.wordMode) return
        val selected = hysteresis.update(scrollPos, sentence)
        if (selected != _selection.value.sentence) _selection.value = Selection(selected)
    }

    // ── Word mode ────────────────────────────────────────────────────────────

    /** Applies [steps] word steps (positive = forward). Returns true when the sentence changed. */
    fun stepWords(steps: Int): Boolean {
        val s = sentences()
        if (s.isEmpty() || steps == 0) return false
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
        if (!current.wordMode) return
        _selection.value = Selection(current.sentence)
        hysteresis.reset(current.sentence)
    }

    /** After a programmatic scroll: restart hysteresis on the selected sentence. */
    fun resetHysteresis() {
        val s = _selection.value.sentence
        if (s >= 0) hysteresis.reset(s)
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
