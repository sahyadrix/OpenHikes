# OpenHikes Android & Wear OS Feature Parity Checklist

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Reconciled against Swift, Kotlin, and Rust source code |
| **Last Reconciled** | 2026-12-24 |

---

## 1. Core Domain, Geodesy & Native Math

| Feature Item | Code Exists? | Wired into App? | Verified (Where)? | Status Notes |
|---|---|---|---|---|
| WGS84 Geodesy (Haversine distance, Azimuth bearing) | Yes (`geo.rs`, `Geodesy.kt`) | Yes (`GeoEngine`) | CI & Local Unit Tests | **COMPLETE** |
| Web Mercator EPSG:3857 Projection | Yes (`mercator.rs`) | Yes (`RustGeoEngine`) | 232 Rust Tests | **COMPLETE** |
| RouteProfile Spatial Indexing & Cumulative Distances | Yes (`profile.rs`) | No (Stub in `:core:model`) | Rust Unit Tests | **CORE ONLY** |
| Elevation Deadband Filtering (2.5m threshold) | Yes (`elevation.rs`) | No | Rust Unit Tests | **CORE ONLY** |
| Douglas-Peucker Simplification (RDP) | Yes (`simplify.rs`) | Yes (`RustGeoEngine`) | Rust & Kotlin Tests | **COMPLETE** |
| American-Spelling Formatters (`HikeFormatters`) | Yes (`HikeFormatters.kt`) | Yes (`RecorderHud`) | `CoreModelTests.kt` | **COMPLETE** |

---

## 2. Persistence & Database (Room)

| Feature Item | Code Exists? | Wired into App? | Verified (Where)? | Status Notes |
|---|---|---|---|---|
| `HikeEntity` & `HikeDao` (Completed hikes) | Yes (`Entities.kt`) | Yes (`LibraryScreen`) | Emulator Room Tests | **COMPLETE** |
| `HikeLocalStateEntity` & `HikeLocalStateDao` | Yes (`Entities.kt`) | Yes (`OpenHikesDatabase`) | Emulator Room Tests | **COMPLETE** |
| `TrailPointEntity` & `TrailPointDao` | Yes (`Entities.kt`) | Yes (`OpenHikesDatabase`) | Emulator Room Tests | **COMPLETE** |
| `HikePhotoEntity` & `HikePhotoDao` | Yes (`Entities.kt`) | No (UI not started) | Entity Unit Tests | **PARTIAL** |
| `recording_sessions` & `recording_points` (DB v2) | Yes (`Entities.kt`) | Yes (`RecordingStore`) | `RoomRecordingStoreInstrumentedTest` | **COMPLETE** |
| Room Database Migration `MIGRATION_1_2` | Yes (`OpenHikesDatabase.kt`) | Yes (`OpenHikesApplication`) | Emulator Tests | **COMPLETE** |
| Binary `TrackJournal` Replay File on Disk | Yes (`TrackJournal.kt`) | No (Room store used) | `TrackJournalTest.kt` | **PARTIAL** |

---

## 3. Location, GPS Tracking & Background Execution

| Feature Item | Code Exists? | Wired into App? | Verified (Where)? | Status Notes |
|---|---|---|---|---|
| Android `LocationManager` GPS Provider (AOSP, No GMS) | Yes (`LocationTrackingService.kt`) | Yes | Emulator GPS Simulation | **COMPLETE** |
| `LocationTrackingService` Android Foreground Service | Yes (`LocationTrackingService.kt`) | Yes | `RecordingServiceInstrumentedTest` | **COMPLETE** |
| Ongoing Notification with Live Distance & Time | Yes (`LocationTrackingService.kt`) | Yes | `RecordingServiceInstrumentedTest` | **COMPLETE** |
| Mutex-Serialized State Machine (`RecordingController`)| Yes (`RecordingController.kt`) | Yes (`RecorderHud`) | 26 Unit Tests, 6 Instrumented | **COMPLETE** |
| Precision Permission Gate (`FINE` vs `COARSE`) | Yes (`RecordingPermissions.kt`) | Yes (`MainActivity`) | `RecordingPermissionsTest` | **COMPLETE** |
| Automatic Session Crash Recovery | Yes (`RecordingController.restore`) | Yes | Room Store Tests | **COMPLETE** |
| `AutoPauseWatch` Standstill Detector | Yes (`TrackJournal.kt`, `stats.rs`) | No (Not wired to FGS) | `TrackJournalTest.kt` | **PARTIAL** |
| Barometer Relative Pressure Elevation Listener | No | No | None | **NOT STARTED** |

