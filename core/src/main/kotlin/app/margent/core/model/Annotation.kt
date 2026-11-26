package app.margent.core.model

/** SPEC.md → Annotation storage: the target of an annotation, robust to edits. */
data class AnnotationTarget(
    val unitKind: UnitKind,
    /** Source UTF-16 offsets. */
    val start: Int,
    val end: Int,
    /** The quoted source text and up to [CONTEXT] characters on either side. */
    val exact: String,
    val prefix: String,
    val suffix: String,
) {
    val span: Span get() = Span(start, end)

    companion object {
        const val CONTEXT = 32

        fun of(source: String, kind: UnitKind, start: Int, end: Int): AnnotationTarget {
            require(0 <= start && start <= end && end <= source.length) { "bad span $start..$end in ${source.length}" }
            return AnnotationTarget(
                unitKind = kind,
                start = start,
                end = end,
                exact = source.substring(start, end),
                prefix = source.substring(safeStart(source, start - CONTEXT), start),
                suffix = source.substring(end, safeEnd(source, end + CONTEXT)),
            )
        }

        /** Never cut a surrogate pair in half. */
        private fun safeStart(s: String, i: Int): Int {
            val c = i.coerceAtLeast(0)
            return if (c > 0 && c < s.length && Character.isLowSurrogate(s[c]) && Character.isHighSurrogate(s[c - 1])) c + 1 else c
        }

        private fun safeEnd(s: String, i: Int): Int {
            val c = i.coerceAtMost(s.length)
            return if (c > 0 && c < s.length && Character.isLowSurrogate(s[c]) && Character.isHighSurrogate(s[c - 1])) c - 1 else c
        }
    }
}

enum class UnitKind { SENTENCE, WORD }

enum class AnchorStatus { ANCHORED, ORPHANED }

/** An annotation as :core sees it; persistence lives in the app. */
data class Annotation(
    val id: String,
    val target: AnnotationTarget,
    val text: String,
    val language: String,
    val status: AnchorStatus = AnchorStatus.ANCHORED,
    val createdAt: Long,
    val modifiedAt: Long,
)

object AnnotationMatching {
    /**
     * SPEC.md → Annotation ↔ unit matching: a unit has a note when an annotation's span equals
     * the unit's span after trimming surrounding whitespace.
     */
    fun sameSpan(source: String, a: Span, b: Span): Boolean = trim(source, a) == trim(source, b)

    fun trim(source: String, s: Span): Span {
        var x = s.start.coerceIn(0, source.length)
        var y = s.end.coerceIn(x, source.length)
        while (x < y && source[x].isWhitespace()) x++
        while (y > x && source[y - 1].isWhitespace()) y--
        return Span(x, y)
    }

    /** Notes list order: anchored by position, then orphaned (SPEC.md → Export: orphaned last). */
    fun documentOrder(annotations: List<Annotation>): List<Annotation> =
        annotations.sortedWith(compareBy<Annotation>({ it.status == AnchorStatus.ORPHANED }, { it.target.start }, { it.target.end }, { it.createdAt }))
}
