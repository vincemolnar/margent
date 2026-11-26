package app.margent.core.cursor

import app.margent.core.model.Sentence
import app.margent.core.model.Word
import app.margent.core.segment.DocumentBuilder
import app.margent.core.testing.Icu4jSegmenter
import kotlin.test.Test
import kotlin.test.assertEquals

/** A monospace-like fake layout: fixed line height, lines are given as source ranges (raw view). */
private class FakeLayout(private val lines: List<IntRange>, private val lineHeight: Float, private val top: Float = 0f) : DocLayout {
    override fun visualLineAt(y: Float): VisualLine? {
        if (lines.isEmpty()) return null
        val i = ((y - top) / lineHeight).toInt().coerceIn(0, lines.size - 1)
        val r = lines[i]
        return object : VisualLine {
            override val top = this@FakeLayout.top + i * lineHeight
            override val height = lineHeight
            override val start = r.first
            override val end = r.last + 1
            override fun toSource(rendered: Int) = rendered
        }
    }
}

class CursorTest {
    private val builder = DocumentBuilder(Icu4jSegmenter())

    /**
     * SPEC.md → Acceptance tests → Cursor: on a line containing three short sentences,
     * scrolling one line height selects each in order.
     */
    @Test
    fun threeShortSentencesOnOneLineAreEachSelectedInOrder() {
        val src = "Intro line here.\nYes. No. Maybe.\nAfter that line."
        val doc = builder.build(src, markdown = false, language = "en")
        val lines = listOf(0..15, 17..31, 33..48)
        val lineHeight = 24f
        val layout = FakeLayout(lines, lineHeight)
        val hysteresis = SentenceHysteresis(thresholdPx = 4f)
        val seen = ArrayList<String>()
        // Scroll the second line past the focus line, 1 px per frame, starting at the end of the first.
        var y = lineHeight - 1f
        while (y < 2 * lineHeight) {
            val offset = cursorAt(y, layout)!!
            val s = hysteresis.update(y, sentenceAt(doc.sentences, offset))
            val text = src.substring(doc.sentences[s].start, doc.sentences[s].end)
            if (seen.lastOrNull() != text) seen += text
            y += 1f
        }
        assertEquals(listOf("Intro line here.", "Yes.", "No.", "Maybe."), seen)
    }

    @Test
    fun firstAndLastSentencesAreReachableWithFocusPadding() {
        val src = "First.\n\nMiddle one.\n\nLast."
        val doc = builder.build(src, markdown = true, language = "en")
        val lines = listOf(0..5, 6..6, 8..18, 19..19, 21..25)
        val padding = 400f // focus line distance from the top; content starts below it
        val layout = FakeLayout(lines, 24f, top = padding)
        assertEquals(0, sentenceAt(doc.sentences, cursorAt(padding, layout)!!))
        assertEquals(2, sentenceAt(doc.sentences, cursorAt(padding + 4 * 24f + 23f, layout)!!))
    }

    @Test
    fun gapsMapToThePrecedingSentence() {
        val sentences = listOf(
            Sentence(0, 5, listOf(Word(0, 5)), Sentence.Kind.SENTENCE, 0),
            Sentence(10, 15, listOf(Word(10, 15)), Sentence.Kind.SENTENCE, 1),
        )
        assertEquals(0, sentenceAt(sentences, 7))
        assertEquals(1, sentenceAt(sentences, 99))
        assertEquals(0, sentenceAt(sentences, 0))
        assertEquals(-1, sentenceAt(emptyList(), 3))
    }

    @Test
    fun hysteresisWaitsForFourDpOfScroll() {
        val h = SentenceHysteresis(4f)
        assertEquals(0, h.update(0f, 0))
        assertEquals(0, h.update(1f, 1))
        assertEquals(0, h.update(3f, 1))
        assertEquals(0, h.update(2f, 0), "back in the old sentence: candidate dropped")
        assertEquals(0, h.update(3f, 1))
        assertEquals(1, h.update(7f, 1))
    }

    @Test
    fun hysteresisResetSelectsDirectly() {
        val h = SentenceHysteresis(4f)
        h.update(0f, 0)
        h.reset(5)
        assertEquals(5, h.update(0f, 5))
    }
}

