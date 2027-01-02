package dev.gdk.bumblebee.video

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * A 450 km ride through built-up country: the map and building loaders must never hold every
 * tile at once, and what they keep must stay within its caps, however long the ride.
 */
class LongRideTest {
    private class Pb {
        val out = ByteArrayOutputStream()
        fun varint(v: Long) {
            var x = v
            while (true) {
                if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return }
                out.write(((x and 0x7F) or 0x80).toInt())
                x = x ushr 7
            }
        }
        fun key(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())
        fun bytes(field: Int, b: ByteArray) { key(field, 2); varint(b.size.toLong()); out.write(b) }
        fun string(field: Int, s: String) = bytes(field, s.toByteArray())
        fun uint(field: Int, v: Long) { key(field, 0); varint(v) }
        fun packed(field: Int, vs: IntArray) = bytes(field, Pb().apply { vs.forEach { varint(it.toLong() and 0xFFFFFFFFL) } }.out.toByteArray())
        fun done() = out.toByteArray()
    }

    private fun zz(n: Int) = (n shl 1) xor (n shr 31)

    private fun square(x: Int, y: Int, s: Int) = intArrayOf(
        9, zz(x), zz(y), 26, zz(s), 0, 0, zz(s), zz(-s), 0, 15,
    )

    private fun line(x0: Int, y0: Int, x1: Int, y1: Int) = intArrayOf(9, zz(x0), zz(y0), 10, zz(x1 - x0), zz(y1 - y0))

    /** One tile like a town's: a grid of 60 × 60 buildings, a road every few hundred metres, and landuse blocks. */
    private val town: ByteArray = run {
        val t = Pb()
        fun layer(name: String, keys: List<String>, values: List<String>, feats: List<Triple<Int, IntArray, IntArray>>) {
            val l = Pb()
            l.uint(15, 2)
            l.string(1, name)
            keys.forEach { l.string(3, it) }
            values.forEach { v -> l.bytes(4, Pb().apply { string(1, v) }.done()) }
            for ((type, tags, geom) in feats) {
                val f = Pb()
                if (tags.isNotEmpty()) f.packed(2, tags)
                f.uint(3, type.toLong())
                f.packed(4, geom)
                l.bytes(2, f.done())
            }
            l.uint(5, 4096)
            t.bytes(3, l.done())
        }
        layer("building", emptyList(), emptyList(), (0 until 3600).map { k -> Triple(3, IntArray(0), square(30 + (k % 60) * 67, 30 + (k / 60) * 67, 40)) })
        layer("transportation", listOf("class"), listOf("minor", "primary"), (0 until 40).map { k ->
            Triple(2, intArrayOf(0, if (k % 8 == 0) 1 else 0), if (k % 2 == 0) line(0, k * 100, 4096, k * 100) else line(k * 100, 0, k * 100, 4096))
        })
        layer("landuse", listOf("class"), listOf("residential"), (0 until 400).map { k -> Triple(3, intArrayOf(0, 0), square((k % 20) * 200, (k / 20) * 200, 180)) })
        t.done()
    }

    private val frame = LocalFrame(12.0, 77.5)
    private val route = (0..45_000).map { Vec3(0.0, it * 10.0, 0.0) }

    private var biggestBatch = 0
    private var calls = 0
    private val source = BuildingSource { tiles ->
        calls++
        biggestBatch = maxOf(biggestBatch, tiles.size)
        tiles.map { TileFetch.Data(town, it, BuildingData.OPENFREEMAP) }
    }

    @Test fun `buildings for a 450 km ride load in batches and stay within the cap`() {
        val r = Buildings.load(route, frame, source, Buildings.EXPORT_CAP)
        assertTrue(r.layer!!.footprints.size <= Buildings.EXPORT_CAP)
        assertTrue("batch $biggestBatch", biggestBatch <= Buildings.FETCH_BATCH)
        assertTrue(calls > 1)
    }

    @Test fun `the ground for a 450 km ride loads in batches and stays within its caps`() {
        val area = LatLngBounds(frame.lat(-5_000.0), frame.lng(-5_000.0), frame.lat(455_000.0), frame.lng(5_000.0))
        val before = usedMb()
        val map = Ground.load(route, frame, area, source).map!!
        val after = usedMb()
        assertTrue("batch $biggestBatch", biggestBatch <= Buildings.FETCH_BATCH)
        assertTrue(map.roads.sumOf { it.xs.size } <= Ground.MAX_ROAD_POINTS + 10_000)
        assertTrue(map.areas.sumOf { a -> a.rings.sumOf { it.first.size } } <= Ground.MAX_AREA_POINTS + 10_000)
        println("ground map for 450 km: ${map.roads.size} roads, ${map.areas.size} areas, ~${after - before} MB kept")
        val trees = Trees.scatter(map, route)
        assertTrue((trees?.size ?: 0) <= Trees.MAX_TREES)
    }

    private fun usedMb(): Long {
        repeat(3) { System.gc() }
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
    }
}
