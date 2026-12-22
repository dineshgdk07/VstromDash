package dev.gdk.bumblebee.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

/**
 * A chart's one-off entrance: it waits until the chart first comes on screen, then runs once,
 * [count] items [staggerMs] apart, each over [durationMs]. Put [watch] on the chart and read
 * [at] inside a layer or draw block. Coming back to a saved tab doesn't run it again; at Calm
 * or Off every item is simply in place.
 */
@Stable
class Reveal internal constructor(
    val watch: Modifier,
    private val progress: State<Float>,
    private val count: Int,
    private val staggerMs: Int,
    private val durationMs: Int,
) {
    /** Item [index]'s share of its entrance, 0 to 1, eased to land softly. */
    fun at(index: Int = 0): Float {
        val p = progress.value
        if (p >= 1f) return 1f
        val total = durationMs + staggerMs * (count - 1).coerceAtLeast(0)
        val local = ((p * total - index * staggerMs) / durationMs).coerceIn(0f, 1f)
        val inv = 1f - local
        return 1f - inv * inv * inv
    }
}

@Composable
fun rememberReveal(count: Int = 1, staggerMs: Int = 25, durationMs: Int = 420): Reveal {
    var seen by rememberSaveable { mutableStateOf(false) }
    val view = LocalView.current
    // Only watches the position until the first sighting; after that the modifier drops out.
    val watch = if (seen) {
        Modifier
    } else {
        Modifier.onGloballyPositioned { coordinates ->
            val box = coordinates.boundsInWindow()
            if (box.height > 0f && box.top < view.height && box.bottom > 0f) seen = true
        }
    }
    val total = durationMs + staggerMs * (count - 1).coerceAtLeast(0)
    val progress = rememberPlayOnce(key = "reveal", durationMs = total, ready = seen)
    return Reveal(watch, progress, count, staggerMs, durationMs)
}

/** A bar that rises from its foot while [fraction] runs 0 to 1. Layer only: no re-layout. */
fun Modifier.growUp(fraction: () -> Float): Modifier = graphicsLayer {
    scaleY = fraction()
    transformOrigin = TransformOrigin(0.5f, 1f)
}

/** A bar that grows from its left end while [fraction] runs 0 to 1. */
fun Modifier.growRight(fraction: () -> Float): Modifier = graphicsLayer {
    scaleX = fraction()
    transformOrigin = TransformOrigin(0f, 0.5f)
}

/** A line chart drawn left to right as [fraction] runs 0 to 1, by clipping; draw only. */
fun Modifier.sweepIn(fraction: () -> Float): Modifier = drawWithContent {
    val f = fraction()
    if (f >= 1f) {
        drawContent()
    } else {
        clipRect(right = size.width * f) { this@drawWithContent.drawContent() }
    }
}

/** A tile that fades in and lifts 12 dp into place as [fraction] runs 0 to 1. Layer only. */
fun Modifier.liftIn(fraction: () -> Float): Modifier = graphicsLayer {
    val f = fraction()
    alpha = f
    translationY = (1f - f) * 12.dp.toPx()
}

/**
 * Wraps one of a screen's first tiles so they enter one after another (design system §2.5:
 * 40 ms apart, at most six). Tiles past the sixth arrive with the sixth.
 */
@Composable
fun StaggerItem(reveal: Reveal, index: Int, content: @Composable () -> Unit) {
    Box(Modifier.liftIn { reveal.at(index.coerceAtMost(STAGGER_MAX - 1)) }) { content() }
}

/** The stagger for a screen's first tiles; put [Reveal.watch] on the screen's column. */
@Composable
fun rememberStagger(): Reveal = rememberReveal(count = STAGGER_MAX, staggerMs = 40, durationMs = 260)

private const val STAGGER_MAX = 6
