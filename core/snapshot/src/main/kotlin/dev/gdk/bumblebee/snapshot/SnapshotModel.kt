package dev.gdk.bumblebee.snapshot

object SnapshotFormat {
    const val MAGIC = "bumblebee-snapshot"
    /** 2: the manifest says whether a pack is full or a weekly add-on (see [PackInfo]). */
    const val FORMAT = 2
    const val APP_SCHEMA = 12
    const val EXTENSION = "bbpack"
}

object SnapshotSections {
    const val RIDES = "rides"
    const val SEGMENTS = "ride_segments"
    const val TELEMETRY = "telemetry_samples"
    const val TRACKS = "track_points"
    const val FUEL = "fuel_events"
    const val ROLLUPS = "daily_rollups"
    const val CALIBRATION = "calibration"
    const val SERVICE = "service_logs"
    const val DOCUMENTS = "bike_documents"
    const val PLANS = "maintenance_plans"
    const val PREFS = "prefs"

    val ORDER = listOf(
        RIDES,
        SEGMENTS,
        TELEMETRY,
        TRACKS,
        FUEL,
        ROLLUPS,
        CALIBRATION,
        SERVICE,
        DOCUMENTS,
        PLANS,
    )
}

data class SnapshotRide(
    val id: Long = 0,
    val startTs: Long,
    val endTs: Long? = null,
    val odoStartKm: Int? = null,
    val odoEndKm: Int? = null,
    val gpsDistanceM: Double = 0.0,
    val movingSec: Int = 0,
    val idleSec: Int = 0,
    val maxSpeedKmh: Int = 0,
    val avgMovingSpeedKmh: Double = 0.0,
    val fuelBarsStart: Int? = null,
    val fuelBarsEnd: Int? = null,
    val speedHistogramJson: String? = null,
    val name: String? = null,
    val tags: String? = null,
    val mergedIntoId: Long? = null,
    val remoteId: String? = null,
    val syncedAt: Long? = null,
    val isDemo: Boolean = false,
    val gpsOnly: Boolean = false,
    val rideState: String = "FINISHED",
    val pausedAt: Long? = null,
    val startPlace: String? = null,
    val endPlace: String? = null,
    val weatherTempC: Double? = null,
    val weatherCode: Int? = null,
    val climbM: Double? = null,
)

data class SnapshotSegment(
    val id: Long = 0,
    val rideId: Long,
    val startTs: Long,
    val endTs: Long? = null,
    val odoStartKm: Int? = null,
    val odoEndKm: Int? = null,
)

data class SnapshotTelemetry(
    val id: Long = 0,
    val rideId: Long,
    val ts: Long,
    val speedKmh: Int,
    val odometerKm: Int,
    val tripAKm: Double,
    val tripBKm: Double,
    val fuelBars: Int?,
    val fuelEconKml: Double?,
)

data class SnapshotTrack(
    val id: Long = 0,
    val rideId: Long,
    val ts: Long,
    val lat: Double,
    val lng: Double,
    val altitudeM: Double?,
    val bearingDeg: Float?,
    val speedMps: Float?,
    val accuracyM: Float?,
)

data class SnapshotFuel(
    val id: Long = 0,
    val ts: Long,
    val rideId: Long?,
    val odometerKm: Int,
    val barsBefore: Int,
    val barsAfter: Int,
    val type: String,
    val source: String = "AUTO",
    val litres: Double? = null,
    val cost: Double? = null,
    val note: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    val remoteId: String? = null,
    val syncedAt: Long? = null,
    val isFullTank: Boolean = true,
    val pricePerLitre: Double? = null,
    val outlierConfirmed: Boolean = false,
)

data class SnapshotRollup(
    val date: String,
    val km: Double,
    val rides: Int,
    val movingSec: Int,
    val maxSpeedKmh: Int,
    val fuelBarsUsed: Int,
)

