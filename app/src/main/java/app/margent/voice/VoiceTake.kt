package app.margent.voice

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
import android.util.Log
import app.margent.core.voice.VoiceLevel
import app.margent.core.voice.VoiceLevels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The outcome of one hold. [clip] is null when no audio was kept (L2, or audio switched off). */
class TakeResult(
    val clip: File?,
    val durationMs: Long,
    val transcript: String,
    val level: VoiceLevel,
    /** No transcript yet because no recognizer could run (L3): deferred transcription will fill it in. */
    val pending: Boolean,
    /** A recognizer heard the take but returned no text (silence, or nothing it could match). */
    val failed: Boolean = false,
)

/**
 * One voice take (SPEC.md → Speech recognition → Capture pipeline). The app owns the mic and
 * tees it to an .m4a and to the recognizer via EXTRA_AUDIO_SOURCE in a segmented session.
 * - L2: the pipe is not read within 1 s of onReadyForSpeech → the mic is handed to the
 *   recognizer (no clip) and the level is remembered for next time.
 * - L3: no recognizer for this language now (offline, not supported, online disallowed) →
 *   recording continues and the transcript is left pending.
 * - Without segmented-session support, a session that ends while held is restarted after a
 *   short delay (M0: an immediate re-create failed with ERROR_SERVER_DISCONNECTED).
 *
 * Main thread only.
 */
