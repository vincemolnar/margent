package app.margent.core.diff

import app.margent.core.parse.MarkdownParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * SPEC.md → Diffs: the edited and original views must parse into exactly the blocks of the
 * accepted and rejected text, whatever the marks wrap (fences, Markua attribute lines, blurbs,
 * table rows, list items, headings).
 */
class ViewStructureTest {
    private val src = javaClass.getResource("/fixtures/diff-structures.md")!!.readText().replace("\r\n", "\n")

    private fun shape(text: String, view: CriticMarkup.View?) = MarkdownParser.parse(text, view).blocks.map { b ->
        val t = b.inline?.text ?: b.rows.joinToString(" / ") { r -> r.inlines.joinToString("|") { it.text } }
        "${b.kind} q=${b.context.quoteDepth} cap=${b.context.caption} ${t.trim()}"
    }

    @Test
    fun editedViewParsesLikeTheAcceptedText() {
        assertEquals(shape(CriticMarkup.resolve(src, accept = true).text, null), shape(src, CriticMarkup.View.EDITED))
    }

    @Test
    fun originalViewParsesLikeTheRejectedText() {
        assertEquals(shape(CriticMarkup.resolve(src, accept = false).text, null), shape(src, CriticMarkup.View.ORIGINAL))
    }

    @Test
    fun diffViewKeepsTheStructureAndTheNewCaptions() {
        val d = shape(src, CriticMarkup.View.DIFF)
        assertEquals(1, d.count { it.startsWith("CODE") }, d.joinToString("\n"))
        assertTrue(d.last().endsWith("The end."), d.last())
        assertTrue(d.any { it.startsWith("IMAGE") && "cap=New Title" in it }, d.joinToString("\n"))
        assertTrue(d.none { it.substringAfter("cap=").substringAfter(' ').startsWith("{") }, d.joinToString("\n"))
    }
}
