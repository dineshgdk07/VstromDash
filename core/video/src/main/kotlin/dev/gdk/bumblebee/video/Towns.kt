package dev.gdk.bumblebee.video

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * The built-up stretches of a route, from the buildings along it: the densest kilometres, as
 * moments the video pauses on. On a long ride the camera flies too high to show buildings while
 * it keeps up with the bike; a pause over a town brings it down where they show.
 */
object Towns {
    const val BIN_M = 1_000.0
    const val MIN_BUILDINGS = 250
    const val MAX_TOWNS = 2

    fun find(layer: BuildingLayer, path: RoutePath, labels: List<PlaceLabel> = emptyList()): List<VideoMoment> {
        if (path.length < BIN_M * 3) return emptyList()
        val bins = IntArray((path.length / BIN_M).toInt() + 1)
        val index = PathIndex(path)
        for (fp in layer.footprints) {
            val (cx, cy) = Buildings.centroid(fp.xs, fp.ys)
            val d = index.along(cx, cy) ?: continue
            bins[(d / BIN_M).toInt().coerceIn(0, bins.lastIndex)]++
        }
        // Three kilometres at a time, so a town that straddles two bins still counts whole.
        val sums = IntArray(bins.size) { i -> (i - 1..i + 1).sumOf { bins.getOrElse(it) { 0 } } }
        val gap = path.length * 0.15
        val out = ArrayList<VideoMoment>()
        for (i in sums.indices.sortedByDescending { sums[it] }) {
            if (out.size >= MAX_TOWNS || sums[i] < MIN_BUILDINGS) break
            val d = (i + 0.5) * BIN_M
            if (d < path.length * 0.06 || d > path.length * 0.94) continue
            if (out.any { abs(it.distanceM - d) < gap }) continue
            val name = labels.filter { it.kind == null }.minByOrNull { abs(it.distanceM - d) }?.takeIf { abs(it.distanceM - d) < 4 * BIN_M }?.name
            out += VideoMoment(MomentKind.TOWN, d, if (name != null) "Through $name" else "Through town", String.format(Locale.ENGLISH, "%,d buildings", sums[i]))
        }
        return out.sortedBy { it.distanceM }
    }

    /** The route's points on a 250 m grid, to find how far along it a point lies. */
    private class PathIndex(private val path: RoutePath) {
        private val cell = 250.0
        private val grid = HashMap<Long, MutableList<Int>>()

        init {
            for (i in path.points.indices step 3) {
                val p = path.points[i]
                grid.getOrPut(key(floor(p.x / cell).toInt(), floor(p.y / cell).toInt())) { mutableListOf() } += i
            }
        }

        fun along(x: Double, y: Double): Double? {
            val cx = floor(x / cell).toInt()
            val cy = floor(y / cell).toInt()
            var best = -1
            var bestD = Double.MAX_VALUE
            for (dx in -2..2) for (dy in -2..2) {
                val list = grid[key(cx + dx, cy + dy)] ?: continue
                for (i in list) {
                    val p = path.points[i]
                    val d = (p.x - x) * (p.x - x) + (p.y - y) * (p.y - y)
                    if (d < bestD) { bestD = d; best = i }
                }
            }
            return if (best < 0) null else path.along[best]
        }

        private fun key(cx: Int, cy: Int) = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
    }
}