class VoiceTake(
    private val context: Context,
    private val choice: RecognizerChoice,
    /** The note's language, a BCP 47 tag ("de-DE"; older notes: "en", "hu"). */
    private val language: String,
    private val onlineAllowed: Boolean,
    private val keepAudio: Boolean,
    private val knownLevel: VoiceLevel?,
    private val languageSwitch: Boolean,
    /** With [languageSwitch]: the languages the recognizer may switch between (note's first). */
    private val switchLanguages: List<String>,
    private val clipFile: File,
    private val scope: CoroutineScope,
    private val onPartial: (String) -> Unit,
    private val onSegment: (String) -> Unit,
    private val onLevel: (VoiceLevel) -> Unit,
    private val onDone: (TakeResult) -> Unit,
) {
    private val pressAt = SystemClock.elapsedRealtime()
    private fun now() = SystemClock.elapsedRealtime() - pressAt

    private var capture: AudioCapture? = null
    private var recognizer: SpeechRecognizer? = null
    private var readEnd: ParcelFileDescriptor? = null
    private var target: AudioCapture.Target? = null
    private var injecting = false
    private var readyAt: Long? = null
    private var sessionStart = 0L
    private var sessions = 0
    private var level: VoiceLevel? = null
    private val committed = StringBuilder()
    private var partial = ""
    private var held = true
    private var finished = false
    private var pollJob: Job? = null
    private var timeoutJob: Job? = null
    private var clipKept = true

    val isFinished: Boolean get() = finished

    fun start() {
        clipFile.parentFile?.mkdirs()
        val r = createRecognizer()
        if (r == null) {
            // No usable recognizer at all: record only, transcript pending.
            setLevel(VoiceLevel.L3)
            startCapture()
            return
        }
        recognizer = r
        if (knownLevel == VoiceLevel.L2) {
            setLevel(VoiceLevel.L2)
            clipKept = false
            startSession(inject = false)
        } else {
            startCapture()
            startSession(inject = capture != null)
        }
        pollJob = scope.launch {
            while (!finished) {
                delay(100)
                checkLevel()
            }
        }
    }

    private fun createRecognizer(): SpeechRecognizer? = try {
        when {
            onlineAllowed -> choice.create(context)
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else -> null
        }
    } catch (t: Throwable) {
        Log.w(TAG, "cannot create recognizer", t)
        null
    }

    private fun setLevel(l: VoiceLevel) {
        if (level == l) return
        level = l
        onLevel(l)
    }

    private fun startCapture() {
        if (capture != null) return
        try {
            capture = AudioCapture(clipFile, pressAt).also { it.start() }
        } catch (t: Throwable) {
            Log.w(TAG, "capture failed", t)
            capture = null
        }
    }

    private fun checkLevel() {
        if (level != null || !injecting) return
        val t = target ?: return
        when (VoiceLevels.decide(readyAt, t.queue.firstDrainAtMs, now(), t.queue.pipeCapacityBytes)) {
            VoiceLevel.L1 -> setLevel(VoiceLevel.L1)
            VoiceLevel.L2 -> switchToL2()
            else -> Unit
        }
    }

    /** The recognizer ignores injected audio: give it the mic; this take has no clip. */
    private fun switchToL2() {
        setLevel(VoiceLevel.L2)
        clipKept = false
        val cap = capture
        capture = null
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        scope.launch {
            if (cap != null) withContext(Dispatchers.IO) { cap.stop(flushMs = 0) }
            clipFile.delete()
            if (!held) {
                finish()
                return@launch
            }
            recognizer = createRecognizer()
            if (recognizer == null) {
                setLevel(VoiceLevel.L3)
                clipKept = true
                startCapture()
            } else {
                startSession(inject = false)
            }
        }
    }

    private fun startSession(inject: Boolean) {
        val r = recognizer ?: return
        sessions++
        sessionStart = now()
        readyAt = null
        injecting = inject
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognizerLanguage(language))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (!onlineAllowed) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            if (languageSwitch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                putStringArrayListExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES,
                    ArrayList((listOf(language) + switchLanguages).map(::recognizerLanguage).distinct()),
                )
            }
        }
        val cap = capture
        if (inject && cap != null) {
            val (read, write) = ParcelFileDescriptor.createPipe()
            val t = cap.newTarget(PipeSink(write))
            target = t
            cap.swapTarget(t)?.sink?.close()
            readEnd = read
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioCapture.SAMPLE_RATE)
            intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        try {
            r.setRecognitionListener(listener)
            r.startListening(intent)
        } catch (t: Throwable) {
            Log.w(TAG, "startListening failed", t)
            toL3()
        }
    }

    /** The recognizer cannot do this language now: keep recording, transcript pending. */
    private fun toL3() {
        setLevel(VoiceLevel.L3)
        recognizer?.destroy()
        recognizer = null
        injecting = false
        cap()?.swapTarget(null)?.sink?.close()
        runCatching { readEnd?.close() }
        readEnd = null
        clipKept = true
        if (capture == null && held) startCapture()
        if (!held) finish()
    }

    private fun cap() = capture

    private fun endSession(restartAllowed: Boolean) {
        recognizer?.destroy()
        recognizer = null
        runCatching { readEnd?.close() }
        readEnd = null
        if (held && restartAllowed && sessions < MAX_SESSIONS) {
            scope.launch {
                delay(RESTART_DELAY_MS)
                if (!held || finished) return@launch
                recognizer = createRecognizer()
                if (recognizer == null) toL3() else startSession(inject = capture != null && level != VoiceLevel.L2)
            }
            return
        }
        if (!held) finish()
    }

    /** Finger up: end of audio, then wait up to 2 s for the final result (SPEC.md step 5). */
    fun release() {
        if (!held || finished) return
        held = false
        val c = capture
        scope.launch {
            if (c != null) withContext(Dispatchers.IO) { c.stop() } // closes the pipe = end of audio
            val r = recognizer
            if (r == null) finish() else r.stopListening()
        }
        timeoutJob = scope.launch {
            delay(FINAL_WAIT_MS)
            if (!finished) finish()
        }
    }

    private fun finish() {
        if (finished) return
        finished = true
        pollJob?.cancel()
        timeoutJob?.cancel()
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        runCatching { readEnd?.close() }
        // A partial that never became final (2 s timeout) is still what the user saw: keep it.
        if (partial.isNotBlank()) commit(partial)
        val c = capture
        scope.launch {
            if (c != null) withContext(Dispatchers.IO) { c.stop() }
            val text = committed.toString().trim()
            val hasAudio = c != null && clipKept && clipFile.exists() && clipFile.length() > 0
            val finalLevel = level ?: if (text.isNotBlank()) VoiceLevel.L1 else VoiceLevel.L3
            val pending = text.isBlank() && hasAudio && finalLevel == VoiceLevel.L3
            val failed = text.isBlank() && hasAudio && !pending
            val keep = hasAudio && (keepAudio || pending || failed)
            if (!keep) clipFile.delete()
            onDone(
                TakeResult(
                    clip = if (keep) clipFile else null,
                    durationMs = c?.clipDurationMs ?: 0,
                    transcript = text,
                    level = finalLevel,
                    pending = pending,
                    failed = failed,
                ),
            )
        }
    }

    private fun Bundle?.first(): String = this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private fun commit(text: String) {
        if (text.isBlank()) return
        if (committed.isNotEmpty()) committed.append(' ')
        committed.append(text.trim())
        partial = ""
        onSegment(text.trim())
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (readyAt == null) readyAt = now()
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            partial = partialResults.first()
            onPartial(partial)
        }

        override fun onSegmentResults(segmentResults: Bundle) = commit(segmentResults.first())

        override fun onEndOfSegmentedSession() = endSession(restartAllowed = true)

        override fun onResults(results: Bundle?) {
            commit(results.first())
            endSession(restartAllowed = true)
        }

        override fun onError(error: Int) {
            val name = ErrorNames.of(error)
            Log.i(TAG, "recognizer error $name after ${now() - sessionStart} ms")
            if (committed.isEmpty() && partial.isBlank() && VoiceLevels.isUnavailable(name)) {
                toL3()
                return
            }
            val benign = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            endSession(restartAllowed = benign || now() - sessionStart > 1_000)
        }
    }

    private companion object {
        const val TAG = "VoiceTake"
        const val FINAL_WAIT_MS = 2_000L
        const val RESTART_DELAY_MS = 300L
        const val MAX_SESSIONS = 30
    }
}

object ErrorNames {
    fun of(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "ERROR_TOO_MANY_REQUESTS"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "ERROR_SERVER_DISCONNECTED"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "ERROR_LANGUAGE_NOT_SUPPORTED"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "ERROR_LANGUAGE_UNAVAILABLE"
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "ERROR_CANNOT_CHECK_SUPPORT"
        SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS -> "ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS"
        else -> "error $code"
    }
}
