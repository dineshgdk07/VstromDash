package dev.gdk.bumblebee.video

import dev.gdk.bumblebee.ride.RideRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import kotlin.math.abs

class ExtrasTest {
    private val frame = LocalFrame(12.74, 77.83)
    private val flat = object : Elevation {
        override val frame = this@ExtrasTest.frame
        override fun heightAt(x: Double, y: Double) = 900.0
    }

    /** North 2 km on a straight, a sharp right, then east 600 m. */
    private val path = RoutePath.build(
        (0..200).map { frame.lat(it * 10.0) to frame.lng(0.0) } + (1..60).map { frame.lat(2000.0) to frame.lng(it * 10.0) },
        flat, 1.0,
    )

    @Test fun `the longest straight is found and measured`() {
        val m = Highlights.straight(path)
        assertNotNull(m)
        assertEquals(MomentKind.STRAIGHT, m!!.kind)
        assertTrue(m.value, m.value.startsWith("1.9") || m.value.startsWith("2.0"))
        assertTrue(abs(m.distanceM - 1000) < 150)
    }

    @Test fun `the hardest corner needs speed`() {
        assertNull(Highlights.corner(path) { 10.0 })
        val m = Highlights.corner(path) { 40.0 }
        assertNotNull(m)
        assertTrue(abs(m!!.distanceM - 2000) < 60)
        assertTrue(m.value, m.value.startsWith("40 km/h"))
    }

    @Test fun `a pull-away is timed from a stop to 50 km per hour`() {
        val ts = LongArray(30) { it * 1_000L }
        val speeds = DoubleArray(30) { i -> if (i < 10) 0.0 else ((i - 10) * 9.0).coerceAtMost(80.0) }
        val d = DoubleArray(30) { it * 10.0 }
        val m = Highlights.launch(d, ts, speeds)
        assertNotNull(m)
        // Still at fix 10, 54 km/h at fix 16: 6 s.
        assertEquals("0–50 km/h in 6.0 s", m!!.value)
        // A GPS jump to 50 in one second isn't believable.
        val jump = DoubleArray(30) { i -> if (i < 10) 0.0 else 60.0 }
        assertNull(Highlights.launch(d, ts, jump))
    }

    @Test fun `trees grow in woods near the road, off roads and buildings`() {
        val wood = GroundArea(listOf(doubleArrayOf(-500.0, 500.0, 500.0, -500.0) to doubleArrayOf(0.0, 0.0, 1000.0, 1000.0)), AreaKind.GREEN, 1f)
        val farm = GroundArea(listOf(doubleArrayOf(-500.0, 500.0, 500.0, -500.0) to doubleArrayOf(1000.0, 1000.0, 2000.0, 2000.0)), AreaKind.GREEN, 0.35f)
        val road = Road(doubleArrayOf(0.0, 0.0), doubleArrayOf(-100.0, 2100.0), RoadKind.PRIMARY)
        val home = BuildingFootprint(doubleArrayOf(100.0, 140.0, 140.0, 100.0), doubleArrayOf(100.0, 100.0, 140.0, 140.0), 8.0, false, 0.5f)
        val route = (0..20).map { Vec3(0.0, it * 100.0, 0.0) }
        val trees = Trees.scatter(GroundMap(listOf(road), listOf(wood, farm)), route, BuildingLayer(listOf(home), emptySet()))!!
        assertTrue("${trees.size} trees", trees.size in 6_000..10_000)
        for (i in 0 until trees.size) {
            assertTrue(trees.ys[i] in 0.0..1000.0) // none on farmland
            assertTrue(abs(trees.xs[i]) > RoadKind.PRIMARY.widthM / 2)
            assertTrue(!(trees.xs[i] in 98.0..142.0 && trees.ys[i] in 98.0..142.0))
            assertTrue(trees.heights[i] in 6.0..15.0)
        }
        // The same map always grows the same trees.
        val again = Trees.scatter(GroundMap(listOf(road), listOf(wood, farm)), route, BuildingLayer(listOf(home), emptySet()))!!
        assertTrue(trees.xs.contentEquals(again.xs))
        val mesh = TreeMesh.build(trees, flat, 1.5)
        assertEquals(trees.size * 8 * TreeMesh.FLOATS, mesh.vertices.size)
        assertEquals(1350f, mesh.vertices[2] + 0f, 20f) // crown base above the exaggerated ground
    }

