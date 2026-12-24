# OpenHikes Android Port: Development Roadmap

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Proposed implementation sequence and milestone roadmap |
| **Last Reconciled** | 2026-12-24 |

---

## 1. Overview and Phasing Strategy

This roadmap outlines the verified baseline of the OpenHikes Android port and defines a proposed, dependency-aware sequence for subsequent feature milestones.

> **Status Notice**: The proposed candidate milestones below represent a recommended implementation sequence based on current technical readiness and user-visible value. Treat this as a proposed sequence, not a commitment that all dependencies have been resolved.

---

## 2. Completed & Conditionally Accepted Milestones

| Step | Milestone | Implementation | Verification Status | Key Deliverables |
|---|---|---|---|---|
| **Step 13** | Rust Core & UniFFI Bindings | **COMPLETE** | **CONDITIONALLY ACCEPTED** | Pure geodesy, Mercator math, GPX parser/writer, elevation accumulator, RDP simplification, UniFFI bindings. 232 Rust tests passed. |
| **Step 14A** | MapLibre Startup & Camera State | **COMPLETE** | **CONDITIONALLY ACCEPTED** | MapLibre SDK initialization in `OpenHikesApplication`, remote vector demo style rendering, camera state restoration across Activity lifecycle. 9/9 tests passed. |
| **Step 14B** | Rust Core App Integration | **COMPLETE** | **CONDITIONALLY ACCEPTED** | `GeoEngine` / `RustGeoEngine` JNA loader with pure-Kotlin fallback, `GeoRepository` coroutines. 35/35 tests passed. |
| **Step 14C** | GPS Recording & Room DB v2 | **COMPLETE** | **CONDITIONALLY ACCEPTED** | `LocationTrackingService` foreground service (`START_NOT_STICKY`), `RecordingController` mutex state machine, Room DB v2 with checkpoints and session restore. |
| **Audit A–D** | Documentation Reconciliation | **COMPLETE** | **ACCEPTED** | Restored authoritative 1,944-line `AGENTS.md`, ignored `.bob/`, developer setup, testing, CI, architecture, and feature parity reconciliation. |

> **Condition Definition**: "CONDITIONALLY ACCEPTED" denotes verification on local x86_64 emulators (`openhikes_api35` / Android 15) and clean Linux CI builds. Physical device field validation, real GPS hardware execution, and arm64 native testing remain open release gates.

---

## 3. Deferred Verification Items

Before any public Android release, the following deferred verification items must be executed and validated:

| Deferred Item | Prerequisite to Close | Release Gate Impact |
|---|---|---|
| **Swift-to-Rust Functional Parity** | Assigned `macos-26` runner with Xcode executing `swift-parity.yml`. | Gating parity assurance before algorithmic extensions. |
| **Physical Hardware Field Recording** | Multi-hour outdoor hiking tests on physical Pixel, Samsung OneUI, and Xiaomi HyperOS devices. | Gating real GNSS accuracy, sensor noise filtering, and battery life validation. |
| **ARM64 Native Execution** | Execution of the 71 instrumented tests on physical `arm64-v8a` hardware. | Gating hardware ABI validation (currently proven on x86_64 emulator). |
| **Process-Death Restoration Test** | Automated test invoking OS process termination during active recording. | Gating crash recovery verification (store load logic is currently tested). |

---

## 4. Remaining Feature Domains

The remaining capabilities to achieve feature parity with the iOS version include:
- **GPX File Interoperability**: User-facing import/export using Android Storage Access Framework (SAF).
- **Hike Inspection & Statistics**: Full detail view navigation, interactive Canvas elevation profiles, and difficulty ratings.
- **Auto-Pause Detection**: Standstill journal integration during active GPS tracking.
- **Offline Maps & Tile Archives**: Multi-role archive download manager and offline PMTiles/MBTiles raster/vector rendering.
- **Trail Routing & Path Snapping**: Finger-drawn trail gestures and OpenStreetMap graph route solving.
- **Trail Following & HUD**: Active route guidance, off-trail distance calculation, and junction alerts.
- **Geotagged Photography**: In-hike photo capture with EXIF GPS tagging and detail gallery.
- **Community Sharing**: Public hike sharing links and web view integration.
- **Synchronization & Backup**: File-based or cloud backup and restoration.
- **Android Health Connect**: Exercise session export to the Health Connect platform.
- **Glance AppWidgets & Quick Settings**: Home screen glanceables and recording toggle tiles.
- **Wear OS Smartwatch Companion**: Standalone watch recording and bi-directional phone sync.

---

## 5. Proposed Implementation Sequence & Dependencies

