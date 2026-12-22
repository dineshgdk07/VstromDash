package dev.gdk.bumblebee.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.gdk.bumblebee.ui.theme.Lime
import dev.gdk.bumblebee.ui.theme.SurfaceSunken
import kotlinx.coroutines.delay

/**
 * A waiting bar in segments, like the fuel gauge (§2.5). With a [progress] the segments fill
 * left to right and the open one fills in part, easing to each new value. Without one, a single
 * lit segment steps along a third of a second at a time, the same beat as the connecting scan,
 * so a wait never looks like a smooth sweep that pretends to know how far it has come.
 */
@Composable
fun SegmentBar(
    progress: Float?,
    modifier: Modifier = Modifier,
    color: Color = Lime,
    segments: Int = 6,
) {
    val animate = motionAnimationsEnabled()
    val target = progress?.coerceIn(0f, 1f)
    val fill = remember { Animatable(target ?: 0f) }
    LaunchedEffect(target, animate) {
        if (target == null) return@LaunchedEffect
        if (animate) fill.animateTo(target, MotionSpecs.settle()) else fill.snapTo(target)
    }
    val scan = remember { mutableIntStateOf(0) }
    LaunchedEffect(target == null, animate) {
        if (target != null || !animate) return@LaunchedEffect
        while (true) {
            delay(333)
            scan.intValue = (scan.intValue + 1) % segments
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(8.dp)
            .drawBehind {
                val gap = 4.dp.toPx()
                val w = (size.width - gap * (segments - 1)) / segments
                val r = CornerRadius(2.dp.toPx())
                for (i in 0 until segments) {
                    val x = i * (w + gap)
                    drawRoundRect(SurfaceSunken, Offset(x, 0f), Size(w, size.height), r)
                    val part = if (target == null) {
                        // Motion off: all segments dimly lit, so the bar still says "working".
                        if (!animate) 0.35f else if (i == scan.intValue) 1f else 0f
                    } else {
                        (fill.value * segments - i).coerceIn(0f, 1f)
                    }
                    if (part <= 0f) continue
                    if (target == null) {
                        drawRoundRect(color.copy(alpha = part), Offset(x, 0f), Size(w, size.height), r)
                    } else {
                        drawRoundRect(color, Offset(x, 0f), Size(w * part, size.height), r)
                    }
                }
            },
    )
}
