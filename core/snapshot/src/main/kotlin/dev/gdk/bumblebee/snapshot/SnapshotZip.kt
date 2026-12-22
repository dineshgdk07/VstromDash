package dev.gdk.bumblebee.snapshot

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

sealed class SnapshotRead {
    data class Ready(val bundle: SnapshotBundle, val manifest: SnapshotManifest) : SnapshotRead()
    data class Rejected(val message: String, val log: List<String>) : SnapshotRead()
}

fun writeSnapshot(
    out: OutputStream,
    bundle: SnapshotBundle,
    buildType: String,
    exportedAt: Long,
    progress: SnapshotProgress = SnapshotProgress.NONE,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val seen = mutableSetOf<String>()
    val info = bundle.pack
    // An add-on leaves out what its full pack already holds: the heavy rows of its older rides,
    // and the scans already packed.
    val light = info.lightRides
    @Suppress("NAME_SHADOWING")
    val bundle = if (light.isEmpty()) bundle else bundle.copy(
        telemetry = bundle.telemetry.filter { it.rideId !in light },
        tracks = bundle.tracks.filter { it.rideId !in light },
        heavy = bundle.heavy?.withoutRides(light),
    )
    val files = bundle.files.filter { it.relativePath !in info.baseFiles }.sortedBy { it.relativePath }
    var done = 0L
    val total = (SnapshotSections.ORDER.size + 2 + files.size).toLong()
    ZipOutputStream(out).use { zip ->
        fun put(name: String, bytes: ByteArray) {
            if (!seen.add(name)) error("duplicate scan $name")
            digest.update(bytes)
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
        val counts = linkedMapOf<String, Int>()
        for (section in SnapshotSections.ORDER) {
            progress.report("Packing ${SECTION_WORDS[section] ?: section}", done, total)
            val name = "$section.json"
            if (!seen.add(name)) error("duplicate section $name")
            zip.putNextEntry(ZipEntry(name))
            // Written row by row: a pack with a year of 1 Hz rides would not fit in memory as one string.
            val sink = DigestStream(zip, digest)
            val writer = sink.bufferedWriter(Charsets.UTF_8)
            counts[section] = writeSection(section, bundle, writer)
            writer.flush()
            zip.closeEntry()
            done++
        }
        progress.report("Packing settings", done, total)
        put("prefs.json", bundle.prefs.toJson().toString().toByteArray(Charsets.UTF_8))
        put("settings.json", bundle.settings.toJson().toString().toByteArray(Charsets.UTF_8))
        done += 2
        files.forEachIndexed { i, file ->
            progress.report("Packing files ${i + 1} of ${files.size}", done, total)
            put("files/${file.relativePath}", file.bytes)
            done++
        }
        progress.report("Finishing", done, total)
        val packJson = info.toJson()
        digest.update(info.digestText().toByteArray(Charsets.UTF_8))
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        counts[SnapshotSections.PREFS] = 1
        val manifest = JSONObject()
            .put("magic", SnapshotFormat.MAGIC)
            .put("format", SnapshotFormat.FORMAT)
            .put("schema", SnapshotFormat.APP_SCHEMA)
            .put("exportedAt", exportedAt)
            .put("buildType", buildType)
            .put("counts", JSONObject(counts))
            .put("sha256", sha)
            .put("pack", packJson)
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}

/**
 * Reads a snapshot. With [spoolDir], document scans and the telemetry and track sections are
 * written there as they're read rather than kept in memory, so a pack with many scans or a year of
 * rides can't run the phone out of memory; those rows then come through [SnapshotBundle.heavy].
 * The caller clears the folder once the import is done or abandoned.
 */
fun readSnapshot(
    input: InputStream,
    maxUncompressedBytes: Long = MAX_SNAPSHOT_BYTES,
    spoolDir: File? = null,
    /** Cap on the tracks and bike data spooled to [spoolDir]; they never sit in memory. */
    maxSpooledBytes: Long = MAX_SPOOLED_BYTES,
    progress: SnapshotProgress = SnapshotProgress.NONE,
): SnapshotRead {
    val entries = linkedMapOf<String, ByteArray>()
    val spooled = linkedMapOf<String, File>()
    val spooledSections = linkedMapOf<String, File>()
    var used = 0L
    var spooledUsed = 0L
    try {
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                if (!allowedZipName(name)) {
                    return SnapshotRead.Rejected("This file is not a Bumblebee snapshot.", listOf(name))
                }
                progress.report("Reading ${name.removePrefix("files/")}", used, -1)
                if (spoolDir != null && name in STREAMED_ENTRIES) {
                    spoolDir.mkdirs()
                    val file = File(spoolDir, "section-$name")
                    // Years of 1 Hz tracks run to gigabytes as text; they go to disk, so only the
                    // phone's free space limits them.
                    val size = try {
                        file.outputStream().use { copyAtMost(zip, it, maxSpooledBytes - spooledUsed) }
                    } catch (error: java.io.IOException) {
                        if (spoolDir.usableSpace < LOW_SPACE_BYTES) {
                            return SnapshotRead.Rejected(NO_SPACE, listOf(error.message ?: name))
                        }
                        throw error
                    } ?: return SnapshotRead.Rejected("This snapshot is too large to import.", listOf(name))
                    spooledUsed += size
                    spooledSections[name] = file
                } else if (spoolDir != null && name.startsWith("files/")) {
                    spoolDir.mkdirs()
                    val file = File(spoolDir, "scan-${spooled.size}")
                    val size = file.outputStream().use { copyAtMost(zip, it, maxUncompressedBytes - used) }
                        ?: return SnapshotRead.Rejected("This snapshot is too large to import.", listOf(name))
                    used += size
                    spooled[name] = file
                } else {
                    val capped = readAtMost(zip, maxUncompressedBytes - used)
                        ?: return SnapshotRead.Rejected("This snapshot is too large to import.", listOf(name))
                    used += capped.size
                    entries[name] = capped
                }
                entry = zip.nextEntry
            }
        }
    } catch (error: Exception) {
        return SnapshotRead.Rejected("This file is not a Bumblebee snapshot.", listOf(error.message ?: "zip"))
    }
    val fileNames = (entries.keys.filter { it.startsWith("files/") } + spooled.keys).toSortedSet()
    val required = SnapshotSections.ORDER.map { "$it.json" } + "prefs.json" + "manifest.json"
    val missing = required.filter { it !in entries && it !in spooledSections }
    if (missing.isNotEmpty()) {
        return SnapshotRead.Rejected("This file is not a Bumblebee snapshot.", missing)
    }
    progress.report("Checking the checksum", 0, 1)
    val digest = MessageDigest.getInstance("SHA-256")
    fun digestFile(file: File) = file.inputStream().use { s ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    SnapshotSections.ORDER.forEach { section ->
        val name = "$section.json"
        val inMemory = entries[name]
        if (inMemory != null) digest.update(inMemory) else digestFile(spooledSections.getValue(name))
    }
    digest.update(entries.getValue("prefs.json"))
    entries["settings.json"]?.let { digest.update(it) }
    for (name in fileNames) {
        val inMemory = entries[name]
        if (inMemory != null) digest.update(inMemory) else digestFile(spooled.getValue(name))
    }
    val manifestJson = try {
        JSONObject(String(entries.getValue("manifest.json"), Charsets.UTF_8))
    } catch (error: Exception) {
        return SnapshotRead.Rejected("This file is not a Bumblebee snapshot.", listOf(error.message ?: "manifest"))
    }
    // Packs from format 2 on say whether they're full or an add-on, under the checksum too.
    val packJson = manifestJson.optJSONObject("pack")
    val pack = try {
        packJson?.toPackInfo() ?: PackInfo()
    } catch (error: Exception) {
        return SnapshotRead.Rejected("This file is not a Bumblebee snapshot.", listOf(error.message ?: "pack"))
    }
    if (packJson != null) digest.update(pack.digestText().toByteArray(Charsets.UTF_8))
    val sha = digest.digest().joinToString("") { "%02x".format(it) }
    val counts = manifestJson.getJSONObject("counts")
    val countMap = counts.keys().asSequence().associateWith { counts.getInt(it) }
    val manifest = SnapshotManifest(
        magic = manifestJson.getString("magic"),
        format = manifestJson.getInt("format"),
        schema = manifestJson.getInt("schema"),
        exportedAt = manifestJson.getLong("exportedAt"),
        buildType = manifestJson.getString("buildType"),
        counts = countMap,
        sha256 = manifestJson.getString("sha256"),
        pack = pack,
    )
    if (manifest.sha256 != sha) {
        return SnapshotRead.Rejected("The file is damaged. The checksum does not match.", emptyList())
    }
    progress.report("Checking counts and version", 0, 1)
    val actual = try {
        sectionCountsFrom(entries, spooledSections) + (SnapshotSections.PREFS to 1)
    } catch (error: Exception) {
        return SnapshotRead.Rejected("This file is not a Bumblebee snapshot.", listOf(error.message ?: "rows"))
    }
    when (val verdict = inspectManifest(manifest, sha, actual)) {
        is SnapshotVerdict.Rejected -> return SnapshotRead.Rejected(verdict.message, verdict.log)
        SnapshotVerdict.Ok -> Unit
    }
    val bundle = parseBundle(entries, spooledSections).let { b ->
        b.copy(
            files = b.files + spooled.map { (name, file) -> SnapshotFile.lazy(name.removePrefix("files/")) { file.readBytes() } },
            pack = pack,
        )
    }
    val named = fileNames
    val wanted = (bundle.documents.mapNotNull { it.filePath } + bundle.services.mapNotNull { it.filePath })
        .filter { it.isNotBlank() }
    // An add-on's older papers keep their scans in the full pack.
    val absent = wanted.filter { it !in named && it.removePrefix("files/") !in pack.baseFiles }
    if (absent.isNotEmpty()) {
        return SnapshotRead.Rejected("A paper is missing its scan.", absent)
    }
    return SnapshotRead.Ready(bundle, manifest)
}

const val MAX_SNAPSHOT_BYTES = 512L * 1024 * 1024

/** Spooled tracks and bike data: a sanity cap only; free space is the real limit. */
const val MAX_SPOOLED_BYTES = 64L * 1024 * 1024 * 1024

private const val LOW_SPACE_BYTES = 64L * 1024 * 1024

const val NO_SPACE = "There isn't enough free space on this phone to bring this pack in. Free some space and try again."

/** The pack's kind and links as one fixed line, so the checksum doesn't depend on JSON key order. */
private fun PackInfo.digestText(): String =
    "pack|$kind|${chainId.orEmpty()}|${baseExportedAt ?: ""}|${lightRides.sorted().joinToString(",")}|${baseFiles.sorted().joinToString(",")}"

private fun PackInfo.toJson(): JSONObject = JSONObject()
    .put("kind", kind)
    .put("chainId", chainId ?: JSONObject.NULL)
    .put("baseExportedAt", baseExportedAt ?: JSONObject.NULL)
    .put("lightRides", JSONArray(lightRides.sorted()))
    .put("baseFiles", JSONArray(baseFiles.sorted()))

private fun JSONObject.toPackInfo(): PackInfo {
    val kind = getString("kind")
    require(kind == PackInfo.KIND_FULL || kind == PackInfo.KIND_ADDON) { "pack kind $kind" }
    val light = optJSONArray("lightRides") ?: JSONArray()
    val files = optJSONArray("baseFiles") ?: JSONArray()
    return PackInfo(
        kind = kind,
        chainId = if (isNull("chainId")) null else getString("chainId"),
        baseExportedAt = if (isNull("baseExportedAt")) null else getLong("baseExportedAt"),
        lightRides = (0 until light.length()).mapTo(HashSet()) { light.getLong(it) },
        baseFiles = (0 until files.length()).mapTo(HashSet()) { files.getString(it) },
    )
}

/** Copies at most [max] bytes; returns how many, or null when there were more. */
private fun copyAtMost(input: InputStream, out: OutputStream, max: Long): Long? {
    if (max < 0) return null
    val chunk = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(chunk)
        if (read < 0) break
        total += read
        if (total > max) return null
        out.write(chunk, 0, read)
    }
    return total
}

