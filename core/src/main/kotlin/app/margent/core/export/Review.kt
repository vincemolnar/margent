package app.margent.core.export

import app.margent.core.model.AnchorStatus
import app.margent.core.model.Annotation
import app.margent.core.model.BlockKind
import app.margent.core.model.Document
import app.margent.core.model.UnitKind

/**
 * SPEC.md → Claude Code round trip → Sharing back: the review as annotated Markdown
 * (CriticMarkup) or as a notes-only list.
 */
object Review {
    /** A note's voice clips, for the "(voice)" rules. */
    data class Voice(val transcribed: Boolean, val pending: Boolean)

    private val CRITIC = Regex("""\{==|\{>>|\{\+\+|\{--|\{~~|==\}|<<\}""")

    /** If the source already contains CriticMarkup delimiters, only Notes only is safe. */
    fun sourceHasCriticMarkup(source: String): Boolean = CRITIC.containsMatchIn(source)

    private const val PENDING = "(voice note, not transcribed; audio in the bundle)"

    /** The comment text of a note: text, "(voice)" when dictated, pending voice explained. */
    fun noteText(a: Annotation, voice: Voice?): String {
        val t = a.text.trim()
        return when {
            voice == null -> t
            t.isEmpty() && voice.pending -> PENDING
            voice.pending -> "(voice) $t $PENDING"
            else -> "(voice) $t"
        }.replace("<<}", "<< }").replace("==}", "= =}")
    }

    private fun frontMatter(name: String, sha: String, reviewed: String, count: Int) = buildString {
        appendLine("---")
        appendLine("margent: review/1")
        appendLine("document: $name")
        appendLine("sha256: $sha")
        appendLine("reviewed: $reviewed")
        appendLine("notes: $count")
        appendLine("---")
    }

    private fun lineOf(source: String, offset: Int): Int = source.substring(0, offset.coerceIn(0, source.length)).count { it == '\n' } + 1

    private fun firstLine(text: String) = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty().take(120)

    private fun lastLine(text: String) = text.lineSequence().lastOrNull { it.isNotBlank() }?.trim().orEmpty().take(120)

