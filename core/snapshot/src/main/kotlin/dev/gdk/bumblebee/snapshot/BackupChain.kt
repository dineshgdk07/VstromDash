package dev.gdk.bumblebee.snapshot

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Automatic backups to a folder the rider picks: one full pack, then each week an add-on with
 * what changed since it. Each add-on holds everything since the full pack, so the folder only
 * ever needs the full pack and the newest add-on; restoring reads those two.
 */
object BackupChain {
    /** A fresh full pack after this many days, so add-ons stay small. */
    const val FULL_EVERY_DAYS = 90L

    /** Or after this many add-ons on one full pack. */
    const val MAX_ADDONS = 12

    /** How often the automatic backup saves, when there's something new. */
    const val EVERY_DAYS = 7L

    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ENGLISH).withZone(ZoneOffset.UTC)
    private val NAME = Regex("""^bumblebee-(full|addon)-([0-9a-f]{8})-(\d{8}-\d{4})\.zip$""")

    /** What this phone remembers about the chain in the folder. */
    data class State(
        val chainId: String?,
        val baseAt: Long?,
        val addOns: Int,
        val lastAutoAt: Long?,
    )

    enum class Next { FULL, ADDON }

    /** Whether the weekly save is due: never saved, or a week since and something new. */
    fun due(state: State, now: Long, changesSinceLast: Int): Boolean {
        val last = state.lastAutoAt ?: return true
        return changesSinceLast > 0 && now - last >= EVERY_DAYS * DAY_MS
    }

    /** A full pack or an add-on, given the chain and whether its full pack is still in the folder. */
    fun next(state: State, now: Long, baseInFolder: Boolean): Next = when {
        state.chainId == null || state.baseAt == null -> Next.FULL
        !baseInFolder -> Next.FULL
        now - state.baseAt >= FULL_EVERY_DAYS * DAY_MS -> Next.FULL
        state.addOns >= MAX_ADDONS -> Next.FULL
        else -> Next.ADDON
    }

    /** "bumblebee-full-1a2b3c4d-20261222-0815.zip": the kind, the chain and when (UTC). */
    fun fileName(kind: Next, chainId: String, at: Long): String =
        "bumblebee-${if (kind == Next.FULL) "full" else "addon"}-${short(chainId)}-${STAMP.format(Instant.ofEpochMilli(at))}.zip"

    fun short(chainId: String): String = chainId.filter { it.isLetterOrDigit() }.lowercase().take(8).padEnd(8, '0')

    data class Named(val name: String, val full: Boolean, val chain: String, val stamp: String)

    fun parse(name: String): Named? {
        val m = NAME.matchEntire(name) ?: return null
        return Named(name, m.groupValues[1] == "full", m.groupValues[2], m.groupValues[3])
    }

    /** What to restore from a folder's file names: the newest full pack, and its newest add-on if any. */
    data class Restore(val full: String, val addOn: String?)

    fun restoreFrom(names: List<String>): Restore? {
        val parsed = names.mapNotNull(::parse)
        val full = parsed.filter { it.full }.maxByOrNull { it.stamp } ?: return null
        val addOn = parsed.filter { !it.full && it.chain == full.chain && it.stamp >= full.stamp }.maxByOrNull { it.stamp }
        return Restore(full.name, addOn?.name)
    }

    /** Backup files in the folder that the newest chain no longer needs. */
    fun superseded(names: List<String>): List<String> {
        val keep = restoreFrom(names) ?: return emptyList()
        return names.filter { parse(it) != null && it != keep.full && it != keep.addOn }
    }
}
