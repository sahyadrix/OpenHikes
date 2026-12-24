package app.openhikes.core.database

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikePhotoEntity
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

@Database(
    entities = [
        HikeEntity::class,
        HikeLocalStateEntity::class,
        TrailPointEntity::class,
        HikePhotoEntity::class,
        RecordingSessionEntity::class,
        RecordingPointEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class OpenHikesDatabase : RoomDatabase() {
    abstract fun hikeDao(): HikeDao
    abstract fun trailPointDao(): TrailPointDao
    abstract fun hikePhotoDao(): HikePhotoDao
    abstract fun hikeLocalStateDao(): HikeLocalStateDao
    abstract fun recordingDao(): RecordingDao

    companion object {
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
