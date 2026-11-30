package app.margent.core.render

import app.margent.core.model.Block
import app.margent.core.model.BlockKind
import app.margent.core.model.Document
import app.margent.core.model.InlineText
import app.margent.core.model.Span

/**
 * The rendered view as a flat list of items (SPEC.md → Rendered review): one per text block,
 * one per table row (tables are shown wrapped, row by row), one per block image, one per rule.
 * Front matter is not rendered.
 */
sealed class RenderItem {
    abstract val blockIndex: Int

    /** The source span this item stands for (used to find the item of a source offset). */
    abstract val source: Span

    /** Prose, heading, code or HTML: a text with a map back to source. */
    data class Text(override val blockIndex: Int, val block: Block, val inline: InlineText) : RenderItem() {
        override val source: Span get() = block.source
    }

    data class TableRow(
        override val blockIndex: Int,
        val rowIndex: Int,
        val header: Boolean,
        val cells: List<InlineText>,
        val cellSpans: List<Span>,
        override val source: Span,
        /** Last row of its table (draws the table's bottom border). */
        val last: Boolean,
        /** Relative column widths, shared by all rows of the table (see [RenderItems.columnWeights]). */
        val columnWeights: List<Float> = emptyList(),
        /** The table's header row, labelling the cells when a too-wide table is shown as cards; empty if it has none. */
        val headerCells: List<InlineText> = emptyList(),
    ) : RenderItem()

    /** A block image; [src] as written (path, data URI, or inline SVG text). */
    data class Image(override val blockIndex: Int, val alt: String?, override val source: Span, val src: String? = null, val caption: String? = null) : RenderItem()

    data class Rule(override val blockIndex: Int, override val source: Span) : RenderItem()
}

object RenderItems {
    fun of(doc: Document): List<RenderItem> {
        val out = ArrayList<RenderItem>()
        doc.blocks.forEachIndexed { i, b ->
            when (b.kind) {
                BlockKind.PROSE, BlockKind.HEADING, BlockKind.CODE, BlockKind.HTML, BlockKind.MATH -> b.inline?.let { out += RenderItem.Text(i, b, it) }
                BlockKind.TABLE -> {
                    val weights = columnWeights(b.rows.map { row -> row.inlines.map { it.text.length } })
                    val header = b.rows.firstOrNull { it.header }?.inlines.orEmpty()
                    b.rows.forEachIndexed { r, row ->
                        out += RenderItem.TableRow(
                            i, r, row.header, row.inlines, row.cells, row.source, r == b.rows.lastIndex, weights,
                            headerCells = header,
                        )
                    }
                }
                BlockKind.IMAGE -> out += RenderItem.Image(i, b.context.alt, b.source, b.context.src, b.context.caption)
                BlockKind.RULE -> out += RenderItem.Rule(i, b.source)
                BlockKind.FRONT_MATTER -> Unit
            }
        }
        return out
    }

    /**
     * Column widths from content: the square root of the longest cell text of each column
     * (2 to 60 characters), so long columns get more room without starving short or empty ones.
     */
    fun columnWeights(lengths: List<List<Int>>): List<Float> {
        val columns = lengths.maxOfOrNull { it.size } ?: 0
        return (0 until columns).map { c ->
            val longest = lengths.maxOf { it.getOrElse(c) { 0 } }
            kotlin.math.sqrt(longest.coerceIn(2, 60).toFloat())
        }
    }

    /**
     * The item that shows source [offset]: the last item starting at or before it. An offset
     * in markup between items (blank lines, front matter) maps to the item before it, or the
     * first item.
     */
    fun itemAt(items: List<RenderItem>, offset: Int): Int {
        if (items.isEmpty()) return -1
        var lo = 0
        var hi = items.size - 1
        var found = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (items[mid].source.start <= offset) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }
}
