package app.margent.ui.reader

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.margent.core.model.BlockKind
import app.margent.core.model.InlineText
import app.margent.core.model.StyleSpan
import app.margent.core.parse.IMAGE_PLACEHOLDER
import app.margent.core.render.RenderItem
import app.margent.core.render.RenderItems
import app.margent.settings.ReaderSettings

/**
 * SPEC.md → Rendered review: CommonMark + GFM drawn as a lazy list of items, each keeping an
 * exact map back to source. Tables are shown wrapped, never horizontally scrollable. Images
 * show a placeholder with their alt text (no folder access and no network permission).
 */
class RenderedAdapter(
    private val doc: LoadedDocument,
    private val wideTables: ReaderSettings.WideTables = ReaderSettings.WideTables.CARDS,
) : ViewAdapter {
    private val items: List<RenderItem> = doc.document?.let { RenderItems.of(it) }.orEmpty()

    override val itemCount: Int get() = items.size

    override fun itemAt(offset: Int): Int = RenderItems.itemAt(items, offset)

    @Composable
    override fun Item(index: Int, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
        when (val item = items[index]) {
            is RenderItem.Text -> TextItem(index, item, geometry, highlight)
            is RenderItem.TableRow -> RowItem(index, item, geometry, highlight)
            is RenderItem.Image -> BoxItem(index, item.source, BoxGeometry.Kind.IMAGE, 12.dp, geometry, highlight) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "🖼  " + (item.alt?.takeIf { it.isNotBlank() } ?: "Image"),
                        Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is RenderItem.Rule -> BoxItem(index, item.source, BoxGeometry.Kind.IMAGE, 12.dp, geometry, highlight) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
            }
        }
    }

    @Composable
    private fun BoxItem(
        index: Int,
        source: app.margent.core.model.Span,
        kind: BoxGeometry.Kind,
        spacing: Dp,
        geometry: MutableMap<Int, ItemGeometry>,
        highlight: HighlightState,
        content: @Composable () -> Unit,
    ) {
        val density = LocalDensity.current
        val top = with(density) { spacing.toPx() }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = spacing)
                .onSizeChanged { geometry[index] = BoxGeometry(source, top, it.height.toFloat(), kind) }
                .drawBehind { geometry[index]?.let { paintHighlights(it, highlight) } },
        ) { content() }
    }

    @Composable
    private fun TextItem(index: Int, item: RenderItem.Text, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
        val block = item.block
        val ctx = block.context
        val density = LocalDensity.current
        val colors = MaterialTheme.colorScheme
        val type = MaterialTheme.typography
        val code = block.kind == BlockKind.CODE || block.kind == BlockKind.HTML
        val listIndent = (ctx.listDepth * 18).dp
        val quoteIndent = (ctx.quoteDepth * 14).dp
        val footnote = ctx.footnote
        val markerWidth = if (ctx.listDepth > 0 || footnote != null) 22.dp else 0.dp
        val spacing = when {
            footnote != null -> 6.dp
            block.kind == BlockKind.HEADING -> if (ctx.headingLevel <= 2) 22.dp else 16.dp
            ctx.listDepth > 0 && ctx.listMarker != null -> 4.dp
            else -> 10.dp
        }
        val innerPad = if (code) 12.dp else 0.dp
        val textLeft = 20.dp + quoteIndent + listIndent + markerWidth + innerPad
        val base: TextStyle = when {
            block.kind == BlockKind.HEADING -> when (ctx.headingLevel) {
                1 -> type.headlineSmall
                2 -> type.titleLarge
                3 -> type.titleMedium
                else -> type.titleSmall
            }.copy(fontWeight = FontWeight.SemiBold)
            code -> type.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            block.kind == BlockKind.MATH -> type.bodyLarge.copy(textAlign = TextAlign.Center, lineHeight = 1.6.em)
            footnote != null -> type.bodyMedium.copy(lineHeight = 1.4.em)
            else -> type.bodyLarge.copy(lineHeight = 1.5.em)
        }.copy(color = if (block.kind == BlockKind.HTML) colors.onSurfaceVariant else colors.onSurface)
        val codeBg = colors.surfaceVariant
        val link = colors.primary
        val text = remember(item, codeBg, link) { styled(item.inline, codeBg, link) }
        val contentTop = with(density) { (spacing + innerPad).toPx() }
        val gutterX = -with(density) { (textLeft - 10.dp).toPx() }
        val quoteBar = colors.outlineVariant

        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(start = 20.dp, end = 20.dp, top = spacing),
        ) {
            repeat(ctx.quoteDepth) {
                Box(Modifier.width(14.dp).fillMaxHeight().drawBehind { drawRect(quoteBar, size = size.copy(width = 3.dp.toPx())) })
            }
            if (ctx.listDepth > 0 || footnote != null) {
                Box(Modifier.width(listIndent + markerWidth)) {
                    val marker = when {
                        footnote != null -> footnote
                        ctx.task == true -> "☑"
                        ctx.task == false -> "☐"
                        else -> ctx.listMarker.orEmpty()
                    }
                    if (marker.isNotEmpty()) {
                        Text(marker, Modifier.align(Alignment.TopEnd).padding(end = 6.dp), style = base, color = colors.onSurfaceVariant)
                    }
                }
            }
            val textModifier = Modifier
                .fillMaxWidth()
                .let { if (code) it.background(codeBg, RoundedCornerShape(8.dp)).padding(innerPad) else it }
            Box(textModifier) {
                BasicText(
                    text = text,
                    style = base,
                    onTextLayout = { layout ->
                        geometry[index] = TextGeometry(
                            layout, block.source, contentTop,
                            toRendered = { item.inline.map.toRendered(it) },
                            toSource = { item.inline.map.toSource(it.coerceIn(0, item.inline.map.renderedLength)) },
                        )
                    },
                    modifier = Modifier.fillMaxWidth().drawBehind { geometry[index]?.let { paintHighlights(it, highlight, gutterX) } },
                )
            }
        }
    }

    /** Per table: too wide for the screen or not, and the grid's natural column widths (px). */
    private class TableFit(val tooWide: Boolean, val widths: List<Int>)

    private val fits = HashMap<Triple<Int, Int, Float>, TableFit>()

    /** One horizontal position per panned table, shared by its rows so that they move together. */
    private val pans = HashMap<Int, ScrollState>()

    @Composable
    private fun RowItem(index: Int, row: RenderItem.TableRow, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
        val available = LocalWindowInfo.current.containerSize.width - with(density) { 40.dp.roundToPx() }
        val fit = fits.getOrPut(Triple(row.blockIndex, available, density.fontScale)) {
            measureTable(row.blockIndex, available, measurer, style, density)
        }
        when {
            !fit.tooWide -> GridRow(index, row, geometry, highlight)
            wideTables == ReaderSettings.WideTables.CARDS -> CardRow(index, row, geometry, highlight)
            else -> PannedRow(index, row, fit.widths, geometry, highlight)
        }
    }

    /**
     * SPEC.md → Word mode: a table is too wide when its columns cannot sit side by side without
     * breaking a word, i.e. the longest words of its columns plus cell padding exceed the width.
     */
    private fun measureTable(block: Int, available: Int, measurer: TextMeasurer, style: TextStyle, density: Density): TableFit {
        val rows = items.filterIsInstance<RenderItem.TableRow>().filter { it.blockIndex == block }
        val columns = rows.maxOfOrNull { it.cells.size } ?: 0
        val pad = with(density) { 17.dp.roundToPx() }
        val cap = with(density) { 160.dp.roundToPx() }
        fun width(s: String) = if (s.isEmpty()) 0 else measurer.measure(AnnotatedString(s), style, softWrap = false).size.width
        val minimum = IntArray(columns)
        val natural = IntArray(columns)
        for (r in rows) {
            r.cells.forEachIndexed { c, cell ->
                val longestWord = cell.text.split(WHITESPACE).maxOfOrNull { width(it) } ?: 0
                minimum[c] = maxOf(minimum[c], longestWord)
                natural[c] = maxOf(natural[c], minOf(width(cell.text.replace('\n', ' ')), cap), longestWord)
            }
        }
        return TableFit(minimum.sumOf { it + pad } > available, natural.map { it + pad })
    }

    /** The table as a grid wrapped to the screen width. */
    @Composable
    private fun GridRow(index: Int, row: RenderItem.TableRow, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
        val density = LocalDensity.current
        val colors = MaterialTheme.colorScheme
        val spacing = if (row.header) 12.dp else 0.dp
        val top = with(density) { spacing.toPx() }
        val border = colors.outlineVariant
        val style = MaterialTheme.typography.bodyMedium.copy(
            color = colors.onSurface,
            fontWeight = if (row.header) FontWeight.SemiBold else FontWeight.Normal,
        )
        val codeBg = colors.surfaceVariant
        val link = colors.primary
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(start = 20.dp, end = 20.dp, top = spacing)
                .onSizeChanged { geometry[index] = BoxGeometry(row.source, top, it.height.toFloat(), BoxGeometry.Kind.ROW) }
                .drawBehind { geometry[index]?.let { paintHighlights(it, highlight) } }
                .border(0.5.dp, border),
        ) {
            row.cells.forEachIndexed { c, cell ->
                val span = row.cellSpans[c]
                val text = remember(row, c) { styled(cell, codeBg, link) }
                Box(
                    Modifier
                        .weight(row.columnWeights.getOrElse(c) { 1f })
                        .fillMaxHeight()
                        .drawBehind { paintHighlights(BoxGeometry(span, 0f, size.height, BoxGeometry.Kind.CELL), highlight) }
                        .border(0.5.dp, border)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    BasicText(text, style = style)
                }
            }
        }
    }

    /**
     * A too-wide table as cards: the first cell is the card's title, each other non-empty cell a
     * "header: value" line. The header row is a card listing the column names.
     */
    @Composable
    private fun CardRow(index: Int, row: RenderItem.TableRow, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
        val density = LocalDensity.current
        val colors = MaterialTheme.colorScheme
        val spacing = if (row.header) 12.dp else 8.dp
        val top = with(density) { spacing.toPx() }
        val body = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface)
        val title = body.copy(fontWeight = FontWeight.SemiBold)
        val label = body.copy(color = colors.onSurfaceVariant)
        val codeBg = colors.surfaceVariant
        val link = colors.primary
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = spacing)
                .onSizeChanged { geometry[index] = BoxGeometry(row.source, top, it.height.toFloat(), BoxGeometry.Kind.ROW) }
                .drawBehind { geometry[index]?.let { paintHighlights(it, highlight) } }
                .border(0.5.dp, colors.outlineVariant, RoundedCornerShape(8.dp))
                .padding(vertical = 4.dp),
        ) {
            if (row.header) {
                Text("Columns", Modifier.padding(horizontal = 12.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            row.cells.forEachIndexed { c, cell ->
                if (cell.text.isBlank()) return@forEachIndexed
                val span = row.cellSpans[c]
                val text = remember(row, c) { styled(cell, codeBg, link) }
                val cellBox = Modifier
                    .drawBehind { paintHighlights(BoxGeometry(span, 0f, size.height, BoxGeometry.Kind.CELL), highlight) }
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                if (row.header || c == 0) {
                    Box(Modifier.fillMaxWidth().then(cellBox)) { BasicText(text, style = if (row.header) body else title) }
                } else {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        val header = row.headerCells.getOrNull(c)
                        // A table without a header row labels its lines by column number.
                        val headerText = remember(row, c) { header?.let { styled(it, codeBg, link) } ?: AnnotatedString("#${c + 1}") }
                        BasicText(headerText, Modifier.weight(0.45f).padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 8.dp), style = label)
                        Box(Modifier.weight(0.55f).fillMaxHeight().then(cellBox)) { BasicText(text, style = body) }
                    }
                }
            }
        }
    }

    /**
     * A too-wide table as a grid at its natural width: the first column pinned, the rest panned
     * by the selection (never by hand: a horizontal drag steps cells).
     */
    @Composable
    private fun PannedRow(index: Int, row: RenderItem.TableRow, widths: List<Int>, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
        val density = LocalDensity.current
        val colors = MaterialTheme.colorScheme
        val spacing = if (row.header) 12.dp else 0.dp
        val top = with(density) { spacing.toPx() }
        val border = colors.outlineVariant
        val style = MaterialTheme.typography.bodyMedium.copy(
            color = colors.onSurface,
            fontWeight = if (row.header) FontWeight.SemiBold else FontWeight.Normal,
        )
        val codeBg = colors.surfaceVariant
        val link = colors.primary
        val pan = pans.getOrPut(row.blockIndex) { ScrollState(0) }

        @Composable
        fun Cell(c: Int) {
            val span = row.cellSpans.getOrNull(c)
            val cell = row.cells.getOrNull(c)
            Box(
                Modifier
                    .width(with(density) { widths.getOrElse(c) { 0 }.toDp() })
                    .fillMaxHeight()
                    .drawBehind { if (span != null) paintHighlights(BoxGeometry(span, 0f, size.height, BoxGeometry.Kind.CELL), highlight) }
                    .border(0.5.dp, border)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                if (cell != null) BasicText(remember(row, c) { styled(cell, codeBg, link) }, style = style)
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(start = 20.dp, end = 20.dp, top = spacing)
                .onSizeChanged { geometry[index] = BoxGeometry(row.source, top, it.height.toFloat(), BoxGeometry.Kind.ROW) }
                .drawBehind { geometry[index]?.let { paintHighlights(it, highlight) } }
                .border(0.5.dp, border),
        ) {
            Cell(0)
            Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(pan, enabled = false)) {
                for (c in 1 until widths.size) Cell(c)
            }
        }

        // Bring the selected cell into view: the row holding it pans the whole table.
        LaunchedEffect(row, pan) {
            snapshotFlow { highlight.word(highlight.current) }.collect { w ->
                val c = if (w == null) -1 else row.cellSpans.indexOfFirst { !it.isEmpty && it.overlaps(w) }
                if (c < 1) return@collect
                val left = (1 until c).sumOf { widths.getOrElse(it) { 0 } }
                val right = left + widths.getOrElse(c) { 0 }
                val target = when {
                    left < pan.value -> left
                    right > pan.value + pan.viewportSize -> right - pan.viewportSize
                    else -> return@collect
                }
                pan.animateScrollTo(target)
            }
        }
    }

    private companion object {
        val WHITESPACE = Regex("""\s+""")
    }
}

