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

    /** The folder the weekly backup saves to (a document tree), or null when it's off. */
    var folderUri: String?
        get() = prefs.getString(KEY_FOLDER, null)
        set(value) = prefs.edit().putString(KEY_FOLDER, value).apply()

    /** The chain in that folder: its full pack's id and time, and how many add-ons since. */
    var chainId: String?
        get() = prefs.getString(KEY_CHAIN, null)
        set(value) = prefs.edit().putString(KEY_CHAIN, value).apply()

    var baseAtMs: Long?
        get() = prefs.getLong(KEY_BASE_AT, -1L).takeIf { it > 0 }
        set(value) = prefs.edit().putLong(KEY_BASE_AT, value ?: -1L).apply()

    var baseName: String?
        get() = prefs.getString(KEY_BASE_NAME, null)
        set(value) = prefs.edit().putString(KEY_BASE_NAME, value).apply()

    var addOns: Int
        get() = prefs.getInt(KEY_ADDONS, 0)
        set(value) = prefs.edit().putInt(KEY_ADDONS, value).apply()

    /** The newest add-on this phone saved there; the next one replaces it (it holds all of it). */
    var lastAddOnName: String?
        get() = prefs.getString(KEY_LAST_ADDON, null)
        set(value) = prefs.edit().putString(KEY_LAST_ADDON, value).apply()

    var lastAutoMs: Long?
        get() = prefs.getLong(KEY_LAST_AUTO, -1L).takeIf { it > 0 }
        set(value) = prefs.edit().putLong(KEY_LAST_AUTO, value ?: -1L).apply()

    /** One line on the last automatic save, good or bad, for the Transfer screen. */
    var lastAutoNote: String?
        get() = prefs.getString(KEY_LAST_NOTE, null)
        set(value) = prefs.edit().putString(KEY_LAST_NOTE, value).apply()

    /** Starts a new chain on its full pack. */
    fun startChain(id: String, at: Long, name: String) {
        prefs.edit()
            .putString(KEY_CHAIN, id)
            .putLong(KEY_BASE_AT, at)
            .putString(KEY_BASE_NAME, name)
            .putInt(KEY_ADDONS, 0)
            .remove(KEY_LAST_ADDON)
            .apply()
    }

    /** Forgets the folder and the chain in it. */
    fun turnOff() {
        prefs.edit()
            .remove(KEY_FOLDER).remove(KEY_CHAIN).remove(KEY_BASE_AT).remove(KEY_BASE_NAME)
            .remove(KEY_ADDONS).remove(KEY_LAST_ADDON).remove(KEY_LAST_NOTE)
            .apply()
    }

    private companion object {
        const val NAME = "bumblebee_backup"
        const val KEY_BACKUP = "last_backup_ms"
        const val KEY_NUDGE = "last_nudge_ms"
        const val KEY_FOLDER = "auto_folder_uri"
        const val KEY_CHAIN = "auto_chain_id"
        const val KEY_BASE_AT = "auto_base_at"
        const val KEY_BASE_NAME = "auto_base_name"
        const val KEY_ADDONS = "auto_addons"
        const val KEY_LAST_ADDON = "auto_last_addon"
        const val KEY_LAST_AUTO = "auto_last_ms"
        const val KEY_LAST_NOTE = "auto_last_note"
    }
}
