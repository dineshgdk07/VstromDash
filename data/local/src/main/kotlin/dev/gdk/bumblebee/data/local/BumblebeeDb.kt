package dev.gdk.bumblebee.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        RideEntity::class,
        TelemetrySampleEntity::class,
        TrackPointEntity::class,
        FuelEventEntity::class,
        DailyRollupEntity::class,
        CalibrationEntity::class,
        ServiceLogEntity::class,
        BikeDocumentEntity::class,
        MaintenancePlanEntity::class,
        RideSegmentEntity::class,
        TrackPreviewEntity::class,
    ],
    version = 12,
    exportSchema = true,
)
abstract class BumblebeeDb : RoomDatabase() {
    abstract fun rideDao(): RideDao
    abstract fun telemetryDao(): TelemetryDao
    abstract fun trackDao(): TrackDao
    abstract fun fuelDao(): FuelDao
    abstract fun rollupDao(): RollupDao
    abstract fun calibrationDao(): CalibrationDao
    abstract fun serviceDao(): ServiceDao
    abstract fun documentDao(): DocumentDao
    abstract fun planDao(): PlanDao
    abstract fun segmentDao(): SegmentDao
    abstract fun previewDao(): PreviewDao

    companion object {
        private const val DB_NAME = "bumblebee.db"

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fuel_events ADD COLUMN note TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fuel_events ADD COLUMN source TEXT NOT NULL DEFAULT 'AUTO'")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rides ADD COLUMN name TEXT")
                db.execSQL("ALTER TABLE rides ADD COLUMN tags TEXT")
                db.execSQL("ALTER TABLE rides ADD COLUMN mergedIntoId INTEGER")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS service_logs (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `ts` INTEGER NOT NULL, `odometerKm` INTEGER NOT NULL, `item` TEXT NOT NULL, `rupees` REAL, `note` TEXT)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_service_logs_ts ON service_logs (`ts`)")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE service_logs ADD COLUMN shop TEXT")
                db.execSQL("ALTER TABLE service_logs ADD COLUMN planId INTEGER")
                db.execSQL("ALTER TABLE service_logs ADD COLUMN filePath TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS bike_documents (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `kind` TEXT NOT NULL, `expiryIso` TEXT, `number` TEXT, `filePath` TEXT, `mime` TEXT, `note` TEXT, `createdTs` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS maintenance_plans (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `kind` TEXT NOT NULL, `intervalKm` INTEGER, `lastDoneOdoKm` INTEGER, `intervalDays` INTEGER, `lastDoneOnIso` TEXT, `dueOnIso` TEXT, `active` INTEGER NOT NULL, `createdTs` INTEGER NOT NULL)",
                )
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rides ADD COLUMN rideState TEXT NOT NULL DEFAULT 'FINISHED'")
                db.execSQL("UPDATE rides SET rideState = 'ACTIVE' WHERE endTs IS NULL")
                db.execSQL("ALTER TABLE rides ADD COLUMN pausedAt INTEGER")
                db.execSQL("ALTER TABLE fuel_events ADD COLUMN isFullTank INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE fuel_events ADD COLUMN pricePerLitre REAL")
                db.execSQL("ALTER TABLE fuel_events ADD COLUMN outlierConfirmed INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ride_segments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `rideId` INTEGER NOT NULL, `startTs` INTEGER NOT NULL, `endTs` INTEGER, `odoStartKm` INTEGER, `odoEndKm` INTEGER)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ride_segments_rideId` ON `ride_segments` (`rideId`)")
                db.execSQL(
                    """
                    INSERT INTO ride_segments (rideId, startTs, endTs, odoStartKm, odoEndKm)
                    SELECT id, startTs, endTs, odoStartKm, odoEndKm FROM rides
                    WHERE mergedIntoId IS NULL
                      AND id NOT IN (SELECT mergedIntoId FROM rides WHERE mergedIntoId IS NOT NULL)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO ride_segments (rideId, startTs, endTs, odoStartKm, odoEndKm)
                    SELECT p.id, p.startTs,
                      (SELECT MIN(c.startTs) FROM rides c WHERE c.mergedIntoId = p.id),
                      p.odoStartKm,
                      (SELECT c.odoStartKm FROM rides c WHERE c.mergedIntoId = p.id ORDER BY c.startTs LIMIT 1)
                    FROM rides p
                    WHERE p.id IN (SELECT mergedIntoId FROM rides WHERE mergedIntoId IS NOT NULL)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO ride_segments (rideId, startTs, endTs, odoStartKm, odoEndKm)
                    SELECT mergedIntoId, startTs, endTs, odoStartKm, odoEndKm
                    FROM rides WHERE mergedIntoId IS NOT NULL
                    """.trimIndent(),
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rides ADD COLUMN isDemo INTEGER NOT NULL DEFAULT 0")
                db.execSQL("DROP INDEX IF EXISTS `index_track_points_rideId`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_points_rideId_ts` ON track_points (`rideId`, `ts`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_points_ts` ON track_points (`ts`)")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rides ADD COLUMN gpsOnly INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rides ADD COLUMN startPlace TEXT")
                db.execSQL("ALTER TABLE rides ADD COLUMN endPlace TEXT")
                db.execSQL("ALTER TABLE rides ADD COLUMN weatherTempC REAL")
                db.execSQL("ALTER TABLE rides ADD COLUMN weatherCode INTEGER")
                db.execSQL("ALTER TABLE rides ADD COLUMN climbM REAL")
            }
        }

        /**
         * Telemetry indexed by (ride, time) and by time: the latest odometer reading and a ride's
         * samples in order were full-table scans and sorts that slowed down with every ride.
         */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_telemetry_samples_rideId`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_telemetry_samples_rideId_ts` ON `telemetry_samples` (`rideId`, `ts`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_telemetry_samples_ts` ON `telemetry_samples` (`ts`)")
            }
        }

        /**
         * Fills get a "time set" flag. Fills the old form saved at 12 noon are marked as having
         * no time, so the log stops showing a made-up 12:00 PM for them.
         */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fuel_events ADD COLUMN timeSet INTEGER NOT NULL DEFAULT 1")
                markOldFormFills(db, java.time.ZoneId.systemDefault())
            }
        }

        /**
         * Map previews for each ride (filled in later, in the background), a mark for rides whose
         * old track has been thinned, and no more time-only indexes on the two big tables: nothing
         * needs them that the (rideId, ts) index can't do, and they were about a sixth of the file.
         */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `track_previews` (`rideId` INTEGER NOT NULL, `version` INTEGER NOT NULL, " +
                        "`sourcePoints` INTEGER NOT NULL, `points` BLOB NOT NULL, `cells` BLOB NOT NULL, " +
                        "`startLat` REAL, `startLng` REAL, PRIMARY KEY(`rideId`))",
                )
                db.execSQL("ALTER TABLE rides ADD COLUMN trackThinned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("DROP INDEX IF EXISTS `index_track_points_ts`")
                db.execSQL("DROP INDEX IF EXISTS `index_telemetry_samples_ts`")
            }
        }

        internal fun markOldFormFills(db: SupportSQLiteDatabase, zone: java.time.ZoneId) {
            val untimed = mutableListOf<Long>()
            db.query("SELECT id, ts, source, type FROM fuel_events WHERE source = 'RIDER' AND type = 'REFUEL'").use { c ->
                while (c.moveToNext()) {
                    if (FuelTime.savedByOldForm(c.getString(2), c.getString(3), c.getLong(1), zone)) untimed += c.getLong(0)
                }
            }
            untimed.forEach { db.execSQL("UPDATE fuel_events SET timeSet = 0 WHERE id = ?", arrayOf<Any>(it)) }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
            MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12,
        )

        fun create(context: Context): BumblebeeDb =
            Room.databaseBuilder(context, BumblebeeDb::class.java, DB_NAME)
                .addMigrations(*ALL_MIGRATIONS)
                .build()

        /** In-memory instance for tests. */
        fun inMemory(context: Context): BumblebeeDb =
            Room.inMemoryDatabaseBuilder(context, BumblebeeDb::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
