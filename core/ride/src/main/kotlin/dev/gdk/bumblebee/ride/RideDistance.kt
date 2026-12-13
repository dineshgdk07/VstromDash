package dev.gdk.bumblebee.ride

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs

/**
 * The one rule for how far a ride went. Every screen, widget, record and total goes through
 * [km], so the same ride never shows two distances.
 *
 * The odometer is the authority but reads whole kilometres, so its delta can be up to 1 km off
 * either way. When the GPS path agrees with it to within that, the GPS figure is the same
 * distance measured more finely and is used. When they disagree by more (GPS lost in a tunnel,
 * phone in a pocket), the odometer wins. A delta that runs backwards, or that would mean an
 * average beyond anything the bike can do, is a bad bike read and falls back to GPS.
 */
object RideDistance {
    /** Odometer resolution: deltas of whole-km readings are within this of the truth. */
    const val ODO_RESOLUTION_KM = 1.0

    /** No ride averages this over its whole length; an odometer delta implying it is a bad read. */
    const val MAX_PLAUSIBLE_AVG_KMH = 160.0

    fun km(odoStartKm: Int?, odoEndKm: Int?, gpsDistanceM: Double, elapsedMs: Long? = null): Double {
        val gpsKm = if (gpsDistanceM.isFinite() && gpsDistanceM > 0.0) gpsDistanceM / 1000.0 else 0.0
        val odoKm = odoKm(odoStartKm, odoEndKm, elapsedMs) ?: return gpsKm
        if (gpsKm > 0.0 && abs(odoKm - gpsKm) <= ODO_RESOLUTION_KM) return gpsKm
        return odoKm
    }

    /** The odometer's delta, or null when either end is missing or the delta is not believable. */
    fun odoKm(odoStartKm: Int?, odoEndKm: Int?, elapsedMs: Long? = null): Double? {
        val start = odoStartKm ?: return null
        val end = odoEndKm ?: return null
        val delta = (end - start).toDouble()
        if (delta < 0.0) return null
        if (elapsedMs != null && elapsedMs > 0) {
            val ceiling = MAX_PLAUSIBLE_AVG_KMH * elapsedMs / 3_600_000.0 + ODO_RESOLUTION_KM
            if (delta > ceiling) return null
        }
        return delta
    }
}

/** A live ride's distance so far, by the same rule as a finished one. */
fun RideAggregates.distanceKm(): Double =
    RideDistance.km(odoStartKm, odoEndKm, gpsDistanceM, (endTs - startTs).takeIf { it > 0 })

/**
 * Records within one calendar month. A ride's "longest this month" and "fastest this month" are
 * judged against the rides of the month it was ridden in, not the month you happen to be looking
 * from. Both records use the same month rule, so they can never disagree about which rides count.
 */
object MonthRecords {
    fun monthOf(ts: Long, zone: ZoneId): YearMonth = YearMonth.from(Instant.ofEpochMilli(ts).atZone(zone))

    /** The rides started in the month that holds [ts]. */
    fun inMonthOf(rides: List<RideRecord>, ts: Long, zone: ZoneId): List<RideRecord> {
        val month = monthOf(ts, zone)
        return rides.filter { monthOf(it.startTs, zone) == month }
    }

    /** The longest ride in the month that holds [ts], or 0 when that month has none. */
    fun longestKm(rides: List<RideRecord>, ts: Long, zone: ZoneId): Double =
        inMonthOf(rides, ts, zone).maxOfOrNull { it.km } ?: 0.0

    /** The highest top speed in the month that holds [ts], or 0 when that month has none. */
    fun topSpeedKmh(rides: List<RideRecord>, ts: Long, zone: ZoneId): Int =
        inMonthOf(rides, ts, zone).maxOfOrNull { it.maxSpeedKmh } ?: 0

    /** The month's longest ride, or null when no ride in it has any distance. Earliest wins a tie. */
    fun longestRide(rides: List<RideRecord>, ts: Long, zone: ZoneId): RideRecord? =
        inMonthOf(rides, ts, zone).filter { it.km > 0.0 }
            .sortedBy { it.startTs }
            .maxByOrNull { it.km }

    /** The month's fastest ride by top speed, or null when no ride in it has one. Earliest wins a tie. */
    fun fastestRide(rides: List<RideRecord>, ts: Long, zone: ZoneId): RideRecord? =
        inMonthOf(rides, ts, zone).filter { it.maxSpeedKmh > 0 }
            .sortedBy { it.startTs }
            .maxByOrNull { it.maxSpeedKmh }
}
