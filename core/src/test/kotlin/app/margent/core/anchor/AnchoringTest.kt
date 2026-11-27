package app.margent.core.anchor

import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationTarget
import app.margent.core.model.Span
import app.margent.core.model.UnitKind
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditTransformerTest {
    private fun t(s: Int, e: Int, r: Replace) = EditTransformer.transform(Span(s, e), r)

    @Test
    fun beforeAfterInsideAndOverlapping() {
        assertEquals(Span(10, 15), t(10, 15, Replace(0, 2, "abcd")).let { Span(it!!.start - 2, it.end - 2) })
        assertEquals(Span(0, 5), t(0, 5, Replace(7, 9, "")), "edit after: unchanged")
        assertEquals(Span(0, 8), t(0, 5, Replace(2, 2, "xyz")), "insertion inside extends")
        assertEquals(Span(0, 5), t(0, 5, Replace(5, 5, "xyz")), "insertion at the end is outside")
        assertEquals(Span(8, 13), t(5, 10, Replace(5, 5, "xyz")), "insertion at the start is outside")
        assertEquals(Span(0, 3), t(0, 5, Replace(3, 8, "Q")), "tail deleted: clipped")
        // Chars 5..7 survive and move to 4..6.
        assertEquals(Span(4, 7), t(3, 8, Replace(0, 5, "abcd")), "head deleted: starts after the new text")
        assertNull(t(3, 5, Replace(2, 6, "zz")), "fully replaced: orphaned")
    }

    @Test
    fun singleReplaceBetweenTwoTexts() {
        assertEquals(Replace(3, 3, "XY"), Replace.between("abcdef", "abcXYdef"))
        assertEquals(Replace(1, 3, ""), Replace.between("abcd", "ad"))
        assertEquals("aaZa", Replace.between("aaaa", "aaZa")!!.applyTo("aaaa"))
        assertNull(Replace.between("same", "same"))
        val r = Replace.between("a🎉b", "a🎈b")!!
        assertEquals("a🎈b", r.applyTo("a🎉b"))
        assertTrue(!Character.isLowSurrogate("a🎉b"[r.start]), "never starts inside a surrogate pair")
    }

    /**
     * SPEC.md → Acceptance tests → Anchoring: random edit sequences (insert/delete/replace,
     * 1 000 runs) keep every non-orphaned annotation's `exact` equal to the text at its span.
     * A character-level model checks more: each annotation covers exactly the characters it
     * owned, plus text inserted strictly inside it.
     */
    @Test
    fun randomEditSequencesKeepAnnotationsOnTheirText() {
        val rnd = Random(20261127)
        repeat(1_000) { run ->
            var text = String(CharArray(rnd.nextInt(20, 120)) { "abcdefghij klmn.,".random(rnd) })
            // owner[i] = set of annotation indices owning char i
            var owners = List(text.length) { mutableSetOf<Int>() }
            var anns = (0 until rnd.nextInt(1, 6)).map { k ->
                val s = rnd.nextInt(0, text.length - 1)
                val e = rnd.nextInt(s + 1, minOf(text.length, s + 30) + 1)
                for (i in s until e) owners[i] += k
                Annotation("a$k", AnnotationTarget.of(text, UnitKind.SENTENCE, s, e), "", "en", AnchorStatus.ANCHORED, 0, 0)
            }
            repeat(rnd.nextInt(1, 15)) {
                val a = rnd.nextInt(0, text.length + 1)
                val b = rnd.nextInt(a, minOf(text.length, a + 10) + 1)
                val ins = String(CharArray(rnd.nextInt(0, 6)) { "XYZ ".random(rnd) })
                val r = Replace(a, b, ins)
                val newText = r.applyTo(text)
                // Model: inserted chars belong to annotations that strictly contain the edit.
                val inserted = List(ins.length) {
                    anns.indices.filter { k ->
                        val sp = anns[k].target.span
                        anns[k].status == AnchorStatus.ANCHORED && sp.start < a && sp.end > b
                    }.toMutableSet()
                }
                owners = owners.subList(0, a) + inserted + owners.subList(b, owners.size)
                anns = EditTransformer.apply(anns, r, newText)
                text = newText
            }
            anns.forEachIndexed { k, ann ->
                if (ann.status == AnchorStatus.ORPHANED) {
                    assertTrue(owners.none { k in it }, "run $run: annotation $k orphaned although some of its text survives")
                    return@forEachIndexed
                }
                val sp = ann.target.span
                assertEquals(text.substring(sp.start, sp.end), ann.target.exact, "run $run: exact drifted")
                val owned = owners.indices.filter { k in owners[it] }
                assertEquals(owned.first(), sp.start, "run $run: start of annotation $k")
                assertEquals(owned.last() + 1, sp.end, "run $run: end of annotation $k")
            }
        }
    }
}

