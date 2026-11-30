package app.margent.core.parse

import app.margent.core.model.BlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Markua attribute lines (Leanpub), as in exported book chapters (synthetic inputs). */
class MarkuaTest {
    private fun blocks(src: String) = MarkdownParser.parse(src).blocks

    @Test
    fun idLinesAreHidden() {
        val bs = blocks("{#sec-intro}\n# Intro\n\nText.\n")
        assertEquals(listOf(BlockKind.HEADING, BlockKind.PROSE), bs.map { it.kind })
    }

    @Test
    fun anAttributeLineBeforeAnImageGivesACaption() {
        val src = "Before.\n\n{format: kerml, id: \"FigT-X\", title: \"A model (Textual Notation)\", align: middle}\n![](models/x.kerml)\n\nAfter.\n"
        val bs = blocks(src)
        assertEquals(listOf(BlockKind.PROSE, BlockKind.IMAGE, BlockKind.PROSE), bs.map { it.kind })
        assertEquals("models/x.kerml", bs[1].context.src)
        assertEquals("A model (Textual Notation)", bs[1].context.caption)
        assertTrue("models/x.kerml" in MarkdownParser.parse(src).images)
    }

    @Test
    fun aBlurbIsAQuoteAndItsMarkersAreHidden() {
        val bs = blocks("{blurb, class: warning}\nTake care with this.\n{/blurb}\n\nNormal.\n")
        assertEquals("Take care with this.", bs[0].inline!!.text)
        assertEquals(1, bs[0].context.quoteDepth)
        assertEquals("Normal.", bs[1].inline!!.text)
        assertEquals(0, bs[1].context.quoteDepth)
    }

    @Test
    fun aBlurbOverSeveralParagraphs() {
        val bs = blocks("{blurb}\nFirst.\n\nSecond.\n{/blurb}\n\nAfter.\n")
        assertEquals(listOf(1, 1, 0), bs.map { it.context.quoteDepth })
    }

    @Test
    fun anAttributeLineBeforeATable() {
        val bs = blocks("{type: table, id: \"T1\", title: \"Kinds\"}\n| A | B |\n| --- | --- |\n| 1 | 2 |\n")
        assertEquals(BlockKind.TABLE, bs.last().kind, bs.map { it.kind }.toString())
        assertTrue(bs.none { it.kind == BlockKind.PROSE && it.inline!!.text.contains("type: table") }, bs.map { it.inline?.text }.toString())
    }

    @Test
    fun ordinaryBracesStayText() {
        assertEquals("Set {a, b} is small.", blocks("Set {a, b} is small.\n").single().inline!!.text)
    }
}