data class SnapshotCalibration(
    val key: String,
    val value: String,
)

data class SnapshotService(
    val id: Long = 0,
    val ts: Long,
    val odometerKm: Int,
    val item: String,
    val rupees: Double? = null,
    val note: String? = null,
    val shop: String? = null,
    val planId: Long? = null,
    val filePath: String? = null,
)

data class SnapshotDocument(
    val id: Long = 0,
    val title: String,
    val kind: String,
    val expiryIso: String? = null,
    val number: String? = null,
    val filePath: String? = null,
    val mime: String? = null,
    val note: String? = null,
    val createdTs: Long,
)

data class SnapshotPlan(
    val id: Long = 0,
    val title: String,
    val kind: String,
    val intervalKm: Int? = null,
    val lastDoneOdoKm: Int? = null,
    val intervalDays: Int? = null,
    val lastDoneOnIso: String? = null,
    val dueOnIso: String? = null,
    val active: Boolean = true,
    val createdTs: Long,
)

data class SnapshotWidget(
    val fuelBars: Int?,
    val rangeKm: Int?,
    val serviceDueKm: Int?,
    val alert: String,
    val todayKm: Double,
    val lastRideKm: Double,
    val lastRideLabel: String,
    val linked: Boolean,
    val open: String,
    val atMs: Long,
)

data class SnapshotPrefs(
    val bikeMac: String?,
    val riderName: String,
    val serviceIntervalKm: Int,
    val lastServiceOdoKm: Int?,
    val rcExpiry: String,
    val insuranceExpiry: String,
    val pucExpiry: String,
    val mapsNavToCluster: Boolean,
    val tankCapacityL: Float,
    val remindersEnabled: Boolean,
    val remindDays: Int,
    val remindKm: Int,
    val pauseWindowMin: Int,
    val autoConnect: Boolean,
    val skipAutoConnectDate: String,
    val crashSensitivity: String,
    val emergencyContacts: String,
    val bloodGroup: String,
    val medicalNote: String,
    val lastReminderStamp: String,
    val widget: SnapshotWidget,
)

/**
 * A document scan in a snapshot. Its bytes are read only when used, from wherever they live (the
 * garage folder on export, a spooled temp file on import), so a pack with many scans never
 * holds them all in memory at once.
 */
class SnapshotFile private constructor(
    val relativePath: String,
    private val load: () -> ByteArray,
) {
    constructor(relativePath: String, bytes: ByteArray) : this(relativePath, { bytes })

    val bytes: ByteArray get() = load()

    companion object {
        /** A scan read from storage each time it's needed. */
        fun lazy(relativePath: String, load: () -> ByteArray) = SnapshotFile(relativePath, load)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SnapshotFile) return false
        return relativePath == other.relativePath && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * relativePath.hashCode() + bytes.contentHashCode()
}

data class SnapshotBundle(
    val rides: List<SnapshotRide> = emptyList(),
    val segments: List<SnapshotSegment> = emptyList(),
    val telemetry: List<SnapshotTelemetry> = emptyList(),
    val tracks: List<SnapshotTrack> = emptyList(),
    val fuel: List<SnapshotFuel> = emptyList(),
    val rollups: List<SnapshotRollup> = emptyList(),
    val calibration: List<SnapshotCalibration> = emptyList(),
    val services: List<SnapshotService> = emptyList(),
    val documents: List<SnapshotDocument> = emptyList(),
    val plans: List<SnapshotPlan> = emptyList(),
    val prefs: SnapshotPrefs,
    val files: List<SnapshotFile> = emptyList(),
    /** Every other setting the app keeps, store by store; empty in packs made before it existed. */
    val settings: SnapshotSettings = SnapshotSettings(),
    /**
     * Telemetry and track points read one at a time, from the database on the way out or from
     * the spooled pack on the way in, so a big garage never sits in memory whole. They come after
     * the rows in [telemetry] and [tracks].
     */
    val heavy: HeavyRows? = null,
    /** Full pack, or a weekly add-on that leans on one; see [PackInfo]. */
    val pack: PackInfo = PackInfo(),
)