private fun readAtMost(input: InputStream, max: Long): ByteArray? {
    if (max < 0) return null
    val out = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    var total = 0L
    while (true) {
        val read = input.read(chunk)
        if (read < 0) break
        total += read
        if (total > max) return null
        out.write(chunk, 0, read)
    }
    return out.toByteArray()
}

private fun allowedZipName(name: String): Boolean {
    if (name.startsWith("/") || name.contains('\\') || name.split('/').any { it == ".." }) return false
    if (name == "manifest.json" || name == "prefs.json" || name == "settings.json") return true
    if (name.endsWith(".json") && name.removeSuffix(".json") in SnapshotSections.ORDER) return true
    return name.startsWith("files/") && name.removePrefix("files/").isNotEmpty()
}

/** Passes bytes on to the zip and the checksum; closing it leaves the zip open. */
private class DigestStream(private val out: OutputStream, private val digest: MessageDigest) : OutputStream() {
    override fun write(b: Int) {
        out.write(b)
        digest.update(b.toByte())
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        digest.update(b, off, len)
    }

    override fun flush() = out.flush()

    override fun close() = flush()
}

/** Writes one section as a JSON array, a row at a time, and returns how many rows went in. */
private fun writeSection(section: String, bundle: SnapshotBundle, out: java.io.Writer): Int {
    var count = 0
    out.write("[")
    fun <T> rows(items: Iterator<T>, json: (T) -> JSONObject) {
        for (item in items) {
            if (count > 0) out.write(",")
            out.write(json(item).toString())
            count++
        }
    }
    when (section) {
        SnapshotSections.RIDES -> rows(bundle.rides.iterator()) { it.toJson() }
        SnapshotSections.SEGMENTS -> rows(bundle.segments.iterator()) { it.toJson() }
        SnapshotSections.TELEMETRY -> bundle.telemetryRows().use { rows(it) { row -> row.toJson() } }
        SnapshotSections.TRACKS -> bundle.trackRows().use { rows(it) { row -> row.toJson() } }
        SnapshotSections.FUEL -> rows(bundle.fuel.iterator()) { it.toJson() }
        SnapshotSections.ROLLUPS -> rows(bundle.rollups.iterator()) { it.toJson() }
        SnapshotSections.CALIBRATION -> rows(bundle.calibration.iterator()) { it.toJson() }
        SnapshotSections.SERVICE -> rows(bundle.services.iterator()) { it.toJson() }
        SnapshotSections.DOCUMENTS -> rows(bundle.documents.iterator()) { it.toJson() }
        SnapshotSections.PLANS -> rows(bundle.plans.iterator()) { it.toJson() }
    }
    out.write("]")
    return count
}

