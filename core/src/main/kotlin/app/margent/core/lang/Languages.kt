package app.margent.core.lang

import java.util.Locale

/**
 * SPEC.md → Language: the languages offered for documents, notes, and dictation, as BCP 47 tags.
 * Segmentation works for any language; this list is what the language dropdowns offer.
 */
object Languages {
    /**
     * The major languages: those Google's on-device recognizer offers, plus Hungarian and Dutch.
     * Regional variants only where dictation differs by region.
     */
    val MAJOR: List<String> = listOf(
        "en-US", "en-GB", "de-DE", "de-AT", "de-CH", "fr-FR", "fr-CA", "es-ES", "es-MX", "pt-BR", "pt-PT",
        "it-IT", "nl-NL", "pl-PL", "ru-RU", "tr-TR", "hu-HU", "zh-CN", "ja-JP", "ko-KR", "hi-IN", "id-ID",
        "th-TH", "vi-VN",
    )

    /** "de-AT" → "de"; also accepts old bare values ("hu") and underscores. */
    fun base(tag: String): String = tag.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)

    /**
     * A bare language ("hu", an older note, or a detector's answer "de") → the first [MAJOR]
     * tag of that language ("hu-HU", "de-DE"); tags with a region, and languages not in the
     * list, stay as they are (underscores become hyphens).
     */
    fun normalize(tag: String): String {
        val t = tag.replace('_', '-')
        if ('-' in t) return t
        return MAJOR.firstOrNull { base(it) == t.lowercase(Locale.ROOT) } ?: t
    }

    /** "German (Austria)": the name in English, the app's interface language. */
    fun englishName(tag: String): String = Locale.forLanguageTag(tag).getDisplayName(Locale.ENGLISH)

    /** "Deutsch (Österreich)": the name in the language itself, capitalised. */
    fun nativeName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }

    /**
     * The dropdown's entries: [MAJOR] sorted by English name, plus [current] (a detected or
     * imported language not in the list) so that the current choice is always shown.
     */
    fun choices(current: String?): List<String> {
        val c = current?.let(::normalize)
        val all = if (c != null && MAJOR.none { it.equals(c, ignoreCase = true) }) MAJOR + c else MAJOR
        return all.sortedBy { englishName(it) }
    }
}
