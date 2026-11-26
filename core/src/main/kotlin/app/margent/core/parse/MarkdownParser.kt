package app.margent.core.parse

import app.margent.core.model.Atom
import app.margent.core.model.Block
import app.margent.core.model.BlockKind
import app.margent.core.model.InlineText
import app.margent.core.model.OffsetMap
import app.margent.core.model.Span
import app.margent.core.model.TableRow
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser as JbParser

/** Blocks with source offsets, plus the markup spans of the whole source. */
class ParsedSource(val blocks: List<Block>, val markup: List<Span>)

/** Placeholder rendered for an inline image (U+FFFC OBJECT REPLACEMENT CHARACTER). */
const val IMAGE_PLACEHOLDER = "￼"

/**
 * CommonMark + GFM via org.jetbrains:markdown → render-model blocks (SPEC.md → Document model).
 * YAML front matter, which the library does not know, is detected first and masked out.
 */
object MarkdownParser {
    private val parser = JbParser(GFMFlavourDescriptor(), assertionsEnabled = false, cancellationToken = CancellationToken.NonCancellable)

    fun parse(source: String): ParsedSource {
        val fm = FrontMatter.find(source)
        val masked = if (fm == null) source else FrontMatter.mask(source, fm.whole)
        val tree = parser.buildMarkdownTreeFromString(masked as CharSequence)
        val walker = Walker(source)
        if (fm != null) walker.frontMatter(fm)
        walker.container(tree)
        return ParsedSource(walker.blocks, normalise(walker.markup))
    }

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

    private class Walker(val src: String) {
        val blocks = ArrayList<Block>()
        val markup = ArrayList<Span>()

        private fun mark(n: ASTNode) = markup.add(Span(n.startOffset, n.endOffset))

        fun frontMatter(fm: FrontMatter) {
            markup += fm.openDelimiter
            markup += fm.closeDelimiter
            blocks += Block(BlockKind.FRONT_MATTER, fm.whole, lines = fm.contentLines)
        }

        fun container(node: ASTNode) {
            for (c in node.children) block(c)
        }

        private fun block(n: ASTNode) {
            when (n.type.name) {
                "MARKDOWN_FILE", "UNORDERED_LIST", "ORDERED_LIST", "LIST_ITEM" -> container(n)
                "BLOCK_QUOTE" -> if (n.children.isEmpty()) mark(n) else container(n)
                "LIST_BULLET", "LIST_NUMBER", "CHECK_BOX" -> mark(n)
                "PARAGRAPH" -> paragraph(n)
                "ATX_1", "ATX_2", "ATX_3", "ATX_4", "ATX_5", "ATX_6" -> atxHeading(n)
                "SETEXT_1", "SETEXT_2" -> setextHeading(n)
                "CODE_FENCE" -> codeFence(n)
                "CODE_BLOCK" -> codeBlock(n)
                "TABLE" -> table(n)
                "HTML_BLOCK" -> htmlBlock(n)
                "HORIZONTAL_RULE", "LINK_DEFINITION" -> mark(n)
                "EOL", "WHITE_SPACE" -> Unit
                else -> if (n.children.isNotEmpty()) container(n) else Unit
            }
        }

        private fun paragraph(n: ASTNode) {
            val meaningful = n.children.filter { it.type.name != "WHITE_SPACE" && it.type.name != "EOL" }
            if (meaningful.size == 1 && meaningful[0].type.name == "IMAGE") {
                blocks += Block(BlockKind.IMAGE, Span(n.startOffset, n.endOffset))
                return
            }
            val inline = InlineBuilder(src).apply { children(n) }.build()
            markup += inline.map.gapSpans()
            blocks += Block(BlockKind.PROSE, Span(n.startOffset, n.endOffset), inline)
        }

        private fun atxHeading(n: ASTNode) {
            val b = InlineBuilder(src)
            for (c in n.children) {
                when (c.type.name) {
                    "ATX_HEADER" -> mark(c)
                    "ATX_CONTENT" -> b.headingContent(c)
                }
            }
            heading(n, b)
        }

        private fun setextHeading(n: ASTNode) {
            val b = InlineBuilder(src)
            for (c in n.children) {
                when (c.type.name) {
                    "SETEXT_CONTENT" -> b.headingContent(c)
                    "SETEXT_1", "SETEXT_2" -> mark(c)
                }
            }
            heading(n, b)
        }

        private fun heading(n: ASTNode, b: InlineBuilder) {
            val inline = b.build()
            markup += inline.map.gapSpans()
            val content = inline.map.sourceSpan
            // The heading unit spans its content; '#' markers stay outside it.
            val span = if (inline.text.isEmpty()) Span(n.startOffset, n.endOffset) else content
            blocks += Block(BlockKind.HEADING, span, inline)
        }