/** Sections big enough to be spooled to disk and read back a row at a time. */
private val STREAMED_ENTRIES = setOf("${SnapshotSections.TELEMETRY}.json", "${SnapshotSections.TRACKS}.json")

/**
 * Counts each section's rows. A spooled section is read through once, every row decoded, so a
 * broken row is caught here rather than halfway through bringing the pack in.
 */
private fun sectionCountsFrom(entries: Map<String, ByteArray>, spooled: Map<String, File>): Map<String, Int> =
    SnapshotSections.ORDER.associateWith { section ->
        val name = "$section.json"
        val file = spooled[name]
        when {
            file == null -> JSONArray(String(entries.getValue(name), Charsets.UTF_8)).length()
            section == SnapshotSections.TELEMETRY -> countRows(JsonArrayCursor(file) { it.toTelemetry() })
            else -> countRows(JsonArrayCursor(file) { it.toTrack() })
        }
    }

private fun countRows(cursor: RowCursor<*>): Int = cursor.use {
    var n = 0
    while (it.hasNext()) {
        it.next()
        n++
    }
    n
}

/** Spooled telemetry and track sections, decoded a row at a time each time they're read. */
private class SpooledRows(private val telemetryFile: File, private val tracksFile: File) : HeavyRows {
    override fun telemetry(): RowCursor<SnapshotTelemetry> = JsonArrayCursor(telemetryFile) { it.toTelemetry() }
    override fun tracks(): RowCursor<SnapshotTrack> = JsonArrayCursor(tracksFile) { it.toTrack() }
}

