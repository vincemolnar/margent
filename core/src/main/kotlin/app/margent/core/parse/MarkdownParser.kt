package app.margent.core.parse

import app.margent.core.model.Atom
import app.margent.core.model.Block
import app.margent.core.model.BlockContext
import app.margent.core.model.BlockKind
import app.margent.core.model.InlineText
import app.margent.core.model.OffsetMap
import app.margent.core.model.Span
import app.margent.core.model.StyleSpan
import app.margent.core.model.TableRow
import app.margent.core.render.Latex
import app.margent.core.diff.CriticMarkup
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser as JbParser

/** Blocks with source offsets, plus the markup spans of the whole source. */
/** Blocks, markup spans, and every image source the document refers to (for export). */
class ParsedSource(val blocks: List<Block>, val markup: List<Span>, val images: List<String> = emptyList())

/** Source [start, end) as rendered text, a run of hidden characters (SPEC.md → Diffs) as an inline gap. */
internal fun textSkippingHidden(b: OffsetMap.Builder, src: String, start: Int, end: Int) {
    var i = start
    while (i < end) {
        val hidden = src[i] == CriticMarkup.HIDDEN
        var j = i
        while (j < end && (src[j] == CriticMarkup.HIDDEN) == hidden) j++
        if (hidden) {
            b.inlineGap(i, j)
        } else {
            // After hidden text, a space already rendered absorbs the next one ("A {--b --}c").
            var k = i
            if (i > 0 && src[i - 1] == CriticMarkup.HIDDEN && b.rendered.lastOrNull()?.isWhitespace() == true) {
                while (k < j && src[k] == ' ') k++
                if (k > i) b.inlineGap(i, k)
            }
            if (j > k) b.text(src, k, j)
        }
        i = j
    }
}

/** Placeholder rendered for an inline image (U+FFFC OBJECT REPLACEMENT CHARACTER). */
const val IMAGE_PLACEHOLDER = "￼"

/**
 * CommonMark + GFM via org.jetbrains:markdown → render-model blocks (SPEC.md → Document model).
 * YAML front matter, which the library does not know, is detected first and masked out.
 */
object MarkdownParser {
    private val parser = JbParser(GFMFlavourDescriptor(), assertionsEnabled = false, cancellationToken = CancellationToken.NonCancellable)

    /**
     * [view]: for a document with CriticMarkup changes (SPEC.md → Diffs), which side to show.
     * The text is masked for that view (same length, so offsets are source offsets); in the
     * diff view, deleted and added text get their styles.
     */
    fun parse(original: String, view: CriticMarkup.View? = null): ParsedSource {
        val source = if (view != null && CriticMarkup.hasChanges(original)) CriticMarkup.mask(original, view) else original
        val fm = FrontMatter.find(source)
        val masked = if (fm == null) source else FrontMatter.mask(source, fm.whole)
        val tree = parser.buildMarkdownTreeFromString(masked as CharSequence)
        val defs = definedLabels(tree, source)
        val walker = Walker(source, defs)
        if (fm != null) walker.frontMatter(fm)
        walker.container(tree)
        val images = (imageSources(tree, source, defs) + walker.htmlImages).distinct()
        val blocks = if (view == CriticMarkup.View.DIFF && source !== original) diffStyled(walker.blocks, original) else walker.blocks
        return ParsedSource(blocks, normalise(walker.markup), images)
    }

    /** Deleted and added text styled in every block that shows it (SPEC.md → Diffs). */
    private fun diffStyled(blocks: List<Block>, original: String): List<Block> {
        val changes = CriticMarkup.changes(original)
        val marks = changes.mapNotNull { it.deleted }.map { it to StyleSpan.Kind.DELETED } +
            changes.mapNotNull { it.inserted }.map { it to StyleSpan.Kind.INSERTED }
        fun styled(inline: InlineText?, at: Span): InlineText? {
            if (inline == null || inline.text.isEmpty()) return inline
            val extra = marks.filter { (s, _) -> s.overlaps(at) && !s.isEmpty }.mapNotNull { (s, kind) ->
                val a = inline.map.toRendered(s.start)
                val b = inline.map.toRendered(s.end)
                if (b > a) StyleSpan(Span(a, b), kind) else null
            }
            if (extra.isEmpty()) return inline
            return InlineText(inline.text, inline.map, inline.atoms, inline.hardBreaks, (inline.styles + extra).sortedBy { it.rendered.start })
        }
        return blocks.map { b ->
            val inline = styled(b.inline, b.source)
            val rows = b.rows.map { r -> TableRow(r.source, r.cells, r.inlines.mapIndexed { i, x -> styled(x, r.cells.getOrElse(i) { r.source })!! }, r.header) }
            if (inline === b.inline && b.rows.isEmpty()) b else Block(b.kind, b.source, inline, b.lines, rows, b.context, b.content)
        }
    }

    /** Destinations of all IMAGE nodes, inline or reference style, in document order. */
    private fun imageSources(tree: ASTNode, src: String, defs: Map<String, String>): List<String> {
        val out = ArrayList<String>()
        fun walk(n: ASTNode) {
            if (n.type.name == "IMAGE") imageSrc(n, src, defs)?.let { out += it } else n.children.forEach(::walk)
        }
        walk(tree)
        return out
    }

    /** `![alt](dest)` or `![alt][label]` → dest (angle brackets removed); null if none. */
    internal fun imageSrc(img: ASTNode, src: String, defs: Map<String, String>): String? {
        val inner = img.children.flatMap { it.children }
        inner.firstOrNull { it.type.name == "LINK_DESTINATION" }?.let {
            return src.substring(it.startOffset, it.endOffset).trim().removePrefix("<").removeSuffix(">")
        }
        val label = inner.firstOrNull { it.type.name == "LINK_LABEL" } ?: inner.firstOrNull { it.type.name == "LINK_TEXT" }
        return label?.let { defs[label(src.substring(it.startOffset, it.endOffset))] }?.takeIf { it.isNotEmpty() }
    }

    /** Labels of the link reference definitions (footnotes excluded): `[x]` is a link only if `x` is defined. */
    private fun definedLabels(tree: ASTNode, src: String): Map<String, String> {
        val out = HashMap<String, String>()
        fun walk(n: ASTNode) {
            if (n.type.name == "LINK_DEFINITION") {
                val l = n.children.firstOrNull { it.type.name == "LINK_LABEL" }
                val d = n.children.firstOrNull { it.type.name == "LINK_DESTINATION" }
                if (l != null) {
                    val url = d?.let { src.substring(it.startOffset, it.endOffset).removePrefix("<").removeSuffix(">") }.orEmpty()
                    out.putIfAbsent(label(src.substring(l.startOffset, l.endOffset)), url)
                }
            } else {
                n.children.forEach(::walk)
            }
        }
        walk(tree)
        return out
    }

