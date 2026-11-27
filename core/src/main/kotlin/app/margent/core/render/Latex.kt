package app.margent.core.render

import app.margent.core.model.Span
import app.margent.core.model.StyleSpan

/** Math as styled text: [text] plus style spans over it (sub/superscripts, italic, sans…). */
data class MathText(val text: String, val styles: List<StyleSpan>)

/**
 * LaTeX math → Unicode text with styles, for reading math inline without a TeX engine
 * (SPEC.md → Rendered review → Math). Covers the common math-mode vocabulary: Greek letters,
 * relations, operators, arrows, logic and set symbols, `\mathsf`/`\mathit`/`\mathbf`/`\mathrm`/
 * `\text`, `\mathbb`/`\mathcal` letters, accents (`\vec`, `\overline`, `\hat`…), `\frac`,
 * `\sqrt`, `\stackrel`, and sub/superscripts. Latin letters are italic as in TeX; an unknown
 * command is shown by name rather than dropped. Never throws.
 */
object Latex {
    private enum class Font { DEFAULT, ROMAN, ITALIC, BOLD, SANS, MONO, BLACKBOARD, CALLIGRAPHIC }

    private val SYMBOLS: Map<String, String> = mapOf(
        // Greek
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ϵ", "varepsilon" to "ε",
        "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "pi" to "π", "varpi" to "ϖ", "rho" to "ρ",
        "varrho" to "ϱ", "sigma" to "σ", "varsigma" to "ς", "tau" to "τ", "upsilon" to "υ", "phi" to "ϕ",
        "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
        "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        // letters and misc
        "ell" to "ℓ", "hbar" to "ℏ", "infty" to "∞", "partial" to "∂", "nabla" to "∇", "emptyset" to "∅",
        "varnothing" to "∅", "top" to "⊤", "bot" to "⊥", "square" to "□", "Box" to "□", "Diamond" to "◇",
        "checkmark" to "✓", "dagger" to "†", "ddagger" to "‡", "prime" to "′", "angle" to "∠", "degree" to "°",
        "bullet" to "•", "cdot" to "·", "circ" to "∘", "star" to "⋆", "ast" to "∗", "times" to "×", "div" to "÷",
        "pm" to "±", "mp" to "∓", "setminus" to "∖", "dots" to "…", "ldots" to "…", "cdots" to "⋯",
        "vdots" to "⋮", "ddots" to "⋱", "aleph" to "ℵ", "Re" to "ℜ", "Im" to "ℑ", "wp" to "℘",
        // logic
        "land" to "∧", "wedge" to "∧", "lor" to "∨", "vee" to "∨", "neg" to "¬", "lnot" to "¬",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄", "vdash" to "⊢", "models" to "⊨", "dashv" to "⊣",
        // sets
        "in" to "∈", "notin" to "∉", "ni" to "∋", "cup" to "∪", "cap" to "∩", "subset" to "⊂",
        "subseteq" to "⊆", "supset" to "⊃", "supseteq" to "⊇", "sqsubset" to "⊏", "sqsubseteq" to "⊑",
        "sqsupseteq" to "⊒", "sqcup" to "⊔", "sqcap" to "⊓", "uplus" to "⊎",
        "bigcup" to "⋃", "bigcap" to "⋂", "bigvee" to "⋁", "bigwedge" to "⋀", "sum" to "∑", "prod" to "∏",
        "coprod" to "∐", "int" to "∫", "oint" to "∮", "bigoplus" to "⨁", "bigotimes" to "⨂",
        // relations
        "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥", "neq" to "≠", "ne" to "≠", "equiv" to "≡",
        "approx" to "≈", "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝", "prec" to "≺",
        "preceq" to "⪯", "succ" to "≻", "succeq" to "⪰", "ll" to "≪", "gg" to "≫", "mid" to "∣",
        "nmid" to "∤", "parallel" to "∥", "perp" to "⊥", "triangleq" to "≜", "doteq" to "≐", "coloneqq" to "≔",
        "oplus" to "⊕", "otimes" to "⊗", "odot" to "⊙",
        // arrows
        "leftarrow" to "←", "gets" to "←", "rightarrow" to "→", "to" to "→", "leftrightarrow" to "↔",
        "Leftarrow" to "⇐", "Rightarrow" to "⇒", "Leftrightarrow" to "⇔", "implies" to "⇒", "impliedby" to "⇐",
        "iff" to "⇔", "Longrightarrow" to "⟹", "Longleftarrow" to "⟸", "Longleftrightarrow" to "⟺",
        "longrightarrow" to "⟶", "longleftarrow" to "⟵", "mapsto" to "↦", "longmapsto" to "⟼",
        "uparrow" to "↑", "downarrow" to "↓", "hookrightarrow" to "↪", "rightsquigarrow" to "⇝",
        // delimiters
        "langle" to "⟨", "rangle" to "⟩", "lceil" to "⌈", "rceil" to "⌉", "lfloor" to "⌊", "rfloor" to "⌋",
        "{" to "{", "}" to "}", "|" to "‖", "lbrace" to "{", "rbrace" to "}", "vert" to "|", "Vert" to "‖",
        // escaped characters
        "%" to "%", "&" to "&", "#" to "#", "$" to "$", "_" to "_",
        // named operators
        "bmod" to " mod ", "mod" to " mod ", "log" to "log", "ln" to "ln", "exp" to "exp", "min" to "min",
        "max" to "max", "sup" to "sup", "inf" to "inf", "lim" to "lim", "det" to "det", "dim" to "dim",
        "ker" to "ker", "deg" to "deg", "gcd" to "gcd", "sin" to "sin", "cos" to "cos", "tan" to "tan",
    )

