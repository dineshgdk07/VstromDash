package dev.gdk.bumblebee.video

import java.util.zip.Inflater
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Universal Transverse Mercator on WGS84, forward only: enough to find pixels in UTM rasters. */
object Utm {
    fun zone(lng: Double): Int = (floor((lng + 180) / 6).toInt() + 1).coerceIn(1, 60)

    /** EPSG code of the WGS84 UTM zone: 326xx north of the equator, 327xx south. */
    fun epsg(lat: Double, lng: Double): Int = (if (lat >= 0) 32600 else 32700) + zone(lng)

    /** Easting and northing in metres (false northing 10,000 km south of the equator). */
    fun forward(lat: Double, lng: Double, zone: Int = zone(lng)): Pair<Double, Double> {
        val a = 6_378_137.0
        val f = 1 / 298.257223563
        val k0 = 0.9996
        val e2 = f * (2 - f)
        val ep2 = e2 / (1 - e2)
        val lng0 = Math.toRadians((zone - 1) * 6 - 180 + 3.0)
        val phi = Math.toRadians(lat)
        val n = a / sqrt(1 - e2 * sin(phi) * sin(phi))
        val t = tan(phi) * tan(phi)
        val c = ep2 * cos(phi) * cos(phi)
        val aa = cos(phi) * (Math.toRadians(lng) - lng0)
        val m = a * ((1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256) * phi -
            (3 * e2 / 8 + 3 * e2 * e2 / 32 + 45 * e2 * e2 * e2 / 1024) * sin(2 * phi) +
            (15 * e2 * e2 / 256 + 45 * e2 * e2 * e2 / 1024) * sin(4 * phi) -
            (35 * e2 * e2 * e2 / 3072) * sin(6 * phi))
        val x = k0 * n * (aa + (1 - t + c) * aa * aa * aa / 6 + (5 - 18 * t + t * t + 72 * c - 58 * ep2) * aa * aa * aa * aa * aa / 120) + 500_000
        var y = k0 * (m + n * tan(phi) * (aa * aa / 2 + (5 - t + 9 * c + 4 * c * c) * aa * aa * aa * aa / 24 +
            (61 - 58 * t + t * t + 600 * c - 330 * ep2) * aa * aa * aa * aa * aa * aa / 720))
        if (lat < 0) y += 10_000_000
        return x to y
    }
}

/**
 * Just enough of a tiled GeoTIFF reader for cloud-optimised rasters: the image directories
 * (full size and overviews) from the file's first bytes, which tile holds a pixel, and decoding
 * one deflate-compressed float tile. Reading bytes is left to the caller.
 */
object GeoTiff {
    class Image(
        val width: Int,
        val height: Int,
        val tileWidth: Int,
        val tileHeight: Int,
        val bands: Int,
        /** 1 for interleaved samples, 2 for one plane per band. */
        val planar: Int,
        val bitsPerSample: Int,
        /** 1 unsigned int, 2 signed int, 3 float. */
        val sampleFormat: Int,
        val compression: Int,
        val predictor: Int,
        val tileOffsets: LongArray,
        val tileCounts: LongArray,
    ) {
        val tilesAcross get() = (width + tileWidth - 1) / tileWidth
        val tilesDown get() = (height + tileHeight - 1) / tileHeight

        /** Index of the tile holding [col], [row] of [band], or -1 outside the image. */
        fun tileIndex(col: Int, row: Int, band: Int): Int {
            if (col !in 0 until width || row !in 0 until height) return -1
            val t = (row / tileHeight) * tilesAcross + col / tileWidth
            return if (planar == 2) band * tilesAcross * tilesDown + t else t
        }
    }

    /**
     * The images described in the file's first [b] bytes, full size first. Null when the bytes
     * aren't a TIFF this reader handles, or when an image's tables lie past [b]: then [needed]
     * says how many bytes to read instead.
     */
    class Header(val images: List<Image>?, val needed: Int)

