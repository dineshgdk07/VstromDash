package dev.gdk.bumblebee.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPlotShareTest {

    /** A straight track heading east from [lng0], about 111 m a step at the equator. */
    private fun east(lng0: Double, steps: Int, lat: Double = 0.0) =
        List(steps) { i -> GpsFix(ts = i * 1_000L, lat = lat, lng = lng0 + i * 0.001) }

    @Test
    fun `all tracks share one frame`() {
        val a = east(0.0, 11)
        val b = east(0.02, 11)
        val plotted = TrackPlot.normalizeAll(listOf(a, b))
        assertEquals(2, plotted.size)
        // Track a sits left of track b; neither is stretched to fill the frame on its own.
        assertTrue(plotted[0].maxOf { it.x } < plotted[1].minOf { it.x })
        assertEquals(0f, plotted[0].first().x, 1e-4f)
        assertEquals(1f, plotted[1].last().x, 1e-4f)
    }

    @Test
    fun `short tracks are dropped`() {
        assertEquals(1, TrackPlot.normalizeAll(listOf(east(0.0, 1), east(0.0, 5))).size)
        assertTrue(TrackPlot.normalizeAll(emptyList()).isEmpty())
    }

    @Test
    fun `shared tracks lose their ends`() {
        // About 3.3 km: the 500 m at each end (home, usually) is cut before plotting.
        val ride = east(0.0, 31)
        val trimmed = GpxExport.withoutEnds(ride)
        assertTrue(trimmed.first().lng > 0.004)
        assertTrue(trimmed.last().lng < 0.026)
        val plotted = TrackPlot.forShare(listOf(ride, east(0.0, 5)))
        // The 440 m ride is too short to share any of it.
        assertEquals(1, plotted.size)
        assertEquals(trimmed.size, plotted[0].size)
    }
}
