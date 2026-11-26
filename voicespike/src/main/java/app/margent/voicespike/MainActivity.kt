package app.margent.voicespike

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.margent.voicespike.share.ShareProbe
import java.io.File

class MainActivity : ComponentActivity() {
    private val vm: SpikeViewModel by viewModels()

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val msg = if (granted) "Microphone allowed. Hold the button again." else "Microphone denied; dictation needs it."
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) logIncoming(intent)

        val actions = ScreenActions(
            onPress = ::press,
            onRelease = vm::release,
            launchProbe = { ShareProbe.launch(this, it) },
            shareClip = ::shareClip,
            copyReport = ::copyReport,
            shareReport = ::shareReport,
        )
        setContent {
            val context = LocalContext.current
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    SpikeScreen(vm, actions)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        logIncoming(intent)
    }

    /** SPEC.md → Note mode: recording stops if the app goes to background. */
    override fun onStop() {
        super.onStop()
        vm.release()
    }

    private fun logIncoming(intent: Intent?) {
        intent ?: return
        // adb shell am start -n …/.MainActivity -e spike_action check_support
        if (intent.getStringExtra("spike_action") == "check_support") {
            vm.checkSupportAll()
            return
        }
        val description = ShareProbe.describeIncoming(this, intent) ?: return
        vm.incoming(description)
        Toast.makeText(this, "Incoming ${intent.action?.substringAfterLast('.')} logged in the report", Toast.LENGTH_LONG).show()
    }

    private fun press() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        vm.press()
    }

    private fun shareClip() {
        val clip = vm.lastClip.value ?: return
        startActivity(Intent.createChooser(ShareProbe.clipShareIntent(this, clip), "Share clip"))
    }

    private fun copyReport() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Margent M0 report", vm.report.value))
    }

    private fun shareReport() {
        val dir = File(cacheDir, "share").apply { mkdirs() }
        val file = File(dir, "margent-m0-report.txt").apply { writeText(vm.report.value) }
        val uri = ShareProbe.uriFor(this, file)
        val text = vm.report.value
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            // Large EXTRA_TEXT can exceed the binder limit; the file always carries everything.
            if (text.length < 100_000) putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, "Margent M0 voice spike report")
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share report"))
    }
}