    /**
     * Annotated Markdown: notes inline in prose blocks (paragraphs, headings, list items,
     * blockquotes); notes on tables, code, images and HTML in a final "Notes on blocks" list;
     * detached notes at the end.
     */
    fun annotated(
        doc: Document,
        name: String,
        reviewedIso: String,
        annotations: List<Annotation>,
        voice: Map<String, Voice>,
        instruction: String?,
    ): String {
        val src = doc.source
        val anchored = annotations.filter { it.status == AnchorStatus.ANCHORED && it.target.end <= src.length }
        val detached = annotations.filter { it.status == AnchorStatus.ORPHANED }

        fun blockOf(a: Annotation) = doc.blocks.firstOrNull { b ->
            a.target.start >= b.source.start && a.target.start < maxOf(b.source.end, b.source.start + 1)
        }

        fun blockKind(a: Annotation): BlockKind? = blockOf(a)?.kind

        // A range note (SPEC.md → Range selection) that runs past the end of its first block.
        fun crossesBlocks(a: Annotation): Boolean = blockOf(a)?.let { a.target.end > it.source.end } ?: false

        val prose = setOf(BlockKind.PROSE, BlockKind.HEADING)
        val inline = anchored.filter { blockKind(it) in prose && !crossesBlocks(it) }
        val onBlocks = anchored.filter { blockKind(it) !in prose || crossesBlocks(it) }

        // Inline insertions, applied right to left so offsets stay valid. At one offset the
        // text must read: closer (rank 0), sentence comment (1), opener (2). Each insert lands
        // before earlier ones at the same index, so they are inserted in descending rank.
        data class Insert(val at: Int, val text: String, val rank: Int)
        val inserts = ArrayList<Insert>()
        val words = inline.filter { it.target.unitKind == UnitKind.WORD }
        for (a in inline) {
            val t = a.target
            val comment = noteText(a, voice[a.id])
            val nestedWords = a.target.unitKind == UnitKind.SENTENCE &&
                words.any { w -> w.target.start >= t.start && w.target.end <= t.end }
            if (nestedWords) {
                // CriticMarkup cannot nest: the sentence's note follows it as a plain comment.
                inserts += Insert(t.end, "{>>(sentence) $comment<<}", 1)
            } else {
                inserts += Insert(t.start, "{==", 2)
                inserts += Insert(t.end, "==}{>>$comment<<}", 0)
            }
        }
        val body = StringBuilder(src)
        for (ins in inserts.sortedWith(compareByDescending<Insert> { it.at }.thenByDescending { it.rank })) {
            body.insert(ins.at, ins.text)
        }

        return buildString {
            append(frontMatter(name, Exporter.sha256(src.toByteArray(Charsets.UTF_8)), reviewedIso, annotations.size))
            appendLine("<!-- Margent review. {==text==}{>>note<<} = a reviewer note on the highlighted text (CriticMarkup). -->")
            appendLine()
            if (!instruction.isNullOrBlank()) {
                appendLine("> Instruction: ${instruction.trim()}")
                appendLine()
            }
            append(body)
            if (!body.endsWith("\n")) appendLine()
            if (onBlocks.isNotEmpty()) {
                appendLine()
                appendLine("## Notes on blocks")
                appendLine()
                for (a in onBlocks.sortedBy { it.target.start }) {
                    val from = lineOf(src, a.target.start)
                    val to = lineOf(src, a.target.end - 1)
                    val lines = if (from == to) "line $from" else "lines $from–$to"
                    if (crossesBlocks(a)) {
                        appendLine("- Passage, $lines, from “${firstLine(a.target.exact)}” to “${lastLine(a.target.exact)}”: ${noteText(a, voice[a.id])}")
                    } else {
                        appendLine("- ${kindName(blockKind(a))}, $lines, starting “${firstLine(a.target.exact)}”: ${noteText(a, voice[a.id])}")
                    }
                }
            }
            if (detached.isNotEmpty()) {
                appendLine()
                appendLine("## Detached notes")
                appendLine()
                for (a in detached) appendLine("- “${a.target.exact.replace('\n', ' ').take(200)}”: ${noteText(a, voice[a.id])}")
            }
        }
    }

    private fun kindName(k: BlockKind?) = when (k) {
        BlockKind.TABLE -> "Table"
        BlockKind.CODE -> "Code block"
        BlockKind.IMAGE -> "Image"
        BlockKind.HTML -> "HTML block"
        BlockKind.MATH -> "Formula"
        BlockKind.FRONT_MATTER -> "Front matter"
        else -> "Block"
    }

    /** Notes only: a numbered list of quote and note, for long documents (fewer tokens). */
    fun notesOnly(
        source: String,
        name: String,
        reviewedIso: String,
        annotations: List<Annotation>,
        voice: Map<String, Voice>,
        instruction: String?,
    ): String = buildString {
        append(frontMatter(name, Exporter.sha256(source.toByteArray(Charsets.UTF_8)), reviewedIso, annotations.size))
        appendLine("<!-- Margent review, notes only: each item quotes the reviewed text, then the note. -->")
        appendLine()
        if (!instruction.isNullOrBlank()) {
            appendLine("> Instruction: ${instruction.trim()}")
            appendLine()
        }
        val anchored = annotations.filter { it.status == AnchorStatus.ANCHORED }.sortedBy { it.target.start }
        anchored.forEachIndexed { i, a ->
            val line = lineOf(source, a.target.start)
            appendLine("${i + 1}. (line $line) “${a.target.exact.replace('\n', ' ')}”")
            appendLine("   ${noteText(a, voice[a.id])}")
        }
        val detached = annotations.filter { it.status == AnchorStatus.ORPHANED }
        if (detached.isNotEmpty()) {
            appendLine()
            appendLine("## Detached notes")
            appendLine()
            for (a in detached) appendLine("- “${a.target.exact.replace('\n', ' ')}”: ${noteText(a, voice[a.id])}")
        }
    }
}