---

## 4. UI, Styling & Design System

| Feature Item | Code Exists? | Wired into App? | Verified (Where)? | Status Notes |
|---|---|---|---|---|
| Material 3 Expressive & LiquidGlass Styling | Yes (`LiquidGlass.kt`, `Theme.kt`) | Yes (`MainActivity`) | Visual Inspection | **COMPLETE** |
| Selectable Theme Modes (`GLASS`, `MATERIAL`, `HYBRID`)| Yes (`Theme.kt`) | Yes (`MainActivity`) | Visual Inspection | **COMPLETE** |
| Primary / Secondary / Destructive `RoleButton` | Yes (`RoleButton.kt`) | Yes (`RecorderHud`) | Visual Inspection | **COMPLETE** |
| Adaptive Navigation (`MapSheet` / `MapSidePanel`) | Yes (`MainActivity.kt`) | Yes | Visual Inspection | **COMPLETE** |

---

## 5. Map & Feature Presentation

| Feature Item | Code Exists? | Wired into App? | Verified (Where)? | Status Notes |
|---|---|---|---|---|
| MapLibre Native SDK Map (`MapScreen`) | Yes (`MapScreen.kt`) | Yes (`MainActivity`) | 9 Startup Tests | **COMPLETE** |
| Camera Center & Zoom Lifecycle Restoration | Yes (`MapStateViewModel.kt`) | Yes | 4 Camera Tests | **COMPLETE** |
| Completed Hikes List (`LibraryScreen`) | Yes (`LibraryScreen.kt`) | Yes (`MainActivity`) | App Instrumented Tests | **COMPLETE** |
| Live Recording HUD Overlay (`RecorderHud`) | Yes (`RecorderHud.kt`) | Yes (`MainActivity`) | App Instrumented Tests | **COMPLETE** |
| Hike Detail Screen with Canvas Elevation Chart | Yes (`HikeDetailScreen.kt`) | No (`onSelectHike = {}`) | Standalone Composable | **PARTIAL** |
| GPX Import (SAF picker, `ACTION_SEND`, `ACTION_VIEW`, Rust parse, Room v4, 200-place cap, OSM provenance) | Yes (`core/gpx`, `RustGpxParser`, `RoomGpxImportStore`) | Yes (`LibraryScreen`, `MainActivity`) | Emulator only: 70 JVM tests, 46 app import instrumentation tests (16 pipeline, 30 UI incl. 12 `ACTION_VIEW`), real system picker checked manually; see `STEP_15A_GPX_IMPORT_VERIFICATION.md` | **PARTIAL** (works end to end on the emulator; no track-choice UI, no OSM facts or Wikidata, imported hikes not yet openable in Hike Detail, no physical device) |
| GPX Export (writer) | Yes (`openhikes-core/gpx/`) | No | 25 Fuzz Replay Tests | **CORE ONLY** |
| Offline Multi-Role Country Archive Downloader | No | No | None | **NOT STARTED** |
| Finger-Stroke Trail Maker with Overpass Leg Router | No (Routing in Rust) | No | None | **CORE ONLY** |

---

## 6. Wear OS, Glanceables & External Integration

| Feature Item | Code Exists? | Wired into App? | Verified (Where)? | Status Notes |
|---|---|---|---|---|
| Wear OS WatchTracker Engine Handle | Yes (`follow.rs`) | No | Rust Tests | **CORE ONLY** |
| Standalone Wear Compose Smartwatch App | No | No | None | **NOT STARTED** |
| Health Services for Wear OS Active Workout Tracking | No | No | None | **NOT STARTED** |
| Google Play Wearable Data Layer Sync | No | No | None | **NOT STARTED** |
| Jetpack Glance Home Screen Widgets | No | No | None | **NOT STARTED** |
| Quick Settings Recording Toggle Tile | No | No | None | **NOT STARTED** |
| Android Health Connect Workout Export | No | No | None | **NOT STARTED** |
| CloudKit Community Web Link REST Bridge | No | No | None | **NOT STARTED** |
| String Resource Localization (20 languages) | No (Literals in Kotlin) | No | None | **NOT STARTED** |
