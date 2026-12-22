package dev.gdk.bumblebee.data.local

import androidx.test.core.app.ApplicationProvider
import dev.gdk.bumblebee.ride.DemoRideSource
import dev.gdk.bumblebee.ride.TrackPreviews
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrackPreviewRepositoryTest {

    private lateinit var db: BumblebeeDb
    private lateinit var repo: RideCaptureRepository
    private val day = 24L * 60 * 60 * 1000

    @Before
    fun setUp() {
        db = BumblebeeDb.inMemory(ApplicationProvider.getApplicationContext())
        repo = RideCaptureRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** A finished ride written straight to the tables, the way an older app version left it. */
    private suspend fun oldRide(startTs: Long, seconds: Int = 1_200, lat0: Double = 12.74): Long {
        val id = db.rideDao().insert(
            RideEntity(startTs = startTs, endTs = startTs + seconds * 1000L, gpsDistanceM = seconds * 12.0, movingSec = seconds, rideState = RIDE_FINISHED),
        )
        db.trackDao().insertAll(
            List(seconds) { s ->
                TrackPointEntity(
                    rideId = id, ts = startTs + s * 1000L, lat = lat0 + s * 0.0001, lng = 77.83,
                    altitudeM = 880.0 + (s % 50), bearingDeg = 0f, speedMps = 12f, accuracyM = 5f,
                )
            },
        )
        return id
    }

    @Test
    fun `a finished ride saves its map preview`() = runTest {
        val demo = DemoRideSource(startTs = 0L)
        val id = repo.startRide(0L)
        for ((ts, frame) in demo.telemetry()) repo.onTelemetry(frame, ts)
        for (fix in demo.gps()) repo.onGps(fix)
        repo.finishRide(600_000L)
        val stored = db.previewDao().byRide(id)
        assertNotNull(stored)
        assertEquals(TrackPreviews.VERSION, stored!!.version)
        assertEquals(db.trackDao().countForRide(id), stored.sourcePoints)
        val preview = repo.previewFor(id)
        assertEquals(TrackPreviews.MAX_POINTS, preview.points.size)
        assertTrue(preview.cells.isNotEmpty())
    }

    @Test
    fun `older rides get previews and their climb in the background, newest first`() = runTest {
        val a = oldRide(1_000L)
        val b = oldRide(10 * day)
        assertNull(db.rideDao().byId(a)!!.climbM)
        assertEquals(1, repo.buildMissingPreviews(limit = 1))
        assertNotNull("newest first", db.previewDao().byRide(b))
        assertNull(db.previewDao().byRide(a))
        assertEquals(1, repo.buildMissingPreviews())
        assertEquals(0, repo.buildMissingPreviews())
        assertNotNull(db.rideDao().byId(a)!!.climbM)
    }

    @Test
    fun `a ride without a preview gets one when a screen asks`() = runTest {
        val id = oldRide(1_000L)
        val preview = repo.previewsFor(listOf(id)).getValue(id)
        assertEquals(TrackPreviews.MAX_POINTS, preview.points.size)
        assertNotNull(db.previewDao().byRide(id))
    }

    @Test
    fun `a merged ride's preview joins its parts`() = runTest {
        val first = oldRide(1_000L, seconds = 600)
        val second = oldRide(1_000L + 1_800_000L, seconds = 600, lat0 = 12.9)
        repo.mergeRides(listOf(first, second))
        val preview = repo.previewFor(first)
        assertEquals(1_200, preview.sourcePoints)
        assertEquals(1_000L, preview.points.first().ts)
        assertTrue(preview.points.last().lat > 12.9)
    }

    @Test
    fun `old rides get lighter tracks once, newer ones keep every fix`() = runTest {
        val now = 800 * day
        val old = oldRide(10 * day)
        val recent = oldRide(now - 30 * day)
        val before = db.rideDao().byId(old)!!
        val result = repo.thinOldTracks(now)
        assertEquals(1, result.rides)
        assertTrue(db.trackDao().countForRide(old) < 1_200 / 4)
        assertEquals(1_200, db.trackDao().countForRide(recent))
        // The preview was made from the full track, and the ride's figures didn't move.
        assertEquals(1_200, db.previewDao().byRide(old)!!.sourcePoints)
        val after = db.rideDao().byId(old)!!
        assertEquals(before.gpsDistanceM, after.gpsDistanceM, 0.0)
        assertEquals(before.movingSec, after.movingSec)
        assertTrue(after.trackThinned)
        assertNotNull(after.climbM)
        // A second pass finds nothing left to do.
        assertEquals(0, repo.thinOldTracks(now).rides)
    }

    @Test
    fun `deleting a ride deletes its preview`() = runTest {
        val id = oldRide(1_000L)
        repo.previewFor(id)
        repo.deleteRide(id)
        assertNull(db.previewDao().byRide(id))
    }

    @Test
    fun `route groups come from the saved cells`() = runTest {
        val a = oldRide(1_000L)
        val b = oldRide(day)
        val c = oldRide(2 * day, lat0 = 13.3)
        val groups = repo.routeClusters(listOf(a, b, c))
        assertEquals(listOf(a, b), groups.first().rideIds)
    }
}
