package app.margent.voicespike.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.Bundle
import app.margent.voicespike.pure.Support
import app.margent.voicespike.pure.SupportLists
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** checkRecognitionSupport / triggerModelDownload. Call on the main thread. */
object SupportProbe {
    fun recognizerIntent(language: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
    }

    /** One line per language for [option], or an error line. */
    suspend fun check(context: Context, option: RecognizerOption, languages: List<String>): List<String> =
        languages.map { lang -> checkOne(context, option, lang) }

    private suspend fun checkOne(context: Context, option: RecognizerOption, lang: String): String {
        val recognizer = try {
            option.create(context)
        } catch (t: Throwable) {
            return "${option.label} · $lang: cannot create recognizer (${t.javaClass.simpleName}: ${t.message})"
        }
        try {
            recognizer.setRecognitionListener(NoopListener)
            val outcome = withTimeoutOrNull(5_000) {
                suspendCancellableCoroutine { cont ->
                    recognizer.checkRecognitionSupport(
                        recognizerIntent(lang),
                        context.mainExecutor,
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(support: RecognitionSupport) {
                                if (cont.isActive) cont.resume(Result.success(support.toLists()))
                            }

                            override fun onError(error: Int) {
                                if (cont.isActive) cont.resume(Result.failure(SupportError(error)))
                            }
                        },
                    )
                }
            }
            return when {
                outcome == null -> "${option.label} · $lang: no answer within 5 s"
                outcome.isSuccess -> Support.format(option.label, lang, outcome.getOrThrow()) + "\n" +
                    Support.formatLists(outcome.getOrThrow())
                else -> "${option.label} · $lang: error ${ErrorNames.of((outcome.exceptionOrNull() as SupportError).code)}"
            }
        } catch (t: Throwable) {
            return "${option.label} · $lang: ${t.javaClass.simpleName}: ${t.message}"
        } finally {
            recognizer.destroy()
        }
    }

    /**
     * Asks [option] to download the on-device model for [lang]. Progress goes to [log].
     * The returned recognizer must stay alive until the download reports; the caller destroys it.
     */
    fun triggerDownload(context: Context, option: RecognizerOption, lang: String, log: (String) -> Unit): SpeechRecognizer? {
        val recognizer = try {
            option.create(context)
        } catch (t: Throwable) {
            log("download ${option.label} · $lang: cannot create recognizer (${t.message})")
            return null
        }
        recognizer.setRecognitionListener(NoopListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            recognizer.triggerModelDownload(
                recognizerIntent(lang),
                context.mainExecutor,
                object : ModelDownloadListener {
                    override fun onProgress(completedPercent: Int) = log("download $lang: $completedPercent %")
                    override fun onSuccess() = log("download $lang: success (or already installed)")
                    override fun onScheduled() = log("download $lang: scheduled by the system; no further updates")
                    override fun onError(error: Int) = log("download $lang: error ${ErrorNames.of(error)}")
                },
            )
        } else {
            recognizer.triggerModelDownload(recognizerIntent(lang))
            log("download $lang: requested (API 33 call, no progress reported)")
        }
        return recognizer
    }

    private class SupportError(val code: Int) : Exception()

    private fun RecognitionSupport.toLists() = SupportLists(
        installedOnDevice = installedOnDeviceLanguages,
        pendingOnDevice = pendingOnDeviceLanguages,
        supportedOnDevice = supportedOnDeviceLanguages,
        online = onlineLanguages,
    )

    private object NoopListener : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onError(error: Int) = Unit
        override fun onResults(results: Bundle?) = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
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
