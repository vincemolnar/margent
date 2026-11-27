package app.margent.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import app.margent.core.voice.VoiceLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A recognition service the user can pick in Settings → Voice (SPEC.md → Samsung specifics). */
data class RecognizerChoice(val key: String, val label: String, val component: ComponentName?) {
    fun create(context: Context): SpeechRecognizer =
        if (component == null) SpeechRecognizer.createSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context, component)

    companion object {
        const val DEFAULT = "default"
        val SystemDefault = RecognizerChoice(DEFAULT, "System default", null)

        fun installed(context: Context): List<RecognizerChoice> {
            val pm = context.packageManager
            val services = pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), PackageManager.ResolveInfoFlags.of(0))
                .map { ri ->
                    val c = ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name)
                    RecognizerChoice(c.flattenToString(), ri.loadLabel(pm).toString(), c)
                }
            return listOf(SystemDefault) + services
        }
    }
}

/** Voice settings and the level detected per service and language (SPEC.md → Degradation ladder). */
class VoiceSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE)

    data class State(
        val serviceKey: String = RecognizerChoice.DEFAULT,
        /** Keep the audio clip of every take (SPEC.md: default on). */
        val keepAudio: Boolean = true,
        /** API 34+: EXTRA_ENABLE_LANGUAGE_SWITCH between the note's and the document's language (experimental). */
        val languageSwitch: Boolean = false,
        val levels: Map<String, VoiceLevel> = emptyMap(),
    )

    private val _state = MutableStateFlow(read())
    val state: StateFlow<State> = _state.asStateFlow()

    private fun read() = State(
        serviceKey = prefs.getString("service", RecognizerChoice.DEFAULT) ?: RecognizerChoice.DEFAULT,
        keepAudio = prefs.getBoolean("keepAudio", true),
        languageSwitch = prefs.getBoolean("languageSwitch", false),
        levels = prefs.all.filterKeys { it.startsWith("level:") }
            .mapNotNull { (k, v) -> (v as? String)?.let { runCatching { k.removePrefix("level:") to VoiceLevel.valueOf(it) }.getOrNull() } }
            .toMap(),
    )

    fun update(transform: (State) -> State) {
        val s = transform(_state.value)
        prefs.edit().putString("service", s.serviceKey).putBoolean("keepAudio", s.keepAudio).putBoolean("languageSwitch", s.languageSwitch).apply()
        _state.value = read()
    }

    fun choice(): RecognizerChoice =
        RecognizerChoice.installed(context).firstOrNull { it.key == _state.value.serviceKey } ?: RecognizerChoice.SystemDefault

    private fun levelKey(service: String, language: String) = "level:$service|$language"

    fun level(service: String, language: String): VoiceLevel? = _state.value.levels["$service|$language"]

    fun recordLevel(service: String, language: String, level: VoiceLevel) {
        prefs.edit().putString(levelKey(service, language), level.name).apply()
        _state.value = read()
    }
}

/**
 * BCP 47 tag for the recognizer from a note's language: a tag with a region as is ("de-AT"),
 * a bare language with its most likely region ("hu" → "hu-HU", "en" → "en-US").
 */
fun recognizerLanguage(language: String): String {
    val locale = android.icu.util.ULocale.forLanguageTag(language.replace('_', '-'))
    if (locale.country.isNotEmpty()) return locale.toLanguageTag()
    val region = android.icu.util.ULocale.addLikelySubtags(locale).country
    return if (region.isEmpty()) locale.toLanguageTag() else "${locale.language}-$region"
}
