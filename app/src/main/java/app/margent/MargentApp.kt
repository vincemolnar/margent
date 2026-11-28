package app.margent

import android.app.Application
import app.margent.data.AnnotationRepository
import app.margent.data.DocumentRepository
import app.margent.data.ExportService
import app.margent.data.MargentDatabase
import app.margent.segment.IcuSegmenter
import app.margent.settings.SettingsStore
import app.margent.voice.ClipPlayer
import app.margent.voice.TranscribeWorker
import app.margent.voice.VoiceSettings
import kotlinx.coroutines.launch

/** Manual dependency container (SPEC.md → Architecture: no DI framework at this size). */
class MargentApp : Application() {
    val database by lazy { MargentDatabase.create(this) }
    val documents by lazy { DocumentRepository(this, database.documents()) }
    val annotations by lazy { AnnotationRepository(this, database.annotations()) }
    val settings by lazy { SettingsStore(this) }
    val segmenter by lazy { IcuSegmenter() }
    val voiceSettings by lazy { VoiceSettings(this) }
    val exports by lazy { ExportService(this, documents, annotations, database.documents()) }
    val clipPlayer by lazy { ClipPlayer() }

    /** Coil with SVG (SPEC.md → Images); no network fetcher is installed. */
    val imageLoader by lazy {
        coil3.ImageLoader.Builder(this)
            .components { add(coil3.svg.SvgDecoder.Factory()) }
            .build()
    }

    /** Stops the voice take in progress, if any (the app went to the background). */
    @Volatile var stopActiveVoice: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        // SPEC.md: a startup sweep removes clip files with no row; pending clips get another try.
        kotlinx.coroutines.MainScope().launch {
            annotations.sweepStrayClips()
            if (annotations.pendingClips().isNotEmpty()) TranscribeWorker.enqueue(this@MargentApp)
        }
    }
}

val android.content.Context.app: MargentApp get() = applicationContext as MargentApp
