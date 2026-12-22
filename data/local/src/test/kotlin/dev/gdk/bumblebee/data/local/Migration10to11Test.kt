package dev.gdk.bumblebee.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class Migration10to11Test {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        BumblebeeDb::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val zone = ZoneId.systemDefault()
    private fun at(h: Int, m: Int = 0) = LocalDateTime.of(2026, 10, 12, h, m).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `fills the old form saved at noon lose their made-up time`() {
        helper.createDatabase("m10.db", 10).apply {
            execSQL(
                """
                INSERT INTO fuel_events (id, ts, rideId, odometerKm, barsBefore, barsAfter, type, source, isFullTank, outlierConfirmed)
                VALUES
                  (1, ${at(12)}, NULL, 1000, 1, 6, 'REFUEL', 'RIDER', 1, 0),
                  (2, ${at(19, 42)}, NULL, 1300, 1, 6, 'REFUEL', 'RIDER', 1, 0),
                  (3, ${at(12)}, NULL, 1600, 1, 6, 'REFUEL', 'AUTO', 1, 0),
                  (4, ${at(12)}, NULL, 1650, 4, 3, 'BAR_DROP', 'AUTO', 1, 0)
                """.trimIndent(),
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("m10.db", 11, true, *BumblebeeDb.ALL_MIGRATIONS)
        val flags = db.query("SELECT id, timeSet, ts FROM fuel_events ORDER BY id").use { c ->
            buildMap { while (c.moveToNext()) put(c.getLong(0), c.getInt(1) to c.getLong(2)) }
        }
        assertEquals(0, flags.getValue(1).first)
        assertEquals(1, flags.getValue(2).first)
        assertEquals(1, flags.getValue(3).first)
        assertEquals(1, flags.getValue(4).first)
        // The time itself is left alone, so ordering and km/L stay as they were.
        assertEquals(at(12), flags.getValue(1).second)
        db.close()
    }
}
