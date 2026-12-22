package dev.gdk.bumblebee.ride

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lighter tracks for old rides: one fix every [KEEP_EVERY_MS], plus every fix where the line
 * bends, the bike stops or sets off, or the recording has a gap, so a map of the ride still
 * looks the same. Distance, time and speed live on the ride itself and don't change.
 */
object TrackThinning {
    /** Rides older than this keep the lighter track. */
    const val FULL_DETAIL_DAYS = 365L
    const val KEEP_EVERY_MS = 5_000L

    /** A bend sharper than this, from the last kept fix, keeps the fix before it. */
    const val BEND_DEG = 25.0

    /** A pause in the recording longer than this keeps the fixes on both sides of it. */
    const val GAP_MS = 30_000L
    private const val MIN_BEND_RUN_M = 15.0
    private const val STOPPED_MPS = 1.0f

    /** The indexes of [points] (in time order) to keep. First and last are always kept. */
    fun keep(points: List<GpsFix>, everyMs: Long = KEEP_EVERY_MS, bendDeg: Double = BEND_DEG): List<Int> {
        if (points.size <= 2) return points.indices.toList()
        val kept = ArrayList<Int>(points.size / 4 + 2)
        kept += 0
        var last = 0
        for (i in 1 until points.lastIndex) {
            val p = points[i]
            val prev = points[i - 1]
            val next = points[i + 1]
            val keepIt = when {
                p.ts - points[last].ts >= everyMs -> true
                // Either side of a gap, so a resumed ride doesn't draw a straight line over it.
                p.ts - prev.ts >= GAP_MS || next.ts - p.ts >= GAP_MS -> true
                // Stopping and setting off.
                stopped(p) != stopped(prev) -> true
                // A bend: the way on from here turns away from the way here from the last kept fix.
                bends(points[last], p, next, bendDeg) -> true
                else -> false
            }
            if (keepIt) {
                kept += i
                last = i
            }
        }
        kept += points.lastIndex
        return kept
    }

    private fun stopped(p: GpsFix): Boolean = (p.speedMps ?: STOPPED_MPS) < STOPPED_MPS

    private fun bends(from: GpsFix, at: GpsFix, next: GpsFix, bendDeg: Double): Boolean {
        if (Geo.haversineMeters(from.lat, from.lng, at.lat, at.lng) < MIN_BEND_RUN_M) return false
        if (Geo.haversineMeters(at.lat, at.lng, next.lat, next.lng) < 1.0) return false
        val a = bearing(from, at)
        val b = bearing(at, next)
        var d = abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d > bendDeg
    }

    private fun bearing(a: GpsFix, b: GpsFix): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val y = sin(dLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }
}