    private fun ride(id: Long, km: Double, top: Int = 60, day: Int = 1, movingMin: Int = 60) =
        RideRecord(id, 1_767_225_600_000L + day * 86_400_000L, null, km, movingMin * 60, top)

    @Test fun `closing records rank the ride and compare the same road`() {
        val zone = ZoneId.of("Asia/Kolkata")
        val others = listOf(ride(1, 120.0, day = 1), ride(2, 90.0, day = 2), ride(3, 80.0, day = 3), ride(4, 30.0, day = 4), ride(5, 20.0, day = 5))
        val me = ride(9, 85.0, top = 70, day = 20, movingMin = 50)
        val mate = ride(3, 80.0, day = 3, movingMin = 62)
        val lines = ClosingRecords.lines(me, others, listOf(mate), zone)
        assertEquals(listOf("Your 3rd longest ride", "Your highest top speed yet", "12 min quicker than last time on this road"), lines)
        assertEquals(listOf("Your longest ride ever"), ClosingRecords.lines(ride(9, 200.0, top = 10, day = 20), others, emptyList(), zone))
        assertTrue(ClosingRecords.lines(me, emptyList(), emptyList(), zone).isEmpty())
        assertEquals("11th", ClosingRecords.ordinal(11))
        assertEquals("22nd", ClosingRecords.ordinal(22))
    }

    @Test fun `the low camera flies closer and lower, and speed widens the view`() {
        val normal = CameraDirector(path, flat, 1.0, VideoShape.VERTICAL.aspect)
        val low = CameraDirector(path, flat, 1.0, VideoShape.VERTICAL.aspect, CameraStyle(low = true))
        val d = 1_000.0
        val a = normal.chase(d)
        val b = low.chase(d)
        val target = path.at(d)
        assertTrue((b.eye - target).length < (a.eye - target).length * 0.6)
        assertTrue(b.eye.z - 900 < (a.eye.z - 900) * 0.6)
        assertTrue(b.eye.z - 900 > 15)
        val fast = CameraDirector(path, flat, 1.0, VideoShape.VERTICAL.aspect, CameraStyle(speedFeel = true)) { 120.0 }
        val slow = CameraDirector(path, flat, 1.0, VideoShape.VERTICAL.aspect, CameraStyle(speedFeel = true)) { 30.0 }
        assertEquals(1.12, fast.speedWiden(d), 1e-9)
        assertEquals(1.0, slow.speedWiden(d), 1e-9)
        assertEquals(1.0, normal.speedWiden(d), 1e-9)
    }

    @Test fun `the busiest built-up stretches become town pauses`() {
        val long = RoutePath.build((0..3000).map { frame.lat(it * 20.0) to frame.lng(0.0) }, flat, 1.0)
        fun block(y0: Double, n: Int) = (0 until n).map { k ->
            val x = 30.0 + (k % 20) * 15
            val y = y0 + (k / 20) * 15
            BuildingFootprint(doubleArrayOf(x, x + 8, x + 8, x), doubleArrayOf(y, y, y + 8, y + 8), 6.0, false, 0.5f)
        }
        val layer = BuildingLayer(block(20_000.0, 900) + block(45_000.0, 400) + block(48_000.0, 300) + block(8_000.0, 100), emptySet())
        val label = PlaceLabel("Hosur", 20_500.0, Vec3(0.0, 20_500.0, 900.0))
        val towns = Towns.find(layer, long, listOf(label))
        assertEquals(2, towns.size)
        assertEquals("Through Hosur", towns[0].title)
        assertTrue(abs(towns[0].distanceM - 20_300) < 1_500)
        assertEquals("Through town", towns[1].title)
        assertTrue(towns.all { it.kind == MomentKind.TOWN })
    }
}