    /** Binary operators and relations get spaces around them, as TeX does. */
    private val SPACED = setOf(
        "∧", "∨", "⇒", "⇐", "⇔", "⟹", "⟸", "⟺", "→", "←", "↔", "⟶", "⟵", "↦", "∈", "∉", "∋",
        "∪", "∩", "⊂", "⊆", "⊃", "⊇", "⊏", "⊑", "⊒", "⊔", "⊓", "≤", "≥", "≠", "≡", "≈", "∼", "≃", "≅",
        "≺", "⪯", "≻", "⪰", "∣", "≜", "≔", "⊕", "⊗", "×", "⊢", "⊨", "=", "<", ">", "+", "−", "±", "↪", "⇝",
        "·", "∘", "∖", "⊎", "∝",
    )

    private val SPACING = mapOf("," to " ", ";" to " ", ":" to " ", "!" to "", " " to " ", "quad" to "  ", "qquad" to "    ")
    private val FONTS = mapOf(
        "mathsf" to Font.SANS, "textsf" to Font.SANS, "mathit" to Font.ITALIC, "textit" to Font.ITALIC,
        "mathbf" to Font.BOLD, "textbf" to Font.BOLD, "boldsymbol" to Font.BOLD, "mathrm" to Font.ROMAN,
        "text" to Font.ROMAN, "textrm" to Font.ROMAN, "mbox" to Font.ROMAN, "operatorname" to Font.ROMAN,
        "mathtt" to Font.MONO, "texttt" to Font.MONO, "mathbb" to Font.BLACKBOARD, "mathcal" to Font.CALLIGRAPHIC,
        "mathscr" to Font.CALLIGRAPHIC,
    )
    private val ACCENTS = mapOf(
        "overline" to "̅", "bar" to "̄", "hat" to "̂", "widehat" to "̂",
        "tilde" to "̃", "widetilde" to "̃", "dot" to "̇", "ddot" to "̈", "underline" to "̲",
    )
    private val IGNORED = setOf(
        "left", "right", "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr", "displaystyle",
        "textstyle", "limits", "nolimits", "middle", "mathord", "mathbin", "mathrel",
    )

    private val BLACKBOARD = mapOf('C' to "ℂ", 'H' to "ℍ", 'N' to "ℕ", 'P' to "ℙ", 'Q' to "ℚ", 'R' to "ℝ", 'Z' to "ℤ")
    private val CALLIGRAPHIC = mapOf(
        'B' to "ℬ", 'E' to "ℰ", 'F' to "ℱ", 'H' to "ℋ", 'I' to "ℐ", 'L' to "ℒ", 'M' to "ℳ", 'R' to "ℛ",
        'e' to "ℯ", 'g' to "ℊ", 'o' to "ℴ",
    )

