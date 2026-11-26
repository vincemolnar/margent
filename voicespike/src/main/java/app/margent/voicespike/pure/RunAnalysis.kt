package app.margent.voicespike.pure

data class RunConfig(
    val service: String,
    val language: String,
    val injectAudio: Boolean,
    val segmented: Boolean,
    val preferOffline: Boolean,
    val airplaneMode: Boolean?,
)

enum class EventKind {
    READY, BEGIN_SPEECH, END_SPEECH, PARTIAL, SEGMENT, RESULTS, END_SEGMENTED,
    ERROR, RELEASE, RESTART, FINAL_TIMEOUT, LANGUAGE_DETECTED, NOTE,
}

/** [atMs] is milliseconds since the press. */
data class Event(val atMs: Long, val kind: EventKind, val text: String = "")

/** One recognizer session; a hold has several when the recognizer ends while still held. */
data class SessionStats(
    val startedAtMs: Long,
    val readyAtMs: Long?,
    val firstDrainAtMs: Long?,
    val acceptedBytes: Long,
    val droppedBytes: Long,
    val readerClosed: Boolean,
)

data class ClipStats(val fileName: String, val durationMs: Long, val sizeBytes: Long)

/**
 * SPEC.md → Speech recognition → Degradation ladder. L1: recognizer consumes injected audio;
 * L2: it ignores EXTRA_AUDIO_SOURCE (pipe not read within 1 s of onReadyForSpeech).
 * BASELINE: injection was switched off for this run. NONE: no usable session (never ready, or
 * refused with an error before the L2 window closed).
 * INCONCLUSIVE: the session ended before the 1 s window closed.
 */
enum class Level { L1, L2, BASELINE, NONE, INCONCLUSIVE }

data class RunSummary(
    val config: RunConfig,
    val level: Level,
    val levelReason: String,
    val readyMs: Long?,
    val beginSpeechMs: Long?,
    val firstPartialMs: Long?,
    val partialCount: Int,
    val partialGapMedianMs: Long?,
    val partialGapP90Ms: Long?,
    val segmentCount: Int,
    val resultsCount: Int,
    val endOfSegmentedSession: Boolean,
    val restarts: Int,
    val heldMs: Long?,
    val releaseToFinalMs: Long?,
    val finalTimedOut: Boolean,
    val errors: List<String>,
    val text: String,
)

object RunAnalysis {
    const val L2_WINDOW_MS = 1000L

    /** Bytes per millisecond of 16 kHz mono 16-bit PCM. */
    private const val PCM_BYTES_PER_MS = 32

    fun capacityMs(capacityBytes: Int): Long = capacityBytes.toLong() / PCM_BYTES_PER_MS

    fun summarize(
        config: RunConfig,
        events: List<Event>,
        sessions: List<SessionStats>,
        pipeCapacityBytes: Int?,
        text: String,
    ): RunSummary {
        fun first(kind: EventKind) = events.firstOrNull { it.kind == kind }?.atMs
        val partials = events.filter { it.kind == EventKind.PARTIAL }.map { it.atMs }
        val gaps = partials.zipWithNext { a, b -> b - a }.sorted()
        val release = first(EventKind.RELEASE)
        val finalEvent = events.lastOrNull {
            it.kind == EventKind.RESULTS || it.kind == EventKind.END_SEGMENTED || it.kind == EventKind.ERROR
        }
        val releaseToFinal = if (release != null && finalEvent != null && finalEvent.atMs >= release) {
            finalEvent.atMs - release
        } else {
            null
        }
        val errors = events.filter { it.kind == EventKind.ERROR }.map { "${it.text} at +${it.atMs} ms" }
        val gotText = text.isNotBlank()
        // The first session ends at its first terminal event, not at the release.
        val firstEnd = events.firstOrNull {
            it.kind == EventKind.ERROR || it.kind == EventKind.RESULTS || it.kind == EventKind.END_SEGMENTED
        }
        val firstEndMs = firstEnd?.atMs ?: events.maxOfOrNull { it.atMs } ?: 0L
        val firstEndError = firstEnd?.takeIf { it.kind == EventKind.ERROR }?.text
        val (level, reason) = classify(
            config.injectAudio, gotText, sessions.firstOrNull(), pipeCapacityBytes, firstEndMs, firstEndError,
        )

        return RunSummary(
            config = config,
            level = level,
            levelReason = reason,
            readyMs = first(EventKind.READY),
            beginSpeechMs = first(EventKind.BEGIN_SPEECH),
            firstPartialMs = partials.firstOrNull(),
            partialCount = partials.size,
            partialGapMedianMs = percentile(gaps, 50),
            partialGapP90Ms = percentile(gaps, 90),
            segmentCount = events.count { it.kind == EventKind.SEGMENT },
            resultsCount = events.count { it.kind == EventKind.RESULTS },
            endOfSegmentedSession = events.any { it.kind == EventKind.END_SEGMENTED },
            restarts = events.count { it.kind == EventKind.RESTART },
            heldMs = release,
            releaseToFinalMs = releaseToFinal,
            finalTimedOut = events.any { it.kind == EventKind.FINAL_TIMEOUT },
            errors = errors,
            text = text,
        )
    }

