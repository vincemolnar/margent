package app.margent.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.margent.settings.ReaderSettings
import kotlin.math.roundToInt

/** Settings → Appearance: theme, text size, highlight strength and colours, note-sheet side. */
@Composable
fun AppearanceSection(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val selection = settings.selectionColor.takeIf { it != 0 }?.let { Color(it) } ?: scheme.primary
    val note = settings.noteColor.takeIf { it != 0 }?.let { Color(it) } ?: scheme.tertiary
    fun tint(base: Float) = (base * settings.highlightStrength).coerceAtMost(0.85f)

    Section("Appearance")
    Text("Theme")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((t, label) in listOf(ReaderSettings.Theme.SYSTEM to "System", ReaderSettings.Theme.LIGHT to "Light", ReaderSettings.Theme.DARK to "Dark")) {
            FilterChip(selected = settings.theme == t, onClick = { onChange { it.copy(theme = t) } }, label = { Text(label) })
        }
    }

    Text("Text size: ${(settings.textScale * 100).roundToInt()} %")
    Slider(
        value = settings.textScale,
        onValueChange = { v -> onChange { it.copy(textScale = (v * 20).roundToInt() / 20f) } },
        valueRange = 0.8f..1.6f,
    )

    Text("Highlight strength: ${"%.1f".format(java.util.Locale.ROOT, settings.highlightStrength)}×")
    Slider(
        value = settings.highlightStrength,
        onValueChange = { v -> onChange { it.copy(highlightStrength = (v * 4).roundToInt() / 4f) } },
        valueRange = 1f..4f,
    )
    // Live preview: a selected sentence with a selected word, then an annotated sentence.
    val base = MaterialTheme.typography.bodyLarge
    Box(
        Modifier
            .fillMaxWidth()
            .border(1.dp, scheme.outlineVariant, RoundedCornerShape(8.dp))
            .padding(12.dp),
    ) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(background = selection.copy(alpha = tint(0.10f)))) {
                    append("A selected sentence with one ")
                    withStyle(SpanStyle(background = selection.copy(alpha = tint(0.22f)), textDecoration = TextDecoration.Underline)) {
                        append("word")
                    }
                    append(".")
                }
                append(" ")
                withStyle(SpanStyle(background = note.copy(alpha = tint(0.07f)))) { append("A sentence with a note.") }
            },
            style = base.copy(fontSize = base.fontSize * settings.textScale, color = scheme.onSurface),
        )
    }

    Text("Selection colour")
    Swatches(settings.selectionColor, scheme.primary) { c -> onChange { it.copy(selectionColor = c) } }
    Text("Note colour")
    Swatches(settings.noteColor, scheme.tertiary) { c -> onChange { it.copy(noteColor = c) } }

    Text("Wide tables")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = settings.wideTables == ReaderSettings.WideTables.CARDS, onClick = { onChange { it.copy(wideTables = ReaderSettings.WideTables.CARDS) } }, label = { Text("Cards") })
        FilterChip(selected = settings.wideTables == ReaderSettings.WideTables.GRID, onClick = { onChange { it.copy(wideTables = ReaderSettings.WideTables.GRID) } }, label = { Text("Grid") })
    }
    Text(
        "A table too wide for the screen: one card per row, or the grid sliding sideways to the selected cell.",
        style = MaterialTheme.typography.bodySmall,
        color = scheme.onSurfaceVariant,
    )

    Text("Note sheet buttons")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = !settings.sheetButtonsRight, onClick = { onChange { it.copy(sheetButtonsRight = false) } }, label = { Text("Left hand") })
        FilterChip(selected = settings.sheetButtonsRight, onClick = { onChange { it.copy(sheetButtonsRight = true) } }, label = { Text("Right hand") })
    }
    Text(
        "You can also swipe the button row of the note sheet towards either side.",
        style = MaterialTheme.typography.bodySmall,
        color = scheme.onSurfaceVariant,
    )
}

@Composable
private fun Swatches(selected: Int, themeColor: Color, onPick: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (argb in ReaderSettings.PALETTE) {
            val color = if (argb == 0) themeColor else Color(argb)
            val isSelected = argb == selected
            Box(
                Modifier
                    .size(36.dp)
                    .background(color, CircleShape)
                    .border(if (isSelected) 3.dp else 1.dp, if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .clickable { onPick(argb) },
                contentAlignment = Alignment.Center,
            ) {
                // The first swatch follows the theme (dynamic colour).
                if (argb == 0) Text("A", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