/**
 * Reads a file holding one JSON array of objects, one element at a time. Only the current
 * element is held, as text, while it's decoded.
 */
internal class JsonArrayCursor<T>(file: File, private val decode: (JSONObject) -> T) : RowCursor<T> {
    private val reader = file.bufferedReader(Charsets.UTF_8)
    private var started = false
    private var finished = false
    private var pending: String? = null

    override fun hasNext(): Boolean {
        if (pending == null && !finished) pending = nextElement()
        return pending != null
    }

    override fun next(): T {
        if (!hasNext()) throw NoSuchElementException()
        val text = pending!!
        pending = null
        return decode(JSONObject(text))
    }

    override fun close() = reader.close()

    private fun read(): Int = reader.read()

    private fun nonBlank(): Int {
        while (true) {
            val c = read()
            if (c < 0 || !Character.isWhitespace(c)) return c
        }
    }

    private fun nextElement(): String? {
        if (!started) {
            started = true
            if (nonBlank() != '['.code) error("a row section is not a list")
            val first = nonBlank()
            if (first == ']'.code) return end()
            return element(first)
        }
        return when (nonBlank()) {
            ','.code -> element(nonBlank())
            ']'.code -> end()
            else -> error("a row section is broken")
        }
    }

    private fun end(): String? {
        finished = true
        if (nonBlank() >= 0) error("a row section has text after its end")
        return null
    }

    /** One object, from its opening brace to the matching closing one. */
    private fun element(first: Int): String {
        if (first != '{'.code) error("a row is not an object")
        val text = StringBuilder().append('{')
        var depth = 1
        var inString = false
        var escaped = false
        while (depth > 0) {
            val c = read()
            if (c < 0) error("a row section ends partway through a row")
            val ch = c.toChar()
            text.append(ch)
            when {
                escaped -> escaped = false
                inString && ch == '\\' -> escaped = true
                ch == '"' -> inString = !inString
                inString -> Unit
                ch == '{' || ch == '[' -> depth++
                ch == '}' || ch == ']' -> depth--
            }
        }
        return text.toString()
    }
}

