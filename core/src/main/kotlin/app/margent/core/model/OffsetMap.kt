package app.margent.core.model

/**
 * Piecewise map from a block's rendered text to source offsets (SPEC.md → Document model).
 *
 * The block's source is cut into segments, in source order:
 * - a **run** produces rendered text. When its rendered and source lengths are equal it maps
 *   char by char (text, or a soft line break rendered as a space). Otherwise it is atomic (an
 *   inline image rendered as one placeholder, a hard break), and offsets inside it map to its
 *   source start.
 * - an **inline gap** is inline markup with no rendered form (`**`, backticks, `](url)`).
 * - a **structure gap** is block structure (list bullet, `> `, continuation indentation).
 *
 * [sourceStart] and [sourceEnd] widen a range over adjacent inline gaps, so that a unit in the
 * raw view covers its own markup (SPEC.md → Raw review), but never over structure.
 */
class OffsetMap private constructor(private val segs: List<Seg>) {
    private enum class Kind { RUN, INLINE, STRUCTURE }

    private class Seg(val kind: Kind, val rStart: Int, val rEnd: Int, val sStart: Int, var sEnd: Int) {
        val oneToOne: Boolean get() = rEnd - rStart == sEnd - sStart
    }

    private val runIdx: IntArray = segs.indices.filter { segs[it].kind == Kind.RUN }.toIntArray()

    val renderedLength: Int = runIdx.lastOrNull()?.let { segs[it].rEnd } ?: 0

    /** Source span covered by the map (first to last segment). */
    val sourceSpan: Span = if (segs.isEmpty()) Span(0, 0) else Span(segs.first().sStart, segs.last().sEnd)

    /** Segment index of the run containing rendered offset r (r < renderedLength). */
    private fun runAt(r: Int): Int {
        var lo = 0
        var hi = runIdx.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = segs[runIdx[mid]]
            when {
                r < s.rStart -> hi = mid - 1
                r >= s.rEnd -> lo = mid + 1
                else -> return runIdx[mid]
            }
        }
        error("no run at rendered offset $r")
    }

    private fun check(r: Int) = require(r in 0..renderedLength) { "rendered offset $r outside 0..$renderedLength" }

    /** Source offset of rendered offset [r]; [renderedLength] maps to the end of the last run. */
    fun toSource(r: Int): Int {
        check(r)
        require(runIdx.isNotEmpty()) { "empty map" }
        if (r == renderedLength) return segs[runIdx.last()].sEnd
        val s = segs[runAt(r)]
        return if (s.oneToOne) s.sStart + (r - s.rStart) else s.sStart
    }

    /** Source start of a range that starts at rendered [r], widened left over inline markup. */
    fun sourceStart(r: Int): Int {
        check(r)
        if (r == renderedLength) return toSource(r)
        val i = runAt(r)
        val s = segs[i]
        if (r != s.rStart) return toSource(r)
        var j = i - 1
        var start = s.sStart
        while (j >= 0 && segs[j].kind == Kind.INLINE) {
            start = segs[j].sStart
            j--
        }
        return start
    }

    /** Source end of a range that ends (exclusive) at rendered [r], widened right over inline markup. */
    fun sourceEnd(r: Int): Int {
        check(r)
        require(runIdx.isNotEmpty()) { "empty map" }
        if (r == 0) return segs[runIdx.first()].sStart
        val i = runAt(r - 1)
        val s = segs[i]
        val end = if (s.oneToOne) s.sStart + (r - s.rStart) else s.sEnd
        if (r != s.rEnd) return end
        var j = i + 1
        var widened = end
        while (j < segs.size && segs[j].kind == Kind.INLINE) {
            widened = segs[j].sEnd
            j++
        }
        return widened
    }

    /** Source end of a range that ends (exclusive) at rendered [r], without widening. */
    fun sourceEndTight(r: Int): Int {
        check(r)
        require(runIdx.isNotEmpty()) { "empty map" }
        if (r == 0) return segs[runIdx.first()].sStart
        val s = segs[runAt(r - 1)]
        return if (s.oneToOne) s.sStart + (r - s.rStart) else s.sEnd
    }

    /** Rendered offset for source offset [src]; source inside a gap maps to the next run's start. */
    fun toRendered(src: Int): Int {
        for (i in runIdx) {
            val s = segs[i]
            if (src < s.sStart) return s.rStart
            if (src < s.sEnd) return if (s.oneToOne) s.rStart + (src - s.sStart) else s.rStart
        }
        return renderedLength
    }

    /** Source spans that render to nothing (both gap kinds), for quiet styling in the raw view. */
    fun gapSpans(): List<Span> = segs.filter { it.kind != Kind.RUN && it.sEnd > it.sStart }.map { Span(it.sStart, it.sEnd) }

    /** Builds a map segment by segment, in source order. */
    class Builder {
        private val text = StringBuilder()
        private val segs = ArrayList<Seg>()
        private var cursor = -1

        val rendered: CharSequence get() = text
        val renderedLength: Int get() = text.length

        private fun advance(start: Int, end: Int) {
            require(end >= start) { "bad range $start..$end" }
            require(cursor < 0 || start >= cursor) { "source must advance: $start < $cursor" }
            cursor = end
        }

        /** Source `[start, end)` copied as rendered text, char for char. */
        fun text(source: CharSequence, start: Int, end: Int) {
            if (start == end) return
            mapped(source.subSequence(start, end).toString(), start, end)
        }

        /** [rendered] stands for source `[start, end)`; atomic when the lengths differ. */
        fun mapped(rendered: String, start: Int, end: Int) {
            require(rendered.isNotEmpty())
            val contiguous = cursor == start
            advance(start, end)
            val last = segs.lastOrNull()
            if (contiguous && last != null && last.kind == Kind.RUN && last.oneToOne && rendered.length == end - start) {
                text.append(rendered)
                segs[segs.size - 1] = Seg(Kind.RUN, last.rStart, text.length, last.sStart, end)
            } else {
                val r0 = text.length
                text.append(rendered)
                segs += Seg(Kind.RUN, r0, text.length, start, end)
            }
        }

        fun inlineGap(start: Int, end: Int) = gap(Kind.INLINE, start, end)

        fun structureGap(start: Int, end: Int) = gap(Kind.STRUCTURE, start, end)

        private fun gap(kind: Kind, start: Int, end: Int) {
            if (start == end) return
            advance(start, end)
            val last = segs.lastOrNull()
            if (last != null && last.kind == kind && last.sEnd == start) {
                last.sEnd = end
            } else {
                segs += Seg(kind, text.length, text.length, start, end)
            }
        }

        fun build(): Pair<String, OffsetMap> = text.toString() to OffsetMap(segs.toList())
    }
}
