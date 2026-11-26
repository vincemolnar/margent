package app.margent.core.segment

/**
 * Per-document language guess (SPEC.md → Sentence post-pass): Hungarian when the share of
 * Hungarian-specific letters among all letters exceeds a threshold, else English.
 */
object LanguageGuess {
    /** ő and ű exist only in Hungarian; the others are common there and rare in English. */
    private const val STRONG = "őűŐŰ"
    private const val ACCENTED = "áéíóöúüÁÉÍÓÖÚÜ"

    /** Hungarian prose runs at about 10 % accented letters; English loanwords stay well below 4 %. */
    const val THRESHOLD = 0.04
    const val MIN_LETTERS = 20

    fun guess(text: String): String {
        var letters = 0
        var strong = 0
        var hungarian = 0.0
        for (c in text) {
            if (!c.isLetter()) continue
            letters++
            when (c) {
                in STRONG -> {
                    hungarian += 3.0
                    strong++
                }
                in ACCENTED -> hungarian += 1.0
            }
        }
        // Too little text to judge by accents alone; ő/ű still decide.
        if (letters < MIN_LETTERS && strong == 0) return "en"
        if (letters == 0) return "en"
        return if (hungarian / letters > THRESHOLD) "hu" else "en"
    }
}