    /** Unicode Mathematical Alphanumeric Symbols: double-struck and script letters and digits. */
    private fun alphabet(c: Char, upper: Int, lower: Int, digit: Int?): String? {
        val cp = when (c) {
            in 'A'..'Z' -> upper + (c - 'A')
            in 'a'..'z' -> lower + (c - 'a')
            in '0'..'9' -> digit?.let { it + (c - '0') } ?: return null
            else -> return null
        }
        return String(Character.toChars(cp))
    }

    /** Big operators take a space after their limits. */
    private val BIG = setOf("⋁", "⋀", "⋃", "⋂", "∑", "∏", "∐", "∫", "∮", "⨁", "⨂")

    fun render(latex: String): MathText {
        val r = Renderer(latex)
        return try {
            r.sequence(stopAtBrace = false, font = Font.DEFAULT)
            r.result()
        } catch (_: Exception) {
            MathText(latex, emptyList())
        }
    }

    private class Renderer(val src: String) {
        var i = 0
        var scriptOfBig = false
        val out = StringBuilder()
        val styles = ArrayList<StyleSpan>()

        fun result(): MathText {
            // Tidy spacing: no doubles, none at the ends.
            return MathText(out.toString(), styles).let { tidy(it) }
        }

        private fun style(from: Int, kind: StyleSpan.Kind) {
            if (out.length > from) styles += StyleSpan(Span(from, out.length), kind)
        }

        /** Reads until the end or (with [stopAtBrace]) the matching '}'. */
        fun sequence(stopAtBrace: Boolean, font: Font) {
            while (i < src.length) {
                val c = src[i]
                when {
                    c == '}' -> {
                        i++
                        if (stopAtBrace) return
                    }
                    c == '{' -> {
                        i++
                        val save = groupStart
                        groupStart = out.length
                        sequence(stopAtBrace = true, font = font)
                        groupStart = save
                    }
                    c == '^' || c == '_' -> {
                        i++
                        // A script attaches to what precedes it, even to a spaced operator.
                        val spaced = out.endsWith(" ")
                        trimSpace()
                        val big = BIG.any { out.endsWith(it) } || scriptOfBig
                        val from = out.length
                        val save = groupStart
                        groupStart = out.length
                        scriptDepth++
                        argument(font)
                        scriptDepth--
                        groupStart = save
                        style(from, if (c == '^') StyleSpan.Kind.SUP else StyleSpan.Kind.SUB)
                        scriptOfBig = big && (src.getOrNull(i) == '_' || src.getOrNull(i) == '^')
                        if (spaced || big) out.append(' ')
                    }
                    c == '\\' -> command(font)
                    c.isWhitespace() -> {
                        i++
                        if (font == Font.ROMAN || font == Font.MONO) appendRaw(" ")
                    }
                    c == '~' -> {
                        i++
                        appendRaw(" ")
                    }
                    else -> {
                        i++
                        char(c, font)
                    }
                }
            }
        }

        /** One argument: a group or a single token. */
        fun argument(font: Font) {
            while (i < src.length && src[i] == ' ') i++
            if (i >= src.length) return
            when (src[i]) {
                '{' -> {
                    i++
                    sequence(stopAtBrace = true, font = font)
                }
                '\\' -> command(font)
                else -> char(src[i++], font)
            }
        }

        private fun readName(): String {
            val start = i
            if (i < src.length && src[i].isLetter()) {
                while (i < src.length && src[i].isLetter()) i++
            } else if (i < src.length) {
                i++
            }
            return src.substring(start, i)
        }

