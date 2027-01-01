package dev.gdk.bumblebee.video

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Trees for the ground near a route: positions ([xs], [ys]), heights and a 0..1 seed each, in the
 * plan's local metres. Scattered where the map shows woods, parks and gardens, never on a road or
 * a building, and only near the road, where the camera can see them.
 */
class TreeLayer(val xs: DoubleArray, val ys: DoubleArray, val heights: DoubleArray, val seeds: FloatArray) {
    val size: Int get() = xs.size
}

object Trees {
    /** Trees grow this far either side of the route. */
    const val STRIP_M = 700.0
    const val MAX_TREES = 25_000

    /** Square metres of ground per tree, by how green the map says an area is; null for none. */
    fun spacingFor(strength: Float): Double? = when {
        strength >= 0.95f -> 110.0 // woods
        strength >= 0.75f -> 350.0 // parks
        strength >= 0.6f -> 1_400.0 // grass, gardens, playing fields
        else -> null // wetland, farmland
    }

    fun scatter(map: GroundMap, route: List<Vec3>, buildings: BuildingLayer? = null, max: Int = MAX_TREES): TreeLayer? {
        if (route.size < 2) return null
        // The route every 100 m or so is plenty for "near the road", and keeps a long ride's index small.
        val coarse = ArrayList<Vec3>()
        var acc = 0.0
        for (i in route.indices) {
            if (i > 0) acc += (route[i] - route[i - 1]).flatLength
            if (i == 0 || i == route.lastIndex || acc >= 100.0) {
                coarse += route[i]
                acc = 0.0
            }
        }
        val near = SegmentIndex(coarse.zipWithNext().map { (a, b) -> doubleArrayOf(a.x, a.y, b.x, b.y, STRIP_M) }, STRIP_M)
        val roads = SegmentIndex(
            map.roads.flatMap { r -> (0 until r.xs.size - 1).map { k -> doubleArrayOf(r.xs[k], r.ys[k], r.xs[k + 1], r.ys[k + 1], r.kind.widthM / 2 + 3) } },
            100.0,
        )
        val boxes = buildings?.footprints?.map { fp ->
            doubleArrayOf(fp.xs.min() - 2, fp.ys.min() - 2, fp.xs.max() + 2, fp.ys.max() + 2)
        }.orEmpty()
        val homes = BoxIndex(boxes, 60.0)

        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        val hs = ArrayList<Double>()
        val ss = ArrayList<Float>()
        // Woods first, so a cap keeps the densest green.
        for (area in map.areas.filter { it.kind == AreaKind.GREEN }.sortedByDescending { it.strength }) {
            val spacing = spacingFor(area.strength) ?: continue
            val step = sqrt(spacing)
            val outer = area.rings.first()
            val x0 = outer.first.min()
            val x1 = outer.first.max()
            val y0 = outer.second.min()
            val y1 = outer.second.max()
            if (!near.anyNear((x0 + x1) / 2, (y0 + y1) / 2, maxOf(x1 - x0, y1 - y0) / 2 + STRIP_M)) continue
            var gy = floor(y0 / step) * step
            while (gy < y1) {
                var gx = floor(x0 / step) * step
                while (gx < x1) {
                    val h1 = hash(gx, gy)
                    val px = gx + step * (0.1 + 0.8 * h1)
                    val py = gy + step * (0.1 + 0.8 * hash(gy, gx))
                    gx += step
                    if (!inside(area.rings, px, py)) continue
                    if (!near.within(px, py)) continue
                    if (roads.within(px, py) || homes.contains(px, py)) continue
                    xs += px
                    ys += py
                    hs += 6.0 + 9.0 * hash(px, py)
                    ss += hash(py, px).toFloat()
                    if (xs.size >= max) return TreeLayer(xs.toDoubleArray(), ys.toDoubleArray(), hs.toDoubleArray(), ss.toFloatArray())
                }
                gy += step
            }
        }
        if (xs.isEmpty()) return null
        return TreeLayer(xs.toDoubleArray(), ys.toDoubleArray(), hs.toDoubleArray(), ss.toFloatArray())
    }

    /** Even-odd test over every ring, so holes stay clear. */
    fun inside(rings: List<Pair<DoubleArray, DoubleArray>>, x: Double, y: Double): Boolean {
        var hit = false
        for ((rx, ry) in rings) {
            var j = rx.lastIndex
            for (i in rx.indices) {
                if ((ry[i] > y) != (ry[j] > y) && x < (rx[j] - rx[i]) * (y - ry[i]) / (ry[j] - ry[i]) + rx[i]) hit = !hit
                j = i
            }
        }
        return hit
    }

