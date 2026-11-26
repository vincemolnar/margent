package app.margent.core.cursor

import app.margent.core.model.Sentence
import kotlin.math.abs

/** A word-mode position. [word] is -1 on a sentence without words (an image), stopped on as a whole. */
data class WordPos(val sentence: Int, val word: Int)

/**
 * Word stepping (SPEC.md → Word mode). "Forward" is towards the end of the document.
 * Past the last word of a sentence, stepping continues into the next sentence; symmetric at
 * the start. At either end of the document it stays put.
 */
object WordStepper {
    /** The first step out of sentence mode: the sentence's first word forward, its last backward. */
    fun enter(sentences: List<Sentence>, sentence: Int, forward: Boolean): WordPos {
        val words = sentences[sentence].words
        if (words.isEmpty()) return WordPos(sentence, -1)
        return WordPos(sentence, if (forward) 0 else words.size - 1)
    }

    fun step(sentences: List<Sentence>, pos: WordPos, forward: Boolean): WordPos {
        val words = sentences[pos.sentence].words
        if (forward) {
            if (pos.word >= 0 && pos.word + 1 < words.size) return WordPos(pos.sentence, pos.word + 1)
            if (pos.sentence + 1 >= sentences.size) return pos
            return enter(sentences, pos.sentence + 1, forward = true)
        } else {
            if (pos.word > 0) return WordPos(pos.sentence, pos.word - 1)
            if (pos.sentence == 0) return pos
            return enter(sentences, pos.sentence - 1, forward = false)
        }
    }

    /** Applies [steps] (signed; positive = forward) and returns the end position. */
    fun steps(sentences: List<Sentence>, pos: WordPos, steps: Int): WordPos {
        var p = pos
        repeat(abs(steps)) { p = step(sentences, p, steps > 0) }
        return p
    }
}

/** Which axis a drag committed to, once it passes touch slop. */
enum class DragAxis { HORIZONTAL, VERTICAL }

object DragClassifier {
    /**
     * Null while within [slop]. Horizontal when |dx| > 1.5 × |dy| (SPEC.md → Word mode),
     * otherwise vertical.
     */
    fun classify(dx: Float, dy: Float, slop: Float): DragAxis? {
        if (dx * dx + dy * dy <= slop * slop) return null
        return if (abs(dx) > 1.5f * abs(dy)) DragAxis.HORIZONTAL else DragAxis.VERTICAL
    }
}

/**
 * Turns horizontal travel into discrete word steps: one per [stepPx] (SPEC.md: 24 dp,
 * setting 16–40 dp). No fling. With [leftIsForward] (the default), dragging left moves to the
 * next word, like turning a page.
 */
class StepAccumulator(private val stepPx: Float, private val leftIsForward: Boolean = true) {
    private var carry = 0f

    /** Adds horizontal travel [dx] (px, right positive) and returns signed steps (positive = forward). */
    fun add(dx: Float): Int {
        carry += if (leftIsForward) -dx else dx
        val steps = (carry / stepPx).toInt()
        carry -= steps * stepPx
        return steps
    }

    fun reset() {
        carry = 0f
    }
}
