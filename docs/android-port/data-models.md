# OpenHikes Android & Wear OS Port: Data Models & Persistence

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Data model reference (Step 12 design with as-built Step 14C schema additions) |
| **Last Reconciled** | 2026-12-24 |

> **Planning & Data Model Reference**: This document maps SwiftData models to Room SQLite entities. Sections 1–4 record the Step 12 planning design; Section 6 documents the actual as-built Room database schema implemented in Step 14C (v2) and extended in Step 15A (v3, and v4 in the remediation).

---

## 1. Primary Entity Mapping (SwiftData to Room)

```mermaid
erDiagram
    HIKE ||--o{ TRAIL_POINT : contains
    HIKE ||--o{ HIKE_PHOTO : contains
    HIKE ||--|| HIKE_LOCAL_STATE : mirrors_device_state
    RECORDING_SESSION ||--o{ RECORDING_POINT : captures

    HIKE {
        string id PK
        string title
        int64 startedAt
        int64 endedAt
        float8 distanceMeters
        int64 durationSeconds
        float8 elevationGainMeters
        float8 elevationLossMeters
    }

    RECORDING_SESSION {
        string id PK
        int64 startedAt
        int64 endedAt
        string status
        int64 elapsedMs
        float8 distanceMeters
        int pointCount
        int64 updatedAt
    }

    RECORDING_POINT {
        int id PK
        string sessionId FK
        int sequence
        int64 timestampMs
        float8 latitude
        float8 longitude
        float8 altitude
        float8 accuracy
        float8 speed
        int isPauseBoundary
    }

    HIKE_LOCAL_STATE {
        string hikeId PK
        int ownsRecordingDraft
        string activeWalkPayload
        string tileClaimsPayload
        int healthOwed
    }

    TRAIL_POINT {
        string id PK
        string hikeId FK
        float8 latitude
        float8 longitude
        float8 elevation
        string name
        string kind
        string wikidataId
        int sequenceIndex
    }

    HIKE_PHOTO {
        string id PK
        string hikeId FK
        string placeId
        string filePath
        string thumbnailPath
        int64 capturedAt
        float8 latitude
        float8 longitude
        string license
    }
```

---

## 2. Granular Model Definitions (Step 12 Baseline)

### 2.1 `HikeEntity`
```kotlin
@Entity(tableName = "hikes")
data class HikeEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long,
    @ColumnInfo(name = "distance_meters") val distanceMeters: Double,
    @ColumnInfo(name = "duration_seconds") val durationSeconds: Long,
    @ColumnInfo(name = "elevation_gain_meters") val elevationGainMeters: Double = 0.0,
    @ColumnInfo(name = "elevation_loss_meters") val elevationLossMeters: Double = 0.0
)
```

### 2.2 `HikeLocalStateEntity` (Device-Local Unmirrored)
```kotlin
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
    @ColumnInfo(name = "owns_recording_draft") val ownsRecordingDraft: Boolean,
    @ColumnInfo(name = "active_walk_payload") val activeWalkPayload: String?,
    @ColumnInfo(name = "tile_claims_payload") val tileClaimsPayload: String?,
    @ColumnInfo(name = "health_owed") val healthOwed: Boolean
)
```

### 2.3 `TrailPointEntity` (Waypoints & POIs)
```kotlin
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
    val elevation: Double?,
    val name: String,
    val kind: String,
    @ColumnInfo(name = "wikidata_id") val wikidataId: String?,
    @ColumnInfo(name = "sequence_index") val sequenceIndex: Int
)
```

### 2.4 `HikePhotoEntity` (Geotagged Photos)
```kotlin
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
    @ColumnInfo(name = "place_id") val placeId: String?,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "thumbnail_path") val thumbnailPath: String,
    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    val latitude: Double,
    val longitude: Double,
    val license: String?
)
```

---

## 3. Core Geometric & Journal Types

### 3.1 `RouteCoordinate` & `RouteProfile`
```kotlin
@Serializable
data class RouteCoordinate(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    val timestampSeconds: Double? = null,
    val horizontalAccuracyMeters: Float? = null
)
```

---

## 4. As-Built Room Database Schema (Step 14C)

The live Room database (`OpenHikesDatabase`) is defined in `android/core/database/src/main/kotlin/app/openhikes/core/database/OpenHikesDatabase.kt`:

- **Database Version**: `3` (`exportSchema = false`). Step 15A added `MIGRATION_2_3`: nullable `hikes.description`, `author`, `keywords`, `distance_meters`; nullable `trail_points.note`; `hike_photos.is_place_only`; and the `hike_route_points` table (7 entities in total, listed below as items 1 to 6 plus `HikeRoutePointEntity`). See `STEP_15A_GPX_IMPORT_VERIFICATION.md` section 8.
- **Entities Registered (6 in v2)**:
  1. `HikeEntity` (`hikes` table)
  2. `HikeLocalStateEntity` (`hike_local_state` table)
  3. `TrailPointEntity` (`trail_points` table)
  4. `HikePhotoEntity` (`hike_photos` table)
  5. `RecordingSessionEntity` (`recording_sessions` table)
  6. `RecordingPointEntity` (`recording_points` table)

### Step 14C Recording Entities
```kotlin
@Entity(tableName = "recording_sessions")
data class RecordingSessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long? = null,
    val status: String,
    @ColumnInfo(name = "elapsed_ms") val elapsedMs: Long,
    @ColumnInfo(name = "distance_meters") val distanceMeters: Double,
    @ColumnInfo(name = "point_count") val pointCount: Int,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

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
    indices = [
        Index(value = ["session_id", "sequence"], unique = true)
    ]
)
data class RecordingPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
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
```

### Migration `MIGRATION_1_2`
Executes SQL `CREATE TABLE IF NOT EXISTS recording_sessions` and `recording_points` with unique index on `(session_id, sequence)`.
