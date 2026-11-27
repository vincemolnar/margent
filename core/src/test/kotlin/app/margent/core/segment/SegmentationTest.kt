package app.margent.core.segment

import app.margent.core.model.Document
import app.margent.core.model.Sentence
import app.margent.core.testing.Icu4jSegmenter
import kotlin.test.Test
import kotlin.test.assertEquals

class SegmentationTest {
    private val builder = DocumentBuilder(Icu4jSegmenter())

    private fun doc(src: String, lang: String? = null, markdown: Boolean = true): Document = builder.build(src, markdown, lang)

    private fun sentences(src: String, lang: String? = null) = doc(src, lang).let { d -> d.sentences.map { d.source.substring(it.start, it.end) } }

    private fun words(src: String, lang: String? = null, sentence: Int = 0) =
        doc(src, lang).let { d -> d.sentences[sentence].words.map { d.source.substring(it.start, it.end) } }

    // ── SPEC.md → Acceptance tests → Segmentation fixtures ──

    @Test
    fun hungarianDateIsOneSentence() {
        // At the start of a Markdown line "2026." is an ordered-list marker (CommonMark allows
        // up to nine digits), so the fixture is checked as plain text and mid-paragraph.
        val src = "2026. november 26-án érkezett."
        val plain = doc(src, "hu", markdown = false)
        assertEquals(listOf(src), plain.sentences.map { src.substring(it.start, it.end) })
        assertEquals(listOf("A levél 2026. november 26-án érkezett."), sentences("A levél 2026. november 26-án érkezett.", "hu"))
    }

    @Test
    fun hungarianAbbreviationsAndOrdinalsAreOneSentence() {
        assertEquals(listOf("Ld. a 3. fejezetet, pl. a 2. ábrát."), sentences("Ld. a 3. fejezetet, pl. a 2. ábrát.", "hu"))
    }

    @Test
    fun englishAbbreviationsDoNotSplit() {
        assertEquals(
            listOf("See Fig. 2, e.g. the left panel.", "Then stop."),
            sentences("See Fig. 2, e.g. the left panel. Then stop.", "en"),
        )
    }

    @Test
    fun urlAndVersionNeverSplit() {
        val src = "Get v2.0.1 from https://example.com/a.b/c. Then run it."
        assertEquals(listOf("Get v2.0.1 from https://example.com/a.b/c.", "Then run it."), sentences(src, "en"))
    }

    // ── Post-pass rules ──

    @Test
    fun hungarianOrdinalBeforeMonthName() {
        assertEquals(listOf("Ülés 2026. November 3-án lesz."), sentences("Ülés 2026. November 3-án lesz.", "hu"))
    }

    @Test
    fun ordinaryHungarianSentenceEndStillBreaks() {
        assertEquals(listOf("Ez az első.", "Ez a második."), sentences("Ez az első. Ez a második.", "hu"))
    }

    @Test
    fun noBreakInsideInlineCode() {
        assertEquals(listOf("Call `a. B()` now.", "Done."), sentences("Call `a. B()` now. Done.", "en"))
    }

    @Test
    fun noBreakInsideLinkText() {
        assertEquals(
            listOf("Read [the guide. It helps](http://x.y) today.", "Then go."),
            sentences("Read [the guide. It helps](http://x.y) today. Then go.", "en"),
        )
    }

    @Test
    fun hardLineBreakDoesNotEndASentence() {
        assertEquals(listOf("one line  \nand the next."), sentences("one line  \nand the next.", "en"))
        assertEquals(listOf("one line\\\nand the next."), sentences("one line\\\nand the next.", "en"))
    }

    @Test
    fun blankLineAlwaysEndsASentence() {
        assertEquals(listOf("No full stop", "New paragraph."), sentences("No full stop\n\nNew paragraph.", "en"))
    }

    @Test
    fun softBreakJoinsLines() {
        assertEquals(listOf("A sentence\nthat wraps.", "Next."), sentences("A sentence\nthat wraps. Next.", "en"))
    }

