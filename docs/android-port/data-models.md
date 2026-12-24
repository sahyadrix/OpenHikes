# OpenHikes Android & Wear OS Port: Data Models & Persistence

This document details the complete data model mapping from SwiftData and Swift Codable structs to Android Room (SQLite) entities, Kotlin data classes, and Protocol Buffers.

---

## 1. Primary Entity Mapping (SwiftData to Room)

```mermaid
erDiagram
    HIKE ||--o{ TRAIL_POINT : contains
    HIKE ||--o{ HIKE_PHOTO : contains
    HIKE ||--o{ HIKE_SHARE_LINK : has
    HIKE ||--|| HIKE_LOCAL_STATE : mirrors_device_state
    TRAIL_DRAFT ||--o{ TRAIL_STOP : drafts

    HIKE {
        string id PK
        string name
        int64 createdAt
        string summary
        float8 durationSeconds
        blob routeBlob
        blob rawRouteBlob
        blob originalRouteBlob
        int isRecording
        int lineRevision
    }

    HIKE_LOCAL_STATE {
        string hikeId PK
        int ownsRecordingDraft
        blob walkInProgress
        blob tileClaims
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
        int64 capturedAt
        float8 latitude
        float8 longitude
        string license
    }

    HIKE_SHARE_LINK {
        string linkId PK
        string hikeId FK
        string digest
        int64 createdAt
        int isConfirmed
    }
```

---

## 2. Granular Model Definitions

### 2.1 `Hike` Entity (Primary Model)

- **Swift Model (`OpenHikesData/Hikes/Hike.swift`)**:
  ```swift
  @Model final class Hike {
      @Attribute(.unique) var id: UUID
      var name: String
      var createdAt: Date
      var summary: String
      var durationSeconds: Double
      @Attribute(.externalStorage) var route: RouteData?
      @Attribute(.externalStorage) var rawRoute: RouteData?
      @Attribute(.externalStorage) var originalRoute: RouteData?
      var isRecording: Bool
      var lineRevision: Int
      @Relationship(deleteRule: .cascade) var places: [TrailPoint]
      @Relationship(deleteRule: .cascade) var photos: [HikePhoto]
      @Relationship(deleteRule: .cascade) var shareLinks: [HikeShareLink]
  }
  ```
- **Android Room Entity (`core:database/entity/HikeEntity.kt`)**:
  ```kotlin
  @Entity(tableName = "hikes")
  data class HikeEntity(
      @PrimaryKey val id: String = UUID.randomUUID().toString(),
      val name: String,
      @ColumnInfo(name = "created_at") val createdAt: Long,
      val summary: String,
      @ColumnInfo(name = "duration_seconds") val durationSeconds: Double,
      @ColumnInfo(name = "route_file_path") val routeFilePath: String?,
      @ColumnInfo(name = "raw_route_file_path") val rawRouteFilePath: String?,
      @ColumnInfo(name = "original_route_file_path") val originalRouteFilePath: String?,
      @ColumnInfo(name = "is_recording") val isRecording: Boolean,
      @ColumnInfo(name = "line_revision") val lineRevision: Int
  )
  ```
- **Storage Strategy for Route Blobs**:
  - Instead of bloating SQLite table pages with multi-megabyte coordinate arrays, route geometries are serialized as compressed Protocol Buffer streams (`.pbf` or `.bin`) saved in `app_files/routes/{id}.bin`, with the file path stored in `routeFilePath`.

---

### 2.2 `HikeLocalState` Entity (Device-Local Unmirrored)

- **Swift Model (`OpenHikesData/Hikes/HikeLocalState.swift`)**:
  ```swift
  @Model final class HikeLocalState {
      @Attribute(.unique) var hikeID: UUID
      var ownsRecordingDraft: Bool
      var activeWalkJSON: Data?
      var tileClaimsJSON: Data?
      var healthOwed: Bool
  }
  ```
- **Android Room Entity (`core:database/entity/HikeLocalStateEntity.kt`)**:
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

---

### 2.3 `TrailPoint` & `TrailPlace` (Waypoints & POIs)

- **Android Room Entity (`core:database/entity/TrailPointEntity.kt`)**:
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
      val kind: String, // OSM kind: peak, view, water, shelter, campsite, custom
      @ColumnInfo(name = "wikidata_id") val wikidataId: String?,
      @ColumnInfo(name = "sequence_index") val sequenceIndex: Int
  )
  ```

---

### 2.4 `HikePhoto` (Geotagged Photos)

- **Android Room Entity (`core:database/entity/HikePhotoEntity.kt`)**:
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
    val altitudeMeters: Double?,
    val timestampSeconds: Double?,
    val horizontalAccuracyMeters: Float?
)

data class RouteProfile(
    val coordinates: List<RouteCoordinate>,
    val cumulativeDistancesMeters: DoubleArray,
    val totalDistanceMeters: Double,
    val elevationGainMeters: Double,
    val elevationLossMeters: Double,
    val boundingBox: GeoBoundingBox
)
```

### 3.2 `TrackJournal` & Append-Only Record Format
During live tracking, the GPS engine writes directly to an append-only binary journal file:
```text
[Header: Magic(4B) | Version(2B) | HikeID(16B)]
[Record: Type(1B) | Timestamp(8B) | Lat(8B) | Lon(8B) | Alt(4B) | Acc(4B) | Speed(4B)]
[Record Type 0x01 = GPS_FIX]
[Record Type 0x02 = PAUSE_BOUNDARY (Backdated)]
[Record Type 0x03 = RESUME_BOUNDARY]
[Record Type 0x04 = PHOTO_MARKER]
[Record Type 0x05 = WAYPOINT_MARKER]
```

---

## 4. Cross-Process & Watch Sync Payloads

| Payload Struct | Kotlin Representation | Serialization Target |
|---|---|---|
| `SharedTrailSnapshot` | `data class SharedTrailSnapshot(...)` | JSON / Kotlinx Serialization via DataStore / Wearable DataClient |
| `SharedRecordingSnapshot` | `data class SharedRecordingSnapshot(...)` | JSON / Kotlinx Serialization |
| `WatchRecordedWalk` | `data class WatchRecordedWalk(...)` | Protocol Buffers via Wearable ChannelClient (binary transfer) |
| `WatchSentHike` | `data class WatchSentHike(...)` | Protocol Buffers (Route profile + Waypoints) |

---

## 5. Schema Evolution & Migration Strategy

1. **Room Migrations**:
   - `AutoMigration` used for simple additive column migrations.
   - Explicit `Migration(1, 2)` scripts for table restructuring or relationship index adjustments.
2. **Backward Compatibility**:
   - Route blob files include an internal version byte (`0x01`) allowing the decompression and parsing layer to support future topological extensions without database table alterations.