/**
 * What kind of pack this is. A full pack holds everything. A weekly add-on holds every small
 * table in full (so renames, fuel edits and papers are current) but leaves out the tracks and bike
 * data of [lightRides] and the scans in [baseFiles], which its full pack ([chainId]) already holds.
 * Restoring is the full pack, then its newest add-on.
 */
data class PackInfo(
    val kind: String = KIND_FULL,
    val chainId: String? = null,
    /** When the full pack this add-on leans on was made. */
    val baseExportedAt: Long? = null,
    /** Rides (by their id in this pack) whose tracks and bike data are only in the full pack. */
    val lightRides: Set<Long> = emptySet(),
    /** Scans (relative paths) left out because the full pack has them. */
    val baseFiles: Set<String> = emptySet(),
) {
    val isAddOn: Boolean get() = kind == KIND_ADDON

    companion object {
        const val KIND_FULL = "full"
        const val KIND_ADDON = "addon"
    }
}

/** Rows handed over one at a time; close it when done so the file or database cursor is freed. */
interface RowCursor<out T> : Iterator<T>, java.io.Closeable

interface HeavyRows {
    fun telemetry(): RowCursor<SnapshotTelemetry>
    fun tracks(): RowCursor<SnapshotTrack>
}

fun <T> Iterator<T>.asRowCursor(onClose: () -> Unit = {}): RowCursor<T> {
    val source = this
    return object : RowCursor<T> {
        override fun hasNext() = source.hasNext()
        override fun next() = source.next()
        override fun close() = onClose()
    }
}

/** Every telemetry row in the bundle: the listed ones, then the streamed ones. */
fun SnapshotBundle.telemetryRows(): RowCursor<SnapshotTelemetry> = joined(telemetry, heavy?.telemetry())

/** Every track point in the bundle: the listed ones, then the streamed ones. */
fun SnapshotBundle.trackRows(): RowCursor<SnapshotTrack> = joined(tracks, heavy?.tracks())

/** The same rows without those that belong to [rideIds]. */
fun HeavyRows.withoutRides(rideIds: Set<Long>): HeavyRows {
    if (rideIds.isEmpty()) return this
    val source = this
    return object : HeavyRows {
        override fun telemetry() = source.telemetry().filtered { it.rideId !in rideIds }
        override fun tracks() = source.tracks().filtered { it.rideId !in rideIds }
    }
}

private fun <T> joined(listed: List<T>, streamed: RowCursor<T>?): RowCursor<T> {
    if (streamed == null) return listed.iterator().asRowCursor()
    return (listed.asSequence() + streamed.asSequence()).iterator().asRowCursor { streamed.close() }
}

private fun <T> RowCursor<T>.filtered(keep: (T) -> Boolean): RowCursor<T> {
    val source = this
    return asSequence().filter(keep).iterator().asRowCursor { source.close() }
}

/**
 * The app's settings stores (bike profile, saved places, share and video choices and so on), key
 * by key. Values are String, Boolean, Int, Long, Float or a set of strings, as Android keeps them.
 */
data class SnapshotSettings(val stores: Map<String, Map<String, Any>> = emptyMap()) {
    val keyCount: Int get() = stores.values.sumOf { it.size }
}

/** How an export or import is going: a [step] in words, and how far through it is if known. */
fun interface SnapshotProgress {
    fun report(step: String, done: Long, total: Long)

    companion object {
        val NONE = SnapshotProgress { _, _, _ -> }
    }
}

data class SnapshotManifest(
    val magic: String,
    val format: Int,
    val schema: Int,
    val exportedAt: Long,
    val buildType: String,
    val counts: Map<String, Int>,
    val sha256: String,
    val pack: PackInfo = PackInfo(),
)
