package app.margent.core.segment

import app.margent.core.lang.Languages
import app.margent.core.model.Span

/**
 * The sentence post-pass that ICU alone gets wrong (SPEC.md → Sentence post-pass):
 * abbreviations, ordinals before month names (Hungarian, German), and no-break zones. Hard line
 * breaks are handled by the caller, which feeds ICU a text where they are spaces.
 */
class SentenceRules(extraAbbreviations: Collection<String> = emptyList()) {
    private val extra: Set<String> = extraAbbreviations.map { it.lowercase() }.toSet()

    /** English abbreviations apply to every document (citations, figures); the rest per language. */
    private fun abbreviations(language: String): Set<String> =
        ENGLISH_SET + BY_LANGUAGE[Languages.base(language)].orEmpty() + extra

    /**
     * Filters ICU's [breaks] in [text]. A break survives unless it lies inside a [noBreak]
     * zone, follows an abbreviation of the document's language (or English, or the user's
     * list), or (Hungarian, German) follows an ordinal number whose next word starts lowercase
     * or is a month name.
     */
    fun filter(text: String, breaks: List<Int>, noBreak: List<Span>, language: String): List<Int> {
        val abbreviations = abbreviations(language)
        val months = MONTHS[Languages.base(language)]
        return breaks.filter { b -> keep(text, b, noBreak, abbreviations, months) }
    }

    private fun keep(text: String, b: Int, noBreak: List<Span>, abbreviations: Set<String>, months: Set<String>?): Boolean {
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
            // "etc.", "stb.", "usw." often end a sentence: keep the break before a capital.
            if (lower in SENTENCE_FINAL) {
                val next = firstWord(text, b)
                if (next.isNotEmpty() && next[0].isUpperCase()) return true
            }
            return false
        }
        if (months != null && ORDINAL.matches(bare)) {
            val next = firstWord(text, b)
            if (next.isNotEmpty() && (next[0].isLowerCase() || next.lowercase().trimEnd('.', ',') in months)) return false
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
        val SENTENCE_FINAL = setOf("etc.", "stb.", "usw.")

        val ENGLISH = listOf("e.g.", "i.e.", "etc.", "vs.", "cf.", "Fig.", "Eq.", "Sec.", "Dr.", "Mr.", "Ms.", "No.")
        val HUNGARIAN = listOf(
            "pl.", "stb.", "ill.", "kb.", "ún.", "ld.", "vö.", "dr.", "Kft.", "Zrt.", "Bt.", "u.", "sz.", "ford.", "szerk.",
        )

        /** "z. B." and "u. U." are two tokens: ICU breaks after "z." and "u." before the capital. */
        val GERMAN = listOf(
            "z.", "u.", "z.B.", "d.h.", "u.a.", "o.ä.", "s.o.", "s.u.", "v.a.", "z.T.", "u.U.", "usw.", "bzw.", "ca.", "vgl.",
            "evtl.", "ggf.", "inkl.", "exkl.", "zzgl.", "bzgl.", "bspw.", "sog.", "Nr.", "S.", "Abb.", "Tab.", "Kap.", "Bd.",
            "Hrsg.", "Jh.", "Mio.", "Mrd.", "St.", "Str.", "Hr.", "Fr.", "Prof.", "Dr.", "Dipl.", "Ing.", "ebd.", "geb.", "gest.",
        )

        /** Every built-in list, for display in Settings. */
        val DEFAULT_ABBREVIATIONS = ENGLISH + HUNGARIAN + GERMAN

        private val ENGLISH_SET = ENGLISH.map { it.lowercase() }.toSet()
        private val BY_LANGUAGE = mapOf(
            "hu" to HUNGARIAN.map { it.lowercase() }.toSet(),
            "de" to GERMAN.map { it.lowercase() }.toSet(),
        )

        val HU_MONTHS = setOf(
            "január", "február", "március", "április", "május", "június",
            "július", "augusztus", "szeptember", "október", "november", "december",
            "jan", "febr", "márc", "ápr", "máj", "jún", "júl", "aug", "szept", "okt", "nov", "dec",
        )
        val DE_MONTHS = setOf(
            "januar", "jänner", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober",
            "november", "dezember", "jan", "feb", "febr", "mär", "apr", "jun", "jul", "aug", "sep", "sept", "okt", "nov", "dez",
        )
        private val MONTHS = mapOf("hu" to HU_MONTHS, "de" to DE_MONTHS)
    }
}
