package app.margent.core.export

import app.margent.core.anchor.ReAnchorer
import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationTarget
import app.margent.core.model.UnitKind
import java.io.InputStream
import java.time.OffsetDateTime
import java.util.zip.ZipInputStream

class ImportError(message: String) : Exception(message)

/**
 * A read export zip: the collection, the document snapshot (if included), audio by path, and
 * the remaining files by path (the document's images).
 */
class ImportBundle(
    val collection: AnnotationCollection,
    val snapshot: String?,
    val audio: Map<String, ByteArray>,
    val files: Map<String, ByteArray> = emptyMap(),
)

data class ImportedClip(
    val id: String,
    val annotationId: String,
    val durationMs: Long,
    val transcript: String,
    val language: String,
    val transcriptStatus: String,
    val position: Int,
    val bytes: ByteArray?,
)

data class ImportedAnnotation(val annotation: Annotation, val how: ReAnchorer.How?)

data class MergeResult(val upsert: List<Annotation>, val added: Int, val updated: Int, val kept: Int)

/** SPEC.md → Import (v1). */
object Importer {
    fun read(input: InputStream): ImportBundle {
        var json: String? = null
        var snapshot: String? = null
        val audio = HashMap<String, ByteArray>()
        val files = HashMap<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val bytes = zip.readBytes()
                when {
                    e.name == "annotations.json" -> json = String(bytes, Charsets.UTF_8)
                    e.name.startsWith("audio/") -> audio[e.name] = bytes
                    else -> files[e.name] = bytes
                }
            }
        }
        val text = json ?: throw ImportError("Not a Margent export: annotations.json is missing.")
        val collection = try {
            Exporter.json.decodeFromString(AnnotationCollection.serializer(), text)
        } catch (e: Exception) {
            throw ImportError("annotations.json is not a Margent export: ${e.message}")
        }
        checkFormat(collection.generator.format)
        files.remove(collection.document.file)?.let { snapshot = String(it, Charsets.UTF_8).removePrefix("﻿") }
        return ImportBundle(collection, snapshot, audio, files)
    }

    /** Step 1: refuse an unknown major version (SPEC.md: bump margent-export/N on breaking changes). */
    fun checkFormat(format: String) {
        val major = format.removePrefix("margent-export/").substringBefore('.').toIntOrNull()
        if (!format.startsWith("margent-export/") || major == null) throw ImportError("Unknown export format \"$format\".")
        if (major > FORMAT_MAJOR) throw ImportError("This export was made by a newer Margent ($format); update the app to import it.")
    }

    private fun millis(iso: String): Long = runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrDefault(0L)

    /**
     * The bundle's annotations against [targetText]. Offsets are converted from code points
     * in the snapshot; when the target differs from the snapshot, each item is re-anchored with
     * its quote selector (step 3).
     */
    fun annotations(bundle: ImportBundle, targetText: String): List<ImportedAnnotation> {
        val snap = bundle.snapshot
        return bundle.collection.items.map { item ->
            val quote = item.target.selector.filterIsInstance<Selector.Quote>().firstOrNull()
            val pos = item.target.selector.filterIsInstance<Selector.Position>().firstOrNull()
            val kind = if (item.target.unit == "word") UnitKind.WORD else UnitKind.SENTENCE
            val (start, end) = if (pos != null && snap != null) {
                CodePoints.toUtf16(snap, pos.start) to CodePoints.toUtf16(snap, pos.end)
            } else {
                0 to 0
            }
            val text = item.body.filterIsInstance<Body.Text>().joinToString("\n") { it.value }
            val language = item.body.filterIsInstance<Body.Text>().firstOrNull()?.language
                ?: item.body.filterIsInstance<Body.Sound>().firstOrNull()?.language ?: "en"
            val base = Annotation(
                id = item.id.removePrefix("urn:uuid:"),
                target = AnnotationTarget(kind, start, end, quote?.exact.orEmpty(), quote?.prefix.orEmpty(), quote?.suffix.orEmpty()),
                text = text,
                language = language,
                status = if (item.status == "orphaned") AnchorStatus.ORPHANED else AnchorStatus.ANCHORED,
                createdAt = millis(item.created),
                modifiedAt = millis(item.modified),
            )
            if (snap != null && snap == targetText && base.status == AnchorStatus.ANCHORED && pos != null) {
                ImportedAnnotation(base, null)
            } else {
                val r = ReAnchorer.reAnchor(base, targetText)
                ImportedAnnotation(r.annotation, r.how)
            }
        }
    }

    fun clips(bundle: ImportBundle): List<ImportedClip> = bundle.collection.items.flatMap { item ->
        val annotationId = item.id.removePrefix("urn:uuid:")
        item.body.filterIsInstance<Body.Sound>().mapIndexed { i, s ->
            val clipId = s.id.substringAfterLast('/').removeSuffix(".m4a")
            ImportedClip(
                id = clipId,
                annotationId = annotationId,
                durationMs = (s.duration * 1000).toLong(),
                transcript = s.transcript,
                language = s.language,
                transcriptStatus = s.transcriptStatus,
                position = i,
                bytes = bundle.audio[s.id],
            )
        }
    }

    /** Step 4: new ids are added; for an existing id the later `modified` wins. */
    fun merge(existing: List<Annotation>, incoming: List<Annotation>): MergeResult {
        val byId = existing.associateBy { it.id }
        val upsert = ArrayList<Annotation>()
        var added = 0
        var updated = 0
        var kept = 0
        for (a in incoming) {
            val old = byId[a.id]
            when {
                old == null -> {
                    upsert += a
                    added++
                }
                a.modifiedAt > old.modifiedAt -> {
                    upsert += a
                    updated++
                }
                else -> kept++
            }
        }
        return MergeResult(upsert, added, updated, kept)
    }
}
