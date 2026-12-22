package dev.gdk.bumblebee.ui.nav

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import dev.gdk.bumblebee.ui.components.Motion
import dev.gdk.bumblebee.ui.components.MotionSpecs

/*
 * Two kinds of screen change. Between the five tabs: a short sideways slide, a third of the width,
 * so the bar's order reads left to right. Into a detail screen: the tapped card grows into it
 * (Modifier.sharedCard) while the screen behind fades, and back shrinks it home; during a
 * predictive back swipe the leaving screen scales down with the gesture.
 */

private val SlideSpec = tween<IntOffset>(MotionSpecs.TAB_MS, easing = FastOutSlowInEasing)
private val FadeSpec = tween<Float>(MotionSpecs.TAB_MS * 2 / 3)
private val HoldSpec = tween<Float>(300)

internal fun isTab(route: String?): Boolean = Pillar.entries.any { it.route == route }

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pillarEnter(motion: Motion): EnterTransition {
    if (!motion.transitions) return EnterTransition.None
    val to = targetState.destination.route
    if (!isTab(to)) return fadeIn(FadeSpec)
    val dir = slideDir(initialState.destination.route, to)
    return slideInHorizontally(SlideSpec) { dir * it / 3 } + fadeIn(FadeSpec)
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pillarExit(motion: Motion): ExitTransition {
    if (!motion.transitions) return ExitTransition.None
    val from = initialState.destination.route
    val to = targetState.destination.route
    // Opening a detail screen: the screen behind holds and fades while the card grows over it.
    if (!isTab(to) || !isTab(from)) return fadeOut(HoldSpec)
    val dir = slideDir(from, to)
    return slideOutHorizontally(SlideSpec) { -dir * it / 3 } + fadeOut(FadeSpec)
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pillarPopEnter(motion: Motion): EnterTransition {
    if (!motion.transitions) return EnterTransition.None
    val from = initialState.destination.route
    val to = targetState.destination.route
    if (!isTab(from) || !isTab(to)) return fadeIn(HoldSpec)
    val dir = slideDir(from, to)
    return slideInHorizontally(SlideSpec) { dir * it / 3 } + fadeIn(FadeSpec)
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pillarPopExit(motion: Motion): ExitTransition {
    if (!motion.transitions) return ExitTransition.None
    val from = initialState.destination.route
    val to = targetState.destination.route
    // Leaving a detail screen: it shrinks a little and fades, which a predictive back swipe scrubs.
    if (!isTab(from)) return scaleOut(tween(300), targetScale = 0.9f) + fadeOut(HoldSpec)
    val dir = slideDir(from, to)
    return slideOutHorizontally(SlideSpec) { -dir * it / 3 } + fadeOut(FadeSpec)
}

internal fun tabIndex(route: String?): Int {
    val core = if (route == "fuel") Pillar.GARAGE.route else route
    val i = CockpitCoreOrder.indexOfFirst { it.route == core }
    return if (i >= 0) i else CockpitCoreOrder.indexOf(Pillar.COCKPIT)
}

private fun slideDir(from: String?, to: String?): Int {
    val a = tabIndex(from)
    val b = tabIndex(to)
    return if (b >= a) 1 else -1
}
