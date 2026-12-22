package dev.gdk.bumblebee.upkeep

import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.ble.ConnectionState
import dev.gdk.bumblebee.dev.DevLog
import dev.gdk.bumblebee.transfer.AutoBackup
import dev.gdk.bumblebee.transfer.BackupPrefs
import dev.gdk.bumblebee.transfer.appTransferRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/**
 * The jobs that keep the app quick as rides pile up, run while the phone charges: map previews
 * for rides without one, the weekly backup to the picked folder, and lighter tracks for rides
 * older than 12 months (then compacting the database once enough has gone).
 */
object Upkeep {
    /** Compact the database once this many track points have been thinned since the last time. */
    const val COMPACT_AFTER_POINTS = 300_000L

    suspend fun run(app: DashApp, now: Long = System.currentTimeMillis(), backup: Boolean = true): List<String> {
        val notes = mutableListOf<String>()
        val built = buildPreviews(app)
        if (built > 0) notes += "Map previews built for $built rides"

        // Never while a ride is recording: packing and compacting share the database with it.
        val busy = app.capture.isRecording || app.connection.value is ConnectionState.Ready
        if (backup && !busy) {
            val prefs = BackupPrefs(app)
            if (prefs.folderUri != null) {
                val since = prefs.lastAutoMs
                val changes = app.capture.finishedRides().count { since == null || (it.endTs ?: 0L) > since } +
                    app.capture.allFuel().count { since == null || it.ts > since }
                when (val out = AutoBackup(app, appTransferRepository(app), prefs).run(now, changes)) {
                    is AutoBackup.Outcome.Saved -> notes += out.note
                    is AutoBackup.Outcome.Failed -> notes += out.why
                    is AutoBackup.Outcome.Skipped -> Unit
                }
            }
        }

        val storage = StoragePrefs(app)
        if (storage.thinOldTracks && !busy) {
            val thinned = thin(app, storage, now)
            if (thinned > 0) notes += "Lighter tracks: $thinned old points removed"
            if (storage.pointsSinceCompact >= COMPACT_AFTER_POINTS && compactFits(app)) {
                app.capture.vacuum()
                storage.compacted()
                notes += "Database compacted"
            }
        }
        notes.forEach { DevLog.d("upkeep", it) }
        return notes
    }

    suspend fun buildPreviews(app: DashApp): Int {
        var built = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = app.capture.buildMissingPreviews()
            if (n == 0) break
            built += n
            yield()
        }
        return built
    }

    /** Thins every old ride still at full detail; returns the points removed. */
    suspend fun thin(app: DashApp, storage: StoragePrefs, now: Long): Long {
        var points = 0L
        var rides = 0
        do {
            currentCoroutineContext().ensureActive()
            val step = app.capture.thinOldTracks(now)
            points += step.pointsRemoved
            rides += step.rides
            storage.recordThinning(step.rides, step.pointsRemoved, now)
        } while (step.more && !app.capture.isRecording)
        return points
    }

    /** Compacting writes a fresh copy of the file, so it needs that much free space. */
    private suspend fun compactFits(app: DashApp): Boolean {
        val bytes = app.capture.databaseBytes()
        return app.filesDir.usableSpace > bytes + 64L * 1024 * 1024
    }
}
