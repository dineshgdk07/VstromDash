package dev.gdk.bumblebee.data.local

import android.database.Cursor
import androidx.room.withTransaction
import dev.gdk.bumblebee.snapshot.ApplyPlan
import dev.gdk.bumblebee.snapshot.HeavyRows
import dev.gdk.bumblebee.snapshot.ParentDecision
import dev.gdk.bumblebee.snapshot.RowAction
import dev.gdk.bumblebee.snapshot.RowCursor
import dev.gdk.bumblebee.snapshot.SnapshotBundle
import dev.gdk.bumblebee.snapshot.SnapshotCalibration
import dev.gdk.bumblebee.snapshot.SnapshotDocument
import dev.gdk.bumblebee.snapshot.SnapshotFile
import dev.gdk.bumblebee.snapshot.SnapshotFormat
import dev.gdk.bumblebee.snapshot.SnapshotFuel
import dev.gdk.bumblebee.snapshot.SnapshotPlan
import dev.gdk.bumblebee.snapshot.SnapshotPrefs
import dev.gdk.bumblebee.snapshot.SnapshotRide
import dev.gdk.bumblebee.snapshot.SnapshotRollup
import dev.gdk.bumblebee.snapshot.SnapshotSegment
import dev.gdk.bumblebee.snapshot.SnapshotService
import dev.gdk.bumblebee.snapshot.SnapshotTelemetry
import dev.gdk.bumblebee.snapshot.SnapshotTrack
import dev.gdk.bumblebee.snapshot.SnapshotWidget
import dev.gdk.bumblebee.snapshot.planApply
import dev.gdk.bumblebee.snapshot.planChainApply
import dev.gdk.bumblebee.snapshot.rideKey
import dev.gdk.bumblebee.snapshot.telemetryRows
import dev.gdk.bumblebee.snapshot.trackRows
import java.io.File
import java.io.IOException
import java.util.UUID

data class Capture(val bundle: SnapshotBundle, val missingFiles: List<String>)

