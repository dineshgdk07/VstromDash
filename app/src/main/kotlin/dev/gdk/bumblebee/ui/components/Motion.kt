package dev.gdk.bumblebee.ui.components

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * How much the app moves. Full: everything. Calm: screen changes, presses and gauges that follow
 * live values, but no count-ups, draw-ons or start-up sequence. Off: everything jumps to its end.
 * The phone's own "remove animations" setting always means Off.
 */
enum class MotionLevel(val label: String, val help: String) {
    FULL("Full", "Screen changes, gauges, rolling numbers and the start-up sequence."),
    CALM("Calm", "Screen changes and gauges only. No count-ups or route draw."),
    OFF("Off", "Nothing moves. Everything jumps straight to its end."),
}

/** The rider's choice, kept on this phone. */
object MotionSettings {
    private const val NAME = "bumblebee_motion"
    private const val KEY = "level"
    private val level = MutableStateFlow(MotionLevel.FULL)

    @Volatile
    private var loaded = false

    fun flow(context: Context): StateFlow<MotionLevel> {
        if (!loaded) {
            loaded = true
            val saved = prefs(context).getString(KEY, null)
            level.value = MotionLevel.entries.firstOrNull { it.name == saved } ?: MotionLevel.FULL
        }
        return level
    }

    fun set(context: Context, value: MotionLevel) {
        prefs(context).edit().putString(KEY, value.name).apply()
        loaded = true
        level.value = value
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}

@Immutable
data class Motion(val level: MotionLevel) {
    /** Screen changes, press travel and gauges that follow a live value. */
    val transitions: Boolean get() = level != MotionLevel.OFF

    /** One-off flourishes: count-ups, route draw-on, the bike's start-up sequence, the key-on sweep. */
    val flourishes: Boolean get() = level == MotionLevel.FULL
}

val LocalMotion = compositionLocalOf { Motion(MotionLevel.FULL) }

/** Puts the rider's motion choice, capped by the phone's setting, under [content]. */
@Composable
fun ProvideMotion(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val chosen by remember(context) { MotionSettings.flow(context) }.collectAsState()
    val systemOn by rememberSystemAnimationsOn()
    val level = if (systemOn) chosen else MotionLevel.OFF
    CompositionLocalProvider(LocalMotion provides Motion(level), content = content)
}

/** Follows the phone's animator duration scale live, so turning animations off applies at once. */
@Composable
private fun rememberSystemAnimationsOn(): State<Boolean> {
    val context = LocalContext.current
    val state = remember(context) { mutableStateOf(systemAnimationsOn(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                state.value = systemAnimationsOn(context)
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return state
}

private fun systemAnimationsOn(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

/** True unless motion is Off. Presses, screen changes and live gauges use this. */
@Composable
internal fun motionAnimationsEnabled(): Boolean = LocalMotion.current.transitions

/** True only at Full. Count-ups, draw-ons and the start-up sequence use this. */
@Composable
internal fun motionFlourishes(): Boolean = LocalMotion.current.flourishes

/**
 * The app's three springs (docs/design/DESIGN_SYSTEM.md §2.5). Mechanical, never bouncy: only
 * [needle] overshoots, a little, the way a real gauge does.
 */
object MotionSpecs {
    /** Screen changes, cards growing into screens. Critically damped, about 350 ms. */
    fun <T> settle(): FiniteAnimationSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 380f)

    /** Gauges, rings and the speed arc. A slight overshoot, settled in about 450 ms. */
    fun <T> needle(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.78f, stiffness = 120f)

    /** The bottom bar's selection frame: firm, a trace of overshoot, about 300 ms. */
    fun <T> slide(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.82f, stiffness = 420f)

    /** Return of a pressed face. */
    fun <T> press(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.6f)

    const val TAB_MS = 220
    const val DRAW_ON_MS = 800
    const val COUNT_UP_MS = 450
    const val ROLL_MS = 520
}

/**
 * A 0 to 1 fraction that runs once for [key] when it first appears, at Full motion. Coming back to
 * a tab whose state was saved doesn't run it again. Read `.value` inside a draw block so only the
 * drawing repeats, not the layout. It waits while [ready] is false, for data still loading.
 */
@Composable
fun rememberPlayOnce(key: Any?, durationMs: Int, ready: Boolean = true): State<Float> {
    val flourish = motionFlourishes()
    var played by rememberSaveable(key) { mutableStateOf(!flourish) }
    val anim = remember(key) { Animatable(if (played) 1f else 0f) }
    LaunchedEffect(key, ready, flourish) {
        if (played || !ready) return@LaunchedEffect
        if (!flourish) {
            anim.snapTo(1f)
        } else {
            anim.snapTo(0f)
            anim.animateTo(1f, tween(durationMs, easing = FastOutSlowInEasing))
        }
        played = true
    }
    return anim.asState()
}

/**
 * A warning lamp: true and false in turn every [halfPeriodMs], like a real tell-tale. It only
 * runs while [active], so a hidden or calm lamp costs nothing; when motion is off it stays lit.
 */
@Composable
fun rememberBlink(active: Boolean, halfPeriodMs: Long = 500L): State<Boolean> {
    val moving = active && motionAnimationsEnabled()
    return produceState(initialValue = true, moving, halfPeriodMs) {
        value = true
        if (!moving) return@produceState
        while (true) {
            delay(halfPeriodMs)
            value = !value
        }
    }
}
