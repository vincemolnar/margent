package app.margent.ui.reader

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.max
import kotlin.math.min

/**
 * Per-line rounded rects behind the text range `[start, end)` of [layout] (local offsets),
 * with an optional underline (SPEC.md → Highlight styling).
 */
fun DrawScope.drawRangeHighlight(
    layout: TextLayoutResult,
    start: Int,
    end: Int,
    color: Color,
    radiusPx: Float,
    padPx: Float,
    underlineColor: Color? = null,
    underlinePx: Float = 0f,
) {
    val length = layout.layoutInput.text.length
    val a = start.coerceIn(0, length)
    val b = end.coerceIn(0, length)
    if (a >= b) return
    val first = layout.getLineForOffset(a)
    val last = layout.getLineForOffset(b - 1)
    for (line in first..last) {
        val ls = layout.getLineStart(line)
        val le = layout.getLineEnd(line, visibleEnd = true)
        val s = max(a, ls)
        val e = min(b, le)
        if (e <= s) continue
        val x1 = layout.getHorizontalPosition(s, usePrimaryDirection = true)
        val x2 = if (e == le) layout.getLineRight(line) else layout.getHorizontalPosition(e, usePrimaryDirection = true)
        val left = min(x1, x2) - padPx
        val right = max(x1, x2) + padPx
        val top = layout.getLineTop(line)
        val bottom = layout.getLineBottom(line)
        drawRoundRect(color, Offset(left, top), Size(right - left, bottom - top), CornerRadius(radiusPx, radiusPx))
        if (underlineColor != null && underlinePx > 0f) {
            drawRect(underlineColor, Offset(left + padPx, bottom - underlinePx), Size(right - left - 2 * padPx, underlinePx))
        }
    }
}