class SnapshotArchive(
    private val db: BumblebeeDb,
    private val garageRoot: File,
    private val installFile: (File, File) -> Unit = { stage, final ->
        final.parentFile?.mkdirs()
        stage.copyTo(final, overwrite = true)
    },
) {
    fun schemaVersion(): Int = db.openHelper.readableDatabase.version

    /**
     * Everything on this phone that goes in a pack. Telemetry and track points aren't loaded:
     * with [withRows] they're read from the database a row at a time as the pack is written, and
     * without it (for comparing a pack with this phone) they're left out.
     */
    suspend fun capture(withRows: Boolean = true): Capture {
        val missing = mutableListOf<String>()
        val files = mutableListOf<SnapshotFile>()
        val documents = db.documentDao().all().map { doc ->
            val relative = packFile("documents", doc.id, doc.filePath, files, missing)
            doc.toSnapshot(relative)
        }
        val services = db.serviceDao().allNewestFirst().map { log ->
            val relative = packFile("service", log.id, log.filePath, files, missing)
            log.toSnapshot(relative)
        }
        val rides = db.rideDao().allNewestFirst().map { it.toSnapshot() }
        val segments = rides.flatMap { ride -> db.segmentDao().forRide(ride.id).map { it.toSnapshot() } }
        return Capture(
            bundle = SnapshotBundle(
                rides = rides,
                segments = segments,
                fuel = db.fuelDao().allChronological().map { it.toSnapshot() },
                rollups = db.rollupDao().all().map { it.toSnapshot() },
                calibration = db.calibrationDao().all().map { it.toSnapshot() },
                services = services,
                documents = documents,
                plans = db.planDao().all().map { it.toSnapshot() },
                prefs = defaultPrefs(),
                files = files,
                heavy = if (withRows) DatabaseRows(db) else null,
            ),
            missingFiles = missing,
        )
    }

    /**
     * Brings [bundle] in, reporting each step to [onStep]. Returns the incoming ride ids mapped to
     * the ids they have here, for anything else keyed by ride (ride video photos).
     */
    suspend fun apply(
        bundle: SnapshotBundle,
        overwriteClashes: Boolean,
        onStep: (String) -> Unit = {},
        /** For a weekly add-on brought in right after its full pack: the phone before that pack. */
        before: SnapshotBundle? = null,
    ): Map<Long, Long> {
        if (!garageRoot.isDirectory) garageRoot.mkdirs()
        if (!garageRoot.isDirectory) throw IOException("garage root is not a directory")
        onStep("Comparing with what's on this phone")
        val here = capture(withRows = false).bundle
        val plan = if (before != null) planChainApply(bundle, here, before, overwriteClashes) else planApply(bundle, here, overwriteClashes)
        val session = File(garageRoot.parentFile, "snapshot-stage/${UUID.randomUUID()}")
        session.mkdirs()
        val created = mutableListOf<File>()
        var committed = false
        try {
            onStep("Copying garage paper scans")
            val staged = stageFiles(bundle, plan, session, created)
            val retire = mutableListOf<File>()
            val rideMap = db.withTransaction {
                onStep("Adding ${bundle.rides.size} rides")
                val rideIds = applyRides(bundle, here, plan)
                onStep("Adding tracks and bike data")
                applyChildren(bundle, plan, rideIds.sourceToLocal)
                rewriteMerged(rideIds)
                rewriteKeptFuel(rideIds.replacedLocal)
                onStep("Adding ${bundle.fuel.size} fuel log entries")
                applyFuel(bundle, plan, rideIds.sourceToLocal)
                onStep("Adding service log, plans and papers")
                val planIds = applyPlans(bundle, plan)
                applyDocuments(bundle, plan, staged, retire)
                applyServices(bundle, plan, staged, retire, planIds)
                onStep("Adding daily totals and calibration")
                applyRollups(bundle, plan)
                applyCalibration(bundle, plan)
                rideIds.sourceToLocal
            }
            committed = true
            retire.forEach { previous ->
                if (previous.exists() && created.none { it.absolutePath == previous.absolutePath }) {
                    previous.delete()
                }
            }
            session.deleteRecursively()
            return rideMap
        } catch (error: Exception) {
            if (!committed) created.forEach { file -> if (file.exists()) file.delete() }
            session.deleteRecursively()
            throw error
        }
    }

    private data class RideIds(
        val sourceToLocal: Map<Long, Long>,
        val replacedLocal: Map<Long, Long>,
        val inserted: Set<Long>,
    )

    private data class StagedFile(val sourceId: Long, val folder: String, val finalPath: String)

    private suspend fun applyRides(
        bundle: SnapshotBundle,
        here: SnapshotBundle,
        plan: ApplyPlan,
    ): RideIds {
        val ids = mutableMapOf<Long, Long>()
        val replaced = mutableMapOf<Long, Long>()
        val inserted = mutableSetOf<Long>()
        val light = bundle.pack.lightRides
        val byId = bundle.rides.associateBy { it.id }
        val hereByKey = here.rides.associateBy { rideKey(it.remoteId, it.startTs) }
        for (decision in plan.rides) {
            val incoming = byId.getValue(decision.sourceId)
            val local = hereByKey[decision.key]
            if (decision.action == RowAction.KEEP) {
                if (local != null) ids[incoming.id] = local.id
                continue
            }
            // An add-on's older ride has no track in it: it can only update a ride already here.
            val isLight = incoming.id in light
            if (isLight && local == null) continue
            if (decision.action == RowAction.REPLACE && local != null) {
                if (!isLight) {
                    db.trackDao().deleteForRide(local.id)
                    db.telemetryDao().deleteForRide(local.id)
                    db.previewDao().delete(local.id)
                }
                db.segmentDao().deleteForRide(local.id)
                db.rideDao().delete(local.id)
            }
            val newId = db.rideDao().insert(incoming.toEntity())
            if (isLight && local != null) {
                // The newer ride row (a rename, a merge) over the track already on this phone.
                db.trackDao().moveToRide(local.id, newId)
                db.telemetryDao().moveToRide(local.id, newId)
                db.previewDao().moveToRide(local.id, newId)
            }
            ids[incoming.id] = newId
            inserted += newId
            if (local != null) replaced[local.id] = newId
        }
        return RideIds(ids, replaced, inserted)
    }

    private suspend fun rewriteMerged(rideIds: RideIds) {
        for (ride in db.rideDao().allNewestFirst()) {
            if (ride.id !in rideIds.inserted) continue
            val source = ride.mergedIntoId ?: continue
            val local = rideIds.sourceToLocal[source] ?: continue
            if (local != ride.mergedIntoId) db.rideDao().update(ride.copy(mergedIntoId = local))
        }
    }

    private suspend fun applyChildren(bundle: SnapshotBundle, plan: ApplyPlan, rideIds: Map<Long, Long>) {
        val actions = plan.rides.associateBy { it.sourceId }
        for (segment in bundle.segments) {
            if (actions[segment.rideId]?.action == RowAction.KEEP) continue
            val rideId = rideIds[segment.rideId] ?: continue
            db.segmentDao().insert(segment.toEntity(rideId))
        }
        // Read from the pack and written in batches, so a year of 1 Hz rides never sits in memory whole.
        val samples = ArrayList<TelemetrySampleEntity>(BATCH)
        bundle.telemetryRows().use { rows ->
            for (sample in rows) {
                if (actions[sample.rideId]?.action == RowAction.KEEP) continue
                val rideId = rideIds[sample.rideId] ?: continue
                samples += sample.toEntity(rideId)
                if (samples.size == BATCH) {
                    db.telemetryDao().insertAll(samples)
                    samples.clear()
                }
            }
        }
        if (samples.isNotEmpty()) db.telemetryDao().insertAll(samples)
        val points = ArrayList<TrackPointEntity>(BATCH)
        bundle.trackRows().use { rows ->
            for (point in rows) {
                if (actions[point.rideId]?.action == RowAction.KEEP) continue
                val rideId = rideIds[point.rideId] ?: continue
                points += point.toEntity(rideId)
                if (points.size == BATCH) {
                    db.trackDao().insertAll(points)
                    points.clear()
                }
            }
        }
        if (points.isNotEmpty()) db.trackDao().insertAll(points)
    }

    private suspend fun rewriteKeptFuel(replacedLocal: Map<Long, Long>) {
        for (fuel in db.fuelDao().allChronological()) {
            val old = fuel.rideId ?: continue
            val replacement = replacedLocal[old] ?: continue
            if (replacement != old) db.fuelDao().update(fuel.copy(rideId = replacement))
        }
    }

    private suspend fun applyFuel(bundle: SnapshotBundle, plan: ApplyPlan, rideIds: Map<Long, Long>) {
        val here = db.fuelDao().allChronological()
        for (decision in plan.fuels) {
            if (decision.action == RowAction.KEEP) continue
            val incoming = bundle.fuel.first { it.id == decision.sourceId }
            if (decision.action == RowAction.REPLACE) {
                here.firstOrNull { fuelKey(it) == decision.key }?.let { db.fuelDao().delete(it.id) }
            }
            val rideId = incoming.rideId?.let { rideIds[it] }
            db.fuelDao().insert(incoming.toEntity(rideId))
        }
    }

    private fun stageFiles(
        bundle: SnapshotBundle,
        plan: ApplyPlan,
        session: File,
        created: MutableList<File>,
    ): List<StagedFile> {
        val staged = mutableListOf<StagedFile>()
        fun stage(folder: String, decisions: List<ParentDecision>, pathFor: (Long) -> String?) {
            for (decision in decisions) {
                if (decision.action == RowAction.KEEP) continue
                val payload = bytes(bundle, pathFor(decision.sourceId)) ?: continue
                val safe = File(pathFor(decision.sourceId) ?: "file").name
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                    .take(48)
                    .ifEmpty { "file" }
                val stage = File(session, "$folder-${decision.sourceId}-$safe").apply { writeBytes(payload) }
                val final = File(garageRoot, "$folder/${session.name}_${decision.sourceId}_$safe")
                created += final
                installFile(stage, final)
                staged += StagedFile(decision.sourceId, folder, final.absolutePath)
            }
        }
        stage("documents", plan.documents) { id -> bundle.documents.first { it.id == id }.filePath }
        stage("service", plan.services) { id -> bundle.services.first { it.id == id }.filePath }
        return staged
    }

    private suspend fun applyDocuments(
        bundle: SnapshotBundle,
        plan: ApplyPlan,
        staged: List<StagedFile>,
        retire: MutableList<File>,
    ) = applyRows(
        decisions = plan.documents,
        rows = bundle.documents,
        id = { it.id },
        filePath = { it.filePath },
        baseFiles = bundle.pack.baseFiles,
        folder = "documents",
        staged = staged,
        retire = retire,
        deleteLocal = { key ->
            db.documentDao().all().firstOrNull { documentKey(it) == key }?.let { local ->
                db.documentDao().delete(local.id)
                local.filePath
            }
        },
        insert = { row, path -> db.documentDao().insert(row.toEntity(path)) },
    )

    private suspend fun applyServices(
        bundle: SnapshotBundle,
        plan: ApplyPlan,
        staged: List<StagedFile>,
        retire: MutableList<File>,
        planIds: Map<Long, Long>,
    ) = applyRows(
        decisions = plan.services,
        rows = bundle.services,
        id = { it.id },
        filePath = { it.filePath },
        baseFiles = bundle.pack.baseFiles,
        folder = "service",
        staged = staged,
        retire = retire,
        deleteLocal = { key ->
            db.serviceDao().allNewestFirst().firstOrNull { serviceKey(it) == key }?.let { local ->
                db.serviceDao().delete(local.id)
                local.filePath
            }
        },
        insert = { row, path ->
            val mapped = row.planId?.let { planIds[it] } ?: row.planId
            db.serviceDao().insert(row.toEntity(path).copy(planId = mapped))
        },
    )

    private suspend fun <T> applyRows(
        decisions: List<ParentDecision>,
        rows: List<T>,
        id: (T) -> Long,
        filePath: (T) -> String?,
        baseFiles: Set<String>,
        folder: String,
        staged: List<StagedFile>,
        retire: MutableList<File>,
        /** Deletes the row here with [key]; returns its scan's path, still on disk. */
        deleteLocal: suspend (String) -> String?,
        insert: suspend (T, String?) -> Long,
    ) {
        for (decision in decisions) {
            if (decision.action == RowAction.KEEP) continue
            val row = rows.first { id(it) == decision.sourceId }
            var path = staged.firstOrNull { it.folder == folder && it.sourceId == decision.sourceId }?.finalPath
            if (decision.action == RowAction.REPLACE) {
                val localPath = deleteLocal(decision.key)
                // A weekly add-on carries no scan its full pack had: keep the one already here.
                val scanInBase = path == null && filePath(row)?.removePrefix("files/")?.let { it in baseFiles } == true
                if (scanInBase && localPath != null) path = localPath else localPath?.let { retire += File(it) }
            }
            insert(row, path)
        }
    }

    private suspend fun applyPlans(bundle: SnapshotBundle, plan: ApplyPlan): Map<Long, Long> {
        val ids = mutableMapOf<Long, Long>()
        val here = db.planDao().all()
        for (decision in plan.plans) {
            val incoming = bundle.plans.first { it.id == decision.sourceId }
            if (decision.action == RowAction.KEEP) {
                here.firstOrNull { planKey(it) == decision.key }?.let { ids[incoming.id] = it.id }
                continue
            }
            if (decision.action == RowAction.REPLACE) {
                here.firstOrNull { planKey(it) == decision.key }?.let { db.planDao().delete(it.id) }
            }
            ids[incoming.id] = db.planDao().insert(incoming.toEntity())
        }
        return ids
    }

    private suspend fun applyRollups(bundle: SnapshotBundle, plan: ApplyPlan) {
        for ((date, action) in plan.rollups) {
            if (action == RowAction.KEEP) continue
            val row = bundle.rollups.first { it.date == date }
            db.rollupDao().upsert(row.toEntity())
        }
    }

    private suspend fun applyCalibration(bundle: SnapshotBundle, plan: ApplyPlan) {
        for ((key, action) in plan.calibration) {
            if (action == RowAction.KEEP) continue
            val row = bundle.calibration.first { it.key == key }
            db.calibrationDao().put(row.toEntity())
        }
    }
}

