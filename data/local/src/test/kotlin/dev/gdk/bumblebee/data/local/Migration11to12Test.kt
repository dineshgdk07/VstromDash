package dev.gdk.bumblebee.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Migration11to12Test {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        BumblebeeDb::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun `rides and tracks survive, previews start empty, time-only indexes go`() {
        helper.createDatabase("m11.db", 11).apply {
            execSQL(
                "INSERT INTO rides (id, startTs, endTs, gpsDistanceM, movingSec, idleSec, maxSpeedKmh, avgMovingSpeedKmh, isDemo, gpsOnly, rideState) " +
                    "VALUES (1, 1000, 61000, 900.0, 60, 0, 40, 30.0, 0, 0, 'FINISHED')",
            )
            for (s in 0 until 60) {
                execSQL("INSERT INTO track_points (rideId, ts, lat, lng) VALUES (1, ${1000 + s * 1000}, 12.7, 77.8)")
            }
            close()
        }
        val db = helper.runMigrationsAndValidate("m11.db", 12, true, *BumblebeeDb.ALL_MIGRATIONS)
        db.query("SELECT trackThinned FROM rides WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM track_points").use { c ->
            c.moveToFirst()
            assertEquals(60, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM track_previews").use { c ->
            c.moveToFirst()
            assertEquals(0, c.getInt(0))
        }
        val indexes = db.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        assertFalse(indexes.contains("index_track_points_ts"))
        assertFalse(indexes.contains("index_telemetry_samples_ts"))
        assertTrue(indexes.contains("index_track_points_rideId_ts"))
        db.close()
    }
}