    /** "[Foo  Bar]" → "foo bar", as CommonMark matches labels. */
    internal fun label(raw: String): String = raw.trim().removePrefix("[").removeSuffix("]").trim().lowercase().replace(WS, " ")

    private val WS = Regex("""\s+""")

    private fun normalise(spans: List<Span>): List<Span> {
        val sorted = spans.filter { !it.isEmpty }.sortedBy { it.start }
        val out = ArrayList<Span>()
        for (s in sorted) {
            val last = out.lastOrNull()
            if (last != null && s.start <= last.end) {
                out[out.size - 1] = Span(last.start, maxOf(last.end, s.end))
            } else {
                out += s
            }
        }
        return out
    }

    private class Walker(val src: String, val defs: Map<String, String>) {
        val blocks = ArrayList<Block>()

        /** Sources of `<img>` HTML blocks (inline `<svg>` carries its own bytes). */
        val htmlImages = ArrayList<String>()
        val markup = ArrayList<Span>()

        private fun mark(n: ASTNode) = markup.add(Span(n.startOffset, n.endOffset))

        fun frontMatter(fm: FrontMatter) {
            markup += fm.openDelimiter
            markup += fm.closeDelimiter
            blocks += Block(BlockKind.FRONT_MATTER, fm.whole, lines = fm.contentLines)
        }

        /** Nesting of the block being walked; the item marker applies to the item's first block. */
        private var ctx = BlockContext()
        private var pendingMarker: String? = null
        private var pendingTask: Boolean? = null

        private fun takeContext(extra: (BlockContext) -> BlockContext = { it }): BlockContext {
            val c = extra(ctx.copy(listMarker = pendingMarker, task = pendingTask))
            pendingMarker = null
            pendingTask = null
            return c
        }

        fun container(node: ASTNode) {
            for (c in node.children) block(c)
        }

        private fun nested(change: (BlockContext) -> BlockContext, body: () -> Unit) {
            val saved = ctx
            ctx = change(ctx)
            body()
            ctx = saved
        }

        private fun block(n: ASTNode) {
            when (n.type.name) {
                "MARKDOWN_FILE" -> container(n)
                "UNORDERED_LIST", "ORDERED_LIST" -> nested({ it.copy(listDepth = it.listDepth + 1) }) { container(n) }
                "LIST_ITEM" -> listItem(n)
                "BLOCK_QUOTE" -> if (n.children.isEmpty()) mark(n) else nested({ it.copy(quoteDepth = it.quoteDepth + 1) }) { container(n) }
                "LIST_BULLET", "LIST_NUMBER", "CHECK_BOX" -> mark(n)
                "PARAGRAPH" -> paragraph(n)
                "ATX_1", "ATX_2", "ATX_3", "ATX_4", "ATX_5", "ATX_6" -> atxHeading(n, n.type.name.last().digitToInt())
                "SETEXT_1", "SETEXT_2" -> setextHeading(n, n.type.name.last().digitToInt())
                "CODE_FENCE" -> codeFence(n)
                "CODE_BLOCK" -> codeBlock(n)
                "TABLE" -> table(n)
                "HTML_BLOCK" -> htmlBlock(n)
                "HORIZONTAL_RULE" -> {
                    mark(n)
                    blocks += Block(BlockKind.RULE, Span(n.startOffset, n.endOffset), context = takeContext())
                }
                "LINK_DEFINITION" -> linkDefinition(n)
                "EOL", "WHITE_SPACE" -> Unit
                else -> if (n.children.isNotEmpty()) container(n) else Unit
            }
        }

        private fun listItem(n: ASTNode) {
            val saved = ctx
            for (c in n.children) {
                when (c.type.name) {
                    "LIST_BULLET" -> pendingMarker = BULLETS[(ctx.listDepth - 1).coerceAtLeast(0) % BULLETS.size]
                    "LIST_NUMBER" -> pendingMarker = src.substring(c.startOffset, c.endOffset).trim()
                    "CHECK_BOX" -> pendingTask = src.substring(c.startOffset, c.endOffset).contains('x', ignoreCase = true)
                }
            }
            container(n)
            pendingMarker = null
            pendingTask = null
            ctx = saved
        }

        /** Inside a Markua `{blurb}` … `{/blurb}` that spans several paragraphs. */
        private var inBlurb = false

        /**
         * Markua attribute lines (SPEC.md → Rendered review → Markua attributes): `{#id}`,
         * `{key: value, …}`, `{blurb, …}`, `{/blurb}` at the start or end of a paragraph are
         * markup. Before an image they give its caption (`title`); a blurb is shown as a quote.
         * Returns true when the paragraph was handled.
         */
        private fun markuaParagraph(n: ASTNode): Boolean {
            val lines = lineSpans(Span(n.startOffset, n.endOffset))
            if (lines.isEmpty()) return false
            // Text a diff view hides (SPEC.md → Diffs) does not count: a line made only of it is
            // nothing, and an attribute line is recognised with hidden text around it.
            fun text(s: Span) = src.substring(s.start, s.end).replace(CriticMarkup.HIDDEN.toString(), "")
            fun isAttr(s: Span) = MARKUA_ATTR.matches(text(s))
            fun isHidden(s: Span) = text(s).isBlank()
            if (lines.none(::isAttr)) return false
            var head = 0
            while (head < lines.size && (isAttr(lines[head]) || isHidden(lines[head]))) head++
            var tail = lines.size
            while (tail > head && (isAttr(lines[tail - 1]) || isHidden(lines[tail - 1]))) tail--
            if (head == 0 && tail == lines.size) return false
            val headText = lines.take(head).joinToString(" ") { text(it) }
            val tailText = lines.drop(tail).joinToString(" ") { text(it) }
            val opensBlurb = MARKUA_BLURB_OPEN.containsMatchIn(headText)
            val closesBlurb = MARKUA_BLURB_CLOSE.containsMatchIn(tailText) || MARKUA_BLURB_CLOSE.containsMatchIn(headText)
            val quoted = inBlurb || opensBlurb
            inBlurb = (inBlurb || opensBlurb) && !closesBlurb
            if (head == lines.size) {
                mark(n)
                return true
            }
            val contentStart = lines[head].start
            val contentEnd = lines[tail - 1].end
            markup += Span(n.startOffset, contentStart)
            markup += Span(contentEnd, n.endOffset)
            val kids = n.children.filter { it.startOffset >= contentStart && it.endOffset <= contentEnd }
            val meaningful = kids.filter { it.type.name != "WHITE_SPACE" && it.type.name != "EOL" }
            // The last title: in the diff view a replaced attribute line shows the old line, then the new one.
            val title = MARKUA_TITLE.findAll(headText).lastOrNull()?.groupValues?.get(1)
            val nested: (BlockContext) -> BlockContext = { if (quoted) it.copy(quoteDepth = it.quoteDepth + 1) else it }
            if (meaningful.size == 1 && meaningful[0].type.name == "IMAGE") {
                val img = meaningful[0]
                val alt = img.children.flatMap { it.children }.firstOrNull { it.type.name == "LINK_TEXT" }
                    ?.let { src.substring(it.startOffset, it.endOffset).trim('[', ']') }?.takeIf { it.isNotBlank() }
                val imageSrc = imageSrc(img, src, defs)
                blocks += Block(
                    BlockKind.IMAGE, Span(n.startOffset, n.endOffset),
                    context = takeContext { nested(it).copy(alt = alt ?: title, src = imageSrc, caption = title) },
                )
                return true
            }
            val inline = InlineBuilder(src, defs).apply { framed(n.startOffset, contentStart, kids, contentEnd, n.endOffset) }.build()
            if (inline.text.isBlank()) {
                mark(n)
                return true
            }
            markup += inline.map.gapSpans()
            blocks += Block(BlockKind.PROSE, Span(n.startOffset, n.endOffset), inline, context = takeContext(nested))
            return true
        }

