package dev.gdk.bumblebee.video

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Buildings as one triangle mesh: a wall quad per outline edge and a flat roof. Each vertex has
 * [FLOATS] floats: position (x, y, z), the horizontal part of its normal (walls point out, roofs
 * have none, so up), the distance along the walls in metres (-1 on roofs, for windows), the
 * building's paint seed, and its height above the building's base (so the shader can lower it).
 *
 * The base sits [SINK_M] under the lowest ground at the outline, on the exaggerated terrain; heights
 * stay true to life, so towns on steep hills don't turn into towers.
 */
class BuildingMesh(val vertices: FloatArray, val indices: IntArray) {
    val vertexCount get() = vertices.size / FLOATS

    companion object {
        const val FLOATS = 8
        const val SINK_M = 2.0

        fun build(layer: BuildingLayer, land: Elevation, exaggeration: Double): BuildingMesh {
            var vCount = 0
            var iCount = 0
            for (fp in layer.footprints) {
                val n = fp.xs.size
                vCount += n * 4 + n
                iCount += n * 6 + (n - 2) * 3
            }
            val v = FloatArray(vCount * FLOATS)
            val idx = IntArray(iCount)
            var vi = 0
            var ii = 0
            fun vertex(x: Double, y: Double, z: Double, nx: Double, ny: Double, u: Double, seed: Float, lift: Double) {
                val o = vi * FLOATS
                v[o] = x.toFloat(); v[o + 1] = y.toFloat(); v[o + 2] = z.toFloat()
                v[o + 3] = nx.toFloat(); v[o + 4] = ny.toFloat()
                v[o + 5] = u.toFloat(); v[o + 6] = seed; v[o + 7] = lift.toFloat()
                vi++
            }
            for (fp in layer.footprints) {
                val n = fp.xs.size
                var lo = Double.MAX_VALUE
                var hi = -Double.MAX_VALUE
                for (k in 0 until n) {
                    val g = land.heightAt(fp.xs[k], fp.ys[k])
                    lo = min(lo, g)
                    hi = max(hi, g)
                }
                val base = lo * exaggeration - SINK_M
                // On a slope the uphill side still shows most of the building.
                val top = max(lo * exaggeration + fp.heightM, hi * exaggeration + fp.heightM * 0.7)
                val lift = top - base
                var along = 0.0
                for (k in 0 until n) {
                    val j = (k + 1) % n
                    val dx = fp.xs[j] - fp.xs[k]
                    val dy = fp.ys[j] - fp.ys[k]
                    val len = sqrt(dx * dx + dy * dy)
                    if (len <= 0.0) {
                        // Keep the counts right with an empty quad.
                        repeat(4) { vertex(fp.xs[k], fp.ys[k], base, 0.0, 0.0, along, fp.seed, 0.0) }
                        repeat(6) { idx[ii++] = vi - 1 }
                        continue
                    }
                    // Counter-clockwise outline: outward is to the right of each edge.
                    val nx = dy / len
                    val ny = -dx / len
                    val start = vi
                    vertex(fp.xs[k], fp.ys[k], base, nx, ny, along, fp.seed, 0.0)
                    vertex(fp.xs[j], fp.ys[j], base, nx, ny, along + len, fp.seed, 0.0)
                    vertex(fp.xs[j], fp.ys[j], top, nx, ny, along + len, fp.seed, lift)
                    vertex(fp.xs[k], fp.ys[k], top, nx, ny, along, fp.seed, lift)
                    idx[ii++] = start; idx[ii++] = start + 1; idx[ii++] = start + 2
                    idx[ii++] = start; idx[ii++] = start + 2; idx[ii++] = start + 3
                    along += len
                }
                val roof = vi
                for (k in 0 until n) vertex(fp.xs[k], fp.ys[k], top, 0.0, 0.0, -1.0, fp.seed, lift)
                for (t in triangulate(fp.xs, fp.ys)) idx[ii++] = roof + t
            }
            return BuildingMesh(v, idx)
        }

        /**
         * Ear clipping of a simple counter-clockwise polygon: (n − 2) triangles as vertex indices.
         * A polygon it can't clip (self-touching data) falls back to a fan from the first corner.
         */
        fun triangulate(xs: DoubleArray, ys: DoubleArray): IntArray {
            val n = xs.size
            val out = IntArray(max(0, (n - 2) * 3))
            if (n < 3) return out
            val left = ArrayList<Int>(n).apply { for (i in 0 until n) add(i) }
            var o = 0
            fun cross(a: Int, b: Int, c: Int) = (xs[b] - xs[a]) * (ys[c] - ys[a]) - (ys[b] - ys[a]) * (xs[c] - xs[a])
            fun inside(p: Int, a: Int, b: Int, c: Int) = cross(a, b, p) >= 0 && cross(b, c, p) >= 0 && cross(c, a, p) >= 0
            var guard = n * n
            while (left.size > 3 && guard-- > 0) {
                var clipped = false
                for (k in left.indices) {
                    val a = left[(k - 1 + left.size) % left.size]
                    val b = left[k]
                    val c = left[(k + 1) % left.size]
                    if (cross(a, b, c) <= 0) continue
                    if (left.any { it != a && it != b && it != c && inside(it, a, b, c) }) continue
                    out[o++] = a; out[o++] = b; out[o++] = c
                    left.removeAt(k)
                    clipped = true
                    break
                }
                if (!clipped) break
            }
            if (left.size == 3) {
                out[o++] = left[0]; out[o++] = left[1]; out[o++] = left[2]
            } else {
                for (k in 1 until left.size - 1) {
                    out[o++] = left[0]; out[o++] = left[k]; out[o++] = left[k + 1]
                }
            }
            return out
        }
    }
}
