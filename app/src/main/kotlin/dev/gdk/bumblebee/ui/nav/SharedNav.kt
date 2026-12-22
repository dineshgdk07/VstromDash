package dev.gdk.bumblebee.ui.nav

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import dev.gdk.bumblebee.ui.components.MotionSpecs
import dev.gdk.bumblebee.ui.components.motionAnimationsEnabled
import dev.gdk.bumblebee.ui.theme.ShapeLg

/** The layout that lets a card and the screen it opens share one set of bounds. */
@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalSharedScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** The screen's own enter and exit, given by the nav host to each destination. */
internal val LocalNavScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/**
 * Marks a card and the screen it opens with the same [key], so opening grows the card into the
 * screen and going back (button or predictive back swipe) shrinks it home. The screen content is
 * drawn at its final size and scaled, never re-measured each frame, so it stays cheap. Outside the
 * nav host, or with motion off, it does nothing.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.sharedCard(key: String): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val nav = LocalNavScope.current ?: return this
    if (!motionAnimationsEnabled()) return this
    return with(shared) {
        this@sharedCard.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = nav,
            enter = fadeIn(tween(MotionSpecs.TAB_MS, delayMillis = 60)),
            exit = fadeOut(tween(MotionSpecs.TAB_MS / 2)),
            boundsTransform = CardBounds,
            clipInOverlayDuringTransition = OverlayClip(ShapeLg),
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
private val CardBounds = BoundsTransform { _: Rect, _: Rect -> MotionSpecs.settle() }
