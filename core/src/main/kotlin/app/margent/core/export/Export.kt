package app.margent.core.export

import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.UnitKind
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** UTF-16 ↔ Unicode code point offsets (SPEC.md → Export format: offsets count code points). */
object CodePoints {
    fun fromUtf16(text: String, utf16: Int): Int = text.codePointCount(0, utf16.coerceIn(0, text.length))

    fun toUtf16(text: String, codePoints: Int): Int = text.offsetByCodePoints(0, codePoints.coerceIn(0, text.codePointCount(0, text.length)))

    fun length(text: String): Int = text.codePointCount(0, text.length)
}

// ── W3C Web Annotation subset (SPEC.md → annotations.json) ─────────────────────

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AnnotationCollection(
    @SerialName("@context") @EncodeDefault val context: String = "http://www.w3.org/ns/anno.jsonld",
    @EncodeDefault val type: String = "AnnotationCollection",
    val generator: Generator,
    val generated: String,
    val document: ExportedDocument,
    val items: List<Item>,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Generator(
    @EncodeDefault val name: String = "Margent",
    val version: String,
    @EncodeDefault val format: String = FORMAT,
)

@Serializable
data class ExportedDocument(
    val file: String,
    val originalName: String,
    val format: String,
    val sha256: String,
    val lengthCodePoints: Int,
    val language: String,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Item(
    val id: String,
    @EncodeDefault val type: String = "Annotation",
    val created: String,
    val modified: String,
    val status: String,
    val target: Target,
    val body: List<Body>,
)

@Serializable
data class Target(val source: String, val unit: String, val selector: List<Selector>)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed class Selector {
    @Serializable
    @SerialName("TextPositionSelector")
    data class Position(val start: Int, val end: Int) : Selector()

    @Serializable
    @SerialName("TextQuoteSelector")
    data class Quote(val exact: String, val prefix: String, val suffix: String) : Selector()
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed class Body {
    @Serializable
    @SerialName("TextualBody")
    data class Text(
        val value: String,
        val language: String,
        @EncodeDefault val format: String = "text/plain",
    ) : Body()

    /**
     * An audio clip. `transcript` and `transcriptStatus` are Margent extensions;
     * `transcriptStatus` is "done", "pending" (not transcribed yet) or "failed".
     */
    @Serializable
    @SerialName("Sound")
    data class Sound(
        val id: String,
        @EncodeDefault val format: String = "audio/mp4",
        val duration: Double,
        val transcript: String,
        val language: String,
        val transcriptStatus: String = "done",
    ) : Body()
}

const val FORMAT = "margent-export/1"
const val FORMAT_MAJOR = 1

/** A voice clip as export sees it; its bytes come from the app. */
data class ExportClip(
    val id: String,
    val annotationId: String,
    val durationMs: Long,
    val transcript: String,
    val language: String,
    /** "done", "pending" or "failed". */
    val transcriptStatus: String,
    val position: Int,
) {
    val path: String get() = "audio/$annotationId/$id.m4a"
}

data class ExportOptions(
    val includeSnapshot: Boolean = true,
    val includeAudio: Boolean = true,
    val includeOrphaned: Boolean = true,
    /** The document's images at their relative paths (SPEC.md → Export format). */
    val includeImages: Boolean = true,
    /** `document.diff.md`: the in-app edits since first opening, in CriticMarkup (SPEC.md → Edit tracking). */
    val includeEdits: Boolean = true,
)

object Exporter {
    val json = Json {
        prettyPrint = true
        encodeDefaults = false
        explicitNulls = false
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun iso(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    /** `document.md` with the original extension kept. */
    fun snapshotName(originalName: String): String {
        val ext = originalName.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 8 } ?: "md"
        return "document.$ext"
    }

    /** Up to [n] code points before [utf16] / after [utf16]. */
    private fun prefixCp(text: String, utf16: Int, n: Int = 32): String {
        val cp = CodePoints.fromUtf16(text, utf16)
        return text.substring(CodePoints.toUtf16(text, (cp - n).coerceAtLeast(0)), utf16)
    }

    private fun suffixCp(text: String, utf16: Int, n: Int = 32): String {
        val cp = CodePoints.fromUtf16(text, utf16)
        return text.substring(utf16, CodePoints.toUtf16(text, cp + n))
    }

    fun collection(
        source: String,
        originalName: String,
        language: String,
        appVersion: String,
        annotations: List<Annotation>,
        clips: List<ExportClip>,
        options: ExportOptions,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): AnnotationCollection {
        val file = snapshotName(originalName)
        val anchored = annotations.filter { it.status == AnchorStatus.ANCHORED }.sortedWith(compareBy({ it.target.start }, { it.target.end }))
        val orphaned = if (options.includeOrphaned) annotations.filter { it.status == AnchorStatus.ORPHANED }.sortedBy { it.createdAt } else emptyList()
        val items = (anchored + orphaned).map { a ->
            val t = a.target
            val selectors = buildList {
                if (a.status == AnchorStatus.ANCHORED) {
                    add(Selector.Position(CodePoints.fromUtf16(source, t.start), CodePoints.fromUtf16(source, t.end)))
                    add(Selector.Quote(t.exact, prefixCp(source, t.start), suffixCp(source, t.end)))
                } else {
                    add(Selector.Quote(t.exact, t.prefix, t.suffix))
                }
            }
            val body = buildList<Body> {
                if (a.text.isNotBlank()) add(Body.Text(a.text, a.language))
                if (options.includeAudio) {
                    for (c in clips.filter { it.annotationId == a.id }.sortedBy { it.position }) {
                        add(Body.Sound(c.path, duration = c.durationMs / 1000.0, transcript = c.transcript, language = c.language, transcriptStatus = c.transcriptStatus))
                    }
                }
            }
            Item(
                id = "urn:uuid:${a.id}",
                created = iso(a.createdAt, zone),
                modified = iso(a.modifiedAt, zone),
                status = if (a.status == AnchorStatus.ANCHORED) "anchored" else "orphaned",
                target = Target(file, if (t.unitKind == UnitKind.WORD) "word" else "sentence", selectors),
                body = body,
            )
        }
        return AnnotationCollection(
            generator = Generator(version = appVersion),
            generated = iso(nowMillis, zone),
            document = ExportedDocument(
                file = file,
                originalName = originalName,
                format = if (file.endsWith(".txt")) "text/plain" else "text/markdown",
                sha256 = sha256(source.toByteArray(Charsets.UTF_8)),
                lengthCodePoints = CodePoints.length(source),
                language = language,
            ),
            items = items,
        )
    }

    /** `margent-<docname>-<yyyyMMdd-HHmm>.zip` (SPEC.md → Zip layout). */
    fun zipName(originalName: String, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val base = originalName.substringBeforeLast('.').replace(Regex("""[^\p{L}\p{N}._-]+"""), "-").trim('-').ifEmpty { "document" }
        val stamp = OffsetDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
        return "margent-$base-$stamp.zip"
    }

    /**
     * Writes the zip: annotations.json, the document snapshot, each clip's audio from
     * [audio] (null when a clip's file is missing), and [images] (path relative to the
     * snapshot → bytes) when the options include them.
     */
    fun writeZip(
        out: OutputStream,
        collection: AnnotationCollection,
        source: String,
        clips: List<ExportClip>,
        options: ExportOptions,
        images: Map<String, ByteArray> = emptyMap(),
        /** Further files at the zip's top level (the annotated review, the edits diff), written with the snapshot. */
        extras: Map<String, ByteArray> = emptyMap(),
        audio: (ExportClip) -> ByteArray?,
    ) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("annotations.json"))
            zip.write(json.encodeToString(AnnotationCollection.serializer(), collection).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (options.includeSnapshot) {
                zip.putNextEntry(ZipEntry(collection.document.file))
                zip.write(source.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            if (options.includeAudio) {
                val exported = collection.items.map { it.id.removePrefix("urn:uuid:") }.toSet()
                for (c in clips) {
                    if (c.annotationId !in exported) continue
                    val bytes = audio(c) ?: continue
                    zip.putNextEntry(ZipEntry(c.path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            if (options.includeSnapshot) {
                for ((name, bytes) in extras) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            if (options.includeImages && options.includeSnapshot) {
                val reserved = setOf("annotations.json", collection.document.file)
                for ((path, bytes) in images.toSortedMap()) {
                    val safe = app.margent.core.media.ImageRef.normalize(path) ?: continue
                    if (safe in reserved || safe.startsWith("audio/")) continue
                    zip.putNextEntry(ZipEntry(safe))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
    }
}
