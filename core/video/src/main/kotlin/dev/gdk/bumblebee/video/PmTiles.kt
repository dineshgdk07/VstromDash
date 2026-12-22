package dev.gdk.bumblebee.video

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/**
 * The parts of a PMTiles v3 archive needed to find one tile by HTTP range requests: the header,
 * directories and the Hilbert tile ids. Reading bytes is left to the caller.
 */
object PmTiles {
    const val HEADER_BYTES = 127

    /** How the first range request should read: the header and, almost always, the root directory. */
    const val FIRST_READ = 16_384

    const val COMPRESSION_NONE = 1
    const val COMPRESSION_GZIP = 2

    class Header(
        val rootOffset: Long,
        val rootLength: Long,
        val leafOffset: Long,
        val tileDataOffset: Long,
        val internalCompression: Int,
        val tileCompression: Int,
        val tileType: Int,
        val minZoom: Int,
        val maxZoom: Int,
    )

    /** One directory entry: a run of [runLength] tiles from [tileId], or a leaf directory when 0. */
    class Entry(val tileId: Long, val offset: Long, val length: Int, val runLength: Int)

    /** The header from the archive's first bytes, or null when they aren't PMTiles v3. */
    fun header(b: ByteArray): Header? {
        if (b.size < HEADER_BYTES) return null
        if (String(b, 0, 7, Charsets.US_ASCII) != "PMTiles" || b[7].toInt() != 3) return null
        fun u64(at: Int): Long {
            var v = 0L
            for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
            return v
        }
        return Header(
            rootOffset = u64(8),
            rootLength = u64(16),
            leafOffset = u64(40),
            tileDataOffset = u64(56),
            internalCompression = b[97].toInt() and 0xFF,
            tileCompression = b[98].toInt() and 0xFF,
            tileType = b[99].toInt() and 0xFF,
            minZoom = b[100].toInt() and 0xFF,
            maxZoom = b[101].toInt() and 0xFF,
        )
    }

    /** Undoes [compression]; null for a kind this reader doesn't handle. */
    fun decompress(b: ByteArray, compression: Int): ByteArray? = when (compression) {
        COMPRESSION_NONE, 0 -> b
        COMPRESSION_GZIP -> runCatching { GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() } }.getOrNull()
        else -> null
    }

    /** True when [b] starts like gzip data. */
    fun isGzip(b: ByteArray) = b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()

    /** A decompressed directory's entries, sorted by tile id. */
    fun directory(b: ByteArray): List<Entry> {
        var pos = 0
        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                check(pos < b.size) { "Truncated directory" }
                val byte = b[pos++].toInt()
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
            }
        }
        val n = varint().toInt()
        require(n in 0..10_000_000) { "Bad directory size $n" }
        val ids = LongArray(n)
        var last = 0L
        for (i in 0 until n) {
            last += varint()
            ids[i] = last
        }
        val runs = IntArray(n) { varint().toInt() }
        val lengths = IntArray(n) { varint().toInt() }
        val offsets = LongArray(n)
        for (i in 0 until n) {
            val v = varint()
            offsets[i] = if (v == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else v - 1
        }
        return List(n) { Entry(ids[it], offsets[it], lengths[it], runs[it]) }
    }

    /**
     * The entry for [tileId]: a tile entry whose run covers it, or the leaf directory that may hold
     * it; null when the archive has no such tile.
     */
    fun find(entries: List<Entry>, tileId: Long): Entry? {
        var lo = 0
        var hi = entries.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = entries[mid].tileId.compareTo(tileId)
            when {
                c < 0 -> lo = mid + 1
                c > 0 -> hi = mid - 1
                else -> return entries[mid]
            }
        }
        // lo is the first entry past the tile; the one before may cover it.
        if (hi >= 0) {
            val e = entries[hi]
            if (e.runLength == 0) return e
            if (tileId - e.tileId < e.runLength) return e
        }
        return null
    }

    /** The archive's id for tile [z]/[x]/[y]: all tiles of lower zooms, then a Hilbert curve. */
    fun tileId(z: Int, x: Int, y: Int): Long {
        require(z in 0..26)
        var acc = 0L
        for (i in 0 until z) acc += 1L shl (2 * i)
        var tx = x.toLong()
        var ty = y.toLong()
        var d = 0L
        val n = 1L shl z
        var s = n / 2
        while (s > 0) {
            val rx = if (tx and s > 0) 1L else 0L
            val ry = if (ty and s > 0) 1L else 0L
            d += s * s * ((3 * rx) xor ry)
            if (ry == 0L) {
                if (rx == 1L) {
                    tx = n - 1 - tx
                    ty = n - 1 - ty
                }
                val t = tx
                tx = ty
                ty = t
            }
            s /= 2
        }
        return acc + d
    }
}
