package app.margent.ui.reader

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.margent.core.cursor.RawChunks
import app.margent.core.model.Span

/**
 * SPEC.md → Raw review: the source text, Markdown punctuation in a quieter colour, soft-wrapped;
 * a lazy list of line-aligned chunks.
 */
class RawAdapter(private val doc: LoadedDocument, private val monospace: Boolean) : ViewAdapter {
    private val markup: List<List<Span>> = run {
        val m = doc.document?.markup.orEmpty()
        doc.chunks.map { chunk ->
            m.filter { it.end > chunk.start && it.start < chunk.end }
                .map { Span(maxOf(it.start, chunk.start) - chunk.start, minOf(it.end, chunk.end) - chunk.start) }
        }
    }

    override val itemCount: Int get() = doc.chunks.size

    override fun itemAt(offset: Int): Int = RawChunks.chunkAt(doc.chunks, offset)

    @Composable
    override fun Item(index: Int, geometry: MutableMap<Int, ItemGeometry>, highlight: HighlightState) {
        val chunk = doc.chunks[index]
        val quiet = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        val style = rawStyle(monospace)
        val text = remember(doc, index, quiet) { annotate(doc.source, chunk, markup[index], quiet) }
        BasicText(
            text = text,
            style = style,
            onTextLayout = { layout ->
                geometry[index] = TextGeometry(
                    layout, chunk, 0f,
                    toRendered = { (it - chunk.start).coerceIn(0, chunk.length) },
                    toSource = { (chunk.start + it).coerceAtMost(chunk.end) },
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .drawBehind { geometry[index]?.let { paintHighlights(it, highlight) } },
        )
    }

    private fun annotate(source: String, chunk: Span, markup: List<Span>, quiet: Color): AnnotatedString = buildAnnotatedString {
        append(source, chunk.start, chunk.end)
        for (m in markup) addStyle(SpanStyle(color = quiet), m.start, m.end)
    }
}

@Composable
fun rawStyle(monospace: Boolean): TextStyle = MaterialTheme.typography.bodyLarge.copy(
    color = MaterialTheme.colorScheme.onSurface,
    lineHeight = 1.5.em,
    fontFamily = if (monospace) FontFamily.Monospace else MaterialTheme.typography.bodyLarge.fontFamily,
)
