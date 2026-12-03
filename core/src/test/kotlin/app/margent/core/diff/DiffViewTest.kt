package app.margent.core.diff

import app.margent.core.model.BlockKind
import app.margent.core.model.StyleSpan
import app.margent.core.segment.DocumentBuilder
import app.margent.core.testing.Icu4jSegmenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** SPEC.md → Diffs: three views of one file, with units only outside deleted text. */
class DiffViewTest {
    private val builder = DocumentBuilder(Icu4jSegmenter())
    private val src = "# Plan\n\nThe rollout {--quickly --}starts in {~~March~>April~~}. {--Nobody objects.--} {++Teams agree.++}\n\n{--## Old part\n\nGone paragraph.--}\n\nLast line.\n"

    private fun words(view: CriticMarkup.View) =
        builder.build(src, true, "en", view).sentences.flatMap { s -> s.words.map { src.substring(it.start, it.end) } }

    private fun prose(view: CriticMarkup.View) =
        builder.build(src, true, "en", view).blocks.filter { it.kind != BlockKind.HEADING }.mapNotNull { it.inline?.text }

    @Test
    fun noViewsUnitReachesIntoHiddenOrDeletedText() {
        for (v in CriticMarkup.View.entries) {
            val doc = builder.build(src, true, "en", v)
            for (s in doc.sentences) {
                val text = src.substring(s.start, s.end)
                // Sentences may contain deleted words inside them, but never begin or end in marks or deleted text.
                assertTrue(!text.startsWith("{") && !text.endsWith("}") && !text.startsWith("Nobody") && !text.startsWith("Every"), "$v: $text")
                val words = s.words.map { src.substring(it.start, it.end) }
                assertTrue(words.none { it in setOf("quickly", "March", "Nobody", "Every", "weekend") }, "$v: $words")
                if (v == CriticMarkup.View.ORIGINAL) assertTrue(words.none { it in setOf("April", "Each", "schedule") }, "$v: $words")
            }
        }
    }

    @Test
    fun editedViewShowsTheAcceptedText() {
        assertEquals(listOf("The rollout starts in April. Teams agree.", "Last line."), prose(CriticMarkup.View.EDITED))
        assertTrue("quickly" !in words(CriticMarkup.View.EDITED))
        assertTrue("April" in words(CriticMarkup.View.EDITED))
    }

    @Test
    fun originalViewShowsTheRejectedTextWithoutUnitsOnDeletions() {
        val text = prose(CriticMarkup.View.ORIGINAL)
        assertEquals("The rollout quickly starts in March. Nobody objects.", text.first().trimEnd())
        val w = words(CriticMarkup.View.ORIGINAL)
        assertTrue("rollout" in w && "starts" in w)
        assertTrue("quickly" !in w && "March" !in w && "Nobody" !in w, w.toString())
        assertTrue("Teams" !in w)
    }

    @Test
    fun diffViewStylesBothSidesAndSkipsDeletedUnits() {
        val doc = builder.build(src, true, "en", CriticMarkup.View.DIFF)
        val para = doc.blocks.first { it.kind == BlockKind.PROSE }.inline!!
        fun styled(kind: StyleSpan.Kind) = para.styles.filter { it.kind == kind }.map { para.text.substring(it.rendered.start, it.rendered.end) }
        assertEquals(listOf("quickly ", "March", "Nobody objects."), styled(StyleSpan.Kind.DELETED))
        assertEquals(listOf("April", "Teams agree."), styled(StyleSpan.Kind.INSERTED))
        val w = words(CriticMarkup.View.DIFF)
        assertTrue("April" in w && "Teams" in w && "rollout" in w, w.toString())
        assertTrue("quickly" !in w && "March" !in w && "Nobody" !in w && "Gone" !in w, w.toString())
        // A wholly deleted sentence is no unit; the deleted paragraph is shown but holds none.
        val sentences = doc.sentences.map { src.substring(it.start, it.end) }
        assertTrue(sentences.none { it.contains("Nobody") && !it.contains("Teams") }, sentences.toString())
        assertTrue(sentences.none { it.contains("Gone") }, sentences.toString())
        assertTrue(doc.blocks.any { it.inline?.text == "Gone paragraph." })
    }

    @Test
    fun tableRowsAddedOrDeletedOnTheirOwnLinesKeepTheTable() {
        val head = "| Phase | Date |\n|---|---|\n"
        fun rows(src: String, v: CriticMarkup.View) = app.margent.core.parse.MarkdownParser.parse(src, v).blocks
            .single { it.kind == BlockKind.TABLE }.rows.map { r -> r.inlines.joinToString("|") { it.text } }
        val replaced = head + "{--| Pilot | March |--}\n{++| Pilot | May |++}\n| All | April |\n"
        assertEquals(listOf("Phase|Date", "Pilot|March", "All|April"), rows(replaced, CriticMarkup.View.ORIGINAL))
        assertEquals(listOf("Phase|Date", "Pilot|May", "All|April"), rows(replaced, CriticMarkup.View.EDITED))
        assertEquals(listOf("Phase|Date", "Pilot|March", "Pilot|May", "All|April"), rows(replaced, CriticMarkup.View.DIFF))
        val cell = head + "| Pilot | {~~March~>May~~} |\n"
        assertEquals(listOf("Phase|Date", "Pilot|May"), rows(cell, CriticMarkup.View.EDITED))
        assertEquals(listOf("Phase|Date", "Pilot|March"), rows(cell, CriticMarkup.View.ORIGINAL))
    }
}
