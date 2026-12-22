package dev.gdk.bumblebee.ui.fuel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.data.local.FuelEventEntity
import dev.gdk.bumblebee.data.local.toFill
import dev.gdk.bumblebee.data.local.toRecord
import dev.gdk.bumblebee.garage.GarageSnapshot
import dev.gdk.bumblebee.ride.FuelEconomics
import dev.gdk.bumblebee.ride.FuelEventSource
import dev.gdk.bumblebee.ride.FuelEventType
import dev.gdk.bumblebee.ride.FuelTankEstimator
import dev.gdk.bumblebee.ride.RefuelPredictor
import dev.gdk.bumblebee.ride.RideRhythm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class FuelLogEntry(
    val id: Long,
    val ts: Long,
    val whenLabel: String,
    val type: String,
    val isFill: Boolean,
    val odometerKm: Int,
    val barsBefore: Int,
    val barsAfter: Int,
    val litres: Double?,
    val rupees: Double?,
    val note: String?,
    val kmSincePrevFill: Int?,
    val tankKmPerL: Double?,
    val rupeesPerLitre: Double?,
    val rupeesPerKm: Double?,
    val riderOwned: Boolean,
    val kmSincePrevEvent: Int?,
    val story: String,
    val isFullTank: Boolean = true,
    val outlierConfirmed: Boolean = false,
    /** km of the full-to-full tank this fill closes; null when it closes none. */
    val tankKm: Double? = null,
    /** Every litre that tank took, partial top-ups included. */
    val tankLitres: Double? = null,
    /** The tank is far off the usual and the rider has not confirmed it. */
    val tankOutlier: Boolean = false,
    /** False for a fill the old form saved at noon: nobody knows its time of day. */
    val timeSet: Boolean = true,
)

data class TankHistoryRow(
    val closingFillId: Long,
    val whenLabel: String,
    val km: Double,
    val litres: Double,
    val kmPerL: Double,
    val rupeesPerKm: Double?,
    val outlier: Boolean,
    val deltaPct: Int?,
)

data class FuelLogUiState(
    val odometerKm: Int? = null,
    val fuelBars: Int? = null,
    val rangeKm: Double? = null,
    val tankKmPerL: Double? = null,
    val rupeesPerKm: Double? = null,
    val costPartial: Boolean = false,
    val kmPerBarAvg: Double? = null,
    val monthSpend: Double? = null,
    val tankLitres: Double? = null,
    val tankRough: Boolean = false,
    val refuelLabel: String? = null,
    val fillBeforeService: Boolean = false,
    val odo: String = "",
    val date: LocalDate = LocalDate.now(),
    /** Time of the fill, to the minute. */
    val time: LocalTime = nowToMinute(),
    /** Editing an old fill with no known time, and the rider has not picked one yet. */
    val timeUnset: Boolean = false,
    val barsAfter: String = "6",
    val litres: String = "",
    val rupees: String = "",
    val note: String = "",
    val fullTank: Boolean = true,
    val tankSummary: String = "",
    val clusterSummary: String = "",
    val tanks: List<TankHistoryRow> = emptyList(),
    val tankTrend: List<Double> = emptyList(),
    val status: String = "",
    val editingId: Long? = null,
    val entries: List<FuelLogEntry> = emptyList(),
    /** The month the calendar and history show. */
    val month: YearMonth = YearMonth.now(),
    /** A day picked on the calendar, "2026-10-12". Null shows the whole month. */
    val selectedDate: String? = null,
    val shown: List<FuelLogEntry> = emptyList(),
    val marks: Map<String, DayMarks> = emptyMap(),
    val insights: FuelMonthInsights = FuelMonthInsights(),
    val formOpen: Boolean = false,
    val formError: String? = null,
    val stations: List<StationStats> = emptyList(),
    val prices: List<PricePoint> = emptyList(),
    /** Fills in a row logged with litres and price. */
    val streak: Int = 0,
    /** The newest fill when it lacks litres or price. */
    val incomplete: FuelLogEntry? = null,
    val budget: Double? = null,
    val budgetView: BudgetView? = null,
)

class FuelLogViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DashApp
    private val fuelPrefs = FuelPrefs(application)
    private val _ui = MutableStateFlow(
        FuelLogUiState(
            budget = fuelPrefs.monthlyBudget,
            odometerKm = app.latestTelemetry.value?.odometerKm,
            fuelBars = app.latestTelemetry.value?.fuelBars,
            odo = app.latestTelemetry.value?.odometerKm?.toString() ?: "",
            barsAfter = app.latestTelemetry.value?.fuelBars?.toString() ?: "6",
        ),
    )
    val ui: StateFlow<FuelLogUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            app.latestTelemetry.collect { t ->
                if (t != null) {
                    _ui.update {
                        it.copy(
                            odometerKm = t.odometerKm,
                            fuelBars = t.fuelBars,
                            odo = it.odo.ifBlank { t.odometerKm.toString() },
                            barsAfter = if (it.barsAfter.isBlank()) (t.fuelBars?.toString() ?: "6") else it.barsAfter,
                        )
                    }
                }
            }
        }
        viewModelScope.launch { reload() }
    }

    fun setOdo(value: String) { _ui.update { it.copy(odo = value) } }
    fun setDate(value: LocalDate) { _ui.update { it.copy(date = value, formError = null) } }
    fun setTime(value: LocalTime) { _ui.update { it.copy(time = value.truncatedTo(ChronoUnit.MINUTES), timeUnset = false, formError = null) } }
    fun setBarsAfter(value: String) { _ui.update { it.copy(barsAfter = value) } }
    fun setLitres(value: String) { _ui.update { it.copy(litres = value) } }
    fun setRupees(value: String) { _ui.update { it.copy(rupees = value) } }
    fun setNote(value: String) { _ui.update { it.copy(note = value) } }
    fun setFullTank(value: Boolean) { _ui.update { it.copy(fullTank = value) } }

    fun setBudget(rupees: Double?) {
        fuelPrefs.monthlyBudget = rupees
        _ui.update { withMonth(it.copy(budget = fuelPrefs.monthlyBudget)) }
    }

    fun showMonth(month: YearMonth) {
        _ui.update { withMonth(it.copy(month = month, selectedDate = null)) }
    }

    /** Picks a day on the calendar; picking it again shows the whole month. */
    fun selectDate(date: String) {
        _ui.update { withMonth(it.copy(selectedDate = if (it.selectedDate == date) null else date)) }
    }

    fun openForm() {
        _ui.update {
            it.copy(
                formOpen = true,
                formError = null,
                editingId = null,
                odo = it.odometerKm?.toString() ?: "",
                date = LocalDate.now(),
                time = nowToMinute(),
                timeUnset = false,
                barsAfter = it.fuelBars?.toString() ?: "6",
                litres = "",
                rupees = "",
                note = "",
                fullTank = true,
            )
        }
    }

    fun closeForm() {
        _ui.update { it.copy(formOpen = false, formError = null, editingId = null, litres = "", rupees = "", note = "") }
    }

    fun beginEdit(entry: FuelLogEntry) {
        val at = Instant.ofEpochMilli(entry.ts).atZone(ZoneId.systemDefault())
        _ui.update {
            it.copy(
                formOpen = true,
                formError = null,
                editingId = entry.id,
                odo = entry.odometerKm.toString(),
                date = at.toLocalDate(),
                time = at.toLocalTime().truncatedTo(ChronoUnit.MINUTES),
                timeUnset = !entry.timeSet,
                barsAfter = entry.barsAfter.toString(),
                litres = entry.litres?.toString() ?: "",
                rupees = entry.rupees?.toString() ?: "",
                note = entry.note ?: "",
                fullTank = entry.isFullTank,
                status = if (entry.riderOwned) "Editing your fill." else "Editing a cluster fill. Add litres, rupees, or a comment, or fix the odo.",
            )
        }
    }

    fun cancelEdit() = closeForm()

    fun saveFill() {
        val odo = _ui.value.odo.toIntOrNull() ?: _ui.value.odometerKm
        val bars = _ui.value.barsAfter.toIntOrNull()?.coerceIn(1, 6)
        if (odo == null || bars == null) {
            _ui.update { it.copy(formError = "Need odometer km and bars after fill (1–6).") }
            return
        }
        val litres = _ui.value.litres.toDoubleOrNull()
        val rupees = _ui.value.rupees.toDoubleOrNull()
        val note = _ui.value.note
        val ts = fillMillis(_ui.value.date, _ui.value.time, ZoneId.systemDefault())
        if (ts > System.currentTimeMillis() + FUTURE_SLACK_MS) {
            _ui.update { it.copy(formError = "That date and time is still to come. Pick when you filled.") }
            return
        }
        val editingId = _ui.value.editingId
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val full = _ui.value.fullTank
                if (editingId != null) {
                    app.capture.updateFuel(
                        editingId, odo, bars, litres, rupees, note, ts,
                        isFullTank = full,
                        timeSet = !_ui.value.timeUnset,
                    )
                } else {
                    app.capture.logRefuel(odo, bars, litres, rupees, note, ts, isFullTank = full)
                }
            }
            // Show the month the fill landed in, so it is on screen.
            val landed = YearMonth.from(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))
            _ui.update {
                it.copy(
                    formOpen = false,
                    formError = null,
                    month = landed,
                    selectedDate = null,
                    editingId = null,
                    litres = "",
                    rupees = "",
                    note = "",
                    status = if (editingId != null) "Updated fill at $odo km." else "Logged fill at $odo km" + if (note.isNotBlank()) " — ${note.trim()}" else ".",
                )
            }
            val prev = GarageSnapshot.read(app)
            val range = runCatching { app.capture.bikeEconomics(bars).rangeKm?.toInt() }.getOrNull() ?: prev.rangeKm
            GarageSnapshot.write(
                app,
                fuelBars = bars,
                rangeKm = range,
                serviceDueKm = app.prefs.remainingServiceKm(odo) ?: prev.serviceDueKm,
                alert = if (_ui.value.fullTank) "Full tank logged" else "Partial fill logged",
                todayKm = prev.todayKm,
                open = GarageSnapshot.OPEN_FUEL,
            )
            reload()
        }
    }

    fun confirmOutlier(closingFillId: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val ev = app.capture.allFuel().firstOrNull { it.id == closingFillId } ?: return@withContext
                app.capture.updateFuel(
                    ev.id, ev.odometerKm, ev.barsAfter, ev.litres, ev.cost, ev.note, ev.ts,
                    isFullTank = ev.isFullTank,
                    outlierConfirmed = true,
                    timeSet = ev.timeSet,
                )
            }
            reload()
        }
    }

    fun deleteEntry(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.capture.deleteFuel(id) }
            _ui.update {
                it.copy(
                    editingId = if (it.editingId == id) null else it.editingId,
                    status = "Deleted.",
                )
            }
            reload()
        }
    }

    private suspend fun reload() {
        // The top row falls back to the same tank figures the month card and tank list use, so
        // it doesn't read "—" while the month below shows a km/L.
        var topRangeKm: Double? = null
        var topKmPerL: Double? = null
        val packed = withContext(Dispatchers.IO) {
            val events = app.capture.allFuel()
            val eco = app.capture.bikeEconomics(_ui.value.fuelBars)
            val fills = app.capture.fuelFills()
            val tank = FuelTankEstimator.estimate(
                fills = fills,
                currentOdometerKm = _ui.value.odometerKm,
                avgKmPerL = eco.tankKmPerL,
                bikeLiveKmPerL = null,
                bikeFuelBars = _ui.value.fuelBars,
                capacityL = app.prefs.tankCapacityL.toDouble(),
            )
            val pace = RideRhythm.paceKmPerDay(app.capture.finishedRides().map { it.toRecord() })
            val due = app.prefs.remainingServiceKm(_ui.value.odometerKm)
            val range = tank?.rangeKm ?: eco.rangeKm
            val refuel = RefuelPredictor.predict(range, pace.takeIf { it > 0 }, due)
            val spans = FuelEconomics.tankSpans(fills)
            val bike = app.latestTelemetry.value?.fuelEconKml
            val cluster = FuelEconomics.clusterAccuracy(bike, spans)?.summary.orEmpty()
            val avg = spans.filter { !it.outlier }.map { it.kmPerL }.takeIf { it.isNotEmpty() }?.average()
            topRangeKm = range
            topKmPerL = eco.tankKmPerL ?: avg
            val fmtDay = DateTimeFormatter.ofPattern("d MMM").withZone(ZoneId.systemDefault())
            val tanks = spans.asReversed().map { span ->
                val close = fills.firstOrNull { it.id == span.closingFillId }
                val delta = avg?.let { a -> if (a > 0) kotlin.math.round((span.kmPerL - a) / a * 100).toInt() else null }
                TankHistoryRow(
                    closingFillId = span.closingFillId,
                    whenLabel = close?.let { fmtDay.format(Instant.ofEpochMilli(it.ts)) } ?: "",
                    km = span.km,
                    litres = span.litres,
                    kmPerL = span.kmPerL,
                    rupeesPerKm = span.rupeesPerKm,
                    outlier = span.outlier,
                    deltaPct = delta,
                )
            }
            val summary = buildString {
                val odd = spans.count { it.outlier }
                if (odd > 0) append(if (odd == 1) "Check this fill? " else "Check $odd fills? ")
                spans.lastOrNull { !it.outlier }?.let {
                    append("Last full tank ${String.format(java.util.Locale.ROOT, "%.1f", it.kmPerL)} km/L. ")
                }
                val ordered = FuelEconomics.chronological(fills)
                val tankRange = (eco.tankKmPerL ?: 0.0) * app.prefs.tankCapacityL
                for (i in 1 until ordered.size) {
                    if (FuelEconomics.missedFill(ordered[i - 1].odometerKm, ordered[i].odometerKm, tankRange)) {
                        append("Looks like a fill is missing between these dates.")
                        break
                    }
                }
            }
            Triple(events, eco, monthSpend(events)) to (tank to refuel) to Triple(summary, cluster, tanks)
        }
        val (pair, extra) = packed
        val (triple, tankPair) = pair
        val entries = lines(triple.first)
        val zone = ZoneId.systemDefault()
        _ui.update {
            withMonth(it.copy(
                rangeKm = topRangeKm ?: triple.second.rangeKm,
                tankKmPerL = topKmPerL ?: triple.second.tankKmPerL,
                rupeesPerKm = triple.second.cost?.rollingRupeesPerKm,
                costPartial = triple.second.cost?.isPartial == true,
                kmPerBarAvg = triple.second.kmPerBarAvg,
                monthSpend = triple.third,
                tankLitres = tankPair.first?.litresLeft,
                tankRough = tankPair.first?.isRough == true,
                refuelLabel = tankPair.second.label().takeIf { tankPair.second.bucket != dev.gdk.bumblebee.ride.RefuelBucket.UNKNOWN },
                fillBeforeService = tankPair.second.fillBeforeService,
                entries = entries,
                tankSummary = extra.first,
                clusterSummary = extra.second,
                tanks = extra.third,
                tankTrend = extra.third.filter { !it.outlier }.map { it.kmPerL }.asReversed().takeLast(12),
                stations = FuelTrends.stations(entries, zone),
                prices = FuelTrends.prices(entries, zone),
                streak = FuelTrends.streak(entries),
                incomplete = FuelTrends.incomplete(entries),
            ))
        }
    }

    /** Recomputes what the month shows from the full log. */
    private fun withMonth(state: FuelLogUiState): FuelLogUiState {
        val zone = ZoneId.systemDefault()
        val insights = FuelMonth.insights(state.entries, state.month, zone)
        return state.copy(
            shown = FuelMonth.shown(state.entries, state.month, state.selectedDate, zone),
            marks = FuelMonth.marks(state.entries, state.month, zone),
            insights = insights,
            budgetView = FuelTrends.budget(insights.spend, state.budget, state.month, LocalDate.now(zone)),
        )
    }

    private fun monthSpend(events: List<FuelEventEntity>): Double? {
        val month = YearMonth.now()
        val zone = ZoneId.systemDefault()
        val sum = events
            .filter { it.type == FuelEventType.REFUEL.name }
            .mapNotNull { ev ->
                val cost = ev.cost
                if (cost != null && cost > 0 &&
                    YearMonth.from(Instant.ofEpochMilli(ev.ts).atZone(zone).toLocalDate()) == month
                ) cost else null
            }
            .sum()
        return sum.takeIf { it > 0 }
    }
}

