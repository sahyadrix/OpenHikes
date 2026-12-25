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
    @ColumnInfo(name = "line_revision") val lineRevision: Int = 1,
    // Added in schema v3 for GPX import (Swift `Hike.trackDescription`, `author`, `keywords`).
    // Null for hikes recorded here and for files that do not say.
    val description: String? = null,
    val author: String? = null,
    val keywords: String? = null,
    /** Length of the route in metres, where it was measured at import. Null for earlier hikes. */
    @ColumnInfo(name = "distance_meters") val distanceMeters: Double? = null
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
    @ColumnInfo(name = "sequence_index") val sequenceIndex: Int = 0,
    /** Free-text note of the place (Swift `TrailPoint.note`). Added in schema v3. */
    val note: String? = null,
    /** `node`, `way` or `relation` of the OpenStreetMap element the place was imported from (Swift `osmElementType`). Schema v4. */
    @ColumnInfo(name = "osm_element_type") val osmElementType: String? = null,
    /** The element's number (Swift `osmElementID`); `null` exactly when [osmElementType] is. Schema v4. */
    @ColumnInfo(name = "osm_element_id") val osmElementId: Long? = null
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
    val license: String? = null,
    /**
     * A photograph known only as a place and a time (a GPX photo waypoint): no pixels exist, so
     * [filePath] and [thumbnailPath] are empty. Swift `HikePhoto.isPlaceOnly`. Added in schema v3.
     */
    @ColumnInfo(name = "is_place_only", defaultValue = "0") val isPlaceOnly: Boolean = false
)

/**
 * One point of an imported route, in file order ([sequence]). Nothing is invented: [elevation] and
 * [timestampSeconds] are null when the file had none. [isPauseBoundary] marks the first point of a
 * `<trkseg>` that follows another, so the leg arriving there counts for no distance. Added in schema v3.
 */
@Entity(
    tableName = "hike_route_points",
    foreignKeys = [
        ForeignKey(
            entity = HikeEntity::class,
            parentColumns = ["id"],
            childColumns = ["hike_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["hike_id", "sequence"], unique = true)]
)
data class HikeRoutePointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "hike_id") val hikeId: String,
    val sequence: Int,
    val latitude: Double,
    val longitude: Double,
    val elevation: Double? = null,
    @ColumnInfo(name = "timestamp_seconds") val timestampSeconds: Double? = null,
    @ColumnInfo(name = "is_pause_boundary") val isPauseBoundary: Boolean = false
)

/**
 * One GPS recording. [status] is `RECORDING`, `PAUSED` or `FINALIZED`; the counters are the last
 * checkpoint written together with an accepted point, so a recording that ends with the process can
 * be restored.
 */
@Entity(tableName = "recording_sessions")
data class RecordingSessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long? = null,
    val status: String,
    @ColumnInfo(name = "elapsed_ms") val elapsedMs: Long = 0L,
    @ColumnInfo(name = "distance_meters") val distanceMeters: Double = 0.0,
    @ColumnInfo(name = "point_count") val pointCount: Int = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/** An accepted GPS point of a recording, in the order it was accepted ([sequence]). */
@Entity(
    tableName = "recording_points",
    foreignKeys = [
        ForeignKey(
            entity = RecordingSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["session_id", "sequence"], unique = true)]
)
data class RecordingPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val sequence: Int,
    @ColumnInfo(name = "timestamp_ms") val timestampMs: Long,
    val latitude: Double,
    val longitude: Double,
    val altitude: Double? = null,
    val accuracy: Float? = null,
    val speed: Float? = null,
    @ColumnInfo(name = "is_pause_boundary") val isPauseBoundary: Boolean = false
)