private const val BATCH = 500

/**
 * Telemetry and track points straight from the database, a row at a time, for every ride a pack
 * holds. Read off the main thread; the caller closes each cursor.
 */
private class DatabaseRows(private val db: BumblebeeDb) : HeavyRows {
    override fun telemetry(): RowCursor<SnapshotTelemetry> = rows(
        "SELECT * FROM telemetry_samples WHERE rideId IN (SELECT id FROM rides) ORDER BY rideId, ts",
    ) { c ->
        SnapshotTelemetry(
            id = c.long("id"),
            rideId = c.long("rideId"),
            ts = c.long("ts"),
            speedKmh = c.getInt(c.getColumnIndexOrThrow("speedKmh")),
            odometerKm = c.getInt(c.getColumnIndexOrThrow("odometerKm")),
            tripAKm = c.getDouble(c.getColumnIndexOrThrow("tripAKm")),
            tripBKm = c.getDouble(c.getColumnIndexOrThrow("tripBKm")),
            fuelBars = c.column("fuelBars") { getInt(it) },
            fuelEconKml = c.column("fuelEconKml") { getDouble(it) },
        )
    }

    override fun tracks(): RowCursor<SnapshotTrack> = rows(
        "SELECT * FROM track_points WHERE rideId IN (SELECT id FROM rides) ORDER BY rideId, ts",
    ) { c ->
        SnapshotTrack(
            id = c.long("id"),
            rideId = c.long("rideId"),
            ts = c.long("ts"),
            lat = c.getDouble(c.getColumnIndexOrThrow("lat")),
            lng = c.getDouble(c.getColumnIndexOrThrow("lng")),
            altitudeM = c.column("altitudeM") { getDouble(it) },
            bearingDeg = c.column("bearingDeg") { getFloat(it) },
            speedMps = c.column("speedMps") { getFloat(it) },
            accuracyM = c.column("accuracyM") { getFloat(it) },
        )
    }

