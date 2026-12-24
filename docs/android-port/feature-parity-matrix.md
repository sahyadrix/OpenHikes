# OpenHikes Android & Wear OS Port: Feature Parity Matrix & Implementation Roadmap

This document provides the definitive feature parity matrix across all capabilities and concludes with an evidence-based, chronological implementation sequence for porting OpenHikes to Android and Wear OS.

> **Planning document, not a status report.** The "100% Full Parity" values below are the **design target** from the Step 12 planning phase. They are not verification evidence and do not mean the feature is built or tested. For what is actually implemented and verified (Steps 13 to 14C), see [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md). Several rows name Rust components (MVT decoder, DEM hillshading, Marching Squares, a Rust journal, a Rust router) that do not exist in the Rust workspace; see [`RUST_CORE_VERIFICATION_REPORT.md`](RUST_CORE_VERIFICATION_REPORT.md) section 5.

---

## 1. Feature Parity Matrix

| Domain / Feature | iOS Source Modules | Android & Wear OS Implementation | Parity Level | Recommended Language / Engine | Complexity | Phase |
|---|---|---|---|---|---|---|
| **Hike Library & Totals** | `OpenHikes/Hikes/`, `ShownLibrary.swift` | Jetpack Compose + Room Flow `ViewModel` | **100% Full Parity** | Kotlin | Low | Phase 2 |
| **GPS Track Recording** | `HikeRecorder.swift`, `TrackJournal.swift` | `LocationTrackingService` (Foreground Service) | **100% Full Parity** | Kotlin + Rust Journal | High | Phase 3 |
| **Auto-Pause Engine** | `AutoPauseWatch.swift`, `AutoPausePolicy.swift` | State machine in `LocationTrackingService` | **100% Full Parity** | Rust / Kotlin | Medium | Phase 3 |
| **Trail Following & HUD** | `BackgroundTrailTracker.swift`, `JunctionGuide.swift` | `TrailTracker` Coroutine Worker + Android TTS | **100% Full Parity** | Kotlin + Rust Projections | Medium | Phase 3 |
| **Route Geometry & Step Assembly** | `RouteProfile.swift`, `RouteAssembly.swift` | Pure Domain math classes | **100% Full Parity** | Rust / Kotlin | Medium | Phase 1 |
| **Trail Maker (Finger Tracing)** | `TrailStrokeTracer.swift`, `TrailDraftController.swift` | Jetpack Compose PointerInput + Douglas-Peucker | **100% Full Parity** | Kotlin + Rust Simplifier | High | Phase 5 |
| **Overpass Route Solver** | `OverpassTrailLegRouter.swift` | OkHttp Overpass client + Local Dijkstra graph | **100% Full Parity** | Kotlin + Rust Router | High | Phase 5 |
| **Vector Tile Engine (Carto)** | `VectorTileRasterizer.swift`, `VectorTileClient.swift` | MapLibre Native SDK + Rust MVT decoder | **100% Full Parity** | Rust NDK + MapLibre | Critical | Phase 4 |
| **Relief Shading & Contours** | `ReliefShading.swift`, `ReliefContours.swift` | Rust DEM Sobel Hillshading + Marching Squares | **100% Full Parity** | Rust NDK (NEON SIMD) | High | Phase 4 |
| **Offline Country Archives** | `OfflineCountries.swift`, `OfflineCountryStore.swift` | PMTiles / MBTiles archive manager | **100% Full Parity** | Kotlin + Rust | Medium | Phase 4 |
| **Photo Geotagging & Gallery** | `HikePhotoStore.swift`, `PhotoGallery.swift` | Android Photo Picker + ExifInterface + Coil | **100% Full Parity** | Kotlin | Low | Phase 5 |
| **GPX Import & Export** | `GPXImport.swift`, `GPXExport.swift` | Streaming `XmlPullParser` + Storage Access Framework | **100% Full Parity** | Kotlin | Low | Phase 2 |
| **Health Connect Integration** | `HikeWorkoutExport.swift` | Android Health Connect (`HealthConnectClient`) | **100% Full Parity** | Kotlin | Medium | Phase 7 |
| **Wear OS Smartwatch App** | `OpenHikesWatch/`, `WatchRouteTracker.swift` | Standalone Wear Compose App + Health Services | **100% Full Parity** | Kotlin + Wear Compose | High | Phase 6 |
| **Watch-Phone Bi-directional Sync** | `WatchSessionCoordinator.swift` | Google Play Services Wearable Data Layer API | **100% Full Parity** | Kotlin | High | Phase 6 |
| **Wear OS Tiles & Complications** | `OpenHikesWatchWidgets/` | Wear OS Tiles API + Complication Provider API | **100% Full Parity** | Kotlin | Medium | Phase 6 |
| **Home Screen App Widgets** | `OpenWidget/TrailWidget.swift` | Jetpack Glance (`GlanceAppWidget`) | **100% Full Parity** | Kotlin | Medium | Phase 7 |
| **Ongoing Live Activity HUD** | `OpenWidget/HikeLiveActivity.swift` | Android Ongoing Foreground Notification | **100% Full Parity** | Kotlin | Medium | Phase 3 |
| **Quick Settings Toggle** | `HikeRecordingControl.swift` | Android Quick Settings `TileService` | **100% Full Parity** | Kotlin | Low | Phase 7 |
| **Community Hike Sharing** | `CloudKitCommunityTransport.swift` | CloudKit Web Services REST API / Cloudflare Worker | **100% Full Parity** | Kotlin | Medium | Phase 8 |
| **Private Cloud Backup** | `ModelContainer.openHikes(...)` | Local Archive Backup + Google Drive Adapter | **Adapted** (CloudKit is Apple-only) | Kotlin | Medium | Phase 8 |
| **Dual Screen & Foldable Layout** | `TrailingBarColumn.swift`, `MapSheet.swift` | Jetpack WindowManager + Adaptive Compose Scaffolds | **100% Full Parity** | Kotlin | Medium | Phase 5 |

