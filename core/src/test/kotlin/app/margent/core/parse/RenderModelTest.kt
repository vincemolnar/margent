package app.margent.core.parse

import app.margent.core.model.BlockKind
import app.margent.core.model.StyleSpan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The render model the rendered view draws (SPEC.md → Rendered review). */
class RenderModelTest {
    private fun blocks(src: String) = MarkdownParser.parse(src).blocks

    @Test
    fun inlineStylesAreInRenderedCoordinates() {
        val b = blocks("Some *em*, **strong**, ~~gone~~, `code` and [a link](http://x.y).").single()
        val text = b.inline!!.text
        assertEquals("Some em, strong, gone, code and a link.", text)
        val styles = b.inline!!.styles.associate { it.kind to text.substring(it.rendered.start, it.rendered.end) }
        assertEquals("em", styles[StyleSpan.Kind.EMPHASIS])
        assertEquals("strong", styles[StyleSpan.Kind.STRONG])
        assertEquals("gone", styles[StyleSpan.Kind.STRIKE])
        assertEquals("code", styles[StyleSpan.Kind.CODE])
        assertEquals("a link", styles[StyleSpan.Kind.LINK])
        assertEquals("http://x.y", b.inline!!.styles.first { it.kind == StyleSpan.Kind.LINK }.value)
    }

    @Test
    fun headingLevelsAndListContext() {
        val bs = blocks("## Title\n\n- one\n  - nested\n- [x] done\n\n3. third\n\n> quoted\n")
        assertEquals(2, bs[0].context.headingLevel)
        assertEquals("•", bs[1].context.listMarker)
        assertEquals(1, bs[1].context.listDepth)
        assertEquals("◦", bs[2].context.listMarker)
        assertEquals(2, bs[2].context.listDepth)
        assertEquals(true, bs[3].context.task)
        assertEquals("3.", bs[4].context.listMarker)
        assertEquals(1, bs[5].context.quoteDepth)
        assertNull(bs[5].context.listMarker)
    }

    @Test
    fun secondParagraphOfAnItemHasNoMarker() {
        val bs = blocks("- first para\n\n  second para\n")
        assertEquals("•", bs[0].context.listMarker)
        assertNull(bs[1].context.listMarker)
        assertEquals(1, bs[1].context.listDepth)
    }

    @Test
    fun codeBlocksRenderTheirContentWithoutFencesOrIndent() {
        val fenced = blocks("```kt\nval a = 1\n\nval b = 2\n```\n").single()
        assertEquals("val a = 1\n\nval b = 2", fenced.inline!!.text)
        val indented = blocks("Para.\n\n    x = 1\n    y = 2\n").last()
        assertEquals(BlockKind.CODE, indented.kind)
        assertEquals("x = 1\ny = 2", indented.inline!!.text)
        // The map points back into the source.
        val src = "Para.\n\n    x = 1\n    y = 2\n"
        assertEquals('y', src[indented.inline!!.map.toSource(6)])
    }

    @Test
    fun tableCellsHaveInlineText() {
        val t = blocks("| **A** | B |\n|---|---|\n| `x` | y |\n").single()
        assertEquals(listOf("A", "B"), t.rows[0].inlines.map { it.text })
        assertEquals(listOf("x", "y"), t.rows[1].inlines.map { it.text })
    }

    @Test
    fun frontMatterMustLookLikeYaml() {
        assertEquals(BlockKind.FRONT_MATTER, blocks("---\ntitle: x\ntags:\n  - a\n# comment\n---\n# H\n").first().kind)
        // An unclosed block followed by prose and a later thematic break is not front matter.
        val broken = "---\ntitle: x\n---Bi\n# Heading\n\nSome prose sentence here.\n\n---\n\nEnd."
        assertEquals(BlockKind.RULE, blocks(broken).first().kind)
    }

    @Test
    fun rulesAndImagesAreBlocks() {
        val bs = blocks("One.\n\n---\n\n![Diagram](d.png)\n")
        assertEquals(listOf(BlockKind.PROSE, BlockKind.RULE, BlockKind.IMAGE), bs.map { it.kind })
        assertEquals("Diagram", bs[2].context.alt)
    }
}