    // ── Words ──

    @Test
    fun wordsSkipPunctuationAndKeepHyphenatedCompounds() {
        assertEquals(listOf("A", "well-known", "26-án", "fact"), words("A well-known, 26-án fact!", "hu"))
    }

    @Test
    fun inlineCodeAutolinkAndImageAreOneWordEach() {
        assertEquals(
            listOf("Use", "foo bar", "at", "https://x.y/z", "or", "![i](p.png)"),
            words("Use `foo bar` at https://x.y/z or ![i](p.png).", "en"),
        )
    }

    @Test
    fun linkTextGivesOrdinaryWords() {
        assertEquals(listOf("See", "the", "docs", "now"), words("See [the docs](http://x) now.", "en"))
    }

    @Test
    fun wordsExcludeMarkupButSentencesIncludeIt() {
        assertEquals(listOf("Very", "bold", "text"), words("Very **bold** text.", "en"))
        assertEquals(listOf("**Bold** start.", "Next *one.*"), sentences("**Bold** start. Next *one.*", "en"))
    }

    @Test
    fun escapesStayWithTheirCharacter() {
        assertEquals(listOf("Term", "escaped", "stars"), words("""Term \*escaped\* stars.""", "en"))
    }

    @Test
    fun percentHyphenSuffixIsOneWord() {
        assertEquals(listOf("Ez", "30%-kal", "jobb"), words("Ez 30%-kal jobb.", "hu"))
    }

    @Test
    fun noIsAnAbbreviationOnlyBeforeANumber() {
        assertEquals(listOf("See No. 5 here."), sentences("See No. 5 here.", "en"))
        assertEquals(listOf("Yes.", "No.", "Maybe."), sentences("Yes. No. Maybe.", "en"))
    }

    @Test
    fun etcAndStbEndASentenceBeforeACapital() {
        assertEquals(listOf("Alma, körte stb.", "A Kft. is."), sentences("Alma, körte stb. A Kft. is.", "hu"))
        assertEquals(listOf("Alma, körte stb. is kell."), sentences("Alma, körte stb. is kell.", "hu"))
        assertEquals(listOf("Apples, pears etc.", "Then stop."), sentences("Apples, pears etc. Then stop.", "en"))
    }

    @Test
    fun germanAbbreviationsAndDates() {
        assertEquals(
            listOf("Das ist z. B. ein Test.", "Dr. Müller kam am 3. Oktober.", "Vgl. Abb. 3 und Nr. 5 hier.", "Ende."),
            sentences("Das ist z. B. ein Test. Dr. Müller kam am 3. Oktober. Vgl. Abb. 3 und Nr. 5 hier. Ende.", "de"),
        )
        assertEquals(listOf("Äpfel, Birnen usw.", "Dann Schluss."), sentences("Äpfel, Birnen usw. Dann Schluss.", "de-AT"))
        assertEquals(listOf("Das gilt u. U. auch hier."), sentences("Das gilt u. U. auch hier.", "de-CH"))
    }

    @Test
    fun abbreviationsFollowTheDocumentLanguage() {
        // Hungarian "Kft." is not an abbreviation in an English document; English ones apply everywhere.
        assertEquals(listOf("We met at Kft.", "Then left."), sentences("We met at Kft. Then left.", "en"))
        assertEquals(listOf("Lásd Fig. 2 alább."), sentences("Lásd Fig. 2 alább.", "hu-HU"))
        // The German date rule is German only.
        assertEquals(listOf("Er kam am 3. Oktober."), sentences("Er kam am 3. Oktober.", "de"))
        assertEquals(listOf("Er kam am 3.", "Oktober."), sentences("Er kam am 3. Oktober.", "fr"))
    }

    // ── Element table ──

    @Test
    fun headingIsOneSentenceWithoutHashes() {
        val d = doc("# A heading. With two parts\n\nBody.")
        assertEquals("A heading. With two parts", d.source.substring(d.sentences[0].start, d.sentences[0].end))
        assertEquals(Sentence.Kind.HEADING, d.sentences[0].kind)
    }