    private fun <T> rows(sql: String, read: (Cursor) -> T): RowCursor<T> {
        val cursor = db.query(sql, null)
        return object : RowCursor<T> {
            private var ready = cursor.moveToFirst()

            override fun hasNext() = ready

            override fun next(): T {
                if (!ready) throw NoSuchElementException()
                val row = read(cursor)
                ready = cursor.moveToNext()
                return row
            }

            override fun close() = cursor.close()
        }
    }

    private fun Cursor.long(name: String) = getLong(getColumnIndexOrThrow(name))

    private fun <T> Cursor.column(name: String, read: Cursor.(Int) -> T): T? {
        val index = getColumnIndexOrThrow(name)
        return if (isNull(index)) null else read(index)
    }
}

private fun packFile(
    folder: String,
    id: Long,
    path: String?,
    files: MutableList<SnapshotFile>,
    missing: MutableList<String>,
): String? {
    if (path.isNullOrBlank()) return null
    val file = File(path)
    if (!file.exists()) {
        missing += path
        return null
    }
    val safe = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48).ifEmpty { "file" }
    val relative = "$folder/${id}_$safe"
    files += SnapshotFile.lazy(relative) { file.readBytes() }
    return "files/$relative"
}

private fun bytes(bundle: SnapshotBundle, path: String?): ByteArray? {
    if (path.isNullOrBlank()) return null
    val relative = path.removePrefix("files/")
    return bundle.files.firstOrNull { it.relativePath == relative }?.bytes
}

