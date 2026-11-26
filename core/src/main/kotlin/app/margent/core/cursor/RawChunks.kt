package app.margent.core.cursor

import app.margent.core.model.Span

/**
 * Splits a source into line-aligned chunks for the raw view, so that a long document becomes
 * a lazy list of moderately sized text items. Chunks end after a blank line where possible,
 * and are never longer than [maxChars] unless a single line is.
 *
 * Every chunk's span excludes the newline that separates it from the next one; stacking the
 * chunks vertically lays out exactly like the whole source in one text.
 */
object RawChunks {
    fun split(source: String, maxChars: Int = 2_000): List<Span> {
        if (source.isEmpty()) return listOf(Span(0, 0))
        val out = ArrayList<Span>()
        var chunkStart = 0
        var lineStart = 0
        var lastBlankBreak = -1 // offset of the newline ending a blank line inside the chunk
        while (lineStart <= source.length) {
            val nl = source.indexOf('\n', lineStart).let { if (it < 0) source.length else it }
            val line = source.substring(lineStart, nl)
            if (nl == source.length) {
                out += Span(chunkStart, source.length)
                break
            }
            if (line.isBlank()) lastBlankBreak = nl
            if (nl - chunkStart >= maxChars) {
                val cut = if (lastBlankBreak > chunkStart) lastBlankBreak else nl
                out += Span(chunkStart, cut)
                chunkStart = cut + 1
                lastBlankBreak = -1
            }
            lineStart = nl + 1
        }
        return out
    }

    /** Index of the chunk containing source [offset] (a separator newline belongs to the chunk before it). */
    fun chunkAt(chunks: List<Span>, offset: Int): Int {
        var lo = 0
        var hi = chunks.size - 1
        var found = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (chunks[mid].start <= offset) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }
}
