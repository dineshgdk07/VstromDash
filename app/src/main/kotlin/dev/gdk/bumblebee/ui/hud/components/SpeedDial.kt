package dev.gdk.bumblebee.ui.hud.components

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gdk.bumblebee.ui.components.LocalMotion
import dev.gdk.bumblebee.ui.components.MotionSpecs
import dev.gdk.bumblebee.ui.theme.ForgeWhite
import dev.gdk.bumblebee.ui.theme.SuzukiYellow
import dev.gdk.bumblebee.ride.SpeedSource
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private const val START_DEG = 135f
private const val SWEEP_DEG = 270f
private const val SPEED_MAX = 160
private const val SPEED_MAJOR = 20

@Composable
fun SpeedDial(
    digital: String,
    speedKmh: Int,
    odometerKm: Int?,
    fuelBars: Int?,
    modifier: Modifier = Modifier,
    tripAKm: Double? = null,
    tripBKm: Double? = null,
    economyKml: Double? = null,
    heading: String? = null,
    speedSource: SpeedSource = SpeedSource.NONE,
) {
    val fuelFrac = ((fuelBars ?: 0).coerceIn(0, 6)) / 6f
    val speedFrac = (speedKmh.coerceIn(0, SPEED_MAX)).toFloat() / SPEED_MAX
    val arc = rememberSpeedArc(speedFrac)
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val d = min(maxWidth.value, maxHeight.value)
        // Three layers, so the moving arc redraws alone: the face under it and the scale over it
        // are kept as recorded drawings and only redraw when their own values change.
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val half = min(size.width, size.height) / 2f
            val c = Offset(size.width / 2f, size.height / 2f)
            bezel(c, half)
            dialFace(c, half)
            bandTrack(c, half)
        }
        Canvas(Modifier.matchParentSize()) {
            val half = min(size.width, size.height) / 2f
            bandFill(Offset(size.width / 2f, size.height / 2f), half, arc.value)
        }
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val half = min(size.width, size.height) / 2f
            val c = Offset(size.width / 2f, size.height / 2f)

            speedScale(c, half)
            subDial(
                center = c + Offset(-half * 0.56f, half * 0.10f),
                r = half * 0.135f,
                frac = fuelFrac,
                accent = SuzukiYellow,
                topLabel = "F",
                bottomLabel = "E",
                start = 200f,
                sweep = 140f,
                labelSide = 0f,
            )
            subDial(
                center = c + Offset(half * 0.56f, half * 0.10f),
                r = half * 0.135f,
                frac = ((economyKml ?: 0.0).coerceIn(0.0, 60.0) / 60.0).toFloat(),
                accent = SuzukiYellow,
                topLabel = "",
                bottomLabel = "",
                start = 200f,
                sweep = 140f,
                labelSide = 0f,
            )
            val economyPaint = Paint().apply {
                color = android.graphics.Color.argb(210, 245, 245, 245)
                textAlign = Paint.Align.CENTER
                textSize = half * 0.075f
                isAntiAlias = true
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            drawContext.canvas.nativeCanvas.drawText(
                economyKml?.let { "%.0f".format(java.util.Locale.ROOT, it) } ?: "—",
                c.x + half * 0.56f,
                c.y + half * 0.13f,
                economyPaint,
            )
            economyPaint.textSize = half * 0.036f
            economyPaint.color = android.graphics.Color.argb(150, 190, 195, 202)
            drawContext.canvas.nativeCanvas.drawText(
                "km/L",
                c.x + half * 0.56f,
                c.y + half * 0.19f,
                economyPaint,
            )
            economyPaint.textSize = half * 0.075f
            drawContext.canvas.nativeCanvas.drawText(
                fuelBars?.toString() ?: "—",
                c.x - half * 0.56f,
                c.y + half * 0.13f,
                economyPaint,
            )
            economyPaint.textSize = half * 0.036f
            economyPaint.color = android.graphics.Color.argb(150, 190, 195, 202)
            drawContext.canvas.nativeCanvas.drawText(
                "BARS",
                c.x - half * 0.56f,
                c.y + half * 0.19f,
                economyPaint,
            )
        }
        Column(
            modifier = Modifier.width((d * 0.52f).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "V-STROM 250 SX",
                color = ForgeWhite.copy(alpha = 0.55f),
                fontSize = (d * 0.035f).sp,
                letterSpacing = 1.2.sp,
                maxLines = 1,
            )
            Text(
                digital,
                color = ForgeWhite,
                fontSize = (d * 0.215f).sp,
                fontWeight = FontWeight.Bold,
                fontStyle = FontStyle.Italic,
                style = MaterialTheme.typography.displayLarge,
            )
            Text(
                "km/h",
                style = MaterialTheme.typography.titleMedium,
                fontSize = (d * 0.046f).sp,
                color = ForgeWhite.copy(alpha = 0.5f),
            )
            Text(
                "${heading ?: "—"}   ·   ${when (speedSource) { SpeedSource.GPS -> "GPS"; SpeedSource.BLE -> "BLE"; SpeedSource.NONE -> "NO FIX" }}",
                style = MaterialTheme.typography.titleSmall,
                fontSize = (d * 0.034f).sp,
                color = if (speedSource == SpeedSource.NONE) ForgeWhite.copy(alpha = 0.48f) else SuzukiYellow,
                modifier = Modifier.padding(top = (d * 0.008f).dp),
                maxLines = 1,
            )
            Text(
                "ODO  ${odometerKm?.let { "%,d".format(java.util.Locale.ROOT, it) } ?: "—"} km",
                style = MaterialTheme.typography.titleSmall,
                fontSize = (d * 0.036f).sp,
                color = ForgeWhite.copy(alpha = 0.66f),
                modifier = Modifier.padding(top = (d * 0.012f).dp),
                maxLines = 1,
            )
            Text(
                "A ${tripAKm?.let { java.lang.String.format(java.util.Locale.ROOT, "%.1f", it) } ?: "—"} km     B ${tripBKm?.let { java.lang.String.format(java.util.Locale.ROOT, "%.1f", it) } ?: "—"} km",
                style = MaterialTheme.typography.titleSmall,
                fontSize = (d * 0.032f).sp,
                color = ForgeWhite.copy(alpha = 0.66f),
                maxLines = 1,
            )
        }
    }
}