private fun parseBundle(entries: Map<String, ByteArray>, spooled: Map<String, File>): SnapshotBundle {
    fun array(section: String) = entries["$section.json"]
        ?.let { JSONArray(String(it, Charsets.UTF_8)) }
        ?: JSONArray()
    val telemetryFile = spooled["${SnapshotSections.TELEMETRY}.json"]
    val tracksFile = spooled["${SnapshotSections.TRACKS}.json"]
    val files = entries.filterKeys { it.startsWith("files/") }.map { (name, bytes) ->
        SnapshotFile(name.removePrefix("files/"), bytes)
    }
    return SnapshotBundle(
        rides = array(SnapshotSections.RIDES).objects().map { it.toRide() },
        segments = array(SnapshotSections.SEGMENTS).objects().map { it.toSegment() },
        telemetry = array(SnapshotSections.TELEMETRY).objects().map { it.toTelemetry() },
        tracks = array(SnapshotSections.TRACKS).objects().map { it.toTrack() },
        fuel = array(SnapshotSections.FUEL).objects().map { it.toFuel() },
        rollups = array(SnapshotSections.ROLLUPS).objects().map { it.toRollup() },
        calibration = array(SnapshotSections.CALIBRATION).objects().map { it.toCalibration() },
        services = array(SnapshotSections.SERVICE).objects().map { it.toService() },
        documents = array(SnapshotSections.DOCUMENTS).objects().map { it.toDocument() },
        plans = array(SnapshotSections.PLANS).objects().map { it.toPlan() },
        prefs = JSONObject(String(entries.getValue("prefs.json"), Charsets.UTF_8)).toPrefs(),
        files = files,
        settings = entries["settings.json"]?.let { JSONObject(String(it, Charsets.UTF_8)).toSettings() } ?: SnapshotSettings(),
        heavy = if (telemetryFile != null && tracksFile != null) SpooledRows(telemetryFile, tracksFile) else null,
    )
}

/** Each value tagged with its type, so an Int comes back an Int and not a Long. */
private fun SnapshotSettings.toJson(): JSONObject {
    val out = JSONObject()
    for ((store, values) in stores.toSortedMap()) {
        val o = JSONObject()
        for ((key, value) in values.toSortedMap()) {
            val (t, v) = when (value) {
                is String -> "s" to value
                is Boolean -> "b" to value
                is Int -> "i" to value
                is Long -> "l" to value
                is Float -> if (value.isFinite()) "f" to value.toDouble() else continue
                is Set<*> -> "ss" to JSONArray(value.filterIsInstance<String>().sorted())
                else -> continue
            }
            o.put(key, JSONObject().put("t", t).put("v", v))
        }
        out.put(store, o)
    }
    return out
}

private fun JSONObject.toSettings(): SnapshotSettings {
    val stores = mutableMapOf<String, Map<String, Any>>()
    for (store in keys()) {
        val o = getJSONObject(store)
        val values = mutableMapOf<String, Any>()
        for (key in o.keys()) {
            val e = o.getJSONObject(key)
            values[key] = when (e.getString("t")) {
                "s" -> e.getString("v")
                "b" -> e.getBoolean("v")
                "i" -> e.getInt("v")
                "l" -> e.getLong("v")
                "f" -> e.getDouble("v").toFloat()
                "ss" -> e.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                else -> continue
            }
        }
        stores[store] = values
    }
    return SnapshotSettings(stores)
}

/** Plain words for each section, for progress. */
private val SECTION_WORDS = mapOf(
    SnapshotSections.RIDES to "rides",
    SnapshotSections.SEGMENTS to "ride segments",
    SnapshotSections.TELEMETRY to "bike data",
    SnapshotSections.TRACKS to "GPS tracks",
    SnapshotSections.FUEL to "fuel log",
    SnapshotSections.ROLLUPS to "daily totals",
    SnapshotSections.CALIBRATION to "calibration",
    SnapshotSections.SERVICE to "service log",
    SnapshotSections.DOCUMENTS to "garage papers",
    SnapshotSections.PLANS to "maintenance plans",
)

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

private fun JSONObject.putNullable(key: String, value: Any?) = put(key, finite(value) ?: JSONObject.NULL)

/**
 * A number JSON can hold: NaN and infinity (an average over a zero-length ride, say) would make
 * the whole export fail, so they're written as null and read back as nothing or 0.
 */
private fun finite(value: Any?): Any? = when (value) {
    is Double -> value.takeIf { it.isFinite() }
    is Float -> value.takeIf { it.isFinite() }
    else -> value
}