class WordModeTest {
    private val doc = listOf(
        Sentence(0, 10, listOf(Word(0, 2), Word(3, 5), Word(6, 10)), Sentence.Kind.SENTENCE, 0),
        Sentence(11, 20, emptyList(), Sentence.Kind.IMAGE, 1),
        Sentence(21, 30, listOf(Word(21, 25), Word(26, 30)), Sentence.Kind.SENTENCE, 2),
    )

    @Test
    fun firstStepSelectsFirstOrLastWord() {
        assertEquals(WordPos(0, 0), WordStepper.enter(doc, 0, forward = true))
        assertEquals(WordPos(0, 2), WordStepper.enter(doc, 0, forward = false))
        assertEquals(WordPos(1, -1), WordStepper.enter(doc, 1, forward = true))
    }

    /** SPEC.md → Acceptance tests → Word stepping: crossing a sentence end selects the next sentence's first word. */
    @Test
    fun crossingSentenceEndsAndWordlessUnits() {
        var p = WordPos(0, 2)
        p = WordStepper.step(doc, p, forward = true)
        assertEquals(WordPos(1, -1), p, "an image is stopped on as a whole")
        p = WordStepper.step(doc, p, forward = true)
        assertEquals(WordPos(2, 0), p)
        p = WordStepper.step(doc, p, forward = false)
        assertEquals(WordPos(1, -1), p)
        p = WordStepper.step(doc, p, forward = false)
        assertEquals(WordPos(0, 2), p)
    }

    @Test
    fun documentEndsClamp() {
        assertEquals(WordPos(2, 1), WordStepper.step(doc, WordPos(2, 1), forward = true))
        assertEquals(WordPos(0, 0), WordStepper.step(doc, WordPos(0, 0), forward = false))
        assertEquals(WordPos(2, 0), WordStepper.steps(doc, WordPos(0, 0), 4))
    }

    /** SPEC.md → Acceptance tests → Word stepping: 24 dp steps move exactly one word. */
    @Test
    fun oneStepPerStepDistance() {
        val density = 3f
        val acc = StepAccumulator(stepPx = 24f * density)
        assertEquals(0, acc.add(-71f))
        assertEquals(1, acc.add(-1f), "dragging left 24 dp = one step forward")
        assertEquals(0, acc.add(-71f))
        assertEquals(1, acc.add(-2f))
        assertEquals(-2, acc.add(24f * density * 2 + 71f))
    }

    @Test
    fun directionSettingInverts() {
        val acc = StepAccumulator(stepPx = 10f, leftIsForward = false)
        assertEquals(2, acc.add(20f))
    }

    @Test
    fun axisLock() {
        assertEquals(null, DragClassifier.classify(3f, 3f, slop = 8f))
        assertEquals(DragAxis.HORIZONTAL, DragClassifier.classify(10f, 6f, slop = 8f))
        assertEquals(DragAxis.VERTICAL, DragClassifier.classify(9f, 6f, slop = 8f), "|dx| must exceed 1.5 × |dy|")
        assertEquals(DragAxis.VERTICAL, DragClassifier.classify(0f, -12f, slop = 8f))
    }
}

class RawChunksTest {
    @Test
    fun chunksStackToTheWholeSource() {
        val src = (1..400).joinToString("\n") { if (it % 7 == 0) "" else "line $it with some text" }
        val chunks = RawChunks.split(src, maxChars = 500)
        assertEquals(src, chunks.joinToString("\n") { src.substring(it.start, it.end) })
        for (c in chunks.dropLast(1)) assert(c.length <= 500 + 30) { "chunk too long: ${c.length}" }
        assertEquals(chunks.size - 1, RawChunks.chunkAt(chunks, src.length))
        assertEquals(1, RawChunks.chunkAt(chunks, chunks[1].start))
    }

    @Test
    fun emptyAndSingleLine() {
        assertEquals(1, RawChunks.split("").size)
        assertEquals(listOf(app.margent.core.model.Span(0, 5)), RawChunks.split("hello"))
    }
}
