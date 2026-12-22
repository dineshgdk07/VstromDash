package dev.gdk.bumblebee.ui.fuel

import dev.gdk.bumblebee.data.local.FuelEventEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

class FuelLogLinesTest {
    private val zone = ZoneOffset.UTC

    private fun at(day: Int, hour: Int = 9, minute: Int = 0) =
        LocalDateTime.of(2026, 10, day, hour, minute).toInstant(zone).toEpochMilli()

    private fun fill(
        id: Long,
        ts: Long,
        odo: Int,
        litres: Double? = null,
        rupees: Double? = null,
        full: Boolean = true,
        source: String = "RIDER",
        barsBefore: Int = 1,
        barsAfter: Int = 6,
    ) = FuelEventEntity(
        id = id,
        ts = ts,
        rideId = null,
        odometerKm = odo,
        barsBefore = barsBefore,
        barsAfter = barsAfter,
        type = "REFUEL",
        source = source,
        litres = litres,
        cost = rupees,
        isFullTank = full,
    )

    private fun drop(id: Long, ts: Long, odo: Int) = FuelEventEntity(
        id = id, ts = ts, rideId = null, odometerKm = odo, barsBefore = 4, barsAfter = 3, type = "BAR_DROP",
    )

    private fun byId(entries: List<FuelLogEntry>) = entries.associateBy { it.id }

    @Test fun `a fill after a partial top-up reads the whole tank, like Tank history`() {
        val entries = byId(
            lines(
                listOf(
                    fill(1, at(1), 1000, litres = 10.0, rupees = 1_000.0),
                    fill(2, at(4), 1300, litres = 1.0, rupees = 100.0, full = false),
                    fill(3, at(5), 1400, litres = 7.0, rupees = 700.0),
                ),
                zone,
            ),
        )
        // The partial is no tank of its own: 300 km on 1 L would read 300 km/L.
        assertNull(entries.getValue(2).tankKmPerL)
        // 400 km on the 8 L bought since the last full tank, not 100 km on 7 L.
        assertEquals(50.0, entries.getValue(3).tankKmPerL!!, 1e-9)
        assertEquals(2.0, entries.getValue(3).rupeesPerKm!!, 1e-9)
        assertEquals(100, entries.getValue(3).kmSincePrevFill)
        assertTrue(entries.getValue(3).story.contains("50.0 km/L"))
    }

    @Test fun `a gauge that crept up a bar does not split a tank`() {
        val entries = byId(
            lines(
                listOf(
                    fill(1, at(1), 1000, litres = 10.0),
                    fill(2, at(3), 1150, source = "AUTO", barsBefore = 2, barsAfter = 3),
                    fill(3, at(5), 1400, litres = 12.0),
                ),
                zone,
            ),
        )
        // Unknown litres in the middle: the tank cannot be measured, so no number is shown
        // rather than 250 km on 12 L.
        assertNull(entries.getValue(3).tankKmPerL)
    }

    @Test fun `a cluster fill that came back to full still closes a tank`() {
        val entries = byId(
            lines(
                listOf(
                    fill(1, at(1), 1000, source = "AUTO", barsBefore = 1, barsAfter = 6),
                    fill(2, at(5), 1400, litres = 12.0),
                ),
                zone,
            ),
        )
        assertEquals(400.0 / 12.0, entries.getValue(2).tankKmPerL!!, 1e-9)
    }

    @Test fun `history is newest first by time, and same-time events by odometer`() {
        val entries = lines(
            listOf(
                fill(1, at(1), 1000, litres = 10.0),
                drop(2, at(2, 12), 1120),
                fill(3, at(2, 12), 1100, litres = 3.0, full = false),
            ),
            zone,
        )
        assertEquals(listOf(2L, 3L, 1L), entries.map { it.id })
        assertEquals(20, entries.first { it.id == 2L }.kmSincePrevEvent)
    }

    @Test fun `the form's date and time make the fill's moment`() {
        val millis = fillMillis(LocalDate.of(2026, 10, 12), LocalTime.of(19, 42, 31), zone)
        assertEquals(LocalDateTime.of(2026, 10, 12, 19, 42).toInstant(zone).toEpochMilli(), millis)
    }

    @Test fun `an old fill saved at noon shows time not set and keeps its km per litre`() {
        val timed = byId(lines(listOf(fill(1, at(1), 1000, litres = 10.0), fill(2, at(5, 12), 1400, litres = 8.0)), zone))
        val untimed = byId(
            lines(listOf(fill(1, at(1), 1000, litres = 10.0), fill(2, at(5, 12), 1400, litres = 8.0).copy(timeSet = false)), zone),
        )
        assertEquals("5 Oct · time not set", untimed.getValue(2).whenLabel)
        assertEquals(false, untimed.getValue(2).timeSet)
        assertEquals("5 Oct · 12:00 PM", timed.getValue(2).whenLabel)
        assertEquals(timed.getValue(2).tankKmPerL, untimed.getValue(2).tankKmPerL)
        assertEquals(50.0, untimed.getValue(2).tankKmPerL!!, 1e-9)
    }
}
