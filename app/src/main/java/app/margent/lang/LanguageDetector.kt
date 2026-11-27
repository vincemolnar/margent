package app.margent.lang

import android.content.Context
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import app.margent.core.lang.Languages
import app.margent.core.segment.LanguageGuess

/**
 * Document language guess (SPEC.md → Language): Android's on-device language detector
 * (TextClassifier, no network), and the letter-based Hungarian/English guess of :core when
 * the detector is missing or unsure. Blocking: never on the main thread.
 */
object LanguageDetector {
    private const val SAMPLE_CHARS = 4_000
    private const val MIN_CONFIDENCE = 0.5f

    /** Inline code, math, and fenced code say nothing about the prose's language. */
    private val NOT_PROSE = Regex("""```[\s\S]*?```|`[^`\n]*`|\$[^$\n]*\$|<[^>\n]*>""")

    fun guess(context: Context, text: String): String =
        detect(context, text)?.let(Languages::normalize) ?: LanguageGuess.guess(text).let(Languages::normalize)

    private fun detect(context: Context, text: String): String? = try {
        val sample = NOT_PROSE.replace(text.take(SAMPLE_CHARS * 2), " ").take(SAMPLE_CHARS)
        if (sample.count { it.isLetter() } < 40) {
            null
        } else {
            val classifier = context.getSystemService(TextClassificationManager::class.java)?.textClassifier
            val result = classifier?.detectLanguage(TextLanguage.Request.Builder(sample).build())
            if (result == null || result.localeHypothesisCount == 0) {
                null
            } else {
                val top = result.getLocale(0)
                val tag = top.toLanguageTag()
                if (result.getConfidenceScore(top) < MIN_CONFIDENCE || tag == "und") null else tag
            }
        }
    } catch (_: Exception) {
        null
    }
}
