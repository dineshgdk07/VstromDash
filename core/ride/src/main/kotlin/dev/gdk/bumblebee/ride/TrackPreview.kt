package dev.gdk.bumblebee.ride

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * A ride's track cut down for small maps (about [TrackPreviews.MAX_POINTS] fixes with their
 * times), plus every map cell the full track crossed, which is what route groups compare.
 *
 * Map screens read these instead of the full 1 Hz track, so opening them costs the same with
 * five years of rides as with five rides. Ride detail, replay, GPX and ride video still read
 * the full track.
 */
data class TrackPreview(
    val points: List<GpsFix>,
    val cells: Set<GridCell>,
    /** How many fixes the full track had when this was built. */
    val sourcePoints: Int,
)

object TrackPreviews {
    const val MAX_POINTS = 300

    /** Bumped when the way previews are built changes, so old ones get rebuilt. */
    const val VERSION = 1

    fun build(track: List<GpsFix>, maxPoints: Int = MAX_POINTS): TrackPreview = TrackPreview(
        points = TrackPlot.downsample(track, maxPoints).map { GpsFix(it.ts, it.lat, it.lng) },
        cells = if (track.size < RouteClustering.MIN_POINTS) emptySet() else RouteClustering.signature(track),
        sourcePoints = track.size,
    )

    /** One preview for rides merged into one: the parts in time order, cut down again. */
    fun merge(parts: List<TrackPreview>, maxPoints: Int = MAX_POINTS): TrackPreview {
        if (parts.size == 1) return parts.single()
        val points = parts.flatMap { it.points }.sortedBy { it.ts }
        return TrackPreview(
            points = TrackPlot.downsample(points, maxPoints),
            cells = parts.flatMapTo(HashSet()) { it.cells },
            sourcePoints = parts.sumOf { it.sourcePoints },
        )
    }

    /*
     * Points: count, first time (ms), then per point the time since the previous one in tenths
     * of a second and the position in millionths of a degree (about 11 cm). 12 bytes a point.
     */
    fun encodePoints(points: List<GpsFix>): ByteArray {
        val buf = ByteBuffer.allocate(4 + 8 + points.size * 12).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(points.size)
        buf.putLong(points.firstOrNull()?.ts ?: 0L)
        var prev = points.firstOrNull()?.ts ?: 0L
        for (p in points) {
            val tenths = ((p.ts - prev) / 100.0).roundToLong().coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            buf.putInt(tenths)
            prev += tenths * 100L
            buf.putInt((p.lat * 1e6).roundToInt())
            buf.putInt((p.lng * 1e6).roundToInt())
        }
        return buf.array()
    }

    fun decodePoints(bytes: ByteArray): List<GpsFix> {
        if (bytes.size < 12) return emptyList()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val n = buf.int
        if (n < 0 || bytes.size < 12 + n * 12) return emptyList()
        var ts = buf.long
        return List(n) {
            ts += buf.int * 100L
            GpsFix(ts, buf.int / 1e6, buf.int / 1e6)
        }
    }

    /** Cells: count, then each cell's row and column, sorted. 8 bytes a cell. */
    fun encodeCells(cells: Set<GridCell>): ByteArray {
        val sorted = cells.sortedWith(compareBy({ it.row }, { it.col }))
        val buf = ByteBuffer.allocate(4 + sorted.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(sorted.size)
        for (c in sorted) {
            buf.putInt(c.row.toInt())
            buf.putInt(c.col.toInt())
        }
        return buf.array()
    }

    fun decodeCells(bytes: ByteArray): Set<GridCell> {
        if (bytes.size < 4) return emptySet()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val n = buf.int
        if (n < 0 || bytes.size < 4 + n * 8) return emptySet()
        val out = HashSet<GridCell>(n * 2)
        repeat(n) { out += GridCell(buf.int.toLong(), buf.int.toLong()) }
        return out
    }
}
