package app.margent.voice

import android.media.MediaPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Plays one clip at a time; [playing] is the id of the clip playing, or null. */
class ClipPlayer {
    private var player: MediaPlayer? = null
    private val _playing = MutableStateFlow<String?>(null)
    val playing: StateFlow<String?> = _playing.asStateFlow()

    fun toggle(id: String, file: File) {
        if (_playing.value == id) {
            stop()
            return
        }
        stop()
        if (!file.exists()) return
        player = runCatching {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stop() }
                prepare()
                start()
            }
        }.getOrNull()
        if (player != null) _playing.value = id
    }

    fun stop() {
        player?.runCatching { stop() }
        player?.release()
        player = null
        _playing.value = null
    }
}
