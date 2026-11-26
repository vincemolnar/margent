package app.margent.core.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceLevelTest {
    @Test
    fun drainedPipeIsL1Immediately() {
        assertEquals(VoiceLevel.L1, VoiceLevels.decide(readyAtMs = 300, firstDrainAtMs = 420, nowMs = 430, pipeCapacityBytes = 4096))
        assertEquals(VoiceLevel.L1, VoiceLevels.decide(readyAtMs = null, firstDrainAtMs = 50, nowMs = 60, pipeCapacityBytes = 4096))
    }

    @Test
    fun unreadPipeBecomesL2AfterTheWidenedWindow() {
        // 4096 B = 128 ms of PCM, so the window is 1128 ms after ready.
        assertNull(VoiceLevels.decide(300, null, 300 + 1_128, 4096))
        assertEquals(VoiceLevel.L2, VoiceLevels.decide(300, null, 300 + 1_129, 4096))
        assertNull(VoiceLevels.decide(null, null, 5_000, 4096), "never ready: undecided (errors decide instead)")
    }

    @Test
    fun unavailableErrors() {
        assertTrue(VoiceLevels.isUnavailable("ERROR_LANGUAGE_NOT_SUPPORTED"))
        assertTrue(VoiceLevels.isUnavailable("ERROR_NETWORK"))
        assertFalse(VoiceLevels.isUnavailable("ERROR_NO_MATCH"))
        assertFalse(VoiceLevels.isUnavailable("ERROR_SPEECH_TIMEOUT"))
    }

    @Test
    fun laterTranscriptIsMarked() {
        assertEquals("Fix this.\nmondat (transcribed later)", TranscriptText.appendLater("Fix this.", " mondat "))
        assertEquals("(nothing) ", TranscriptText.appendLater("(nothing) ", "  "))
    }
}
