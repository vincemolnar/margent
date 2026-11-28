package app.margent.core.media

import java.net.URLDecoder
import java.util.Base64

/** Where an image's bytes come from (SPEC.md → Rendered review → Images). */
sealed interface ImageRef {
    /** Bytes carried in the Markdown itself: a `data:` URI or an inline `<svg>`. */
    class Embedded(val bytes: ByteArray, val mime: String) : ImageRef

    /** A path relative to the document, normalised ("figures/a.svg"), never escaping its bundle. */
    data class Local(val path: String) : ImageRef

    /** http(s): not loaded (no network permission); the placeholder shows. */
    data class Remote(val url: String) : ImageRef

    /** Anything else (an absolute path, a broken data URI, a path leaving the bundle). */
    data object Unusable : ImageRef

    companion object {
        /**
         * [src] as written in the Markdown: an image destination, a `<img src>`, or the text
         * of an inline `<svg>` block.
         */
        fun parse(src: String): ImageRef {
            val s = src.trim()
            if (s.startsWith("<svg", ignoreCase = true)) return Embedded(s.toByteArray(Charsets.UTF_8), "image/svg+xml")
            val lower = s.lowercase()
            return when {
                lower.startsWith("data:") -> dataUri(s) ?: Unusable
                lower.startsWith("http://") || lower.startsWith("https://") -> Remote(s)
                SCHEME.containsMatchIn(s) || s.startsWith("/") || s.startsWith("\\") -> Unusable
                else -> normalize(s)?.let(::Local) ?: Unusable
            }
        }

        private val SCHEME = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")

        /** `data:[<mime>][;base64],<data>`; the payload is percent-decoded unless base64. */
        private fun dataUri(s: String): Embedded? {
            val comma = s.indexOf(',')
            if (comma < 0) return null
            val meta = s.substring(5, comma)
            val payload = s.substring(comma + 1)
            val parts = meta.split(';')
            val mime = parts.first().ifBlank { "text/plain" }.lowercase()
            val bytes = try {
                if (parts.any { it.equals("base64", ignoreCase = true) }) {
                    Base64.getMimeDecoder().decode(payload)
                } else {
                    URLDecoder.decode(payload.replace("+", "%2B"), Charsets.UTF_8).toByteArray(Charsets.UTF_8)
                }
            } catch (_: IllegalArgumentException) {
                return null
            }
            return Embedded(bytes, mime)
        }

        /**
         * "./figures/a%20b.svg?x#y" → "figures/a b.svg"; "../x" inside the document's own
         * folder is resolved; a path leaving the document's root → null.
         */
        fun normalize(path: String): String? {
            val bare = path.substringBefore('#').substringBefore('?').replace('\\', '/')
            val decoded = try {
                URLDecoder.decode(bare.replace("+", "%2B"), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                bare
            }
            val out = ArrayList<String>()
            for (part in decoded.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (out.isEmpty()) return null else out.removeAt(out.lastIndex)
                    else -> out += part
                }
            }
            return out.joinToString("/").ifEmpty { null }
        }
    }
}
