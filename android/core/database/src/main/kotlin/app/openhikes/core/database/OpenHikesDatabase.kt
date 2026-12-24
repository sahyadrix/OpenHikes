package app.openhikes.core.database

import androidx.room.*
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikePhotoEntity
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

@Database(
    entities = [
        HikeEntity::class,
        HikeLocalStateEntity::class,
        TrailPointEntity::class,
        HikePhotoEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class OpenHikesDatabase : RoomDatabase() {
    abstract fun hikeDao(): HikeDao
    abstract fun trailPointDao(): TrailPointDao
    abstract fun hikePhotoDao(): HikePhotoDao
    abstract fun hikeLocalStateDao(): HikeLocalStateDao
}
