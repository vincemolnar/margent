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

    /** A thematic break: drawn as a divider in the rendered view, no units. */
    RULE,

    /** Display math (a ```math fence): one atomic rendered line per formula line. */
    MATH,
}

/** Inline styling of rendered text, for the rendered view (SPEC.md → Rendered review). */
data class StyleSpan(val rendered: Span, val kind: Kind, val value: String? = null) {
    /**
     * [value] is the URL of a LINK and the CSS colour ("#rrggbb") of a COLOR span.
     * SUB/SUP/SANS/MONO come from math and HTML (`<sub>`, `<sup>`); SMALLCAPS from
     * `<span class="smallcaps">`; FOOTNOTE marks a footnote reference.
     */
    enum class Kind { EMPHASIS, STRONG, STRIKE, CODE, LINK, HTML, SUB, SUP, SANS, MONO, SMALLCAPS, COLOR, MATH, FOOTNOTE, DELETED, INSERTED }
}

/** An inline element that segmentation must not split. */
data class Atom(val rendered: Span, val kind: Kind) {
    enum class Kind {
        /** One word, no break inside. */
        CODE, AUTOLINK, IMAGE, URL, MATH,

        /** A footnote reference ([^3]), rendered as a superscript label. */
        FOOTNOTE,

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
    val styles: List<StyleSpan> = emptyList(),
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
    val context: BlockContext = BlockContext(),
    /** Source span of a code or HTML block's content: fences and their info string excluded. */
    val content: Span? = null,
)

/** Where a block sits: heading level, list nesting, quote nesting (rendered view decoration). */
data class BlockContext(
    val headingLevel: Int = 0,
    /** Bullet or number of the list item this block opens ("•", "3."); null otherwise. */
    val listMarker: String? = null,
    val listDepth: Int = 0,
    val quoteDepth: Int = 0,
    /** Task-list checkbox of the item this block opens: true = checked; null = none. */
    val task: Boolean? = null,
    /** Alt text of a block image. */
    val alt: String? = null,
    /** Source of a block image as written (a path, a `data:` URI, or an inline `<svg>`'s text). */
    val src: String? = null,
    /** A block image's caption (a Markua attribute line's `title`). */
    val caption: String? = null,
    /** Label of the footnote this block defines ("3" for `[^3]: …`); null otherwise. */
    val footnote: String? = null,
)

/**
 * A table row; [cells] keeps empty cells (as empty spans) so that columns stay aligned.
 * [header]: a GFM header row, or an HTML row inside `<thead>` or made of `<th>` cells.
 */
class TableRow(val source: Span, val cells: List<Span>, val inlines: List<InlineText> = emptyList(), val header: Boolean = false)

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
    enum class Kind { SENTENCE, HEADING, CODE, TABLE, TABLE_ROW, IMAGE, HTML, FRONT_MATTER, MATH }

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
    /** Every image source the document refers to, in order (SPEC.md → Export: images). */
    val images: List<String> = emptyList(),
) {
    /** Units of one view; the rendered view drops front matter. */
    fun sentencesFor(raw: Boolean): List<Sentence> = if (raw) sentences else sentences.filter { !it.rawOnly }
}