private fun JSONObject.putNum(key: String, value: Double) = put(key, finite(value) ?: JSONObject.NULL)

private fun JSONObject.num(key: String): Double = if (isNull(key)) 0.0 else getDouble(key)

private fun JSONObject.str(key: String): String? = if (isNull(key)) null else getString(key)

private fun JSONObject.intOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)

private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)

private fun JSONObject.dblOrNull(key: String): Double? = if (isNull(key)) null else getDouble(key)

private fun JSONObject.fltOrNull(key: String): Float? = if (isNull(key)) null else getDouble(key).toFloat()

private fun SnapshotRide.toJson() = JSONObject()
    .put("id", id)
    .put("startTs", startTs)
    .putNullable("endTs", endTs)
    .putNullable("odoStartKm", odoStartKm)
    .putNullable("odoEndKm", odoEndKm)
    .putNum("gpsDistanceM", gpsDistanceM)
    .put("movingSec", movingSec)
    .put("idleSec", idleSec)
    .put("maxSpeedKmh", maxSpeedKmh)
    .putNum("avgMovingSpeedKmh", avgMovingSpeedKmh)
    .putNullable("fuelBarsStart", fuelBarsStart)
    .putNullable("fuelBarsEnd", fuelBarsEnd)
    .putNullable("speedHistogramJson", speedHistogramJson)
    .putNullable("name", name)
    .putNullable("tags", tags)
    .putNullable("mergedIntoId", mergedIntoId)
    .putNullable("remoteId", remoteId)
    .putNullable("syncedAt", syncedAt)
    .put("isDemo", isDemo)
    .put("gpsOnly", gpsOnly)
    .put("rideState", rideState)
    .putNullable("pausedAt", pausedAt)
    .putNullable("startPlace", startPlace)
    .putNullable("endPlace", endPlace)
    .putNullable("weatherTempC", weatherTempC)
    .putNullable("weatherCode", weatherCode)
    .putNullable("climbM", climbM)

private fun JSONObject.toRide() = SnapshotRide(
    id = getLong("id"),
    startTs = getLong("startTs"),
    endTs = longOrNull("endTs"),
    odoStartKm = intOrNull("odoStartKm"),
    odoEndKm = intOrNull("odoEndKm"),
    gpsDistanceM = num("gpsDistanceM"),
    movingSec = getInt("movingSec"),
    idleSec = getInt("idleSec"),
    maxSpeedKmh = getInt("maxSpeedKmh"),
    avgMovingSpeedKmh = num("avgMovingSpeedKmh"),
    fuelBarsStart = intOrNull("fuelBarsStart"),
    fuelBarsEnd = intOrNull("fuelBarsEnd"),
    speedHistogramJson = str("speedHistogramJson"),
    name = str("name"),
    tags = str("tags"),
    mergedIntoId = longOrNull("mergedIntoId"),
    remoteId = str("remoteId"),
    syncedAt = longOrNull("syncedAt"),
    isDemo = getBoolean("isDemo"),
    gpsOnly = getBoolean("gpsOnly"),
    rideState = getString("rideState"),
    pausedAt = longOrNull("pausedAt"),
    startPlace = str("startPlace"),
    endPlace = str("endPlace"),
    weatherTempC = dblOrNull("weatherTempC"),
    weatherCode = intOrNull("weatherCode"),
    climbM = dblOrNull("climbM"),
)

private fun SnapshotSegment.toJson() = JSONObject()
    .put("id", id)
    .put("rideId", rideId)
    .put("startTs", startTs)
    .putNullable("endTs", endTs)
    .putNullable("odoStartKm", odoStartKm)
    .putNullable("odoEndKm", odoEndKm)

private fun JSONObject.toSegment() = SnapshotSegment(
    id = getLong("id"),
    rideId = getLong("rideId"),
    startTs = getLong("startTs"),
    endTs = longOrNull("endTs"),
    odoStartKm = intOrNull("odoStartKm"),
    odoEndKm = intOrNull("odoEndKm"),
)

private fun SnapshotTelemetry.toJson() = JSONObject()
    .put("id", id)
    .put("rideId", rideId)
    .put("ts", ts)
    .put("speedKmh", speedKmh)
    .put("odometerKm", odometerKm)
    .putNum("tripAKm", tripAKm)
    .putNum("tripBKm", tripBKm)
    .putNullable("fuelBars", fuelBars)
    .putNullable("fuelEconKml", fuelEconKml)

