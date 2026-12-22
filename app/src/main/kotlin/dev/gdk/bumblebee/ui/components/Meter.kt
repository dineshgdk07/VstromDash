package dev.gdk.bumblebee.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * A gauge's value that moves from where it was to [target] on the needle spring, the way a real
 * meter does. At Full it starts from empty the first time it shows; coming back to a saved tab
 * starts from the last value, so nothing replays. Read it inside a draw block.
 */
@Composable
fun rememberMeter(target: Float): State<Float> {
    val motion = LocalMotion.current
    var last by rememberSaveable { mutableFloatStateOf(if (motion.flourishes) 0f else target) }
    val anim = remember { Animatable(last) }
    LaunchedEffect(target, motion.transitions) {
        if (motion.transitions) anim.animateTo(target, MotionSpecs.needle()) else anim.snapTo(target)
        last = target
    }
    return anim.asState()
}

/**
 * Fills a track from its left end to [fraction] of its width, as a pill. Drawn, not laid out, so a
 * moving meter never re-measures the row it sits in.
 */
fun Modifier.meterFill(color: Color, fraction: () -> Float): Modifier = drawBehind {
    val w = size.width * fraction().coerceIn(0f, 1f)
    if (w <= 0f) return@drawBehind
    val r = size.height / 2f
    drawRoundRect(color, size = Size(w, size.height), cornerRadius = CornerRadius(r, r))
}

/**
 * One short sideways shake when [active] first shows on a screen, for something overdue. It
 * never loops, and doesn't repeat when the rider comes back to a saved tab.
 */
@Composable
fun Modifier.shakeOnce(active: Boolean): Modifier {
    if (!active || !motionFlourishes()) return this
    var shaken by rememberSaveable { mutableStateOf(false) }
    val offset = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (shaken) return@LaunchedEffect
        shaken = true
        offset.animateTo(
            0f,
            keyframes {
                durationMillis = 320
                -3f at 40
                3f at 100
                -2f at 160
                2f at 220
                0f at 320
            },
        )
    }
    return graphicsLayer { translationX = offset.value * 1.dp.toPx() }
}
