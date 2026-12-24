# OpenHikes Android & Wear OS Port: Architecture Audit

## 1. Executive Summary

This document presents the complete architectural audit of **OpenHikes**, an advanced hiking navigation, trail creation, offline topographic mapping, and GPS tracking application originally developed for iOS, iPadOS, and watchOS in Swift 6. 

The objective is to establish an authoritative blueprint for a **100% functional port** of OpenHikes to **Android (Phone, Tablet, Foldable)** and **Wear OS (Smartwatch)**. This port preserves all core domain logic, algorithms, UI patterns, offline capabilities, and multi-device coordination without UI compromises or feature omissions.

```mermaid
graph TD
    subgraph Shared Core [Shared Domain & Math - Kotlin / Rust NDK]
        Geo[Geodesy & Mercator Math]
        Profile[RouteProfile & Spatial Index]
        Assembly[RouteAssembly & Step Rebuild]
        AutoPause[AutoPauseWatch & Stationary Heuristics]
        Decimate[Douglas-Peucker & Decimation]
        TileDec[MVT Protobuf & Relief Shading]
    end

    subgraph Android App [OpenHikes Android App]
        Compose[Jetpack Compose UI & Sheets]
        RoomDB[Room SQLite Database Dual Store]
        FGS[Tracking & Recording Foreground Service]
        MapEngine[MapLibre & Custom Tile Engine]
        Photos[Storage Access Framework Photo Store]
        Glance[Glance App Widgets]
        HealthConn[Health Connect Sync]
    end

    subgraph Wear OS App [OpenHikes Wear OS App]
        WearUI[Wear Compose Navigation]
        WearHealth[Health Services Passive/Active Tracking]
        WearTiles[Wear OS Tiles & Complications]
        DataLayer[Wearable Data Layer Client]
    end

    DataLayer <-->|Bluetooth / Wi-Fi Sync| FGS
    Shared Core --> Android App
    Shared Core --> Wear OS App
```

---

## 2. Source Codebase Decomposition

The Swift codebase is divided into clear modular layers:

| Target / Module | Scope & Responsibilities | Key Technologies |
|---|---|---|
| **`OpenHikesData`** | Core SwiftData models (`Hike`, `HikeLocalState`, `TrailPoint`, `HikePhoto`), schema definition, geometry calculations, route profiles, segment trimming, step assembly, and offline statistics. | SwiftData, `swift-algorithms`, `swift-collections`, `swift-numerics` |
| **`OpenHikesShared`** | Zero-dependency cross-target presentation payloads (`SharedTrailSnapshot`, `SharedRecordingSnapshot`), widget formats, Watch payloads, Live Activity attributes, geodesy math, and journal primitives. | Swift (Nonisolated, zero external packages) |
| **`OpenHikes` (App)** | Composition root, imperative MapKit coordinator (`MapView`), custom Vector Tile rasterizer, DEM hillshading & contours, GPS recorder (`HikeRecorder`), background trail follower, Overpass routing, and SwiftUI views. | SwiftUI, MapKit, CoreLocation, TipKit, StoreKit, CloudKit |
| **`OpenWidget`** | WidgetKit extensions (Trail & Trail Stats widgets), ActivityKit Live Activities (Dynamic Island / Lock screen), and Control Center toggle controls. | WidgetKit, ActivityKit, SwiftUI |
| **`OpenHikesWatch`** | Standalone watchOS application, standalone GPS recording, HealthKit workout management, and direct watch UI. | WatchKit, SwiftUI, HealthKit, WatchConnectivity |
| **`OpenHikesWatchWidgets`**| watchOS Complications and Smart Stack widgets. | WidgetKit for watchOS |

---

## 3. Layer-by-Layer Architectural Mapping

### 3.1 Presentation & State Management
- **Swift Source Architecture**:
  - SwiftUI views driven by `@Observable` models (`ShownLibrary`, `SheetPresentation`, `MapController`, `MapControlModals`).
  - **Render Isolation**: High-frequency tracking state (coordinates, speed, active duration) is isolated in stable reference types to prevent parent SwiftUI views from re-evaluating body closures.
  - **Adaptive Windowing**: `SheetLayoutReader` dynamically adapts between a bottom sheet (`MapSheet`) in compact portrait mode and a side panel (`MapSidePanel`) in regular/landscape mode.
  - **Dual-screen Support**: Layout accommodates foldable devices (iPhone Duo / Surface Duo / Galaxy Fold) by reserving custom trailing margin columns (`TrailingBarColumn`).
- **Android Target Architecture**:
  - **Jetpack Compose** with Material 3 styling.
  - State managed via `StateFlow` and Compose `State` inside Architecture Component `ViewModel`s.
  - **Render Isolation**: Implemented via `@Stable` / `@Immutable` state holders and derived state (`derivedStateOf`) to avoid recomposing root screens during 1 Hz GPS location streams.
  - **Adaptive Layout**: Jetpack Compose `Adaptive` suite (`SupportingPaneScaffold` or `BottomSheetScaffold`) combined with Jetpack `WindowManager` to handle phone portrait, foldable hinges/separators, and tablet split panels.

### 3.2 Data Persistence & Storage Architecture
- **Swift Source Architecture**:
  - `ModelContainer.openHikes(...)` configures two isolated stores:
    1. **Mirrored Store** (`OpenHikesSchema.hikeModels`): Synchronized to private CloudKit database (`Hike`, `TrailPoint`, `HikePhoto`, `HikeShareLink`).
    2. **Unmirrored Device-Local Store** (`OpenHikesSchema.localStateModels`): Local to the physical device (`HikeLocalState`, `TrailDraftRecord`, `DeletedWatchWalk`, `HikeLinkLedger`).
  - Large binary fields (`Hike.route`, `Hike.rawRoute`, `Hike.originalRoute`) use external storage attributes (`.externalStorage`).
  - Atomic App Group store (`SharedStore`) using directory locks for inter-process communication between app, widget, and watch sync.
