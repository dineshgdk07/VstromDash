package dev.gdk.bumblebee.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class RideDistanceTest {

    private val hour = 3_600_000L

    @Test
    fun `gps only ride uses the gps path`() {
        assertEquals(12.4, RideDistance.km(null, null, 12_400.0), 1e-9)
    }

    @Test
    fun `gps that agrees with the odometer gives the finer figure`() {
        // Odometer reads whole km: 1000 -> 1013 could be anything from 12.0 to 14.0.
        assertEquals(12.6, RideDistance.km(1_000, 1_013, 12_600.0, hour), 1e-9)
    }

    @Test
    fun `odometer wins when gps lost part of the ride`() {
        assertEquals(40.0, RideDistance.km(1_000, 1_040, 31_000.0, hour), 1e-9)
    }

    @Test
    fun `short ride the odometer never ticked keeps its gps distance`() {
        assertEquals(0.8, RideDistance.km(5_000, 5_000, 800.0, hour / 6), 1e-9)
    }

    @Test
    fun `odometer running backwards is a bad read`() {
        assertNull(RideDistance.odoKm(1_050, 1_000))
        assertEquals(9.0, RideDistance.km(1_050, 1_000, 9_000.0, hour), 1e-9)
    }

    @Test
    fun `impossible odometer jump falls back to gps`() {
        // 900 km in 20 minutes is a corrupt reading, not a ride.
        assertNull(RideDistance.odoKm(1_000, 1_900, hour / 3))
        assertEquals(15.0, RideDistance.km(1_000, 1_900, 15_000.0, hour / 3), 1e-9)
    }

    @Test
    fun `fast but real ride keeps its odometer distance`() {
        assertEquals(120.0, RideDistance.odoKm(1_000, 1_120, hour)!!, 1e-9)
    }

    @Test
    fun `nan or negative gps counts as nothing`() {
        assertEquals(0.0, RideDistance.km(null, null, Double.NaN), 0.0)
        assertEquals(0.0, RideDistance.km(null, null, -5.0), 0.0)
    }

    @Test
    fun `every total built from the same rides agrees`() {
        // Mixed bike-linked and GPS-only rides, summed the way each screen sums them.
        val rides = listOf(
            Triple(1_000, 1_013, 12_600.0),
            Triple(null, null, 7_300.0),
            Triple(1_013, 1_013, 650.0),
            Triple(1_013, 1_060, 39_000.0),
        )
        val perRide = rides.map { (s, e, g) -> RideDistance.km(s, e, g, hour) }
        assertEquals(listOf(12.6, 7.3, 0.65, 47.0), perRide)
        assertEquals(67.55, perRide.sum(), 1e-9)
    }

    @Test
    fun `live ride uses the same rule`() {
        val live = RideAggregates(
            startTs = 0L, endTs = hour, odoStartKm = 2_000, odoEndKm = 2_021, gpsDistanceM = 20_700.0,
            movingSec = 3_000, idleSec = 600, maxSpeedKmh = 70, avgMovingSpeedKmh = 25.0,
            fuelBarsStart = 5, fuelBarsEnd = 5, histogram = SpeedHistogram(),
        )
        assertEquals(20.7, live.distanceKm(), 1e-9)
    }
}

class MonthRecordsTest {

    private val zone: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)

    private fun ts(date: String, hour: Int = 9): Long =
        LocalDate.parse(date).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun ride(id: Long, date: String, km: Double, top: Int = 60, hour: Int = 9) =
        RideRecord(id = id, startTs = ts(date, hour), km = km, maxSpeedKmh = top)

    private val rides = listOf(
        ride(1, "2026-11-03", 48.0, top = 96),
        ride(2, "2026-11-20", 31.0, top = 104),
        ride(3, "2026-12-02", 22.0, top = 71),
        ride(4, "2026-12-09", 35.5, top = 88),
        // Half past midnight on 1 December in India is still 30 November in UTC.
        ride(5, "2026-12-01", 60.0, top = 112, hour = 0),
    )

    @Test
    fun `longest is judged within the ride's own month`() {
        assertEquals(48.0, MonthRecords.longestKm(rides, ts("2026-11-20"), zone), 1e-9)
        assertEquals(60.0, MonthRecords.longestKm(rides, ts("2026-12-09"), zone), 1e-9)
    }

    @Test
    fun `month boundary follows the rider's time zone`() {
        assertEquals(60.0, MonthRecords.longestKm(rides, ts("2026-12-15"), zone), 1e-9)
        assertEquals(48.0, MonthRecords.longestKm(rides, ts("2026-11-15"), zone), 1e-9)
    }

    @Test
    fun `top speed is judged within the ride's own month`() {
        assertEquals(104, MonthRecords.topSpeedKmh(rides, ts("2026-11-03"), zone))
        assertEquals(112, MonthRecords.topSpeedKmh(rides, ts("2026-12-02"), zone))
    }

    @Test
    fun `empty month has no record`() {
        assertEquals(0.0, MonthRecords.longestKm(rides, ts("2026-10-10"), zone), 0.0)
    }

    @Test
    fun `a shorter ride is not called the longest this month`() {
        val ride = RideInsightInput(
            startTs = ts("2026-11-20"), endTs = ts("2026-11-20") + 3_600_000L, km = 31.0,
            movingSec = 3_000, idleSec = 300, maxSpeedKmh = 80, avgMovingSpeedKmh = 37.0,
        )
        val month = MonthRecords.longestKm(rides, ride.startTs, zone)
        val lines = RideInsights.debrief(ride, allTimeMaxKmh = 112, monthLongestKm = month)
        assertFalse(lines.any { it.title == "Longest this month" })
    }

    @Test
    fun `the month's longest ride is called the longest this month`() {
        val ride = RideInsightInput(
            startTs = ts("2026-11-03"), endTs = ts("2026-11-03") + 3_600_000L, km = 48.0,
            movingSec = 3_000, idleSec = 300, maxSpeedKmh = 80, avgMovingSpeedKmh = 50.0,
        )
        val month = MonthRecords.longestKm(rides, ride.startTs, zone)
        val lines = RideInsights.debrief(ride, allTimeMaxKmh = 112, monthLongestKm = month)
        assertTrue(lines.any { it.title == "Longest this month" })
    }

    @Test
    fun `month record rides use the same month rule for both records`() {
        assertEquals(1L, MonthRecords.longestRide(rides, ts("2026-11-25"), zone)?.id)
        assertEquals(2L, MonthRecords.fastestRide(rides, ts("2026-11-25"), zone)?.id)
        assertEquals(5L, MonthRecords.longestRide(rides, ts("2026-12-25"), zone)?.id)
        assertEquals(5L, MonthRecords.fastestRide(rides, ts("2026-12-25"), zone)?.id)
        assertEquals(null, MonthRecords.fastestRide(rides, ts("2026-10-10"), zone))
    }

    @Test
    fun `a tie goes to the earlier ride`() {
        val tied = listOf(
            ride(10, "2026-09-20", 40.0, top = 90),
            ride(11, "2026-09-05", 40.0, top = 90),
        )
        assertEquals(11L, MonthRecords.fastestRide(tied, ts("2026-09-01"), zone)?.id)
        assertEquals(11L, MonthRecords.longestRide(tied, ts("2026-09-01"), zone)?.id)
    }

    @Test
    fun `rides with no distance or speed are not records`() {
        val empty = listOf(ride(20, "2026-08-02", 0.0, top = 0))
        assertEquals(null, MonthRecords.longestRide(empty, ts("2026-08-01"), zone))
        assertEquals(null, MonthRecords.fastestRide(empty, ts("2026-08-01"), zone))
    }
}
