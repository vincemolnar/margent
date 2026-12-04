package app.margent.core.diff

import app.margent.core.model.Span
import org.bitbucket.cowwoc.diffmatchpatch.DiffMatchPatch

/**
 * CriticMarkup changes (SPEC.md → Diffs): `{--deleted--}`, `{++added++}`, `{~~old~>new~~}`.
 * Comments and highlights (`{>>…<<}`, `{==…==}`) are not changes and are left alone.
 */
object CriticMarkup {
    enum class View { ORIGINAL, EDITED, DIFF }

    /** One change: its whole source span, the deleted and added text (content only), and its delimiters. */
    data class Change(val whole: Span, val deleted: Span?, val inserted: Span?, val delimiters: List<Span>)

    /** Stands for hidden text in a masked source; the parser renders a run of it as nothing. */
    const val HIDDEN = ''

    /** A Markua attribute line, as the parser recognises it (MarkdownParser's MARKUA_ATTR). */
    private val STRUCTURAL_ATTR = Regex("""\{(?:#[^\s{}]+|/?[A-Za-z][\w-]*(?:\s*[:,][^{}]*)?)\}""")

    private val MARK = Regex("""\{--([\s\S]*?)--\}|\{\+\+([\s\S]*?)\+\+\}|\{~~([\s\S]*?)~>([\s\S]*?)~~\}""")

    fun hasChanges(source: String): Boolean = MARK.containsMatchIn(source)

    fun changes(source: String): List<Change> = MARK.findAll(source).map { m ->
        val s = m.range.first
        val e = m.range.last + 1
        when {
            m.groups[1] != null -> Change(Span(s, e), Span(s + 3, e - 3), null, listOf(Span(s, s + 3), Span(e - 3, e)))
            m.groups[2] != null -> Change(Span(s, e), null, Span(s + 3, e - 3), listOf(Span(s, s + 3), Span(e - 3, e)))
            else -> {
                val arrow = s + 3 + m.groups[3]!!.value.length
                Change(Span(s, e), Span(s + 3, arrow), Span(arrow + 2, e - 3), listOf(Span(s, s + 3), Span(arrow, arrow + 2), Span(e - 3, e)))
            }
        }
    }.toList()

    /** Deleted text (content of deletions and the old side of substitutions). */
    fun deletedSpans(source: String): List<Span> = changes(source).mapNotNull { it.deleted }

    fun insertedSpans(source: String): List<Span> = changes(source).mapNotNull { it.inserted }

    /**
     * The source for one [view], the same length as [source] so that every offset stays valid:
     * delimiters and the side the view hides become [HIDDEN] (newlines are kept, so block
     * structure survives). A delimiter at the start of a line becomes spaces instead, so that
     * a heading or list marker after it still starts its line (at most three spaces of indent).
     */
    fun mask(source: String, view: View): String {
        val chars = source.toCharArray()
        val all = changes(source)
        val delimiterAt = BooleanArray(source.length)
        for (c in all) for (d in c.delimiters) for (i in d.start until d.end) delimiterAt[i] = true

        /** A table row line (ignoring change delimiters): its trimmed content starts and ends with '|'. */
        fun tableRowContent(i: Int): Span? {
            var a = source.lastIndexOf('\n', i - 1) + 1
            var b = source.indexOf('\n', i).let { if (it < 0) source.length else it }
            while (a < b && (source[a] == ' ' || delimiterAt[a])) a++
            while (b > a && (source[b - 1] == ' ' || source[b - 1] == '\r' || delimiterAt[b - 1])) b--
            return if (b > a && source[a] == '|' && source[b - 1] == '|') Span(a, b) else null
        }

        fun hide(span: Span) {
            for (i in span.start until span.end) {
                if (chars[i] == '\n' || chars[i] == '\r') continue
                // A whole table row hidden keeps its pipes, so the table goes on (the row, now
                // empty, is dropped by the parser) instead of ending at a line without '|'.
                if (source[i] == '|') {
                    val row = tableRowContent(i)
                    if (row != null && span.start <= row.start && span.end >= row.end) continue
                }
                chars[i] = HIDDEN
            }
        }
        fun lineStart(i: Int) = source.lastIndexOf('\n', i - 1) + 1
        fun lineEnd(i: Int) = source.indexOf('\n', i).let { if (it < 0) source.length else it }
        fun onlyDelimitersOrSpaces(from: Int, to: Int) = (from until to).all { delimiterAt[it] || source[it] == ' ' || source[it] == '\r' }

        /** The line's text without change delimiters, trimmed. */
        fun lineContent(i: Int): String {
            val a = lineStart(i)
            val b = lineEnd(i)
            return buildString { for (j in a until b) if (!delimiterAt[j]) append(source[j]) }.trim()
        }

        /**
         * A line whose meaning depends on nothing following it on the line: a code fence, a
         * Markua attribute line, or a table row.
         */
        fun structural(i: Int): Boolean {
            val t = lineContent(i)
            return t.startsWith("```") || t.startsWith("~~~") || STRUCTURAL_ATTR.matches(t) || (t.length > 1 && t.first() == '|' && t.last() == '|')
        }

        for (c in all) {
            for (d in c.delimiters) {
                // A delimiter at a line's start becomes spaces, so block markers keep their place
                // (at most three spaces of indent).
                val atLineStart = onlyDelimitersOrSpaces(lineStart(d.start), d.start)
                // At a line's end, spaces only on a structural line (a fence must end in nothing
                // but spaces, a table row in '|', an attribute line in '}'). In prose they would
                // stay in the text, or (two or more) become a Markdown hard line break.
                val atLineEnd = onlyDelimitersOrSpaces(d.end, lineEnd(d.end)) && structural(d.start)
                for (i in d.start until d.end) chars[i] = if (atLineStart || atLineEnd) ' ' else HIDDEN
            }
            when (view) {
                View.EDITED -> c.deleted?.let(::hide)
                View.ORIGINAL -> c.inserted?.let(::hide)
                View.DIFF -> Unit
            }
        }
        return String(chars)
    }