        private fun codeFence(n: ASTNode) {
            val lines = ArrayList<Span>()
            for (c in n.children) {
                when (c.type.name) {
                    "CODE_FENCE_START", "CODE_FENCE_END", "FENCE_LANG" -> mark(c)
                    "CODE_FENCE_CONTENT" -> lines += trimEnd(Span(c.startOffset, c.endOffset))
                }
            }
            blocks += Block(BlockKind.CODE, Span(n.startOffset, n.endOffset), lines = lines.filter { !it.isEmpty })
        }

        private fun codeBlock(n: ASTNode) {
            val lines = n.children.filter { it.type.name == "CODE_LINE" }
                .map { trimEnd(trimStart(Span(it.startOffset, it.endOffset))) }
                .filter { !it.isEmpty }
            blocks += Block(BlockKind.CODE, Span(n.startOffset, n.endOffset), lines = lines)
        }

        private fun table(n: ASTNode) {
            val rows = ArrayList<TableRow>()
            for (c in n.children) {
                when (c.type.name) {
                    "HEADER", "ROW" -> {
                        val cells = ArrayList<Span>()
                        for (cell in c.children) {
                            when (cell.type.name) {
                                "CELL" -> trim(Span(cell.startOffset, cell.endOffset)).takeIf { !it.isEmpty }?.let { cells += it }
                                "TABLE_SEPARATOR" -> mark(cell)
                            }
                        }
                        rows += TableRow(Span(c.startOffset, c.endOffset), cells)
                    }
                    "TABLE_SEPARATOR" -> mark(c)
                }
            }
            blocks += Block(BlockKind.TABLE, Span(n.startOffset, n.endOffset), rows = rows)
        }

        private fun htmlBlock(n: ASTNode) {
            blocks += Block(BlockKind.HTML, Span(n.startOffset, n.endOffset), lines = lineSpans(Span(n.startOffset, n.endOffset)))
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
    private class InlineBuilder(val src: String) {
        private val b = OffsetMap.Builder()
        private val atoms = ArrayList<Atom>()
        private val hardBreaks = ArrayList<Int>()
        private var lineStart = true
        private var lastWasHardBreak = false

        fun headingContent(n: ASTNode) {
            // Leading and trailing whitespace of a heading is structure.
            val kids = n.children
            val first = kids.indexOfFirst { it.type.name != "WHITE_SPACE" }
            val last = kids.indexOfLast { it.type.name != "WHITE_SPACE" }
            if (first < 0) return
            for (i in first..last) inline(kids[i])
        }

        fun children(n: ASTNode) {
            for (c in n.children) inline(c)
        }

        private fun text(start: Int, end: Int) {
            if (start >= end) return
            // Backslash escapes: the backslash renders as nothing and belongs to the next
            // character, so it is a structure gap (never widened onto a neighbouring unit).
            var i = start
            var runStart = start
            while (i < end) {
                if (src[i] == '\\' && i + 1 < end && isAsciiPunct(src[i + 1])) {
                    b.text(src, runStart, i)
                    b.structureGap(i, i + 1)
                    runStart = i + 1
                    i += 2
                } else {
                    i++
                }
            }
            b.text(src, runStart, end)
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
                    if (n.children.isEmpty()) b.inlineGap(s, e) else delimited(n)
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
                    }
                    b.inlineGap(maxOf(innerStart, innerEnd), e)
                    lineStart = false
                }
                "INLINE_LINK", "FULL_REFERENCE_LINK", "SHORT_REFERENCE_LINK" -> link(n)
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
            if (b.renderedLength > r0) atoms += Atom(Span(r0, b.renderedLength), Atom.Kind.LINK)
            b.inlineGap(textNode.endOffset, n.endOffset)
            lineStart = false
        }

        fun build(): InlineText {
            val (text, map) = b.build()
            val math = INLINE_MATH.findAll(text)
                .map { Span(it.range.first, it.range.last + 1) }
                .filter { m -> atoms.none { it.kind == Atom.Kind.CODE && it.rendered.overlaps(m) } }
                .map { Atom(it, Atom.Kind.MATH) }
            return InlineText(text, map, (atoms + math).sortedBy { it.rendered.start }, hardBreaks)
        }
    }

    private val INLINE_MATH = Regex("""(?<![\\$])\$(?=\S)[^$\n]+(?<=\S)\$(?!\$)""")
}

/** YAML front matter: `---` on the first line, closed by `---` or `...`. */
class FrontMatter(val whole: Span, val openDelimiter: Span, val closeDelimiter: Span, val contentLines: List<Span>) {
    companion object {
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
