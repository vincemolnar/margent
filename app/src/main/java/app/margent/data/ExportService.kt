package app.margent.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.margent.core.export.ExportClip
import app.margent.core.export.ExportOptions
import app.margent.core.export.Exporter
import app.margent.core.export.ImportBundle
import app.margent.core.export.Importer
import app.margent.core.export.Review
import app.margent.core.diff.CriticMarkup
import app.margent.core.model.AnnotationTarget
import app.margent.core.segment.DocumentBuilder
import app.margent.app
import app.margent.core.media.DocumentBundle
import app.margent.core.media.ImageRef
import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What an import did (SPEC.md → Import step 5: added, updated, orphaned). */
data class ImportSummary(val documentId: Long, val added: Int, val updated: Int, val orphaned: Int, val clips: Int)

/** SPEC.md → Export format, Import (v1), and Share review. */
class ExportService(
    private val context: Context,
    private val documents: DocumentRepository,
    private val annotations: AnnotationRepository,
    private val documentDao: DocumentDao,
) {
    private val dir get() = File(context.cacheDir, "export").apply { mkdirs() }
    private val appVersion: String
        get() = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "1.0"

    fun authority() = "${context.packageName}.files"

    private fun exportClips(clips: List<Clip>): List<ExportClip> = clips.map {
        ExportClip(it.id, it.annotationId, it.durationMs, it.transcript, it.language, it.transcriptStatus.lowercase(), it.position)
    }

    /** Builds the export zip in the cache and returns it. */
    suspend fun exportZip(
        documentId: Long,
        source: String,
        name: String,
        language: String,
        notes: List<Annotation>,
        clips: List<Clip>,
        options: ExportOptions,
        images: Map<String, ByteArray> = emptyMap(),
        extras: Map<String, ByteArray> = emptyMap(),
    ): File = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val exported = exportClips(clips)
        val collection = Exporter.collection(source, name, language, appVersion, notes, exported, options, now)
        val file = File(dir, Exporter.zipName(name, now))
        file.outputStream().use { out ->
            Exporter.writeZip(out, collection, source, exported, options, images, extras) { c ->
                annotations.clipFile(c.annotationId, c.id).takeIf { it.exists() }?.readBytes()
            }
        }
        file
    }

    /**
     * The document's images that live in its zip, by their path relative to the document
     * (SPEC.md → Export: images); embedded and web images are not files and are left out.
     */
    suspend fun imageFiles(bundle: BundleRef?, sources: List<String>): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        if (bundle == null) return@withContext emptyMap()
        sources.mapNotNull { src ->
            val ref = ImageRef.parse(src) as? ImageRef.Local ?: return@mapNotNull null
            DocumentBundle.resolve(bundle.root, bundle.documentPath, ref.path)?.let { ref.path to it.readBytes() }
        }.toMap()
    }

    /** Copies [file] to a user-chosen [target] (ACTION_CREATE_DOCUMENT). */
    suspend fun saveTo(file: File, target: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(target, "wt")?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: throw OpenFailure("Cannot write to the chosen file")
    }

    fun shareIntent(file: File, mime: String, text: String? = null): Intent {
        val uri = FileProvider.getUriForFile(context, authority(), file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            if (text != null) putExtra(Intent.EXTRA_TEXT, text)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, file.name)
    }

    enum class ReviewFormat { ANNOTATED, NOTES_ONLY, BUNDLE }

    private fun voiceMap(clips: List<Clip>): Map<String, Review.Voice> = clips.groupBy { it.annotationId }.mapValues { (_, cs) ->
        Review.Voice(transcribed = cs.any { it.transcriptStatus == "DONE" }, pending = cs.any { it.transcriptStatus == "PENDING" })
    }

    /** The review text (annotated Markdown or notes only). */
    fun reviewText(format: ReviewFormat, doc: Document, name: String, notes: List<Annotation>, clips: List<Clip>, instruction: String?): String {
        val reviewed = Exporter.iso(System.currentTimeMillis())
        val (d, n) = accepted(doc, notes)
        return when (format) {
            ReviewFormat.NOTES_ONLY -> Review.notesOnly(d.source, name, reviewed, n, voiceMap(clips), instruction)
            else -> Review.annotated(d, name, reviewed, n, voiceMap(clips), instruction)
        }
    }

    /**
     * SPEC.md → Diffs: a document with Claude's CriticMarkup changes is reviewed on its edited
     * text (changes accepted), with the notes mapped onto it.
     */
    fun accepted(doc: Document, notes: List<Annotation>): Pair<Document, List<Annotation>> {
        if (!CriticMarkup.hasChanges(doc.source)) return doc to notes
        val r = CriticMarkup.resolve(doc.source, accept = true)
        val d = DocumentBuilder(context.app.segmenter).build(r.text, true, doc.language)
        val mapped = notes.map { a ->
            if (a.status != AnchorStatus.ANCHORED) {
                a
            } else {
                val s = r.toResolved(a.target.start)
                val e = maxOf(s, r.toResolved(a.target.end))
                a.copy(target = AnnotationTarget.of(r.text, a.target.unitKind, s, e))
            }
        }
        return d to mapped
    }

    /** The text the annotated-review dialog checks for CriticMarkup of its own (comments, highlights). */
    fun reviewSource(source: String): String =
        if (CriticMarkup.hasChanges(source)) CriticMarkup.resolve(source, accept = true).text else source

    /** `document.diff.md` for the bundle: the in-app edits since first opening, or null when there are none. */
    suspend fun editsDiff(documentId: Long, current: String): String? {
        val original = documents.original(documentId) ?: return null
        if (original == current) return null
        return withContext(Dispatchers.Default) { CriticMarkup.markEdits(original, current) }
    }

    /** `<docname>.review.md` in the cache, for sharing. */
    suspend fun reviewFile(name: String, text: String): File = withContext(Dispatchers.IO) {
        File(dir, name.substringBeforeLast('.') + ".review.md").apply { writeText(text) }
    }

    // ── Import ───────────────────────────────────────────────────────────────

    suspend fun read(uri: Uri): ImportBundle = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { Importer.read(it) } ?: throw OpenFailure("Cannot read $uri")
    }

    /** Step 2: a known document whose content hash equals the bundle's. */
    suspend fun findTarget(bundle: ImportBundle): DocumentEntity? = withContext(Dispatchers.IO) {
        documentDao.bySha(bundle.collection.document.sha256)
    }

    /** Opens the bundled snapshot as an app-local document. */
    suspend fun openSnapshot(bundle: ImportBundle): Long {
        val text = bundle.snapshot ?: throw OpenFailure("This bundle has no document snapshot.")
        val name = bundle.collection.document.originalName
        // With images, the snapshot opens as a zip document so that its figures resolve.
        return if (bundle.files.isEmpty()) documents.openText(text, name) else documents.openFiles(name, text, bundle.files)
    }

    /** Steps 3–5 into document [documentId]: re-anchor, merge by id, copy audio. */
    suspend fun importInto(bundle: ImportBundle, documentId: Long): ImportSummary = withContext(Dispatchers.IO) {
        // peek(), not load(): the stored hash must stay as it is for external-edit detection.
        val imported = Importer.annotations(bundle, documents.peek(documentId))
        val existing = annotations.all(documentId)
        val merge = Importer.merge(existing, imported.map { it.annotation })
        annotations.saveAll(documentId, merge.upsert)
        val touched = merge.upsert.map { it.id }.toSet()
        val known = existing.flatMap { annotations.clips(it.id) }.map { it.id }.toSet()
        var copied = 0
        for (c in Importer.clips(bundle)) {
            if (c.annotationId !in touched || c.id in known) continue
            val bytes = c.bytes
            val file = annotations.clipFile(c.annotationId, c.id)
            if (bytes != null) {
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
            }
            annotations.upsertClip(
                Clip(
                    id = c.id, annotationId = c.annotationId, fileName = file.name, durationMs = c.durationMs,
                    transcript = c.transcript, language = c.language, level = "L1",
                    transcriptStatus = if (bytes == null) "FAILED" else c.transcriptStatus.uppercase(),
                    createdAt = System.currentTimeMillis(), position = c.position,
                ),
            )
            copied++
        }
        val orphaned = merge.upsert.count { it.status == AnchorStatus.ORPHANED }
        ImportSummary(documentId, merge.added, merge.updated, orphaned, copied)
    }
}
