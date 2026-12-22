package dev.gdk.bumblebee.snapshot

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class SnapshotStreamTest {
    private val telemetry = List(500) { i ->
        SnapshotTelemetry(id = i + 1L, rideId = if (i < 300) 7 else 8, ts = i.toLong(), speedKmh = i % 120, odometerKm = 1000 + i,
            tripAKm = i / 10.0, tripBKm = 0.0, fuelBars = if (i % 2 == 0) 4 else null, fuelEconKml = null)
    }
    private val tracks = List(400) { i ->
        SnapshotTrack(id = i + 1L, rideId = if (i < 250) 7 else 8, ts = i.toLong(), lat = 12.9 + i / 1e5, lng = 77.6,
            altitudeM = if (i % 3 == 0) null else 900.0, bearingDeg = 90f, speedMps = null, accuracyM = 4f)
    }

    private val streamed = object : HeavyRows {
        override fun telemetry() = telemetry.iterator().asRowCursor()
        override fun tracks() = tracks.iterator().asRowCursor()
    }

    private fun bundle() = SnapshotBundle(
        rides = listOf(SnapshotRide(id = 7, startTs = 1L), SnapshotRide(id = 8, startTs = 2L)),
        prefs = samplePrefs(),
        heavy = streamed,
    )

    private fun pack(b: SnapshotBundle = bundle()) =
        ByteArrayOutputStream().also { writeSnapshot(it, b, "debug", 1L) }.toByteArray()

    private fun <T> RowCursor<T>.all(): List<T> = use { c -> c.asSequence().toList() }

    @Test
    fun `streamed rows are packed, counted and come back from the spool a row at a time`() {
        val dir = Files.createTempDirectory("spool").toFile()
        try {
            val read = readSnapshot(ByteArrayInputStream(pack()), spoolDir = dir) as SnapshotRead.Ready
            assertEquals(500, read.manifest.counts[SnapshotSections.TELEMETRY])
            assertEquals(400, read.manifest.counts[SnapshotSections.TRACKS])
            assertTrue(read.bundle.telemetry.isEmpty())
            assertEquals(telemetry, read.bundle.telemetryRows().all())
            assertEquals(tracks, read.bundle.trackRows().all())
            // Read twice, the same rows again.
            assertEquals(tracks, read.bundle.heavy!!.tracks().all())
            assertTrue(File(dir, "section-telemetry_samples.json").isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `without a spool folder the rows come back as lists`() {
        val read = readSnapshot(ByteArrayInputStream(pack())) as SnapshotRead.Ready
        assertNull(read.bundle.heavy)
        assertEquals(telemetry, read.bundle.telemetry)
        assertEquals(tracks, read.bundle.tracks)
    }

    @Test
    fun `a pack written row by row reads like one written whole`() {
        val whole = bundle().copy(telemetry = telemetry, tracks = tracks, heavy = null)
        val read = readSnapshot(ByteArrayInputStream(pack(whole))) as SnapshotRead.Ready
        assertEquals(telemetry, read.bundle.telemetry)
        assertEquals(tracks, read.bundle.tracks)
        assertEquals(2, read.manifest.counts[SnapshotSections.RIDES])
    }

    @Test
    fun `rows of a left out ride are dropped`() {
        val kept = streamed.withoutRides(setOf(8L))
        assertTrue(kept.telemetry().all().all { it.rideId == 7L })
        assertEquals(250, kept.tracks().all().size)
    }

    @Test
    fun `listed rows come before streamed ones`() {
        val extra = tracks.first().copy(id = 999)
        val rows = bundle().copy(tracks = listOf(extra)).trackRows().all()
        assertEquals(401, rows.size)
        assertEquals(extra, rows.first())
    }

    @Test
    fun `a broken row in a spooled section is refused before anything is brought in`() {
        val dir = Files.createTempDirectory("spool").toFile()
        try {
            val broken = rewrite(pack(), "track_points.json", """[{"id":1,"rideId":7,"ts":1""".toByteArray())
            val read = readSnapshot(ByteArrayInputStream(broken), spoolDir = dir)
            assertEquals("This file is not a Bumblebee snapshot.", (read as SnapshotRead.Rejected).message)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the row reader keeps braces and quotes inside strings`() {
        val file = File.createTempFile("rows", ".json")
        try {
            file.writeText(""" [ {"a":"x}]\"{","b":[1,{"c":2}]} ,{"a":"y"} ] """)
            val rows = JsonArrayCursor(file) { it }.all()
            assertEquals("x}]\"{", rows[0].getString("a"))
            assertEquals(2, rows[0].getJSONArray("b").getJSONObject(1).getInt("c"))
            assertEquals("y", rows[1].getString("a"))
            file.writeText("[]")
            assertTrue(JsonArrayCursor(file) { it }.all().isEmpty())
        } finally {
            file.delete()
        }
    }

    /** Puts [bytes] in place of entry [name] and fixes the checksum, so only the rows are wrong. */
    private fun rewrite(zipBytes: ByteArray, name: String, bytes: ByteArray): ByteArray {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entries[entry.name] = zip.readBytes()
                entry = zip.nextEntry
            }
        }
        entries[name] = bytes
        val digest = MessageDigest.getInstance("SHA-256")
        SnapshotSections.ORDER.forEach { digest.update(entries.getValue("$it.json")) }
        digest.update(entries.getValue("prefs.json"))
        entries["settings.json"]?.let { digest.update(it) }
        val manifest = JSONObject(String(entries.getValue("manifest.json"), Charsets.UTF_8))
        // Written the way a format 1 pack was: no pack kind, so the checksum covers the entries alone.
        manifest.remove("pack")
        manifest.put("format", 1)
        manifest.put("sha256", digest.digest().joinToString("") { "%02x".format(it) })
        entries["manifest.json"] = manifest.toString().toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (entryName, data) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}

private fun samplePrefs() = SnapshotPrefs(
    bikeMac = null,
    riderName = "RIDER",
    serviceIntervalKm = 0,
    lastServiceOdoKm = null,
    rcExpiry = "",
    insuranceExpiry = "",
    pucExpiry = "",
    mapsNavToCluster = true,
    tankCapacityL = 12f,
    remindersEnabled = true,
    remindDays = 14,
    remindKm = 200,
    pauseWindowMin = 45,
    autoConnect = true,
    skipAutoConnectDate = "",
    crashSensitivity = "NORMAL",
    emergencyContacts = "",
    bloodGroup = "",
    medicalNote = "",
    lastReminderStamp = "",
    widget = SnapshotWidget(null, null, null, "", 0.0, 0.0, "", false, "garage", 0L),
)
