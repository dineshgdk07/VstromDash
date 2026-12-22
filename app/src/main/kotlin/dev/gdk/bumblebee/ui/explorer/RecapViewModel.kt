package dev.gdk.bumblebee.ui.explorer

import dev.gdk.bumblebee.data.local.distanceKm
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.data.local.RideEntity
import dev.gdk.bumblebee.ride.FuelEconomics
import dev.gdk.bumblebee.ride.FuelFill
import dev.gdk.bumblebee.ride.GpsFix
import dev.gdk.bumblebee.ride.RideInsightInput
import dev.gdk.bumblebee.ride.RouteClustering
import dev.gdk.bumblebee.ride.RouteLeaderboard
import dev.gdk.bumblebee.ride.RouteRide
import dev.gdk.bumblebee.ride.ShareBackground
import dev.gdk.bumblebee.ride.ShareCard
import dev.gdk.bumblebee.ride.ShareCardModel
import dev.gdk.bumblebee.ride.ShareShape
import dev.gdk.bumblebee.ride.ShareSwitches
import dev.gdk.bumblebee.ride.TrackPlot
import dev.gdk.bumblebee.ride.TrackSimplify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

internal const val CHENNAI_DELHI_KM = 2_200.0

/** What a recap covers: a calendar year or one month. */
sealed interface RecapPeriod {
    /** "2026" or "October 2026". */
    val label: String

    /** A stable number for file names: 2026, or 202610. */
    val id: Long

    fun contains(date: LocalDate): Boolean

    data class Year(val year: Int) : RecapPeriod {
        override val label get() = year.toString()
        override val id get() = year.toLong()
        override fun contains(date: LocalDate) = date.year == year
    }

    data class Month(val month: YearMonth) : RecapPeriod {
        override val label get() = month.month.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " ${month.year}"
        override val id get() = month.year * 100L + month.monthValue
        override fun contains(date: LocalDate) = YearMonth.from(date) == month
    }
}

sealed interface RecapPage {
    data class Km(val km: Double, val comparison: String) : RecapPage
    data class Rides(val count: Int, val movingSec: Int) : RecapPage
    data class Longest(val label: String, val km: Double, val movingSec: Int, val track: List<GpsFix>) : RecapPage
    data class TopSpeed(val kmh: Int) : RecapPage
    data class BusiestMonth(val label: String, val km: Double) : RecapPage
    data class Repeat(val runs: Int, val medianKm: Double?, val litresEst: Double?) : RecapPage
    data class Fuel(
        val litres: Double?,
        val litresPartial: Boolean,
        val rupees: Double?,
        val spendPartial: Boolean,
    ) : RecapPage
    data object Share : RecapPage
}

data class RecapUi(
    val period: RecapPeriod,
    val pages: List<RecapPage> = emptyList(),
    val card: ShareCardModel? = null,
    val loaded: Boolean = false,
)

class RecapViewModel(application: Application, private val period: RecapPeriod) : AndroidViewModel(application) {
    private val app = application as DashApp
    private val _ui = MutableStateFlow(RecapUi(period = period))
    val ui: StateFlow<RecapUi> = _ui.asStateFlow()

