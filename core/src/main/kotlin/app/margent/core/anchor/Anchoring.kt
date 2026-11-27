package app.margent.core.anchor

import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.AnnotationTarget
import app.margent.core.model.Span
import org.bitbucket.cowwoc.diffmatchpatch.DiffMatchPatch
import kotlin.math.abs

/** One text change: source `[start, end)` replaced by [text] (SPEC.md → In-app edits). */
data class Replace(val start: Int, val end: Int, val text: String) {
    val delta: Int get() = text.length - (end - start)

    fun applyTo(s: String): String = s.substring(0, start) + text + s.substring(end)

    companion object {
        /**
         * The single replace that turns [old] into [new]: common prefix and suffix are kept,
         * the middle is replaced. Works for typing, deleting, pasting, undo and redo alike.
         */
        fun between(old: CharSequence, new: CharSequence): Replace? {
            if (old == new) return null
            var p = 0
            val max = minOf(old.length, new.length)
            while (p < max && old[p] == new[p]) p++
            var q = 0
            while (q < max - p && old[old.length - 1 - q] == new[new.length - 1 - q]) q++
            // Never split a surrogate pair.
            if (p > 0 && p < old.length && Character.isLowSurrogate(old[p])) p--
            if (q > 0 && old.length - q < old.length && Character.isLowSurrogate(old[old.length - q])) q--
            return Replace(p, old.length - q, new.subSequence(p, new.length - q).toString())
        }
    }
}

/**
 * Live offset transformation for in-app edits (SPEC.md → Annotation storage → In-app edits):
 * annotations entirely after the replaced range shift by the length delta; entirely before
 * stay; overlapping ones clip to the surviving text and are orphaned if nothing survives.
 * An edit strictly inside an annotation becomes part of it.
 */
object EditTransformer {
    /** The span after [r], or null when nothing of it survives. */
    fun transform(span: Span, r: Replace): Span? {
        val (s, e) = span
        val a = r.start
        val b = r.end
        val n = r.text.length
        return when {
            // Entirely before (an insertion exactly at the end is outside the annotation).
            e <= a -> span
            // Entirely after (an insertion exactly at the start is outside too).
            s >= b -> Span(s + r.delta, e + r.delta)
            s < a && e > b -> Span(s, e + r.delta)
            s < a -> Span(s, a).takeIf { !it.isEmpty }
            e > b -> Span(a + n, e + r.delta)
            else -> null
        }
    }

    /**
     * Applies [r] to every anchored annotation. Orphaned ones keep their old target (they are
     * not in the text any more). Quotes are refreshed from [newText].
     */
    fun apply(annotations: List<Annotation>, r: Replace, newText: String): List<Annotation> = annotations.map { a ->
        if (a.status == AnchorStatus.ORPHANED) return@map a
        val span = transform(a.target.span, r)
        if (span == null) {
            a.copy(status = AnchorStatus.ORPHANED)
        } else {
            a.copy(target = AnnotationTarget.of(newText, a.target.unitKind, span.start, span.end))
        }
    }
}

/**
 * Re-anchoring after an external edit (SPEC.md → External edits), in order, stopping at the
 * first success:
 * 1. the text at `[start, end)` equals `exact` → keep;
 * 2. exact occurrences of `exact`: the one whose surroundings best match prefix/suffix, ties
 *    broken by distance from the old start;
 * 3. fuzzy: diff-match-patch `match_main` near the old start (threshold 0.4); quotes over 32
 *    characters match their first and last 32 characters separately, taking the span between;
 * 4. otherwise orphaned (kept, listed under Detached notes).
 */
object ReAnchorer {
    enum class How { KEPT, EXACT, FUZZY, ORPHANED }

    data class Result(val annotation: Annotation, val how: How)

    const val THRESHOLD = 0.4f
    private const val MAX_BITS = 32

    private fun dmp() = DiffMatchPatch().apply {
        matchThreshold = THRESHOLD
        matchDistance = 1000
    }

    fun reAnchor(a: Annotation, text: String): Result {
        val t = a.target
        if (t.exact.isEmpty()) return Result(a.copy(status = AnchorStatus.ORPHANED), How.ORPHANED)
        // 1. Unchanged position.
        if (t.end <= text.length && text.regionMatches(t.start, t.exact, 0, t.exact.length) && t.end - t.start == t.exact.length) {
            return Result(anchored(a, text, t.start, t.end), How.KEPT)
        }
        // 2. Exact occurrences, best context first.
        val hits = occurrences(text, t.exact)
        if (hits.isNotEmpty()) {
            val best = hits.maxWith(compareBy<Int>({ contextScore(text, it, t) }, { -abs(it - t.start) }))
            return Result(anchored(a, text, best, best + t.exact.length), How.EXACT)
        }
        // 3. Fuzzy. A fuzzy span can be off by a character at either end; it never starts or
        // ends with whitespace, as units do not.
        fuzzy(text, t)?.let { span ->
            var s = span.start
            var e = span.end
            while (s < e && text[s].isWhitespace()) s++
            while (e > s && text[e - 1].isWhitespace()) e--
            if (s < e) return Result(anchored(a, text, s, e), How.FUZZY)
        }
        // 4. Orphaned.
        return Result(a.copy(status = AnchorStatus.ORPHANED), How.ORPHANED)
    }

    fun reAnchorAll(annotations: List<Annotation>, text: String): List<Result> = annotations.map { reAnchor(it, text) }

    private fun anchored(a: Annotation, text: String, start: Int, end: Int) =
        a.copy(target = AnnotationTarget.of(text, a.target.unitKind, start, end), status = AnchorStatus.ANCHORED)

    private fun occurrences(text: String, needle: String): List<Int> {
        val out = ArrayList<Int>()
        var i = text.indexOf(needle)
        while (i >= 0) {
            out += i
            i = text.indexOf(needle, i + 1)
        }
        return out
    }

    /** Characters of prefix (matched backwards) and suffix (forwards) that agree at [at]. */
    private fun contextScore(text: String, at: Int, t: AnnotationTarget): Int {
        var score = 0
        var i = t.prefix.length - 1
        var j = at - 1
        while (i >= 0 && j >= 0 && t.prefix[i] == text[j]) {
            score++
            i--
            j--
        }
        var k = 0
        var m = at + t.exact.length
        while (k < t.suffix.length && m < text.length && t.suffix[k] == text[m]) {
            score++
            k++
            m++
        }
        return score
    }

    private fun fuzzy(text: String, t: AnnotationTarget): Span? {
        val exact = t.exact
        val loc = t.start.coerceIn(0, text.length)
        val dmp = dmp()
        if (exact.length <= MAX_BITS) {
            val at = dmp.matchMain(text, exact, loc)
            if (at < 0) return null
            return Span(at, (at + exact.length).coerceAtMost(text.length))
        }
        val head = exact.substring(0, MAX_BITS)
        val tail = exact.substring(exact.length - MAX_BITS)
        val h = dmp.matchMain(text, head, loc)
        if (h < 0) return null
        val t0 = dmp.matchMain(text, tail, (h + exact.length - MAX_BITS).coerceIn(0, text.length))
        if (t0 < 0 || t0 + MAX_BITS <= h) return null
        // The span between must be plausibly the same length as the quote.
        val end = (t0 + MAX_BITS).coerceAtMost(text.length)
        if (end - h > exact.length * 2 + 64) return null
        return Span(h, end)
    }
}
