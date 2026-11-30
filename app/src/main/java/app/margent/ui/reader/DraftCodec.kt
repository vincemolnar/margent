package app.margent.ui.reader

import app.margent.core.model.AnnotationTarget
import app.margent.core.model.UnitKind
import app.margent.data.Clip
import app.margent.data.DraftStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A note draft as stored by [DraftStore]: everything but the live partial transcript. */
class StoredNote(
    val id: String,
    val target: AnnotationTarget,
    val kindLabel: String,
    val existingId: String?,
    val text: String,
    val language: String,
    val clips: List<Clip>,
)

/** [NoteDraft] ↔ JSON for crash recovery (SPEC.md → Crash safety). */
object DraftCodec {
    fun encode(d: NoteDraft, clipFile: (Clip) -> File): JSONObject = JSONObject().apply {
        put("version", 1)
        put("id", d.id)
        put("kindLabel", d.kindLabel)
        put("existingId", d.existing?.id ?: JSONObject.NULL)
        put("text", d.text)
        put("language", d.language)
        put(
            "target",
            JSONObject().apply {
                put("unitKind", d.target.unitKind.name)
                put("start", d.target.start)
                put("end", d.target.end)
                put("exact", d.target.exact)
                put("prefix", d.target.prefix)
                put("suffix", d.target.suffix)
            },
        )
        put("clips", JSONArray().apply { d.clips.forEach { put(clip(it)) } })
        put(DraftStore.CLIP_PATHS, JSONArray().apply { d.clips.forEach { put(clipFile(it).absolutePath) } })
    }

    fun decode(o: JSONObject): StoredNote? = runCatching {
        val t = o.getJSONObject("target")
        val clips = o.optJSONArray("clips") ?: JSONArray()
        StoredNote(
            id = o.getString("id"),
            target = AnnotationTarget(
                UnitKind.valueOf(t.getString("unitKind")), t.getInt("start"), t.getInt("end"),
                t.getString("exact"), t.getString("prefix"), t.getString("suffix"),
            ),
            kindLabel = o.optString("kindLabel", "Sentence"),
            existingId = if (o.isNull("existingId")) null else o.getString("existingId"),
            text = o.getString("text"),
            language = o.getString("language"),
            clips = (0 until clips.length()).map { clip(clips.getJSONObject(it)) },
        )
    }.getOrNull()

    private fun clip(c: Clip) = JSONObject().apply {
        put("id", c.id)
        put("annotationId", c.annotationId)
        put("fileName", c.fileName)
        put("durationMs", c.durationMs)
        put("transcript", c.transcript)
        put("language", c.language)
        put("level", c.level)
        put("transcriptStatus", c.transcriptStatus)
        put("createdAt", c.createdAt)
        put("position", c.position)
    }

    private fun clip(o: JSONObject) = Clip(
        id = o.getString("id"),
        annotationId = o.getString("annotationId"),
        fileName = o.getString("fileName"),
        durationMs = o.getLong("durationMs"),
        transcript = o.optString("transcript"),
        language = o.getString("language"),
        level = o.optString("level", "L1"),
        transcriptStatus = o.optString("transcriptStatus", "DONE"),
        createdAt = o.optLong("createdAt"),
        position = o.optInt("position"),
    )
}
