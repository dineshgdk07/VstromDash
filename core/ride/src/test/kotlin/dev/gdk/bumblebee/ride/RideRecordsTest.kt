package dev.gdk.bumblebee.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class RideRecordsTest {

    private val zone: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)

    private fun ts(date: String, hour: Int = 9): Long =
        LocalDate.parse(date).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun ride(id: Long, date: String, km: Double, top: Int, hour: Int = 9) =
        RideRecord(id = id, startTs = ts(date, hour), km = km, maxSpeedKmh = top)

    private val rides = listOf(
        ride(1, "2026-11-03", 48.0, top = 96),
        ride(2, "2026-11-20", 31.0, top = 104),
        ride(3, "2026-11-25", 12.0, top = 70),
        ride(4, "2026-12-02", 22.0, top = 71),
        ride(5, "2026-12-09", 35.5, top = 88),
        // Half past midnight on 1 December in India is still 30 November in UTC.
        ride(6, "2026-12-01", 60.0, top = 112, hour = 0),
    )

    private fun standing(id: Long) = RideRecords.standing(rides.first { it.id == id }, rides, zone)

    private fun input(r: RideRecord) = RideInsightInput(
        startTs = r.startTs, endTs = r.startTs + 3_600_000L, km = r.km,
        movingSec = 3_000, idleSec = 300, maxSpeedKmh = r.maxSpeedKmh, avgMovingSpeedKmh = 40.0,
    )

    private fun titles(id: Long): List<String> {
        val r = rides.first { it.id == id }
        return RideInsights.debrief(input(r), allTimeMaxKmh = 112, monthLongestKm = 0.0, standing = standing(id)).map { it.title }
    }

    @Test
    fun `each record goes to exactly one ride per month`() {
        val nov = listOf(1L, 2L, 3L).map { standing(it) }
        assertEquals(1, nov.count { it.longestThisMonth })
        assertEquals(1, nov.count { it.fastestThisMonth })
        assertTrue(standing(1).longestThisMonth)
        assertTrue(standing(2).fastestThisMonth)
        val dec = listOf(4L, 5L, 6L).map { standing(it) }
        assertEquals(1, dec.count { it.longestThisMonth })
        assertEquals(1, dec.count { it.fastestThisMonth })
    }

    @Test
    fun `month ranks follow distance within the ride's own month`() {
        assertEquals(1, standing(1).monthLengthRank)
        assertEquals(2, standing(2).monthLengthRank)
        assertEquals(3, standing(3).monthLengthRank)
        assertEquals(1, standing(6).monthLengthRank)
        assertEquals(2, standing(5).monthLengthRank)
    }

    @Test
    fun `the month boundary follows the rider's time zone`() {
        // Ride 6 started just after midnight on 1 Dec in India: a December record, not November.
        assertEquals(3, standing(6).monthRides)
        assertTrue(standing(6).longestThisMonth)
        assertTrue(standing(1).longestThisMonth)
    }

    @Test
    fun `all-time bests are judged against every ride, past and later`() {
        assertTrue(standing(6).allTimeTop)
        assertTrue(standing(6).longestEver)
        assertFalse(standing(2).allTimeTop)
        assertFalse(standing(1).longestEver)
    }

    @Test
    fun `ride detail lines agree with the standing`() {
        assertTrue("Longest this month" in titles(1))
        assertFalse("Fastest this month" in titles(1))
        assertFalse("Personal best" in titles(1))

        assertTrue("Fastest this month" in titles(2))
        assertFalse("Longest this month" in titles(2))

        // The all-time best says so once, without also repeating it as the month's fastest.
        assertTrue("Personal best" in titles(6))
        assertFalse("Fastest this month" in titles(6))
        assertTrue("Longest this month" in titles(6))

        // A middling ride gets no record line at all.
        assertTrue(titles(5).none { it == "Personal best" || it == "Longest this month" || it == "Fastest this month" })
    }

    @Test
    fun `compared to usual agrees with the ride detail lines`() {
        fun usual(id: Long): List<String> {
            val r = rides.first { it.id == id }
            fun s(x: RideRecord) = RideSummary(x.id, x.startTs, x.km, 3_000, 40.0, 0)
            return RideAnalytics.usual(s(r), rides.map { s(it) }, emptyList(), standing(id))
        }
        assertTrue("Longest ride this month" in usual(1))
        assertTrue("2nd longest this month" in usual(2))
        assertTrue("3rd longest this month" in usual(3))
        assertTrue("Your longest ride ever" in usual(6))
        assertEquals(listOf("3rd longest this month"), usual(4).filter { "longest" in it })
    }

    @Test
    fun `a tie goes to the earlier ride, same as the month cards`() {
        val tied = listOf(ride(10, "2026-09-20", 40.0, top = 90), ride(11, "2026-09-05", 40.0, top = 90))
        val early = RideRecords.standing(tied[1], tied, zone)
        val late = RideRecords.standing(tied[0], tied, zone)
        assertTrue(early.longestThisMonth && early.fastestThisMonth && early.allTimeTop)
        assertFalse(late.longestThisMonth || late.fastestThisMonth || late.allTimeTop)
        assertEquals(2, late.monthLengthRank)
        assertEquals(11L, MonthRecords.longestRide(tied, ts("2026-09-01"), zone)?.id)
        assertEquals(11L, MonthRecords.fastestRide(tied, ts("2026-09-01"), zone)?.id)
    }

    @Test
    fun `a lone ride holds no record`() {
        val only = ride(20, "2026-08-02", 80.0, top = 120)
        assertEquals(RideStanding.NONE, RideRecords.standing(only, listOf(only), zone))
    }

    @Test
    fun `the first ride of a month is not that month's record on its own`() {
        val s = RideRecords.standing(ride(30, "2026-10-02", 70.0, top = 60), rides, zone)
        assertNull(s.monthLengthRank)
        assertFalse(s.fastestThisMonth)
        assertTrue(s.longestEver)
    }

    @Test
    fun `short rides and town speeds are not records`() {
        val pool = listOf(ride(40, "2026-07-01", 3.0, top = 18), ride(41, "2026-07-02", 2.0, top = 15))
        val s = RideRecords.standing(pool[0], pool, zone)
        assertFalse(s.longestThisMonth)
        assertFalse(s.longestEver)
        assertFalse(s.fastestThisMonth)
        assertFalse(s.allTimeTop)
    }

    @Test
    fun `without a standing there is no month-fastest line`() {
        val r = rides.first { it.id == 2L }
        assertFalse(RideInsights.debrief(input(r), allTimeMaxKmh = 112).any { it.title == "Fastest this month" })
    }
}