/** Lets a fill logged a minute or two ahead of the phone clock through. */
private const val FUTURE_SLACK_MS = 5L * 60 * 1000

internal fun nowToMinute(): LocalTime = LocalTime.now().truncatedTo(ChronoUnit.MINUTES)

/** When the fill happened, from the form's date and time. */
internal fun fillMillis(date: LocalDate, time: LocalTime, zone: ZoneId): Long =
    LocalDateTime.of(date, time.truncatedTo(ChronoUnit.MINUTES)).atZone(zone).toInstant().toEpochMilli()

/** Oldest first; same-moment events fall back to odometer order so km between them stay positive. */
private val eventOrder = compareBy<FuelEventEntity>({ it.ts }, { it.odometerKm }, { it.id })

internal fun lines(events: List<FuelEventEntity>, zone: ZoneId = ZoneId.systemDefault()): List<FuelLogEntry> {
    val fmt = DateTimeFormatter.ofPattern("d MMM · h:mm a")
    val chrono = events.sortedWith(eventOrder)
    val prevEventById = HashMap<Long, FuelEventEntity>()
    for (i in 1 until chrono.size) prevEventById[chrono[i].id] = chrono[i - 1]
    val fills = chrono.filter { it.type == FuelEventType.REFUEL.name }
    val prevFillById = HashMap<Long, FuelEventEntity>()
    for (i in 1 until fills.size) prevFillById[fills[i].id] = fills[i - 1]
    // km/L and ₹/km come from full-to-full tanks, the same numbers as Tank history,
    // so a partial top-up or a fill with no litres never reads as a whole tank.
    val tanks = FuelEconomics.tankSpans(fills.map { it.toFill() }).associateBy { it.closingFillId }
    return chrono.asReversed().map { ev ->
        val prevFill = prevFillById[ev.id]
        val kmFill = prevFill?.let { ev.odometerKm - it.odometerKm }?.takeIf { it > 0 }
        val kmEvent = prevEventById[ev.id]?.let { ev.odometerKm - it.odometerKm }?.takeIf { it > 0 }
        val litres = ev.litres?.takeIf { it > 0 }
        val rupees = ev.cost?.takeIf { it > 0 }
        val isFill = ev.type == FuelEventType.REFUEL.name
        val tank = if (isFill) tanks[ev.id] else null
        val rider = ev.source == FuelEventSource.RIDER.name
        FuelLogEntry(
            id = ev.id,
            ts = ev.ts,
            whenLabel = whenLabel(ev, fmt, zone),
            type = ev.type,
            isFill = isFill,
            odometerKm = ev.odometerKm,
            barsBefore = ev.barsBefore,
            barsAfter = ev.barsAfter,
            litres = ev.litres,
            rupees = ev.cost,
            note = ev.note,
            kmSincePrevFill = kmFill,
            tankKmPerL = tank?.kmPerL,
            rupeesPerLitre = if (rupees != null && litres != null) rupees / litres else null,
            rupeesPerKm = tank?.rupeesPerKm,
            riderOwned = rider,
            kmSincePrevEvent = kmEvent,
            story = storyFor(
                isFill = isFill,
                riderOwned = rider,
                barsBefore = ev.barsBefore,
                barsAfter = ev.barsAfter,
                kmFill = kmFill,
                kmEvent = kmEvent,
                tankKmPerL = tank?.kmPerL,
                litres = litres,
                rupees = rupees,
            ),
            isFullTank = ev.isFullTank,
            outlierConfirmed = ev.outlierConfirmed,
            tankKm = tank?.km,
            tankLitres = tank?.litres,
            tankOutlier = tank?.outlier == true,
            timeSet = ev.timeSet,
        )
    }
}

