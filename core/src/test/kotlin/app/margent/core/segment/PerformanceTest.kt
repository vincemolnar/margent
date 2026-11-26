package app.margent.core.segment

import app.margent.core.testing.Icu4jSegmenter
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * SPEC.md: segmentation and render-model building for a 1 MB source in under 500 ms on a
 * mid-range phone. The JVM number is only indicative; the bound here is loose so that CI does
 * not flake. The measured time is written to build/perf-1mb.txt.
 */
class PerformanceTest {
    @Test
    fun oneMegabyteDocument() {
        val fixtures = File(javaClass.getResource("/fixtures")!!.toURI()).listFiles()!!.filter { it.extension == "md" }
            .joinToString("\n\n") { it.readText().substringAfter("---\n", it.readText()) }
        val sb = StringBuilder()
        while (sb.length < 1_000_000) sb.append(fixtures).append("\n\n")
        val src = sb.toString()
        val builder = DocumentBuilder(Icu4jSegmenter())
        builder.build(src.take(50_000), markdown = true, language = "en") // warm-up
        repeat(3) { builder.build(src, markdown = true, language = "en") } // JIT warm-up
        val parseRuns = (1..5).map {
            val tp = System.nanoTime()
            app.margent.core.parse.MarkdownParser.parse(src)
            (System.nanoTime() - tp) / 1_000_000
        }
        val parseMs = parseRuns.sorted()[2]
        val parsed = app.margent.core.parse.MarkdownParser.parse(src)
        val ti = System.nanoTime()
        val seg = Icu4jSegmenter()
        for (b in parsed.blocks) b.inline?.let { seg.sentenceBreaks(it.text, "en"); seg.words(it.text, "en") }
        val icuMs = (System.nanoTime() - ti) / 1_000_000
        var doc = builder.build(src, markdown = true, language = "en")
        val runs = (1..5).map {
            val t0 = System.nanoTime()
            doc = builder.build(src, markdown = true, language = "en")
            (System.nanoTime() - t0) / 1_000_000
        }
        val ms = runs.sorted()[2]
        File("build/perf-1mb.txt").writeText(
            "${src.length} chars, ${doc.sentences.size} sentences, median total $ms ms (median parse alone $parseMs ms, ICU alone $icuMs ms)\n",
        )
        assertTrue(ms < 5_000, "1 MB took $ms ms")
    }
}
