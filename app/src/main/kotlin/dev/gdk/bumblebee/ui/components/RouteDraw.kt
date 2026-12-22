package dev.gdk.bumblebee.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.gdk.bumblebee.ui.theme.OnBlock

/**
 * Draws a route that traces itself from the start while [progress] runs 0 to 1, with a bright
 * head on the moving end; at 1 it is the plain route. The path and its length are worked out once
 * per size, and each frame only cuts the drawn part, so the draw-on never re-lays out anything.
 */
fun Modifier.routeDrawOn(
    color: Color,
    width: Dp,
    progress: () -> Float,
    head: Color? = null,
    buildPath: (Size) -> Path,
): Modifier = drawWithCache {
    val path = buildPath(size)
    val measure = PathMeasure().apply { setPath(path, false) }
    val length = measure.length
    val part = Path()
    val stroke = Stroke(width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val headR = width.toPx() * 1.6f
    val ring = 2.dp.toPx()
    onDrawBehind {
        val p = progress().coerceIn(0f, 1f)
        if (p >= 1f || length <= 0f) {
            drawPath(path, color, style = stroke)
            return@onDrawBehind
        }
        part.reset()
        measure.getSegment(0f, length * p, part, true)
        drawPath(part, color, style = stroke)
        if (head != null && p > 0f) {
            val at = measure.getPosition(length * p)
            if (!at.x.isNaN() && !at.y.isNaN()) {
                drawCircle(OnBlock, headR + ring, at)
                drawCircle(head, headR, at)
            }
        }
    }
}
