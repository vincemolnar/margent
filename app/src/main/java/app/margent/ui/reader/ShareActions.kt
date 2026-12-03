package app.margent.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.margent.app
import app.margent.core.export.ExportOptions
import app.margent.core.export.Review
import app.margent.data.ExportService.ReviewFormat
import kotlinx.coroutines.launch
import java.io.File

/** Reader menu actions for SPEC.md → Export and Share review, with their dialogs and launchers. */
class ShareActions internal constructor() {
    internal var showExport by mutableStateOf(false)
    internal var showReview by mutableStateOf(false)
    internal var dialogs: @Composable () -> Unit = {}
    internal var saveZip: () -> Unit = {}
    internal var isZipDocument: () -> Boolean = { false }

    /** A document opened from a zip: "Save as zip…" (SPEC.md → Editing a zip document). */
    fun canSaveAsZip(): Boolean = isZipDocument()

    fun saveAsZip() = saveZip()

    fun export() {
        showExport = true
    }

    fun review() {
        showReview = true
    }

    @Composable
    fun Dialogs() = dialogs()
}

@Composable
fun rememberShareActions(vm: ReaderViewModel, documentId: Long): ShareActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = remember(vm) { ShareActions() }
    val prefs = remember { context.getSharedPreferences("review-instruction", Context.MODE_PRIVATE) }
    var pendingZip by remember { mutableStateOf<File?>(null) }
    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val zip = pendingZip
        if (uri != null && zip != null) {
            scope.launch {
                runCatching { context.app.exports.saveTo(zip, uri) }
                    .onSuccess { Toast.makeText(context, "Saved ${zip.name}", Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(context, it.message ?: "Could not save", Toast.LENGTH_LONG).show() }
            }
        }
    }

    fun loaded() = (vm.state.value as? ReaderState.Ready)?.doc

    suspend fun zip(options: ExportOptions): File? {
        val doc = loaded() ?: return null
        val exports = context.app.exports
        val images = exports.imageFiles(doc.bundle, doc.document?.images.orEmpty())
        // SPEC.md → Edit tracking: the annotated review and (optionally) the edits diff ride along.
        val extras = LinkedHashMap<String, ByteArray>()
        doc.document?.let { d ->
            extras["document.review.md"] = exports.reviewText(ReviewFormat.ANNOTATED, d, doc.title, vm.annotations.value, vm.clips.value, null).toByteArray()
        }
        if (options.includeEdits) exports.editsDiff(documentId, doc.source)?.let { extras["document.diff.md"] = it.toByteArray() }
        return exports.exportZip(documentId, doc.source, doc.title, doc.language, vm.annotations.value, vm.clips.value, options, images, extras)
    }

    var hasEdits by remember { mutableStateOf(false) }

    val saveZipTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val doc = loaded()
        if (uri != null && doc != null) {
            scope.launch {
                runCatching { context.app.documents.saveAsZip(documentId, doc.source, uri) }
                    .onSuccess { Toast.makeText(context, "Saved as zip", Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(context, it.message ?: "Could not save", Toast.LENGTH_LONG).show() }
            }
        }
    }
    actions.isZipDocument = { loaded()?.bundle != null }
    actions.saveZip = { loaded()?.let { saveZipTo.launch(it.title.substringBeforeLast('.') + ".zip") } }

    actions.dialogs = {
        if (actions.showExport) {
            LaunchedEffect(Unit) {
                hasEdits = loaded()?.let { context.app.exports.editsDiff(documentId, it.source) } != null
            }
            ExportDialog(
                hasImages = loaded()?.document?.images?.isNotEmpty() == true,
                hasAudio = vm.clips.value.isNotEmpty(),
                hasDetached = vm.annotations.value.any { it.status == app.margent.core.model.AnchorStatus.ORPHANED },
                hasEdits = hasEdits,
                onDismiss = { actions.showExport = false },
                onShare = { options ->
                    actions.showExport = false
                    scope.launch {
                        zip(options)?.let { context.startActivity(context.app.exports.shareIntent(it, "application/zip")) }
                    }
                },
                onSaveTo = { options ->
                    actions.showExport = false
                    scope.launch {
                        zip(options)?.let {
                            pendingZip = it
                            saveTo.launch(it.name)
                        }
                    }
                },
            )
        }
        if (actions.showReview) {
            val doc = loaded()
            if (doc?.document == null) {
                actions.showReview = false
            } else {
                ShareReviewDialog(
                    hasCriticMarkup = Review.sourceHasCriticMarkup(context.app.exports.reviewSource(doc.source)),
                    instruction = prefs.getString("doc-$documentId", "").orEmpty(),
                    onDismiss = { actions.showReview = false },
                    onShare = { format, instruction ->
                        actions.showReview = false
                        prefs.edit().putString("doc-$documentId", instruction).apply()
                        scope.launch {
                            val exports = context.app.exports
                            if (format == ReviewFormat.BUNDLE) {
                                zip(ExportOptions())?.let { context.startActivity(exports.shareIntent(it, "application/zip")) }
                            } else {
                                val text = exports.reviewText(format, doc.document, doc.title, vm.annotations.value, vm.clips.value, instruction)
                                val file = exports.reviewFile(doc.title, text)
                                // Under 100 KB the review also goes as EXTRA_TEXT, for text-only targets.
                                val extra = if (text.toByteArray().size < 100_000) text else null
                                context.startActivity(exports.shareIntent(file, "text/markdown", extra))
                            }
                        }
                    },
                    onCopy = { format, instruction ->
                        actions.showReview = false
                        prefs.edit().putString("doc-$documentId", instruction).apply()
                        val text = context.app.exports.reviewText(format, doc.document, doc.title, vm.annotations.value, vm.clips.value, instruction)
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Margent review", text))
                        Toast.makeText(context, "Review copied", Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }
    return actions
}
