package app.margent.core.diff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CriticMarkupTest {
    private val src = "The rollout {--quickly --}starts in {~~March~>April~~}{++ for every team++}. {>>comment<<} {==kept==}"

    @Test
    fun findsChangesButNotComments() {
        assertTrue(CriticMarkup.hasChanges(src))
        assertFalse(CriticMarkup.hasChanges("Only a {>>comment<<} and {==highlight==}."))
        val cs = CriticMarkup.changes(src)
        assertEquals(3, cs.size)
        assertEquals("quickly ", cs[0].deleted!!.let { src.substring(it.start, it.end) })
        assertEquals("March", cs[1].deleted!!.let { src.substring(it.start, it.end) })
        assertEquals("April", cs[1].inserted!!.let { src.substring(it.start, it.end) })
        assertEquals(" for every team", cs[2].inserted!!.let { src.substring(it.start, it.end) })
    }

    @Test
    fun resolvingAcceptsOrRejects() {
        assertEquals("The rollout starts in April for every team. {>>comment<<} {==kept==}", CriticMarkup.resolve(src, accept = true).text)
        assertEquals("The rollout quickly starts in March. {>>comment<<} {==kept==}", CriticMarkup.resolve(src, accept = false).text)
        val r = CriticMarkup.resolve(src, accept = true)
        val start = src.indexOf("starts")
        assertEquals(r.text.indexOf("starts"), r.toResolved(start))
    }

    @Test
    fun resolvingLeavesNoDoubledWhitespace() {
        val doc = "Intro. {--Old sentence.--} {++New sentence.++} End.\n\n{--## Gone\n\nGone text.--}\n\n{++## Kept++}\n\nLast.\n"
        assertEquals("Intro. New sentence. End.\n\n## Kept\n\nLast.\n", CriticMarkup.resolve(doc, accept = true).text)
        assertEquals("Intro. Old sentence. End.\n\n## Gone\n\nGone text.\n\nLast.\n", CriticMarkup.resolve(doc, accept = false).text)
    }

    @Test
    fun wholeLineChangesTakeTheirLineBreak() {
        val doc = "| A | B |\n|---|---|\n{--| 1 | old |--}\n{++| 1 | new |++}\n| 2 | x |\n"
        assertEquals("| A | B |\n|---|---|\n| 1 | new |\n| 2 | x |\n", CriticMarkup.resolve(doc, accept = true).text)
        assertEquals("| A | B |\n|---|---|\n| 1 | old |\n| 2 | x |\n", CriticMarkup.resolve(doc, accept = false).text)
        assertEquals("- a\n- c\n", CriticMarkup.resolve("- a\n{--- b--}\n- c\n", accept = true).text)
    }

    @Test
    fun maskingKeepsLengthAndLineStarts() {
        val doc = "Intro.\n\n{--## Old heading--}\n{++## New heading++}\n"
        for (v in CriticMarkup.View.entries) assertEquals(doc.length, CriticMarkup.mask(doc, v).length)
        val edited = CriticMarkup.mask(doc, CriticMarkup.View.EDITED)
        assertTrue(edited.contains("\n   ## New heading"), edited)
        assertFalse(edited.contains("Old"), edited)
        val original = CriticMarkup.mask(doc, CriticMarkup.View.ORIGINAL)
        assertTrue(original.contains("\n   ## Old heading"), original)
        assertFalse(original.contains("New"), original)
    }

    @Test
    fun markEditsAtWordLevel() {
        assertEquals(
            "The rollout {~~starts~>begins~~} in March{++ for all teams++}.",
            CriticMarkup.markEdits("The rollout starts in March.", "The rollout begins in March for all teams."),
        )
        assertEquals("Keep {--this --}text.", CriticMarkup.markEdits("Keep this text.", "Keep text."))
        assertEquals("Same.", CriticMarkup.markEdits("Same.", "Same."))
    }
}
