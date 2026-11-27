package app.margent.core.parse

import app.margent.core.model.Atom
import app.margent.core.model.BlockKind
import app.margent.core.model.InlineText
import app.margent.core.model.Sentence
import app.margent.core.model.StyleSpan
import app.margent.core.segment.DocumentBuilder
import app.margent.core.testing.Icu4jSegmenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Math, inline HTML, HTML tables, and footnotes in the render model (synthetic inputs only). */
class MathHtmlFootnoteTest {
    private fun blocks(src: String) = MarkdownParser.parse(src).blocks

    private fun styled(inline: InlineText, kind: StyleSpan.Kind) =
        inline.styles.filter { it.kind == kind }.map { inline.text.substring(it.rendered.start, it.rendered.end) }

    @Test
    fun inlineMathRendersAsOneAtomMappedToItsLatex() {
        val src = "Take \$`x_1 \\le \\ell`\$ now."
        val inline = blocks(src).single().inline!!
        assertEquals("Take x1 ≤ ℓ now.", inline.text)
        val atom = inline.atoms.single { it.kind == Atom.Kind.MATH }
        assertEquals("x1 ≤ ℓ", inline.text.substring(atom.rendered.start, atom.rendered.end))
        assertEquals(listOf("1"), styled(inline, StyleSpan.Kind.SUB))
        // The atom's source is the LaTeX; the $` and `$ delimiters are markup around it.
        assertEquals("x_1 \\le \\ell", src.substring(inline.map.toSource(atom.rendered.start), inline.map.sourceEndTight(atom.rendered.end)))
    }

    @Test
    fun mathRightAfterAnHtmlTagIsStillMath() {
        val inline = blocks("A <span style=\"color: ntred\">\$`\\prec`\$</span> b.").single().inline!!
        assertEquals("A ≺ b.", inline.text)
        val color = inline.styles.single { it.kind == StyleSpan.Kind.COLOR }
        assertEquals("#d32f2f", color.value)
        assertEquals("≺", inline.text.substring(color.rendered.start, color.rendered.end))
    }

    @Test
    fun knownHtmlTagsBecomeStylesAndUnknownOnesStayVisible() {
        val inline = blocks("<span class=\"smallcaps\">Tool</span> x<sup>2</sup> <em>e</em> <blink>z</blink>").single().inline!!
        assertEquals("Tool x2 e <blink>z</blink>", inline.text)
        assertEquals(listOf("Tool"), styled(inline, StyleSpan.Kind.SMALLCAPS))
        assertEquals(listOf("2"), styled(inline, StyleSpan.Kind.SUP))
        assertEquals(listOf("e"), styled(inline, StyleSpan.Kind.EMPHASIS))
        assertEquals(listOf("<blink>", "</blink>"), styled(inline, StyleSpan.Kind.HTML))
    }

    @Test
    fun displayMathIsOneLinePerFormulaLine() {
        val src = "Text.\n\n``` math\n\\begin{aligned}\n  A &\\leftarrow B \\\\\n  \\bot &\\leftarrow A\n\\end{aligned}\n```\n"
        val b = blocks(src).single { it.kind == BlockKind.MATH }
        assertEquals("A ← B\n⊥ ← A", b.inline!!.text)
        assertEquals(listOf("A &\\leftarrow B", "\\bot &\\leftarrow A"), b.lines.map { src.substring(it.start, it.end) })
        val doc = DocumentBuilder(Icu4jSegmenter()).build(src, markdown = true, language = "en")
        val math = doc.sentences.single { it.kind == Sentence.Kind.MATH }
        assertEquals(2, math.words.size)
    }

    @Test
    fun htmlTableBecomesRowsAndCellsWithEmptyCellsKept() {
        val src = """
            <table>
            <tbody>
            <tr>
            <td><strong>Name</strong></td>
            <td>Value</td>
            </tr>
            <tr>
            <td>a</td>
            <td></td>
            <td><table><tr><td>!<sup>1</sup></td></tr></table></td>
            </tr>
            </tbody>
            </table>
        """.trimIndent() + "\n"
        val t = blocks(src).single()
        assertEquals(BlockKind.TABLE, t.kind)
        assertEquals(2, t.rows.size)
        assertEquals(listOf("Name", "Value"), t.rows[0].inlines.map { it.text })
        assertEquals(listOf("a", "", "!1"), t.rows[1].inlines.map { it.text })
        assertEquals(listOf("Name"), styled(t.rows[0].inlines[0], StyleSpan.Kind.STRONG))
        val doc = DocumentBuilder(Icu4jSegmenter()).build(src, markdown = true, language = "en")
        // Empty cells are no words.
        assertEquals(listOf(2, 2), doc.sentences.map { it.words.size })
    }

    @Test
    fun htmlHeaderRowsComeFromTheadOrThOnly() {
        val bare = blocks("<table>\n<tr><td><strong>A</strong></td><td>B</td></tr>\n<tr><td>1</td><td>2</td></tr>\n</table>\n").single()
        assertEquals(listOf(false, false), bare.rows.map { it.header })
        val th = blocks("<table>\n<tr><th>A</th><th>B</th></tr>\n<tr><td>1</td><td>2</td></tr>\n</table>\n").single()
        assertEquals(listOf(true, false), th.rows.map { it.header })
        val thead = blocks("<table>\n<thead>\n<tr><td>A</td><td>B</td></tr>\n</thead>\n<tbody>\n<tr><td>1</td><td>2</td></tr>\n</tbody>\n</table>\n").single()
        assertEquals(listOf(true, false), thead.rows.map { it.header })
        assertEquals(listOf(true, false), blocks("| A | B |\n|---|---|\n| 1 | 2 |\n").single().rows.map { it.header })
    }

    @Test
    fun wrapperDivsAreHidden() {
        val bs = blocks("<div class=\"description\">\n\nInside.\n\n</div>\n")
        assertEquals(listOf(BlockKind.PROSE), bs.map { it.kind })
        assertEquals("Inside.", bs.single().inline!!.text)
    }

    @Test
    fun footnotesReferencesAndDefinitions() {
        val src = "Claim here[^2] and [not a link].\n\n[^2]: A *prose* note.\n\n[^3]: <https://example.org/>\n"
        val bs = blocks(src)
        val body = bs[0].inline!!
        assertEquals("Claim here2 and [not a link].", body.text)
        assertEquals(listOf("2"), styled(body, StyleSpan.Kind.FOOTNOTE))
        assertTrue(body.styles.none { it.kind == StyleSpan.Kind.LINK })
        assertEquals("2", bs[1].context.footnote)
        assertEquals("A prose note.", bs[1].inline!!.text)
        assertEquals("3", bs[2].context.footnote)
        assertEquals("https://example.org/", bs[2].inline!!.text)
        // "here" stays a word next to the footnote atom.
        val doc = DocumentBuilder(Icu4jSegmenter()).build(src, markdown = true, language = "en")
        val words = doc.sentences.first().words.map { src.substring(it.start, it.end) }
        assertTrue("here" in words && "2" in words, "$words")
    }

    @Test
    fun definedReferenceLinksAreStillLinks() {
        val inline = blocks("See [docs].\n\n[docs]: https://example.org\n").first().inline!!
        assertEquals("See docs.", inline.text)
        assertEquals("https://example.org", inline.styles.single { it.kind == StyleSpan.Kind.LINK }.value)
    }
}
