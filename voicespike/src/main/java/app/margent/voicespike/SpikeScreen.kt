package app.margent.voicespike

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.margent.voicespike.share.ShareProbe
import app.margent.voicespike.voice.LiveState

/** Callbacks that need the Activity (permission, chooser, clipboard). */
class ScreenActions(
    val onPress: () -> Unit,
    val onRelease: () -> Unit,
    val launchProbe: (ShareProbe.Probe) -> Unit,
    val shareClip: () -> Unit,
    val copyReport: () -> Unit,
    val shareReport: () -> Unit,
)

@Composable
fun SpikeScreen(vm: SpikeViewModel, actions: ScreenActions) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val report by vm.report.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val handlers by vm.handlers.collectAsStateWithLifecycle()
    val lastClip by vm.lastClip.collectAsStateWithLifecycle()
    val playing by vm.playing.collectAsStateWithLifecycle()
    val idle = live.phase == LiveState.Phase.IDLE

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.size(8.dp))
            Text("Margent · M0 voice spike", style = MaterialTheme.typography.titleLarge)
            busy?.let { Text(it, color = MaterialTheme.colorScheme.tertiary) }

            Section("Recognizer")
            vm.options.forEachIndexed { i, option ->
                Row(
                    Modifier.fillMaxWidth().selectable(selected = settings.optionIndex == i, enabled = idle) {
                        vm.updateSettings { it.copy(optionIndex = i) }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = settings.optionIndex == i, onClick = null, enabled = idle)
                    Text(option.label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpikeViewModel.LANGUAGES.forEach { lang ->
                    FilterChip(
                        selected = settings.language == lang,
                        onClick = { vm.updateSettings { it.copy(language = lang) } },
                        label = { Text(lang) },
                        enabled = idle,
                    )
                }
            }
            Toggle("Inject audio (EXTRA_AUDIO_SOURCE) + keep clip", settings.injectAudio, idle) { v ->
                vm.updateSettings { it.copy(injectAudio = v) }
            }
            Toggle("Segmented session (needs injection)", settings.segmented, idle && settings.injectAudio) { v ->
                vm.updateSettings { it.copy(segmented = v) }
            }
            Toggle("EXTRA_PREFER_OFFLINE", settings.preferOffline, idle) { v ->
                vm.updateSettings { it.copy(preferOffline = v) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = vm::checkSupportAll, enabled = idle && busy == null) { Text("Check support (all × EN/HU)") }
                OutlinedButton(onClick = vm::downloadModel, enabled = idle) { Text("Download model") }
            }

            Section("Last clip")
            if (lastClip == null) {
                Quiet("No clip yet. Clips are kept only when audio is injected.")
            } else {
                Quiet(lastClip!!.name)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::togglePlayback, enabled = idle) { Text(if (playing) "Stop" else "Play") }
                    OutlinedButton(onClick = actions.shareClip) { Text("Share clip") }
                }
            }

            Section("Share probe")
            Quiet("Lists the apps that accept each share type, then lets you send each one (pick Claude in the chooser). To test \"Open with\", open a .md from the Claude app and choose this spike.")
            OutlinedButton(onClick = vm::queryHandlers) { Text("Query handlers") }
            if (handlers.isNotEmpty()) Mono(handlers)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShareProbe.probes.forEach { probe ->
                    TextButton(onClick = { actions.launchProbe(probe) }) { Text(probe.label) }
                }
            }

            Section("Note for the report")
            var note by remember { mutableStateOf("") }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("e.g. airplane mode on, Samsung service, quiet room") },
            )
            OutlinedButton(onClick = { vm.appendNote(note); note = "" }, enabled = note.isNotBlank()) { Text("Add note") }

            Section("Report")
            var confirmClear by remember { mutableStateOf(false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.copyReport, enabled = report.isNotEmpty()) { Text("Copy") }
                OutlinedButton(onClick = actions.shareReport, enabled = report.isNotEmpty()) { Text("Share") }
                TextButton(
                    onClick = {
                        if (confirmClear) vm.clearReport()
                        confirmClear = !confirmClear
                    },
                    enabled = report.isNotEmpty(),
                ) { Text(if (confirmClear) "Tap again to clear" else "Clear") }
            }
            if (report.isEmpty()) Quiet("Empty. Every run, support check and incoming intent is appended here and kept across restarts.") else Mono(report)
            Spacer(Modifier.size(16.dp))
        }
        HorizontalDivider()
        HoldPanel(live, actions)
    }
}

@Composable
private fun HoldPanel(live: LiveState, actions: ScreenActions) {
    val haptics = LocalHapticFeedback.current
    val onPress by rememberUpdatedState(actions.onPress)
    val onRelease by rememberUpdatedState(actions.onRelease)
    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            Text(
                buildAnnotatedString {
                    append(live.committed)
                    if (live.partial.isNotEmpty()) {
                        if (live.committed.isNotEmpty()) append(' ')
                        withStyle(SpanStyle(color = quiet)) { append(live.partial) }
                    }
                    if (live.committed.isEmpty() && live.partial.isEmpty()) {
                        withStyle(SpanStyle(color = quiet)) { append("Transcript appears here.") }
                    }
                },
                Modifier.heightIn(min = 48.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        when (live.phase) {
                            LiveState.Phase.IDLE -> "Idle"
                            LiveState.Phase.LISTENING -> "Listening…"
                            LiveState.Phase.FINISHING -> "Finishing…"
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        "ready ${live.readyMs?.let { "+$it ms" } ?: "—"} · partials ${live.partials} · " +
                            "segments ${live.segments} · restarts ${live.restarts}\n" +
                            "pipe ${live.pipeAcceptedBytes / 1024} KB · read ${live.pipeFirstDrainMs?.let { "+$it ms" } ?: "—"}\n" +
                            live.lastEvent,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                val active = live.phase != LiveState.Phase.IDLE
                Box(
                    Modifier
                        .size(88.dp)
                        .background(
                            if (active) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            CircleShape,
                        )
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown()
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPress()
                                waitForUpOrCancellation()
                                onRelease()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (active) "Release" else "Hold",
                        color = if (active) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.size(8.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Quiet(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Mono(text: String) {
    SelectionContainer {
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
