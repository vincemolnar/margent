package app.margent.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reader settings (SPEC.md → Reading mode). Small and synchronous: SharedPreferences. */
data class ReaderSettings(
    /** Focus line as a fraction of the viewport height, 0.35–0.65. */
    val focusFraction: Float = 0.5f,
    /** Horizontal travel per word step, 16–40 dp. */
    val stepDp: Float = 24f,
    /** Dragging left moves to the next word (like turning a page). */
    val leftIsForward: Boolean = true,
    /** Monospace font in the raw view. */
    val rawMonospace: Boolean = false,
    /** Haptic tick per word step. */
    val wordHaptics: Boolean = true,
    /** Extra abbreviations, one per entry, e.g. "approx." (SPEC.md: extensible in settings). */
    val extraAbbreviations: List<String> = emptyList(),
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<ReaderSettings> = _settings.asStateFlow()

    private fun read() = ReaderSettings(
        focusFraction = prefs.getFloat("focusFraction", 0.5f).coerceIn(0.35f, 0.65f),
        stepDp = prefs.getFloat("stepDp", 24f).coerceIn(16f, 40f),
        leftIsForward = prefs.getBoolean("leftIsForward", true),
        rawMonospace = prefs.getBoolean("rawMonospace", false),
        wordHaptics = prefs.getBoolean("wordHaptics", true),
        extraAbbreviations = prefs.getString("extraAbbreviations", "").orEmpty()
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() },
    )

    fun update(transform: (ReaderSettings) -> ReaderSettings) {
        val s = transform(_settings.value)
        prefs.edit()
            .putFloat("focusFraction", s.focusFraction.coerceIn(0.35f, 0.65f))
            .putFloat("stepDp", s.stepDp.coerceIn(16f, 40f))
            .putBoolean("leftIsForward", s.leftIsForward)
            .putBoolean("rawMonospace", s.rawMonospace)
            .putBoolean("wordHaptics", s.wordHaptics)
            .putString("extraAbbreviations", s.extraAbbreviations.joinToString("\n"))
            .apply()
        _settings.value = read()
    }
}
