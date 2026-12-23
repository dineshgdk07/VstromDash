package dev.gdk.bumblebee.video

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Riding highlights read from the GPS: the hardest corner, the quickest pull-away from a stop, and
 * the longest straight. Each is a [VideoMoment] the timeline can pause on. Thresholds keep out
 * what GPS noise could fake: a corner needs a real speed and a sane radius, a pull-away a believable
 * time, a straight at least a kilometre.
 */
object Highlights {
    const val MIN_CORNER_KMH = 20.0
    const val MIN_CORNER_RADIUS_M = 12.0
    const val MIN_LEAN_DEG = 15.0
    const val MAX_LEAN_DEG = 48.0
    const val LAUNCH_TO_KMH = 50.0
    const val LAUNCH_MIN_S = 2.5
    const val LAUNCH_MAX_S = 20.0
    const val MIN_STRAIGHT_M = 1_000.0
    const val STRAIGHT_TOLERANCE_DEG = 5.0

    /**
     * [alongD] and [alongTs] are each kept fix's distance along the trimmed route and its time;
     * [speedsKmh] its speed.
     */
    fun find(path: RoutePath, alongD: DoubleArray, alongTs: LongArray, speedsKmh: DoubleArray): List<VideoMoment> =
        listOfNotNull(
            corner(path) { d -> speedNear(alongD, speedsKmh, d) },
            launch(alongD, alongTs, speedsKmh),
            straight(path),
        )

    /**
     * The bend with the most sideways pull at the speed it was taken: v² / r, where r comes from
     * how much the road turns over 80 m. Shown as the lean that pull needs, atan(a / g).
     */
    fun corner(path: RoutePath, speedAt: (Double) -> Double?): VideoMoment? {
        val half = 40.0
        var best = 0.0
        var bestD = -1.0
        var bestKmh = 0.0
        var d = half
        while (d < path.length - half) {
            val kmh = speedAt(d)
            if (kmh != null && kmh >= MIN_CORNER_KMH) {
                val a = path.heading(d, half, 0.0)
                val b = path.heading(d, 0.0, half)
                val turn = abs(atan2(a.x * b.y - a.y * b.x, a.dot(b)))
                if (turn > 0.15) {
                    val r = half / turn
                    if (r >= MIN_CORNER_RADIUS_M) {
                        val v = kmh / 3.6
                        val lean = Math.toDegrees(atan(v * v / r / G))
                        if (lean in MIN_LEAN_DEG..MAX_LEAN_DEG && lean > best) {
                            best = lean
                            bestD = d
                            bestKmh = kmh
                        }
                    }
                }
            }
            d += 10.0
        }
        if (bestD < 0) return null
        return VideoMoment(MomentKind.CORNER, bestD, "Hardest corner", "${bestKmh.roundToInt()} km/h · about ${best.roundToInt()}° lean")
    }

    /** The quickest time from rolling off a stop to [LAUNCH_TO_KMH], without stopping again on the way. */
    fun launch(alongD: DoubleArray, alongTs: LongArray, speedsKmh: DoubleArray): VideoMoment? {
        var bestS = Double.MAX_VALUE
        var bestD = -1.0
        for (i in 0 until speedsKmh.size - 1) {
            // The last still fix before moving off.
            if (speedsKmh[i] >= 5.0 || speedsKmh[i + 1] < 5.0) continue
            var j = i + 1
            while (j < speedsKmh.size) {
                val dt = (alongTs[j] - alongTs[i]) / 1000.0
                if (dt > LAUNCH_MAX_S || speedsKmh[j] < 3.0) break
                if (speedsKmh[j] >= LAUNCH_TO_KMH) {
                    // Fixes far apart can't time it.
                    val gaps = (i + 1..j).maxOf { alongTs[it] - alongTs[it - 1] }
                    if (dt >= LAUNCH_MIN_S && gaps <= 3_000 && dt < bestS) {
                        bestS = dt
                        bestD = (alongD[i] + alongD[j]) / 2
                    }
                    break
                }
                j++
            }
        }
        if (bestD < 0) return null
        return VideoMoment(MomentKind.LAUNCH, bestD, "Quickest pull-away", String.format(Locale.ENGLISH, "0–%d km/h in %.1f s", LAUNCH_TO_KMH.toInt(), bestS))
    }

    /** The longest run where the road holds within [STRAIGHT_TOLERANCE_DEG] of one heading. */
    fun straight(path: RoutePath): VideoMoment? {
        val step = 25.0
        val n = (path.length / step).toInt()
        if (n < 3) return null
        val headings = DoubleArray(n + 1) { k ->
            val h = path.heading(k * step, step, step)
            atan2(h.y, h.x)
        }
        var bestLen = 0.0
        var bestMid = 0.0
        var start = 0
        while (start < n) {
            val ref = headings[start]
            var end = start
            while (end + 1 <= n && abs(angle(headings[end + 1] - ref)) <= Math.toRadians(STRAIGHT_TOLERANCE_DEG)) end++
            val len = (end - start) * step
            if (len > bestLen) {
                bestLen = len
                bestMid = (start + end) / 2.0 * step
            }
            start = maxOf(end, start + 1)
        }
        if (bestLen < MIN_STRAIGHT_M) return null
        return VideoMoment(MomentKind.STRAIGHT, bestMid, "Longest straight", String.format(Locale.ENGLISH, "%.1f km", bestLen / 1000))
    }

    /** Median speed of the fixes around [d], so one bad reading can't make a corner. */
    fun speedNear(alongD: DoubleArray, speedsKmh: DoubleArray, d: Double): Double? {
        if (alongD.isEmpty()) return null
        var lo = 0
        var hi = alongD.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (alongD[mid] <= d) lo = mid else hi = mid - 1
        }
        val a = maxOf(0, lo - 2)
        val b = minOf(alongD.lastIndex, lo + 2)
        val near = (a..b).map { speedsKmh[it] }.sorted()
        return near[near.size / 2]
    }

    private fun angle(a: Double): Double {
        var x = a
        while (x > PI) x -= 2 * PI
        while (x < -PI) x += 2 * PI
        return x
    }

    private const val G = 9.81
}
