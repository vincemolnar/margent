package app.margent

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import app.margent.ui.reader.ReaderScreen
import app.margent.ui.reader.rememberVoiceHooks
import app.margent.ui.settings.VoiceCheckScreen
import app.margent.ui.settings.VoiceSettingsSection
import app.margent.ui.reader.ReaderViewModel
import app.margent.ui.settings.SettingsScreen
import app.margent.ui.start.StartScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Start : Screen
    data class Reader(val documentId: Long) : Screen
    data class Settings(val back: Screen) : Screen
    data class VoiceCheck(val back: Screen) : Screen
}

/** Navigation state that survives configuration changes. */
class NavViewModel : ViewModel() {
    private val _screen = MutableStateFlow<Screen>(Screen.Start)
    val screen = _screen.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    fun go(screen: Screen) {
        _message.value = null
        _screen.value = screen
    }

    fun fail(message: String) {
        _screen.value = Screen.Start
        _message.value = message
    }
}

class MainActivity : ComponentActivity() {
    private val nav: NavViewModel by viewModels()

    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) open { app.documents.openPicked(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setContent { MargentTheme { Surface(Modifier.fillMaxSize()) { Root() } } }
    }

    /** SPEC.md → Note mode: recording and recognition stop when the app goes to the background. */
    override fun onStop() {
        super.onStop()
        app.stopActiveVoice?.invoke()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    @Composable
    private fun Root() {
        val screen by nav.screen.collectAsStateWithLifecycle()
        val message by nav.message.collectAsStateWithLifecycle()
        val settings by app.settings.settings.collectAsStateWithLifecycle()
        when (val s = screen) {
            Screen.Start -> {
                val recents by app.documents.recent().collectAsStateWithLifecycle(emptyList())
                StartScreen(
                    recents = recents,
                    message = message,
                    onOpenFile = { openDocument.launch(OPEN_TYPES) },
                    onFromClipboard = ::fromClipboard,
                    onOpenRecent = { nav.go(Screen.Reader(it)) },
                    onForget = { id -> lifecycleScope.launch { app.documents.forget(id) } },
                    onSettings = { nav.go(Screen.Settings(Screen.Start)) },
                )
            }
            is Screen.Reader -> {
                BackHandler { nav.go(Screen.Start) }
                val vm: ReaderViewModel = viewModel(
                    key = "reader-${s.documentId}",
                    factory = ReaderViewModel.factory(application, s.documentId),
                )
                val online by vm.onlineAllowed.collectAsStateWithLifecycle()
                ReaderScreen(
                    vm = vm,
                    settings = settings,
                    onBack = { nav.go(Screen.Start) },
                    onOpenSettings = { nav.go(Screen.Settings(s)) },
                    voice = rememberVoiceHooks(vm),
                    extraMenu = { close ->
                        DropdownMenuItem(
                            text = { Text((if (online) "✓ " else "✗ ") + "Allow online speech recognition") },
                            onClick = {
                                close()
                                vm.setOnlineAllowed(!online)
                            },
                        )
                    },
                )
            }
            is Screen.Settings -> {
                BackHandler { nav.go(s.back) }
                SettingsScreen(settings = settings, onChange = app.settings::update, onBack = { nav.go(s.back) }) {
                    VoiceSettingsSection(onVoiceCheck = { nav.go(Screen.VoiceCheck(s)) })
                }
            }
            is Screen.VoiceCheck -> {
                BackHandler { nav.go(s.back) }
                VoiceCheckScreen(onBack = { nav.go(s.back) })
            }
        }
    }

    private fun open(block: suspend () -> Long) {
        lifecycleScope.launch {
            try {
                nav.go(Screen.Reader(block()))
            } catch (e: Exception) {
                nav.fail(e.message ?: "Cannot open this document")
            }
        }
    }

    private fun fromClipboard() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            nav.fail("The clipboard has no text.")
            return
        }
        open { app.documents.openText(text) }
    }

    /** SPEC.md → Claude Code round trip → Receiving files. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { uri -> open { app.documents.openReceived(uri) } }
            Intent.ACTION_SEND -> {
                val stream = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                when {
                    stream != null -> open { app.documents.openReceived(stream) }
                    !text.isNullOrBlank() -> open { app.documents.openText(text) }
                    else -> nav.fail("Nothing to open in what was shared.")
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                if (uris.isEmpty()) return
                // The first Markdown file opens; the rest go to Recents.
                open {
                    val ids = uris.mapNotNull { runCatching { app.documents.openReceived(it) }.getOrNull() }
                    ids.firstOrNull() ?: throw IllegalStateException("None of the shared files is Markdown or text.")
                }
            }
        }
    }

    private companion object {
        val OPEN_TYPES = arrayOf("text/markdown", "text/x-markdown", "text/plain", "application/octet-stream")
    }
}

@Composable
fun MargentTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = colors, content = content)
}
