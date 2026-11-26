package app.margent.core.model

/** A half-open range `[start, end)` of UTF-16 offsets. */
data class Span(val start: Int, val end: Int) {
    init {
        require(start <= end) { "start $start > end $end" }
    }

    val length: Int get() = end - start
    val isEmpty: Boolean get() = start == end

    operator fun contains(offset: Int): Boolean = offset in start until end

    fun overlaps(other: Span): Boolean = start < other.end && other.start < end

    fun covers(other: Span): Boolean = start <= other.start && other.end <= end
}
