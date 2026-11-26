package app.margent.voicespike.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** A way to obtain a SpeechRecognizer (SPEC.md → Speech recognition → Recognizer selection). */
sealed class RecognizerOption(val label: String) {
    abstract fun create(context: Context): SpeechRecognizer

    data object SystemDefault : RecognizerOption("System default") {
        override fun create(context: Context): SpeechRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
    }

    data object OnDevice : RecognizerOption("On-device (createOnDeviceSpeechRecognizer)") {
        override fun create(context: Context): SpeechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
    }

    class Service(val component: ComponentName, appLabel: String) :
        RecognizerOption("$appLabel (${component.flattenToShortString()})") {
        override fun create(context: Context): SpeechRecognizer = SpeechRecognizer.createSpeechRecognizer(context, component)
    }

    companion object {
        fun all(context: Context): List<RecognizerOption> {
            val pm = context.packageManager
            val services = pm.queryIntentServices(
                Intent(RecognitionService.SERVICE_INTERFACE),
                PackageManager.ResolveInfoFlags.of(0),
            ).map { ri ->
                val si = ri.serviceInfo
                Service(ComponentName(si.packageName, si.name), ri.loadLabel(pm).toString())
            }
            val onDevice = if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) listOf(OnDevice) else emptyList()
            return listOf(SystemDefault) + onDevice + services
        }

        /** Environment facts for the report header. */
        fun describeEnvironment(context: Context): String = buildString {
            appendLine("recognition available: ${SpeechRecognizer.isRecognitionAvailable(context)}")
            appendLine("on-device recognition available: ${SpeechRecognizer.isOnDeviceRecognitionAvailable(context)}")
            val default = runCatching {
                Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
            }.getOrElse { "unreadable (${it.javaClass.simpleName})" }
            appendLine("system default service (Settings.Secure voice_recognition_service): $default")
            val services = all(context).filterIsInstance<Service>()
            appendLine("installed recognition services: ${services.size}")
            services.forEach { appendLine("  - ${it.label}") }
        }
    }
}
