package app.margent.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.margent.core.media.DocumentBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The text of an opened document plus its row. [previousSha256] is the content hash stored at
 * the last open or save: when it differs from the current one, the file changed outside the
 * app and its annotations need re-anchoring (SPEC.md → External edits).
 */
class OpenedDocument(
    val entity: DocumentEntity,
    val text: String,
    val previousSha256: String,
    /** The unpacked zip this document came from, for its images; null for a single file. */
    val bundle: BundleRef? = null,
) {
    val isMarkdown: Boolean get() = !entity.displayName.lowercase().endsWith(".txt")
    val changedOutside: Boolean get() = previousSha256 != entity.contentSha256
}

/** A document unpacked from a zip: the folder [root] and the document's path inside it. */
data class BundleRef(val root: File, val documentPath: String)

/** Outcome of writing a document back (SPEC.md → Edit mode → Save). */
sealed interface SaveResult {
    data class Saved(val sha256: String) : SaveResult

    /** The file changed on disk since it was opened: Overwrite / Save as copy / Cancel. */
    data object Conflict : SaveResult

    /** No write permission on the original (shared or read-only provider): Save as copy. */
    data object NotWritable : SaveResult
}

class OpenFailure(message: String) : Exception(message)

/**
 * Opening documents (SPEC.md → Document sources, Receiving files). Everything goes through
 * the Storage Access Framework. Content that arrives with a temporary grant is copied into
 * app storage and identified by hash; save-back to the original is possible only if a
 * persistable permission was taken.
 */
class DocumentRepository(private val context: Context, private val dao: DocumentDao, private val drafts: DraftStore? = null) {
    private val resolver: ContentResolver get() = context.contentResolver
    private val docsDir = File(context.filesDir, "docs").apply { mkdirs() }
    private val bundlesDir = File(docsDir, "bundles").apply { mkdirs() }
    private val originalsDir = File(context.filesDir, "originals").apply { mkdirs() }

    /** SPEC.md → Edit tracking: the text as first opened (or after accepting Claude's changes). */
    private fun originalFile(id: Long) = File(originalsDir, "$id.md")

    suspend fun original(id: Long): String? = withContext(Dispatchers.IO) {
        originalFile(id).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    }