private fun JSONObject.toTelemetry() = SnapshotTelemetry(
    id = getLong("id"),
    rideId = getLong("rideId"),
    ts = getLong("ts"),
    speedKmh = getInt("speedKmh"),
    odometerKm = getInt("odometerKm"),
    tripAKm = num("tripAKm"),
    tripBKm = num("tripBKm"),
    fuelBars = intOrNull("fuelBars"),
    fuelEconKml = dblOrNull("fuelEconKml"),
)

private fun SnapshotTrack.toJson() = JSONObject()
    .put("id", id)
    .put("rideId", rideId)
    .put("ts", ts)
    .putNum("lat", lat)
    .putNum("lng", lng)
    .putNullable("altitudeM", altitudeM)
    .putNullable("bearingDeg", bearingDeg)
    .putNullable("speedMps", speedMps)
    .putNullable("accuracyM", accuracyM)

private fun JSONObject.toTrack() = SnapshotTrack(
    id = getLong("id"),
    rideId = getLong("rideId"),
    ts = getLong("ts"),
    lat = num("lat"),
    lng = num("lng"),
    altitudeM = dblOrNull("altitudeM"),
    bearingDeg = fltOrNull("bearingDeg"),
    speedMps = fltOrNull("speedMps"),
    accuracyM = fltOrNull("accuracyM"),
)

private fun SnapshotFuel.toJson() = JSONObject()
    .put("id", id)
    .put("ts", ts)
    .putNullable("rideId", rideId)
    .put("odometerKm", odometerKm)
    .put("barsBefore", barsBefore)
    .put("barsAfter", barsAfter)
    .put("type", type)
    .put("source", source)
    .putNullable("litres", litres)
    .putNullable("cost", cost)
    .putNullable("note", note)
    .putNullable("lat", lat)
    .putNullable("lng", lng)
    .putNullable("remoteId", remoteId)
    .putNullable("syncedAt", syncedAt)
    .put("isFullTank", isFullTank)
    .putNullable("pricePerLitre", pricePerLitre)
    .put("outlierConfirmed", outlierConfirmed)

private fun JSONObject.toFuel() = SnapshotFuel(
    id = getLong("id"),
    ts = getLong("ts"),
    rideId = longOrNull("rideId"),
    odometerKm = getInt("odometerKm"),
    barsBefore = getInt("barsBefore"),
    barsAfter = getInt("barsAfter"),
    type = getString("type"),
    source = getString("source"),
    litres = dblOrNull("litres"),
    cost = dblOrNull("cost"),
    note = str("note"),
    lat = dblOrNull("lat"),
    lng = dblOrNull("lng"),
    remoteId = str("remoteId"),
    syncedAt = longOrNull("syncedAt"),
    isFullTank = getBoolean("isFullTank"),
    pricePerLitre = dblOrNull("pricePerLitre"),
    outlierConfirmed = getBoolean("outlierConfirmed"),
)

private fun SnapshotRollup.toJson() = JSONObject()
    .put("date", date)
    .putNum("km", km)
    .put("rides", rides)
    .put("movingSec", movingSec)
    .put("maxSpeedKmh", maxSpeedKmh)
    .put("fuelBarsUsed", fuelBarsUsed)

private fun JSONObject.toRollup() = SnapshotRollup(
    date = getString("date"),
    km = num("km"),
    rides = getInt("rides"),
    movingSec = getInt("movingSec"),
    maxSpeedKmh = getInt("maxSpeedKmh"),
    fuelBarsUsed = getInt("fuelBarsUsed"),
)

private fun SnapshotCalibration.toJson() = JSONObject().put("key", key).put("value", value)

private fun JSONObject.toCalibration() = SnapshotCalibration(getString("key"), getString("value"))

private fun SnapshotService.toJson() = JSONObject()
    .put("id", id)
    .put("ts", ts)
    .put("odometerKm", odometerKm)
    .put("item", item)
    .putNullable("rupees", rupees)
    .putNullable("note", note)
    .putNullable("shop", shop)
    .putNullable("planId", planId)
    .putNullable("filePath", filePath)

private fun JSONObject.toService() = SnapshotService(
    id = getLong("id"),
    ts = getLong("ts"),
    odometerKm = getInt("odometerKm"),
    item = getString("item"),
    rupees = dblOrNull("rupees"),
    note = str("note"),
    shop = str("shop"),
    planId = longOrNull("planId"),
    filePath = str("filePath"),
)

private fun SnapshotDocument.toJson() = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("kind", kind)
    .putNullable("expiryIso", expiryIso)
    .putNullable("number", number)
    .putNullable("filePath", filePath)
    .putNullable("mime", mime)
    .putNullable("note", note)
    .put("createdTs", createdTs)

