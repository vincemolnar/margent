package app.margent.core.voice

/**
 * SPEC.md → Speech recognition → Degradation ladder.
 * L1: the recognizer consumes injected audio (live text + clip).
 * L2: it ignores EXTRA_AUDIO_SOURCE and owns the mic (live text, no clip).
 * L3: no usable recognizer now (clip saved, transcript pending).
 */
enum class VoiceLevel { L1, L2, L3 }

object VoiceLevels {
    const val L2_WINDOW_MS = 1_000L

    /** Bytes per millisecond of 16 kHz mono 16-bit PCM. */
    const val PCM_BYTES_PER_MS = 32

    /**
     * Live decision during a take with injected audio. L1 as soon as the pipe is seen read;
     * L2 once the pipe stayed unread for 1 s after onReadyForSpeech, widened by the time the
     * pipe's capacity represents (a read is only visible after more than the capacity was
     * written); null while undecided.
     */
    fun decide(readyAtMs: Long?, firstDrainAtMs: Long?, nowMs: Long, pipeCapacityBytes: Int): VoiceLevel? {
        if (firstDrainAtMs != null) return VoiceLevel.L1
        if (readyAtMs == null) return null
        val window = L2_WINDOW_MS + pipeCapacityBytes / PCM_BYTES_PER_MS
        return if (nowMs - readyAtMs > window) VoiceLevel.L2 else null
    }

    /**
     * Errors before any text that mean "this recognizer cannot do this language now", so the
     * take falls back to L3 (SPEC.md → Recognizer selection; M0 saw these from Google's service
     * offline and from the on-device recognizer for Hungarian).
     */
    fun isUnavailable(errorName: String): Boolean = errorName in setOf(
        "ERROR_LANGUAGE_NOT_SUPPORTED", "ERROR_LANGUAGE_UNAVAILABLE", "ERROR_NETWORK", "ERROR_NETWORK_TIMEOUT",
        "ERROR_SERVER", "ERROR_SERVER_DISCONNECTED", "ERROR_TOO_MANY_REQUESTS", "ERROR_INSUFFICIENT_PERMISSIONS",
        "ERROR_CLIENT", "ERROR_RECOGNIZER_BUSY", "ERROR_AUDIO",
    )
}

object TranscriptText {
    const val LATER_MARK = "(transcribed later)"

    /** SPEC.md → Deferred transcription: the result is appended to the note, marked for editing. */
    fun appendLater(noteText: String, transcript: String): String {
        val t = transcript.trim()
        if (t.isEmpty()) return noteText
        return app.margent.core.note.NoteText.appendDictation(noteText, "$t $LATER_MARK")
    }
}
