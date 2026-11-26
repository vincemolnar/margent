package app.margent.core.model

/** What a block is, which decides how it is segmented (SPEC.md → Document model, the element table). */
enum class BlockKind {
    /** Paragraph, list-item paragraph, or blockquote paragraph: ICU sentences and words. */
    PROSE,
    HEADING,
    CODE,
    TABLE,
    /** An image alone in its paragraph. */
    IMAGE,
    HTML,
    FRONT_MATTER,
}

/** An inline element that segmentation must not split. */
data class Atom(val rendered: Span, val kind: Kind) {
    enum class Kind {
        /** One word, no break inside. */
        CODE, AUTOLINK, IMAGE, URL, MATH,

        /** No sentence break inside, but its text has ordinary words. */
        LINK,
    }

    val isSingleWord: Boolean get() = kind != Kind.LINK
}

/** Rendered inline text of a prose block or heading, with its map back to source. */
class InlineText(
    val text: String,
    val map: OffsetMap,
    val atoms: List<Atom>,
    /** Rendered offsets of hard line breaks (each rendered as '\n'). */
    val hardBreaks: List<Int>,
)

/**
 * A block of the render model, in source coordinates.
 * [lines] holds per-line source spans for CODE, HTML, and FRONT_MATTER (content lines only),
 * [rows] holds table rows, each a list of trimmed cell spans; the first row is the header.
 */
class Block(
    val kind: BlockKind,
    val source: Span,
    val inline: InlineText? = null,
    val lines: List<Span> = emptyList(),
    val rows: List<TableRow> = emptyList(),
)

class TableRow(val source: Span, val cells: List<Span>)

/** A word unit: source span, UTF-16 offsets. */
data class Word(val start: Int, val end: Int) {
    val span: Span get() = Span(start, end)
}

/**
 * A sentence unit with its ordered word units (SPEC.md: "each sentence owns an ordered list
 * of word units"). [kind] is the label shown in the note sheet. [rawOnly] units (front matter)
 * exist only in the raw view.
 */
data class Sentence(
    val start: Int,
    val end: Int,
    val words: List<Word>,
    val kind: Kind,
    val blockIndex: Int,
    val rawOnly: Boolean = false,
) {
    enum class Kind { SENTENCE, HEADING, CODE, TABLE, TABLE_ROW, IMAGE, HTML, FRONT_MATTER }

    val span: Span get() = Span(start, end)
}

/** Everything segmentation produces for one source string. */
class Document(
    val source: String,
    val blocks: List<Block>,
    val sentences: List<Sentence>,
    /** Source spans that are markup only (quiet colour in the raw view). */
    val markup: List<Span>,
    val language: String,
) {
    /** Units of one view; the rendered view drops front matter. */
    fun sentencesFor(raw: Boolean): List<Sentence> = if (raw) sentences else sentences.filter { !it.rawOnly }
}
