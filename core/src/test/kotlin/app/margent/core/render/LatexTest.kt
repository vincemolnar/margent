package app.margent.core.render

import app.margent.core.model.StyleSpan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LatexTest {
    private fun text(latex: String) = Latex.render(latex).text

    private fun styled(latex: String, kind: StyleSpan.Kind): List<String> {
        val m = Latex.render(latex)
        return m.styles.filter { it.kind == kind }.map { m.text.substring(it.rendered.start, it.rendered.end) }
    }

    @Test
    fun symbolsAndSpacing() {
        assertEquals("a ∧ b", text("a \\land b"))
        assertEquals("(V, L, ℓ0, E)", text("(V, L, \\ell_0, E)"))
        assertEquals("x ≺ y ⇒ y ≺ z", text("x \\prec y \\Rightarrow y \\prec z"))
        assertEquals("E = ∅", text("E= \\varnothing"))
        assertEquals("1, …, n", text("1, \\dots, n"))
    }

    @Test
    fun fontsBecomeStyles() {
        assertEquals("po", text("\\mathsf{po}"))
        assertEquals(listOf("po"), styled("\\mathsf{po}", StyleSpan.Kind.SANS))
        assertEquals(listOf("rf"), styled("\\prec_{\\mathit{rf}}", StyleSpan.Kind.SUB))
        assertTrue("rf" in styled("\\prec_{\\mathit{rf}}", StyleSpan.Kind.EMPHASIS))
        assertEquals("ℕ ⊆ ℤ", text("\\mathbb{N} \\subseteq \\mathbb{Z}"))
        assertEquals("grd", text("\\text{grd}"))
    }

    @Test
    fun scriptsAreStyledNotFlattened() {
        val m = Latex.render("b_j^i")
        assertEquals("bji", m.text)
        assertEquals(listOf("j"), styled("b_j^i", StyleSpan.Kind.SUB))
        assertEquals(listOf("i"), styled("b_j^i", StyleSpan.Kind.SUP))
        assertEquals(listOf("64"), styled("2^{64}", StyleSpan.Kind.SUP))
    }

    @Test
    fun accentsFracAndStackrel() {
        assertEquals("x", text("\\vec{x}"))
        assertEquals(listOf("x"), styled("\\vec{x}", StyleSpan.Kind.STRONG))
        assertEquals("G̅", text("\\overline{G}"))
        assertEquals("a/b", text("\\frac{a}{b}"))
        assertEquals("(a + 1)/2", text("\\frac{a+1}{2}"))
        assertEquals("=?", text("\\stackrel{?}{=}"))
        assertEquals(listOf("?"), styled("\\stackrel{?}{=}", StyleSpan.Kind.SUP))
    }

    @Test
    fun dissertationFormulas() {
        assertEquals("V = {bji ∣ i ∈ {1, …, n}}", text("V= \\{b_j^i \\mid i \\in \\{1, \\dots, n\\}\\}"))
        assertEquals("ρva ∧ ρerror", text("\\rho_{\\mathit{va}} \\land \\rho_{\\mathit{error}}"))
        assertEquals("Bi(x) ← φl", text("B_i(\\vec{x}) \\leftarrow \\varphi_l"))
    }

    @Test
    fun operatorsSignsAndPunctuation() {
        assertEquals("v := e", text("v := e"))
        assertEquals("a == b", text("a == b"))
        assertEquals("−19", text("-19"))
        assertEquals("x−1", text("x^{-1}"))
        assertEquals(listOf("−1"), styled("x^{-1}", StyleSpan.Kind.SUP))
        assertEquals("[−A; +B]", text("[-A;+B]"))
        assertEquals("a − b", text("a-b"))
        assertEquals("(−x)", text("(-x)"))
        assertEquals("I: x", text("I: x"))
        assertEquals("f′", text("f'"))
    }

    @Test
    fun scriptsOnOperatorsAndBigOperators() {
        assertEquals("a ≺rf b", text("a \\prec_{\\mathit{rf}} b"))
        assertEquals(listOf("rf"), styled("a \\prec_{\\mathit{rf}} b", StyleSpan.Kind.SUB))
        assertEquals("⋁i xi", text("\\bigvee_{i} x_i"))
        assertEquals("∑i=1n ai", text("\\sum_{i=1}^{n} a_i"))
    }

    @Test
    fun thinSpacesDoNotDouble() {
        assertEquals("1 ≤ i", text("1 \\, \\leq \\, i"))
        assertEquals("a b", text("a\\,b"))
    }

    @Test
    fun blackboardAndScriptAlphabets() {
        assertEquals("𝔾", text("\\mathbb{G}"))
        assertEquals("ℕ", text("\\mathbb{N}"))
        assertEquals("𝒯", text("\\mathcal{T}"))
        assertEquals("ℒ", text("\\mathcal{L}"))
    }

    @Test
    fun unknownCommandsShowTheirNameAndNothingThrows() {
        assertEquals("foo(x)", text("\\foo(x)"))
        for (bad in listOf("{", "}", "\\", "^", "_{", "\\frac{a}", "\\vec")) Latex.render(bad)
    }

    @Test
    fun stylesStayInsideTheText() {
        val samples = listOf("\\overline{\\mathbb{G}}_\\ell", "a_{n[i]}", "\\mathit{rf}\\text{-}\\mathit{val}", "2^{64}", "\\vec{ab}")
        for (s in samples) {
            val m = Latex.render(s)
            for (st in m.styles) assertTrue(st.rendered.start >= 0 && st.rendered.end <= m.text.length && st.rendered.start < st.rendered.end, "$s: $st in '${m.text}'")
        }
    }
}