    suspend fun setOriginal(id: Long, text: String) = withContext(Dispatchers.IO) {
        val f = android.util.AtomicFile(originalFile(id))
        val out = f.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: java.io.IOException) {
            f.failWrite(out)
        }
    }

    /** The bundle a document was unpacked into (docs/bundles/<key>/…), or null. */
    fun bundleOf(e: DocumentEntity): BundleRef? {
        val path = e.localPath?.let(::File)?.canonicalFile ?: return null
        val base = bundlesDir.canonicalFile
        val rel = runCatching { path.relativeTo(base).invariantSeparatorsPath }.getOrNull() ?: return null
        if (rel.startsWith("..") || !rel.contains('/')) return null
        val key = rel.substringBefore('/')
        return BundleRef(File(base, key), rel.substringAfter('/'))
    }

    fun recent(): Flow<List<DocumentEntity>> = dao.recent()

    suspend fun forget(id: Long) = withContext(Dispatchers.IO) {
        dao.byId(id)?.let { e ->
            val bundle = bundleOf(e)
            if (bundle != null) bundle.root.deleteRecursively() else e.localPath?.let { File(it).delete() }
        }
        drafts?.clearDocument(id)
        originalFile(id).delete()
        dao.delete(id)
    }

    /** A document picked with ACTION_OPEN_DOCUMENT: persistable read/write permission is expected. */
    suspend fun openPicked(uri: Uri): Long = withContext(Dispatchers.IO) {
        if (isZip(uri)) return@withContext openZip(read(uri), displayName(uri))
        val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val canWrite = runCatching { resolver.takePersistableUriPermission(uri, readWrite) }.isSuccess
        if (!canWrite) runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        record(uri, persistable = true, canWrite = canWrite)
    }

    /**
     * A document handed over by another app (ACTION_VIEW or ACTION_SEND). The grant is
     * temporary, so the content is always copied; if a persistable permission can still be
     * taken, the row keeps the original URI for save-back.
     */
    suspend fun openReceived(uri: Uri): Long = withContext(Dispatchers.IO) {
        val name = displayName(uri)
        val type = runCatching { resolver.getType(uri) }.getOrNull()
        if (!acceptable(name, type)) throw OpenFailure("Not a Markdown, text, or zip file: $name ($type)")
        if (isZip(uri)) return@withContext openZip(read(uri), name)
        val persisted = runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        if (persisted) {
            record(uri, persistable = true, canWrite = false)
        } else {
            val bytes = read(uri)
            importBytes(bytes, name)
        }
    }

    private fun isZip(uri: Uri): Boolean {
        val head = runCatching { resolver.openInputStream(uri)?.use { s -> ByteArray(4).also { s.read(it) } } }.getOrNull() ?: return false
        return DocumentBundle.isZip(head)
    }

    /**
     * A zip with a Markdown document and its images (SPEC.md → Document sources → Zip): unpacked
     * into docs/bundles/<hash of the zip>/; the same zip opened again is the same document.
     * Edits go to the unpacked copy; the original zip is never written.
     */
    suspend fun openZip(bytes: ByteArray, zipName: String): Long = withContext(Dispatchers.IO) {
        val key = sha256(bytes)
        val uri = "zip:$key"
        val now = System.currentTimeMillis()
        dao.byUri(uri)?.takeIf { e -> e.localPath?.let { File(it).isFile } == true }?.let {
            dao.update(it.copy(lastOpenedAt = now))
            return@withContext it.id
        }
        val dir = File(bundlesDir, key)
        dir.deleteRecursively()
        val main = try {
            DocumentBundle.unpack(bytes.inputStream(), dir)
        } catch (e: java.io.IOException) {
            dir.deleteRecursively()
            throw OpenFailure("Cannot open $zipName: ${e.message}")
        }
        val doc = File(dir, main)
        val sha = sha256(doc.readBytes())
        dao.byUri(uri)?.let { dao.delete(it.id) }
        dao.insert(DocumentEntity(uri = uri, displayName = doc.name, contentSha256 = sha, lastOpenedAt = now, localPath = doc.absolutePath))
    }

    /** A bundle from parts (an imported review's snapshot plus its images). */
    suspend fun openFiles(name: String, text: String, files: Map<String, ByteArray>): Long = withContext(Dispatchers.IO) {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry(safeName(name)))
            z.write(text.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            for ((path, bytes) in files) {
                z.putNextEntry(java.util.zip.ZipEntry(path))
                z.write(bytes)
                z.closeEntry()
            }
        }
        openZip(out.toByteArray(), name)
    }

    /** Save as for a zip document: a new zip with the edited text and the bundle's other files. */
    suspend fun saveAsZip(id: Long, text: String, target: Uri): SaveResult = withContext(Dispatchers.IO) {
        val e = dao.byId(id) ?: throw OpenFailure("Document $id no longer exists")
        val bundle = bundleOf(e) ?: return@withContext SaveResult.NotWritable
        val out = resolver.openOutputStream(target, "wt") ?: return@withContext SaveResult.NotWritable
        out.use { DocumentBundle.pack(bundle.root, it, mapOf(bundle.documentPath to text.toByteArray(Charsets.UTF_8))) }
        SaveResult.Saved(e.contentSha256)
    }

    /** Shared text without a file (EXTRA_TEXT), or "New from clipboard". */
    suspend fun openText(text: String, suggestedName: String? = null): Long = withContext(Dispatchers.IO) {
        val name = suggestedName ?: nameFor(text)
        importBytes(text.toByteArray(Charsets.UTF_8), name)
    }

    suspend fun load(id: Long): OpenedDocument = withContext(Dispatchers.IO) {
        val e = dao.byId(id) ?: throw OpenFailure("Document $id no longer exists")
        val bytes = e.localPath?.let { File(it).readBytes() } ?: read(Uri.parse(e.uri))
        val sha = sha256(bytes)
        val updated = e.copy(lastOpenedAt = System.currentTimeMillis(), contentSha256 = sha)
        dao.update(updated)
        val text = decode(bytes)
        // The first open keeps the text as the original that in-app edits are counted from.
        if (!originalFile(id).isFile) setOriginal(id, text)
        OpenedDocument(updated, text, e.contentSha256, bundleOf(updated))
    }

    /**
     * Writes [text] back (SPEC.md → Edit mode). The file on disk is re-hashed first; if it is
     * no longer [expectedSha], the result is a conflict unless [overwrite]. App-storage copies
     * are always writable; an original without write permission is not.
     */
    suspend fun save(id: Long, text: String, expectedSha: String, overwrite: Boolean): SaveResult = withContext(Dispatchers.IO) {
        val e = dao.byId(id) ?: throw OpenFailure("Document $id no longer exists")
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sha = sha256(bytes)
        val local = e.localPath
        if (local != null) {
            File(local).writeBytes(bytes)
        } else {
            if (!e.canWrite) return@withContext SaveResult.NotWritable
            val uri = Uri.parse(e.uri)
            val onDisk = runCatching { sha256(read(uri)) }.getOrNull()
            if (onDisk != null && onDisk != expectedSha && !overwrite) return@withContext SaveResult.Conflict
            val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull() ?: return@withContext SaveResult.NotWritable
            out.use { it.write(bytes) }
        }
        dao.update(e.copy(contentSha256 = sha, lastOpenedAt = System.currentTimeMillis()))
        SaveResult.Saved(sha)
    }

    /**
     * Save as copy: writes [text] to [target] (from ACTION_CREATE_DOCUMENT), and this document
     * from now on is that file, annotations included.
     */
    suspend fun saveAsCopy(id: Long, text: String, target: Uri): SaveResult = withContext(Dispatchers.IO) {
        val e = dao.byId(id) ?: throw OpenFailure("Document $id no longer exists")
        val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(target, readWrite) }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = resolver.openOutputStream(target, "wt") ?: return@withContext SaveResult.NotWritable
        out.use { it.write(bytes) }
        val sha = sha256(bytes)
        dao.byUri(target.toString())?.takeIf { it.id != id }?.let { dao.delete(it.id) }
        e.localPath?.let { File(it).delete() }
        dao.update(
            e.copy(
                uri = target.toString(), displayName = displayName(target), contentSha256 = sha,
                localPath = null, canWrite = true, lastOpenedAt = System.currentTimeMillis(),
            ),
        )
        SaveResult.Saved(sha)
    }

    /** The current text, without touching the row (no hash update, no recents). */
    suspend fun peek(id: Long): String = withContext(Dispatchers.IO) {
        val e = dao.byId(id) ?: throw OpenFailure("Document $id no longer exists")
        decode(e.localPath?.let { File(it).readBytes() } ?: read(Uri.parse(e.uri)))
    }

    /** SPEC.md → Per-document online switch. */
    suspend fun setAllowOnline(id: Long, allow: Boolean) = withContext(Dispatchers.IO) {
        dao.byId(id)?.let { dao.update(it.copy(allowOnlineStt = allow)) }
    }

    suspend fun setReadingOffset(id: Long, offset: Int) = withContext(Dispatchers.IO) { dao.setReadingOffset(id, offset) }

    suspend fun setLanguage(id: Long, language: String?) = withContext(Dispatchers.IO) {
        dao.byId(id)?.let { dao.update(it.copy(languageOverride = language)) }
    }

    private suspend fun record(uri: Uri, persistable: Boolean, canWrite: Boolean): Long {
        val bytes = read(uri)
        val sha = sha256(bytes)
        val name = displayName(uri)
        val existing = dao.byUri(uri.toString())
        val now = System.currentTimeMillis()
        return if (existing != null) {
            // The stored hash is left alone: load() compares it to detect external edits.
            dao.update(existing.copy(displayName = name, lastOpenedAt = now, canWrite = canWrite || existing.canWrite))
            existing.id
        } else {
            check(persistable)
            dao.insert(DocumentEntity(uri = uri.toString(), displayName = name, contentSha256 = sha, lastOpenedAt = now, canWrite = canWrite))
        }
    }

    /** Stores a local copy, identified by hash: the same content opened twice is one document. */
    private suspend fun importBytes(bytes: ByteArray, name: String): Long {
        val sha = sha256(bytes)
        val now = System.currentTimeMillis()
        dao.bySha(sha)?.takeIf { it.localPath != null }?.let {
            dao.update(it.copy(lastOpenedAt = now))
            return it.id
        }
        val file = File(docsDir, "$sha-${safeName(name)}")
        file.writeBytes(bytes)
        return dao.insert(
            DocumentEntity(uri = "local:$sha", displayName = name, contentSha256 = sha, lastOpenedAt = now, localPath = file.absolutePath),
        )
    }

    private fun read(uri: Uri): ByteArray =
        resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw OpenFailure("Cannot read $uri")

    fun displayName(uri: Uri): String =
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document.md"

    companion object {
        private val EXTENSIONS = listOf(".md", ".markdown", ".txt", ".zip")

        /** SPEC.md: octet-stream only when the display name has a text extension. */
        fun acceptable(name: String, type: String?): Boolean = when (type) {
            "text/markdown", "text/x-markdown", "text/plain", "application/zip", "application/x-zip-compressed" -> true
            else -> EXTENSIONS.any { name.lowercase().endsWith(it) }
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** UTF-8, dropping a byte-order mark. */
        fun decode(bytes: ByteArray): String = String(bytes, Charsets.UTF_8).removePrefix(BOM)

        /** U+FEFF written as a char code, so no literal BOM sits in the source. */
        private val BOM = 0xFEFF.toChar().toString()

        /** SPEC.md: named after its first heading, or "Shared text <date>.md". */
        fun nameFor(text: String): String {
            val heading = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("#") }
                ?.trimStart('#')?.trim()?.take(60)
            val base = heading?.takeIf { it.isNotEmpty() }
                ?: "Shared text ${SimpleDateFormat("yyyy-MM-dd HHmm", Locale.ROOT).format(Date())}"
            return "${safeName(base)}.md"
        }

        fun safeName(name: String): String = name.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), "_").take(80)
    }
}