    fun classify(
        injectAudio: Boolean,
        gotText: Boolean,
        firstSession: SessionStats?,
        pipeCapacityBytes: Int?,
        firstSessionEndMs: Long,
        firstSessionError: String? = null,
    ): Pair<Level, String> {
        val textNote = if (gotText) "text received" else "NO TEXT"
        if (!injectAudio) {
            return Level.BASELINE to "injection off, recognizer owns the mic; $textNote"
        }
        val session = firstSession ?: return Level.NONE to "no recognizer session started"
        val ready = session.readyAtMs
        val drain = session.firstDrainAtMs
        if (drain != null) {
            val afterReady = if (ready != null) ", ${drain - ready} ms after ready" else ", before any onReadyForSpeech"
            return Level.L1 to "injected audio consumed: pipe read by +$drain ms$afterReady; $textNote"
        }
        if (ready == null) {
            return Level.NONE to "pipe never read and onReadyForSpeech never came; $textNote"
        }
        // The pipe can only be seen as read once more than its capacity was accepted, so the
        // window is widened by the time the capacity represents.
        val window = L2_WINDOW_MS + (pipeCapacityBytes?.let { capacityMs(it) } ?: 0L)
        if (firstSessionEndMs - ready < window) {
            if (firstSessionError != null) {
                return Level.NONE to "recognizer refused: $firstSessionError ${firstSessionEndMs - ready} ms after ready, " +
                    "so injection was not tested; $textNote"
            }
            return Level.INCONCLUSIVE to "session ended ${firstSessionEndMs - ready} ms after ready, before the $window ms window; $textNote"
        }
        val mic = if (gotText) " (text came from the recognizer's own mic)" else ""
        return Level.L2 to "pipe not read within $window ms of ready$mic; $textNote"
    }

    /** Nearest-rank percentile of an ascending list. */
    fun percentile(sorted: List<Long>, p: Int): Long? {
        if (sorted.isEmpty()) return null
        val rank = Math.ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private fun ms(v: Long?) = if (v == null) "—" else "+$v ms"
    private fun onOff(b: Boolean) = if (b) "on" else "off"

    private fun kb(bytes: Long) = if (bytes < 1024) "$bytes B" else "${bytes / 1024} KB"

    private fun seconds(ms: Long) = String.format(java.util.Locale.ROOT, "%.1f s", ms / 1000.0)

    fun format(
        runNumber: Int,
        timestamp: String,
        s: RunSummary,
        sessions: List<SessionStats>,
        pipeCapacityBytes: Int?,
        pipeCapacityMeasured: Boolean,
        clip: ClipStats?,
    ): String = buildString {
        val c = s.config
        appendLine("── Run $runNumber · $timestamp ──")
        appendLine("service: ${c.service} · lang: ${c.language}")
        val airplane = when (c.airplaneMode) { null -> "unknown"; true -> "on"; false -> "off" }
        appendLine(
            "inject: ${onOff(c.injectAudio)} · segmented: ${onOff(c.segmented)} · " +
                "preferOffline: ${onOff(c.preferOffline)} · airplane: $airplane",
        )
        appendLine("level: ${s.level} — ${s.levelReason}")
        val speechToPartial = if (s.firstPartialMs != null && s.beginSpeechMs != null) {
            " (${s.firstPartialMs - s.beginSpeechMs} ms after speech)"
        } else {
            ""
        }
        appendLine(
            "timing: ready ${ms(s.readyMs)} · speech ${ms(s.beginSpeechMs)} · " +
                "first partial ${ms(s.firstPartialMs)}$speechToPartial",
        )
        appendLine(
            "partials: ${s.partialCount} · gap median ${s.partialGapMedianMs ?: "—"} ms · " +
                "p90 ${s.partialGapP90Ms ?: "—"} ms",
        )
        val held = s.heldMs?.let { seconds(it) } ?: "—"
        val final = when {
            s.finalTimedOut -> "timed out (2 s)"
            s.releaseToFinalMs != null -> "${s.releaseToFinalMs} ms"
            else -> "—"
        }
        appendLine(
            "session: segments ${s.segmentCount} · end-of-segmented-session ${if (s.endOfSegmentedSession) "yes" else "no"} · " +
                "onResults ${s.resultsCount} · restarts ${s.restarts} · held $held · release→final $final",
        )
        if (c.injectAudio) {
            val cap = pipeCapacityBytes?.let {
                "$it B (${capacityMs(it)} ms${if (pipeCapacityMeasured) "" else ", assumed"})"
            } ?: "unknown"
            val accepted = sessions.sumOf { it.acceptedBytes }
            val dropped = sessions.sumOf { it.droppedBytes }
            val closed = sessions.count { it.readerClosed }
            appendLine(
                "pipe: capacity $cap · accepted ${kb(accepted)} · dropped ${kb(dropped)}" +
                    (if (closed > 0) " · reader closed early in $closed session(s)" else ""),
            )
            if (sessions.size > 1) {
                sessions.forEachIndexed { i, st ->
                    appendLine(
                        "  session ${i + 1}: start ${ms(st.startedAtMs)} · ready ${ms(st.readyAtMs)} · " +
                            "pipe read ${ms(st.firstDrainAtMs)} · accepted ${kb(st.acceptedBytes)}",
                    )
                }
            }
        }
        if (clip != null) {
            appendLine("clip: ${clip.fileName} · ${seconds(clip.durationMs)} · ${kb(clip.sizeBytes)}")
        }
        appendLine("errors: ${if (s.errors.isEmpty()) "none" else s.errors.joinToString("; ")}")
        appendLine("text: \"${s.text}\"")
    }
}
