package app.margent.core.note

/**
 * The note-mode state machine; SPEC.md → Note mode → States is its contract:
 *
 * ```
 * Reading(Sentence ⇄ Word) --tap--> Keyboard --hold field--> VoiceHeld
 * Reading --long press--> VoiceHeld --release--> Finishing --final text (≤ 2 s)--> Idle
 * Idle --tap field--> Keyboard;  Idle --hold field--> VoiceHeld
 * Keyboard / Idle --Save / Cancel--> Reading
 * ```
 *
 * Save is disabled in Finishing, so a note is never saved with a half-received transcript.
 */
enum class NoteState {
    READING, KEYBOARD, VOICE_HELD, FINISHING, IDLE;

    val inNoteMode: Boolean get() = this != READING
    val canSave: Boolean get() = this == KEYBOARD || this == IDLE
}

enum class NoteEvent { TAP_UNIT, LONG_PRESS_UNIT, TAP_FIELD, HOLD_FIELD, RELEASE, FINAL_TEXT, SAVE, CANCEL }

object NoteMachine {
    /** The next state, or null when [event] is not allowed in [state]. */
    fun next(state: NoteState, event: NoteEvent): NoteState? = when (state) {
        NoteState.READING -> when (event) {
            NoteEvent.TAP_UNIT -> NoteState.KEYBOARD
            NoteEvent.LONG_PRESS_UNIT -> NoteState.VOICE_HELD
            else -> null
        }
        NoteState.KEYBOARD -> when (event) {
            NoteEvent.HOLD_FIELD -> NoteState.VOICE_HELD
            NoteEvent.TAP_FIELD -> NoteState.KEYBOARD
            NoteEvent.SAVE, NoteEvent.CANCEL -> NoteState.READING
            else -> null
        }
        NoteState.VOICE_HELD -> when (event) {
            NoteEvent.RELEASE -> NoteState.FINISHING
            else -> null
        }
        NoteState.FINISHING -> when (event) {
            NoteEvent.FINAL_TEXT -> NoteState.IDLE
            else -> null
        }
        NoteState.IDLE -> when (event) {
            NoteEvent.TAP_FIELD -> NoteState.KEYBOARD
            NoteEvent.HOLD_FIELD -> NoteState.VOICE_HELD
            NoteEvent.SAVE, NoteEvent.CANCEL -> NoteState.READING
            else -> null
        }
    }
}

object NoteText {
    private val SENTENCE_END = Regex("""[.!?…]["'”’)\]]*$""")

    /**
     * SPEC.md → Note mode: dictated text is appended, separated by a space, or by a newline if
     * the existing text ends with sentence punctuation.
     */
    fun appendDictation(existing: String, dictated: String): String {
        val add = dictated.trim()
        if (add.isEmpty()) return existing
        val base = existing.trimEnd()
        if (base.isEmpty()) return add
        val separator = if (SENTENCE_END.containsMatchIn(base)) "\n" else " "
        return base + separator + add
    }
}

/**
 * SPEC.md → Taps: a tap is no movement past slop, released before the long-press timeout, and
 * not the touch that stopped a fling. A long press fires at the timeout; movement after it is ignored.
 */
object TapClassifier {
    enum class Kind { TAP, LONG_PRESS, NONE }

    fun classify(movedPastSlop: Boolean, heldMs: Long, longPressMs: Long, stoppedFling: Boolean): Kind = when {
        stoppedFling -> Kind.NONE
        heldMs >= longPressMs -> if (movedPastSlop) Kind.NONE else Kind.LONG_PRESS
        movedPastSlop -> Kind.NONE
        else -> Kind.TAP
    }
}