/** Thin dark rim with a soft top highlight, like the mock's recessed pod. */
private fun DrawScope.bezel(c: Offset, half: Float) {
    drawCircle(Color.Black.copy(alpha = 0.6f), half, c)
    drawCircle(
        Brush.sweepGradient(
            listOf(
                Color(0xFF303338),
                Color(0xFF6E7278),
                Color(0xFF15171B),
                Color(0xFF3C4046),
                Color(0xFF0D0E11),
                Color(0xFF52565C),
                Color(0xFF303338),
            ),
            center = c,
        ),
        half * 0.975f,
        c,
        style = Stroke(half * 0.045f),
    )
    drawCircle(Color.Black.copy(alpha = 0.75f), half * 0.945f, c, style = Stroke(half * 0.03f))
}

private fun DrawScope.dialFace(c: Offset, half: Float) {
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFF15171C), Color(0xFF0A0B0E), Color(0xFF060607)),
            center = c.copy(y = c.y - half * 0.25f),
            radius = half * 1.15f,
        ),
        half * 0.93f,
        c,
    )
    drawCircle(Color.White.copy(alpha = 0.05f), half * 0.93f, c, style = Stroke(1.dp.toPx()))
}

/**
 * The speed arc's position, 0 to 1. Speed arrives about once a second, so the arc glides to each
 * reading on the needle spring while the digits show the exact value. When the HUD opens with the
 * bike still, the arc sweeps to 160 and back first, like the cluster at key-on. Read [State.value]
 * only while drawing, so the glide never recomposes the HUD.
 */
@Composable
private fun rememberSpeedArc(target: Float): State<Float> {
    val motion = LocalMotion.current
    val arc = remember { Animatable(target) }
    val latest = rememberUpdatedState(target)
    // Decided once, on first showing: a sweep only from standstill, and only at Full motion.
    val sweep = remember { booleanArrayOf(motion.flourishes && target == 0f) }
    LaunchedEffect(motion.transitions) {
        if (sweep[0] && motion.transitions) {
            sweep[0] = false
            arc.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
            arc.animateTo(latest.value, tween(750, easing = FastOutSlowInEasing))
        }
        snapshotFlow { latest.value }.collectLatest { t ->
            if (motion.transitions) arc.animateTo(t, MotionSpecs.needle()) else arc.snapTo(t)
        }
    }
    return arc.asState()
}

