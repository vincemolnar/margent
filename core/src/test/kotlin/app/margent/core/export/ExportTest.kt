package app.margent.core.export

import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationTarget
import app.margent.core.model.UnitKind
import app.margent.core.segment.DocumentBuilder
import app.margent.core.testing.Icu4jSegmenter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun ann(src: String, exact: String, text: String, kind: UnitKind = UnitKind.SENTENCE, id: String = "5b0e6a0c-1d1f-4c55-9a7e-3f0c2b1d9e10", modified: Long = 2_000): Annotation {
    val s = src.indexOf(exact)
    require(s >= 0) { "'$exact' not in source" }
    return Annotation(id, AnnotationTarget.of(src, kind, s, s + exact.length), text, "hu", AnchorStatus.ANCHORED, 1_000, modified)
}

class ExportTest {
    private val zone = ZoneOffset.ofHours(1)
    private val src = "# Jegyzet 🎉\n\nAz első mondat. Ő is látta 👍 a kétértelmű részt. Vége.\n"

    private fun collection(annotations: List<Annotation>, clips: List<ExportClip> = emptyList()) =
        Exporter.collection(src, "review-notes.md", "hu", "1.0", annotations, clips, ExportOptions(), 3_000, zone)

    /**
     * SPEC.md → Acceptance tests → Export: code-point offsets into document.md reproduce each
     * `exact` for text with emoji and Hungarian accents.
     */
    @Test
    fun codePointOffsetsReproduceExact() {
        val a = ann(src, "Ő is látta 👍 a kétértelmű részt.", "Kétértelmű.")
        val w = ann(src, "kétértelmű", "Szó.", UnitKind.WORD, id = "6b0e6a0c-1d1f-4c55-9a7e-3f0c2b1d9e10")
        val c = collection(listOf(a, w))
        for (item in c.items) {
            val pos = item.target.selector.filterIsInstance<Selector.Position>().single()
            val quote = item.target.selector.filterIsInstance<Selector.Quote>().single()
            val cps = src.codePoints().toArray()
            val viaCodePoints = String(cps, pos.start, pos.end - pos.start)
            assertEquals(quote.exact, viaCodePoints)
            assertTrue(quote.prefix.codePointCount(0, quote.prefix.length) <= 32)
        }
        assertEquals(src.codePointCount(0, src.length), c.document.lengthCodePoints)
        assertTrue(c.document.lengthCodePoints < src.length, "emoji take two UTF-16 units each")
    }

    @Test
    fun itemsAreSortedAndOrphansComeLastWithoutPosition() {
        val first = ann(src, "Az első mondat.", "a", id = "00000000-0000-0000-0000-000000000002")
        val second = ann(src, "Vége.", "b", id = "00000000-0000-0000-0000-000000000001")
        val orphan = ann(src, "Az első", "c", id = "00000000-0000-0000-0000-000000000003").copy(status = AnchorStatus.ORPHANED)
        val c = collection(listOf(second, orphan, first))
        assertEquals(listOf("anchored", "anchored", "orphaned"), c.items.map { it.status })
        assertEquals("urn:uuid:00000000-0000-0000-0000-000000000002", c.items[0].id)
        assertTrue(c.items[2].target.selector.none { it is Selector.Position })
        assertEquals(3, Exporter.collection(src, "x.md", "hu", "1.0", listOf(first, second, orphan), emptyList(), ExportOptions(includeOrphaned = false), 0, zone).items.size + 1)
    }

    /** SPEC.md → Acceptance tests → Export: annotations.json validates against the JSON Schema in the repo. */
    @Test
    fun annotationsJsonValidatesAgainstTheSchema() {
        val clip = ExportClip("c1", "5b0e6a0c-1d1f-4c55-9a7e-3f0c2b1d9e10", 7_400, "ez a mondat kétértelmű", "hu", "done", 0)
        val c = collection(listOf(ann(src, "Az első mondat.", "Ez a mondat kétértelmű.")), listOf(clip))
        val text = Exporter.json.encodeToString(AnnotationCollection.serializer(), c)
        val schemaFile = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/margent-export-1.schema.json") }.first { it.exists() }
        val errors = MiniSchema.validate(Json.parseToJsonElement(schemaFile.readText()), Json.parseToJsonElement(text))
        assertEquals(emptyList(), errors, text)
        assertTrue("\"@context\": \"http://www.w3.org/ns/anno.jsonld\"" in text)
        assertTrue("\"type\": \"TextPositionSelector\"" in text && "\"type\": \"Sound\"" in text, text)
        assertTrue("\"duration\": 7.4" in text, text)
    }