/** "12 Oct · 7:42 PM", or "12 Oct · time not set" for a fill the old form saved at noon. */
private fun whenLabel(ev: FuelEventEntity, fmt: DateTimeFormatter, zone: ZoneId): String {
    val at = Instant.ofEpochMilli(ev.ts).atZone(zone)
    return if (ev.timeSet) fmt.format(at) else "${DateTimeFormatter.ofPattern("d MMM").format(at)} · $TIME_NOT_SET"
}

internal const val TIME_NOT_SET = "time not set"

internal fun storyFor(
    isFill: Boolean,
    riderOwned: Boolean,
    barsBefore: Int,
    barsAfter: Int,
    kmFill: Int?,
    kmEvent: Int?,
    tankKmPerL: Double?,
    litres: Double?,
    rupees: Double?,
): String {
    if (isFill) {
        val gained = (barsAfter - barsBefore).coerceAtLeast(0)
        val head = when {
            riderOwned && gained > 0 && barsBefore > 0 -> "You filled $barsBefore → $barsAfter."
            riderOwned -> "Pump stop, tank at $barsAfter/6."
            gained > 0 && barsBefore > 0 -> "Cluster saw bars climb $barsBefore → $barsAfter."
            else -> "Cluster saw the tank come back to $barsAfter/6."
        }
        val extra = buildList {
            kmFill?.let { add("$it km since last fill") }
            tankKmPerL?.let { add("%.1f km/L".format(it)) }
            litres?.let { add("%.1f L".format(it)) }
            rupees?.let { add("₹${"%.0f".format(it)}") }
        }
        return if (extra.isEmpty()) head else "$head ${extra.joinToString(" · ")}"
    }
    val lost = (barsBefore - barsAfter).coerceAtLeast(1)
    return when {
        lost == 1 && kmEvent != null -> "One bar lasted $kmEvent km. Gauge now $barsAfter/6."
        lost > 1 && kmEvent != null -> "$lost bars gone over $kmEvent km. Now $barsAfter/6."
        lost == 1 -> "Gauge stepped down to $barsAfter/6."
        else -> "Gauge dropped $barsBefore → $barsAfter."
    }
}
