package app.margent.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.margent.app
import app.margent.core.media.DocumentBundle
import app.margent.core.media.ImageRef
import app.margent.data.BundleRef
import app.margent.ui.AppIcons
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Dimension
import coil3.size.Size
import java.io.File

/** What a block image shows (SPEC.md → Rendered review → Images). */
sealed interface ImageContent {
    /** A picture for Coil: an absolute file path or the embedded bytes. */
    data class Picture(val model: Any) : ImageContent

    /** A text file referenced with image syntax (`![](model.kerml)`): shown as a listing. */
    data class Listing(val name: String, val text: String) : ImageContent

    data class Missing(val reason: String) : ImageContent
}

private val PICTURE_EXTENSIONS = setOf("svg", "png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "heic", "heif", "ico")
private const val MAX_LISTING_BYTES = 256 * 1024

fun imageContent(src: String?, bundle: BundleRef?): ImageContent {
    if (src.isNullOrBlank()) return ImageContent.Missing("no source")
    return when (val ref = ImageRef.parse(src)) {
        is ImageRef.Embedded -> ImageContent.Picture(ref.bytes)
        is ImageRef.Remote -> ImageContent.Missing("web images are not loaded")
        ImageRef.Unusable -> ImageContent.Missing("cannot be loaded")
        is ImageRef.Local -> {
            if (bundle == null) return ImageContent.Missing("open the document as a zip with its images")
            val f: File = DocumentBundle.resolve(bundle.root, bundle.documentPath, ref.path)
                ?: return ImageContent.Missing("not in the zip")
            when {
                f.extension.lowercase() in PICTURE_EXTENSIONS -> ImageContent.Picture(f.absolutePath)
                f.length() > MAX_LISTING_BYTES -> ImageContent.Missing("too large to show")
                else -> ImageContent.Listing(f.name, f.readText().trimEnd())
            }
        }
    }
}

/** A block image: the picture on a white card with an expand button, a listing, or a placeholder. */
@Composable
fun ImageBlock(src: String?, alt: String?, bundle: BundleRef?, caption: String? = null) {
    val content = remember(src, bundle) { imageContent(src, bundle) }
    Column(Modifier.fillMaxWidth()) {
        when (content) {
            is ImageContent.Picture -> Picture(content.model, alt)
            is ImageContent.Listing -> Listing(content)
            is ImageContent.Missing -> Placeholder(alt, content.reason)
        }
        if (!caption.isNullOrBlank()) {
            Text(
                caption,
                Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Placeholder(alt: String?, reason: String?) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceVariant, RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 20.dp),
    ) {
        Text("🖼  " + (alt?.takeIf { it.isNotBlank() } ?: "Image"), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (reason != null) Text(reason, color = colors.onSurfaceVariant.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun Picture(model: Any, alt: String?) {
    val context = LocalContext.current
    var failed by remember(model) { mutableStateOf(false) }
    var viewing by remember { mutableStateOf(false) }
    if (failed) {
        Placeholder(alt, "cannot be decoded")
        return
    }
    // Figures are usually dark lines on a transparent background: a white card keeps them
    // readable in the dark theme too.
    Box(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(8.dp)).padding(8.dp)) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(model).build(),
            contentDescription = alt,
            imageLoader = context.app.imageLoader,
            contentScale = ContentScale.Fit,
            onError = { failed = true },
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
        )
        // SPEC.md → Zooming into figures: the only tap on a figure that does not open a note.
        FilledTonalIconButton(onClick = { viewing = true }, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(AppIcons.Expand, contentDescription = "View full screen")
        }
    }
    if (viewing) ImageViewer(model, alt) { viewing = false }
}

@Composable
private fun Listing(listing: ImageContent.Listing) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(8.dp)).padding(12.dp)) {
        Text(listing.name, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        BasicText(
            listing.text,
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, color = colors.onSurface),
        )
    }
}

/**
 * Full-screen view with pinch-zoom (1–8×) and pan; the picture is decoded at three screen
 * widths, so that an SVG stays sharp when zoomed. Back or ✕ closes it.
 */
@Composable
private fun ImageViewer(model: Any, alt: String?, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val context = LocalContext.current
        val width = LocalWindowInfo.current.containerSize.width.coerceAtLeast(1)
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.White)
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val next = (scale * zoom).coerceIn(1f, 8f)
                        // Keep the content under the fingers' centre where it is.
                        offset = if (next == 1f) Offset.Zero else centroid - (centroid - offset) * (next / scale) + pan
                        scale = next
                    }
                },
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(model).size(Size(Dimension(width * 3), Dimension.Undefined)).build(),
                contentDescription = alt,
                imageLoader = context.app.imageLoader,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
            FilledTonalIconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)) {
                Icon(AppIcons.Close, contentDescription = "Close")
            }
        }
    }
}
