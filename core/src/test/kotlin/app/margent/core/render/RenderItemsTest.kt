package app.margent.core.render

import app.margent.core.segment.DocumentBuilder
import app.margent.core.testing.Icu4jSegmenter
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RenderItemsTest {
    private val builder = DocumentBuilder(Icu4jSegmenter())

    @Test
    fun tablesBecomeRowsAndFrontMatterIsDropped() {
        val src = "---\nt: x\n---\n# H\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n---\n\n![x](y.png)\n"
        val items = RenderItems.of(builder.build(src, true, "en"))
        assertEquals(
            listOf("Text", "TableRow", "TableRow", "Rule", "Image"),
            items.map { it::class.simpleName },
        )
        val rows = items.filterIsInstance<RenderItem.TableRow>()
        assertTrue(rows[0].header && !rows[0].last && rows[1].last)
    }

    @Test
    fun everySentenceOfTheRenderedViewHasAnItem() {
        val src = File(javaClass.getResource("/fixtures/en-plan.md")!!.toURI()).readText()
        val doc = builder.build(src, true, "en")
        val items = RenderItems.of(doc)
        for (s in doc.sentencesFor(raw = false)) {
            val item = items[RenderItems.itemAt(items, s.start)]
            assertTrue(item.source.start <= s.start && s.start < item.source.end, "no item shows '${src.substring(s.start, s.end)}'")
        }
    }

    @Test
    fun offsetsBetweenItemsMapToThePreviousItem() {
        val src = "One.\n\n\n\nTwo."
        val items = RenderItems.of(builder.build(src, true, "en"))
        assertEquals(0, RenderItems.itemAt(items, 6))
        assertEquals(1, RenderItems.itemAt(items, 8))
    }

    @Test
    fun columnWeightsFollowContentButStayBounded() {
        val w = RenderItems.columnWeights(listOf(listOf(4, 0, 100), listOf(16, 0)))
        assertEquals(listOf(4f, kotlin.math.sqrt(2f), kotlin.math.sqrt(60f)), w)
    }
}
