package app.margent.ui.reader

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.ui.text.TextLayoutResult
import app.margent.core.cursor.DocLayout
import app.margent.core.cursor.VisualLine
import app.margent.core.model.Span

/**
 * DocLayout over the raw view's LazyColumn: each item is one chunk of source laid out as one
 * text, stacked with no spacing. Coordinates are the list's item-offset space (0 = start of
 * content after the top padding).
 */
class ListDocLayout(
    private val info: LazyListLayoutInfo,
    private val layouts: Map<Int, TextLayoutResult>,
    private val chunks: List<Span>,
) : DocLayout {
    override fun visualLineAt(y: Float): VisualLine? {
        val items = info.visibleItemsInfo.filter { layouts[it.index] != null }
        if (items.isEmpty()) return null
        val item = items.firstOrNull { y >= it.offset && y < it.offset + it.size }
            ?: if (y < items.first().offset) items.first() else items.last()
        val layout = layouts[item.index] ?: return null
        val chunk = chunks[item.index]
        val local = (y - item.offset).coerceIn(0f, (layout.size.height - 1).coerceAtLeast(0).toFloat())
        val line = layout.getLineForVerticalPosition(local)
        val top = item.offset + layout.getLineTop(line)
        val bottom = item.offset + layout.getLineBottom(line)
        val start = layout.getLineStart(line)
        val end = layout.getLineEnd(line, visibleEnd = true).coerceAtLeast(start)
        return object : VisualLine {
            override val top = top
            override val height = bottom - top
            override val start = start
            override val end = end
            override fun toSource(rendered: Int) = (chunk.start + rendered).coerceAtMost(chunk.end)
        }
    }
}
