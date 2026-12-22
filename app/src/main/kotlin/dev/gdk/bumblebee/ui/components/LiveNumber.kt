package dev.gdk.bumblebee.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

/**
 * A number that counts up once when it first shows, then rolls the digits that change, like a
 * mechanical odometer. Plain [Text] when motion is Off; Calm skips the count-up but keeps the roll.
 * Meant for a handful of short values on a screen, never a long list.
 */
@Composable
fun LiveNumber(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    countUp: Boolean = true,
    // False holds the count-up back, for a page that isn't showing yet.
    start: Boolean = true,
) {
    if (!motionAnimationsEnabled()) {
        Text(text, style = style, color = color, maxLines = 1, softWrap = false, modifier = modifier)
        return
    }
    // Count up only once real data is in, so "—" while loading doesn't use up the first showing.
    val countable = countUp && CountUpFormat.countable(text)
    val fraction by rememberPlayOnce(key = "count", durationMs = MotionSpecs.COUNT_UP_MS, ready = countable && start)
    if (countable && fraction < 1f) {
        Text(CountUpFormat.at(text, fraction), style = style, color = color, maxLines = 1, softWrap = false, modifier = modifier)
    } else {
        RollingText(text, style, color, modifier)
    }
}

/** Each character rolls to its new value when it changes; units stay put as the number grows. */
@Composable
fun RollingText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    if (!motionAnimationsEnabled()) {
        Text(text, style = style, color = color, maxLines = 1, softWrap = false, modifier = modifier)
        return
    }
    Row(modifier) {
        text.forEachIndexed { index, ch ->
            // Keyed from the right, so the units digit keeps its slot when a digit is added in front.
            key(text.length - index) {
                AnimatedContent(
                    targetState = ch,
                    transitionSpec = {
                        val up = targetState > initialState
                        val spec = tween<androidx.compose.ui.unit.IntOffset>(MotionSpecs.ROLL_MS)
                        (slideInVertically(spec) { if (up) it else -it } + fadeIn(tween(MotionSpecs.ROLL_MS))) togetherWith
                            (slideOutVertically(spec) { if (up) -it else it } + fadeOut(tween(MotionSpecs.ROLL_MS / 2))) using
                            SizeTransform(clip = true)
                    },
                    label = "digit",
                ) { c ->
                    Text(c.toString(), style = style, color = color, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}