        fun command(font: Font) {
            i++ // backslash
            val name = readName()
            FONTS[name]?.let { f ->
                val from = out.length
                argument(f)
                when (f) {
                    Font.SANS -> style(from, StyleSpan.Kind.SANS)
                    Font.ITALIC -> style(from, StyleSpan.Kind.EMPHASIS)
                    Font.BOLD -> style(from, StyleSpan.Kind.STRONG)
                    Font.MONO -> style(from, StyleSpan.Kind.MONO)
                    else -> Unit
                }
                return
            }
            // \vec{x} → bold x (ISO 80000-2): a combining arrow (U+20D7) is missing from common
            // serif fonts, and the fallback glyph collides with what follows.
            if (name == "vec") {
                val from = out.length
                argument(font)
                style(from, StyleSpan.Kind.STRONG)
                return
            }
            ACCENTS[name]?.let { mark ->
                val from = out.length
                argument(font)
                // A combining mark after every character of the argument (\overline{ab} → a̅b̅).
                val inner = out.substring(from)
                out.setLength(from)
                for ((k, ch) in inner.withIndex()) {
                    out.append(ch)
                    val pairStart = Character.isHighSurrogate(ch) && k + 1 < inner.length
                    if (!ch.isWhitespace() && !pairStart) out.append(mark)
                }
                // Styles recorded inside the argument predate the inserted marks; widen them.
                remap(from, inner.length)
                return
            }
            SPACING[name]?.let {
                // A thin space next to a space or an operator's padding adds nothing.
                if (it == "\u2009" && (out.isEmpty() || out.last() == ' ' || src.getOrNull(i)?.let { n -> n == '\\' } == true && nextIsSpacedSymbol())) return
                appendRaw(it)
                return
            }
            when (name) {
                "frac", "dfrac", "tfrac" -> {
                    val a = capture(font)
                    val b = capture(font)
                    appendGroup(a)
                    appendRaw("/")
                    appendGroup(b)
                    return
                }
                "sqrt" -> {
                    appendRaw("√")
                    appendGroup(capture(font))
                    return
                }
                "stackrel", "overset" -> {
                    // \stackrel{?}{=}: the relation, then the annotation as a superscript.
                    val over = capture(font)
                    argument(font)
                    // The annotation sits right on the relation, before its trailing space.
                    val spaced = out.endsWith(" ")
                    if (spaced) out.setLength(out.length - 1)
                    val after = out.length
                    out.append(over.text)
                    for (s in over.styles) styles += StyleSpan(Span(s.rendered.start + after, s.rendered.end + after), s.kind)
                    if (out.length > after) styles += StyleSpan(Span(after, out.length), StyleSpan.Kind.SUP)
                    if (spaced) out.append(' ')
                    return
                }
                // Environments (aligned, cases…) only frame the content; lines are split by the caller.
                "begin", "end" -> {
                    capture(font)
                    return
                }
                "\\" -> {
                    appendRaw(" ")
                    return
                }
                "not" -> {
                    val from = out.length
                    argument(font)
                    if (out.length > from) out.append('̸')
                    return
                }
            }
            if (name in IGNORED) return
            SYMBOLS[name]?.let { sym ->
                if (sym.trim() in SPACED && sym.isNotBlank()) appendSpaced(sym) else appendRaw(sym)
                return
            }
            // Unknown: show its name in roman, so nothing silently disappears.
            appendRaw(name)
        }

        /** Renders one argument into a separate result (for \frac, \sqrt, \stackrel). */
        private fun capture(font: Font): MathText {
            val saveOut = out.toString()
            val saveStyles = ArrayList(styles)
            out.setLength(0)
            styles.clear()
            argument(font)
            val captured = MathText(out.toString(), ArrayList(styles))
            out.setLength(0)
            out.append(saveOut)
            styles.clear()
            styles.addAll(saveStyles)
            return captured
        }

        private fun appendGroup(m: MathText) {
            val needParens = m.text.length > 1 && m.text.any { !it.isLetterOrDigit() || it == ' ' }
            if (needParens) appendRaw("(")
            val at = out.length
            out.append(m.text)
            for (s in m.styles) styles += StyleSpan(Span(s.rendered.start + at, s.rendered.end + at), s.kind)
            if (needParens) appendRaw(")")
        }

        /** After combining marks were inserted, stretch styles that covered the argument. */
        private fun remap(from: Int, originalLength: Int) {
            val added = out.length - from - originalLength
            if (added <= 0) return
            for (k in styles.indices) {
                val s = styles[k]
                if (s.rendered.end >= from + originalLength && s.rendered.start <= from) {
                    styles[k] = s.copy(rendered = Span(s.rendered.start, s.rendered.end + added))
                } else if (s.rendered.start >= from) {
                    // Inside the argument: approximate by covering the whole marked argument.
                    styles[k] = s.copy(rendered = Span(from, out.length))
                }
            }
        }

        private fun appendRaw(s: String) {
            out.append(s)
        }

        /** Inside a sub/superscript, TeX drops the padding around operators and punctuation. */
        var scriptDepth = 0

