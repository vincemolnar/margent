package app.margent.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import app.margent.settings.ReaderSettings
import app.margent.ui.AppIcons
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: ReaderSettings,
    onChange: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onBack: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = "Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }

        AppearanceSection(settings, onChange)

        Section("Reading")
        Text("Focus line: ${(settings.focusFraction * 100).roundToInt()} % of the screen height")
        Slider(
            value = settings.focusFraction,
            onValueChange = { v -> onChange { it.copy(focusFraction = (v * 100).roundToInt() / 100f) } },
            valueRange = 0.35f..0.65f,
        )
        Text("Word step: ${settings.stepDp.roundToInt()} dp of horizontal drag per word")
        Slider(
            value = settings.stepDp,
            onValueChange = { v -> onChange { it.copy(stepDp = v.roundToInt().toFloat()) } },
            valueRange = 16f..40f,
        )
        Toggle("Drag left for the next word (like turning a page)", settings.leftIsForward) { v -> onChange { it.copy(leftIsForward = v) } }
        Toggle("Haptic tick per word step", settings.wordHaptics) { v -> onChange { it.copy(wordHaptics = v) } }
        Toggle(
            "Range selection: while scrolling, rest a second finger on the screen to select every sentence from there on",
            settings.rangeSelection,
        ) { v -> onChange { it.copy(rangeSelection = v) } }
        Toggle("Monospace font in the raw view", settings.rawMonospace) { v -> onChange { it.copy(rawMonospace = v) } }

        Section("Sentence splitting")
        var abbreviations by remember { mutableStateOf(settings.extraAbbreviations.joinToString("\n")) }
        Text(
            "Extra abbreviations that never end a sentence, one per line (for example \"approx.\"). " +
                "Applies to documents opened after the change.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = abbreviations,
            onValueChange = { v ->
                abbreviations = v
                onChange { it.copy(extraAbbreviations = v.split('\n').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) }
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
        extra()
    }
}

@Composable
fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