private fun DrawScope.bandGeometry(c: Offset, half: Float): Pair<Offset, Size> {
    val bandR = (half * 0.735f + half * 0.600f) / 2f
    return Offset(c.x - bandR, c.y - bandR) to Size(bandR * 2, bandR * 2)
}

private fun DrawScope.bandTrack(c: Offset, half: Float) {
    val (topLeft, size) = bandGeometry(c, half)
    drawArc(
        Color.White.copy(alpha = 0.04f),
        START_DEG,
        SWEEP_DEG,
        false,
        topLeft = topLeft,
        size = size,
        style = Stroke(half * 0.135f, cap = StrokeCap.Butt),
    )
}

private fun DrawScope.bandFill(c: Offset, half: Float, speedFrac: Float) {
    val frac = speedFrac.coerceIn(0f, 1f)
    if (frac <= 0f) return
    val (topLeft, size) = bandGeometry(c, half)
    drawArc(
        SuzukiYellow.copy(alpha = 0.55f),
        START_DEG,
        SWEEP_DEG * frac,
        false,
        topLeft = topLeft,
        size = size,
        style = Stroke(half * 0.08f, cap = StrokeCap.Butt),
    )
}

private fun DrawScope.speedScale(c: Offset, half: Float) {
    val tickOuter = half * 0.735f
    val majorInner = half * 0.600f
    val minorInner = half * 0.662f
    val numberR = half * 0.885f

    val numberPaint = Paint().apply {
        color = android.graphics.Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = half * 0.072f
        isAntiAlias = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val nc = drawContext.canvas.nativeCanvas

    var v = 0
    while (v <= SPEED_MAX) {
        val major = v % SPEED_MAJOR == 0
        val rad = Math.toRadians((START_DEG + SWEEP_DEG * (v.toFloat() / SPEED_MAX)).toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        drawLine(
            if (major) ForgeWhite else ForgeWhite.copy(alpha = 0.45f),
            Offset(c.x + (if (major) majorInner else minorInner) * cosA, c.y + (if (major) majorInner else minorInner) * sinA),
            Offset(c.x + tickOuter * cosA, c.y + tickOuter * sinA),
            strokeWidth = if (major) half * 0.030f else half * 0.011f,
            cap = StrokeCap.Butt,
        )
        if (major) {
            nc.drawText(
                "$v",
                c.x + numberR * cosA,
                c.y + numberR * sinA + half * 0.035f,
                numberPaint,
            )
        }
        v += 10
    }
}

private fun DrawScope.subDial(
    center: Offset,
    r: Float,
    frac: Float,
    accent: Color,
    topLabel: String,
    bottomLabel: String,
    start: Float,
    sweep: Float,
    labelSide: Float,
) {
    val tl = Offset(center.x - r, center.y - r)
    val sz = Size(r * 2, r * 2)
    val st = Stroke(width = r * 0.17f, cap = StrokeCap.Butt)
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFF15181D), Color.Transparent),
            center = center,
            radius = r * 1.45f,
        ),
        r * 1.45f,
        center,
    )
    drawArc(Color(0xFF23262B), start, sweep, false, style = st, topLeft = tl, size = sz)
    if (frac > 0f) {
        drawArc(accent, start, sweep * frac, false, style = st, topLeft = tl, size = sz)
    }

    // Graduation ticks sitting just inside the arc.
    val tickOut = r * 0.86f
    val tickIn = r * 0.66f
    repeat(5) { i ->
        val rad = Math.toRadians((start + sweep * (i / 4f)).toDouble())
        val ca = cos(rad).toFloat()
        val sa = sin(rad).toFloat()
        drawLine(
            ForgeWhite.copy(alpha = if (i % 2 == 0) 0.75f else 0.42f),
            Offset(center.x + tickIn * ca, center.y + tickIn * sa),
            Offset(center.x + tickOut * ca, center.y + tickOut * sa),
            strokeWidth = if (i % 2 == 0) r * 0.055f else r * 0.032f,
        )
    }

    val paint = Paint().apply {
        color = android.graphics.Color.argb(185, 225, 228, 232)
        textAlign = Paint.Align.CENTER
        textSize = r * 0.46f
        isAntiAlias = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val nc = drawContext.canvas.nativeCanvas
    val lx = center.x + labelSide * r * 1.02f
    nc.drawText(topLabel, lx, center.y - r * 0.62f, paint)
    nc.drawText(bottomLabel, lx, center.y + r * 1.05f, paint)
}
