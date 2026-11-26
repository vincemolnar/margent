package app.margent.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.margent.app
import app.margent.core.voice.TranscriptText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * SPEC.md → Deferred transcription: retries clips saved without a transcript whenever a usable
 * recognizer exists, feeding the decoded clip through EXTRA_AUDIO_SOURCE exactly like live
 * capture. The online path runs only if the document allows it (the job itself waits for a
 * network). The result fills the clip's transcript and is appended to the note, marked
 * "(transcribed later)".
 */
class TranscribeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = applicationContext.app
        val pending = container.annotations.pendingClips()
        var left = 0
        for (clip in pending) {
            val annotation = container.annotations.annotation(clip.annotationId) ?: continue
            val docId = container.annotations.documentOf(clip.annotationId) ?: continue
            val online = container.database.documents().byId(docId)?.allowOnlineStt ?: false
            if (!online && !SpeechRecognizer.isOnDeviceRecognitionAvailable(applicationContext)) {
                left++
                continue
            }
            val file = container.annotations.clipFile(clip.annotationId, clip.id)
            if (!file.exists()) {
                container.annotations.upsertClip(clip.copy(transcriptStatus = "FAILED"))
                continue
            }
            val text = withContext(Dispatchers.Main) {
                transcribe(applicationContext, container.voiceSettings.choice(), file, clip.language, online, clip.durationMs)
            }
            if (text.isNullOrBlank()) {
                left++
                continue
            }
            container.annotations.upsertClip(clip.copy(transcript = text, transcriptStatus = "DONE"))
            val updated = annotation.copy(text = TranscriptText.appendLater(annotation.text, text), modifiedAt = System.currentTimeMillis())
            container.annotations.saveAll(docId, listOf(updated))
        }
        return if (left > 0) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "TranscribeWorker"
        private const val NAME = "deferred-transcription"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<TranscribeWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request)
        }

        /** Runs one recognizer session over a decoded clip. Main thread. Null on failure. */
        suspend fun transcribe(
            context: Context,
            choice: RecognizerChoice,
            file: File,
            language: String,
            online: Boolean,
            durationMs: Long,
        ): String? {
            val recognizer = try {
                if (online) choice.create(context) else SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } catch (t: Throwable) {
                Log.w(TAG, "no recognizer", t)
                return null
            }
            val (read, write) = ParcelFileDescriptor.createPipe()
            val done = CompletableDeferred<String?>()
            val text = StringBuilder()
            fun add(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (t.isNotEmpty()) {
                    if (text.isNotEmpty()) text.append(' ')
                    text.append(t)
                }
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onSegmentResults(segmentResults: Bundle) = add(segmentResults)
                override fun onEndOfSegmentedSession() {
                    done.complete(text.toString())
                }
                override fun onResults(results: Bundle?) {
                    add(results)
                    done.complete(text.toString())
                }
                override fun onError(error: Int) {
                    Log.i(TAG, "error ${ErrorNames.of(error)}")
                    done.complete(text.toString().ifBlank { null })
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognizerLanguage(language))
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioCapture.SAMPLE_RATE)
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                if (!online) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            recognizer.startListening(intent)
            // Feed the decoded clip; closing the write end is the end of audio.
            val feeder = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(write).use { PcmDecoder.decode(file, it) }
                }.onFailure { Log.w(TAG, "feeding failed", it) }
            }
            val result = withTimeoutOrNull(durationMs + 20_000) { done.await() }
            recognizer.destroy()
            runCatching { read.close() }
            feeder.cancel()
            return result
        }
    }
}