/** "#rrggbb" (what :core emits for COLOR spans) → Color; anything else is ignored. */
private fun cssColor(v: String): Color? =
    if (v.length == 7 && v[0] == '#') v.substring(1).toLongOrNull(16)?.let { Color(0xFF000000 or it) } else null

/** Rendered inline text with its styles; the image placeholder becomes a visible glyph. */
private fun styled(inline: InlineText, codeBg: Color, link: Color): AnnotatedString = buildAnnotatedString {
    append(inline.text.replace(IMAGE_PLACEHOLDER, "▣"))
    // MATH (the serif face of a whole formula) first, so that \mathsf and the like inside win.
    for (s in inline.styles.sortedBy { if (it.kind == StyleSpan.Kind.MATH) 0 else 1 }) {
        val style = when (s.kind) {
            StyleSpan.Kind.EMPHASIS -> SpanStyle(fontStyle = FontStyle.Italic)
            StyleSpan.Kind.STRONG -> SpanStyle(fontWeight = FontWeight.Bold)
            StyleSpan.Kind.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            StyleSpan.Kind.CODE -> SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)
            StyleSpan.Kind.LINK -> SpanStyle(color = link, textDecoration = TextDecoration.Underline)
            StyleSpan.Kind.HTML -> SpanStyle(fontFamily = FontFamily.Monospace, color = Color.Gray)
            // TeX drops a subscript about 0.15 em; Compose's Subscript (half an em) sits too low.
            StyleSpan.Kind.SUB -> SpanStyle(baselineShift = BaselineShift(-0.25f), fontSize = 0.75.em)
            StyleSpan.Kind.SUP, StyleSpan.Kind.FOOTNOTE -> SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em)
            StyleSpan.Kind.SANS -> SpanStyle(fontFamily = FontFamily.SansSerif)
            StyleSpan.Kind.MONO -> SpanStyle(fontFamily = FontFamily.Monospace)
            StyleSpan.Kind.SMALLCAPS -> SpanStyle(fontFeatureSettings = "smcp, c2sc")
            StyleSpan.Kind.COLOR -> SpanStyle(color = s.value?.let(::cssColor) ?: Color.Unspecified)
            StyleSpan.Kind.MATH -> SpanStyle(fontFamily = FontFamily.Serif)
        }
        addStyle(style, s.rendered.start, s.rendered.end)
    }
}

