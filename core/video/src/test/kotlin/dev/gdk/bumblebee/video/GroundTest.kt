package dev.gdk.bumblebee.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.cos

class GroundTest {

    // ---- A small vector tile writer with string tags and lines. ----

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
        fun packed(field: Int, vs: List<Int>) = bytes(field, Pb().apply { vs.forEach { varint(it.toLong() and 0xFFFFFFFFL) } }.out.toByteArray())
        fun done() = out.toByteArray()
    }

    private fun zz(n: Int) = (n shl 1) xor (n shr 31)

    /** A feature: type 2 line or 3 polygon, its point lists, and string tags. */
    private class F(val type: Int, val parts: List<List<Pair<Int, Int>>>, val tags: Map<String, String>)

    private fun geometry(f: F): List<Int> {
        val g = ArrayList<Int>()
        var cx = 0
        var cy = 0
        for (p in f.parts) {
            g += 1 or (1 shl 3); g += zz(p[0].first - cx); g += zz(p[0].second - cy)
            cx = p[0].first; cy = p[0].second
            g += 2 or ((p.size - 1) shl 3)
            for (q in p.drop(1)) { g += zz(q.first - cx); g += zz(q.second - cy); cx = q.first; cy = q.second }
            if (f.type == 3) g += 7 or (1 shl 3)
        }
        return g
    }

    private fun tile(layers: Map<String, List<F>>): ByteArray {
        val t = Pb()
        for ((name, feats) in layers) {
            val l = Pb()
            l.uint(15, 2)
            l.string(1, name)
            val keys = feats.flatMap { it.tags.keys }.distinct()
            val values = feats.flatMap { it.tags.values }.distinct()
            keys.forEach { l.string(3, it) }
            values.forEach { v -> l.bytes(4, Pb().apply { string(1, v) }.done()) }
            for (f in feats) {
                val p = Pb()
                p.packed(2, f.tags.flatMap { (k, v) -> listOf(keys.indexOf(k), values.indexOf(v)) })
                p.uint(3, f.type.toLong())
                p.packed(4, geometry(f))
                l.bytes(2, p.done())
            }
            l.uint(5, 4096)
            t.bytes(3, l.done())
        }
        return t.done()
    }

    private val frame = LocalFrame(12.74, 77.83)
    private val route = (0..30).map { Vec3(0.0, it * 100.0 - 1500.0, 0.0) }
    private val area = LatLngBounds(frame.lat(-2500.0), frame.lng(-2500.0), frame.lat(2500.0), frame.lng(2500.0))

    /** Each zoom-14 tile gets a primary road and a footpath across it, a park and a lake; zoom-12 tiles a forest. */
    private fun source(failAll: Boolean = false, empty: Boolean = false) = BuildingSource { tiles ->
        tiles.map { t ->
            when {
                failAll -> TileFetch.Failed
                empty -> TileFetch.Empty
                t.z == 14 -> TileFetch.Data(
                    tile(
                        mapOf(
                            "transportation" to listOf(
                                F(2, listOf(listOf(-50 to 2000, 4150 to 2000)), mapOf("class" to "primary")),
                                F(2, listOf(listOf(0 to 1000, 4096 to 1000)), mapOf("class" to "path")),
                                F(2, listOf(listOf(0 to 3000, 4096 to 3000)), mapOf("class" to "minor", "brunnel" to "tunnel")),
                            ),
                            "park" to listOf(F(3, listOf(listOf(100 to 100, 600 to 100, 600 to 600, 100 to 600)), mapOf("class" to "park"))),
                            "water" to listOf(F(3, listOf(listOf(3000 to 3000, 3500 to 3000, 3500 to 3500, 3000 to 3500)), mapOf("class" to "lake"))),
                            "poi" to listOf(
                                F(1, listOf(listOf(2048 to 2100)), mapOf("class" to "place_of_worship", "name" to "ಶಿವ ದೇವಾಲಯ", "name:latin" to "Shiva Temple")),
                                F(1, listOf(listOf(1000 to 2100)), mapOf("class" to "cafe", "name" to "Corner Cafe")),
                                F(1, listOf(listOf(1200 to 2100)), mapOf("class" to "place_of_worship", "name" to "ದೇವಾಲಯ")),
                            ),
                        ),
                    ),
                    t, BuildingData.OPENFREEMAP,
                )
                else -> TileFetch.Data(tile(mapOf("landcover" to listOf(F(3, listOf(listOf(0 to 0, 4096 to 0, 4096 to 4096, 0 to 4096)), mapOf("class" to "wood"))))), t, BuildingData.OPENFREEMAP)
            }
        }
    }

    @Test fun `reads roads and areas, leaving out paths and tunnels`() {
        val r = Ground.load(route, frame, area, source())
        val map = r.map!!
        assertNull(r.note)
        assertTrue(map.roads.isNotEmpty())
        assertTrue(map.roads.all { it.kind == RoadKind.PRIMARY })
        // Clipped to their own tile: a road never runs past its tile, so no tile draws it twice.
        val tileM = 40_075_016.0 * cos(Math.toRadians(12.74)) / (1 shl 14)
        for (road in map.roads) {
            val len = (1 until road.xs.size).sumOf { kotlin.math.hypot(road.xs[it] - road.xs[it - 1], road.ys[it] - road.ys[it - 1]) }
            assertTrue("road $len m", len <= tileM * 1.01)
        }
        assertTrue(map.areas.any { it.kind == AreaKind.GREEN && it.strength == 0.8f })
        assertTrue(map.areas.any { it.kind == AreaKind.WATER })
        assertTrue(map.areas.any { it.kind == AreaKind.GREEN && it.strength == 1f }) // the zoom-12 forest
        assertTrue(map.credit.contains("OpenFreeMap"))
    }

    @Test fun `landmarks keep places of worship with a Latin name, once each`() {
        val map = Ground.load(route, frame, area, source()).map!!
        val names = map.landmarks.map { it.name }
        assertTrue(names.isNotEmpty())
        assertTrue(names.all { it == "Shiva Temple" })
        assertTrue(map.landmarks.all { it.kind == LandmarkKind.WORSHIP })
        // One per tile it sits in, never repeated across tiles.
        assertEquals(map.landmarks.size, map.landmarks.distinctBy { "${it.x.toInt()}:${it.y.toInt()}" }.size)
        assertEquals(LandmarkKind.PEAK, Ground.landmarkOf("mountain_peak", "peak"))
        assertEquals(LandmarkKind.LAKE, Ground.landmarkOf("water_name", "lake"))
        assertNull(Ground.landmarkOf("water_name", "ocean"))
    }

    @Test fun `offline or empty gives a note and no map`() {
        assertEquals(Ground.NOTE_OFFLINE, Ground.load(route, frame, area, source(failAll = true)).note)
        val none = Ground.load(route, frame, area, source(empty = true))
        assertNull(none.map)
        assertEquals(Ground.NOTE_NONE, none.note)
    }

    @Test fun `lines clip to the box in pieces`() {
        val pieces = Ground.clipLine(doubleArrayOf(-10.0, 50.0, 50.0, 50.0, 50.0, 150.0, 50.0, 60.0, 120.0, 60.0), 0.0, 0.0, 100.0, 100.0)
        assertEquals(2, pieces.size)
        assertEquals(0.0, pieces[0][0], 1e-9)
        assertEquals(100.0, pieces[0].last(), 1e-9) // leaves at the top edge
        assertEquals(100.0, pieces[1][1], 1e-9) // comes back in at the top edge
        assertEquals(100.0, pieces[1][pieces[1].size - 2], 1e-9) // leaves at the right edge
    }

    @Test fun `areas paint into their channel and holes stay clear`() {
        val outer = doubleArrayOf(0.0, 100.0, 100.0, 0.0) to doubleArrayOf(0.0, 0.0, 100.0, 100.0)
        val hole = doubleArrayOf(40.0, 40.0, 60.0, 60.0) to doubleArrayOf(40.0, 60.0, 60.0, 40.0)
        val map = GroundMap(emptyList(), listOf(GroundArea(listOf(outer, hole), AreaKind.GREEN, 1f), GroundArea(listOf(outer), AreaKind.URBAN, 0.5f)))
        val px = Ground.raster(map, 0.0, 0.0, 100.0, 100.0, 100)
        fun at(c: Int, r: Int, ch: Int) = px[(r * 100 + c) * 4 + ch].toInt() and 0xFF
        assertEquals(255, at(10, 10, 0))
        assertEquals(0, at(50, 50, 0)) // the hole
        assertEquals(127, at(50, 50, 2))
        assertEquals(0, at(10, 10, 1))
        assertEquals(255, at(10, 10, 3))
    }

    @Test fun `road strips sit just above the ground at their width`() {
        val map = GroundMap(listOf(Road(doubleArrayOf(0.0, 100.0), doubleArrayOf(0.0, 0.0), RoadKind.SECONDARY)), emptyList())
        val land = object : Elevation {
            override val frame = LocalFrame(12.74, 77.83)
            override fun heightAt(x: Double, y: Double) = 900.0 + x * 0.05
        }
        val mesh = RoadMesh.build(map, land, 2.0)
        assertTrue(mesh.vertexCount >= 2 * 8) // cut every 15 m
        assertEquals((mesh.vertexCount / 2 - 1) * 6, mesh.indices.size)
        for (k in 0 until mesh.vertexCount) {
            val o = k * RoadMesh.FLOATS
            val x = mesh.vertices[o].toDouble()
            val y = mesh.vertices[o + 1].toDouble()
            val z = mesh.vertices[o + 2].toDouble()
            assertEquals(RoadKind.SECONDARY.widthM / 2, abs(y), 1e-3)
            assertEquals((900 + x * 0.05) * 2 + RoadMesh.LIFT_M, z, 1e-2)
            assertEquals(RoadKind.SECONDARY.ordinal.toFloat(), mesh.vertices[o + 4])
        }
    }

    // ---- Satellite heights ----

    /** A tiny planar float32 GeoTIFF: [size] square, [tile] square tiles, 3 bands, deflate + float predictor. */
    private fun cog(size: Int, tile: Int, height: (col: Int, row: Int) -> Float): ByteArray {
        val across = (size + tile - 1) / tile
        val blobs = ArrayList<ByteArray>()
        for (band in 0 until 3) for (ty in 0 until across) for (tx in 0 until across) {
            val raw = ByteArray(tile * tile * 4)
            for (r in 0 until tile) {
                val row = ByteArray(tile * 4)
                for (c in 0 until tile) {
                    val v = if (band == 1) height(tx * tile + c, ty * tile + r) else 0f
                    val bits = java.lang.Float.floatToRawIntBits(v)
                    for (b in 0 until 4) row[b * tile + c] = (bits ushr (24 - 8 * b)).toByte()
                }
                for (i in row.size - 1 downTo 1) row[i] = (row[i] - row[i - 1]).toByte()
                row.copyInto(raw, r * tile * 4)
            }
            val d = Deflater()
            d.setInput(raw)
            d.finish()
            val buf = ByteArray(raw.size * 2 + 64)
            val n = d.deflate(buf)
            d.end()
            blobs += buf.copyOf(n)
        }
        val tags = 12
        val ifd = 8
        val arrays = ifd + 2 + tags * 12 + 4
        val offsetsAt = arrays
        val countsAt = offsetsAt + blobs.size * 4
        val bitsAt = countsAt + blobs.size * 4
        val fmtAt = bitsAt + 6
        var dataAt = fmtAt + 6
        val out = java.nio.ByteBuffer.allocate(dataAt + blobs.sumOf { it.size }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        out.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(ifd)
        out.position(ifd)
        out.putShort(tags.toShort())
        fun tag(id: Int, type: Int, count: Int, value: Int) { out.putShort(id.toShort()).putShort(type.toShort()).putInt(count).putInt(value) }
        fun short(id: Int, v: Int) { out.putShort(id.toShort()).putShort(3).putInt(1).putShort(v.toShort()).putShort(0) }
        short(256, size); short(257, size); tag(258, 3, 3, bitsAt); short(259, 8); short(277, 3); short(284, 2)
        short(317, 3); short(322, tile); short(323, tile); tag(324, 4, blobs.size, offsetsAt); tag(325, 4, blobs.size, countsAt); tag(339, 3, 3, fmtAt)
        out.putInt(0)
        out.position(offsetsAt)
        for (b in blobs) { out.putInt(dataAt); dataAt += b.size }
        for (b in blobs) out.putInt(b.size)
        repeat(3) { out.putShort(32) }
        repeat(3) { out.putShort(3) }
        for (b in blobs) out.put(b)
        return out.array()
    }

    @Test fun `float tiles decode through deflate and the float predictor`() {
        val bytes = cog(32, 16) { c, r -> c + r * 0.5f }
        val h = GeoTiff.header(bytes)
        val img = h.images!!.single()
        assertEquals(32, img.width)
        assertEquals(12, img.tileOffsets.size)
        val t = img.tileIndex(20, 5, 1)
        assertEquals(4 + 1, t) // band 1 starts after band 0's four tiles; column 20 is the second tile
        val tileBytes = bytes.copyOfRange(img.tileOffsets[t].toInt(), (img.tileOffsets[t] + img.tileCounts[t]).toInt())
        val f = GeoTiff.floatTile(img, tileBytes)!!
        assertEquals(20 + 5 * 0.5f, f[5 * 16 + 4], 1e-6f)
    }

    @Test fun `buildings take measured heights from the raster under them`() {
        // A raster in UTM zone 43 around the frame's centre, 1 m pixels, 30 m tall inside one square.
        val (e0, n0) = Utm.forward(12.74, 77.83, 43)
        val x0 = e0 - 64.0
        val yTop = n0 + 64.0
        val bytes = cog(128, 32) { c, r -> if (c in 70..90 && r in 40..60) 30f else 0f }
        val raster = HeightRaster("t.tif", x0, yTop, 1.0, 128, 128)
        var reads = 0
        val src = object : HeightSource {
            override fun rasters(epsg: Int) = if (epsg == 32643) listOf(raster) else null
            override fun read(uri: String, offset: Long, length: Int): ByteArray {
                reads++
                return bytes.copyOfRange(offset.toInt(), minOf(bytes.size, (offset + length).toInt()))
            }
        }
        // Local frame metres of the tall square's middle (column 80, row 50 is 16 m east, 14 m north of the centre).
        fun square(cx: Double, cy: Double) = BuildingFootprint(doubleArrayOf(cx - 5, cx + 5, cx + 5, cx - 5), doubleArrayOf(cy - 5, cy - 5, cy + 5, cy + 5), 6.0, false, 0.3f)
        val tall = square(16.5, 13.5)
        val flat = square(-40.0, -40.0)
        val mapped = BuildingFootprint(tall.xs, tall.ys, 12.0, true, 0.3f)
        val layer = Buildings.withHeights(BuildingLayer(listOf(tall, flat, mapped), setOf(BuildingData.OVERTURE)), frame, src)
        assertEquals(30.3, layer.footprints[0].heightM, 0.5)
        assertTrue(layer.footprints[0].satellite)
        assertEquals(6.0, layer.footprints[1].heightM, 0.0) // nothing measured there: the estimate stays
        assertEquals(12.0, layer.footprints[2].heightM, 0.0) // the map's own height wins
        assertTrue(layer.credit.contains("Google Open Buildings"))
        assertTrue(reads > 0)
        // No list for the zone: everything stays as it was.
        val none = Buildings.withHeights(BuildingLayer(listOf(tall), emptySet()), frame, object : HeightSource {
            override fun rasters(epsg: Int): List<HeightRaster>? = null
            override fun read(uri: String, offset: Long, length: Int): ByteArray? = null
        })
        assertEquals(6.0, none.footprints[0].heightM, 0.0)
    }

    @Test fun `utm matches known values`() {
        // On the central meridian the easting is the false easting, and the equator is northing 0.
        val (e0, n0) = Utm.forward(0.0, 75.0, 43)
        assertEquals(500_000.0, e0, 1e-6)
        assertEquals(0.0, n0, 1e-6)
        // A degree of latitude on the central meridian is about 110.6 km, scaled by 0.9996.
        val (_, n1) = Utm.forward(1.0, 75.0, 43)
        assertEquals(110_574.0 * 0.9996, n1, 5.0)
        // East of the meridian the easting grows; south of the equator the false northing applies.
        assertTrue(Utm.forward(12.74, 77.83, 43).first > 800_000)
        assertTrue(Utm.forward(-1.0, 75.0, 43).second in 9_880_000.0..9_900_000.0)
        assertEquals(32643, Utm.epsg(12.74, 77.83))
        assertNotNull(Utm.zone(-179.9))
    }
}
