# OpenHikes Android & Wear OS Port: Architecture Audit

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Step 12 architecture audit & design proposal with as-built Step 14C status notes |
| **Last Reconciled** | 2026-12-24 |

> **Planning & Audit Document**: This document records the original Step 12 architecture audit of the Swift codebase and the proposed Android architecture. For verified implementation status, see [`ARCHITECTURE.md`](ARCHITECTURE.md), [`feature-parity-matrix.md`](feature-parity-matrix.md), and [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md).

---

## 1. Executive Summary

This document presents the complete architectural audit of **OpenHikes**, an advanced hiking navigation, trail creation, offline topographic mapping, and GPS tracking application originally developed for iOS, iPadOS, and watchOS in Swift 6. 

The objective was to establish an authoritative blueprint for porting OpenHikes to **Android (Phone, Tablet, Foldable)** and **Wear OS (Smartwatch)**, preserving core domain logic, algorithms, UI patterns, offline capabilities, and multi-device coordination.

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
  - **Render Isolation**: High-frequency tracking state is isolated in stable reference types to prevent parent SwiftUI views from re-evaluating body closures.
  - **Adaptive Windowing**: `SheetLayoutReader` dynamically adapts between a bottom sheet (`MapSheet`) in compact portrait mode and a side panel (`MapSidePanel`) in regular/landscape mode.
- **Android Target Architecture (As Built)**:
  - **Jetpack Compose** with Material 3 styling.
  - State managed via `StateFlow` and Compose `State` inside Architecture Component `ViewModel`s and Controllers.
  - **Adaptive Layout**: Jetpack Compose window size classes (`calculateWindowSizeClass`) driving `MapSheet` (`BottomSheetScaffold`) on compact phones and `MapSidePanel` (split Row) on tablets/expanded screens.

### 3.2 Data Persistence & Storage Architecture
- **Swift Source Architecture**:
  - `ModelContainer.openHikes(...)` configures two isolated stores:
    1. **Mirrored Store** (`OpenHikesSchema.hikeModels`): Synchronized to private CloudKit database (`Hike`, `TrailPoint`, `HikePhoto`, `HikeShareLink`).
    2. **Unmirrored Device-Local Store** (`OpenHikesSchema.localStateModels`): Local to physical device (`HikeLocalState`, `TrailDraftRecord`).
- **Android Target Architecture (As Built)**:
  - **Room (SQLite Database)** in `OpenHikesDatabase` v2 (`openhikes.db`), managing `hikes`, `hike_local_state`, `trail_points`, `hike_photos`, `recording_sessions`, and `recording_points` with foreign key cascade deletions.

### 3.3 Location, Tracking & Background Execution
- **Swift Source Architecture**:
  - `HikeRecorder` utilizes `CLLocationManager` with `CLBackgroundActivitySession` and `showsBackgroundLocationIndicator`.
  - `AutoPauseWatch`: Real-time stationary detection with backdated pause insertion (`TrackJournal.pause(backdatedTo:)`).
- **Android Target Architecture (As Built)**:
  - **Foreground Service** (`LocationTrackingService`) with `foregroundServiceType="location"` displaying an ongoing notification.
  - **Location Provider**: AOSP `LocationManager` (`GPS_PROVIDER`), removing any dependency on Google Play Services for location updates.
  - Mutex-serialized `RecordingController` managing active duration, distance accumulation via Rust core (`GeoRepository`), fix filtering via `RecordingFixPolicy`, and live Room checkpoints.

### 3.4 Topographic Map Engine & Offline Data
- **Swift Source Architecture**:
  - Custom Pure-Swift Vector Tile Rasterizer (`VectorTileRasterizer`, `VectorTileClient`) decoding Mapbox Vector Tiles (MVT protobuf).
  - Relief Shading (`ReliefShading.swift`) & Contours (`ReliefContours.swift`) generated from DEM elevation squares.
- **Android Target Architecture (As Built)**:
  - **MapLibre Native Android SDK** for GPU-accelerated OpenGL vector map rendering using hosted vector tile styles.
  - Custom Rust rasterizers were proposed in Step 12 planning but were not needed; MapLibre Native SDK provides full C++ vector tile rendering out of the box.
