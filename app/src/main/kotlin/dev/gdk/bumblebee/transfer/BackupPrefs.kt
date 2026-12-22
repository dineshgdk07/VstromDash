package dev.gdk.bumblebee.transfer

import android.content.Context

/**
 * When this phone last saved a backup, and when it last nudged the rider to. Kept per phone and
 * left out of the backup itself, so a restored phone starts out asking for its own.
 */
class BackupPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    var lastBackupMs: Long?
        get() = prefs.getLong(KEY_BACKUP, -1L).takeIf { it > 0 }
        set(value) = prefs.edit().putLong(KEY_BACKUP, value ?: -1L).apply()

    var lastNudgeMs: Long?
        get() = prefs.getLong(KEY_NUDGE, -1L).takeIf { it > 0 }
        set(value) = prefs.edit().putLong(KEY_NUDGE, value ?: -1L).apply()

    private companion object {
        const val NAME = "bumblebee_backup"
        const val KEY_BACKUP = "last_backup_ms"
        const val KEY_NUDGE = "last_nudge_ms"
    }
}