    fun header(b: ByteArray): Header {
        if (b.size < 8) return Header(null, 65_536)
        val little = b[0] == 'I'.code.toByte() && b[1] == 'I'.code.toByte()
        val big = b[0] == 'M'.code.toByte() && b[1] == 'M'.code.toByte()
        if (!little && !big) return Header(null, 0)
        fun u16(at: Int): Int = if (little) (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        else ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
        fun u32(at: Int): Long = if (little) {
            (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)
        } else {
            ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)
        }
        if (u16(2) != 42) return Header(null, 0) // BigTIFF isn't needed for these files.
        // Ask for well past what's missing, since later directories usually follow.
        fun more(end: Int) = maxOf(end + 65_536, b.size * 2)
        val images = ArrayList<Image>()
        var next = u32(4)
        var guard = 0
        while (next != 0L && guard++ < 64) {
            val at = next.toInt()
            if (at + 2 > b.size) return Header(null, more(at + 2))
            val n = u16(at)
            if (at + 2 + n * 12 + 4 > b.size) return Header(null, more(at + 2 + n * 12 + 4))
            val tags = HashMap<Int, Triple<Int, Long, Int>>()
            for (i in 0 until n) {
                val e = at + 2 + i * 12
                tags[u16(e)] = Triple(u16(e + 2), u32(e + 4), e + 8)
            }
            fun size(type: Int) = when (type) { 3 -> 2; 4 -> 4; 16 -> 8; else -> 1 }
            /** Values of a tag as longs; null when they lie past what was read. */
            fun values(tag: Int): LongArray? {
                val (type, count, field) = tags[tag] ?: return LongArray(0)
                val sz = size(type)
                val total = count * sz
                val base = if (total <= 4) field else u32(field).toInt()
                if (base + total > b.size) return null
                return LongArray(count.toInt()) { i -> if (sz == 2) u16(base + i * 2).toLong() else u32(base + i * 4) }
            }
            fun one(tag: Int, def: Long): Long = values(tag)?.firstOrNull() ?: def
            val offsets = values(324)
            val counts = values(325)
            if (offsets == null || counts == null) {
                val far = listOf(324, 325).mapNotNull { tags[it] }.maxOf { (type, count, field) -> u32(field) + count * size(type) }
                return Header(null, more(far.toInt()))
            }
            images += Image(
                width = one(256, 0).toInt(),
                height = one(257, 0).toInt(),
                tileWidth = one(322, 0).toInt(),
                tileHeight = one(323, 0).toInt(),
                bands = one(277, 1).toInt(),
                planar = one(284, 1).toInt(),
                bitsPerSample = one(258, 8).toInt(),
                sampleFormat = one(339, 1).toInt(),
                compression = one(259, 1).toInt(),
                predictor = one(317, 1).toInt(),
                tileOffsets = offsets,
                tileCounts = counts,
            )
            next = u32(at + 2 + n * 12)
        }
        return Header(images.filter { it.tileWidth > 0 && it.width > 0 }.sortedByDescending { it.width }, b.size)
    }

    /**
     * One band of a planar, deflate-compressed float32 tile, decoded to [Image.tileWidth] ×
     * [Image.tileHeight] values (row 0 at the top). Handles no predictor and the floating-point
     * predictor; null for anything else or bad data.
     */
    fun floatTile(image: Image, compressed: ByteArray, littleEndian: Boolean = true): FloatArray? {
        if (image.bitsPerSample != 32 || image.sampleFormat != 3 || image.planar != 2) return null
        val w = image.tileWidth
        val h = image.tileHeight
        val raw = when (image.compression) {
            1 -> compressed
            8, 32946 -> inflate(compressed, w * h * 4) ?: return null
            else -> return null
        }
        if (raw.size < w * h * 4) return null
        val out = FloatArray(w * h)
        when (image.predictor) {
            1 -> for (i in 0 until w * h) {
                val o = i * 4
                val bits = if (littleEndian) {
                    (raw[o].toInt() and 0xFF) or ((raw[o + 1].toInt() and 0xFF) shl 8) or ((raw[o + 2].toInt() and 0xFF) shl 16) or ((raw[o + 3].toInt() and 0xFF) shl 24)
                } else {
                    ((raw[o].toInt() and 0xFF) shl 24) or ((raw[o + 1].toInt() and 0xFF) shl 16) or ((raw[o + 2].toInt() and 0xFF) shl 8) or (raw[o + 3].toInt() and 0xFF)
                }
                out[i] = java.lang.Float.intBitsToFloat(bits)
            }
            3 -> {
                // Each row holds the bytes of its samples as four planes, most significant first,
                // differenced byte by byte across the whole row.
                val row = ByteArray(w * 4)
                for (r in 0 until h) {
                    val base = r * w * 4
                    for (i in 1 until w * 4) raw[base + i] = (raw[base + i] + raw[base + i - 1]).toByte()
                    System.arraycopy(raw, base, row, 0, w * 4)
                    for (c in 0 until w) {
                        val bits = ((row[c].toInt() and 0xFF) shl 24) or ((row[w + c].toInt() and 0xFF) shl 16) or
                            ((row[2 * w + c].toInt() and 0xFF) shl 8) or (row[3 * w + c].toInt() and 0xFF)
                        out[r * w + c] = java.lang.Float.intBitsToFloat(bits)
                    }
                }
            }
            else -> return null
        }
        return out
    }

    private fun inflate(b: ByteArray, expected: Int): ByteArray? {
        val inf = Inflater()
        return try {
            inf.setInput(b)
            val out = ByteArray(expected)
            var n = 0
            while (n < expected && !inf.finished()) {
                val r = inf.inflate(out, n, expected - n)
                if (r == 0 && (inf.needsInput() || inf.needsDictionary())) break
                n += r
            }
            if (n == expected) out else null
        } catch (e: Exception) {
            null
        } finally {
            inf.end()
        }
    }
}
