package dev.gdk.bumblebee.dev

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max

/**
 * An on-phone frame counter, for checking that motion stays smooth: how many frames were drawn,
 * how many missed the screen's refresh, and the slowest. Off unless turned on in Advanced; it
 * reads the system's own frame timings, so it adds no work to drawing. Judge it on a release
 * build: a debug build runs Compose much slower.
 */
object FrameCheck {
    data class Stats(val frames: Int = 0, val slow: Int = 0, val worstMs: Int = 0, val budgetMs: Float = 16.7f) {
        val slowPercent: Float get() = if (frames == 0) 0f else slow * 100f / frames
    }

    /** Whether the counter and its badge are on; Advanced turns it on and off. */
    val enabled = MutableStateFlow(false)

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats

    private var thread: HandlerThread? = null
    private var listener: Window.OnFrameMetricsAvailableListener? = null
    private var window: Window? = null

    @Volatile private var frames = 0
    @Volatile private var slow = 0
    @Volatile private var worstNs = 0L
    @Volatile private var lastPublish = 0L

    fun start(activity: Activity) {
        stop()
        val handlerThread = HandlerThread("frame-check").also { it.start() }
        val refresh = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display?.refreshRate ?: 60f
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay.refreshRate
        }
        // A frame is slow when it took longer than one refresh, with a little slack for timer noise.
        val budgetNs = (1_000_000_000.0 / refresh.coerceAtLeast(30f) * 1.05).toLong()
        val l = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            frames++
            if (total > budgetNs) slow++
            worstNs = max(worstNs, total)
            val now = System.nanoTime()
            if (now - lastPublish > 500_000_000L) {
                lastPublish = now
                _stats.value = Stats(frames, slow, (worstNs / 1_000_000L).toInt(), budgetNs / 1_000_000f)
            }
        }
        activity.window.addOnFrameMetricsAvailableListener(l, Handler(handlerThread.looper))
        thread = handlerThread
        listener = l
        window = activity.window
    }

    fun stop() {
        val l = listener
        val w = window
        if (l != null && w != null) runCatching { w.removeOnFrameMetricsAvailableListener(l) }
        thread?.quitSafely()
        thread = null
        listener = null
        window = null
    }

    /** Turns the counter on or off from Advanced, and remembers the choice. */
    fun setEnabled(activity: Activity, on: Boolean) {
        AdvancedPrefs(activity).frameCheck = on
        enabled.value = on
        if (on) {
            reset()
            start(activity)
        } else {
            stop()
        }
    }

    fun reset() {
        frames = 0
        slow = 0
        worstNs = 0L
        _stats.value = _stats.value.copy(frames = 0, slow = 0, worstMs = 0)
    }
}