    /**
     * The text with the changes resolved ([accept]: deletions dropped, additions kept; otherwise
     * the reverse), and for each source offset the matching offset in the result (an offset in
     * dropped text maps to where the dropped text was).
     */
    class Resolved(val text: String, private val fromSource: IntArray) {
        fun toResolved(sourceOffset: Int): Int = fromSource[sourceOffset.coerceIn(0, fromSource.size - 1)]
    }

    fun resolve(source: String, accept: Boolean): Resolved {
        val keep = BooleanArray(source.length) { true }
        for (c in changes(source)) {
            for (d in c.delimiters) for (i in d.start until d.end) keep[i] = false
            val drop = if (accept) c.deleted else c.inserted
            drop?.let { for (i in it.start until it.end) keep[i] = false }
            // A change that leaves nothing and fills its whole line takes the line break with
            // it, so that removing a table row or list item leaves no empty line.
            val kept = if (accept) c.inserted else c.deleted
            val wholeLine = (c.whole.start == 0 || source[c.whole.start - 1] == '\n') && c.whole.end < source.length && source[c.whole.end] == '\n'
            if ((kept == null || kept.isEmpty) && wholeLine) keep[c.whole.end] = false
        }
        val out = StringBuilder()
        val map = IntArray(source.length + 1)
        // Whitespace that a removal leaves doubled ("April.  Each", blank lines where a section
        // was) is dropped: right after removed text, a space after a space and a newline after
        // a blank line are skipped.
        var afterDrop = false
        for (i in source.indices) {
            map[i] = out.length
            val c = source[i]
            if (!keep[i]) {
                if (!c.isWhitespace() || c == '\n') afterDrop = true
                continue
            }
            if (afterDrop) {
                val redundantSpace = (c == ' ' || c == '\t') && (out.isEmpty() || out.last() == ' ' || out.last() == '\n')
                val redundantLine = c == '\n' && (out.isEmpty() || out.endsWith("\n\n"))
                if (redundantSpace || redundantLine) continue
                if (c != ' ' && c != '\n' && c != '\t' && c != '\r') afterDrop = false
            }
            out.append(c)
        }
        map[source.length] = out.length
        return Resolved(out.toString(), map)
    }

    /**
     * [edited] with its differences from [original] marked in CriticMarkup, at word level
     * (SPEC.md → Edit tracking): words and the spaces or punctuation between them are the units,
     * a deletion next to an insertion becomes a substitution.
     */
    fun markEdits(original: String, edited: String): String {
        val a = tokens(original)
        val b = tokens(edited)
        // Each distinct token becomes one char, so the character diff runs on words.
        val ids = HashMap<String, Char>()
        val back = ArrayList<String>()
        fun encode(ts: List<String>) = buildString {
            for (t in ts) append(ids.getOrPut(t) { back += t; (back.size + 0x100).toChar() })
        }
        val ea = encode(a)
        val eb = encode(b)
        val dmp = DiffMatchPatch()
        val diffs = dmp.diffMain(ea, eb, false)
        dmp.diffCleanupSemantic(diffs)
        fun decode(s: String) = s.map { back[it.code - 0x101] }.joinToString("")
        val out = StringBuilder()
        var i = 0
        val list = diffs.toList()
        while (i < list.size) {
            val d = list[i]
            val text = decode(d.text)
            when (d.operation) {
                DiffMatchPatch.Operation.EQUAL -> out.append(text)
                DiffMatchPatch.Operation.DELETE -> {
                    val next = list.getOrNull(i + 1)
                    if (next != null && next.operation == DiffMatchPatch.Operation.INSERT) {
                        out.append("{~~").append(text).append("~>").append(decode(next.text)).append("~~}")
                        i++
                    } else {
                        out.append("{--").append(text).append("--}")
                    }
                }
                DiffMatchPatch.Operation.INSERT -> out.append("{++").append(text).append("++}")
                else -> out.append(text)
            }
            i++
        }
        return out.toString()
    }

    /** Words, and runs of whitespace, and single other characters. */
    private val TOKEN = Regex("""[\p{L}\p{N}_'’-]+|\s+|[^\p{L}\p{N}_\s]""")

    private fun tokens(s: String): List<String> = TOKEN.findAll(s).map { it.value }.toList()
}
