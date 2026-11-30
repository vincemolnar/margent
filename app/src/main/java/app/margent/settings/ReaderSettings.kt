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
    /** Reading text size, as a factor of the system size (0.8–1.6). */
    val textScale: Float = 1f,
    /** Multiplies the highlight tints of SPEC.md → Highlight styling (1–4; 2 by default). */
    val highlightStrength: Float = 2f,
    /** Selection colour as ARGB; 0 = the theme's primary colour. */
    val selectionColor: Int = 0,
    /** Note colour as ARGB; 0 = the theme's tertiary colour. */
    val noteColor: Int = 0,
    val theme: Theme = Theme.SYSTEM,
    /** Note sheet: Cancel / Delete / Save on the right (language on the left), or mirrored. */
    val sheetButtonsRight: Boolean = true,
    /** SPEC.md → Tutorial: shown until completed or skipped; Settings turns it back on. */
    val tutorialPending: Boolean = true,
    /** The practice document's id once it was opened; -1 before. */
    val tutorialDocId: Long = -1,
    /** SPEC.md → Range selection: a resting second finger expands the selection. */
    val rangeSelection: Boolean = false,
    /** How a table too wide for the screen is laid out (SPEC.md → Reading mode → Word mode). */
    val wideTables: WideTables = WideTables.CARDS,
) {
    enum class Theme { SYSTEM, LIGHT, DARK }

    enum class WideTables { CARDS, GRID }

    companion object {
        /** Colour choices offered in Settings; 0 means "follow the theme". */
        val PALETTE = listOf(
            0,
            0xFF1E6FD9.toInt(), // blue
            0xFF00897B.toInt(), // teal
            0xFF43A047.toInt(), // green
            0xFFF9A825.toInt(), // amber
            0xFFEF6C00.toInt(), // orange
            0xFFE53935.toInt(), // red
            0xFF8E24AA.toInt(), // purple
            0xFFD81B60.toInt(), // pink
        )
    }
}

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
        textScale = prefs.getFloat("textScale", 1f).coerceIn(0.8f, 1.6f),
        highlightStrength = prefs.getFloat("highlightStrength", 2f).coerceIn(1f, 4f),
        selectionColor = prefs.getInt("selectionColor", 0),
        noteColor = prefs.getInt("noteColor", 0),
        theme = runCatching { ReaderSettings.Theme.valueOf(prefs.getString("theme", "SYSTEM")!!) }.getOrDefault(ReaderSettings.Theme.SYSTEM),
        sheetButtonsRight = prefs.getBoolean("sheetButtonsRight", true),
        rangeSelection = prefs.getBoolean("rangeSelection", false),
        tutorialPending = prefs.getBoolean("tutorialPending", true),
        tutorialDocId = prefs.getLong("tutorialDocId", -1),
        wideTables = runCatching { ReaderSettings.WideTables.valueOf(prefs.getString("wideTables", "CARDS")!!) }.getOrDefault(ReaderSettings.WideTables.CARDS),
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
            .putFloat("textScale", s.textScale.coerceIn(0.8f, 1.6f))
            .putFloat("highlightStrength", s.highlightStrength.coerceIn(1f, 4f))
            .putInt("selectionColor", s.selectionColor)
            .putInt("noteColor", s.noteColor)
            .putString("theme", s.theme.name)
            .putBoolean("sheetButtonsRight", s.sheetButtonsRight)
            .putString("wideTables", s.wideTables.name)
            .putBoolean("rangeSelection", s.rangeSelection)
            .putBoolean("tutorialPending", s.tutorialPending)
            .putLong("tutorialDocId", s.tutorialDocId)
            .apply()
        _settings.value = read()
    }
}
