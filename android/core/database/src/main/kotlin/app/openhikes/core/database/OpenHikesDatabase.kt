package app.openhikes.core.database

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRoutePointEntity
import app.openhikes.core.database.entity.RecordingPointEntity
import app.openhikes.core.database.entity.RecordingSessionEntity
import app.openhikes.core.database.entity.TrailPointEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HikeDao {
    @Query("SELECT * FROM hikes ORDER BY created_at DESC")
    fun getAllHikes(): Flow<List<HikeEntity>>

    @Query("SELECT * FROM hikes WHERE id = :id")
    suspend fun getHikeById(id: String): HikeEntity?

    @Query("SELECT * FROM hikes WHERE id = :id")
    fun observeHikeById(id: String): Flow<HikeEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHike(hike: HikeEntity)

    @Update
    suspend fun updateHike(hike: HikeEntity)

    @Delete
    suspend fun deleteHike(hike: HikeEntity)

    @Query("DELETE FROM hikes WHERE id = :id")
    suspend fun deleteHikeById(id: String)
}

@Dao
interface TrailPointDao {
    @Query("SELECT * FROM trail_points WHERE hike_id = :hikeId ORDER BY sequence_index ASC")
    fun getPointsForHike(hikeId: String): Flow<List<TrailPointEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPoint(point: TrailPointEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPoints(points: List<TrailPointEntity>)

    @Delete
    suspend fun deletePoint(point: TrailPointEntity)
}

@Dao
interface HikePhotoDao {
    @Query("SELECT * FROM hike_photos WHERE hike_id = :hikeId ORDER BY captured_at ASC")
    fun getPhotosForHike(hikeId: String): Flow<List<HikePhotoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPhoto(photo: HikePhotoEntity)

    @Delete
    suspend fun deletePhoto(photo: HikePhotoEntity)
}

@Dao
interface HikeLocalStateDao {
    @Query("SELECT * FROM hike_local_state WHERE hike_id = :hikeId")
    suspend fun getLocalState(hikeId: String): HikeLocalStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateLocalState(state: HikeLocalStateEntity)

