package dev.gdk.bumblebee.video

/**
 * Just enough of a Mapbox Vector Tile (v2) reader for building footprints: layers, their keys and
 * values, and features with their tags and geometry commands. Layers [wanted] rejects are skipped
 * without decoding their features.
 */
class VectorTile private constructor(val layers: List<Layer>) {

    class Layer(val name: String, val extent: Int, val features: List<Feature>)

    class Feature(val type: Int, val tags: Map<String, Any>, val geometry: IntArray) {
        val isPolygon: Boolean get() = type == POLYGON

        /** The rings, each as x, y pairs in tile units; the last point repeats the first only if the data does. */
        fun rings(): List<DoubleArray> {
            val out = mutableListOf<DoubleArray>()
            var cur = ArrayList<Double>()
            var x = 0
            var y = 0
            var i = 0
            while (i < geometry.size) {
                val cmd = geometry[i++]
                val id = cmd and 0x7
                val count = cmd ushr 3
                when (id) {
                    MOVE_TO, LINE_TO -> repeat(count) {
                        if (i + 1 >= geometry.size) return out.also { if (cur.size >= 6) it += cur.toDoubleArray() }
                        if (id == MOVE_TO) {
                            if (cur.size >= 6) out += cur.toDoubleArray()
                            cur = ArrayList()
                        }
                        x += zigzag(geometry[i++])
                        y += zigzag(geometry[i++])
                        cur += x.toDouble()
                        cur += y.toDouble()
                    }
                    CLOSE_PATH -> {
                        if (cur.size >= 6) out += cur.toDoubleArray()
                        cur = ArrayList()
                    }
                    else -> return out
                }
            }
            if (cur.size >= 6) out += cur.toDoubleArray()
            return out
        }

        val isLine: Boolean get() = type == LINESTRING
        val isPoint: Boolean get() = type == POINT

        /** A point feature's points, as x, y pairs in tile units. */
        fun points(): DoubleArray {
            val out = ArrayList<Double>()
            var x = 0
            var y = 0
            var i = 0
            while (i < geometry.size) {
                val cmd = geometry[i++]
                if (cmd and 0x7 != MOVE_TO) break
                repeat(cmd ushr 3) {
                    if (i + 1 >= geometry.size) return out.toDoubleArray()
                    x += zigzag(geometry[i++])
                    y += zigzag(geometry[i++])
                    out += x.toDouble()
                    out += y.toDouble()
                }
            }
            return out.toDoubleArray()
        }

        /** Line strings as x, y pairs in tile units, each with at least two points. */
        fun lines(): List<DoubleArray> {
            val out = mutableListOf<DoubleArray>()
            var cur = ArrayList<Double>()
            var x = 0
            var y = 0
            var i = 0
            while (i < geometry.size) {
                val cmd = geometry[i++]
                val id = cmd and 0x7
                val count = cmd ushr 3
                if (id != MOVE_TO && id != LINE_TO) break
                repeat(count) {
                    if (i + 1 >= geometry.size) return out.also { if (cur.size >= 4) it += cur.toDoubleArray() }
                    if (id == MOVE_TO) {
                        if (cur.size >= 4) out += cur.toDoubleArray()
                        cur = ArrayList()
                    }
                    x += zigzag(geometry[i++])
                    y += zigzag(geometry[i++])
                    cur += x.toDouble()
                    cur += y.toDouble()
                }
            }
            if (cur.size >= 4) out += cur.toDoubleArray()
            return out
        }

        /**
         * Polygons with their holes: each list starts with an outer ring, and the rings after it
         * with the opposite winding are its holes.
         */
        fun polygons(): List<List<DoubleArray>> {
            val rings = rings()
            if (rings.isEmpty()) return emptyList()
            val firstSign = Math.signum(area(rings[0]))
            if (firstSign == 0.0) return emptyList()
            val out = mutableListOf<MutableList<DoubleArray>>()
            for (r in rings) {
                val s = Math.signum(area(r))
                if (s == firstSign || out.isEmpty()) out += mutableListOf(r) else if (s != 0.0) out.last() += r
            }
            return out
        }

        /**
         * Polygons as outer rings only: a ring with the same winding as the feature's first ring
         * starts a polygon, an opposite one is a hole (courtyards are left out, roofs cover them).
         */
        fun outerRings(): List<DoubleArray> {
            val rings = rings()
            if (rings.isEmpty()) return emptyList()
            val firstSign = Math.signum(area(rings[0]))
            if (firstSign == 0.0) return emptyList()
            return rings.filter { Math.signum(area(it)) == firstSign }
        }

        private fun zigzag(n: Int): Int = (n ushr 1) xor -(n and 1)
    }