    /** A steady 0..1 from two numbers, so the same map always grows the same trees. */
    fun hash(a: Double, b: Double): Double {
        var h = java.lang.Double.doubleToLongBits(a * 0.7071 + 1.3) * -0x61c8864680b583ebL xor java.lang.Double.doubleToLongBits(b * 1.4142 - 2.1)
        h = (h xor (h ushr 33)) * -0xae502812aa7333L
        h = h xor (h ushr 29)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    /** Line segments x0, y0, x1, y1, reach in a grid of [cell] metres, for "is this point near one". */
    private class SegmentIndex(private val segs: List<DoubleArray>, private val cell: Double) {
        private val grid = HashMap<Long, MutableList<Int>>()

        init {
            for ((i, s) in segs.withIndex()) {
                val r = s[4]
                val cx0 = floor((min(s[0], s[2]) - r) / cell).toInt()
                val cx1 = floor((max(s[0], s[2]) + r) / cell).toInt()
                val cy0 = floor((min(s[1], s[3]) - r) / cell).toInt()
                val cy1 = floor((max(s[1], s[3]) + r) / cell).toInt()
                for (cx in cx0..cx1) for (cy in cy0..cy1) grid.getOrPut(key(cx, cy)) { mutableListOf() } += i
            }
        }

        fun within(x: Double, y: Double): Boolean {
            val list = grid[key(floor(x / cell).toInt(), floor(y / cell).toInt())] ?: return false
            return list.any { distance(segs[it], x, y) <= segs[it][4] }
        }

        /** Any segment cell within [r] of the point: a quick, generous test for a whole area. */
        fun anyNear(x: Double, y: Double, r: Double): Boolean {
            val c = ceil(r / cell)
            val cx = floor(x / cell).toInt()
            val cy = floor(y / cell).toInt()
            if (c > 400) return true
            for (dx in -c..c) for (dy in -c..c) if (grid.containsKey(key(cx + dx, cy + dy))) return true
            return false
        }

        private fun ceil(v: Double) = kotlin.math.ceil(v).toInt()

        private fun distance(s: DoubleArray, x: Double, y: Double): Double {
            val dx = s[2] - s[0]
            val dy = s[3] - s[1]
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 0) 0.0 else (((x - s[0]) * dx + (y - s[1]) * dy) / len2).coerceIn(0.0, 1.0)
            val ex = s[0] + t * dx - x
            val ey = s[1] + t * dy - y
            return sqrt(ex * ex + ey * ey)
        }
    }

    /** Boxes x0, y0, x1, y1 in a grid, for "is this point inside one". */
    private class BoxIndex(private val boxes: List<DoubleArray>, private val cell: Double) {
        private val grid = HashMap<Long, MutableList<Int>>()

        init {
            for ((i, b) in boxes.withIndex()) {
                for (cx in floor(b[0] / cell).toInt()..floor(b[2] / cell).toInt()) {
                    for (cy in floor(b[1] / cell).toInt()..floor(b[3] / cell).toInt()) grid.getOrPut(key(cx, cy)) { mutableListOf() } += i
                }
            }
        }

        fun contains(x: Double, y: Double): Boolean {
            val list = grid[key(floor(x / cell).toInt(), floor(y / cell).toInt())] ?: return false
            return list.any { val b = boxes[it]; x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3] }
        }
    }

    private fun key(cx: Int, cy: Int) = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
}

/**
 * Trees as one mesh: a round, six-sided crown (two cones, wide in the middle) on each, sitting on
 * the exaggerated ground. Each vertex has [FLOATS] floats: position (x, y, z), normal (x, y, z),
 * the tree's seed for its shade of green, and the ground height under it (so the shader can grow
 * it from there).
 */
class TreeMesh(val vertices: FloatArray, val indices: IntArray) {
    companion object {
        const val FLOATS = 8
        private const val SIDES = 6
        private const val PER_TREE = SIDES + 2

        fun build(trees: TreeLayer, land: Elevation, exaggeration: Double): TreeMesh {
            val n = trees.size
            val v = FloatArray(n * PER_TREE * FLOATS)
            val idx = IntArray(n * SIDES * 2 * 3)
            var vi = 0
            var ii = 0
            var ground = 0.0
            fun vertex(x: Double, y: Double, z: Double, nx: Double, ny: Double, nz: Double, seed: Float) {
                val o = vi * FLOATS
                v[o] = x.toFloat(); v[o + 1] = y.toFloat(); v[o + 2] = z.toFloat()
                v[o + 3] = nx.toFloat(); v[o + 4] = ny.toFloat(); v[o + 5] = nz.toFloat()
                v[o + 6] = seed
                v[o + 7] = ground.toFloat()
                vi++
            }
            for (t in 0 until n) {
                val x = trees.xs[t]
                val y = trees.ys[t]
                val h = trees.heights[t]
                val seed = trees.seeds[t]
                ground = land.heightAt(x, y) * exaggeration
                val r = h * (0.38 + 0.12 * seed)
                val mid = ground + h * 0.55
                val base = vi
                vertex(x, y, ground + h * 0.18, 0.0, 0.0, -1.0, seed)
                vertex(x, y, ground + h, 0.0, 0.0, 1.0, seed)
                val turn = seed * PI
                for (k in 0 until SIDES) {
                    val a = turn + 2 * PI * k / SIDES
                    val c = cos(a)
                    val s = sin(a)
                    vertex(x + c * r, y + s * r, mid, c * 0.9, s * 0.9, 0.2, seed)
                }
                for (k in 0 until SIDES) {
                    val a = base + 2 + k
                    val b = base + 2 + (k + 1) % SIDES
                    idx[ii++] = base + 1; idx[ii++] = a; idx[ii++] = b
                    idx[ii++] = base; idx[ii++] = b; idx[ii++] = a
                }
            }
            return TreeMesh(v, idx)
        }
    }
}
