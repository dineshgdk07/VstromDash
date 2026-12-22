package dev.gdk.bumblebee.transfer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.gdk.bumblebee.snapshot.BackupChain
import dev.gdk.bumblebee.snapshot.PackInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * A folder the rider picked (a document tree), read and written through Android's document
 * framework. Only names that [BackupChain] made are ever deleted, and only when asked.
 */
class BackupFolder(private val resolver: ContentResolver, val tree: Uri) {
    data class Entry(val name: String, val uri: Uri, val bytes: Long)

    private val root: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    fun list(): List<Entry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = mutableListOf<Entry>()
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val size = if (c.isNull(2)) -1L else c.getLong(2)
                out += Entry(name, DocumentsContract.buildDocumentUriUsingTree(tree, id), size)
            }
        }
        return out
    }

    fun create(name: String): Uri =
        DocumentsContract.createDocument(resolver, root, "application/zip", name)
            ?: error("the folder didn't let the app make a file")

    fun delete(uri: Uri): Boolean = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)

    /** The folder's name as the picker shows it. */
    fun label(): String? = runCatching {
        resolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}

/**
 * Which rides and scans the chain's full pack holds, kept beside the app's other files so the
 * next add-on can leave them out. Per phone; never packed.
 */
class ChainBaseline(private val file: File) {
    data class Base(val chainId: String, val rideIds: Set<Long>, val files: Set<String>)

    fun read(): Base? = runCatching {
        val json = JSONObject(file.readText())
        val rides = json.getJSONArray("rideIds")
        val files = json.getJSONArray("files")
        Base(
            chainId = json.getString("chainId"),
            rideIds = (0 until rides.length()).mapTo(HashSet()) { rides.getLong(it) },
            files = (0 until files.length()).mapTo(HashSet()) { files.getString(it) },
        )
    }.getOrNull()

    fun write(base: Base) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(
            JSONObject()
                .put("chainId", base.chainId)
                .put("rideIds", JSONArray(base.rideIds.sorted()))
                .put("files", JSONArray(base.files.sorted()))
                .toString(),
        )
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    fun clear() {
        file.delete()
    }
}

/**
 * The weekly backup into the picked folder: a full pack the first time and every
 * [BackupChain.FULL_EVERY_DAYS], an add-on with what changed in between. Each add-on holds all
 * the changes since the full pack, so it replaces the add-on before it.
 */
class AutoBackup(
    private val context: Context,
    private val gateway: TransferGateway,
    private val prefs: BackupPrefs = BackupPrefs(context),
    private val baseline: ChainBaseline = ChainBaseline(File(context.filesDir, "backup-chain.json")),
) {
    sealed class Outcome {
        data class Saved(val name: String, val bytes: Long, val full: Boolean, val note: String) : Outcome()
        data class Skipped(val why: String) : Outcome()
        data class Failed(val why: String) : Outcome()
    }

    fun folder(): BackupFolder? = prefs.folderUri?.let { BackupFolder(context.contentResolver, Uri.parse(it)) }

    /**
     * Saves when due ([force] saves anyway). [changesSinceLast] counts rides, fills and edits since
     * the last save; with none, a weekly run has nothing to add.
     */
    suspend fun run(now: Long, changesSinceLast: Int, force: Boolean = false, events: TransferEvents = TransferEvents.NONE): Outcome {
        val folder = folder() ?: return Outcome.Skipped("No backup folder chosen")
        val state = BackupChain.State(prefs.chainId, prefs.baseAtMs, prefs.addOns, prefs.lastAutoMs)
        if (!force && !BackupChain.due(state, now, changesSinceLast)) return Outcome.Skipped("Not due")
        val entries = try {
            folder.list()
        } catch (error: Exception) {
            return failed("Can't open the backup folder (${error.message ?: error.javaClass.simpleName}). Choose it again on the Transfer screen.")
        }
        val base = baseline.read()
        val baseInFolder = prefs.baseName != null && entries.any { it.name == prefs.baseName && it.bytes != 0L }
        val next = if (base == null || base.chainId != prefs.chainId) BackupChain.Next.FULL else BackupChain.next(state, now, baseInFolder)
        val chainId = if (next == BackupChain.Next.FULL) UUID.randomUUID().toString() else prefs.chainId!!
        val name = BackupChain.fileName(next, chainId, now)
        val info = if (next == BackupChain.Next.FULL) {
            PackInfo(PackInfo.KIND_FULL, chainId, now)
        } else {
            PackInfo(PackInfo.KIND_ADDON, chainId, prefs.baseAtMs, lightRides = base!!.rideIds, baseFiles = base.files)
        }
        val uri = try {
            folder.create(name)
        } catch (error: Exception) {
            return failed("Couldn't make a file in the backup folder (${error.message ?: error.javaClass.simpleName}).")
        }
        val written = try {
            context.contentResolver.openOutputStream(uri)?.use { gateway.writePack(it, info, events) }
                ?: error("Android didn't let the app write there")
        } catch (error: Throwable) {
            folder.delete(uri)
            return failed("Backup didn't save: ${error.message ?: error.javaClass.simpleName}")
        }
        val full = next == BackupChain.Next.FULL
        if (full) {
            baseline.write(ChainBaseline.Base(chainId, written.rideIds, written.files))
            prefs.startChain(chainId, now, name)
        } else {
            // The new add-on holds everything the last one did, so the last one can go.
            prefs.lastAddOnName?.let { previous ->
                entries.firstOrNull { it.name == previous && BackupChain.parse(it.name)?.full == false }?.let { folder.delete(it.uri) }
            }
            prefs.lastAddOnName = name
            prefs.addOns = prefs.addOns + 1
        }
        prefs.lastAutoMs = now
        prefs.lastBackupMs = now
        val note = "${if (full) "Full pack" else "Weekly add-on"} saved, ${size(written.bytes)}"
        prefs.lastAutoNote = note
        return Outcome.Saved(name, written.bytes, full, note)
    }

    private fun failed(why: String): Outcome.Failed {
        prefs.lastAutoNote = why
        return Outcome.Failed(why)
    }

    companion object {
        fun size(bytes: Long): String = when {
            bytes >= 1_048_576 -> String.format(Locale.ENGLISH, "%.1f MB", bytes / 1_048_576.0)
            bytes >= 1024 -> String.format(Locale.ENGLISH, "%d KB", bytes / 1024)
            else -> "$bytes bytes"
        }
    }
}

