package dev.gdk.bumblebee.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs

class BuildingsTest {

    // ---- A tiny protobuf and vector tile writer, so tests don't need real tiles. ----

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
        fun double(field: Int, d: Double) {
            key(field, 1)
            val bits = java.lang.Double.doubleToLongBits(d)
            for (i in 0 until 8) out.write(((bits ushr (8 * i)) and 0xFF).toInt())
        }
        fun done() = out.toByteArray()
    }

    private fun zz(n: Int) = (n shl 1) xor (n shr 31)

    /** Geometry commands for closed rings given as tile-unit points. */
    private fun geometry(vararg rings: List<Pair<Int, Int>>): List<Int> {
        val g = ArrayList<Int>()
        var cx = 0
        var cy = 0
        for (ring in rings) {
            g += (1 or (1 shl 3))
            g += zz(ring[0].first - cx); g += zz(ring[0].second - cy)
            cx = ring[0].first; cy = ring[0].second
            g += (2 or ((ring.size - 1) shl 3))
            for (p in ring.drop(1)) {
                g += zz(p.first - cx); g += zz(p.second - cy)
                cx = p.first; cy = p.second
            }
            g += 7 or (1 shl 3)
        }
        return g
    }

    /** A tile with one "building" layer; each feature is rings plus an optional height. */
    private fun tile(layer: String = "building", features: List<Pair<List<List<Pair<Int, Int>>>, Double?>>, extent: Int = 4096): ByteArray {
        val l = Pb()
        l.uint(15, 2)
        l.string(1, layer)
        l.string(3, "height")
        val heights = features.mapNotNull { it.second }.distinct()
        for (h in heights) l.bytes(4, Pb().apply { double(3, h) }.done())
        for ((rings, h) in features) {
            val f = Pb()
            if (h != null) f.packed(2, listOf(0, heights.indexOf(h)))
            f.uint(3, 3)
            f.packed(4, geometry(*rings.toTypedArray()))
            l.bytes(2, f.done())
        }
        l.uint(5, extent.toLong())
        return Pb().apply { bytes(3, l.done()) }.done()
    }

    /** A clockwise (in tile units, y down) square: an outer ring. */
    private fun square(x: Int, y: Int, s: Int) = listOf(x to y, x + s to y, x + s to y + s, x to y + s)

    // ---- Vector tiles ----

    @Test fun `reads polygons, tags and skips unwanted layers`() {
        val bytes = tile(features = listOf(listOf(square(100, 100, 50)) to 12.0, listOf(square(300, 300, 20)) to null))
        val vt = VectorTile.decode(bytes)
        assertEquals(1, vt.layers.size)
        val layer = vt.layers[0]
        assertEquals("building", layer.name)
        assertEquals(4096, layer.extent)
        assertEquals(2, layer.features.size)
        assertTrue(layer.features.all { it.isPolygon })
        assertEquals(12.0, layer.features[0].tags["height"])
        assertTrue(layer.features[1].tags.isEmpty())
        val ring = layer.features[0].outerRings().single()
        assertArrayEquals(doubleArrayOf(100.0, 100.0, 150.0, 100.0, 150.0, 150.0, 100.0, 150.0), ring, 0.0)
        assertTrue(VectorTile.decode(bytes) { it == "water" }.layers.isEmpty())
    }

    @Test fun `holes are left out of outer rings`() {
        val outer = square(0, 0, 100)
        val hole = listOf(20 to 20, 20 to 80, 80 to 80, 80 to 20) // opposite winding
        val vt = VectorTile.decode(tile(features = listOf(listOf(outer, hole) to null)))
        val f = vt.layers[0].features[0]
        assertEquals(2, f.rings().size)
        assertEquals(1, f.outerRings().size)
    }

    @Test fun `bad bytes give no layers instead of a crash`() {
        assertTrue(VectorTile.decode(byteArrayOf(0x1a, 0x7f, 0x01)).layers.isEmpty())
        assertTrue(VectorTile.decode(ByteArray(0)).layers.isEmpty())
    }

    // ---- PMTiles ----

    @Test fun `tile ids follow the PMTiles Hilbert order`() {
        assertEquals(0L, PmTiles.tileId(0, 0, 0))
        assertEquals(1L, PmTiles.tileId(1, 0, 0))
        assertEquals(2L, PmTiles.tileId(1, 0, 1))
        assertEquals(3L, PmTiles.tileId(1, 1, 1))
        assertEquals(4L, PmTiles.tileId(1, 1, 0))
        assertEquals(5L, PmTiles.tileId(2, 0, 0))
        assertEquals(19_078_479L, PmTiles.tileId(12, 3423, 1763))
        // Every tile of a zoom gets its own id within that zoom's range.
        val ids = (0 until 8).flatMap { x -> (0 until 8).map { y -> PmTiles.tileId(3, x, y) } }.toSet()
        assertEquals(64, ids.size)
        assertTrue(ids.all { it in 21L until 85L })
    }

    private fun directoryBytes(entries: List<PmTiles.Entry>): ByteArray {
        val p = Pb()
        p.varint(entries.size.toLong())
        var last = 0L
        for (e in entries) { p.varint(e.tileId - last); last = e.tileId }
        for (e in entries) p.varint(e.runLength.toLong())
        for (e in entries) p.varint(e.length.toLong())
        for ((i, e) in entries.withIndex()) {
            val prev = entries.getOrNull(i - 1)
            p.varint(if (prev != null && e.offset == prev.offset + prev.length) 0 else e.offset + 1)
        }
        return p.done()
    }

    @Test fun `directories decode and find tiles, runs and leaves`() {
        val entries = listOf(
            PmTiles.Entry(5, 0, 100, 1),
            PmTiles.Entry(6, 100, 50, 3), // ids 6, 7, 8 share bytes
            PmTiles.Entry(20, 400, 70, 1),
            PmTiles.Entry(100, 0, 300, 0), // a leaf directory
        )
        val gz = ByteArrayOutputStream().also { GZIPOutputStream(it).use { z -> z.write(directoryBytes(entries)) } }.toByteArray()
        assertTrue(PmTiles.isGzip(gz))
        val read = PmTiles.directory(PmTiles.decompress(gz, PmTiles.COMPRESSION_GZIP)!!)
        assertEquals(entries.map { listOf(it.tileId, it.offset, it.length.toLong(), it.runLength.toLong()) }, read.map { listOf(it.tileId, it.offset, it.length.toLong(), it.runLength.toLong()) })
        assertEquals(100L, PmTiles.find(read, 7)!!.offset)
        assertEquals(400L, PmTiles.find(read, 20)!!.offset)
        assertNull(PmTiles.find(read, 9))
        assertNull(PmTiles.find(read, 4))
        assertEquals(0, PmTiles.find(read, 250)!!.runLength)
        assertNull(PmTiles.decompress(gz, 3)) // brotli isn't read
    }

    @Test fun `header reads offsets and zooms`() {
        val b = ByteArray(127)
        "PMTiles".toByteArray().copyInto(b)
        b[7] = 3
        fun put(at: Int, v: Long) { for (i in 0 until 8) b[at + i] = ((v ushr (8 * i)) and 0xFF).toByte() }
        put(8, 127); put(16, 2000); put(40, 5000); put(56, 90_000)
        b[97] = 2; b[98] = 2; b[99] = 1; b[100] = 4; b[101] = 14
        val h = PmTiles.header(b)!!
        assertEquals(127L, h.rootOffset)
        assertEquals(2000L, h.rootLength)
        assertEquals(5000L, h.leafOffset)
        assertEquals(90_000L, h.tileDataOffset)
        assertEquals(14, h.maxZoom)
        assertEquals(PmTiles.COMPRESSION_GZIP, h.tileCompression)
        b[7] = 2
        assertNull(PmTiles.header(b))
    }

    // ---- Footprints and the loader ----

    @Test fun `clipping keeps the part inside the box`() {
        val c = Buildings.clip(doubleArrayOf(-10.0, -10.0, 10.0, -10.0, 10.0, 10.0, -10.0, 10.0), 0.0, 0.0, 100.0, 100.0)!!
        assertEquals(4, c.size / 2)
        assertTrue(c.all { it in 0.0..10.0 })
        assertNull(Buildings.clip(doubleArrayOf(200.0, 200.0, 210.0, 200.0, 210.0, 210.0), 0.0, 0.0, 100.0, 100.0))
    }

    @Test fun `heights come from metres, then floors, else a steady estimate`() {
        assertEquals(18.0, Buildings.heightFromTags(mapOf("height" to 18.0))!!, 0.0)
        assertEquals(12.0, Buildings.heightFromTags(mapOf("height" to "12 m"))!!, 0.0)
        assertEquals(4 * Buildings.FLOOR_M + 0.6, Buildings.heightFromTags(mapOf("building:levels" to "4"))!!, 1e-9)
        assertEquals(3 * Buildings.FLOOR_M + 0.6, Buildings.heightFromTags(mapOf("num_floors" to 3L))!!, 1e-9)
        assertNull(Buildings.heightFromTags(mapOf("render_height" to 5L)))
        assertEquals(22.0, Buildings.heightFromTags(mapOf("render_height" to 22L))!!, 0.0)
        assertNull(Buildings.heightFromTags(emptyMap()))
        val s = Buildings.seedAt(1234.4, -567.8)
        assertEquals(s, Buildings.seedAt(1234.9, -567.2))
        assertTrue(s in 0f..1f)
        assertEquals(Buildings.FLOOR_M + 0.6, Buildings.estimate(30.0, 0.9f), 1e-9)
        assertTrue(Buildings.estimate(200.0, s) in 3.0..11.0)
    }

    /** A straight 3 km route north along a meridian near Hosur's latitude, in its own frame. */
    private val frame = LocalFrame(12.74, 77.83)
    private val route = (0..30).map { Vec3(0.0, it * 100.0 - 1500.0, 0.0) }

    /**
     * A source that puts a row of [perTile] 12 m squares in every tile, 40 m east of the route,
     * except tiles listed as failed or empty.
     */
    private fun source(perTile: Int = 30, failAll: Boolean = false, failEvery: Int = 0, height: Double? = 15.0): BuildingSource =
        BuildingSource { tiles ->
            tiles.mapIndexed { i, t ->
                when {
                    failAll -> TileFetch.Failed
                    failEvery > 0 && i % failEvery == 0 -> TileFetch.Failed
                    else -> {
                        val e = 4096
                        // The route's x = 0 in tile units, then 40 m east.
                        val lng = frame.lng(40.0)
                        val tx = ((Terrarium.lngToX(lng, t.z) - t.x) * e).toInt()
                        val m = (e / (40_075_016.0 * kotlin.math.cos(Math.toRadians(12.74)) / (1 shl t.z))) // units per metre
                        val side = (12 * m).toInt()
                        if (tx < 0 || tx + side > e) {
                            TileFetch.Empty
                        } else {
                            val feats = (0 until perTile).map { k -> listOf(square(tx, 100 + k * (side * 3), side)) to height }
                                .filter { (r, _) -> r[0][2].second < e }
                            TileFetch.Data(tile(features = feats), t, BuildingData.OPENFREEMAP)
                        }
                    }
                }
            }
        }

    @Test fun `finds buildings beside the route in local metres`() {
        val r = Buildings.load(route, frame, source())
        val layer = r.layer!!
        assertNull(r.note)
        assertTrue("found ${layer.footprints.size}", layer.footprints.size >= Buildings.MIN_BUILDINGS)
        for (fp in layer.footprints) {
            val (cx, _) = Buildings.centroid(fp.xs, fp.ys)
            assertEquals(46.0, cx, 8.0) // 40 m east plus half the 12 m square
            assertEquals(144.0, fp.area, 40.0)
            assertTrue("counter-clockwise", signedArea(fp.xs, fp.ys) > 0)
            assertEquals(15.0, fp.heightM, 0.0)
            assertTrue(fp.measured)
        }
        assertEquals(setOf(BuildingData.OPENFREEMAP), layer.sources)
        assertTrue(layer.credit.contains("OpenStreetMap"))
    }

    @Test fun `falls back to terrain when offline or when there is too little`() {
        val off = Buildings.load(route, frame, source(failAll = true))
        assertNull(off.layer)
        assertEquals(Buildings.NOTE_OFFLINE, off.note)
        val few = Buildings.load(route, frame, source(perTile = 1))
        assertNull(few.layer)
        assertEquals(Buildings.NOTE_NONE, few.note)
        // A few failed tiles leave gaps but keep the rest.
        val some = Buildings.load(route, frame, source(failEvery = 4))
        assertNotNull(some.layer)
        assertTrue(some.tilesFailed > 0)
    }

    @Test fun `caps the count, keeping the biggest and closest`() {
        val all = Buildings.load(route, frame, source()).layer!!.footprints.size
        val capped = Buildings.load(route, frame, source(), cap = 25).layer!!.footprints.size
        assertTrue(all > 25)
        assertEquals(25, capped)
    }

    @Test fun `unknown heights are estimated and marked so`() {
        val layer = Buildings.load(route, frame, source(height = null)).layer!!
        assertTrue(layer.footprints.none { it.measured })
        assertTrue(layer.footprints.all { it.heightM in 3.0..11.0 })
        assertEquals(1.0, layer.estimatedShare, 0.0)
    }

    @Test fun `tiles follow the route and a parent tile serves its child`() {
        val tiles = Buildings.tilesAlong(route, frame, Buildings.STRIP_M)
        assertTrue(tiles.isNotEmpty() && tiles.all { it.z == Buildings.ZOOM })
        val child = tiles[0]
        val parent = TileId(child.z - 1, child.x / 2, child.y / 2)
        // A square covering the parent's whole child quadrant comes back clipped to the child.
        val e = 4096
        val qx = (child.x % 2) * e / 2
        val qy = (child.y % 2) * e / 2
        val ring = doubleArrayOf(qx - 10.0, qy - 10.0, qx + e / 2 + 10.0, qy - 10.0, qx + e / 2 + 10.0, qy + e / 2 + 10.0, qx - 10.0, qy + e / 2 + 10.0)
        val fp = Buildings.footprint(ring, e, parent, child, frame, emptyMap())!!
        val tileM = 40_075_016.0 * kotlin.math.cos(Math.toRadians(12.74)) / (1 shl child.z)
        assertEquals(tileM * tileM, fp.area, tileM * tileM * 0.05)
        // A tile that isn't the parent's child gives nothing.
        assertNull(Buildings.footprint(ring, e, TileId(child.z - 1, child.x / 2 + 5, child.y / 2), child, frame, emptyMap()))
    }

    // ---- Mesh ----

    private object Slope : Elevation {
        override val frame = LocalFrame(12.74, 77.83)
        override fun heightAt(x: Double, y: Double) = 900.0 + x * 0.1
    }

    @Test fun `mesh has walls and a roof on the ground`() {
        val fp = BuildingFootprint(doubleArrayOf(0.0, 10.0, 10.0, 0.0), doubleArrayOf(0.0, 0.0, 10.0, 10.0), 9.0, true, 0.5f)
        val mesh = BuildingMesh.build(BuildingLayer(listOf(fp), setOf(BuildingData.OVERTURE)), Slope, 2.0)
        assertEquals(4 * 4 + 4, mesh.vertexCount)
        assertEquals(4 * 6 + 2 * 3, mesh.indices.size)
        assertTrue(mesh.indices.all { it in 0 until mesh.vertexCount })
        val zs = (0 until mesh.vertexCount).map { mesh.vertices[it * BuildingMesh.FLOATS + 2].toDouble() }
        // Base under the lowest corner (900 m × 2), roof at least the building's height over the highest.
        assertEquals(900 * 2.0 - BuildingMesh.SINK_M, zs.min(), 1e-3)
        assertTrue(zs.max() >= 901 * 2.0 + 9 * 0.7 - 1e-3)
        // Walls face out: the south wall (first edge, going east) points south.
        assertEquals(0.0, mesh.vertices[3].toDouble(), 1e-6)
        assertEquals(-1.0, mesh.vertices[4].toDouble(), 1e-6)
        // Roof corners carry no horizontal normal and no wall distance.
        val roof = 16 * BuildingMesh.FLOATS
        assertEquals(0f, mesh.vertices[roof + 3])
        assertEquals(-1f, mesh.vertices[roof + 5])
    }

    @Test fun `roofs triangulate L shapes without leaving the outline`() {
        val xs = doubleArrayOf(0.0, 20.0, 20.0, 10.0, 10.0, 0.0)
        val ys = doubleArrayOf(0.0, 0.0, 10.0, 10.0, 20.0, 20.0)
        val t = BuildingMesh.triangulate(xs, ys)
        assertEquals(4 * 3, t.size)
        var area = 0.0
        for (k in t.indices step 3) {
            val a = t[k]; val b = t[k + 1]; val c = t[k + 2]
            val cross = (xs[b] - xs[a]) * (ys[c] - ys[a]) - (ys[b] - ys[a]) * (xs[c] - xs[a])
            assertTrue(cross >= 0)
            area += cross / 2
        }
        assertEquals(300.0, abs(area), 1e-9)
    }

    // ---- Plan ----

    @Test fun `plan keeps terrain and says why when buildings can't be had`() {
        val fixes = (0..1500).map { i -> dev.gdk.bumblebee.ride.GpsFix(1_774_060_000_000L + i * 1000L, 12.70 + i * 0.00006, 77.83, speedMps = 9f, accuracyM = 5f) }
        val input = RideVideoInput(track = fixes, title = "T", startTs = fixes[0].ts, movingSec = 1500)
        val flatTile = { _: Int, _: Int, _: Int -> IntArray(256 * 256) { Terrarium.encode(900.0) } }
        val off = RideVideoPlan.build(input, VideoConfig(buildings = false), flatTile, buildingLoader = Buildings.loader(source()))!!
        assertNull(off.buildings)
        assertNull(off.buildingNote)
        val failed = RideVideoPlan.build(input, VideoConfig(buildings = true), flatTile, buildingLoader = Buildings.loader(source(failAll = true)))!!
        assertNull(failed.buildings)
        assertEquals(Buildings.NOTE_OFFLINE, failed.buildingNote)
        assertTrue(failed.land.base.cols > 2)
        val thrown = RideVideoPlan.build(input, VideoConfig(buildings = true), flatTile, buildingLoader = { _, _, _ -> error("boom") })!!
        assertNull(thrown.buildings)
        assertEquals(Buildings.NOTE_OFFLINE, thrown.buildingNote)
    }
}
