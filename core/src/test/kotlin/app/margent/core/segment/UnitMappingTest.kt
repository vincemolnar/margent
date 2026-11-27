package app.margent.core.segment

import app.margent.core.model.Atom
import app.margent.core.model.BlockKind
import app.margent.core.model.Document
import app.margent.core.testing.Icu4jSegmenter
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * SPEC.md → Acceptance tests → Unit mapping: for every unit in the fixture corpus, the rendered
 * text of the unit maps back to a source span that contains it, and the raw and rendered
 * views select identical source spans.
 *
 * Corpus: the public synthetic fixtures, 30 generated documents, and any real documents in
 * the gitignored `fixtures-private/` folder at the repository root.
 */
class UnitMappingTest {
    private val builder = DocumentBuilder(Icu4jSegmenter())

    private fun corpus(): List<Pair<String, String>> {
        val public = File(javaClass.getResource("/fixtures")!!.toURI()).listFiles()!!.sortedBy { it.name }
            .map { it.name to it.readText() }
        val private = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "fixtures-private") }.firstOrNull { it.isDirectory }
            ?.listFiles { f -> f.extension in setOf("md", "markdown", "txt") }?.sortedBy { it.name }
            ?.map { "private/${it.name}" to it.readText() }.orEmpty()
        val generated = (1..30).map { seed -> "generated-$seed.md" to Generator(seed).document() }
        return public + private + generated
    }

    @Test
    fun corpusHasAtLeastThirtyDocuments() {
        assertTrue(corpus().size >= 30)
    }

    @Test
    fun everyUnitsRenderedTextMapsIntoItsSourceSpan() {
        for ((name, src) in corpus()) {
            val markdown = !name.endsWith(".txt")
            for (lang in listOf("en", "hu")) {
                val doc = builder.build(src, markdown, lang)
                try {
                    check(doc)
                } catch (e: AssertionError) {
                    fail("$name ($lang): ${e.message}")
                }
            }
        }
    }

    private fun check(doc: Document) {
        val src = doc.source
        var prevEnd = 0
        for ((i, s) in doc.sentences.withIndex()) {
            val text = src.substring(s.start, s.end)
            assertTrue(s.start < s.end, "sentence $i is empty")
            assertTrue(s.start >= prevEnd, "sentence $i [${s.start},${s.end}) overlaps the previous one ending at $prevEnd")
            assertTrue(!text.first().isWhitespace() && !text.last().isWhitespace(), "sentence $i has outer whitespace: '$text'")
            val block = doc.blocks[s.blockIndex]
            assertTrue(block.source.covers(s.span), "sentence $i '$text' leaves its block ${block.source}")
            var wPrev = s.start
            for (w in s.words) {
                assertTrue(w.start < w.end, "empty word in sentence $i")
                assertTrue(w.start >= wPrev && w.end <= s.end, "word [${w.start},${w.end}) outside or overlapping in sentence $i '$text'")
                wPrev = w.end
            }
            val inline = block.inline
            if (inline != null && block.kind == BlockKind.PROSE || block.kind == BlockKind.HEADING) {
                val map = inline!!.map
                val r0 = map.toRendered(s.start)
                val r1 = map.toRendered(s.end).coerceAtLeast(r0)
                // Math renders converted text (ℓ for \ell), so its characters are not in the source.
                val math = inline.atoms.filter { it.kind == Atom.Kind.MATH }.map { it.rendered }
                val rendered = (r0 until r1).filter { r -> math.none { r >= it.start && r < it.end } }
                    .map { inline.text[it] }.joinToString("")
                assertSubsequence(rendered, text, "sentence $i")
            }
            prevEnd = s.end
        }
        // Rendered view = raw view minus front matter, same spans, same order.
        val raw = doc.sentencesFor(raw = true).filter { !it.rawOnly }
        assertTrue(raw == doc.sentencesFor(raw = false), "raw and rendered views differ outside front matter")
        // No prose text is lost between sentences.
        for (block in doc.blocks.filter { it.kind == BlockKind.PROSE }) {
            val inline = block.inline!!
            for ((r, c) in inline.text.withIndex()) {
                if (!c.isLetterOrDigit()) continue
                val s = inline.map.toSource(r)
                assertTrue(doc.sentences.any { s >= it.start && s < it.end }, "letter '$c' at source $s is in no sentence")
            }
        }
    }

    /** Every visible rendered character appears in [source], in order. */
    private fun assertSubsequence(rendered: String, source: String, what: String) {
        var j = 0
        for (c in rendered) {
            if (c == ' ' || c == '\n' || c == '￼') continue // soft/hard breaks and image placeholders
            val k = source.indexOf(c, j)
            assertTrue(k >= 0, "$what: rendered '$rendered' is not inside source '$source' (missing '$c')")
            j = k + 1
        }
    }

    /** Deterministic Markdown documents mixing every element type, in English and Hungarian. */
    private class Generator(seed: Int) {
        private val rnd = Random(seed)
        private fun <T> pick(xs: List<T>) = xs[rnd.nextInt(xs.size)]

        private val sentencesEn = listOf(
            "The rollout starts in March.", "See Fig. 2, e.g. the left panel.", "It works, i.e. mostly.",
            "Version v2.0.1 fixes it.", "Pi is 3.14 here.", "Ask Dr. Who about No. 5.", "Why not?", "Great!",
            "Use `npm run build` first.", "Read [the guide](https://x.y/guide) now.", "Visit https://example.com/a.b today.",
            "This is **very** important.", "It is *slightly* odd.", "An ~~old~~ new idea.", "Emoji 🎉 work too.",
        )
        private val sentencesHu = listOf(
            "A levél 2026. november 26-án érkezett.", "Ld. a 3. fejezetet, pl. a 2. ábrát.", "Ez kb. 30%-kal jobb.",
            "Az ún. gyorsítótár működik.", "Ő is így látta.", "Ez **fontos** rész.", "Lásd a `beállítás.yaml` fájlt.",
            "Kérdés: miért?", "Köszönöm!", "A Kft. és a Zrt. érintett.",
        )

        private fun sentence() = pick(if (rnd.nextBoolean()) sentencesEn else sentencesHu)
        private fun para() = (1..rnd.nextInt(1, 5)).joinToString(if (rnd.nextInt(4) == 0) "\n" else " ") { sentence() }

        private fun block(): String = when (rnd.nextInt(10)) {
            0 -> "#".repeat(rnd.nextInt(1, 4)) + " " + sentence().trimEnd('.', '!', '?')
            1 -> (1..rnd.nextInt(1, 4)).joinToString("\n") { "- " + para() }
            2 -> (1..rnd.nextInt(1, 4)).joinToString("\n") { "> " + sentence() }
            3 -> "```\n" + (1..rnd.nextInt(1, 4)).joinToString("\n") { "line $it = $it" } + "\n```"
            4 -> {
                val rows = rnd.nextInt(1, 12)
                "| A | B |\n|---|---|\n" + (1..rows).joinToString("\n") { "| a$it | ${sentence()} |" }
            }
            5 -> "![image $rnd](pic.png)"
            6 -> para() + "  \n" + para()
            else -> para()
        }

        fun document(): String {
            val front = if (rnd.nextInt(4) == 0) "---\ntitle: Generated\n---\n" else ""
            return front + (1..rnd.nextInt(3, 12)).joinToString("\n\n") { block() } + "\n"
        }
    }
}