private fun JSONObject.toDocument() = SnapshotDocument(
    id = getLong("id"),
    title = getString("title"),
    kind = getString("kind"),
    expiryIso = str("expiryIso"),
    number = str("number"),
    filePath = str("filePath"),
    mime = str("mime"),
    note = str("note"),
    createdTs = getLong("createdTs"),
)

private fun SnapshotPlan.toJson() = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("kind", kind)
    .putNullable("intervalKm", intervalKm)
    .putNullable("lastDoneOdoKm", lastDoneOdoKm)
    .putNullable("intervalDays", intervalDays)
    .putNullable("lastDoneOnIso", lastDoneOnIso)
    .putNullable("dueOnIso", dueOnIso)
    .put("active", active)
    .put("createdTs", createdTs)

private fun JSONObject.toPlan() = SnapshotPlan(
    id = getLong("id"),
    title = getString("title"),
    kind = getString("kind"),
    intervalKm = intOrNull("intervalKm"),
    lastDoneOdoKm = intOrNull("lastDoneOdoKm"),
    intervalDays = intOrNull("intervalDays"),
    lastDoneOnIso = str("lastDoneOnIso"),
    dueOnIso = str("dueOnIso"),
    active = getBoolean("active"),
    createdTs = getLong("createdTs"),
)

private fun SnapshotPrefs.toJson() = JSONObject()
    .putNullable("bikeMac", bikeMac)
    .put("riderName", riderName)
    .put("serviceIntervalKm", serviceIntervalKm)
    .putNullable("lastServiceOdoKm", lastServiceOdoKm)
    .put("rcExpiry", rcExpiry)
    .put("insuranceExpiry", insuranceExpiry)
    .put("pucExpiry", pucExpiry)
    .put("mapsNavToCluster", mapsNavToCluster)
    .putNum("tankCapacityL", tankCapacityL.toDouble())
    .put("remindersEnabled", remindersEnabled)
    .put("remindDays", remindDays)
    .put("remindKm", remindKm)
    .put("pauseWindowMin", pauseWindowMin)
    .put("autoConnect", autoConnect)
    .put("skipAutoConnectDate", skipAutoConnectDate)
    .put("crashSensitivity", crashSensitivity)
    .put("emergencyContacts", emergencyContacts)
    .put("bloodGroup", bloodGroup)
    .put("medicalNote", medicalNote)
    .put("lastReminderStamp", lastReminderStamp)
    .put("widget", widget.toJson())

private fun SnapshotWidget.toJson() = JSONObject()
    .putNullable("fuelBars", fuelBars)
    .putNullable("rangeKm", rangeKm)
    .putNullable("serviceDueKm", serviceDueKm)
    .put("alert", alert)
    .putNum("todayKm", todayKm)
    .putNum("lastRideKm", lastRideKm)
    .put("lastRideLabel", lastRideLabel)
    .put("linked", linked)
    .put("open", open)
    .put("atMs", atMs)

private fun JSONObject.toPrefs() = SnapshotPrefs(
    bikeMac = str("bikeMac"),
    riderName = getString("riderName"),
    serviceIntervalKm = getInt("serviceIntervalKm"),
    lastServiceOdoKm = intOrNull("lastServiceOdoKm"),
    rcExpiry = getString("rcExpiry"),
    insuranceExpiry = getString("insuranceExpiry"),
    pucExpiry = getString("pucExpiry"),
    mapsNavToCluster = getBoolean("mapsNavToCluster"),
    tankCapacityL = num("tankCapacityL").toFloat(),
    remindersEnabled = getBoolean("remindersEnabled"),
    remindDays = getInt("remindDays"),
    remindKm = getInt("remindKm"),
    pauseWindowMin = getInt("pauseWindowMin"),
    autoConnect = getBoolean("autoConnect"),
    skipAutoConnectDate = getString("skipAutoConnectDate"),
    crashSensitivity = getString("crashSensitivity"),
    emergencyContacts = getString("emergencyContacts"),
    bloodGroup = getString("bloodGroup"),
    medicalNote = getString("medicalNote"),
    lastReminderStamp = getString("lastReminderStamp"),
    widget = getJSONObject("widget").toWidget(),
)

private fun JSONObject.toWidget() = SnapshotWidget(
    fuelBars = intOrNull("fuelBars"),
    rangeKm = intOrNull("rangeKm"),
    serviceDueKm = intOrNull("serviceDueKm"),
    alert = getString("alert"),
    todayKm = num("todayKm"),
    lastRideKm = num("lastRideKm"),
    lastRideLabel = getString("lastRideLabel"),
    linked = getBoolean("linked"),
    open = getString("open"),
    atMs = getLong("atMs"),
)
