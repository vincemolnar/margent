package app.margent.voicespike.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.margent.voicespike.pure.ClipStats
import app.margent.voicespike.pure.Event
import app.margent.voicespike.pure.EventKind
import app.margent.voicespike.pure.RunConfig
import app.margent.voicespike.pure.SessionStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the UI shows while a hold is in progress. */
data class LiveState(
    val phase: Phase = Phase.IDLE,
    val committed: String = "",
    val partial: String = "",
    val readyMs: Long? = null,
    val partials: Int = 0,
    val segments: Int = 0,
    val restarts: Int = 0,
    val pipeAcceptedBytes: Long = 0,
    val pipeFirstDrainMs: Long? = null,
    val lastEvent: String = "",
) {
    enum class Phase { IDLE, LISTENING, FINISHING }
}

class RunResult(
    val config: RunConfig,
    val events: List<Event>,
    val sessions: List<SessionStats>,
    val pipeCapacityBytes: Int?,
    val pipeCapacityMeasured: Boolean,
    val text: String,
    val clip: ClipStats?,
    val clipFile: File?,
    val captureError: String?,
)

/**
 * One hold: press → [start], release → [release]. Implements SPEC.md → Speech recognition →
 * Capture pipeline: own the mic, tee to .m4a and to EXTRA_AUDIO_SOURCE, segmented session,
 * restart while held if the recognizer ends early, wait up to 2 s for the final result.
 *
 * All methods on the main thread.
 */
