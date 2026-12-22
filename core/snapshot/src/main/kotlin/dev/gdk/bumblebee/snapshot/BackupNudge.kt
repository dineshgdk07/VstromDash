package dev.gdk.bumblebee.snapshot

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * When to remind the rider to save a backup, and how to say when the last one was. A backup only
 * happens when the rider packs one by hand, and Android's own cloud backup stops quietly once the
 * app's data passes its size limit, so the app has to ask.
 */
object BackupNudge {
    /** A backup older than this counts as out of date. */
    const val STALE_DAYS = 7L

    /** At most one nudge in this many days, however long the backup stays out of date. */
    const val REPEAT_DAYS = 7L

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** True when the last backup (if any) is out of date. */
    fun isStale(lastBackupMs: Long?, nowMs: Long): Boolean =
        lastBackupMs == null || nowMs - lastBackupMs >= STALE_DAYS * DAY_MS

    /**
     * Whether to nudge now: the backup is out of date, at least one ride since it would be lost
     * with the phone, and no nudge in the last [REPEAT_DAYS].
     */
    fun due(lastBackupMs: Long?, ridesSinceBackup: Int, lastNudgeMs: Long?, nowMs: Long): Boolean {
        if (ridesSinceBackup <= 0) return false
        if (!isStale(lastBackupMs, nowMs)) return false
        if (lastNudgeMs != null && nowMs - lastNudgeMs < REPEAT_DAYS * DAY_MS) return false
        return true
    }

    /** "today", "yesterday", "9 days ago", or null when there has never been one. */
    fun ago(lastBackupMs: Long?, nowMs: Long, zone: ZoneId): String? {
        lastBackupMs ?: return null
        val then = Instant.ofEpochMilli(lastBackupMs).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return when (val days = ChronoUnit.DAYS.between(then, today).coerceAtLeast(0)) {
            0L -> "today"
            1L -> "yesterday"
            else -> "$days days ago"
        }
    }

    /** One line for the screens: "Last backup 9 days ago" or "No backup on this phone yet". */
    fun line(lastBackupMs: Long?, nowMs: Long, zone: ZoneId): String =
        ago(lastBackupMs, nowMs, zone)?.let { "Last backup $it" } ?: "No backup on this phone yet"

    /** The nudge's text. */
    fun message(lastBackupMs: Long?, ridesSinceBackup: Int, nowMs: Long, zone: ZoneId): String {
        val rides = if (ridesSinceBackup == 1) "1 ride" else "$ridesSinceBackup rides"
        val since = ago(lastBackupMs, nowMs, zone)?.let { "since your last backup $it" } ?: "and no backup yet"
        return "$rides $since. Save a backup to Google Drive or another phone so a lost phone loses nothing."
    }
}
