package app.margent.ui.reader

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import app.margent.core.cursor.DocLayout
import app.margent.core.cursor.VisualLine
import app.margent.core.model.Span

/** One visual line in item-local coordinates. */
class LocalLine(val top: Float, val height: Float, val start: Int, val end: Int, val toSource: (Int) -> Int)

/**
 * Geometry of one list item, in coordinates local to the item (y = 0 at the item's top).
 * [contentTop] is the y where its content starts (spacing above it belongs to the gap).
 */
sealed interface ItemGeometry {
    val source: Span
    val contentTop: Float
    val contentHeight: Float

    /** The line at content-local y (clamped into the content). */
    fun lineAt(contentY: Float): LocalLine
    fun lastLine(): LocalLine

    /** Item-local y of [offset]'s line top or bottom; [offset] is clamped into [source]. */
    fun yOf(offset: Int, bottom: Boolean): Float

    /** Item-local y where the cursor maps to [offset] (inside its line, proportionally). */
    fun yAt(offset: Int): Float
}

/** A laid-out text; [toRendered] and [toSource] convert between its offsets and source offsets. */
class TextGeometry(
    val layout: TextLayoutResult,
    override val source: Span,
    override val contentTop: Float,
    val toRendered: (Int) -> Int,
    val toSource: (Int) -> Int,
) : ItemGeometry {
    override val contentHeight: Float get() = layout.size.height.toFloat()
    private val length get() = layout.layoutInput.text.length

    private fun line(i: Int): LocalLine {
        val s = layout.getLineStart(i)
        val e = layout.getLineEnd(i, visibleEnd = true).coerceAtLeast(s)
        return LocalLine(contentTop + layout.getLineTop(i), layout.getLineBottom(i) - layout.getLineTop(i), s, e, toSource)
    }

    override fun lineAt(contentY: Float): LocalLine =
        line(layout.getLineForVerticalPosition(contentY.coerceIn(0f, (contentHeight - 1f).coerceAtLeast(0f))))

    override fun lastLine(): LocalLine = line(layout.lineCount - 1)

    fun rendered(offset: Int): Int = toRendered(offset.coerceIn(source.start, source.end)).coerceIn(0, length)

    override fun yOf(offset: Int, bottom: Boolean): Float {
        val l = layout.getLineForOffset(rendered(offset))
        return contentTop + if (bottom) layout.getLineBottom(l) else layout.getLineTop(l)
    }

    override fun yAt(offset: Int): Float {
        val r = rendered(offset)
        val l = layout.getLineForOffset(r)
        val s = layout.getLineStart(l)
        val e = layout.getLineEnd(l, visibleEnd = true).coerceAtLeast(s + 1)
        val f = (r - s).toFloat() / (e - s)
        return contentTop + layout.getLineTop(l) + f * (layout.getLineBottom(l) - layout.getLineTop(l)) + 1f
    }
}

/** A table row, table cell or image: one pseudo-line mapping proportionally onto its source. */
class BoxGeometry(
    override val source: Span,
    override val contentTop: Float,
    override val contentHeight: Float,
    val kind: Kind,
) : ItemGeometry {
    enum class Kind { ROW, CELL, IMAGE }

    private fun only() = LocalLine(contentTop, contentHeight, 0, source.length, { source.start + it })
    override fun lineAt(contentY: Float) = only()
    override fun lastLine() = only()
    override fun yOf(offset: Int, bottom: Boolean) = if (bottom) contentTop + contentHeight else contentTop
    override fun yAt(offset: Int): Float {
        val f = if (source.length == 0) 0f else (offset - source.start).toFloat() / source.length
        return contentTop + f.coerceIn(0f, 1f) * contentHeight + 1f
    }
}

/**
 * DocLayout over a lazy list of items with geometry (SPEC.md → Reading cursor). The focus line
 * inside an item's top spacing, or below the last item, maps to the end of the item above:
 * gaps between blocks belong to the nearest preceding unit.
 */
class ItemsDocLayout(
    private val info: LazyListLayoutInfo,
    private val geometry: Map<Int, ItemGeometry>,
) : DocLayout {
    override fun visualLineAt(y: Float): VisualLine? {
        val items = info.visibleItemsInfo.filter { geometry[it.index] != null }
        if (items.isEmpty()) return null
        val idx = items.indexOfFirst { y >= it.offset && y < it.offset + it.size }
        if (idx < 0) {
            val item = if (y < items.first().offset) items.first() else items.last()
            val g = geometry[item.index]!!
            val line = if (y < items.first().offset) g.lineAt(0f) else g.lastLine()
            return line.toVisual(item.offset.toFloat())
        }
        val item = items[idx]
        val g = geometry[item.index]!!
        val local = y - item.offset
        if (local < g.contentTop && idx > 0) {
            val prev = items[idx - 1]
            return geometry[prev.index]!!.lastLine().toVisual(prev.offset.toFloat())
        }
        if (local >= g.contentTop + g.contentHeight) return g.lastLine().toVisual(item.offset.toFloat())
        return g.lineAt(local - g.contentTop).toVisual(item.offset.toFloat())
    }

    private fun LocalLine.toVisual(itemOffset: Float): VisualLine {
        val l = this
        return object : VisualLine {
            override val top = itemOffset + l.top
            override val height = l.height
            override val start = l.start
            override val end = l.end
            override fun toSource(rendered: Int) = l.toSource(rendered)
        }
    }
}