```mermaid
graph TD
    classDef completed fill:#e1f5fe,stroke:#0288d1,stroke-width:2px;
    classDef next fill:#e8f5e9,stroke:#388e3c,stroke-width:2px;
    classDef planned fill:#f5f5f5,stroke:#757575,stroke-width:1px;

    S14C[Step 14C: GPS Recording & Room DB v2]:::completed
    CM1[1. GPX Import/Export]:::next
    CM2[2. Hike Detail & Elevation]:::planned
    CM3[3. Auto-Pause Integration]:::planned
    CM4[4. Offline Maps & Downloads]:::planned
    CM5[5. Trail Routing & Planning]:::planned
    CM6[6. Trail Following]:::planned
    CM7[7. Photo Geotagging]:::planned
    CM8[8. Community Sharing]:::planned
    CM9[9. Synchronization]:::planned
    CM10[10. Health Connect]:::planned
    CM11[11. Widgets]:::planned
    CM12[12. Wear OS]:::planned

    S14C --> CM1
    CM1 --> CM2
    CM2 --> CM3
    CM3 --> CM4
    CM4 --> CM5
    CM5 --> CM6
    CM3 --> CM7
    CM2 --> CM8
    CM1 --> CM9
    CM3 --> CM10
    CM3 --> CM11
    CM6 --> CM12
    CM10 --> CM12
```

---

## 6. Candidate Milestones Detail

### Candidate Milestone 1: GPX Import/Export Integration
- **Scope**: User-initiated GPX file import and export via Android Storage Access Framework (SAF).
- **Prerequisites**: Hardened Rust GPX engine in `openhikes-core/src/gpx/` (already complete and fuzz-tested).
- **Dependencies**: Step 14C (Room `HikeDao`, `TrailPointDao`).
- **Deliverables**:
  - SAF `ActivityResultContracts.OpenDocument` (import `.gpx`) and `CreateDocument` (export `.gpx`).
  - Wire `parse_gpx` from Rust core to parse imported XML tracks into `HikeEntity` and `TrailPointEntity` in Room.
  - Wire `write_gpx` from Rust core to serialize completed hikes to GPX 1.1 format.
  - Input size validation guard (32 MiB input cap) before UniFFI copy.
- **Value**: High (enables loading existing GPX tracks into OpenHikes and exporting recorded hikes).

---

### Candidate Milestone 2: Hike Detail Navigation and Elevation Profiles
- **Scope**: Wire library selection to full hike inspection screen with interactive elevation charts.
- **Prerequisites**: `HikeDetailScreen.kt` (already implemented) and `HikeDao.getHikeById`.
- **Dependencies**: Candidate Milestone 1 (GPX tracks available in database).
- **Deliverables**:
  - Connect `onSelectHike = { hikeId -> ... }` in `LibraryScreen` to display `HikeDetailScreen`.
  - Wire `GeoEngine.simplifyCoordinates` and `RouteProfile` cumulative distance calculation to render Canvas elevation profiles.
  - Display summary statistics (total ascent, descent, moving time, average speed, date).
- **Value**: High (enables viewing completed hike details and statistical breakdowns).

---

### Candidate Milestone 3: Auto-Pause Integration
- **Scope**: Live auto-pause standstill detection during GPS recording.
- **Prerequisites**: `TrackJournal.kt` (in `:core:model`), `RecordingController.kt`.
- **Dependencies**: Candidate Milestone 2 (hike lifecycle and recording state machine).
- **Deliverables**:
  - Wire `TrackJournal` standstill evaluator into `RecordingController.onFix()`.
  - When stationary behavior is detected, insert backdated pause boundary without user intervention.
  - Update `RecorderHud` and ongoing notification state with paused status indicators.
- **Value**: High (automatic pause when hikers stop at viewpoints or rest stops).

---

### Candidate Milestone 4: Offline Maps and Regional Downloads
- **Scope**: Multi-role offline country archives and local tile caching.
- **Prerequisites**: MapLibre Native SDK integration.
- **Dependencies**: Candidate Milestone 3.
- **Deliverables**:
  - Multi-role archive format extractor (`basemap`, `detail`, `trails`, `routing`, `places`, `elevation`).
  - Local HTTP or custom protocol handler for MapLibre Native SDK reading PMTiles / MBTiles.
  - Download manager service with pause/resume and storage quota tracking.
- **Value**: Critical (enables true offline map rendering in remote areas without cellular connectivity).

---

### Candidate Milestone 5: Trail Routing and Planning
- **Scope**: Finger-stroke gesture trail drawing and OpenStreetMap graph leg snapping.
- **Prerequisites**: Rust `TrailGraphIndex`, Dijkstra / A* route solver in `openhikes-core`.
- **Dependencies**: Candidate Milestone 4 (offline trail graph data).
- **Deliverables**:
  - Compose `PointerInputScope` gesture canvas for freehand stroke drawing.
  - Wire Rust `TrailGraphIndex` and route solver to snap strokes to OpenStreetMap trail geometries.
  - Overpass API HTTP client for fetching trail graph data when online.
- **Value**: High (enables planning custom hiking routes directly on the map).

---

