package app.margent.data

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Work in progress that must survive a crash (SPEC.md → Crash safety): the open note draft and
 * unsaved edit-mode text, one small JSON file per document and kind. Each write goes to a
 * temporary file that atomically replaces the old one (AtomicFile), so a crash mid-write leaves
 * the previous version, never a torn file.
 */
class DraftStore(context: Context) {
    enum class Kind { NOTE, EDIT }

    private val dir = File(context.filesDir, "drafts").apply { mkdirs() }

    private fun file(kind: Kind, documentId: Long) = AtomicFile(File(dir, "${kind.name.lowercase()}-$documentId.json"))

    fun write(kind: Kind, documentId: Long, json: JSONObject) {
        val f = file(kind, documentId)
        val out = f.startWrite()
        try {
            out.write(json.toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: IOException) {
            f.failWrite(out)
        }
    }

    fun read(kind: Kind, documentId: Long): JSONObject? =
        runCatching { JSONObject(String(file(kind, documentId).readFully(), Charsets.UTF_8)) }.getOrNull()

    fun clear(kind: Kind, documentId: Long) = file(kind, documentId).delete()

    fun clearDocument(documentId: Long) {
        clear(Kind.NOTE, documentId)
        clear(Kind.EDIT, documentId)
    }

    /** Absolute paths of the clip files that note drafts refer to: the startup sweep keeps them. */
    fun draftClipPaths(): Set<String> = dir.listFiles { f -> f.name.startsWith("note-") && f.name.endsWith(".json") }
        .orEmpty()
        .flatMap { f ->
            val o = runCatching { JSONObject(String(AtomicFile(f).readFully(), Charsets.UTF_8)) }.getOrNull() ?: return@flatMap emptyList()
            val paths = o.optJSONArray(CLIP_PATHS) ?: return@flatMap emptyList()
            (0 until paths.length()).map { paths.getString(it) }
        }
        .toSet()

    companion object {
        const val CLIP_PATHS = "clipPaths"
    }
}