    @Test
    fun codeBlockIsOneSentenceWithLineWords() {
        val src = "```kotlin\nval a = 1\n\nval b = 2\n```\n"
        val d = doc(src)
        assertEquals(1, d.sentences.size)
        assertEquals(Sentence.Kind.CODE, d.sentences[0].kind)
        assertEquals(listOf("val a = 1", "val b = 2"), d.sentences[0].words.map { src.substring(it.start, it.end) })
    }

    @Test
    fun smallTableGoesRowByRowWithCellWordsToo() {
        val src = "| A | B |\n|---|---|\n| 1 | 2 |\n| 3 | 4 |\n"
        val d = doc(src)
        assertEquals(3, d.sentences.size, "header + 2 rows")
        assertEquals(Sentence.Kind.TABLE_ROW, d.sentences[0].kind)
        assertEquals(listOf("| A | B |", "| 1 | 2 |", "| 3 | 4 |"), d.sentences.map { src.substring(it.start, it.end) })
        assertEquals(listOf("1", "2"), d.sentences[1].words.map { src.substring(it.start, it.end) })
    }

    @Test
    fun largeTableGoesRowByRowWithCellWords() {
        val rows = (1..9).joinToString("\n") { "| r$it | v$it |" }
        val src = "| A | B |\n|---|---|\n$rows\n"
        val d = doc(src)
        assertEquals(10, d.sentences.size, "header + 9 rows")
        assertEquals(Sentence.Kind.TABLE_ROW, d.sentences[1].kind)
        assertEquals(listOf("r1", "v1"), d.sentences[1].words.map { src.substring(it.start, it.end) })
    }

    @Test
    fun blockImageIsAWordlessUnit() {
        val d = doc("Text.\n\n![alt](pic.png)\n\nMore.")
        assertEquals(listOf(Sentence.Kind.SENTENCE, Sentence.Kind.IMAGE, Sentence.Kind.SENTENCE), d.sentences.map { it.kind })
        assertEquals(0, d.sentences[1].words.size)
    }

    @Test
    fun frontMatterIsRawOnly() {
        val src = "---\ntitle: x\ntags: [a]\n---\n# Title\n"
        val d = doc(src)
        assertEquals(Sentence.Kind.FRONT_MATTER, d.sentences[0].kind)
        assertEquals(true, d.sentences[0].rawOnly)
        assertEquals(listOf("title: x", "tags: [a]"), d.sentences[0].words.map { src.substring(it.start, it.end) })
        assertEquals(listOf(Sentence.Kind.HEADING), d.sentencesFor(raw = false).map { it.kind })
    }

    @Test
    fun thematicBreakAndLinkDefinitionsAreSkipped() {
        val d = doc("One.\n\n---\n\nTwo.\n\n[r]: http://r\n")
        assertEquals(2, d.sentences.size)
    }

    @Test
    fun listItemsAndQuotesAreProse() {
        val src = "- First item. Second\n  continues.\n- [ ] Task.\n\n> Quote one.\n> Quote two.\n"
        assertEquals(
            listOf("First item.", "Second\n  continues.", "Task.", "Quote one.", "Quote two."),
            sentences(src, "en"),
        )
    }

    @Test
    fun plainTextSplitsOnBlankLines() {
        val src = "First para. Two.\n\nSecond para"
        val d = doc(src, "en", markdown = false)
        assertEquals(listOf("First para.", "Two.", "Second para"), d.sentences.map { src.substring(it.start, it.end) })
    }

    @Test
    fun languageGuess() {
        assertEquals("hu", LanguageGuess.guess("Ez egy magyar mondat, ő is látja, hogy működik."))
        assertEquals("en", LanguageGuess.guess("This is an English sentence about the café."))
        assertEquals("en", LanguageGuess.guess("Café."), "very short samples must not tip over on one accent")
    }
}