private fun defaultPrefs() = SnapshotPrefs(
    bikeMac = null,
    riderName = "RIDER",
    serviceIntervalKm = 0,
    lastServiceOdoKm = null,
    rcExpiry = "",
    insuranceExpiry = "",
    pucExpiry = "",
    mapsNavToCluster = true,
    tankCapacityL = 12f,
    remindersEnabled = true,
    remindDays = 14,
    remindKm = 200,
    pauseWindowMin = 45,
    autoConnect = true,
    skipAutoConnectDate = "",
    crashSensitivity = "NORMAL",
    emergencyContacts = "",
    bloodGroup = "",
    medicalNote = "",
    lastReminderStamp = "",
    widget = SnapshotWidget(null, null, null, "", 0.0, 0.0, "", false, "garage", 0L),
)

private fun fuelKey(row: FuelEventEntity) =
    dev.gdk.bumblebee.snapshot.fuelKey(row.remoteId, row.ts, row.odometerKm, row.type)

private fun documentKey(row: BikeDocumentEntity) =
    dev.gdk.bumblebee.snapshot.documentKey(row.kind, row.title, row.number)

private fun serviceKey(row: ServiceLogEntity) =
    dev.gdk.bumblebee.snapshot.serviceKey(row.ts, row.item, row.odometerKm)

private fun planKey(row: MaintenancePlanEntity) =
    dev.gdk.bumblebee.snapshot.planKey(row.kind, row.title)