/**
 * Restoring from a backup folder: the newest full pack in it, then that pack's newest add-on.
 * The rider is asked about clashes once, for the full pack, and the same answer covers both.
 */
class FolderRestore(private val context: Context, private val gateway: TransferGateway) {
    /** The add-on still to bring in after the full pack, and the phone as it was before both. */
    data class Pending(val addOn: Uri?, val before: dev.gdk.bumblebee.snapshot.SnapshotBundle)

    sealed class Opened {
        data class Ready(val result: BringIn, val pending: Pending, val names: List<String>) : Opened()
        data class Failed(val message: String) : Opened()
    }

    suspend fun open(tree: Uri, events: TransferEvents): Opened {
        val folder = BackupFolder(context.contentResolver, tree)
        val entries = try {
            folder.list()
        } catch (error: Exception) {
            return Opened.Failed("Couldn't open that folder (${error.message ?: error.javaClass.simpleName}).")
        }
        val pick = BackupChain.restoreFrom(entries.map { it.name })
            ?: return Opened.Failed("No Bumblebee weekly backups in that folder. To bring in a single pack, use Bring in a pack file.")
        val full = entries.first { it.name == pick.full }
        val addOn = pick.addOn?.let { name -> entries.first { it.name == name } }
        val before = gateway.phoneNow()
        events.step("Opening ${full.name}", null)
        val result = context.contentResolver.openInputStream(full.uri)?.use { gateway.inspect(it, events) }
            ?: return Opened.Failed("Couldn't open ${full.name}")
        return Opened.Ready(result, Pending(addOn?.uri, before), listOfNotNull(full.name, addOn?.name))
    }

    /** Brings in the full pack (already read), then the add-on; returns what both did. */
    suspend fun finish(
        full: dev.gdk.bumblebee.snapshot.SnapshotBundle,
        pending: Pending,
        overwrite: Boolean,
        events: TransferEvents,
    ): List<String> {
        val done = gateway.commit(full, overwrite, events).toMutableList()
        val addOn = pending.addOn ?: return done
        events.step("Opening the weekly add-on", null)
        val read = context.contentResolver.openInputStream(addOn)?.use { gateway.inspect(it, events) }
            ?: error("Couldn't open the weekly add-on")
        val bundle = when (read) {
            is BringIn.Ready -> read.bundle
            // Clashes with what the full pack just added are expected: the add-on is newer.
            is BringIn.Held -> read.bundle
            is BringIn.Failed -> error("The weekly add-on couldn't be read: ${read.message}")
        }
        done += gateway.commit(bundle, overwrite, events, before = pending.before)
        return done
    }
}
