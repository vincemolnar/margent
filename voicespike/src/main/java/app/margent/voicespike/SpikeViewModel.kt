package app.margent.voicespike

import android.app.Application
import android.media.MediaPlayer
import android.os.Build
import android.provider.Settings
import android.speech.SpeechRecognizer
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.margent.voicespike.pure.RunAnalysis
import app.margent.voicespike.pure.RunConfig
import app.margent.voicespike.voice.DictationSession
import app.margent.voicespike.voice.LiveState
import app.margent.voicespike.voice.RecognizerOption
import app.margent.voicespike.voice.RunResult
import app.margent.voicespike.voice.SupportProbe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SpikeSettings(
    val optionIndex: Int = 0,
    val language: String = "hu-HU",
    val injectAudio: Boolean = true,
    val segmented: Boolean = true,
    val preferOffline: Boolean = false,
)

class SpikeViewModel(app: Application) : AndroidViewModel(app) {
    private val context get() = getApplication<Application>()
    private val reportFile = File(app.filesDir, "spike-report.txt")
    private val clipDir = File(app.filesDir, "clips").apply { mkdirs() }

    val options: List<RecognizerOption> = RecognizerOption.all(app)

    private val _settings = MutableStateFlow(SpikeSettings())
    val settings: StateFlow<SpikeSettings> = _settings.asStateFlow()

    private val _live = MutableStateFlow(LiveState())
    val live: StateFlow<LiveState> = _live.asStateFlow()

    private val _report = MutableStateFlow(if (reportFile.exists()) reportFile.readText() else "")
    val report: StateFlow<String> = _report.asStateFlow()

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val _handlers = MutableStateFlow("")
    val handlers: StateFlow<String> = _handlers.asStateFlow()

    private val _lastClip = MutableStateFlow<File?>(null)
    val lastClip: StateFlow<File?> = _lastClip.asStateFlow()

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    private var session: DictationSession? = null
    private var downloadRecognizer: SpeechRecognizer? = null
    private var player: MediaPlayer? = null

    fun updateSettings(transform: (SpikeSettings) -> SpikeSettings) = _settings.update(transform)

    private fun timestamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())

    private fun airplaneMode(): Boolean? = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    }.getOrNull()

    private fun append(block: String) {
        val header = if (_report.value.isEmpty()) environmentHeader() + "\n" else ""
        val text = header + block.trimEnd() + "\n\n"
        reportFile.appendText(text)
        _report.update { it + text }
    }

    private fun environmentHeader(): String = buildString {
        appendLine("══ Margent M0 voice spike report ══")
        appendLine("started: ${timestamp()}")
        appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · build ${Build.DISPLAY}")
        append(RecognizerOption.describeEnvironment(context))
    }

    fun appendNote(note: String) = append("── Note · ${timestamp()} ──\n$note")

    fun incoming(description: String) = append("── Incoming intent · ${timestamp()} ──\n$description")

    // ── Dictation ────────────────────────────────────────────────────────────

    fun press() {
        if (session != null) return
        stopPlayback()
        val s = _settings.value
        val option = options[s.optionIndex.coerceIn(options.indices)]
        val config = RunConfig(
            service = option.label,
            language = s.language,
            injectAudio = s.injectAudio,
            segmented = s.segmented && s.injectAudio,
            preferOffline = s.preferOffline,
            airplaneMode = airplaneMode(),
        )
        session = DictationSession(
            context = context,
            option = option,
            config = config,
            clipDir = clipDir,
            scope = viewModelScope,
            onLive = { _live.value = it },
            onDone = ::onRunDone,
        ).also { it.start() }
    }

    fun release() {
        session?.release()
    }

    private fun onRunDone(result: RunResult) {
        session = null
        val summary = RunAnalysis.summarize(result.config, result.events, result.sessions, result.pipeCapacityBytes, result.text)
        val runNumber = Regex("── Run ").findAll(_report.value).count() + 1
        val block = buildString {
            append(
                RunAnalysis.format(
                    runNumber, timestamp(), summary, result.sessions,
                    result.pipeCapacityBytes, result.pipeCapacityMeasured, result.clip,
                ),
            )
            result.captureError?.let { appendLine("capture error: $it") }
            appendLine("events:")
            result.events.forEach { e ->
                appendLine("  +${e.atMs} ${e.kind.name.lowercase()}${if (e.text.isNotEmpty()) " \"${e.text}\"" else ""}")
            }
        }
        append(block)
        result.clipFile?.let { _lastClip.value = it }
    }

    // ── Support and model download ───────────────────────────────────────────

    fun checkSupportAll() {
        if (_busy.value != null) return
        viewModelScope.launch {
            val lines = mutableListOf<String>()
            options.forEachIndexed { i, option ->
                _busy.value = "Checking ${i + 1}/${options.size}: ${option.label}"
                lines += SupportProbe.check(context, option, LANGUAGES)
            }
            _busy.value = null
            append("── Support check · ${timestamp()} · airplane ${airplaneMode()} ──\n" + lines.joinToString("\n"))
        }
    }

    fun downloadModel() {
        downloadRecognizer?.destroy()
        val s = _settings.value
        val option = options[s.optionIndex.coerceIn(options.indices)]
        downloadRecognizer = SupportProbe.triggerDownload(context, option, s.language) { line ->
            append("── Model download · ${timestamp()} · ${option.label} ──\n$line")
        }
    }

    // ── Share probe ──────────────────────────────────────────────────────────

    fun queryHandlers() {
        _handlers.value = app.margent.voicespike.share.ShareProbe.describeHandlers(context)
        append("── Share handlers · ${timestamp()} ──\n${_handlers.value}")
    }

    // ── Playback and report ──────────────────────────────────────────────────

    fun togglePlayback() {
        if (player != null) {
            stopPlayback()
            return
        }
        val clip = _lastClip.value ?: return
        player = MediaPlayer().apply {
            setDataSource(clip.absolutePath)
            setOnCompletionListener { stopPlayback() }
            prepare()
            start()
        }
        _playing.value = true
    }

    private fun stopPlayback() {
        player?.runCatching { stop() }
        player?.release()
        player = null
        _playing.value = false
    }

    fun clearReport() {
        reportFile.delete()
        _report.value = ""
    }

    override fun onCleared() {
        session?.abort()
        downloadRecognizer?.destroy()
        stopPlayback()
    }

    companion object {
        val LANGUAGES = listOf("en-US", "hu-HU")
    }
}