class DictationSession(
    private val context: Context,
    private val option: RecognizerOption,
    private val config: RunConfig,
    private val clipDir: File,
    private val scope: CoroutineScope,
    private val onLive: (LiveState) -> Unit,
    private val onDone: (RunResult) -> Unit,
) {
    private val pressAt = SystemClock.elapsedRealtime()
    private val events = mutableListOf<Event>()
    private val committed = StringBuilder()
    private var partial = ""
    private var live = LiveState(phase = LiveState.Phase.LISTENING)

    private var capture: AudioCapture? = null
    private var clipFile: File? = null
    private var recognizer: SpeechRecognizer? = null
    private var readEnd: ParcelFileDescriptor? = null
    private var currentTarget: AudioCapture.Target? = null
    private var sessionStart = 0L
    private var sessionReady: Long? = null
    private val sessions = mutableListOf<SessionStats>()
    private var pipeCapacity: Int? = null
    private var pipeCapacityMeasured = false

    private var held = true
    private var finished = false
    private var timeoutJob: Job? = null
    private var pollJob: Job? = null

    private fun now() = SystemClock.elapsedRealtime() - pressAt

    private fun event(kind: EventKind, text: String = "") {
        events += Event(now(), kind, text)
        live = live.copy(lastEvent = "+${now()} ms ${kind.name.lowercase()}${if (text.isNotEmpty()) " $text" else ""}")
        push()
    }

    private fun push() {
        val t = currentTarget
        onLive(
            live.copy(
                committed = committed.toString(),
                partial = partial,
                pipeAcceptedBytes = sessions.sumOf { it.acceptedBytes } + (t?.queue?.acceptedBytes ?: 0),
                pipeFirstDrainMs = sessions.firstOrNull()?.firstDrainAtMs ?: t?.queue?.firstDrainAtMs,
            ),
        )
    }

    fun start() {
        if (config.injectAudio) {
            val file = File(clipDir, "clip-${System.currentTimeMillis()}.m4a")
            clipFile = file
            try {
                capture = AudioCapture(file, pressAt).also { it.start() }
            } catch (t: Throwable) {
                event(EventKind.ERROR, "capture start failed: ${t.message}")
                capture = null
            }
        }
        startRecognizerSession()
        pollJob = scope.launch {
            while (!finished) {
                push()
                delay(100)
            }
        }
    }

    private fun startRecognizerSession() {
        sessionStart = now()
        sessionReady = null
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, config.language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (config.preferOffline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        val cap = capture
        if (cap != null) {
            val (read, write) = ParcelFileDescriptor.createPipe()
            val sink = PipeSink(write)
            pipeCapacity = sink.capacityBytes
            pipeCapacityMeasured = sink.capacityMeasured
            val target = cap.newTarget(sink)
            currentTarget = target
            cap.swapTarget(target)?.sink?.close()
            readEnd = read
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioCapture.SAMPLE_RATE)
            if (config.segmented) {
                intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            }
        }
        try {
            val r = option.create(context)
            recognizer = r
            r.setRecognitionListener(listener)
            r.startListening(intent)
        } catch (t: Throwable) {
            event(EventKind.ERROR, "start failed: ${t.javaClass.simpleName}: ${t.message}")
            endRecognizerSession(restartAllowed = false)
        }
    }

    /** Called when the recognizer has ended its session (results, end of segments, or error). */
    private fun endRecognizerSession(restartAllowed: Boolean) {
        recognizer?.destroy()
        recognizer = null
        val target = currentTarget
        sessions += SessionStats(
            startedAtMs = sessionStart,
            readyAtMs = sessionReady,
            firstDrainAtMs = target?.queue?.firstDrainAtMs,
            acceptedBytes = target?.queue?.acceptedBytes ?: 0,
            droppedBytes = target?.queue?.droppedBytes ?: 0,
            readerClosed = target?.queue?.readerClosed ?: false,
        )
        if (held && restartAllowed && sessions.size < MAX_SESSIONS) {
            // The write end of the old pipe is closed by the swap; close the read end here.
            runCatching { readEnd?.close() }
            readEnd = null
            event(EventKind.RESTART)
            live = live.copy(restarts = live.restarts + 1)
            startRecognizerSession()
            return
        }
        currentTarget = null
        if (!held) finish() else stopCaptureAndWaitForRelease()
    }

    /** The recognizer gave up while the finger is still down: keep recording, stop recognising. */
    private fun stopCaptureAndWaitForRelease() {
        event(EventKind.NOTE, "recognizer stopped while held; not restarting")
    }

    fun release() {
        if (!held || finished) return
        held = false
        event(EventKind.RELEASE)
        live = live.copy(phase = LiveState.Phase.FINISHING)
        push()
        val cap = capture
        scope.launch {
            // Closing the pipe's write end is the end of audio (SPEC step 5).
            if (cap != null) withContext(Dispatchers.IO) { cap.stop() }
            recognizer?.stopListening()
            if (recognizer == null) finish()
        }
        timeoutJob = scope.launch {
            delay(FINAL_WAIT_MS)
            if (!finished) {
                event(EventKind.FINAL_TIMEOUT)
                if (recognizer != null) {
                    recognizer?.cancel()
                    endRecognizerSession(restartAllowed = false)
                } else {
                    finish()
                }
            }
        }
    }

    /** App went to background or the screen is leaving: treat as release. */
    fun abort() = release()

    private fun finish() {
        if (finished) return
        finished = true
        timeoutJob?.cancel()
        pollJob?.cancel()
        recognizer?.destroy()
        recognizer = null
        runCatching { readEnd?.close() }
        val cap = capture
        val file = clipFile
        scope.launch {
            if (cap != null) withContext(Dispatchers.IO) { cap.stop() } // idempotent
            val clip = if (cap != null && file != null && file.exists()) {
                ClipStats(file.name, cap.clipDurationMs, file.length())
            } else {
                null
            }
            live = live.copy(phase = LiveState.Phase.IDLE)
            push()
            onDone(
                RunResult(
                    config = config,
                    events = events.toList(),
                    sessions = sessions.toList(),
                    pipeCapacityBytes = pipeCapacity,
                    pipeCapacityMeasured = pipeCapacityMeasured,
                    text = (committed.toString() + (if (partial.isNotBlank()) " [unfinalised: $partial]" else "")).trim(),
                    clip = clip,
                    clipFile = file?.takeIf { it.exists() },
                    captureError = cap?.error?.let { "${it.javaClass.simpleName}: ${it.message}" },
                ),
            )
        }
    }

    private fun appendCommitted(text: String) {
        if (text.isBlank()) return
        if (committed.isNotEmpty()) committed.append(' ')
        committed.append(text.trim())
    }

    private fun Bundle?.firstResult(): String =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (sessionReady == null) sessionReady = now()
            if (live.readyMs == null) live = live.copy(readyMs = now())
            event(EventKind.READY)
        }

        override fun onBeginningOfSpeech() = event(EventKind.BEGIN_SPEECH)
        override fun onEndOfSpeech() = event(EventKind.END_SPEECH)
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = event(EventKind.NOTE, "onEvent $eventType")

        override fun onPartialResults(partialResults: Bundle?) {
            partial = partialResults.firstResult()
            live = live.copy(partials = live.partials + 1)
            event(EventKind.PARTIAL, partial)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            val text = segmentResults.firstResult()
            appendCommitted(text)
            partial = ""
            live = live.copy(segments = live.segments + 1)
            event(EventKind.SEGMENT, text)
        }

        override fun onEndOfSegmentedSession() {
            event(EventKind.END_SEGMENTED)
            endRecognizerSession(restartAllowed = true)
        }

        override fun onResults(results: Bundle?) {
            val text = results.firstResult()
            appendCommitted(text)
            partial = ""
            event(EventKind.RESULTS, text)
            endRecognizerSession(restartAllowed = true)
        }

        override fun onError(error: Int) {
            event(EventKind.ERROR, ErrorNames.of(error))
            // A session that dies at once would restart in a tight loop; only restart after
            // the recognizer has been up for a while, or on the "heard nothing" errors.
            val benign = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            val lived = now() - sessionStart > 1_000
            endRecognizerSession(restartAllowed = benign || lived)
        }

        override fun onLanguageDetection(results: Bundle) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                event(EventKind.LANGUAGE_DETECTED, results.getString(SpeechRecognizer.DETECTED_LANGUAGE).orEmpty())
            }
        }
    }

    private companion object {
        const val FINAL_WAIT_MS = 2_000L
        const val MAX_SESSIONS = 30
    }
}