        private fun paragraph(n: ASTNode) {
            if (markuaParagraph(n)) return
            if (inBlurb) {
                // A middle paragraph of a multi-paragraph blurb.
                val saved = ctx
                ctx = ctx.copy(quoteDepth = ctx.quoteDepth + 1)
                plainParagraph(n)
                ctx = saved
                return
            }
            plainParagraph(n)
        }

        private fun plainParagraph(n: ASTNode) {
            val meaningful = n.children.filter { it.type.name != "WHITE_SPACE" && it.type.name != "EOL" }
            // A one-line inline <svg> is not an HTML block in CommonMark but a paragraph of tags.
            val raw = src.substring(n.startOffset, n.endOffset)
            if (SVG_BLOCK.matches(raw)) {
                mark(n)
                val title = SVG_TITLE.find(raw)?.groupValues?.get(1)?.trim()
                blocks += Block(BlockKind.IMAGE, Span(n.startOffset, n.endOffset), context = takeContext { it.copy(alt = title ?: "SVG figure", src = raw.trim()) })
                return
            }
            if (meaningful.size == 1 && meaningful[0].type.name == "IMAGE") {
                val img = meaningful[0]
                val alt = img.children.flatMap { it.children }.firstOrNull { it.type.name == "LINK_TEXT" }
                    ?.let { src.substring(it.startOffset, it.endOffset).trim('[', ']') }
                val imageSrc = imageSrc(img, src, defs)
                blocks += Block(BlockKind.IMAGE, Span(n.startOffset, n.endOffset), context = takeContext { it.copy(alt = alt, src = imageSrc) })
                return
            }
            // "[^3]: text" is a footnote definition: the label becomes the block's marker.
            val first = meaningful.getOrNull(0)
            val colon = meaningful.getOrNull(1)
            val note = first?.let { footnoteLabel(it) }
            if (note != null && colon != null && colon.type.name == ":" && colon.startOffset == first.endOffset) {
                val rest = n.children.subList(n.children.indexOf(colon) + 1, n.children.size)
                val inline = InlineBuilder(src, defs).apply { prefixed(n.startOffset, colon.endOffset, rest) }.build()
                if (inline.text.isNotBlank()) {
                    markup += inline.map.gapSpans()
                    blocks += Block(BlockKind.PROSE, Span(n.startOffset, n.endOffset), inline, context = takeContext { it.copy(footnote = note) })
                    return
                }
            }
            val inline = InlineBuilder(src, defs).apply { children(n) }.build()
            // A paragraph that a diff view hides entirely (SPEC.md → Diffs) renders as nothing.
            if (inline.text.isBlank()) {
                markup += Span(n.startOffset, n.endOffset)
                return
            }
            markup += inline.map.gapSpans()
            blocks += Block(BlockKind.PROSE, Span(n.startOffset, n.endOffset), inline, context = takeContext())
        }

        /** "3" for a `[^3]` reference node; null for anything else. */
        private fun footnoteLabel(n: ASTNode): String? {
            if (n.type.name != "SHORT_REFERENCE_LINK") return null
            val label = n.children.firstOrNull { it.type.name == "LINK_LABEL" } ?: return null
            val raw = src.substring(label.startOffset, label.endOffset)
            return if (raw.startsWith("[^") && raw.endsWith("]") && raw.length > 3) raw.substring(2, raw.length - 1) else null
        }

        /** A footnote whose text is only a URL parses as a link definition: render it as a footnote. */
        private fun linkDefinition(n: ASTNode) {
            val label = n.children.firstOrNull { it.type.name == "LINK_LABEL" }
            val dest = n.children.firstOrNull { it.type.name == "LINK_DESTINATION" }
            val raw = label?.let { src.substring(it.startOffset, it.endOffset) }
            if (raw == null || dest == null || !raw.startsWith("[^") || raw.length <= 3) {
                mark(n)
                return
            }
            val inline = InlineBuilder(src, defs).apply { urlDefinition(n.startOffset, dest.startOffset, dest.endOffset, n.endOffset) }.build()
            markup += inline.map.gapSpans()
            val note = raw.substring(2, raw.length - 1)
            blocks += Block(BlockKind.PROSE, Span(n.startOffset, n.endOffset), inline, context = takeContext { it.copy(footnote = note) })
        }

        private fun atxHeading(n: ASTNode, level: Int) {
            val b = InlineBuilder(src, defs)
            for (c in n.children) {
                when (c.type.name) {
                    "ATX_HEADER" -> mark(c)
                    "ATX_CONTENT" -> b.trimmedContent(c)
                }
            }
            heading(n, b, level)
        }

        private fun setextHeading(n: ASTNode, level: Int) {
            val b = InlineBuilder(src, defs)
            for (c in n.children) {
                when (c.type.name) {
                    "SETEXT_CONTENT" -> b.trimmedContent(c)
                    "SETEXT_1", "SETEXT_2" -> mark(c)
                }
            }
            heading(n, b, level)
        }

        private fun heading(n: ASTNode, b: InlineBuilder, level: Int) {
            val inline = b.build()
            markup += inline.map.gapSpans()
            val content = inline.map.sourceSpan
            // The heading unit spans its content; '#' markers stay outside it.
            val span = if (inline.text.isEmpty()) Span(n.startOffset, n.endOffset) else content
            blocks += Block(BlockKind.HEADING, span, inline, context = takeContext { it.copy(headingLevel = level) })
        }

