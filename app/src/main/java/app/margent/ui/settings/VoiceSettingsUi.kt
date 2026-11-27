package app.margent.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.margent.app
import app.margent.core.voice.VoiceLevel
import app.margent.voice.RecognizerChoice
import app.margent.voice.TakeResult
import app.margent.voice.VoiceTake
import app.margent.voice.recognizerLanguage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/** Settings → Voice (SPEC.md → Samsung specifics, Language). */
@Composable
fun VoiceSettingsSection(onVoiceCheck: () -> Unit) {
    val context = LocalContext.current
    val vs = context.app.voiceSettings
    val state by vs.state.collectAsStateWithLifecycle()
    val choices = remember { RecognizerChoice.installed(context) }
    Section("Voice")
    Text("Recognition service", style = MaterialTheme.typography.bodyMedium)
    for (c in choices) {
        Row(
            Modifier.fillMaxWidth().selectable(selected = state.serviceKey == c.key) { vs.update { it.copy(serviceKey = c.key) } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = state.serviceKey == c.key, onClick = null)
            Column(Modifier.padding(start = 8.dp)) {
                Text(c.label, style = MaterialTheme.typography.bodyMedium)
                val levels = listOf("en", "hu").mapNotNull { l -> vs.level(c.key, l)?.let { "${app.margent.ui.flag(l)} ${it.name}" } }
                if (levels.isNotEmpty()) {
                    Text(levels.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                }
            }
        }
    }
    Toggle("Keep the audio of voice notes", state.keepAudio) { v -> vs.update { it.copy(keepAudio = v) } }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Toggle("Experimental: switch between English and Hungarian within a note", state.languageSwitch) { v ->
            vs.update { it.copy(languageSwitch = v) }
        }
    }
    OutlinedButton(onClick = onVoiceCheck) { Text("Voice check") }
}

/**
 * Settings → Voice check (SPEC.md → Degradation ladder): the support queries for en-US and
 * hu-HU against every installed service, and a 5-second test dictation per language that
 * detects and stores the level.
 */
@Composable
fun VoiceCheckScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lines = remember { mutableStateListOf<String>() }
    var busy by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun log(s: String) {
        lines += s
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            androidx.compose.material3.IconButton(onClick = onBack) {
                androidx.compose.material3.Icon(app.margent.ui.AppIcons.Back, contentDescription = "Back")
            }
            Text("Voice check", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "On-device recognition available: ${SpeechRecognizer.isOnDeviceRecognitionAvailable(context)}",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = busy == null, onClick = {
                scope.launch {
                    busy = "Checking support…"
                    for (c in RecognizerChoice.installed(context)) {
                        for (lang in listOf("en", "hu")) log(checkSupport(context, c, lang))
                    }
                    busy = null
                }
            }) { Text("Check support") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (lang in listOf("en", "hu")) {
                OutlinedButton(enabled = busy == null, onClick = {
                    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        permission.launch(Manifest.permission.RECORD_AUDIO)
                        return@OutlinedButton
                    }
                    scope.launch {
                        busy = "Speak ${if (lang == "hu") "Hungarian" else "English"} for 5 seconds…"
                        log(testDictation(context, lang, scope))
                        busy = null
                    }
                }) { Text("Test ${lang.uppercase()} (5 s)") }
            }
        }
        busy?.let { Text(it, color = MaterialTheme.colorScheme.tertiary) }
        for (l in lines) Text(l, style = MaterialTheme.typography.bodySmall)
    }
}

private suspend fun checkSupport(context: android.content.Context, choice: RecognizerChoice, lang: String): String {
    val tag = recognizerLanguage(lang)
    val r = try {
        choice.create(context)
    } catch (t: Throwable) {
        return "${choice.label} · $tag: cannot create (${t.javaClass.simpleName})"
    }
    try {
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) = Unit
            override fun onResults(results: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        val answer = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { cont ->
                r.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
                    override fun onSupportResult(s: RecognitionSupport) {
                        fun has(l: List<String>) = l.any { it.equals(tag, true) || it.equals(lang, true) }
                        val onDevice = when {
                            has(s.installedOnDeviceLanguages) -> "installed"
                            has(s.pendingOnDeviceLanguages) -> "download pending"
                            has(s.supportedOnDeviceLanguages) -> "downloadable"
                            else -> "none"
                        }
                        if (cont.isActive) cont.resume("on-device $onDevice, online ${if (has(s.onlineLanguages)) "yes" else "no"}")
                    }

                    override fun onError(error: Int) {
                        if (cont.isActive) cont.resume("not answered (${app.margent.voice.ErrorNames.of(error)}); try a test dictation")
                    }
                })
            }
        } ?: "no answer within 5 s"
        return "${choice.label} · $tag: $answer"
    } finally {
        r.destroy()
    }
}

private suspend fun testDictation(context: android.content.Context, lang: String, scope: kotlinx.coroutines.CoroutineScope): String {
    val c = context.app
    val choice = c.voiceSettings.choice()
    val file = File(context.cacheDir, "voice-check.m4a")
    var result: TakeResult? = null
    var level: VoiceLevel? = null
    val take = VoiceTake(
        context = context,
        choice = choice,
        language = lang,
        onlineAllowed = true,
        keepAudio = true,
        knownLevel = null,
        languageSwitch = false,
        clipFile = file,
        scope = scope,
        onPartial = {},
        onSegment = {},
        onLevel = { level = it; if (it != VoiceLevel.L3) c.voiceSettings.recordLevel(choice.key, lang, it) },
        onDone = { result = it },
    )
    take.start()
    delay(5_000)
    take.release()
    withTimeoutOrNull(4_000) { while (result == null) delay(100) }
    file.delete()
    val r = result ?: return "${choice.label} · ${recognizerLanguage(lang)}: no result"
    val l = level ?: r.level
    val clip = if (l == VoiceLevel.L1) "live text + clip" else if (l == VoiceLevel.L2) "live text, no clip" else "clip only, transcript later"
    return "${choice.label} · ${recognizerLanguage(lang)}: ${l.name} ($clip) · \"${r.transcript.take(80)}\""
}
