package app.margent

import android.app.Application
import app.margent.data.AnnotationRepository
import app.margent.data.DocumentRepository
import app.margent.data.MargentDatabase
import app.margent.segment.IcuSegmenter
import app.margent.settings.SettingsStore

/** Manual dependency container (SPEC.md → Architecture: no DI framework at this size). */
class MargentApp : Application() {
    val database by lazy { MargentDatabase.create(this) }
    val documents by lazy { DocumentRepository(this, database.documents()) }
    val annotations by lazy { AnnotationRepository(this, database.annotations()) }
    val settings by lazy { SettingsStore(this) }
    val segmenter by lazy { IcuSegmenter() }
}

val android.content.Context.app: MargentApp get() = applicationContext as MargentApp
