package app.margent.core.segment

import app.margent.core.model.Block
import app.margent.core.model.BlockKind
import app.margent.core.model.Document
import app.margent.core.model.InlineText
import app.margent.core.model.Sentence
import app.margent.core.model.Span
import app.margent.core.model.Word
import app.margent.core.diff.CriticMarkup
import app.margent.core.parse.MarkdownParser
import app.margent.core.parse.PlainTextParser

/**
 * source → blocks → sentence and word units, in source coordinates (SPEC.md → Document model
 * and segmentation). Pure; runs off the main thread on Android.
 */
class DocumentBuilder(
    private val segmenter: Segmenter,
    private val rules: SentenceRules = SentenceRules(),
) {
    /** [view]: which side of a document's CriticMarkup changes to show (SPEC.md → Diffs). */
    fun build(source: String, markdown: Boolean, language: String? = null, view: CriticMarkup.View? = null): Document {
        val lang = language ?: LanguageGuess.guess(source)
        val parsed = if (markdown) MarkdownParser.parse(source, view) else PlainTextParser.parse(source)
        val sentences = ArrayList<Sentence>()
        parsed.blocks.forEachIndexed { index, block -> units(source, block, index, lang, sentences) }
        // Deleted text is shown in the original and diff views but never holds units.
        // Units never cover deleted text (no notes on it), the marks, or text the view hides
        // (additions in the original view); sentence widening over hidden text would.
        val deleted = if (markdown && view != null) {
            CriticMarkup.changes(source).flatMap { c ->
                listOfNotNull(c.deleted) + c.delimiters + (if (view == CriticMarkup.View.ORIGINAL) listOfNotNull(c.inserted) else emptyList())
            }
        } else {
            emptyList()
        }
        val kept = if (deleted.isEmpty()) {
            sentences
        } else {
            // One lookup table: a check per character against every span was quadratic.
            val isDeleted = BooleanArray(source.length)
            for (d in deleted) for (i in d.start until d.end) isDeleted[i] = true
            sentences.mapNotNull { withoutDeleted(source, it, isDeleted) }
        }
        return Document(source, parsed.blocks, kept, parsed.markup, lang, parsed.images)
    }

    /**
     * [s] without deleted text: words lose their deleted parts, the sentence is trimmed to its
     * kept ends; null when nothing with a letter or digit is left.
     */
    private fun withoutDeleted(src: String, s: Sentence, deleted: BooleanArray): Sentence? {
        fun isDeleted(i: Int) = deleted[i]
        fun hasContent(a: Int, b: Int) = (a until b).any { !isDeleted(it) && src[it].isLetterOrDigit() }
        if (!hasContent(s.start, s.end)) return null
        var start = s.start
        while (start < s.end && (isDeleted(start) || src[start].isWhitespace() || src[start] == CriticMarkup.HIDDEN)) start++
        var end = s.end
        while (end > start && (isDeleted(end - 1) || src[end - 1].isWhitespace())) end--
        val words = s.words.flatMap { w ->
            val pieces = ArrayList<Word>()
            var a = w.start
            while (a < w.end) {
                while (a < w.end && isDeleted(a)) a++
                var b = a
                while (b < w.end && !isDeleted(b)) b++
                if (b > a && hasContent(a, b)) pieces += Word(a, b)
                a = b
            }
            pieces
        }
        return s.copy(start = start, end = end, words = words)
    }

    private fun units(src: String, block: Block, index: Int, lang: String, out: MutableList<Sentence>) {
        when (block.kind) {
            BlockKind.PROSE -> prose(block.inline!!, index, lang, out)
            BlockKind.HEADING -> {
                val inline = block.inline ?: return
                if (inline.text.isBlank()) return
                out += Sentence(block.source.start, block.source.end, words(inline, blockWords(inline, lang), Span(0, inline.text.length)), Sentence.Kind.HEADING, index)
            }
            BlockKind.CODE -> out += lineUnit(src, block, index, Sentence.Kind.CODE)
            BlockKind.HTML -> out += lineUnit(src, block, index, Sentence.Kind.HTML)
            // Display math: one sentence, each formula line a word.
            BlockKind.MATH -> if (block.lines.isNotEmpty()) out += lineUnit(src, block, index, Sentence.Kind.MATH)
            BlockKind.FRONT_MATTER -> out += lineUnit(src, block, index, Sentence.Kind.FRONT_MATTER).copy(rawOnly = true)
            BlockKind.IMAGE -> out += Sentence(block.source.start, block.source.end, emptyList(), Sentence.Kind.IMAGE, index)
            BlockKind.RULE -> Unit
            // SPEC.md → Document model: a table row is a sentence and a cell a word, always.
            BlockKind.TABLE -> for (row in block.rows) {
                val span = trimmedRow(src, row.source)
                if (span.isEmpty) continue
                out += Sentence(span.start, span.end, row.cells.filter { !it.isEmpty }.map { Word(it.start, it.end) }, Sentence.Kind.TABLE_ROW, index)
            }
        }
    }

    private fun trimmedRow(src: String, s: Span): Span {
        var a = s.start
        var b = s.end
        while (a < b && src[a].isWhitespace()) a++
        while (b > a && src[b - 1].isWhitespace()) b--
        return Span(a, b)
    }

    private fun lineUnit(src: String, block: Block, index: Int, kind: Sentence.Kind): Sentence {
        val span = trimmedRow(src, block.source)
        return Sentence(span.start, span.end, block.lines.map { Word(it.start, it.end) }, kind, index)
    }

    /** The text ICU sees: hard line breaks become spaces, so they do not end a sentence. */
    private fun segmentationText(inline: InlineText): String {
        if (inline.hardBreaks.isEmpty()) return inline.text
        val chars = inline.text.toCharArray()
        for (r in inline.hardBreaks) if (r < chars.size && chars[r] == '\n') chars[r] = ' '
        return String(chars)
    }

    private fun prose(inline: InlineText, index: Int, lang: String, out: MutableList<Sentence>) {
        val text = segmentationText(inline)
        if (text.isBlank()) return
        val zones = inline.atoms.map { it.rendered }
        val breaks = rules.filter(text, segmenter.sentenceBreaks(text, lang), zones, lang)
        val bounds = listOf(0) + breaks + text.length
        val all = blockWords(inline, lang)
        var prevEnd = -1
        for (i in 0 until bounds.size - 1) {
            val range = trim(text, Span(bounds[i], bounds[i + 1]))
            if (range.isEmpty) continue
            var start = inline.map.sourceStart(range.start)
            val end = inline.map.sourceEnd(range.end)
            if (start < prevEnd) start = prevEnd
            val words = words(inline, all, range).map { Word(maxOf(it.start, start), minOf(it.end, end)) }.filter { it.start < it.end }
            out += Sentence(start, end, words, Sentence.Kind.SENTENCE, index)
            prevEnd = end
        }
    }

    /** All word units of a block in rendered coordinates: ICU words, atoms as single words, merged compounds. */
    private fun blockWords(inline: InlineText, lang: String): List<Span> {
        val text = segmentationText(inline)
        val singles = inline.atoms.filter { it.isSingleWord }.map { it.rendered }
        // An atom glued to a word ("here[^3]", "foo`bar`") cuts the word; it does not swallow it.
        val icu = segmenter.words(text, lang).flatMap { w -> cut(text, w, singles) }
        return mergeCompounds(text, (icu + singles).sortedBy { it.start })
    }

    /** [w] minus the [atoms] it overlaps; pieces without a letter or digit are dropped. */
    private fun cut(text: String, w: Span, atoms: List<Span>): List<Span> {
        val hits = atoms.filter { it.overlaps(w) }
        if (hits.isEmpty()) return listOf(w)
        val out = ArrayList<Span>()
        var start = w.start
        for (a in hits.sortedBy { it.start }) {
            if (a.start > start) out += Span(start, a.start)
            start = maxOf(start, a.end)
        }
        if (start < w.end) out += Span(start, w.end)
        return out.filter { p -> (p.start until p.end).any { text[it].isLetterOrDigit() } }
    }

    /** Word units inside rendered [range], mapped to source tightly (markup is not part of a word). */
    private fun words(inline: InlineText, all: List<Span>, range: Span): List<Word> {
        var prevEnd = -1
        return all.filter { range.covers(it) }.mapNotNull { w ->
            var s = inline.map.toSource(w.start)
            val e = inline.map.sourceEndTight(w.end)
            if (s < prevEnd) s = prevEnd
            if (s >= e) {
                null
            } else {
                prevEnd = e
                Word(s, e)
            }
        }
    }

    /**
     * "well-known", "26-án", "30%-kal": two words joined by a hyphen (optionally after a % or °
     * sign) with no spaces → one word.
     */
    private fun mergeCompounds(text: String, words: List<Span>): List<Span> {
        val out = ArrayList<Span>()
        for (w in words) {
            val last = out.lastOrNull()
            val joint = if (last != null && w.start > last.end) text.substring(last.end, w.start) else null
            if (last != null && joint != null && JOINT.matches(joint)) {
                out[out.size - 1] = Span(last.start, w.end)
            } else {
                out += w
            }
        }
        return out
    }

    private fun trim(text: String, s: Span): Span {
        var a = s.start
        var b = s.end
        while (a < b && text[a].isWhitespace()) a++
        while (b > a && text[b - 1].isWhitespace()) b--
        return Span(a, b)
    }

    private companion object {
        val JOINT = Regex("[%°]?[-‐‑]")
    }
}
