package dev.gdk.bumblebee.ride

import java.time.ZoneId

/**
 * Where one ride stands among the rider's others. Every record badge in the ride detail
 * ("Personal best", "Longest this month", "Fastest this month", "2nd longest this month",
 * "Your longest ride ever") reads from this one place, so two cards can never disagree.
 */
data class RideStanding(
    /** No other ride has a higher top speed (an earlier ride wins a tie). */
    val allTimeTop: Boolean,
    /** No other ride went further (an earlier ride wins a tie). */
    val longestEver: Boolean,
    /** 1, 2 or 3 by distance within the ride's own month; null outside the top three. */
    val monthLengthRank: Int?,
    /** The highest top speed of the ride's own month. */
    val fastestThisMonth: Boolean,
    /** Rides in the ride's own month, counting the ride itself. */
    val monthRides: Int,
) {
    val longestThisMonth: Boolean get() = monthLengthRank == 1

    companion object {
        val NONE = RideStanding(false, false, null, false, 0)
    }
}

object RideRecords {
    /** Shorter rides hold no distance record: a trip to the shop is not "the longest". */
    const val MIN_RECORD_KM = 5.0

    /** Below this a top speed is town traffic, not a record. */
    const val MIN_RECORD_KMH = 20

    /**
     * [rides] are the rider's comparable rides (finished, not demo, not merged); [ride] may be
     * among them. A record needs at least one other ride to beat, and a month record at least
     * one other ride in that month. Months follow [zone], the same rule as [MonthRecords].
     * Ties go to the earlier ride, the same as [MonthRecords.longestRide] and
     * [MonthRecords.fastestRide], so the Explorer cards and the ride badges name the same ride.
     */
    fun standing(ride: RideRecord, rides: List<RideRecord>, zone: ZoneId): RideStanding {
        val others = rides.filter { it.id != ride.id }
        if (others.isEmpty()) return RideStanding.NONE
        val month = MonthRecords.monthOf(ride.startTs, zone)
        val monthOthers = others.filter { MonthRecords.monthOf(it.startTs, zone) == month }

        val longEnough = ride.km >= MIN_RECORD_KM
        val fastEnough = ride.maxSpeedKmh >= MIN_RECORD_KMH

        val allTimeTop = fastEnough && others.none { fasterThan(it, ride) }
        val longestEver = longEnough && others.none { longerThan(it, ride) }
        val monthRank = if (longEnough && monthOthers.isNotEmpty()) {
            (1 + monthOthers.count { longerThan(it, ride) }).takeIf { it <= 3 }
        } else {
            null
        }
        val fastestThisMonth = fastEnough && monthOthers.isNotEmpty() && monthOthers.none { fasterThan(it, ride) }
        return RideStanding(
            allTimeTop = allTimeTop,
            longestEver = longestEver,
            monthLengthRank = monthRank,
            fastestThisMonth = fastestThisMonth,
            monthRides = monthOthers.size + 1,
        )
    }

    private fun longerThan(a: RideRecord, b: RideRecord): Boolean =
        a.km > b.km || (a.km == b.km && a.startTs < b.startTs)

    private fun fasterThan(a: RideRecord, b: RideRecord): Boolean =
        a.maxSpeedKmh > b.maxSpeedKmh || (a.maxSpeedKmh == b.maxSpeedKmh && a.startTs < b.startTs)
}