        private fun codeFence(n: ASTNode) {
            val lang = n.children.firstOrNull { it.type.name == "FENCE_LANG" }?.let { src.substring(it.startOffset, it.endOffset).trim() }
            if (lang.equals("math", ignoreCase = true) && mathFence(n)) return
            val lines = ArrayList<Span>()
            for (c in n.children) {
                when (c.type.name) {
                    "CODE_FENCE_START", "CODE_FENCE_END", "FENCE_LANG" -> mark(c)
                    "CODE_FENCE_CONTENT" -> lines += trimEnd(Span(c.startOffset, c.endOffset))
                }
            }
            val contents = n.children.filter { it.type.name == "CODE_FENCE_CONTENT" }
            val content = if (contents.isEmpty()) {
                Span(n.startOffset, n.startOffset)
            } else {
                Span(lineStart(contents.first().startOffset), contents.last().endOffset)
            }
            val indent = n.startOffset - lineStart(n.startOffset)
            blocks += Block(
                BlockKind.CODE, Span(n.startOffset, n.endOffset), verbatim(content, indent),
                lines = lines.filter { !it.isEmpty }, context = takeContext(), content = content,
            )
        }

        /**
         * A ```math fence → display math: each formula line (a trailing `\\` and `\begin`/`\end`
         * lines removed) is one atomic rendered line. False if nothing renders (then it is code).
         */
        private fun mathFence(n: ASTNode): Boolean {
            val b = OffsetMap.Builder()
            val lines = ArrayList<Span>()
            val atoms = ArrayList<Atom>()
            val styles = ArrayList<StyleSpan>()
            val frame = ArrayList<Span>()
            for (c in n.children.filter { it.type.name == "CODE_FENCE_CONTENT" }) {
                val whole = trim(Span(c.startOffset, c.endOffset))
                var end = whole.end
                if (end - whole.start >= 2 && src.startsWith("\\\\", end - 2)) end = trimEnd(Span(whole.start, end - 2)).end
                val line = Span(whole.start, end)
                val latex = src.substring(line.start, line.end)
                val m = if (line.isEmpty || ENVIRONMENT.matches(latex)) null else Latex.render(latex)
                if (m == null || m.text.isBlank()) {
                    if (!whole.isEmpty) frame += whole
                    continue
                }
                if (end < whole.end) frame += Span(end, whole.end)
                if (b.renderedLength > 0) {
                    val nl = lineStart(line.start) - 1
                    b.mapped("\n", nl, nl + 1)
                }
                val r0 = b.renderedLength
                b.mapped(m.text, line.start, line.end)
                for (st in m.styles) styles += st.copy(rendered = Span(st.rendered.start + r0, st.rendered.end + r0))
                styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.MATH)
                atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.MATH)
                lines += line
            }
            if (lines.isEmpty()) return false
            for (c in n.children) if (c.type.name in setOf("CODE_FENCE_START", "CODE_FENCE_END", "FENCE_LANG")) mark(c)
            markup += frame
            val (text, map) = b.build()
            val inline = InlineText(text, map, atoms, emptyList(), styles.sortedBy { it.rendered.start })
            blocks += Block(
                BlockKind.MATH, Span(n.startOffset, n.endOffset), inline, lines = lines, context = takeContext(),
                content = Span(lines.first().start, lines.last().end),
            )
            return true
        }

        private fun codeBlock(n: ASTNode) {
            val codeLines = n.children.filter { it.type.name == "CODE_LINE" }
            val lines = codeLines.map { trimEnd(trimStart(Span(it.startOffset, it.endOffset))) }.filter { !it.isEmpty }
            val content = Span(lineStart(n.startOffset), n.endOffset)
            blocks += Block(
                BlockKind.CODE, Span(n.startOffset, n.endOffset), verbatim(content, n.startOffset - lineStart(n.startOffset) + 4),
                lines = lines, context = takeContext(), content = content,
            )
        }

        private fun table(n: ASTNode) {
            val rows = ArrayList<TableRow>()
            for (c in n.children) {
                when (c.type.name) {
                    "HEADER", "ROW" -> {
                        val cells = ArrayList<Span>()
                        val inlines = ArrayList<InlineText>()
                        for (cell in c.children) {
                            when (cell.type.name) {
                                // Empty cells are kept (as empty spans), so that columns stay aligned.
                                "CELL" -> trim(Span(cell.startOffset, cell.endOffset)).let {
                                    cells += it
                                    val inline = InlineBuilder(src, defs).apply { trimmedContent(cell) }.build()
                                    markup += inline.map.gapSpans()
                                    inlines += inline
                                }
                                "TABLE_SEPARATOR" -> mark(cell)
                            }
                        }
                        // A row that a diff view hides entirely (SPEC.md → Diffs) is dropped.
                        val hiddenRow = inlines.all { it.text.isBlank() } &&
                            src.substring(c.startOffset, c.endOffset).contains(CriticMarkup.HIDDEN)
                        if (!hiddenRow) rows += TableRow(Span(c.startOffset, c.endOffset), cells, inlines, header = c.type.name == "HEADER")
                    }
                    "TABLE_SEPARATOR" -> mark(c)
                }
            }
            blocks += Block(BlockKind.TABLE, Span(n.startOffset, n.endOffset), rows = rows, context = takeContext())
        }

        private fun htmlBlock(n: ASTNode) {
            val span = Span(n.startOffset, n.endOffset)
            val html = src.substring(span.start, span.end)
            // A lone <div class="…"> or </div> (Pandoc's wrappers) renders as nothing.
            // An inline <svg> figure, or a lone <img src>: an image block like ![](...).
            if (SVG_BLOCK.matches(html)) {
                mark(n)
                val title = SVG_TITLE.find(html)?.groupValues?.get(1)?.trim()
                blocks += Block(BlockKind.IMAGE, span, context = takeContext { it.copy(alt = title ?: "SVG figure", src = html.trim()) })
                return
            }
            IMG_BLOCK.matchEntire(html.trim())?.let { m ->
                val attrs = m.groupValues[1]
                val imgSrc = ATTR_SRC.find(attrs)?.groupValues?.get(1)
                if (imgSrc != null) {
                    mark(n)
                    htmlImages += imgSrc
                    val alt = ATTR_ALT.find(attrs)?.groupValues?.get(1)
                    blocks += Block(BlockKind.IMAGE, span, context = takeContext { it.copy(alt = alt, src = imgSrc) })
                    return
                }
            }
            if (WRAPPER.matches(html)) {
                mark(n)
                return
            }
            if (html.trimStart().startsWith("<table", ignoreCase = true) && htmlTable(span)) return
            blocks += Block(
                BlockKind.HTML, span, verbatim(span, 0), lines = lineSpans(span), context = takeContext(), content = span,
            )
        }

        /** An HTML `<table>` → a TABLE block: `<tr>` rows, `<td>`/`<th>` cells (empty cells kept). */
        private fun htmlTable(span: Span): Boolean {
            val rows = ArrayList<TableRow>()
            val html = src.substring(span.start, span.end)
            // Only the outermost table's <tr> and <td> count; a nested table stays inside its cell.
            var depth = 0
            var rowStart = -1
            var cellStart = -1
            var cells = ArrayList<Span>()
            var inlines = ArrayList<InlineText>()
            var inHead = false
            var thCells = false
            for (t in TAG.findAll(html)) {
                val name = t.groupValues[2].lowercase()
                val closing = t.groupValues[1] == "/"
                val at = span.start + t.range.first
                val after = span.start + t.range.last + 1
                if (name == "table") depth += if (closing) -1 else 1
                if (depth != 1 || name == "table") continue
                when {
                    name == "thead" -> inHead = !closing
                    name == "tr" && !closing -> {
                        rowStart = at
                        cells = ArrayList()
                        inlines = ArrayList()
                        thCells = false
                    }
                    (name == "td" || name == "th") && !closing -> {
                        cellStart = after
                        if (name == "th") thCells = true
                    }
                    (name == "td" || name == "th") && closing && cellStart >= 0 -> {
                        val content = trim(Span(cellStart, at))
                        val inline = InlineBuilder(src, defs).apply { html(content.start, content.end) }.build()
                        markup += inline.map.gapSpans()
                        cells += content
                        inlines += inline
                        cellStart = -1
                    }
                    name == "tr" && closing && rowStart >= 0 -> {
                        if (cells.isNotEmpty()) rows += TableRow(Span(rowStart, after), cells, inlines, header = inHead || thCells)
                        rowStart = -1
                    }
                }
            }
            if (rows.isEmpty()) return false
            for (t in ANY_TAG.findAll(html)) markup += Span(span.start + t.range.first, span.start + t.range.last + 1)
            blocks += Block(BlockKind.TABLE, span, rows = rows, context = takeContext())
            return true
        }

        private fun lineStart(offset: Int): Int {
            var i = offset
            while (i > 0 && src[i - 1] != '\n') i--
            return i
        }

        /**
         * Code and HTML as rendered text: line by line, with up to [indent] leading spaces of
         * each line treated as structure (block or list indentation), newlines kept.
         */
        private fun verbatim(span: Span, indent: Int): InlineText {
            val b = OffsetMap.Builder()
            var line = span.start
            while (span.end > span.start && line <= span.end) {
                val nl = src.indexOf('\n', line).let { if (it < 0 || it > span.end) span.end else it }
                var t = line
                while (t < nl && t - line < indent && src[t] == ' ') t++
                b.structureGap(line, t)
                var e = nl
                if (e > t && src[e - 1] == '\r') e--
                textSkippingHidden(b, src, t, e)
                b.structureGap(e, nl)
                if (nl >= span.end) break
                b.mapped("\n", nl, nl + 1)
                line = nl + 1
            }
            val (text, map) = b.build()
            return InlineText(text, map, emptyList(), emptyList())
        }

        fun lineSpans(span: Span): List<Span> {
            val out = ArrayList<Span>()
            var start = span.start
            for (i in span.start until span.end) {
                if (src[i] == '\n') {
                    out += trim(Span(start, i))
                    start = i + 1
                }
            }
            out += trim(Span(start, span.end))
            return out.filter { !it.isEmpty }
        }

        fun trim(s: Span): Span = trimEnd(trimStart(s))

        fun trimStart(s: Span): Span {
            var a = s.start
            while (a < s.end && src[a].isWhitespace()) a++
            return Span(a, s.end)
        }

        fun trimEnd(s: Span): Span {
            var b = s.end
            while (b > s.start && src[b - 1].isWhitespace()) b--
            return Span(s.start, b)
        }
    }

    /** Builds the rendered text, offset map and atoms of one paragraph or heading. */
    private class InlineBuilder(val src: String, val defs: Map<String, String>) {
        private val b = OffsetMap.Builder()
        private val atoms = ArrayList<Atom>()
        private val hardBreaks = ArrayList<Int>()
        private val styles = ArrayList<StyleSpan>()
        private var lineStart = true
        private var lastWasHardBreak = false

        /** Inline HTML elements still open: their style applies from [r0] to the closing tag. */
        private class OpenTag(val name: String, val r0: Int, val kind: StyleSpan.Kind?, val value: String?)
        private val open = ArrayList<OpenTag>()

        fun trimmedContent(n: ASTNode) {
            // Leading and trailing whitespace of a heading or table cell is structure.
            val kids = n.children
            val first = kids.indexOfFirst { it.type.name != "WHITE_SPACE" }
            val last = kids.indexOfLast { it.type.name != "WHITE_SPACE" }
            if (first < 0) return
            nodes(kids.subList(first, last + 1))
        }

        fun children(n: ASTNode) = nodes(n.children)

        /** A footnote definition: `[^3]:` (source [start, end)) is structure, then [rest]. */
        fun prefixed(start: Int, end: Int, rest: List<ASTNode>) {
            b.structureGap(start, end)
            lineStart = true
            nodes(rest)
        }

        /** Markua attribute lines around a paragraph: [start, contentStart) and [contentEnd, end) are structure. */
        fun framed(start: Int, contentStart: Int, kids: List<ASTNode>, contentEnd: Int, end: Int) {
            b.structureGap(start, contentStart)
            lineStart = true
            nodes(kids)
            b.structureGap(contentEnd, end)
        }

        /** `[^4]: <https://…>`: the URL is the footnote's text. */
        fun urlDefinition(start: Int, destStart: Int, destEnd: Int, end: Int) {
            b.structureGap(start, destStart)
            var u0 = destStart
            var u1 = destEnd
            if (src[u0] == '<' && u1 - u0 >= 2 && src[u1 - 1] == '>') {
                b.inlineGap(u0, u0 + 1)
                u0++
                u1--
            }
            val r0 = b.renderedLength
            b.text(src, u0, u1)
            atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.URL)
            styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.LINK, src.substring(u0, u1))
            b.inlineGap(u1, destEnd)
            b.structureGap(destEnd, end)
        }

        /**
         * Raw HTML text (an HTML table cell): tags become styles, `$`…`$` math is rendered,
         * line breaks and indentation collapse to one space.
         */
        fun html(start: Int, end: Int) {
            var t = start
            var m = HTML_TOKEN.find(src, start)
            while (m != null && m.range.last < end) {
                val ms = m.range.first
                val me = m.range.last + 1
                text(t, ms)
                val tok = m.value
                when {
                    tok.startsWith("<") -> htmlTag(ms, me)
                    tok.startsWith("$") -> math(ms, ms + 2, me - 2, me)
                    tok.startsWith("&") -> {
                        b.mapped(ENTITIES[tok] ?: tok, ms, me)
                        lineStart = false
                    }
                    else -> b.mapped(" ", ms, me)
                }
                t = me
                m = HTML_TOKEN.find(src, me)
            }
            text(t, end)
        }

        /** Inline nodes; `$` `code` `$` arriving as loose siblings (after an HTML tag) is math too. */
        private fun nodes(kids: List<ASTNode>) {
            var i = 0
            while (i < kids.size) {
                val c = kids[i]
                val code = kids.getOrNull(i + 1)
                val close = kids.getOrNull(i + 2)
                if (c.type.name == "DOLLAR" && code?.type?.name == "CODE_SPAN" && close?.type?.name == "DOLLAR" &&
                    c.endOffset == code.startOffset && code.endOffset == close.startOffset
                ) {
                    val (a, z) = codeInner(code)
                    math(c.startOffset, a, z, close.endOffset)
                    i += 3
                } else {
                    inline(c)
                    i++
                }
            }
        }

        private fun codeInner(n: ASTNode): Pair<Int, Int> {
            val kids = n.children
            val openTicks = kids.takeWhile { it.type.name == "BACKTICK" || it.type.name == "ESCAPED_BACKTICKS" }
            val closeTicks = kids.takeLastWhile { it.type.name == "BACKTICK" || it.type.name == "ESCAPED_BACKTICKS" }
            val a = openTicks.lastOrNull()?.endOffset ?: n.startOffset
            val z = closeTicks.firstOrNull()?.startOffset ?: n.endOffset
            return a to maxOf(a, z)
        }

        /**
         * LaTeX math: source [open, close) with the formula at [contentStart, contentEnd); the
         * delimiters are inline markup, the formula one atomic run of styled Unicode text.
         */
        private fun math(open: Int, contentStart: Int, contentEnd: Int, close: Int) {
            val m = Latex.render(src.substring(contentStart, contentEnd))
            if (m.text.isBlank()) {
                b.inlineGap(open, close)
                return
            }
            b.inlineGap(open, contentStart)
            val r0 = b.renderedLength
            b.mapped(m.text, contentStart, contentEnd)
            for (st in m.styles) styles += st.copy(rendered = Span(st.rendered.start + r0, st.rendered.end + r0))
            styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.MATH)
            atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.MATH)
            b.inlineGap(contentEnd, close)
            lineStart = false
            lastWasHardBreak = false
        }

        /**
         * Inline HTML (SPEC.md → Rendered review → HTML): known formatting tags render as the
         * style they stand for and the tags themselves as nothing; unknown tags stay visible.
         */
        private fun htmlTag(s: Int, e: Int) {
            val m = TAG.matchEntire(src.substring(s, e))
            val name = m?.groupValues?.get(2)?.lowercase()
            if (m == null || name == null || name !in INLINE_TAGS) {
                val r0 = b.renderedLength
                text(s, e)
                styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.HTML)
                return
            }
            if (name == "br") {
                hardBreaks += b.renderedLength
                b.mapped("\n", s, e)
                lastWasHardBreak = true
                lineStart = false
                return
            }
            b.inlineGap(s, e)
            val closing = m.groupValues[1] == "/"
            val selfClosing = m.groupValues[4] == "/"
            if (closing) {
                val k = open.indexOfLast { it.name == name }
                if (k >= 0) {
                    val t = open.removeAt(k)
                    if (t.kind != null && b.renderedLength > t.r0) styles += StyleSpan(Span(t.r0, b.renderedLength), t.kind, t.value)
                }
            } else if (!selfClosing) {
                val (kind, value) = tagStyle(name, m.groupValues[3])
                open += OpenTag(name, b.renderedLength, kind, value)
            }
        }

        private fun tagStyle(name: String, attrs: String): Pair<StyleSpan.Kind?, String?> = when (name) {
            "sup" -> StyleSpan.Kind.SUP to null
            "sub" -> StyleSpan.Kind.SUB to null
            "strong", "b" -> StyleSpan.Kind.STRONG to null
            "em", "i", "cite", "var", "dfn" -> StyleSpan.Kind.EMPHASIS to null
            "code", "kbd", "samp", "tt" -> StyleSpan.Kind.MONO to null
            "s", "del", "strike" -> StyleSpan.Kind.STRIKE to null
            "a" -> StyleSpan.Kind.LINK to HREF.find(attrs)?.groupValues?.get(1)
            else -> {
                val color = (CSS_COLOR.find(attrs) ?: FONT_COLOR.find(attrs))?.groupValues?.get(1)?.let(::cssColor)
                when {
                    color != null -> StyleSpan.Kind.COLOR to color
                    attrs.contains("smallcaps") || attrs.contains("small-caps") -> StyleSpan.Kind.SMALLCAPS to null
                    CLASS_MATH.containsMatchIn(attrs) -> StyleSpan.Kind.MATH to null
                    else -> null to null
                }
            }
        }

        private fun text(start: Int, end: Int) {
            if (start >= end) return
            // Backslash escapes: the backslash renders as nothing and belongs to the next
            // character, so it is a structure gap (never widened onto a neighbouring unit).
            var i = start
            var runStart = start
            while (i < end) {
                if (src[i] == '\\' && i + 1 < end && isAsciiPunct(src[i + 1])) {
                    textSkippingHidden(b, src, runStart, i)
                    b.structureGap(i, i + 1)
                    runStart = i + 1
                    i += 2
                } else {
                    i++
                }
            }
            textSkippingHidden(b, src, runStart, end)
            lineStart = false
            lastWasHardBreak = false
        }

        private fun isAsciiPunct(c: Char) = c in "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

        private fun inline(n: ASTNode) {
            val s = n.startOffset
            val e = n.endOffset
            when (n.type.name) {
                "EOL" -> {
                    if (lastWasHardBreak) {
                        b.structureGap(s, e)
                    } else {
                        b.mapped(" ", s, e)
                    }
                    lineStart = true
                    lastWasHardBreak = false
                }
                "HARD_LINE_BREAK" -> {
                    hardBreaks += b.renderedLength
                    b.mapped("\n", s, e)
                    // The token may or may not include the newline itself.
                    lastWasHardBreak = !src.substring(s, e).endsWith("\n")
                    lineStart = !lastWasHardBreak
                }
                "WHITE_SPACE" -> if (lineStart) b.structureGap(s, e) else text(s, e)
                "BLOCK_QUOTE" -> b.structureGap(s, e)
                "EMPH", "STRONG", "STRIKETHROUGH" -> {
                    if (n.children.isEmpty()) {
                        b.inlineGap(s, e)
                    } else {
                        val r0 = b.renderedLength
                        delimited(n)
                        val kind = when (n.type.name) {
                            "EMPH" -> StyleSpan.Kind.EMPHASIS
                            "STRONG" -> StyleSpan.Kind.STRONG
                            else -> StyleSpan.Kind.STRIKE
                        }
                        if (b.renderedLength > r0) styles += StyleSpan(Span(r0, b.renderedLength), kind)
                    }
                }
                "~" -> b.inlineGap(s, e)
                "CODE_SPAN" -> {
                    val kids = n.children
                    val open = kids.takeWhile { it.type.name == "BACKTICK" || it.type.name == "ESCAPED_BACKTICKS" }
                    val close = kids.takeLastWhile { it.type.name == "BACKTICK" || it.type.name == "ESCAPED_BACKTICKS" }
                    val innerStart = open.lastOrNull()?.endOffset ?: s
                    val innerEnd = close.firstOrNull()?.startOffset ?: e
                    b.inlineGap(s, innerStart)
                    val r0 = b.renderedLength
                    if (innerEnd > innerStart) {
                        b.text(src, innerStart, innerEnd)
                        atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.CODE)
                        styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.CODE)
                    }
                    b.inlineGap(maxOf(innerStart, innerEnd), e)
                    lineStart = false
                }
                "INLINE_LINK" -> link(n)
                "FULL_REFERENCE_LINK", "SHORT_REFERENCE_LINK" -> {
                    val label = n.children.firstOrNull { it.type.name == "LINK_LABEL" }
                    val raw = label?.let { src.substring(it.startOffset, it.endOffset) }.orEmpty()
                    when {
                        n.type.name == "SHORT_REFERENCE_LINK" && raw.startsWith("[^") && raw.length > 3 ->
                            footnoteRef(s, label!!.startOffset + 2, label.endOffset - 1, e)
                        // "[text]" with no definition is not a link (CommonMark): it stays as typed.
                        MarkdownParser.label(raw) !in defs -> children(n)
                        else -> link(n)
                    }
                }
                "IMAGE" -> {
                    val r0 = b.renderedLength
                    b.mapped(IMAGE_PLACEHOLDER, s, e)
                    atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.IMAGE)
                    lineStart = false
                }
                "AUTOLINK" -> {
                    if (n.children.isEmpty()) {
                        val r0 = b.renderedLength
                        text(s, e)
                        atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.AUTOLINK)
                    } else {
                        for (c in n.children) {
                            if (c.type.name == "AUTOLINK") {
                                val r0 = b.renderedLength
                                text(c.startOffset, c.endOffset)
                                atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.AUTOLINK)
                                styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.LINK, src.substring(c.startOffset, c.endOffset))
                            } else {
                                b.inlineGap(c.startOffset, c.endOffset)
                            }
                        }
                    }
                }
                "GFM_AUTOLINK", "EMAIL_AUTOLINK" -> {
                    val r0 = b.renderedLength
                    text(s, e)
                    atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.URL)
                    styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.LINK, src.substring(s, e))
                }
                "HTML_TAG" -> htmlTag(s, e)
                "INLINE_MATH" -> {
                    val code = n.children.firstOrNull { it.type.name == "CODE_SPAN" }
                    val lead = n.children.takeWhile { it.type.name == "DOLLAR" }.lastOrNull()?.endOffset ?: s
                    val trail = n.children.takeLastWhile { it.type.name == "DOLLAR" }.firstOrNull()?.startOffset ?: e
                    val (a, z) = if (code != null) codeInner(code) else lead to maxOf(lead, trail)
                    if (z > a) math(s, a, z, e) else children(n)
                }
                else -> if (n.children.isEmpty()) text(s, e) else children(n)
            }
        }

        private fun delimited(n: ASTNode) {
            for (c in n.children) {
                when (c.type.name) {
                    "EMPH", "~" -> if (c.children.isEmpty()) b.inlineGap(c.startOffset, c.endOffset) else inline(c)
                    else -> inline(c)
                }
            }
        }

        /** `[^3]` → a superscript "3": one word, the brackets and caret are markup. */
        private fun footnoteRef(s: Int, labelStart: Int, labelEnd: Int, e: Int) {
            b.inlineGap(s, labelStart)
            val r0 = b.renderedLength
            b.text(src, labelStart, labelEnd)
            atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.FOOTNOTE)
            styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.FOOTNOTE)
            b.inlineGap(labelEnd, e)
            lineStart = false
            lastWasHardBreak = false
        }

        private fun link(n: ASTNode) {
            val textNode = n.children.firstOrNull { it.type.name == "LINK_TEXT" }
                ?: n.children.firstOrNull { it.type.name == "LINK_LABEL" }
            if (textNode == null) {
                text(n.startOffset, n.endOffset)
                return
            }
            b.inlineGap(n.startOffset, textNode.startOffset)
            val kids = textNode.children
            val r0 = b.renderedLength
            for ((i, c) in kids.withIndex()) {
                val bracket = (i == 0 && c.type.name == "[") || (i == kids.lastIndex && c.type.name == "]")
                if (bracket) b.inlineGap(c.startOffset, c.endOffset) else inline(c)
            }
            if (b.renderedLength > r0) {
                atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.LINK)
                val url = n.children.firstOrNull { it.type.name == "LINK_DESTINATION" }?.let { src.substring(it.startOffset, it.endOffset) }
                    ?: n.children.firstOrNull { it.type.name == "LINK_LABEL" }?.let { defs[MarkdownParser.label(src.substring(it.startOffset, it.endOffset))] }
                styles += StyleSpan(Span(r0, b.renderedLength), StyleSpan.Kind.LINK, url)
            }
            b.inlineGap(textNode.endOffset, n.endOffset)
            lineStart = false
        }

        fun build(): InlineText {
            val (text, map) = b.build()
            val math = INLINE_MATH.findAll(text)
                .map { Span(it.range.first, it.range.last + 1) }
                .filter { m -> atoms.none { it.rendered.overlaps(m) } }
                .map { Atom(it, Atom.Kind.MATH) }
            return InlineText(text, map, (atoms + math).sortedBy { it.rendered.start }, hardBreaks, styles.sortedBy { it.rendered.start })
        }
    }

    private val BULLETS = listOf("•", "◦", "▪")

    // Inline HTML.
    private val TAG = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9]*)\b([^>]*?)(/?)>""", RegexOption.DOT_MATCHES_ALL)
    private val INLINE_TAGS = setOf(
        // A table nested in a table cell: its structure renders as nothing, its cells as text.
        "table", "thead", "tbody", "tfoot", "tr", "td", "th", "br", "sup", "sub", "strong", "b", "em", "i", "cite", "var", "dfn", "code", "kbd", "samp", "tt",
        "s", "del", "strike", "a", "span", "font", "u", "ins", "mark", "small", "big", "abbr", "q",
    )
    private val HREF = Regex("""href\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val CSS_COLOR = Regex("""style\s*=\s*["'][^"']*?(?<![-\w])color\s*:\s*([#\w]+)""", RegexOption.IGNORE_CASE)
    private val FONT_COLOR = Regex("""color\s*=\s*["']?([#\w]+)""", RegexOption.IGNORE_CASE)
    private val CLASS_MATH = Regex("""class\s*=\s*["'][^"']*\bmath\b""", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex("""<[^>]*>""")

    /** In raw HTML: a tag, `$`…`$` math, an entity, or a line break with its indentation. */
    private val HTML_TOKEN = Regex("""<[^>]*>|[$]`[^`]*`[$]|&(?:amp|lt|gt|nbsp|quot|#39);|[ \t]*\r?\n\s*""")
    private val ENTITIES = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&nbsp;" to " ", "&quot;" to "\"", "&#39;" to "'")


    /** An HTML block that is only layout wrappers (`<div class="…">`, `</div>`): no rendered form. */
    private val WRAPPER = Regex(
        """(\s*</?(div|p|center|section|article|aside|figure|header|footer|main|nav)\b[^>]*>\s*)+""",
        RegexOption.IGNORE_CASE,
    )

    /** A Markua attribute line: `{#id}`, `{/blurb}`, `{blurb}`, `{key: value, …}`, `{word, key: value}`. */
    private val MARKUA_ATTR = Regex("""\s*\{(?:#[^\s{}]+|/?[A-Za-z][\w-]*(?:\s*[:,][^{}]*)?)\}\s*""")
    private val MARKUA_TITLE = Regex("""\btitle\s*:\s*"([^"]*)"""")
    private val MARKUA_BLURB_OPEN = Regex("""\{\s*(?:blurb|aside)\b""")
    private val MARKUA_BLURB_CLOSE = Regex("""\{\s*/(?:blurb|aside)\s*\}""")

    /** An HTML block that is one inline SVG (the figure's code itself). */
    private val SVG_BLOCK = Regex("""\s*<svg\b[\s\S]*</svg>\s*""", RegexOption.IGNORE_CASE)
    private val SVG_TITLE = Regex("""<title>([^<]*)</title>""", RegexOption.IGNORE_CASE)

    /** An HTML block that is one `<img>` tag, perhaps inside `<p>`, `<figure>`, or `<div>`. */
    private val IMG_BLOCK = Regex("""(?:<(?:p|figure|div)\b[^>]*>\s*)?<img\b([^>]*?)/?>(?:\s*</(?:p|figure|div)>)?""", RegexOption.IGNORE_CASE)
    private val ATTR_SRC = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_ALT = Regex("""\balt\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)

    /** A display-math line that only opens or closes an environment. */
    private val ENVIRONMENT = Regex("""\\(begin|end)\{[^}]*\}(\{[^}]*\})?""")

    /**
     * A CSS colour → "#rrggbb". Named colours use readable mid tones; "ntred" and "ntgreen"
     * (custom names some LaTeX templates define) count as red and green.
     */
    internal fun cssColor(raw: String): String? {
        val v = raw.trim().lowercase()
        if (v.startsWith("#")) {
            val hex = v.substring(1)
            return when {
                hex.length == 6 && hex.all { it.isDigit() || it in 'a'..'f' } -> "#$hex"
                hex.length == 3 && hex.all { it.isDigit() || it in 'a'..'f' } -> "#" + hex.map { "$it$it" }.joinToString("")
                else -> null
            }
        }
        return NAMED_COLORS[v] ?: NAMED_COLORS[v.removePrefix("nt")]
    }

    private val NAMED_COLORS = mapOf(
        "red" to "#d32f2f", "green" to "#2e7d32", "blue" to "#1976d2", "gray" to "#808080", "grey" to "#808080",
        "orange" to "#ef6c00", "purple" to "#7b1fa2", "violet" to "#7b1fa2", "magenta" to "#c2185b",
        "brown" to "#795548", "cyan" to "#0097a7", "teal" to "#00796b", "olive" to "#827717",
        "darkgray" to "#606060", "lightgray" to "#a0a0a0", "darkred" to "#b71c1c", "darkgreen" to "#1b5e20",
        "darkblue" to "#0d47a1", "yellow" to "#f9a825", "pink" to "#d81b60",
    )

    private val INLINE_MATH = Regex("""(?<![\\$])\$(?=\S)[^$\n]+(?<=\S)\$(?!\$)""")
}

/** YAML front matter: `---` on the first line, closed by `---` or `...`. */
class FrontMatter(val whole: Span, val openDelimiter: Span, val closeDelimiter: Span, val contentLines: List<Span>) {
    companion object {
        /**
         * Lines YAML front matter is made of: blank, comment, `key: value`, list item, or an
         * indented continuation. Prose ("The rollout starts in March.") is none of these.
         */
        private val YAML_LINE = Regex("""\s*|\s*#.*|\s*-(\s.*)?|\s+\S.*|[^\s:#][^:]*:(\s.*)?""")

        fun find(src: String): FrontMatter? {
            val firstEnd = src.indexOf('\n').let { if (it < 0) return null else it }
            if (src.substring(0, firstEnd).trimEnd('\r') != "---") return null
            var lineStart = firstEnd + 1
            val lines = ArrayList<Span>()
            while (lineStart <= src.length) {
                val nl = src.indexOf('\n', lineStart).let { if (it < 0) src.length else it }
                val line = src.substring(lineStart, nl).trimEnd('\r')
                if (line == "---" || line == "...") {
                    val close = Span(lineStart, lineStart + line.length)
                    return FrontMatter(Span(0, close.end), Span(0, 3), close, lines)
                }
                // A line that cannot be YAML means the opening --- was a thematic break.
                if (!YAML_LINE.matches(line)) return null
                if (line.isNotBlank()) lines += Span(lineStart, lineStart + line.trimEnd().length)
                if (nl == src.length) break
                lineStart = nl + 1
            }
            return null
        }

        /** Replaces everything in [span] except line breaks with spaces, keeping offsets. */
        fun mask(src: String, span: Span): String {
            val chars = src.toCharArray()
            for (i in span.start until span.end) if (chars[i] != '\n' && chars[i] != '\r') chars[i] = ' '
            return String(chars)
        }
    }
}
