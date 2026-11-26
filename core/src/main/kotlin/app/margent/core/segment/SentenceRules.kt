package app.margent.core.segment

import app.margent.core.model.Span

/**
 * The sentence post-pass that ICU alone gets wrong (SPEC.md → Sentence post-pass):
 * abbreviations, Hungarian ordinals, and no-break zones. Hard line breaks are handled by the
 * caller, which feeds ICU a text where they are spaces.
 */
class SentenceRules(extraAbbreviations: Collection<String> = emptyList()) {
    private val abbreviations: Set<String> =
        (DEFAULT_ABBREVIATIONS + extraAbbreviations).map { it.lowercase() }.toSet()

    /**
     * Filters ICU's [breaks] in [text]. A break survives unless it lies inside a [noBreak]
     * zone, follows an abbreviation, or (Hungarian) follows an ordinal number whose next word
     * starts lowercase or is a month name.
     */
    fun filter(text: String, breaks: List<Int>, noBreak: List<Span>, language: String): List<Int> =
        breaks.filter { b -> keep(text, b, noBreak, language) }

    private fun keep(text: String, b: Int, noBreak: List<Span>, language: String): Boolean {
        if (noBreak.any { b > it.start && b < it.end }) return false
        val before = text.substring(0, b).trimEnd()
        val token = lastToken(before)
        if (token.isEmpty() || !token.endsWith('.')) return true
        val bare = token.trimStart('(', '[', '"', '\'', '„', '“', '‘', '«', '»')
        val lower = bare.lowercase()
        if (lower in abbreviations) {
            // "No." abbreviates "number" only before a number; otherwise it is the answer "No."
            if (lower == "no.") {
                val next = firstWord(text, b)
                return !(next.isNotEmpty() && next[0].isDigit())
            }
            // "etc." and "stb." often end a sentence: keep the break before a capital.
            if (lower in SENTENCE_FINAL) {
                val next = firstWord(text, b)
                if (next.isNotEmpty() && next[0].isUpperCase()) return true
            }
            return false
        }
        if (language == "hu" && ORDINAL.matches(bare)) {
            val next = firstWord(text, b)
            if (next.isNotEmpty() && (next[0].isLowerCase() || next.lowercase().trimEnd('.') in HU_MONTHS)) return false
        }
        return true
    }

    private fun lastToken(s: String): String {
        var i = s.length
        while (i > 0 && !s[i - 1].isWhitespace()) i--
        return s.substring(i)
    }

    private fun firstWord(s: String, from: Int): String {
        var i = from
        while (i < s.length && (s[i].isWhitespace() || s[i] in "\"'„“‘(«")) i++
        var j = i
        while (j < s.length && !s[j].isWhitespace()) j++
        return s.substring(i, j)
    }

    companion object {
        private val ORDINAL = Regex("""\d+\.""")

        /** Abbreviations that commonly end a sentence; they still break before a capital. */
        val SENTENCE_FINAL = setOf("etc.", "stb.")

        val ENGLISH = listOf("e.g.", "i.e.", "etc.", "vs.", "cf.", "Fig.", "Eq.", "Sec.", "Dr.", "Mr.", "Ms.", "No.")
        val HUNGARIAN = listOf(
            "pl.", "stb.", "ill.", "kb.", "ún.", "ld.", "vö.", "dr.", "Kft.", "Zrt.", "Bt.", "u.", "sz.", "ford.", "szerk.",
        )
        val DEFAULT_ABBREVIATIONS = ENGLISH + HUNGARIAN

        val HU_MONTHS = setOf(
            "január", "február", "március", "április", "május", "június",
            "július", "augusztus", "szeptember", "október", "november", "december",
            "jan", "febr", "márc", "ápr", "máj", "jún", "júl", "aug", "szept", "okt", "nov", "dec",
        )
    }
}