    @Query("DELETE FROM hike_local_state WHERE hike_id = :hikeId")
    suspend fun deleteLocalState(hikeId: String)
}

@Dao
interface RecordingDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSession(session: RecordingSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPoints(points: List<RecordingPointEntity>)

    @Query("SELECT * FROM recording_sessions WHERE id = :id")
    suspend fun getSession(id: String): RecordingSessionEntity?

    @Query("SELECT * FROM recording_sessions WHERE status != 'FINALIZED' ORDER BY started_at DESC LIMIT 1")
    suspend fun getUnfinalizedSession(): RecordingSessionEntity?

    @Query("SELECT * FROM recording_points WHERE session_id = :sessionId ORDER BY sequence ASC")
    suspend fun getPoints(sessionId: String): List<RecordingPointEntity>

    @Query("SELECT * FROM recording_points WHERE session_id = :sessionId ORDER BY sequence DESC LIMIT 1")
    suspend fun getLastPoint(sessionId: String): RecordingPointEntity?

    @Query(
        "UPDATE recording_sessions SET status = :status, elapsed_ms = :elapsedMs, " +
            "distance_meters = :distanceMeters, point_count = :pointCount, updated_at = :updatedAt " +
            "WHERE id = :id"
    )
    suspend fun updateCheckpoint(
        id: String,
        status: String,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
        updatedAt: Long
    )

    @Query(
        "UPDATE recording_sessions SET status = 'FINALIZED', ended_at = :endedAt, elapsed_ms = :elapsedMs, " +
            "distance_meters = :distanceMeters, point_count = :pointCount, updated_at = :endedAt " +
            "WHERE id = :id"
    )
    suspend fun markFinalized(
        id: String,
        endedAt: Long,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int
    )

    @Query("DELETE FROM recording_sessions WHERE id = :id")
    suspend fun deleteSession(id: String)
}

/**
 * Writes and reads what a GPX import stores. Every insert is `ABORT`: an imported hike has a fresh
 * id, so a conflict is a bug that must fail the whole transaction, never a silent REPLACE (which would
 * cascade-delete the children of a hike that already exists).
 */
@Dao
interface HikeImportDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertHikes(hikes: List<HikeEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRoutePoints(points: List<HikeRoutePointEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPlaces(places: List<TrailPointEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPhotos(photos: List<HikePhotoEntity>)

    @Query("SELECT * FROM hike_route_points WHERE hike_id = :hikeId ORDER BY sequence ASC")
    suspend fun getRoutePoints(hikeId: String): List<HikeRoutePointEntity>

    @Query("SELECT * FROM trail_points WHERE hike_id = :hikeId ORDER BY sequence_index ASC")
    suspend fun getPlaces(hikeId: String): List<TrailPointEntity>

    @Query("SELECT * FROM hike_photos WHERE hike_id = :hikeId ORDER BY captured_at ASC")
    suspend fun getPhotos(hikeId: String): List<HikePhotoEntity>

    @Query("SELECT COUNT(*) FROM hikes")
    suspend fun countHikes(): Int
}

/**
 * Reads for GPX export. Route points come in pages ordered by `sequence`, so no single query holds
 * a whole 500,000-point route; the caller reads every page inside one transaction (a consistent
 * snapshot). Nothing here writes.
 */
@Dao
interface HikeExportDao {
    @Query(
        "SELECT * FROM hike_route_points WHERE hike_id = :hikeId AND sequence > :afterSequence " +
            "ORDER BY sequence ASC LIMIT :limit"
    )
    suspend fun importedRoutePage(hikeId: String, afterSequence: Int, limit: Int): List<HikeRoutePointEntity>

    @Query(
        "SELECT * FROM recording_points WHERE session_id = :sessionId AND sequence > :afterSequence " +
            "ORDER BY sequence ASC LIMIT :limit"
    )
    suspend fun recordedRoutePage(sessionId: String, afterSequence: Int, limit: Int): List<RecordingPointEntity>

    @Query("SELECT * FROM trail_points WHERE hike_id = :hikeId ORDER BY sequence_index ASC, id ASC")
    suspend fun places(hikeId: String): List<TrailPointEntity>

    @Query("SELECT * FROM hike_photos WHERE hike_id = :hikeId ORDER BY captured_at ASC, id ASC")
    suspend fun photos(hikeId: String): List<HikePhotoEntity>
}

@Database(
    entities = [
        HikeEntity::class,
        HikeLocalStateEntity::class,
        TrailPointEntity::class,
        HikePhotoEntity::class,
        RecordingSessionEntity::class,
        RecordingPointEntity::class,
        HikeRoutePointEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class OpenHikesDatabase : RoomDatabase() {
    abstract fun hikeDao(): HikeDao
    abstract fun trailPointDao(): TrailPointDao
    abstract fun hikePhotoDao(): HikePhotoDao
    abstract fun hikeLocalStateDao(): HikeLocalStateDao
    abstract fun recordingDao(): RecordingDao
    abstract fun hikeImportDao(): HikeImportDao
    abstract fun hikeExportDao(): HikeExportDao

    companion object {
        /**
         * Adds what GPX import stores, without touching a row that exists: nullable columns on `hikes`
         * and `trail_points`, a flagged column on `hike_photos` (default 0 = a real photo), and the
         * `hike_route_points` table.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hikes` ADD COLUMN `description` TEXT")
                db.execSQL("ALTER TABLE `hikes` ADD COLUMN `author` TEXT")
                db.execSQL("ALTER TABLE `hikes` ADD COLUMN `keywords` TEXT")
                db.execSQL("ALTER TABLE `hikes` ADD COLUMN `distance_meters` REAL")
                db.execSQL("ALTER TABLE `trail_points` ADD COLUMN `note` TEXT")
                db.execSQL("ALTER TABLE `hike_photos` ADD COLUMN `is_place_only` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `hike_route_points` " +
                        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `hike_id` TEXT NOT NULL, " +
                        "`sequence` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, " +
                        "`elevation` REAL, `timestamp_seconds` REAL, `is_pause_boundary` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_hike_route_points_hike_id_sequence` " +
                        "ON `hike_route_points` (`hike_id`, `sequence`)"
                )
            }
        }

        /**
         * Adds the OpenStreetMap element a GPX place was imported from (Swift `TrailPlaceOSM`): two
         * nullable columns, so no existing row changes.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trail_points` ADD COLUMN `osm_element_type` TEXT")
                db.execSQL("ALTER TABLE `trail_points` ADD COLUMN `osm_element_id` INTEGER")
            }
        }

        /** Every migration, in order. Use this wherever a database is built. */
        val ALL_MIGRATIONS: Array<Migration> get() = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        /** Adds the GPS recording tables; existing hikes are untouched. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recording_sessions` (`id` TEXT NOT NULL, " +
                        "`started_at` INTEGER NOT NULL, `ended_at` INTEGER, `status` TEXT NOT NULL, " +
                        "`elapsed_ms` INTEGER NOT NULL, `distance_meters` REAL NOT NULL, " +
                        "`point_count` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recording_points` " +
                        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `session_id` TEXT NOT NULL, " +
                        "`sequence` INTEGER NOT NULL, `timestamp_ms` INTEGER NOT NULL, " +
                        "`latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `altitude` REAL, " +
                        "`accuracy` REAL, `speed` REAL, `is_pause_boundary` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`session_id`) REFERENCES `recording_sessions`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_recording_points_session_id_sequence` " +
                        "ON `recording_points` (`session_id`, `sequence`)"
                )
            }
        }
    }
}