- **Android Target Architecture**:
  - **Room (SQLite Database)** with dual database files or partitioned tables:
    1. `openhikes_synced.db`: Contains mirrored hike records, points, photos, and links.
    2. `openhikes_local.db`: Contains device-local state (active drafts, tile cache claims, recording flags, health sync queues).
  - Geometry polylines stored as compressed Protocol Buffer or binary blobs in Room or filesystem-backed blob storage.
  - Inter-process state sharing between Phone App and Glance Widgets managed via Jetpack `DataStore` with atomic file operations.

### 3.3 Location, Tracking & Background Execution
- **Swift Source Architecture**:
  - `HikeRecorder` utilizes `CLLocationManager` with `CLBackgroundActivitySession` and `showsBackgroundLocationIndicator`.
  - `TrackJournal`: Append-only disk journal writing location fixes, pause marks (`RouteBoundary`), and resume marks.
  - `AutoPauseWatch`: Real-time stationary detection with backdated pause insertion (`TrackJournal.pause(backdatedTo:)`).
  - `BackgroundTrailTracker`: Background trail progress calculation and spoken junction alerts (`JunctionAnnouncer`).
- **Android Target Architecture**:
  - **Foreground Service** (`LocationTrackingService`) with `foregroundServiceType="location"` displaying an ongoing notification.
  - **Google Play Services FusedLocationProviderClient** for high-accuracy GPS fixes.
  - Sensor fusion via `SensorManager` (Barometer `TYPE_PRESSURE` for elevation, `TYPE_SIGNIFICANT_MOTION` for sleep/wake filtering).
  - Background trail calculation and waypoint checks executed in Kotlin Coroutines on `Dispatchers.Default`.

```mermaid
sequenceDiagram
    participant GPS as FusedLocationProviderClient
    participant FGS as LocationTrackingService
    participant Journal as TrackJournal (Disk)
    participant AP as AutoPauseWatch
    participant UI as Jetpack Compose UI

    GPS->>FGS: onLocationResult(Location)
    FGS->>AP: evaluateFix(coordinate, speed, timestamp)
    alt Stationary detected
        AP->>Journal: recordPause(backdatedTimestamp)
    else Active movement
        AP->>Journal: appendFix(coordinate, altitude, time)
    end
    FGS->>UI: emit StateFlow<RecordingState>
```

### 3.4 Custom Topographic Map Engine & Offline Data
- **Swift Source Architecture**:
  - Imperative MapKit wrapper (`MKMapView`) hosting custom overlays.
  - Custom Pure-Swift Vector Tile Rasterizer (`VectorTileRasterizer`, `VectorTileClient`) decoding Mapbox Vector Tiles (MVT protobuf) and rendering Carto/Dark/Terrain stylesheets directly into raster tiles.
  - Relief Shading (`ReliefShading.swift`) & Contours (`ReliefContours.swift`) generated on-the-fly from DEM elevation squares (`ReliefSquares.swift`).
  - Offline Country Archives: Multi-role archive slices (`OfflineCountryManifest.Role`: basemap, detail, trails, routing, places, elevation).
- **Android Target Architecture**:
  - **MapLibre Native Android SDK** for primary map presentation.
  - **Rust Native Library (via UniFFI / JNI)** for high-performance MVT decoding, hillshade height matrix generation, and contour extraction.
  - Custom offline tile cache manager storing MBTiles / PMTiles on external app storage.

---

## 4. Wear OS Companion Architecture

The Apple Watch companion provides autonomous standalone recording and phone-tethered navigation:

| watchOS Feature | Wear OS Equivalent Architecture |
|---|---|
| `WatchSessionCoordinator` / `WCSession` | `Wearable.getDataClient()`, `getMessageClient()`, `getChannelClient()` |
| `HKWorkoutSession` & `HKLiveWorkoutBuilder` | **Health Services for Wear OS** (`ExerciseClient`, `ExerciseConfig.HIKING`) |
| `WatchRouteTracker` & `WatchAutoPause` | Standalone Kotlin background service on watch with local SQLite/Room buffer |
| Watch Complications (`OpenHikesWatchWidgets`) | **Wear OS Complication API** (`ComplicationDataSourceService`) |
| Watch Smart Stack | **Wear OS Tiles API** (`TileService`) |
| Haptic Feedback (`WKInterfaceDevice.play`) | `Vibrator` / `VibrationEffect` with custom haptic curves |

---

## 5. Architectural Differences & Strategy

1. **Memory & Concurrency Model**:
   - Swift 6 utilizes `@MainActor` defaults and structured concurrency (`Task`, `Sendable`, `Mutex`).
   - Android will use Kotlin Coroutines (`CoroutineScope`, `Dispatchers.Main`, `Dispatchers.Default`, `Dispatchers.IO`), `StateFlow`, `SharedFlow`, and Java `ReentrantLock` / Kotlin `Mutex`.
2. **Background Execution Policy**:
   - iOS relies on `CLBackgroundActivitySession` and `WKExtendedRuntimeSession`.
   - Android requires explicit Foreground Services with ongoing notifications, strict handling of OEM battery restrictions (Doze mode, App Standby buckets), and `WorkManager` for deferred jobs.
3. **Cloud Synchronization**:
   - iOS leverages CloudKit private and public database mirrors.
   - Android requires a dedicated synchronization adapter (REST / GraphQL / gRPC or Firebase / Supabase) or direct integration with CloudKit Web Services REST API.
