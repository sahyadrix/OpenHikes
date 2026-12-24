package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "hikes")
data class HikeEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val summary: String,
    @ColumnInfo(name = "duration_seconds") val durationSeconds: Double,
    @ColumnInfo(name = "route_file_path") val routeFilePath: String? = null,
    @ColumnInfo(name = "raw_route_file_path") val rawRouteFilePath: String? = null,
    @ColumnInfo(name = "original_route_file_path") val originalRouteFilePath: String? = null,
    @ColumnInfo(name = "is_recording") val isRecording: Boolean = false,
    @ColumnInfo(name = "line_revision") val lineRevision: Int = 1
)

@Entity(
    tableName = "hike_local_state",
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class HikeLocalStateEntity(
    @PrimaryKey @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "owns_recording_draft") val ownsRecordingDraft: Boolean = false,
    @ColumnInfo(name = "active_walk_payload") val activeWalkPayload: String? = null,
    @ColumnInfo(name = "tile_claims_payload") val tileClaimsPayload: String? = null,
    @ColumnInfo(name = "health_owed") val healthOwed: Boolean = false
)

@Entity(
    tableName = "trail_points",
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("hike_id")]
)
data class TrailPointEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "hike_id") val hikeId: String,
    val latitude: Double,
    val longitude: Double,
    val elevation: Double? = null,
    val name: String,
    val kind: String = "custom",
    @ColumnInfo(name = "wikidata_id") val wikidataId: String? = null,
    @ColumnInfo(name = "sequence_index") val sequenceIndex: Int = 0
)

@Entity(
    tableName = "hike_photos",
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("hike_id")]
)
data class HikePhotoEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "hike_id") val hikeId: String,
    @ColumnInfo(name = "place_id") val placeId: String? = null,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "thumbnail_path") val thumbnailPath: String,
    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    val latitude: Double,
    val longitude: Double,
    val license: String? = null
)
