package dev.gdk.bumblebee.data.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class FuelTimeTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(h: Int, m: Int = 0, s: Int = 0) =
        LocalDateTime.of(2026, 10, 12, h, m, s).atZone(ist).toInstant().toEpochMilli()

    @Test fun `a rider fill at exactly noon is an old form fill`() =
        assertTrue(FuelTime.savedByOldForm("RIDER", "REFUEL", at(12), ist))

    @Test fun `any other time is a real time`() {
        assertFalse(FuelTime.savedByOldForm("RIDER", "REFUEL", at(12, 1), ist))
        assertFalse(FuelTime.savedByOldForm("RIDER", "REFUEL", at(12, 0, 30), ist))
        assertFalse(FuelTime.savedByOldForm("RIDER", "REFUEL", at(12) + 1, ist))
        assertFalse(FuelTime.savedByOldForm("RIDER", "REFUEL", at(19, 42), ist))
    }

    @Test fun `cluster refuels and bar drops keep their time`() {
        assertFalse(FuelTime.savedByOldForm("AUTO", "REFUEL", at(12), ist))
        assertFalse(FuelTime.savedByOldForm("RIDER", "BAR_DROP", at(12), ist))
    }

    @Test fun `noon is read in the rider's own zone`() =
        assertFalse(FuelTime.savedByOldForm("RIDER", "REFUEL", at(12), ZoneId.of("UTC")))
}
