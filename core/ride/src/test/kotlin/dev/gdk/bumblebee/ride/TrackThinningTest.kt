package dev.gdk.bumblebee.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackThinningTest {
    private val t0 = 1_766_000_000_000L

    private fun straight(seconds: Int, from: Int = 0, speed: Float = 14f) =
        List(seconds) { i -> val s = from + i; GpsFix(t0 + s * 1000L, 12.74 + s * 0.00012, 77.83, null, 0f, speed, 5f) }

    @Test
    fun `a straight road keeps one fix every five seconds plus the ends`() {
        val track = straight(601)
        val kept = TrackThinning.keep(track)
        assertEquals(0, kept.first())
        assertEquals(600, kept.last())
        assertEquals(121, kept.size)
        kept.zipWithNext().forEach { (a, b) -> assertTrue(track[b].ts - track[a].ts <= 5_000) }
    }

    @Test
    fun `a sharp turn keeps the corner`() {
        // North for 20 s, then east for 20 s: the corner at second 20 must survive.
        val north = List(21) { s -> GpsFix(t0 + s * 1000L, 12.74 + s * 0.00012, 77.83, speedMps = 13f) }
        val corner = north.last()
        val east = List(20) { i -> val s = i + 1; GpsFix(corner.ts + s * 1000L, corner.lat, corner.lng + s * 0.00012, speedMps = 13f) }
        val kept = TrackThinning.keep(north + east)
        assertTrue("corner kept", 20 in kept)
    }

    @Test
    fun `stopping and setting off are kept`() {
        val moving = straight(12)
        val stopped = List(20) { i -> GpsFix(t0 + (12 + i) * 1000L, moving.last().lat, 77.83, speedMps = 0f) }
        val again = straight(12, from = 32)
        val track = moving + stopped + again
        val kept = TrackThinning.keep(track)
        assertTrue("first stopped fix", 12 in kept)
        assertTrue("first moving fix after the stop", 32 in kept)
    }

    @Test
    fun `both sides of a gap are kept`() {
        val before = straight(10)
        val after = straight(10, from = 300)
        val kept = TrackThinning.keep(before + after)
        assertTrue(9 in kept)
        assertTrue(10 in kept)
    }

    @Test
    fun `thinning twice changes nothing more`() {
        val track = straight(601)
        val once = TrackThinning.keep(track).map { track[it] }
        val twice = TrackThinning.keep(once).map { once[it] }
        assertEquals(once, twice)
    }

    @Test
    fun `tiny tracks are left whole`() {
        assertEquals(listOf(0), TrackThinning.keep(straight(1)))
        assertEquals(listOf(0, 1), TrackThinning.keep(straight(2)))
        assertEquals(emptyList<Int>(), TrackThinning.keep(emptyList()))
    }
}