    @Test
    fun zipRoundTripReproducesAnnotationsAndAudioBytes() {
        val a = ann(src, "Ő is látta 👍 a kétértelmű részt.", "Kétértelmű.")
        val clip = ExportClip("c1", a.id, 7_400, "ez kétértelmű", "hu", "done", 0)
        val audio = ByteArray(1000) { (it * 7).toByte() }
        val c = collection(listOf(a), listOf(clip))
        val out = ByteArrayOutputStream()
        Exporter.writeZip(out, c, src, listOf(clip), ExportOptions()) { audio }
        val bundle = Importer.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(src, bundle.snapshot)
        val imported = Importer.annotations(bundle, src).single()
        assertEquals(a.copy(createdAt = 1_000, modifiedAt = 2_000), imported.annotation)
        val clips = Importer.clips(bundle)
        assertEquals("c1", clips.single().id)
        assertContentEquals(audio, clips.single().bytes, "audio is byte-identical")
    }

    @Test
    fun importReAnchorsWhenTheTargetDiffers() {
        val a = ann(src, "Ő is látta 👍 a kétértelmű részt.", "Kétértelmű.")
        val out = ByteArrayOutputStream()
        Exporter.writeZip(out, collection(listOf(a)), src, emptyList(), ExportOptions()) { null }
        val changed = "# Új bevezető\n\nEgy új bekezdés.\n\n" + src
        val imported = Importer.annotations(Importer.read(ByteArrayInputStream(out.toByteArray())), changed).single()
        assertEquals(a.target.exact, changed.substring(imported.annotation.target.start, imported.annotation.target.end))
    }

    @Test
    fun unknownMajorVersionIsRefused() {
        Importer.checkFormat("margent-export/1")
        assertFailsWith<ImportError> { Importer.checkFormat("margent-export/2") }
        assertFailsWith<ImportError> { Importer.checkFormat("something-else/1") }
    }

    @Test
    fun mergeKeepsTheLaterModification() {
        val old = ann(src, "Vége.", "old", modified = 5_000)
        val newer = old.copy(text = "newer", modifiedAt = 6_000)
        val older = old.copy(text = "older", modifiedAt = 4_000)
        val fresh = ann(src, "Az első mondat.", "new", id = "00000000-0000-0000-0000-00000000000f")
        assertEquals(MergeResult(listOf(newer, fresh), 1, 1, 0), Importer.merge(listOf(old), listOf(newer, fresh)))
        assertEquals(0, Importer.merge(listOf(old), listOf(older)).upsert.size)
    }

    @Test
    fun zipNameFollowsTheLayout() {
        assertEquals("margent-review-notes-19700101-0100.zip", Exporter.zipName("review notes.md", 0, zone))
    }
}

class ReviewTest {
    private val builder = DocumentBuilder(Icu4jSegmenter())
    private val src = "The rollout starts in March. Every team migrates in one weekend. Support stays on call.\n\n" +
        "| A | B |\n|---|---|\n| 1 | 2 |\n"

    @Test
    fun specExampleInlineNote() {
        val doc = builder.build(src, true, "en")
        val a = ann(src, "Every team migrates in one weekend.", "Unrealistic; stage it by team.")
        val out = Review.annotated(doc, "plan.md", "2026-11-26T22:10:00+01:00", listOf(a), emptyMap(), "Revise per these notes; change nothing else.")
        assertTrue(out.startsWith("---\nmargent: review/1\ndocument: plan.md\nsha256: ${Exporter.sha256(src.toByteArray())}\n"), out)
        assertTrue("> Instruction: Revise per these notes; change nothing else." in out, out)
        assertTrue(
            "The rollout starts in March. {==Every team migrates in one weekend.==}{>>Unrealistic; stage it by team.<<} Support stays on call." in out,
            out,
        )
    }

    @Test
    fun rangeNotesInlineWithinAParagraphListedAcrossBlocks() {
        val doc = builder.build(src, true, "en")
        val inPara = ann(src, "The rollout starts in March. Every team migrates in one weekend.", "Two claims.", id = "00000000-0000-0000-0000-000000000011")
        val start = src.indexOf("Support stays")
        val across = Annotation(
            "00000000-0000-0000-0000-000000000012",
            AnnotationTarget.of(src, UnitKind.SENTENCE, start, src.trimEnd().length),
            "Merge these.", "en", AnchorStatus.ANCHORED, 0, 0,
        )
        val out = Review.annotated(doc, "plan.md", "t", listOf(inPara, across), emptyMap(), null)
        assertTrue("{==The rollout starts in March. Every team migrates in one weekend.==}{>>Two claims.<<}" in out, out)
        assertTrue("- Passage, lines 1–5, from “Support stays on call.” to “| 1 | 2 |”: Merge these." in out, out)
        assertTrue("{==Support" !in out, out)
    }

