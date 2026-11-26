package app.margent.voicespike.share

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * SPEC.md → M0: which share types the Claude app accepts (.md, .zip, plain text), and which
 * MIME type it uses when it hands a file to "Open with".
 */
object ShareProbe {
    private const val SAMPLE_MD = """# Margent share probe

A synthetic sample document. It has two sentences in English.

Ez egy magyar mondat a 3. fejezetből. Ez a második.
"""

    fun authority(context: Context) = "${context.packageName}.files"

    private fun shareDir(context: Context) = File(context.cacheDir, "share").apply { mkdirs() }

    private fun sampleFile(context: Context, name: String): File {
        val dir = shareDir(context)
        val md = File(dir, "margent-sample.md").apply { if (!exists()) writeText(SAMPLE_MD) }
        return when (name) {
            "md" -> md
            "txt" -> File(dir, "margent-sample.txt").apply { if (!exists()) writeText(SAMPLE_MD) }
            "zip" -> File(dir, "margent-sample.zip").apply {
                if (!exists()) {
                    ZipOutputStream(outputStream()).use { zip ->
                        zip.putNextEntry(ZipEntry("document.md"))
                        zip.write(SAMPLE_MD.toByteArray())
                        zip.closeEntry()
                    }
                }
            }
            else -> error("unknown sample $name")
        }
    }

    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** A share probe: what is sent, and how. */
    class Probe(val label: String, val build: (Context) -> Intent)

    val probes: List<Probe> = listOf(
        Probe("SEND .md as text/markdown") { streamIntent(it, "md", "text/markdown") },
        Probe("SEND .md as text/plain") { streamIntent(it, "md", "text/plain") },
        Probe("SEND .md as application/octet-stream") { streamIntent(it, "md", "application/octet-stream") },
        Probe("SEND .txt as text/plain") { streamIntent(it, "txt", "text/plain") },
        Probe("SEND .zip as application/zip") { streamIntent(it, "zip", "application/zip") },
        Probe("SEND plain text (EXTRA_TEXT only)") {
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, SAMPLE_MD)
        },
        Probe("VIEW .md as text/markdown") { ctx ->
            val uri = uriFor(ctx, sampleFile(ctx, "md"))
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/markdown").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
    )

    private fun streamIntent(context: Context, sample: String, mime: String): Intent {
        val uri = uriFor(context, sampleFile(context, sample))
        return Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Which activities resolve each probe intent; Claude/Anthropic packages are flagged. */
    fun describeHandlers(context: Context): String = buildString {
        val pm = context.packageManager
        appendLine("Handlers per probe (★ = package or label contains \"claude\" or \"anthropic\"):")
        probes.forEach { probe ->
            val handlers = pm.queryIntentActivities(probe.build(context), PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
                .filter { it.activityInfo.packageName != context.packageName }
            val claude = handlers.filter { isClaude(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            append("• ${probe.label}: ${handlers.size} handler(s)")
            if (claude.isEmpty()) {
                appendLine(" · Claude: not listed")
            } else {
                appendLine(" · Claude: YES")
                claude.forEach { appendLine("    ★ ${it.loadLabel(pm)} (${it.activityInfo.packageName}/${it.activityInfo.name})") }
            }
        }
    }

    private fun isClaude(pkg: String, label: String) =
        listOf(pkg, label).any { it.contains("claude", ignoreCase = true) || it.contains("anthropic", ignoreCase = true) }

    fun launch(activity: Activity, probe: Probe) {
        val intent = probe.build(activity)
        activity.startActivity(Intent.createChooser(intent, probe.label))
    }

    /** Everything worth knowing about an intent that arrived from another app. */
    fun describeIncoming(activity: Activity, intent: Intent): String? {
        val action = intent.action ?: return null
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null
        val cr = activity.contentResolver
        return buildString {
            appendLine("action: $action")
            appendLine("intent type: ${intent.type}")
            appendLine("referrer: ${activity.referrer}")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                appendLine("launched from package: ${activity.launchedFromPackage}")
            }
            appendLine("flags: 0x${Integer.toHexString(intent.flags)}")
            appendLine("extras: ${intent.extras?.keySet()?.sorted()?.joinToString() ?: "none"}")
            intent.getStringExtra(Intent.EXTRA_SUBJECT)?.let { appendLine("EXTRA_SUBJECT: $it") }
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let {
                appendLine("EXTRA_TEXT: ${it.length} chars, starts \"${it.take(120).toString().replace("\n", "⏎")}\"")
            }
            val uris = buildList {
                intent.data?.let { add(it) }
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { add(it) }
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { addAll(it) }
                intent.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { add(it) } }
            }.distinct()
            appendLine("uris: ${uris.size}")
            uris.forEach { uri ->
                appendLine("  uri: $uri")
                appendLine("    resolver type: ${runCatching { cr.getType(uri) }.getOrElse { "error ${it.message}" }}")
                runCatching {
                    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) }
                            val size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { c.getLong(it) }
                            appendLine("    display name: $name · size: $size")
                        }
                    }
                }.onFailure { appendLine("    query failed: ${it.message}") }
                runCatching {
                    cr.openInputStream(uri)?.use { s ->
                        val bytes = s.readNBytes(2 * 1024 * 1024)
                        val text = String(bytes, Charsets.UTF_8)
                        appendLine("    read ${bytes.size} bytes, starts \"${text.take(100).replace("\n", "⏎")}\"")
                    }
                }.onFailure { appendLine("    read failed: ${it.javaClass.simpleName}: ${it.message}") }
                val persist = runCatching {
                    cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                appendLine("    takePersistableUriPermission: ${if (persist.isSuccess) "ok" else "failed (${persist.exceptionOrNull()?.javaClass?.simpleName})"}")
            }
        }
    }

    /** A clip as a shareable content URI, for listening to it on another device. */
    fun clipShareIntent(context: Context, clip: File): Intent {
        val uri = uriFor(context, clip)
        return Intent(Intent.ACTION_SEND).apply {
            type = "audio/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
