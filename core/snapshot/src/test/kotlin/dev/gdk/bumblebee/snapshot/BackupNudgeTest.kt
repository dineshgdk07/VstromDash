package dev.gdk.bumblebee.snapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class BackupNudgeTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun `no rides since the backup means no nudge`() {
        assertFalse(BackupNudge.due(lastBackupMs = null, ridesSinceBackup = 0, lastNudgeMs = null, nowMs = now))
        assertFalse(BackupNudge.due(lastBackupMs = now - 30 * day, ridesSinceBackup = 0, lastNudgeMs = null, nowMs = now))
    }

    @Test
    fun `a recent backup means no nudge`() {
        assertFalse(BackupNudge.due(lastBackupMs = now - 6 * day, ridesSinceBackup = 4, lastNudgeMs = null, nowMs = now))
    }

    @Test
    fun `an old or missing backup with new rides nudges`() {
        assertTrue(BackupNudge.due(lastBackupMs = now - 7 * day, ridesSinceBackup = 1, lastNudgeMs = null, nowMs = now))
        assertTrue(BackupNudge.due(lastBackupMs = null, ridesSinceBackup = 3, lastNudgeMs = null, nowMs = now))
    }

    @Test
    fun `nudges at most once a week`() {
        assertFalse(BackupNudge.due(null, 3, lastNudgeMs = now - 6 * day, nowMs = now))
        assertTrue(BackupNudge.due(null, 3, lastNudgeMs = now - 7 * day, nowMs = now))
    }

    @Test
    fun `says when the last backup was`() {
        assertEquals("No backup on this phone yet", BackupNudge.line(null, now, zone))
        assertEquals("Last backup today", BackupNudge.line(now - 60_000, now, zone))
        assertEquals("Last backup yesterday", BackupNudge.line(now - day, now, zone))
        assertEquals("Last backup 9 days ago", BackupNudge.line(now - 9 * day, now, zone))
    }

    @Test
    fun `message counts rides`() {
        assertEquals(
            "1 ride since your last backup 9 days ago. Save a backup to Google Drive or another phone so a lost phone loses nothing.",
            BackupNudge.message(now - 9 * day, 1, now, zone),
        )
        assertTrue(BackupNudge.message(null, 5, now, zone).startsWith("5 rides and no backup yet."))
    }
}
