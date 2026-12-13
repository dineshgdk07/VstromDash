package dev.gdk.bumblebee.dev

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One saved crash: when it happened, the error's first line, and the whole report. */
data class CrashEntry(val ts: Long, val title: String, val text: String)

/**
 * Crashes kept on the phone, in the app's private files. Nothing is sent anywhere: the rider
 * reads them in Advanced and shares them only if they choose to. Only the error and the stack
 * trace are written, with the app and phone versions, so no ride, place or contact data.
 */
class CrashLog(private val dir: File, private val header: () -> String = { "" }) {

    /** Writes the crash to its own file and drops the oldest past [KEEP]. Never throws. */
    fun record(thread: String, error: Throwable, ts: Long = System.currentTimeMillis()) {
        runCatching {
            dir.mkdirs()
            val text = buildString {
                appendLine("Crash at ${stamp(ts)} on thread $thread")
                header().takeIf { it.isNotBlank() }?.let { appendLine(it.trimEnd()) }
                appendLine()
                append(error.stackTraceToString())
            }.take(MAX_CHARS)
            File(dir, "$PREFIX$ts$SUFFIX").writeText(text)
            files().drop(KEEP).forEach { it.delete() }
        }
    }

    /** Newest first. */
    fun entries(): List<CrashEntry> = files().mapNotNull { f ->
        val ts = f.name.removePrefix(PREFIX).removeSuffix(SUFFIX).toLongOrNull() ?: return@mapNotNull null
        val text = runCatching { f.readText() }.getOrNull() ?: return@mapNotNull null
        CrashEntry(ts, titleOf(text), text)
    }

    /** Every saved crash, newest first, as one plain text for the share sheet. */
    fun shareText(): String = entries().joinToString("\n\n----------\n\n") { it.text }

    fun clear() {
        files().forEach { it.delete() }
    }

    private fun files(): List<File> =
        (dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) } ?: emptyArray())
            .sortedByDescending { it.name.removePrefix(PREFIX).removeSuffix(SUFFIX).toLongOrNull() ?: 0L }

    companion object {
        const val KEEP = 10
        /** Keeps one report well inside what the share sheet can carry. */
        const val MAX_CHARS = 16_000
        private const val PREFIX = "crash-"
        private const val SUFFIX = ".txt"
        private val stampFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        private fun stamp(ts: Long) = stampFmt.format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))

        /** The exception line, as "IllegalStateException: no ride". */
        internal fun titleOf(text: String): String {
            val line = text.lineSequence().dropWhile { it.isNotBlank() }.firstOrNull { it.isNotBlank() } ?: return "Crash"
            val (type, message) = line.split(": ", limit = 2).let { it[0] to it.getOrNull(1) }
            val short = type.substringAfterLast('.')
            return (if (message.isNullOrBlank()) short else "$short: $message").take(120)
        }

        /**
         * Saves any crash before the app closes, then lets Android handle it as before, so the
         * app still closes the usual way.
         */
        fun install(log: CrashLog) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                log.record(thread.name, error)
                previous?.uncaughtException(thread, error)
            }
        }
    }
}
