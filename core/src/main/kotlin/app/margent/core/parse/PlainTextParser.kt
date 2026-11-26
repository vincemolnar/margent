package app.margent.core.parse

import app.margent.core.model.Atom
import app.margent.core.model.Block
import app.margent.core.model.BlockKind
import app.margent.core.model.InlineText
import app.margent.core.model.OffsetMap
import app.margent.core.model.Span

/** Plain `.txt`: paragraphs split on blank lines (SPEC.md → Document model). */
object PlainTextParser {
    private val URL = Regex("""(?:https?://|www\.)[^\s<>()]+[^\s<>().,;:!?'"]""")

    fun parse(source: String): ParsedSource {
        val blocks = ArrayList<Block>()
        var i = 0
        val n = source.length
        while (i < n) {
            // Skip blank lines.
            while (i < n) {
                val nl = source.indexOf('\n', i).let { if (it < 0) n else it }
                if (source.substring(i, nl).isNotBlank()) break
                i = nl + 1
            }
            if (i >= n) break
            var end = i
            while (end < n) {
                val nl = source.indexOf('\n', end).let { if (it < 0) n else it }
                if (source.substring(end, nl).isBlank()) break
                end = if (nl == n) n else nl + 1
            }
            var paraEnd = end
            while (paraEnd > i && source[paraEnd - 1].isWhitespace()) paraEnd--
            var paraStart = i
            while (paraStart < paraEnd && source[paraStart].isWhitespace()) paraStart++
            blocks += Block(BlockKind.PROSE, Span(paraStart, paraEnd), inline(source, paraStart, paraEnd))
            i = end
        }
        return ParsedSource(blocks, emptyList())
    }

    private fun inline(src: String, start: Int, end: Int): InlineText {
        val b = OffsetMap.Builder()
        var run = start
        var i = start
        while (i < end) {
            if (src[i] == '\n') {
                b.text(src, run, i)
                b.mapped(" ", i, i + 1)
                // Leading indentation of the next line is not text.
                var j = i + 1
                while (j < end && (src[j] == ' ' || src[j] == '\t')) j++
                b.structureGap(i + 1, j)
                run = j
                i = j
            } else if (src[i] == '\r') {
                b.text(src, run, i)
                b.structureGap(i, i + 1)
                run = i + 1
                i++
            } else {
                i++
            }
        }
        b.text(src, run, end)
        val (text, map) = b.build()
        val atoms = URL.findAll(text).map { Atom(Span(it.range.first, it.range.last + 1), Atom.Kind.URL) }.toList()
        return InlineText(text, map, atoms, emptyList())
    }
}
