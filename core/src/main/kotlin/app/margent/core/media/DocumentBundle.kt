package app.margent.core.media

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A document that arrives as a zip with its images (SPEC.md → Document sources → Zip): unpacked
 * into a folder of its own in app storage, and packed again for "Save as".
 */
object DocumentBundle {
    const val MAX_TOTAL_BYTES = 200L * 1024 * 1024
    const val MAX_ENTRIES = 5_000

    private val MARKDOWN = listOf(".md", ".markdown")

    /** Is this the start of a zip file ("PK\u0003\u0004")? */
    fun isZip(head: ByteArray): Boolean =
        head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()

    /**
     * The document of a zip with these entry [paths]: the only Markdown file; else the
     * shallowest one, preferring README and index, then by name. macOS metadata is ignored.
     */
    fun mainDocument(paths: List<String>): String? = paths
        .filter { p -> MARKDOWN.any { p.lowercase().endsWith(it) } && !p.startsWith("__MACOSX/") && !p.substringAfterLast('/').startsWith("._") }
        .minWithOrNull(
            compareBy<String>({ it.count { c -> c == '/' } })
                .thenBy { if (it.substringAfterLast('/').substringBeforeLast('.').lowercase() in setOf("readme", "index")) 0 else 1 }
                .thenBy { it.lowercase() },
        )

    /**
     * Unpacks the zip read from [input] into [dir] (created) and returns the main document's
     * path relative to [dir]. Entries whose path would leave [dir] are skipped; more than
     * [MAX_ENTRIES] entries or [MAX_TOTAL_BYTES] unpacked bytes fail, as does a zip without
     * Markdown.
     */
    fun unpack(input: InputStream, dir: File): String {
        dir.mkdirs()
        val root = dir.canonicalFile
        val written = ArrayList<String>()
        var total = 0L
        var entries = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (++entries > MAX_ENTRIES) throw IOException("The zip has more than $MAX_ENTRIES entries.")
                if (e.isDirectory) continue
                val rel = ImageRef.normalize(e.name) ?: continue
                val target = File(root, rel).canonicalFile
                if (!target.path.startsWith(root.path + File.separator)) continue
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL_BYTES) throw IOException("The zip unpacks to more than ${MAX_TOTAL_BYTES / (1024 * 1024)} MB.")
                        out.write(buf, 0, n)
                    }
                }
                written += rel
            }
        }
        return mainDocument(written) ?: throw IOException("The zip contains no Markdown file.")
    }

    /**
     * Writes every file under [dir] into a zip on [out], at its path relative to [dir]; files
     * named in [replace] (relative paths) get those bytes instead (the edited document).
     */
    fun pack(dir: File, out: OutputStream, replace: Map<String, ByteArray> = emptyMap()) {
        val root = dir.canonicalFile
        ZipOutputStream(out).use { zip ->
            root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
                val rel = f.relativeTo(root).invariantSeparatorsPath
                zip.putNextEntry(ZipEntry(rel))
                val bytes = replace[rel]
                if (bytes != null) zip.write(bytes) else f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * The file for image path [rel] (as written in the document, relative to the document at
     * [documentPath] inside the bundle [root]), or null when it leaves the bundle or is missing.
     */
    fun resolve(root: File, documentPath: String, rel: String): File? {
        val base = documentPath.substringBeforeLast('/', "")
        val joined = ImageRef.normalize(if (base.isEmpty()) rel else "$base/$rel") ?: return null
        val canonical = root.canonicalFile
        val f = File(canonical, joined).canonicalFile
        return f.takeIf { it.path.startsWith(canonical.path + File.separator) && it.isFile }
    }
}
