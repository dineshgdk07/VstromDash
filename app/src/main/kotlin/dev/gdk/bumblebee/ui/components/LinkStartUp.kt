package dev.gdk.bumblebee.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.gdk.bumblebee.ble.ConnectionState
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The bike link's "systems powering on" moment (design spec 2026-07-12): when the link goes from
 * connecting to live while the screen is open, a relay-click haptic, the status chip flips, rings
 * sweep up from zero on the needle spring, the verdict settles in and one light pass crosses the
 * bike. About 1.2 s, once per connection. Opening a screen that is already live plays nothing.
 * Each value is read in a draw or layer block, so the sequence never re-lays out the screen.
 */
@Stable
class LinkStartUp internal constructor() {
    internal val ring = Animatable(1f)
    internal val light = Animatable(-1f)
    internal val verdict = Animatable(1f)
    internal val chip = Animatable(0f)

    /** Multiplier for a ring's sweep: 0 to 1 (a touch over, then back) during the sequence, else 1. */
    val ringScale: Float get() = ring.value

    /** Light pass position across a surface, 0 to 1, or below 0 when no pass is running. */
    val lightPass: Float get() = light.value

    /** Verdict line's opacity, 1 when settled. */
    val verdictAlpha: Float get() = verdict.value

    /** Status chip's flip about its horizontal axis, in degrees; 0 when settled. */
    val chipFlip: Float get() = chip.value
}

@Composable
fun rememberLinkStartUp(connection: ConnectionState): LinkStartUp {
    val startUp = remember { LinkStartUp() }
    val ready = connection is ConnectionState.Ready
    val flourish = motionFlourishes()
    val haptic = LocalHapticFeedback.current
    // Seeded with the state on first showing, so a screen opened while already live stays still.
    var wasReady by remember { mutableStateOf(ready) }
    LaunchedEffect(ready) {
        if (!ready) {
            wasReady = false
            return@LaunchedEffect
        }
        if (wasReady) return@LaunchedEffect
        wasReady = true
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        if (!flourish) return@LaunchedEffect
        coroutineScope {
            launch {
                startUp.chip.snapTo(90f)
                startUp.chip.animateTo(0f, tween(180, easing = LinearOutSlowInEasing))
            }
            launch {
                startUp.ring.snapTo(0f)
                startUp.ring.animateTo(1f, MotionSpecs.needle())
            }
            launch {
                startUp.verdict.snapTo(0.25f)
                startUp.verdict.animateTo(1f, tween(420, easing = LinearOutSlowInEasing))
            }
            launch {
                delay(250)
                startUp.light.snapTo(0f)
                startUp.light.animateTo(1f, tween(800, easing = FastOutSlowInEasing))
                startUp.light.snapTo(-1f)
            }
        }
    }
    return startUp
}

/** One diagonal pass of light across the content while [progress] runs 0 to 1. */
fun Modifier.lightPass(progress: () -> Float): Modifier = drawWithContent {
    drawContent()
    val p = progress()
    if (p < 0f || p > 1f) return@drawWithContent
    val band = size.width * 0.35f
    val x = -band + (size.width + band * 2) * p
    drawRect(
        Brush.linearGradient(
            0f to Color.Transparent,
            0.5f to Color.White.copy(alpha = 0.55f),
            1f to Color.Transparent,
            start = Offset(x - band, 0f),
            end = Offset(x + band * 0.4f, size.height),
        ),
    )
}

/**
 * Three small segments that step across while the link is connecting, like a cluster's scan:
 * three steps a second, so it draws 3 frames a second rather than 60. Still when motion is off.
 */
@Composable
fun ConnectingScan(ink: Color, modifier: Modifier = Modifier) {
    val moving = motionAnimationsEnabled()
    val lit by produceState(initialValue = 0, moving) {
        if (!moving) return@produceState
        while (true) {
            delay(333)
            value = (value + 1) % 3
        }
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            Box(
                Modifier
                    .size(width = 8.dp, height = 6.dp)
                    .background(if (i == lit || !moving) ink else ink.copy(alpha = 0.25f), SegmentShape),
            )
        }
    }
}

/**
 * A status lamp's heartbeat: lit, with a short dip every two seconds while [active]. Steps, not a
 * smooth fade, so it costs two frames per beat; it stays lit when motion is off.
 */
@Composable
fun rememberHeartbeat(active: Boolean): Float {
    val moving = active && motionAnimationsEnabled()
    val alpha by produceState(initialValue = 1f, moving) {
        value = 1f
        if (!moving) return@produceState
        while (true) {
            delay(1_850)
            value = 0.3f
            delay(150)
            value = 1f
        }
    }
    return alpha
}

private val SegmentShape = RoundedCornerShape(2.dp)
