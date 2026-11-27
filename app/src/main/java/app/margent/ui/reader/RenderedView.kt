package app.margent.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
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

/**
 * SPEC.md → Rendered review: CommonMark + GFM drawn as a lazy list of items, each keeping an
 * exact map back to source. Tables are shown wrapped, never horizontally scrollable. Images
 * show a placeholder with their alt text (no folder access and no network permission).
 */
class RenderedAdapter(private val doc: LoadedDocument) : ViewAdapter {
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

    @Composable
    private fun RowItem(index: Int, row: RenderItem.TableRow, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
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