    companion object {
        const val POINT = 1
        const val LINESTRING = 2
        const val POLYGON = 3
        private const val MOVE_TO = 1
        private const val LINE_TO = 2
        private const val CLOSE_PATH = 7

        /** Shoelace area of x, y pairs: positive for a clockwise ring in tile units (y down). */
        fun area(xy: DoubleArray): Double {
            var s = 0.0
            val n = xy.size / 2
            for (i in 0 until n) {
                val j = (i + 1) % n
                s += xy[i * 2] * xy[j * 2 + 1] - xy[j * 2] * xy[i * 2 + 1]
            }
            return s / 2
        }

        /** Reads [bytes]; malformed data stops the read and keeps what was whole. */
        fun decode(bytes: ByteArray, wanted: (String) -> Boolean = { true }): VectorTile {
            val layers = mutableListOf<Layer>()
            runCatching {
                val r = Reader(bytes, 0, bytes.size)
                while (r.more()) {
                    val (field, wire) = r.key()
                    if (field == 3 && wire == 2) {
                        val (start, end) = r.span()
                        readLayer(bytes, start, end, wanted)?.let { layers += it }
                    } else {
                        r.skip(wire)
                    }
                }
            }
            return VectorTile(layers)
        }

        private fun readLayer(bytes: ByteArray, start: Int, end: Int, wanted: (String) -> Boolean): Layer? {
            var name = ""
            var extent = 4096
            val keys = mutableListOf<String>()
            val values = mutableListOf<Any>()
            val features = mutableListOf<Pair<Int, Int>>()
            val r = Reader(bytes, start, end)
            while (r.more()) {
                val (field, wire) = r.key()
                when {
                    field == 1 && wire == 2 -> name = r.string()
                    field == 2 && wire == 2 -> features += r.span()
                    field == 3 && wire == 2 -> keys += r.string()
                    field == 4 && wire == 2 -> r.span().let { (s, e) -> values += readValue(bytes, s, e) }
                    field == 5 && wire == 0 -> extent = r.varint().toInt()
                    else -> r.skip(wire)
                }
            }
            if (!wanted(name)) return null
            val out = features.mapNotNull { (s, e) -> readFeature(bytes, s, e, keys, values) }
            return Layer(name, extent.coerceAtLeast(1), out)
        }

        private fun readValue(bytes: ByteArray, start: Int, end: Int): Any {
            val r = Reader(bytes, start, end)
            var v: Any = ""
            while (r.more()) {
                val (field, wire) = r.key()
                v = when {
                    field == 1 && wire == 2 -> r.string()
                    field == 2 && wire == 5 -> java.lang.Float.intBitsToFloat(r.fixed32()).toDouble()
                    field == 3 && wire == 1 -> java.lang.Double.longBitsToDouble(r.fixed64())
                    field == 4 && wire == 0 -> r.varint()
                    field == 5 && wire == 0 -> r.varint()
                    field == 6 && wire == 0 -> r.varint().let { (it ushr 1) xor -(it and 1) }
                    field == 7 && wire == 0 -> r.varint() != 0L
                    else -> { r.skip(wire); v }
                }
            }
            return v
        }

        private fun readFeature(bytes: ByteArray, start: Int, end: Int, keys: List<String>, values: List<Any>): Feature? {
            var type = 0
            val tags = ArrayList<Int>()
            val geom = ArrayList<Int>()
            val r = Reader(bytes, start, end)
            while (r.more()) {
                val (field, wire) = r.key()
                when {
                    field == 2 && wire == 2 -> r.packed(tags)
                    field == 2 && wire == 0 -> tags += r.varint().toInt()
                    field == 3 && wire == 0 -> type = r.varint().toInt()
                    field == 4 && wire == 2 -> r.packed(geom)
                    field == 4 && wire == 0 -> geom += r.varint().toInt()
                    else -> r.skip(wire)
                }
            }
            val map = HashMap<String, Any>()
            var i = 0
            while (i + 1 < tags.size) {
                val k = keys.getOrNull(tags[i])
                val v = values.getOrNull(tags[i + 1])
                if (k != null && v != null) map[k] = v
                i += 2
            }
            return Feature(type, map, geom.toIntArray())
        }
    }

    /** A protobuf reader over bytes [pos] until [end]. */
    private class Reader(private val b: ByteArray, var pos: Int, private val end: Int) {
        fun more() = pos < end

        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                check(pos < end) { "Truncated varint" }
                val byte = b[pos++].toInt()
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
                check(shift < 64) { "Varint too long" }
            }
        }

        fun key(): Pair<Int, Int> {
            val k = varint()
            return (k ushr 3).toInt() to (k and 7).toInt()
        }

        fun span(): Pair<Int, Int> {
            val len = varint().toInt()
            check(len >= 0 && pos + len <= end) { "Bad length" }
            val s = pos
            pos += len
            return s to pos
        }

        fun string(): String = span().let { (s, e) -> String(b, s, e - s, Charsets.UTF_8) }

        fun fixed32(): Int {
            check(pos + 4 <= end)
            val v = (b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8) or
                ((b[pos + 2].toInt() and 0xFF) shl 16) or ((b[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }

        fun fixed64(): Long {
            val lo = fixed32().toLong() and 0xFFFFFFFFL
            val hi = fixed32().toLong() and 0xFFFFFFFFL
            return lo or (hi shl 32)
        }

        fun packed(into: MutableList<Int>) {
            val (s, e) = span()
            val inner = Reader(b, s, e)
            while (inner.more()) into += inner.varint().toInt()
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> span()
                5 -> pos += 4
                else -> error("Unknown wire type $wire")
            }
            check(pos <= end) { "Skipped past the end" }
        }
    }
}
