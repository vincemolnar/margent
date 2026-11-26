package app.margent.segment

import android.icu.text.BreakIterator
import android.icu.util.ULocale
import app.margent.core.model.Span
import app.margent.core.segment.Segmenter

/** android.icu implementation of the core Segmenter; mirrors the ICU4J one used in JVM tests. */
class IcuSegmenter : Segmenter {
    override fun sentenceBreaks(text: String, language: String): List<Int> {
        val it = BreakIterator.getSentenceInstance(ULocale.forLanguageTag(language))
        it.setText(text)
        val out = ArrayList<Int>()
        var b = it.next()
        while (b != BreakIterator.DONE) {
            if (b in 1 until text.length) out += b
            b = it.next()
        }
        return out
    }

    override fun words(text: String, language: String): List<Span> {
        val it = BreakIterator.getWordInstance(ULocale.forLanguageTag(language))
        it.setText(text)
        val out = ArrayList<Span>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            if (it.ruleStatus != BreakIterator.WORD_NONE) out += Span(start, end)
            start = end
            end = it.next()
        }
        return out
    }
}