### Candidate Milestone 6: Trail Following
- **Scope**: Active route guidance and off-trail deviation detection.
- **Prerequisites**: Rust `WatchTrackerHandle` in `openhikes-core/src/follow/`.
- **Dependencies**: Candidate Milestone 5 (planned routes) and Candidate Milestone 3 (GPS tracking).
- **Deliverables**:
  - Real-time off-trail distance calculation against the followed route.
  - Audio and visual alerts when deviating beyond configured distance thresholds.
  - Remaining distance and estimated time of arrival (ETA) calculation.
- **Value**: High (keeps hikers safely on intended trails).

---

### Candidate Milestone 7: Photo Geotagging
- **Scope**: In-hike camera capture and gallery geotagging.
- **Prerequisites**: `HikePhotoEntity.kt` and `HikePhotoDao.kt` in `:core:database`.
- **Dependencies**: Candidate Milestone 3 (active GPS fixes during recording).
- **Deliverables**:
  - Android Photo Picker integration (`PickVisualMedia`) and CameraX capture contract.
  - AndroidX `ExifInterface` GPS coordinate extraction and thumbnail caching.
  - Photo gallery viewer composable linked to `HikePhotoDao`.
- **Value**: Medium (visual hike memory recording).

---

### Candidate Milestone 8: Community Sharing
- **Scope**: Public hike sharing links and web view integration.
- **Prerequisites**: Candidate Milestone 2 (hike detail model).
- **Dependencies**: Candidate Milestone 2.
- **Deliverables**:
  - REST client for community hike links (`https://openhikes.app/<id>`).
  - Deep link handler for opening shared hike URLs directly in the app.
- **Value**: Medium (community trail exploration).

---

### Candidate Milestone 9: Synchronization
- **Scope**: Cross-device hike database backup and file-based export/import.
- **Prerequisites**: Room DB v2 schema.
- **Dependencies**: Candidate Milestone 1 (GPX export) and Candidate Milestone 2.
- **Deliverables**:
  - ZIP archive backup and restore adapter containing Room SQLite export and photo blobs.
  - Storage Access Framework integration for cloud storage providers (Google Drive, Nextcloud).
- **Value**: Medium (device migration and data redundancy).

---

### Candidate Milestone 10: Health Connect
- **Scope**: Workout and exercise record export to Android Health Connect.
- **Prerequisites**: AndroidX Health Connect client library.
- **Dependencies**: Candidate Milestone 3 (completed GPS recordings with duration and distance).
- **Deliverables**:
  - Android Health Connect permission flow (`androidx.health.connect.client`).
  - Export completed hike sessions as `ExerciseSessionRecord` with route coordinates.
- **Value**: Medium (fitness and activity tracking ecosystem integration).

---

### Candidate Milestone 11: Widgets
- **Scope**: Android Home Screen glanceables and Quick Settings control tile.
- **Prerequisites**: Jetpack Glance library (`androidx.glance`).
- **Dependencies**: Candidate Milestone 3 (recording service and state broadcasts).
- **Deliverables**:
  - Home screen app widgets using Jetpack Glance (`GlanceAppWidget`) displaying ongoing hike metrics.
  - Quick Settings recording toggle tile (`TileService`) for instant record start/stop.
- **Value**: Medium (quick access and ambient status visibility).

---

### Candidate Milestone 12: Wear OS
- **Scope**: Standalone Wear OS smartwatch companion application.
- **Prerequisites**: Wear Compose and Google Play Services Wearable Data Layer API.
- **Dependencies**: Candidate Milestone 6 (trail following) and Candidate Milestone 10 (health tracking).
- **Deliverables**:
  - Wear Compose UI optimized for circular and square smartwatch screens.
  - Active workout tracking via **Health Services for Wear OS** (`ExerciseClient`).
  - Wearable Data Layer API (`DataClient`, `ChannelClient`) for syncing recorded walks to the phone.
- **Value**: High (wrist-based trail navigation and standalone recording).

---

## 7. Release-Validation Requirements

Prior to declaring the Android port ready for production release, the following release gates must be fulfilled:

1. **Hardware Field Validation**: Continuous multi-hour GPS recording on physical devices across target OEMs (Google Pixel, Samsung OneUI, Xiaomi HyperOS) to verify battery life and background service stability under aggressive power management.
2. **ARM64 Native Testing**: Full execution of the 71-test instrumentation suite on physical `arm64-v8a` hardware.
3. **Map Attribution & Licensing Compliance**: Replacing the demo vector tile style with production tile sources, displaying compliant OpenStreetMap / ODbL attribution, and bundling third-party open-source license notices.
4. **Crash Recovery & Process-Death Testing**: Verification of automatic session restoration from Room DB v2 checkpoints under simulated OS process kill.
5. **Privacy Policy**: Documenting local Room database persistence, `android:allowBackup` rules, and network tile fetch behavior.