/** What to highlight, read in the draw phase (SPEC.md → Highlight styling). */
class HighlightState(
    val sentence: (Selection) -> Span?,
    val word: (Selection) -> Span?,
) {
    // Snapshot state: reading these while drawing invalidates the drawing when they change.
    var previous: Selection by mutableStateOf(Selection())
    var current: Selection by mutableStateOf(Selection())
    var notes: List<Span> by mutableStateOf(emptyList())
    var fade: () -> Float = { 1f }
    /** Settings → Highlight strength: multiplies the SPEC tints (10 %, 22 %, 7 %). */
    var strength: Float = 1f
    var primary: Color = Color.Blue
    var tertiary: Color = Color.Magenta
    var density: Float = 1f

    fun tint(base: Float): Float = (base * strength).coerceAtMost(0.85f)
}

/** Draws note tints, gutter dots and the selection for one item, in its content coordinates. */
fun DrawScope.paintHighlights(g: ItemGeometry, h: HighlightState, gutterX: Float = -10f * h.density) {
    val radius = 4f * h.density
    val pad = 2f * h.density
    val selectedSpan = h.word(h.current) ?: h.sentence(h.current)
    for (n in h.notes) {
        if (n.end <= g.source.start || n.start >= g.source.end) continue
        paintSpan(g, n, h.tertiary.copy(alpha = h.tint(0.07f)), radius, pad, null, 0f)
        // The gutter dot sits where the note starts (never on a table cell).
        val startsHere = n.start >= g.source.start && n.start < g.source.end
        if (startsHere && !(g is BoxGeometry && g.kind == BoxGeometry.Kind.CELL)) {
            val y = when (g) {
                is TextGeometry -> (g.yOf(n.start, false) + g.yOf(n.start, true)) / 2f - g.contentTop
                is BoxGeometry -> g.contentHeight / 2f
            }
            val r = 2f * h.density
            if (selectedSpan == n) {
                drawCircle(h.tertiary, r, Offset(gutterX, y))
            } else {
                drawCircle(h.tertiary, r, Offset(gutterX, y), style = Stroke(width = h.density))
            }
        }
    }
    val f = h.fade()
    paintSelection(g, h, h.previous, 1f - f, radius, pad)
    paintSelection(g, h, h.current, f, radius, pad)
}

private fun DrawScope.paintSelection(g: ItemGeometry, h: HighlightState, sel: Selection, alpha: Float, radius: Float, pad: Float) {
    if (alpha <= 0.01f) return
    h.sentence(sel)?.let { s ->
        if (g !is BoxGeometry || g.kind != BoxGeometry.Kind.CELL) paintSpan(g, s, h.primary.copy(alpha = h.tint(0.10f) * alpha), radius, pad, null, 0f)
    }
    h.word(sel)?.let { w ->
        // A word that is a whole table row is drawn on the row, not again on its cells.
        if (g is BoxGeometry && g.kind == BoxGeometry.Kind.CELL && w.start <= g.source.start && w.end >= g.source.end && w.length > g.source.length + 2) return
        paintSpan(g, w, h.primary.copy(alpha = h.tint(0.22f) * alpha), radius, pad, h.primary.copy(alpha = alpha), 2f * h.density)
    }
}

private fun DrawScope.paintSpan(g: ItemGeometry, span: Span, color: Color, radius: Float, pad: Float, underline: Color?, underlinePx: Float) {
    if (span.end <= g.source.start || span.start >= g.source.end) return
    when (g) {
        is TextGeometry -> drawRangeHighlight(g.layout, g.rendered(span.start), g.rendered(span.end), color, radius, pad, underline, underlinePx)
        is BoxGeometry -> {
            // Boxes are tinted whole, and only by spans that cover them.
            if (span.start > g.source.start || span.end < g.source.end) return
            drawRoundRect(color, Offset(0f, 0f), Size(size.width, size.height), CornerRadius(radius, radius))
            if (underline != null) drawRect(underline, Offset(0f, size.height - underlinePx), Size(size.width, underlinePx))
        }
    }
}
