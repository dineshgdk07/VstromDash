package dev.gdk.bumblebee.data.local

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Before the fill form had a time picker it saved every fill the rider typed in at exactly
 * 12:00:00 local time. Those fills have no real time of day.
 */
object FuelTime {
    /**
     * True when a fill looks like one the old form saved: typed in by the rider, a refuel,
     * and at exactly noon to the millisecond. The cluster's own refuel events carry the
     * moment the gauge changed, so they never count.
     */
    fun savedByOldForm(source: String, type: String, ts: Long, zone: ZoneId): Boolean =
        source == "RIDER" && type == "REFUEL" &&
            Instant.ofEpochMilli(ts).atZone(zone).toLocalTime() == LocalTime.NOON
}
