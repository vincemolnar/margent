package app.margent.data

import android.content.Context
import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationTarget
import app.margent.core.model.UnitKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/** A clip as the app sees it (SPEC.md → Room schema, `clip`). */
data class Clip(
    val id: String,
    val annotationId: String,
    val fileName: String,
    val durationMs: Long,
    val transcript: String,
    val language: String,
    val level: String,
    val transcriptStatus: String,
    val createdAt: Long,
    val position: Int,
)

class AnnotationRepository(context: Context, private val dao: AnnotationDao) {
    /** SPEC.md: clips live in filesDir/clips/<annotationId>/<clipId>.m4a. */
    val clipsRoot = File(context.filesDir, "clips")

    fun clipFile(annotationId: String, clipId: String) = File(File(clipsRoot, annotationId), "$clipId.m4a")

    fun forDocument(documentId: Long): Flow<List<Annotation>> = dao.forDocument(documentId).map { list -> list.map { it.toModel() } }

    fun clipsForDocument(documentId: Long): Flow<List<Clip>> = dao.clipsForDocument(documentId).map { list -> list.map { it.toModel() } }

    suspend fun all(documentId: Long): List<Annotation> = withContext(Dispatchers.IO) { dao.forDocumentOnce(documentId).map { it.toModel() } }

    suspend fun clips(annotationId: String): List<Clip> = withContext(Dispatchers.IO) { dao.clips(annotationId).map { it.toModel() } }

    /** Saves the note and exactly these clips; clip files no longer referenced are deleted after the commit. */
    suspend fun save(documentId: Long, a: Annotation, clips: List<Clip>) = withContext(Dispatchers.IO) {
        val before = dao.clips(a.id).map { it.id }.toSet()
        dao.replace(a.toEntity(documentId), clips.map { it.toEntity() })
        val keep = clips.map { it.id }.toSet()
        for (id in before - keep) clipFile(a.id, id).delete()
    }

    suspend fun saveAll(documentId: Long, annotations: List<Annotation>) = withContext(Dispatchers.IO) {
        dao.upsertAll(annotations.map { it.toEntity(documentId) })
    }

    /** Deletes the note; its clip rows cascade, and its clip folder is removed after the commit. */
    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        dao.delete(id)
        File(clipsRoot, id).deleteRecursively()
    }

    /** SPEC.md: a startup sweep removes clip files with no row, except those of a stored note draft ([keep]). */
    suspend fun sweepStrayClips(keep: Set<String> = emptySet()) = withContext(Dispatchers.IO) {
        val known = dao.allClips().map { clipFile(it.annotationId, it.id).absolutePath }.toSet() + keep
        clipsRoot.walkBottomUp().forEach { f ->
            if (f.isFile && f.absolutePath !in known) f.delete()
            if (f.isDirectory && f != clipsRoot && f.list().isNullOrEmpty()) f.delete()
        }
    }

    suspend fun upsertClip(c: Clip) = withContext(Dispatchers.IO) { dao.upsertClip(c.toEntity()) }

    suspend fun pendingClips(): List<Clip> = withContext(Dispatchers.IO) { dao.pendingClips().map { it.toModel() } }

    suspend fun annotation(id: String): Annotation? = withContext(Dispatchers.IO) { dao.byId(id)?.toModel() }

    suspend fun documentOf(annotationId: String): Long? = withContext(Dispatchers.IO) { dao.byId(annotationId)?.documentId }
}

fun AnnotationEntity.toModel() = Annotation(
    id = id,
    target = AnnotationTarget(UnitKind.valueOf(unitKind), start, end, exact, prefix, suffix),
    text = text,
    language = language,
    status = AnchorStatus.valueOf(status),
    createdAt = createdAt,
    modifiedAt = modifiedAt,
)

fun Annotation.toEntity(documentId: Long) = AnnotationEntity(
    id = id,
    documentId = documentId,
    unitKind = target.unitKind.name,
    start = target.start,
    end = target.end,
    exact = target.exact,
    prefix = target.prefix,
    suffix = target.suffix,
    text = text,
    language = language,
    status = status.name,
    createdAt = createdAt,
    modifiedAt = modifiedAt,
)

fun ClipEntity.toModel() = Clip(id, annotationId, fileName, durationMs, transcript, language, recognizerLevel, transcriptStatus, createdAt, position)

fun Clip.toEntity() = ClipEntity(id, annotationId, fileName, durationMs, transcript, language, level, transcriptStatus, createdAt, position)
