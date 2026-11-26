package app.margent.voicespike.pure

import app.margent.voicespike.pure.EventKind.BEGIN_SPEECH
import app.margent.voicespike.pure.EventKind.END_SEGMENTED
import app.margent.voicespike.pure.EventKind.ERROR
import app.margent.voicespike.pure.EventKind.PARTIAL
import app.margent.voicespike.pure.EventKind.READY
import app.margent.voicespike.pure.EventKind.RELEASE
import app.margent.voicespike.pure.EventKind.RESTART
import app.margent.voicespike.pure.EventKind.SEGMENT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RunAnalysisTest {
    private val config = RunConfig("Svc", "hu-HU", injectAudio = true, segmented = true, preferOffline = false, airplaneMode = false)

    private fun session(ready: Long?, drain: Long?) = SessionStats(0, ready, drain, 10_000, 0, false)

    @Test
    fun drainedPipeIsL1() {
        val (level, reason) = RunAnalysis.classify(true, true, session(300, 420), 4096, 5_000)
        assertEquals(Level.L1, level)
        assertTrue("120 ms after ready" in reason, reason)
    }

    @Test
    fun undrainedPipeAfterTheWindowIsL2() {
        // 4096 B = 128 ms of 16 kHz mono PCM16, so the window is 1128 ms.
        val (level, reason) = RunAnalysis.classify(true, true, session(300, null), 4096, 300 + 1_128)
        assertEquals(Level.L2, level)
        assertTrue("own mic" in reason, reason)
    }

    @Test
    fun undrainedPipeInsideTheWindowIsInconclusive() {
        val (level, _) = RunAnalysis.classify(true, false, session(300, null), 4096, 300 + 1_127)
        assertEquals(Level.INCONCLUSIVE, level)
    }

    @Test
    fun immediateRefusalIsNoneNotL2() {
        // Seen on the S23 Ultra: ready at +91, ERROR_LANGUAGE_NOT_SUPPORTED at +100, release at +3947.
        val events = listOf(
            Event(91, READY),
            Event(100, ERROR, "ERROR_LANGUAGE_NOT_SUPPORTED"),
            Event(3_947, RELEASE),
        )
        val s = RunAnalysis.summarize(config, events, listOf(session(91, null)), 4096, "")
        assertEquals(Level.NONE, s.level)
        assertTrue("refused: ERROR_LANGUAGE_NOT_SUPPORTED" in s.levelReason, s.levelReason)
    }

    @Test
    fun noReadyAndNoDrainIsNone() {
        assertEquals(Level.NONE, RunAnalysis.classify(true, false, session(null, null), 4096, 2_000).first)
        assertEquals(Level.NONE, RunAnalysis.classify(true, false, null, 4096, 2_000).first)
    }

    @Test
    fun injectionOffIsBaseline() {
        assertEquals(Level.BASELINE, RunAnalysis.classify(false, true, null, null, 2_000).first)
    }

    @Test
    fun percentileUsesNearestRank() {
        val v = listOf(10L, 20L, 30L, 40L)
        assertEquals(20, RunAnalysis.percentile(v, 50))
        assertEquals(40, RunAnalysis.percentile(v, 90))
        assertEquals(10, RunAnalysis.percentile(listOf(10L), 90))
        assertEquals(null, RunAnalysis.percentile(emptyList(), 50))
    }

    @Test
    fun summarizeComputesLatencies() {
        val events = listOf(
            Event(310, READY),
            Event(900, BEGIN_SPEECH),
            Event(1_180, PARTIAL, "ez"),
            Event(1_400, PARTIAL, "ez a"),
            Event(1_800, PARTIAL, "ez a mondat"),
            Event(3_000, SEGMENT, "ez a mondat"),
            Event(4_000, ERROR, "ERROR_NO_MATCH"),
            Event(4_010, RESTART),
            Event(9_000, RELEASE),
            Event(9_640, END_SEGMENTED),
        )
        val s = RunAnalysis.summarize(config, events, listOf(session(310, 400)), 4096, "ez a mondat")
        assertEquals(310, s.readyMs)
        assertEquals(1_180, s.firstPartialMs)
        assertEquals(3, s.partialCount)
        assertEquals(220, s.partialGapMedianMs)
        assertEquals(1, s.segmentCount)
        assertEquals(1, s.restarts)
        assertEquals(9_000, s.heldMs)
        assertEquals(640, s.releaseToFinalMs)
        assertTrue(s.endOfSegmentedSession)
        assertEquals(Level.L1, s.level)

        val text = RunAnalysis.format(1, "2026-11-26 22:00:00", s, listOf(session(310, 400)), 4096, true, ClipStats("c.m4a", 7_400, 31_000))
        assertTrue("held 9.0 s" in text, text)
        assertTrue("release→final 640 ms" in text, text)
        assertTrue("clip: c.m4a · 7.4 s · 30 KB" in text, text)
        assertTrue("(280 ms after speech)" in text, text)
    }
}