private fun RideEntity.toSnapshot() = SnapshotRide(
    id, startTs, endTs, odoStartKm, odoEndKm, gpsDistanceM, movingSec, idleSec, maxSpeedKmh,
    avgMovingSpeedKmh, fuelBarsStart, fuelBarsEnd, speedHistogramJson, name, tags, mergedIntoId,
    remoteId, syncedAt, isDemo, gpsOnly, rideState, pausedAt,
    startPlace, endPlace, weatherTempC, weatherCode, climbM,
)

private fun SnapshotRide.toEntity() = RideEntity(
    id = 0, startTs, endTs, odoStartKm, odoEndKm, gpsDistanceM, movingSec, idleSec, maxSpeedKmh,
    avgMovingSpeedKmh, fuelBarsStart, fuelBarsEnd, speedHistogramJson, name, tags, mergedIntoId,
    remoteId, syncedAt, isDemo, gpsOnly, rideState, pausedAt,
    startPlace, endPlace, weatherTempC, weatherCode, climbM,
)

private fun RideSegmentEntity.toSnapshot() = SnapshotSegment(id, rideId, startTs, endTs, odoStartKm, odoEndKm)

private fun SnapshotSegment.toEntity(rideId: Long) = RideSegmentEntity(0, rideId, startTs, endTs, odoStartKm, odoEndKm)

private fun TelemetrySampleEntity.toSnapshot() = SnapshotTelemetry(
    id, rideId, ts, speedKmh, odometerKm, tripAKm, tripBKm, fuelBars, fuelEconKml,
)

private fun SnapshotTelemetry.toEntity(rideId: Long) = TelemetrySampleEntity(
    0, rideId, ts, speedKmh, odometerKm, tripAKm, tripBKm, fuelBars, fuelEconKml,
)

private fun TrackPointEntity.toSnapshot() = SnapshotTrack(
    id, rideId, ts, lat, lng, altitudeM, bearingDeg, speedMps, accuracyM,
)

private fun SnapshotTrack.toEntity(rideId: Long) = TrackPointEntity(
    0, rideId, ts, lat, lng, altitudeM, bearingDeg, speedMps, accuracyM,
)

private fun FuelEventEntity.toSnapshot() = SnapshotFuel(
    id, ts, rideId, odometerKm, barsBefore, barsAfter, type, source, litres, cost, note, lat, lng,
    remoteId, syncedAt, isFullTank, pricePerLitre, outlierConfirmed,
)

// A backup carries no time flag, so a restored fill the old form saved at noon is marked the
// same way the database upgrade marks it.
private fun SnapshotFuel.toEntity(rideId: Long?) = FuelEventEntity(
    0, ts, rideId, odometerKm, barsBefore, barsAfter, type, source, litres, cost, note, lat, lng,
    remoteId, syncedAt, isFullTank, pricePerLitre, outlierConfirmed,
    timeSet = !FuelTime.savedByOldForm(source, type, ts, java.time.ZoneId.systemDefault()),
)

private fun DailyRollupEntity.toSnapshot() = SnapshotRollup(date, km, rides, movingSec, maxSpeedKmh, fuelBarsUsed)

private fun SnapshotRollup.toEntity() = DailyRollupEntity(date, km, rides, movingSec, maxSpeedKmh, fuelBarsUsed)

private fun CalibrationEntity.toSnapshot() = SnapshotCalibration(key, value)

private fun SnapshotCalibration.toEntity() = CalibrationEntity(key, value)

private fun ServiceLogEntity.toSnapshot(path: String?) = SnapshotService(
    id, ts, odometerKm, item, rupees, note, shop, planId, path,
)

private fun SnapshotService.toEntity(path: String?) = ServiceLogEntity(
    0, ts, odometerKm, item, rupees, note, shop, planId, path,
)

private fun BikeDocumentEntity.toSnapshot(path: String?) = SnapshotDocument(
    id, title, kind, expiryIso, number, path, mime, note, createdTs,
)

private fun SnapshotDocument.toEntity(path: String?) = BikeDocumentEntity(
    0, title, kind, expiryIso, number, path, mime, note, createdTs,
)

private fun MaintenancePlanEntity.toSnapshot() = SnapshotPlan(
    id, title, kind, intervalKm, lastDoneOdoKm, intervalDays, lastDoneOnIso, dueOnIso, active, createdTs,
)

private fun SnapshotPlan.toEntity() = MaintenancePlanEntity(
    0, title, kind, intervalKm, lastDoneOdoKm, intervalDays, lastDoneOnIso, dueOnIso, active, createdTs,
)