    @Test
    fun wordInsideANotedSentence() {
        val doc = builder.build(src, true, "en")
        val s = ann(src, "Every team migrates in one weekend.", "Stage it.", id = "00000000-0000-0000-0000-000000000001")
        val w = ann(src, "weekend", "Which one?", UnitKind.WORD, id = "00000000-0000-0000-0000-000000000002")
        val out = Review.annotated(doc, "plan.md", "t", listOf(s, w), emptyMap(), null)
        assertTrue("Every team migrates in one {==weekend==}{>>Which one?<<}.{>>(sentence) Stage it.<<} Support" in out, out)
    }

    @Test
    fun blockNotesVoiceAndDetached() {
        val doc = builder.build(src, true, "en")
        val table = doc.sentences.first { it.kind == app.margent.core.model.Sentence.Kind.TABLE_ROW }
        val t = Annotation("00000000-0000-0000-0000-000000000003", AnnotationTarget.of(src, UnitKind.SENTENCE, table.start, table.end), "Add totals.", "en", AnchorStatus.ANCHORED, 0, 0)
        val v = ann(src, "Support stays on call.", "", id = "00000000-0000-0000-0000-000000000004")
        val d = ann(src, "The rollout starts in March.", "Gone.", id = "00000000-0000-0000-0000-000000000005").copy(status = AnchorStatus.ORPHANED)
        val out = Review.annotated(doc, "plan.md", "t", listOf(t, v, d), mapOf(v.id to Review.Voice(transcribed = false, pending = true)), null)
        assertTrue("## Notes on blocks\n\n- Table, line 3, starting “| A | B |”: Add totals." in out, out)
        assertTrue("{==Support stays on call.==}{>>(voice note, not transcribed; audio in the bundle)<<}" in out, out)
        assertTrue("## Detached notes\n\n- “The rollout starts in March.”: Gone." in out, out)
        assertFalse("{==| A" in out, "no inline markup inside a table")
    }

    @Test
    fun criticMarkupInTheSourceIsDetected() {
        assertTrue(Review.sourceHasCriticMarkup("Already {==marked==}{>>x<<}."))
        assertFalse(Review.sourceHasCriticMarkup("Plain {text} and == signs."))
    }

    @Test
    fun notesOnlyListsQuoteAndNote() {
        val a = ann(src, "Every team migrates in one weekend.", "Stage it.")
        val out = Review.notesOnly(src, "plan.md", "t", listOf(a), emptyMap(), null)
        assertTrue("1. (line 1) “Every team migrates in one weekend.”\n   Stage it." in out, out)
    }
}

/** The JSON Schema subset the export schema uses: type, required, properties, items, const, enum, pattern, minimum. */
object MiniSchema {
    fun validate(schema: JsonElement, value: JsonElement, path: String = "$"): List<String> {
        val s = schema as? JsonObject ?: return emptyList()
        val errors = ArrayList<String>()
        s["const"]?.let { if (it != value) errors += "$path: expected const $it, got $value" }
        s["enum"]?.let { e -> if ((e as JsonArray).none { it == value }) errors += "$path: $value not in $e" }
        (s["type"] as? JsonPrimitive)?.content?.let { t ->
            val ok = when (t) {
                "object" -> value is JsonObject
                "array" -> value is JsonArray
                "string" -> value is JsonPrimitive && value.isString
                "integer" -> value is JsonPrimitive && !value.isString && value.longOrNull != null
                "number" -> value is JsonPrimitive && !value.isString && value.doubleOrNull != null
                "boolean" -> value is JsonPrimitive && value.booleanOrNull != null
                else -> true
            }
            if (!ok) errors += "$path: not a $t"
        }
        (s["pattern"] as? JsonPrimitive)?.content?.let { p ->
            val str = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (str != null && !Regex(p).containsMatchIn(str)) errors += "$path: '$str' does not match $p"
        }
        (s["minimum"] as? JsonPrimitive)?.doubleOrNull?.let { m ->
            val v = (value as? JsonPrimitive)?.doubleOrNull
            if (v != null && v < m) errors += "$path: $v < $m"
        }
        if (value is JsonObject) {
            (s["required"] as? JsonArray)?.forEach { r ->
                val k = (r as JsonPrimitive).content
                if (k !in value) errors += "$path: missing $k"
            }
            (s["properties"] as? JsonObject)?.forEach { (k, sub) -> value[k]?.let { if (it !is JsonNull) errors += validate(sub, it, "$path.$k") } }
        }
        if (value is JsonArray) s["items"]?.let { sub -> value.forEachIndexed { i, v -> errors += validate(sub, v, "$path[$i]") } }
        return errors
    }
}
