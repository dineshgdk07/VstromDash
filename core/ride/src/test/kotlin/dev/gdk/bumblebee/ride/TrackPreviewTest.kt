package dev.gdk.bumblebee.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPreviewTest {
    private val t0 = 1_766_000_000_000L

    /** A ride heading north-east, one fix a second. */
    private fun ride(seconds: Int, lat0: Double = 12.74, lng0: Double = 77.83, startTs: Long = t0) =
        List(seconds) { s -> GpsFix(startTs + s * 1000L, lat0 + s * 0.0001, lng0 + s * 0.00005, 880.0, 30f, 12f, 5f) }

    @Test
    fun `a long ride is cut down to at most 300 points, first and last kept`() {
        val track = ride(7_200)
        val preview = TrackPreviews.build(track)
        assertEquals(300, preview.points.size)
        assertEquals(track.first().ts, preview.points.first().ts)
        assertEquals(track.last().ts, preview.points.last().ts)
        assertEquals(7_200, preview.sourcePoints)
    }

    @Test
    fun `cells come from every fix of the full track, not the cut-down one`() {
        val track = ride(7_200)
        val preview = TrackPreviews.build(track)
        assertEquals(RouteClustering.signature(track), preview.cells)
        assertTrue(preview.cells.size > RouteClustering.signature(preview.points).size)
    }

    @Test
    fun `points survive encoding to within a metre and a tenth of a second`() {
        val points = TrackPreviews.build(ride(1_000)).points
        val back = TrackPreviews.decodePoints(TrackPreviews.encodePoints(points))
        assertEquals(points.size, back.size)
        points.zip(back).forEach { (a, b) ->
            assertEquals(a.ts.toDouble(), b.ts.toDouble(), 100.0)
            assertTrue(Geo.haversineMeters(a.lat, a.lng, b.lat, b.lng) < 1.0)
        }
    }

    @Test
    fun `times stay right across a long pause`() {
        val first = ride(60)
        val second = ride(60, startTs = t0 + 5L * 60 * 60 * 1000)
        val back = TrackPreviews.decodePoints(TrackPreviews.encodePoints(first + second))
        assertEquals(second.last().ts.toDouble(), back.last().ts.toDouble(), 100.0)
    }

    @Test
    fun `cells survive encoding`() {
        val cells = TrackPreviews.build(ride(2_000)).cells
        assertEquals(cells, TrackPreviews.decodeCells(TrackPreviews.encodeCells(cells)))
    }

    @Test
    fun `empty and broken blobs read as nothing`() {
        assertEquals(emptyList<GpsFix>(), TrackPreviews.decodePoints(ByteArray(0)))
        assertEquals(emptyList<GpsFix>(), TrackPreviews.decodePoints(TrackPreviews.encodePoints(emptyList())))
        assertEquals(emptyList<GpsFix>(), TrackPreviews.decodePoints(byteArrayOf(9, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8)))
        assertEquals(emptySet<GridCell>(), TrackPreviews.decodeCells(byteArrayOf(5, 0, 0, 0)))
    }

    @Test
    fun `a ride too short to group has no cells`() {
        assertTrue(TrackPreviews.build(ride(2)).cells.isEmpty())
    }

    @Test
    fun `merged rides keep both parts in time order`() {
        val a = TrackPreviews.build(ride(600))
        val b = TrackPreviews.build(ride(600, lat0 = 12.80, startTs = t0 + 3_600_000))
        val merged = TrackPreviews.merge(listOf(b, a))
        assertEquals(a.points.first().ts, merged.points.first().ts)
        assertEquals(b.points.last().ts, merged.points.last().ts)
        assertEquals(a.cells + b.cells, merged.cells)
        assertEquals(1_200, merged.sourcePoints)
        assertTrue(merged.points.size <= TrackPreviews.MAX_POINTS)
    }

    @Test
    fun `route groups from saved cells match groups from full tracks`() {
        val tracks = mapOf(
            1L to ride(900),
            2L to ride(900, startTs = t0 + 86_400_000),
            3L to ride(900, lat0 = 13.2, lng0 = 77.2),
            4L to ride(2),
        )
        val ids = tracks.keys.toList()
        val fromTracks = RouteClustering.cluster(ids, tracks)
        val fromCells = RouteClustering.clusterSignatures(ids, tracks.mapValues { TrackPreviews.build(it.value).cells })
        assertEquals(fromTracks.map { it.rideIds }, fromCells.map { it.rideIds })
        assertEquals(listOf(1L, 2L), fromCells.first().rideIds)
    }
}