---

## 2. Chronological Implementation Sequence

```mermaid
gantt
    title OpenHikes Android & Wear OS Implementation Sequence
    dateFormat  YYYY-MM-DD
    section Phase 1: Core Engine & Math
    Geodesy, Mercator, RouteProfile, Assembly (Rust & Kotlin) :p1, 2026-01-01, 30d
    section Phase 2: Persistence & Data Layer
    Room Schema, DAOs, GPX Import/Export, Unit Tests      :p2, after p1, 25d
    section Phase 3: GPS Tracking & Background Service
    Foreground Service, FusedLocation, AutoPause, Journal   :p3, after p2, 35d
    section Phase 4: MapLibre & Custom Vector Engine
    MapLibre Native, MVT Rust Rasterizer, Relief & Offline  :p4, after p2, 45d
    section Phase 5: Jetpack Compose Phone & Tablet UI
    MapSheet, Detail Views, Trail Maker, Adaptive Panels    :p5, after p4, 40d
    section Phase 6: Wear OS Smartwatch Application
    Wear Compose, Health Services, Wearable Data Layer Sync :p6, after p3, 40d
    section Phase 7: Glance Widgets & Health Connect
    Glance AppWidgets, Health Connect, Quick Settings Tile  :p7, after p5, 20d
    section Phase 8: Cloud, Community & Verification
    CloudKit Web Bridge, Regression Testing & Parity Audit  :p8, after p6, 25d
```

### Phase 1: Core Domain, Geodesy & Math Engine
- **Objectives**: Establish shared foundation for geometric calculations, spatial indexing, distance calculations, and step reconstruction.
- **Deliverables**:
  - `core:rust-core`: Rust crate compiling geodesy formulas, Mercator projections, Douglas-Peucker simplification, and `RouteProfile` spatial calculations.
  - UniFFI bindings generating idiomatic Kotlin APIs.
  - Unit tests verifying floating-point precision parity against `RealModule` Swift test fixtures (`MercatorTests`, `RouteProfileTests`).

### Phase 2: Room Persistence, Data Models & GPX
- **Objectives**: Build local database layer, migrations, and standard serialization.
- **Deliverables**:
  - Room Entities (`HikeEntity`, `HikeLocalStateEntity`, `TrailPointEntity`, `HikePhotoEntity`, `HikeShareLinkEntity`).
  - Binary route blob serializer/deserializer.
  - Streaming `XmlPullParser` GPX 1.1 importer and exporter.
  - Unit tests validating schema fidelity against `OpenHikesSchema.swift`.

### Phase 3: GPS Tracking, Foreground Service & Auto-Pause
- **Objectives**: High-reliability GPS recording engine resilient to OEM battery management.
- **Deliverables**:
  - `LocationTrackingService` with `FOREGROUND_SERVICE_TYPE_LOCATION`.
  - Binary append-only `TrackJournal` with crash-resilient replay.
  - `AutoPauseWatch` stationary detector with backdated pause timestamps.
  - Ongoing rich notification with live elapsed time, distance, and pause/resume actions.
  - Unit and integration tests running simulated hike trajectories (`simulate-hike.sh` equivalents).

### Phase 4: Map Engine, MVT Vector Tiles & Relief Shading
- **Objectives**: High-framerate topographic map rendering with offline multi-role country archives.
- **Deliverables**:
  - MapLibre Native SDK integration in Compose.
  - Rust-powered MVT decoder and Carto/Dark/Terrain stylesheet rasterizer.
  - DEM hillshadingSobel filter and Marching Squares contour generator.
  - Offline country archive manager supporting multi-role downloads (`basemap`, `detail`, `trails`, `routing`, `places`, `elevation`).

### Phase 5: Phone, Tablet & Foldable Jetpack Compose UI
- **Objectives**: Complete user interface port matching Swift navigation and sheet paradigms.
- **Deliverables**:
  - `MapSheet` bottom sheet in compact portrait and `MapSidePanel` in regular/landscape mode.
  - Trail Maker with finger-stroke gesture tracing and Overpass leg router.
  - Photo gallery with full-screen viewer and Exif geotag inspector.
  - Dual-screen hinge handling via Jetpack WindowManager.

### Phase 6: Wear OS Standalone Companion Application
- **Objectives**: Autonomous smartwatch hiking recorder and phone sync.
- **Deliverables**:
  - Wear Compose UI optimized for circular and square smartwatch displays.
  - Active workout tracking via **Health Services for Wear OS** (`ExerciseClient`).
  - Wearable Data Layer API bi-directional queue synchronizing recorded walks to phone.
  - Wear OS Tiles and Watch Face Complications.

### Phase 7: Glance Widgets, Quick Controls & Health Connect
- **Objectives**: External touchpoints and platform health integration.
- **Deliverables**:
  - Trail and Trail Stats interactive widgets using **Jetpack Glance**.
  - Quick Settings recording toggle tile (`TileService`).
  - Workout record export to **Android Health Connect**.

### Phase 8: Community Sharing, Cloud Bridge & Final Verification
- **Objectives**: Social link sharing and full validation.
- **Deliverables**:
  - Community link publishing and fetching via CloudKit Web Services REST API.
  - Comprehensive end-to-end regression validation suite.
  - Verification against all OEM hardware profiles (Pixel, Samsung, Xiaomi, OnePlus).
