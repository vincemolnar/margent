package app.margent.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

class OffsetMapTest {
    // source: "a **bold** b"   rendered: "a bold b"
    private val src = "a **bold** b"
    private val map = OffsetMap.Builder().apply {
        text(src, 0, 2)
        inlineGap(2, 4)
        text(src, 4, 8)
        inlineGap(8, 10)
        text(src, 10, 12)
    }.build()

    @Test
    fun rendersTextWithoutMarkup() {
        assertEquals("a bold b", map.first)
    }

    @Test
    fun mapsCharByCharInsideRuns() {
        val m = map.second
        assertEquals(0, m.toSource(0))
        assertEquals(4, m.toSource(2)) // 'b' of bold
        assertEquals(10, m.toSource(6)) // ' ' after bold
        assertEquals(12, m.toSource(8)) // end
    }

    @Test
    fun widensOverInlineMarkupButNotPlainText() {
        val m = map.second
        assertEquals(2, m.sourceStart(2), "a range starting at 'bold' includes the opening **")
        assertEquals(10, m.sourceEnd(6), "a range ending after 'bold' includes the closing **")
        assertEquals(1, m.sourceStart(1), "mid-run start is not widened")
    }

    @Test
    fun structureGapsAreNotWidened() {
        // "> a\n> b" rendered "a b"
        val s = "> a\n> b"
        val (text, m) = OffsetMap.Builder().apply {
            structureGap(0, 2)
            text(s, 2, 3)
            mapped(" ", 3, 4)
            structureGap(4, 6)
            text(s, 6, 7)
        }.build()
        assertEquals("a b", text)
        assertEquals(2, m.sourceStart(0))
        assertEquals(6, m.sourceStart(2))
        assertEquals(listOf(Span(0, 2), Span(4, 6)), m.gapSpans())
    }

    @Test
    fun atomicRunsMapToTheirStart() {
        // "x ![i](p.png) y" with the image rendered as one placeholder.
        val s = "x ![i](p.png) y"
        val (text, m) = OffsetMap.Builder().apply {
            text(s, 0, 2)
            mapped("￼", 2, 13)
            text(s, 13, 15)
        }.build()
        assertEquals("x ￼ y", text)
        assertEquals(2, m.toSource(2))
        assertEquals(13, m.sourceEnd(3))
        assertEquals(13, m.toSource(3))
        assertEquals(3, m.toRendered(13))
    }
}
