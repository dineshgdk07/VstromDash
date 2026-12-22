package dev.gdk.bumblebee.data.local

import androidx.test.core.app.ApplicationProvider
import dev.gdk.bumblebee.snapshot.PackInfo
import dev.gdk.bumblebee.snapshot.SnapshotBundle
import dev.gdk.bumblebee.snapshot.SnapshotRead
import dev.gdk.bumblebee.snapshot.readSnapshot
import dev.gdk.bumblebee.snapshot.writeSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** A full pack, then a weekly add-on with only what changed, brought back in that order. */
@RunWith(RobolectricTestRunner::class)
class SnapshotChainTest {

    private lateinit var phone: BumblebeeDb
    private lateinit var phoneGarage: File
    private lateinit var fresh: BumblebeeDb
    private lateinit var freshGarage: File

    @Before
    fun setUp() {
        phone = BumblebeeDb.inMemory(ApplicationProvider.getApplicationContext())
        phoneGarage = File(createTempDir(), "garage").apply { mkdirs() }
        fresh = BumblebeeDb.inMemory(ApplicationProvider.getApplicationContext())
        freshGarage = File(createTempDir(), "garage").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        phone.close()
        fresh.close()
    }

    private suspend fun ride(db: BumblebeeDb, startTs: Long, points: Int, name: String? = null): Long {
        val id = db.rideDao().insert(RideEntity(startTs = startTs, endTs = startTs + points * 1000L, name = name, rideState = RIDE_FINISHED))
        db.trackDao().insertAll(List(points) { s -> TrackPointEntity(rideId = id, ts = startTs + s * 1000L, lat = 12.7 + s * 1e-4, lng = 77.8, altitudeM = null, bearingDeg = null, speedMps = 10f, accuracyM = 5f) })
        db.telemetryDao().insertAll(List(points / 5) { s -> TelemetrySampleEntity(rideId = id, ts = startTs + s * 5000L, speedKmh = 40, odometerKm = 1000, tripAKm = 0.0, tripBKm = 0.0, fuelBars = 5, fuelEconKml = null) })
        return id
    }

    private fun pack(bundle: SnapshotBundle): SnapshotBundle {
        val bytes = ByteArrayOutputStream().also { writeSnapshot(it, bundle, "debug", 1L) }.toByteArray()
        val spool = File(createTempDir(), "spool")
        return (readSnapshot(ByteArrayInputStream(bytes), spoolDir = spool) as SnapshotRead.Ready).bundle
    }

    private fun sizeOf(bundle: SnapshotBundle): Int =
        ByteArrayOutputStream().also { writeSnapshot(it, bundle, "debug", 1L) }.size()

    @Test
    fun `full pack then add-on gives the newest rides, names and every track`() = runTest {
        val scan = File(phoneGarage, "rc.jpg").apply { writeBytes("rc-scan".toByteArray()) }
        phone.documentDao().insert(BikeDocumentEntity(title = "RC", kind = "RC", expiryIso = "2027-01-01", filePath = scan.absolutePath, createdTs = 1L))
        val first = ride(phone, startTs = 1_000_000L, points = 900)
        val archive = SnapshotArchive(phone, phoneGarage)

        // Sunday: the full pack.
        val baseBundle = archive.capture().bundle.copy(pack = PackInfo(PackInfo.KIND_FULL, "chain-1", 5L))
        val full = pack(baseBundle)
        val baseRides = baseBundle.rides.map { it.id }.toSet()
        val baseFiles = baseBundle.files.map { it.relativePath }.toSet()

        // The week: a rename, a renewed paper, a new ride.
        phone.rideDao().update(phone.rideDao().byId(first)!!.copy(name = "Hosur loop"))
        val doc = phone.documentDao().all().single()
        phone.documentDao().update(doc.copy(expiryIso = "2028-01-01"))
        val second = ride(phone, startTs = 9_000_000L, points = 600)

        // Next Sunday: the add-on, without what the full pack holds.
        val addOnBundle = archive.capture().bundle.copy(
            pack = PackInfo(PackInfo.KIND_ADDON, "chain-1", 5L, lightRides = baseRides, baseFiles = baseFiles),
        )
        assertTrue("the add-on is much smaller", sizeOf(addOnBundle) < sizeOf(archive.capture().bundle) * 3 / 4)
        val addOn = pack(addOnBundle)
        assertTrue(addOn.pack.isAddOn)

        // A new phone: full pack, then the add-on.
        val target = SnapshotArchive(fresh, freshGarage)
        val before = target.capture(withRows = false).bundle
        target.apply(full, overwriteClashes = false)
        target.apply(addOn, overwriteClashes = false, before = before)

        val rides = fresh.rideDao().allNewestFirst()
        assertEquals(2, rides.size)
        val renamed = rides.first { it.startTs == 1_000_000L }
        assertEquals("Hosur loop", renamed.name)
        assertEquals(900, fresh.trackDao().countForRide(renamed.id))
        assertEquals(180, fresh.telemetryDao().forRide(renamed.id).size)
        assertEquals(600, fresh.trackDao().countForRide(rides.first { it.startTs == 9_000_000L }.id))
        val paper = fresh.documentDao().all().single()
        assertEquals("2028-01-01", paper.expiryIso)
        assertArrayEquals("rc-scan".toByteArray(), File(paper.filePath!!).readBytes())
    }

    @Test
    fun `an add-on alone never adds rides without their tracks`() = runTest {
        val old = ride(phone, startTs = 1_000_000L, points = 300)
        ride(phone, startTs = 9_000_000L, points = 300)
        val addOn = pack(
            SnapshotArchive(phone, phoneGarage).capture().bundle.copy(
                pack = PackInfo(PackInfo.KIND_ADDON, "chain-1", 5L, lightRides = setOf(old)),
            ),
        )
        SnapshotArchive(fresh, freshGarage).apply(addOn, overwriteClashes = false)
        val rides = fresh.rideDao().allNewestFirst()
        assertEquals(listOf(9_000_000L), rides.map { it.startTs })
        assertEquals(300, fresh.trackDao().countForRide(rides.single().id))
    }
}
