package dev.gdk.bumblebee.video

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min

/** One Google Open Buildings 2.5D raster file: where it lies in its UTM zone, top-left first. */
class HeightRaster(val uri: String, val x0: Double, val yTop: Double, val pixelM: Double, val width: Int, val height: Int) {
    fun contains(e: Double, n: Double) = e >= x0 && e < x0 + width * pixelM && n <= yTop && n > yTop - height * pixelM
}

/** Where the height rasters come from; may block, so call it off the main thread. */
interface HeightSource {
    /** The newest year's rasters in UTM zone [epsg], or null when the list can't be had. */
    fun rasters(epsg: Int): List<HeightRaster>?

    /** Bytes [offset] to [offset] + [length] of raster [uri], or null when they can't be had. */
    fun read(uri: String, offset: Long, length: Int): ByteArray?
}

/**
 * Building heights measured from satellite images (Google Open Buildings 2.5D Temporal): a
 * raster of metres above the ground, read around each footprint from the coarse level that has
 * about [TARGET_PIXEL_M] metres a pixel, since the data's own detail is about 4 m. A building
 * takes the upper quarter of the heights under it, because the raster softens its edges.
 */
object OpenBuildings {
    const val BAND_HEIGHT = 1
    const val TARGET_PIXEL_M = 2.0
    const val MIN_HEIGHT_M = 2.5
    const val CREDIT = "Heights: Google Open Buildings 2.5D (CC BY 4.0)"
    private const val NO_DATA = -99f
    private const val KEEP_TILES = 12

    /** Heights in metres for [footprints] in [frame], NaN where the data has none. */
    fun heights(footprints: List<BuildingFootprint>, frame: LocalFrame, source: HeightSource, maxTiles: Int = 160): DoubleArray {
        val out = DoubleArray(footprints.size) { Double.NaN }
        if (footprints.isEmpty()) return out
        val reader = Reader(source, maxTiles)
        // Group by zone so each zone's list is read once.
        val zones = footprints.indices.groupBy { i ->
            val (cx, cy) = Buildings.centroid(footprints[i].xs, footprints[i].ys)
            Utm.epsg(frame.lat(cy), frame.lng(cx))
        }
        for ((epsg, idx) in zones) {
            val rasters = runCatching { source.rasters(epsg) }.getOrNull() ?: continue
            val zone = epsg % 100
            // Visit buildings raster by raster and kilometre by kilometre, so the few tiles kept in
            // memory are the ones the next buildings need, whatever order the buildings came in.
            val order = idx.mapNotNull { i ->
                val (cx, cy) = Buildings.centroid(footprints[i].xs, footprints[i].ys)
                val (ce, cn) = Utm.forward(frame.lat(cy), frame.lng(cx), zone)
                val r = rasters.indexOfFirst { it.contains(ce, cn) }
                if (r < 0) null else Triple(i, r, (floor(cn / 1024).toLong() shl 32) + floor(ce / 1024).toLong())
            }.sortedWith(compareBy({ it.second }, { it.third }))
            for ((i, r, _) in order) {
                val fp = footprints[i]
                val es = DoubleArray(fp.xs.size)
                val ns = DoubleArray(fp.xs.size)
                for (k in fp.xs.indices) {
                    val (e, n) = Utm.forward(frame.lat(fp.ys[k]), frame.lng(fp.xs[k]), zone)
                    es[k] = e
                    ns[k] = n
                }
                out[i] = runCatching { reader.heightUnder(rasters[r], es, ns) }.getOrNull() ?: Double.NaN
                if (reader.exhausted) return out
            }
        }
        return out
    }

    /** Reads and remembers raster headers and tiles; stops after [maxTiles] tile reads or a few failures. */
    private class Reader(private val source: HeightSource, private val maxTiles: Int) {
        private val headers = HashMap<String, Pair<List<GeoTiff.Image>, Boolean>?>()
        private val tiles = object : LinkedHashMap<String, FloatArray?>(64, 0.75f, true) {
            // Each is about 1 MB of floats; a dozen is plenty when buildings come in order.
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray?>?) = size > KEEP_TILES
        }
        private var reads = 0
        private var failures = 0
        val exhausted get() = reads >= maxTiles || failures >= 6

        private fun header(uri: String): Pair<List<GeoTiff.Image>, Boolean>? = headers.getOrPut(uri) {
            var want = 65_536
            repeat(6) {
                val b = source.read(uri, 0, want) ?: return@getOrPut null.also { failures++ }
                val h = GeoTiff.header(b)
                h.images?.let { return@getOrPut it to (b[0] == 'I'.code.toByte()) }
                if (h.needed <= want || h.needed > 4_000_000) return@getOrPut null
                want = h.needed
            }
            null
        }

        fun heightUnder(r: HeightRaster, es: DoubleArray, ns: DoubleArray): Double? {
            val (images, little) = header(r.uri) ?: return null
            val full = images.first()
            // The level nearest the target pixel size.
            val img = images.minBy { abs(ln(r.pixelM * full.width / it.width / TARGET_PIXEL_M)) }
            val px = r.pixelM * full.width / img.width
            fun col(e: Double) = (e - r.x0) / px
            fun row(n: Double) = (r.yTop - n) / px
            val c0 = floor(es.minOf { col(it) }).toInt()
            val c1 = ceil(es.maxOf { col(it) }).toInt()
            val r0 = floor(ns.minOf { row(it) }).toInt()
            val r1 = ceil(ns.maxOf { row(it) }).toInt()
            val values = ArrayList<Float>()
            for (rr in r0..r1) for (cc in c0..c1) {
                val e = r.x0 + (cc + 0.5) * px
                val n = r.yTop - (rr + 0.5) * px
                if (!inside(es, ns, e, n)) continue
                sample(r, img, little, cc, rr)?.let { values += it }
            }
            if (values.isEmpty()) {
                // A footprint smaller than a pixel: take the pixel at its middle.
                sample(r, img, little, floor(col(es.average())).toInt(), floor(row(ns.average())).toInt())?.let { values += it }
            }
            val good = values.filter { it != NO_DATA && !it.isNaN() && it > 0.5f }.sorted()
            if (good.isEmpty()) return null
            val h = good[min(good.lastIndex, (good.size * 0.75).toInt())].toDouble()
            return if (h >= MIN_HEIGHT_M) min(h, 100.0) else null
        }

        private fun sample(r: HeightRaster, img: GeoTiff.Image, little: Boolean, col: Int, row: Int): Float? {
            val t = img.tileIndex(col, row, BAND_HEIGHT)
            if (t < 0 || t >= img.tileOffsets.size) return null
            val key = "${r.uri}#${img.width}#$t"
            val data = if (tiles.containsKey(key)) tiles[key] else {
                if (exhausted) return null
                reads++
                val len = img.tileCounts[t].toInt()
                val decoded = if (len <= 0) null else source.read(r.uri, img.tileOffsets[t], len)?.let { GeoTiff.floatTile(img, it, little) }
                if (decoded == null && len > 0) failures++
                tiles[key] = decoded
                decoded
            } ?: return null
            val x = col % img.tileWidth
            val y = row % img.tileHeight
            return data[y * img.tileWidth + x]
        }

        /** Even-odd point in polygon. */
        private fun inside(xs: DoubleArray, ys: DoubleArray, x: Double, y: Double): Boolean {
            var c = false
            var j = xs.lastIndex
            for (i in xs.indices) {
                if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) c = !c
                j = i
            }
            return c
        }
    }
}
