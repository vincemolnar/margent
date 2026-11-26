package app.margent.core.segment

import app.margent.core.model.Span

/**
 * ICU sentence and word boundaries (SPEC.md → Segmentation). Implemented on Android by
 * android.icu.text.BreakIterator and in JVM tests by ICU4J; :core stays free of both.
 */
interface Segmenter {
    /**
     * Sentence boundaries of [text] for [language] ("en" or "hu"): every offset where a new
     * sentence starts, excluding 0 and text.length, ascending.
     */
    fun sentenceBreaks(text: String, language: String): List<Int>

    /** Word segments of [text] whose rule status is not WORD_NONE (letters, numbers, ideographs). */
    fun words(text: String, language: String): List<Span>
}