class ReAnchorerTest {
    private fun ann(text: String, exact: String): Annotation {
        val s = text.indexOf(exact)
        return Annotation("a", AnnotationTarget.of(text, UnitKind.SENTENCE, s, s + exact.length), "note", "en", AnchorStatus.ANCHORED, 0, 0)
    }

    @Test
    fun unchangedPositionIsKept() {
        val text = "One. Two three. Four."
        val r = ReAnchorer.reAnchor(ann(text, "Two three."), text)
        assertEquals(ReAnchorer.How.KEPT, r.how)
    }

    @Test
    fun movedTextIsFoundExactly() {
        val old = "One. Two three. Four."
        val new = "Zero. " + old
        val r = ReAnchorer.reAnchor(ann(old, "Two three."), new)
        assertEquals(ReAnchorer.How.EXACT, r.how)
        assertEquals("Two three.", new.substring(r.annotation.target.start, r.annotation.target.end))
    }

    @Test
    fun duplicateQuotesAreDisambiguatedByContext() {
        val old = "Intro alpha. Same text. Middle beta. Same text. End."
        val a = old.lastIndexOf("Same text.")
        val second = Annotation("a", AnnotationTarget.of(old, UnitKind.SENTENCE, a, a + 10), "", "en", AnchorStatus.ANCHORED, 0, 0)
        val new = "Preface. " + old.replace("Intro alpha.", "Intro gamma, longer.")
        val r = ReAnchorer.reAnchor(second, new)
        assertEquals(new.lastIndexOf("Same text."), r.annotation.target.start, "the one after 'Middle beta.' is chosen")
    }

    /**
     * SPEC.md → Acceptance tests → Re-anchoring: after an external edit that inserts a
     * paragraph above and fixes a typo inside the quote, the annotation re-anchors to the right
     * sentence.
     */
    @Test
    fun paragraphAboveAndTypoInsideTheQuote() {
        val old = "# Plan\n\nThe rollout starts in March. Every team migrtes in one weekend. Support stays.\n"
        val new = "# Plan\n\nA new paragraph was added here. It has two sentences.\n\n" +
            "The rollout starts in March. Every team migrates in one weekend. Support stays.\n"
        val r = ReAnchorer.reAnchor(ann(old, "Every team migrtes in one weekend."), new)
        assertEquals(ReAnchorer.How.FUZZY, r.how)
        val found = new.substring(r.annotation.target.start, r.annotation.target.end)
        assertTrue(found.startsWith("Every team migrat"), "re-anchored to '$found'")
    }

    @Test
    fun longQuoteMatchesByHeadAndTail() {
        val sentence = "This sentence is considerably longer than thirty-two characters in total."
        val old = "Start. $sentence End."
        val new = "Inserted first. Start. " + sentence.replace("considerably", "considerabley") + " End."
        val r = ReAnchorer.reAnchor(ann(old, sentence), new)
        assertEquals(ReAnchorer.How.FUZZY, r.how)
        val found = new.substring(r.annotation.target.start, r.annotation.target.end)
        assertTrue(found.startsWith("This sentence") && found.endsWith("in total."), "found '$found'")
    }

    /** Seen on the emulator: a typo shortened a long quote and the fuzzy span took the next space. */
    @Test
    fun fuzzySpansAreTrimmed() {
        val old = "The rollout starts in March. Every team migrates in one weekend. Support stays on call."
        val new = "Added first. " + old.replace("migrates", "migrats")
        val r = ReAnchorer.reAnchor(ann(old, "Every team migrates in one weekend."), new)
        val found = new.substring(r.annotation.target.start, r.annotation.target.end)
        assertEquals(found.trim(), found, "no leading or trailing whitespace: '$found'")
        assertTrue(found.startsWith("Every team") && found.endsWith("weekend."), found)
    }

    @Test
    fun goneTextIsOrphaned() {
        val old = "Keep this. Remove that entirely please. Keep too."
        val new = "Keep this. Keep too. Something else completely different here."
        val r = ReAnchorer.reAnchor(ann(old, "Remove that entirely please."), new)
        assertEquals(ReAnchorer.How.ORPHANED, r.how)
        assertEquals(AnchorStatus.ORPHANED, r.annotation.status)
    }
}
