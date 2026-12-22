package dev.gdk.bumblebee.upkeep

import android.content.Context

/**
 * Lighter old tracks: whether they're on, and what they've done. Per phone and never packed, so a
 * restored phone thins on its own schedule.
 */
class StoragePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** Rides older than 12 months keep a lighter track. On unless the rider turns it off. */
    var thinOldTracks: Boolean
        get() = prefs.getBoolean(KEY_THIN, true)
        set(value) = prefs.edit().putBoolean(KEY_THIN, value).apply()

    val ridesThinned: Int get() = prefs.getInt(KEY_RIDES, 0)
    val pointsRemoved: Long get() = prefs.getLong(KEY_POINTS, 0L)
    val pointsSinceCompact: Long get() = prefs.getLong(KEY_SINCE_COMPACT, 0L)
    val lastRunMs: Long? get() = prefs.getLong(KEY_LAST_RUN, -1L).takeIf { it > 0 }

    fun recordThinning(rides: Int, points: Long, at: Long) {
        prefs.edit()
            .putInt(KEY_RIDES, ridesThinned + rides)
            .putLong(KEY_POINTS, pointsRemoved + points)
            .putLong(KEY_SINCE_COMPACT, pointsSinceCompact + points)
            .putLong(KEY_LAST_RUN, at)
            .apply()
    }

    fun compacted() {
        prefs.edit().putLong(KEY_SINCE_COMPACT, 0L).apply()
    }

    private companion object {
        const val NAME = "bumblebee_storage"
        const val KEY_THIN = "thin_old_tracks"
        const val KEY_RIDES = "rides_thinned"
        const val KEY_POINTS = "points_removed"
        const val KEY_SINCE_COMPACT = "points_since_compact"
        const val KEY_LAST_RUN = "last_run_ms"
    }
}
