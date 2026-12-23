package dev.gdk.bumblebee.video

import dev.gdk.bumblebee.ride.RideRecord
import dev.gdk.bumblebee.ride.RideRecords
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The lines for the closing card that say where this ride stands: a distance record or rank, a
 * top-speed record, and how it compares with the last time on the same road. Built on
 * [RideRecords.standing], so the video never disagrees with the ride's own badges.
 */
object ClosingRecords {
    const val MAX_LINES = 3

    /** Ranks below this aren't worth a line. */
    const val TOP_RANK = 5

    /**
     * [others] are the rider's other comparable rides (finished, not demo, not merged);
     * [routeMates] those of them on the same road as [ride].
     */
    fun lines(ride: RideRecord, others: List<RideRecord>, routeMates: List<RideRecord>, zone: ZoneId): List<String> {
        val rest = others.filter { it.id != ride.id }
        if (rest.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val standing = RideRecords.standing(ride, rest + ride, zone)
        val longEnough = ride.km >= RideRecords.MIN_RECORD_KM
        val rank = 1 + rest.count { it.km > ride.km || (it.km == ride.km && it.startTs < ride.startTs) }
        when {
            standing.longestEver -> out += "Your longest ride ever"
            longEnough && rest.size >= TOP_RANK && rank <= TOP_RANK -> out += "Your ${ordinal(rank)} longest ride"
            standing.monthLengthRank == 1 -> out += "Longest ride this month"
            standing.monthLengthRank == 2 -> out += "2nd longest ride this month"
            standing.monthLengthRank == 3 -> out += "3rd longest ride this month"
        }
        when {
            standing.allTimeTop -> out += "Your highest top speed yet"
            standing.fastestThisMonth -> out += "Highest top speed this month"
        }
        routeLine(ride, routeMates.filter { it.id != ride.id })?.let { out += it }
        return out.take(MAX_LINES)
    }

    /** Against the last earlier ride on this road; a best-of line when it beats them all. */
    fun routeLine(ride: RideRecord, mates: List<RideRecord>): String? {
        if (ride.movingSec <= 0) return null
        val earlier = mates.filter { it.startTs < ride.startTs && it.movingSec > 0 }
        val last = earlier.maxByOrNull { it.startTs } ?: return null
        val runs = earlier.size + 1
        if (runs >= 3 && earlier.all { it.movingSec > ride.movingSec }) return "Your quickest of $runs runs on this road"
        val diffMin = ((last.movingSec - ride.movingSec) / 60.0).roundToInt()
        return when {
            diffMin > 0 -> "$diffMin min quicker than last time on this road"
            diffMin < 0 -> "${-diffMin} min slower than last time on this road"
            else -> "Same time as last time on this road"
        }
    }

    fun ordinal(n: Int): String = n.toString() + when {
        n % 100 in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }
}