    init {
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() {
        val zone = ZoneId.systemDefault()
        val built = withContext(Dispatchers.IO) {
            val rides = app.capture.finishedRides().filter { ride ->
                period.contains(Instant.ofEpochMilli(ride.startTs).atZone(zone).toLocalDate()) && ride.km() > 0.0
            }
            val fills = app.capture.fuelFills().filter { fill ->
                period.contains(Instant.ofEpochMilli(fill.ts).atZone(zone).toLocalDate())
            }
            buildRecap(period, rides, fills, zone) { ids -> app.capture.previewsFor(ids) }
        }
        _ui.value = RecapUi(period = period, pages = built.pages, card = built.card, loaded = true)
    }
}

internal data class BuiltRecap(val pages: List<RecapPage>, val card: ShareCardModel?)

internal suspend fun buildRecap(
    period: RecapPeriod,
    rides: List<RideEntity>,
    fills: List<FuelFill>,
    zone: ZoneId,
    previewsFor: suspend (List<Long>) -> Map<Long, dev.gdk.bumblebee.ride.TrackPreview>,
): BuiltRecap {
    if (rides.isEmpty()) return BuiltRecap(emptyList(), null)
    val pages = mutableListOf<RecapPage>()
    val totalKm = rides.sumOf { it.km() }
    pages += RecapPage.Km(totalKm, chennaiDelhiLine(totalKm))
    val moving = rides.sumOf { it.movingSec }
    pages += RecapPage.Rides(rides.size, moving)

    val longest = rides.maxBy { it.km() }
    // Map previews, not full tracks: a year of rides would otherwise read every fix of the year.
    val previews = previewsFor(rides.map { it.id })
    val longestTrack = TrackPlot.downsample(previews[longest.id]?.points.orEmpty(), 80)
    val day = DateTimeFormatter.ofPattern("d MMM").withZone(zone)
    pages += RecapPage.Longest(
        label = day.format(Instant.ofEpochMilli(longest.startTs)),
        km = longest.km(),
        movingSec = longest.movingSec,
        track = longestTrack,
    )

    val top = rides.maxOf { it.maxSpeedKmh }
    if (top > 0) pages += RecapPage.TopSpeed(top)

    val byMonth = rides.groupBy { Instant.ofEpochMilli(it.startTs).atZone(zone).month }
    if (period is RecapPeriod.Year && byMonth.size > 1) {
        val best = byMonth.maxBy { (_, monthRides) -> monthRides.sumOf { it.km() } }
        pages += RecapPage.BusiestMonth(
            label = best.key.getDisplayName(TextStyle.FULL, Locale.getDefault()),
            km = best.value.sumOf { it.km() },
        )
    }

    val clusters = RouteClustering.clusterSignatures(rides.map { it.id }, previews.mapValues { it.value.cells })
    val favourite = RouteLeaderboard.leaderboard(
        clusters,
        rides.map { RouteRide(it.id, it.startTs, it.endTs, it.km(), it.movingSec) },
        FuelEconomics.averageKmPerL(fills),
    ).firstOrNull { !it.isUntracked && it.runCount >= 2 }
    if (favourite != null) {
        pages += RecapPage.Repeat(favourite.runCount, favourite.medianKm, favourite.litresEst)
    }

    val loggedLitres = fills.mapNotNull { it.litres }.filter { it > 0.0 }
    val litres = loggedLitres.takeIf { it.isNotEmpty() }?.sum()
    val priced = fills.mapNotNull { it.rupees }.filter { it > 0.0 }
    val spend = priced.takeIf { it.isNotEmpty() }?.sum()
    if (litres != null || spend != null) {
        pages += RecapPage.Fuel(
            litres = litres,
            litresPartial = litres != null && loggedLitres.size < fills.size,
            rupees = spend,
            spendPartial = spend != null && priced.size < fills.size,
        )
    }

    val hours = moving / 3600.0
    val input = RideInsightInput(
        startTs = rides.minOf { it.startTs },
        endTs = rides.maxOf { it.endTs ?: it.startTs },
        km = totalKm,
        movingSec = moving,
        idleSec = 0,
        maxSpeedKmh = top,
        avgMovingSpeedKmh = if (hours > 0.0) totalKm / hours else 0.0,
    )
    val painted = ShareCard.of(
        ride = input,
        track = longestTrack,
        switches = ShareSwitches(
            shape = ShareShape.STORY,
            background = ShareBackground.OWN,
        ),
        demo = rides.all { it.isDemo },
        zone = zone,
    )
    val card = painted.copy(
        sentence = "${kmText(totalKm)} km across ${rides.size} rides.",
        headline = period.label,
        whenLabel = period.label,
        dateText = period.label.uppercase(Locale.ENGLISH),
        timeOfDay = period.label,
    )
    pages += RecapPage.Share
    return BuiltRecap(pages, card)
}

internal fun chennaiDelhiLine(km: Double): String {
    val times = km / CHENNAI_DELHI_KM
    if (times < 1.0) return "That's ${(times * 100).roundToInt().coerceAtLeast(1)}% of Chennai → Delhi"
    val n = if (times >= 10.0) "%.0f".format(times) else "%.1f".format(times)
    return "That's Chennai → Delhi ×$n"
}

internal fun kmText(km: Double): String = "%,.0f".format(km)

private fun RideEntity.km(): Double = distanceKm()
