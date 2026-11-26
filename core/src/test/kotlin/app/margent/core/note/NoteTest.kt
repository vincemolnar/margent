package app.margent.core.note

import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationMatching
import app.margent.core.model.AnnotationTarget
import app.margent.core.model.Span
import app.margent.core.model.UnitKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoteMachineTest {
    @Test
    fun specDiagramTransitions() {
        val t = NoteMachine::next
        assertEquals(NoteState.KEYBOARD, t(NoteState.READING, NoteEvent.TAP_UNIT))
        assertEquals(NoteState.VOICE_HELD, t(NoteState.READING, NoteEvent.LONG_PRESS_UNIT))
        assertEquals(NoteState.VOICE_HELD, t(NoteState.KEYBOARD, NoteEvent.HOLD_FIELD))
        assertEquals(NoteState.FINISHING, t(NoteState.VOICE_HELD, NoteEvent.RELEASE))
        assertEquals(NoteState.IDLE, t(NoteState.FINISHING, NoteEvent.FINAL_TEXT))
        assertEquals(NoteState.KEYBOARD, t(NoteState.IDLE, NoteEvent.TAP_FIELD))
        assertEquals(NoteState.VOICE_HELD, t(NoteState.IDLE, NoteEvent.HOLD_FIELD))
        assertEquals(NoteState.READING, t(NoteState.KEYBOARD, NoteEvent.SAVE))
        assertEquals(NoteState.READING, t(NoteState.IDLE, NoteEvent.CANCEL))
    }

    @Test
    fun saveIsImpossibleWhileFinishingOrHolding() {
        assertNull(NoteMachine.next(NoteState.FINISHING, NoteEvent.SAVE))
        assertNull(NoteMachine.next(NoteState.VOICE_HELD, NoteEvent.SAVE))
        assertFalse(NoteState.FINISHING.canSave)
        assertTrue(NoteState.KEYBOARD.canSave && NoteState.IDLE.canSave)
    }

    @Test
    fun dictationAppendsWithSpaceOrNewline() {
        assertEquals("hello", NoteText.appendDictation("", " hello "))
        assertEquals("first part second", NoteText.appendDictation("first part", "second"))
        assertEquals("Done.\nNext", NoteText.appendDictation("Done.  ", "Next"))
        assertEquals("Kész?\nIgen", NoteText.appendDictation("Kész?", "Igen"))
        assertEquals("keep", NoteText.appendDictation("keep", "   "))
    }

    @Test
    fun tapsLongPressesAndFlingStops() {
        val c = TapClassifier::classify
        assertEquals(TapClassifier.Kind.TAP, c(false, 100, 400, false))
        assertEquals(TapClassifier.Kind.NONE, c(false, 100, 400, true), "the touch that stopped a fling is not a tap")
        assertEquals(TapClassifier.Kind.NONE, c(true, 100, 400, false))
        assertEquals(TapClassifier.Kind.LONG_PRESS, c(false, 450, 400, false))
    }
}

class AnnotationTest {
    @Test
    fun targetQuotesWithThirtyTwoCharactersOfContext() {
        val src = "a".repeat(40) + "QUOTE" + "b".repeat(40)
        val t = AnnotationTarget.of(src, UnitKind.SENTENCE, 40, 45)
        assertEquals("QUOTE", t.exact)
        assertEquals("a".repeat(32), t.prefix)
        assertEquals("b".repeat(32), t.suffix)
        val near = AnnotationTarget.of("xQy", UnitKind.WORD, 1, 2)
        assertEquals("x", near.prefix)
        assertEquals("y", near.suffix)
    }

    @Test
    fun contextNeverSplitsASurrogatePair() {
        val src = "🎉" + "a".repeat(31) + "Q" // the emoji's low surrogate is exactly 32 chars before Q
        val t = AnnotationTarget.of(src, UnitKind.WORD, src.length - 1, src.length)
        assertFalse(t.prefix.isNotEmpty() && Character.isLowSurrogate(t.prefix[0]))
    }

    @Test
    fun unitMatchingTrimsWhitespace() {
        val src = "  One.  Two."
        assertTrue(AnnotationMatching.sameSpan(src, Span(0, 6), Span(2, 6)))
        assertFalse(AnnotationMatching.sameSpan(src, Span(2, 6), Span(8, 12)))
    }

    @Test
    fun documentOrderPutsOrphansLast() {
        fun a(id: String, start: Int, status: AnchorStatus = AnchorStatus.ANCHORED) =
            Annotation(id, AnnotationTarget(UnitKind.SENTENCE, start, start + 1, "x", "", ""), "", "en", status, 0, 0)
        val ordered = AnnotationMatching.documentOrder(listOf(a("o", 0, AnchorStatus.ORPHANED), a("b", 9), a("a", 3)))
        assertEquals(listOf("a", "b", "o"), ordered.map { it.id })
    }
}