        private fun appendSpaced(sym: String) {
            trimThin()
            if (scriptDepth > 0) {
                trimSpace()
                out.append(sym)
                return
            }
            if (out.isNotEmpty() && out.last() != ' ' && out.last() != '(' && out.last() != '[' && out.last() != '{') out.append(' ')
            out.append(sym)
            out.append(' ')
        }

        private fun trimThin() {
            while (out.isNotEmpty() && out.last() == '\u2009') out.setLength(out.length - 1)
        }

        private fun trimSpace() {
            while (out.isNotEmpty() && (out.last() == ' ' || out.last() == '\u2009')) out.setLength(out.length - 1)
        }

        /** Group start of the innermost group being rendered (a sign right after it is unary). */
        var groupStart = 0

        /** Whether the text so far ends with an operand (so a following sign is binary). */
        private fun afterOperand(): Boolean {
            if (out.length <= groupStart) return false
            var k = out.length - 1
            while (k >= groupStart && (out[k] == ' ' || out[k] == '\u2009')) k--
            if (k < groupStart) return false
            val last = out[k]
            return last.isLetterOrDigit() || last in ")]}′'%!∅∞⊤⊥…ℓ" || Character.isLowSurrogate(last) ||
                last in "\u20D7\u0305\u0302\u0303\u0304\u0307\u0308\u0338"
        }

        fun char(c: Char, font: Font) {
            when (font) {
                Font.BLACKBOARD -> (BLACKBOARD[c] ?: alphabet(c, 0x1D538, 0x1D552, 0x1D7D8))?.let { appendRaw(it); return }
                Font.CALLIGRAPHIC -> (CALLIGRAPHIC[c] ?: alphabet(c, 0x1D49C, 0x1D4B6, null))?.let { appendRaw(it); return }
                else -> Unit
            }
            val s = c.toString()
            val math = font != Font.ROMAN && font != Font.MONO
            val next = src.getOrNull(i)
            when {
                // ":=" and "==" are one operator.
                math && (c == ':' || c == '=') && next == '=' -> {
                    i++
                    appendSpaced("$c=")
                }
                // A sign is binary only after an operand; "-19", "^{-1}", "[-A" are unary.
                math && (c == '-' || c == '+') && !afterOperand() -> out.append(if (c == '-') "−" else "+")
                math && c == '-' -> appendSpaced("−")
                math && s in SPACED -> appendSpaced(s)
                math && (c == ',' || c == ';' || c == ':') -> {
                    trimSpace()
                    out.append(c)
                    if (scriptDepth == 0) out.append(' ')
                }
                math && c == '\'' -> out.append('′')
                // Alignment points of aligned/cases render as nothing.
                math && c == '&' -> Unit
                c.isLetter() && font == Font.DEFAULT -> {
                    // Variables are italic in math.
                    val from = out.length
                    out.append(c)
                    style(from, StyleSpan.Kind.EMPHASIS)
                }
                else -> out.append(c)
            }
        }

        private fun nextIsSpacedSymbol(): Boolean {
            val m = Regex("""\\([a-zA-Z]+)""").find(src, i) ?: return false
            if (m.range.first != i) return false
            val sym = SYMBOLS[m.groupValues[1]] ?: return false
            return sym.trim() in SPACED
        }

        private fun tidy(m: MathText): MathText {
            val text = m.text
            val newIndex = IntArray(text.length + 1)
            val sb = StringBuilder()
            for (k in text.indices) {
                newIndex[k] = sb.length
                val c = text[k]
                val isSpace = c == ' ' || c == '\u2009'
                val drop = isSpace && (
                    sb.isEmpty() || sb.last() == ' ' || sb.last() == '\u2009' ||
                        k == text.lastIndex || text[k + 1] in ",;)]}" || text[k + 1] == ' '
                    )
                if (!drop) sb.append(c)
            }
            newIndex[text.length] = sb.length
            val t = sb.toString().trimEnd()
            val styles = m.styles.mapNotNull { st ->
                val a = newIndex[st.rendered.start.coerceIn(0, text.length)].coerceAtMost(t.length)
                val b = newIndex[st.rendered.end.coerceIn(0, text.length)].coerceAtMost(t.length)
                if (a < b) st.copy(rendered = Span(a, b)) else null
            }
            return MathText(t, styles)
        }
    }
}
