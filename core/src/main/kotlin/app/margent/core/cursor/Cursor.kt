package app.margent.core.cursor

import app.margent.core.model.Sentence
import kotlin.math.roundToInt

/** One visual line of laid-out text, in content coordinates. */
interface VisualLine {
    val top: Float
    val height: Float

    /** Rendered offsets of the line, end exclusive and without the trailing newline. */
    val start: Int
    val end: Int

    fun toSource(rendered: Int): Int
}

/** The laid-out document as far as the cursor needs it. */
interface DocLayout {
    /**
     * The line at content y [y]. In a gap between lines, the line above it; above the first
     * line, the first line. Null when nothing is laid out.
     */
    fun visualLineAt(y: Float): VisualLine?
}

/**
 * Reading cursor (SPEC.md → Reading mode): the focus line sweeps left to right across a line
 * as that line scrolls past it, so every sentence gets a slice of scroll proportional to its
 * length on that line.
 */
fun cursorAt(focusY: Float, layout: DocLayout): Int? {
    val line = layout.visualLineAt(focusY) ?: return null
    val f = if (line.height <= 0f) 0f else ((focusY - line.top) / line.height).coerceIn(0f, 1f)
    val r = line.start + (f * (line.end - line.start)).roundToInt()
    return line.toSource(r.coerceIn(line.start, line.end))
}

/**
 * The sentence containing source [offset]. Offsets in a gap between sentences map to the
 * nearest preceding sentence; before the first sentence, to the first. -1 when empty.
 */
fun sentenceAt(sentences: List<Sentence>, offset: Int): Int {
    if (sentences.isEmpty()) return -1
    var lo = 0
    var hi = sentences.size - 1
    var found = 0
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (sentences[mid].start <= offset) {
            found = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return found
}

/**
 * Switches sentence only after the cursor has been inside the new one for [thresholdPx] of
 * scroll (SPEC.md: 4 dp), so the highlight does not flicker at boundaries.
 */
class SentenceHysteresis(private val thresholdPx: Float) {
    var selected: Int = -1
        private set
    private var candidate = -1
    private var candidateSince = 0f

    /** [scrollPos] is any monotonic measure of scroll in px; [inSentence] the cursor's sentence. */
    fun update(scrollPos: Float, inSentence: Int): Int {
        if (selected < 0) {
            selected = inSentence
            candidate = -1
            return selected
        }
        if (inSentence == selected) {
            candidate = -1
            return selected
        }
        if (inSentence != candidate) {
            candidate = inSentence
            candidateSince = scrollPos
        }
        if (kotlin.math.abs(scrollPos - candidateSince) >= thresholdPx) {
            selected = inSentence
            candidate = -1
        }
        return selected
    }

    /** After a programmatic change: select [sentence] and start counting afresh. */
    fun reset(sentence: Int) {
        selected = sentence
        candidate = -1
    }
}
