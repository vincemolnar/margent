package app.margent.ui.reader

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.margent.app
import app.margent.core.note.NoteState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import app.margent.core.voice.VoiceLevel
import app.margent.ui.AppIcons
import app.margent.ui.flag
import kotlinx.coroutines.delay
import java.util.Locale

/** Binds the reader's voice entry points to the ViewModel (SPEC.md → Note mode, Speech recognition). */
@Composable
fun rememberVoiceHooks(vm: ReaderViewModel): VoiceHooks {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val msg = if (granted) "Microphone allowed. Hold again to dictate." else "Voice notes need the microphone."
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    }
    val currentPermission by rememberUpdatedState(permission)
    fun granted() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    return remember(vm) {
        object : VoiceHooks {
            override fun startFromUnit() {
                if (!granted()) {
                    vm.abortVoiceStart()
                    currentPermission.launch(Manifest.permission.RECORD_AUDIO)
                    return
                }
                if (!vm.startVoice(fromField = false)) vm.abortVoiceStart()
            }

            override fun release() = vm.releaseVoice()

            /** Long-press the note field: voice append while held, cursor at the end. */
            @Composable
            override fun fieldModifier(): Modifier = Modifier.pointerInput(vm) {
                val longPressMs = viewConfiguration.longPressTimeoutMillis
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val state = vm.noteState.value
                    if (state != NoteState.KEYBOARD && state != NoteState.IDLE) return@awaitEachGesture
                    val start = SystemClock.uptimeMillis()
                    var held = false
                    while (true) {
                        val event = if (!held) {
                            val remaining = longPressMs - (SystemClock.uptimeMillis() - start)
                            if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Initial) } else null
                        } else {
                            awaitPointerEvent(PointerEventPass.Initial)
                        }
                        if (event == null) {
                            if (!granted()) {
                                currentPermission.launch(Manifest.permission.RECORD_AUDIO)
                                return@awaitEachGesture
                            }
                            held = vm.startVoice(fromField = true)
                            if (!held) return@awaitEachGesture
                            continue
                        }
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (held) change.consume()
                        if (!change.pressed) {
                            if (held) vm.releaseVoice()
                            break
                        }
                        if (!held && (change.position - down.position).getDistance() > slop) return@awaitEachGesture
                    }
                }
            }

            @Composable
            override fun Indicator() = MicIndicator(vm)

            @Composable
            override fun Clips() = ClipList(vm)
        }
    }
}

@Composable
private fun MicIndicator(vm: ReaderViewModel) {
    val state by vm.noteState.collectAsStateWithLifecycle()
    val level by vm.voiceLevel.collectAsStateWithLifecycle()
    val since by vm.recordingSince.collectAsStateWithLifecycle()
    val online by vm.onlineAllowed.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (since != null) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    val lock = if (online) "" else "🔒"
    if (state != NoteState.VOICE_HELD && state != NoteState.FINISHING) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Mic, contentDescription = "Hold the note field to dictate", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (lock.isNotEmpty()) Text(lock, style = MaterialTheme.typography.labelSmall)
            }
            levelHint(level)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary) }
        }
        return
    }
    val (text, color) = when (state) {
        NoteState.VOICE_HELD -> {
            val s = ((now - (since ?: now)) / 1000).coerceAtLeast(0)
            "● ${s / 60}:${"%02d".format(Locale.ROOT, s % 60)}" to MaterialTheme.colorScheme.error
        }
        NoteState.FINISHING -> "finishing…" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> "🎤$lock" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = color, style = MaterialTheme.typography.labelLarge)
        levelHint(level)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary) }
    }
}

private fun levelHint(level: VoiceLevel?): String? = when (level) {
    VoiceLevel.L1 -> "L1"
    VoiceLevel.L2 -> "L2 · no clip"
    VoiceLevel.L3 -> "L3 · later"
    null -> null
}

@Composable
private fun ClipList(vm: ReaderViewModel) {
    val note by vm.note.collectAsStateWithLifecycle()
    val state by vm.noteState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val player = context.app.clipPlayer
    val playing by player.playing.collectAsStateWithLifecycle()
    val draft = note ?: return
    if (draft.clips.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (clip in draft.clips) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { player.toggle(clip.id, context.app.annotations.clipFile(clip.annotationId, clip.id)) }) {
                    if (playing == clip.id) Icon(AppIcons.Stop, contentDescription = "Stop") else Icon(AppIcons.Play, contentDescription = "Play")
                }
                val secs = clip.durationMs / 1000
                Text(
                    "${secs / 60}:${"%02d".format(Locale.ROOT, secs % 60)}" +
                        when (clip.transcriptStatus) {
                            "PENDING" -> "  ⏱ transcript pending"
                            "FAILED" -> "  no speech recognised"
                            else -> ""
                        } +
                        "  ${flag(clip.language)}",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { vm.removeClip(clip.id) }, enabled = state.canSave) { Icon(AppIcons.Close, contentDescription = "Remove clip") }
            }
            if (clip.transcript.isNotBlank()) {
                Text(
                    clip.transcript,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
