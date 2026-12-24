# OpenHikes Android & Wear OS Port: Feature Inventory

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Reconciled against Swift, Kotlin, and Rust source code |
| **Last Reconciled** | 2026-12-24 |

This document provides a granular, feature-by-feature breakdown of all capabilities within the OpenHikes codebase, cross-referencing original Swift source files, Android/Kotlin implementation, native Rust modules, user-visible status in the running application, and verification evidence.

---

## Status Classification
- **COMPLETE**: Implemented in Kotlin/Compose, wired into the running application, and verified by tests.
- **PARTIAL**: Code exists in the Android codebase but is partially wired or unreachable from UI.
- **CORE ONLY**: Implemented and verified in the native Rust core (`openhikes-core`), but not yet wired to Kotlin UI or persistence.
- **NOT STARTED**: Feature exists in iOS Swift codebase but has not been implemented on Android.
- **DEFERRED**: Intentionally postponed pending upstream dependencies or platforms.
- **BLOCKED**: Implementation blocked by unresolved external dependency.

---

## 1. Hike Library & Management
- **Status**: **COMPLETE**
- **Original Swift Source**: `OpenHikes/Hikes/Library/ShownLibrary.swift`, `OpenHikes/Hikes/Library/LibraryTotals.swift`, `OpenHikes/Hikes/Detail/HikeDetailView.swift`, `OpenHikesData/Sources/OpenHikesData/Hikes/Hike.swift`
- **Android / Kotlin Source**: `android/feature/library/src/main/kotlin/app/openhikes/feature/library/LibraryScreen.kt`, `android/core/database/src/main/kotlin/app/openhikes/core/database/OpenHikesDatabase.kt` (`HikeDao`)
- **Rust Components**: None (Standard Room SQLite queries and Kotlin data flow)
- **User-Visible Functionality**: Displays list of recorded hikes with distance, duration, elevation, and date; computes aggregate library totals.
- **Persistence**: Reads and writes `hikes` table via Room `HikeDao.getAllHikes()`.
- **Test Evidence**: Android instrumentation tests in `:app` and Room unit tests in `:core:database`.
- **Missing Work**: `onSelectHike` navigation callback in `LibraryScreen` is currently a no-op (`{}`).

---

## 2. GPS Recording & Live Tracking
- **Status**: **COMPLETE** (Verified on emulator with simulated GPS; physical outdoor testing deferred)
- **Original Swift Source**: `OpenHikes/Map/Location/BackgroundTrailTracker.swift`, `OpenHikes/Map/Location/TrailRecorder.swift`, `OpenHikes/Recording/RecordingAssembly.swift`
- **Android / Kotlin Source**: `android/core/location/src/main/kotlin/app/openhikes/core/location/LocationTrackingService.kt`, `RecordingController.kt`, `RecordingPermissions.kt`, `android/feature/recorder/src/main/kotlin/app/openhikes/feature/recorder/RecorderHud.kt`
- **Rust Components**: `android/core/rust-core/src/main/kotlin/app/openhikes/core/rust/GeoRepository.kt` → UniFFI `ffiLegDistances` / `calculateDistance`
- **User-Visible Functionality**: Start, pause, resume, stop, and discard recording from `RecorderHud`; ongoing notification with live elapsed time and distance.
- **Persistence**: Real-time checkpoints in `recording_sessions` and `recording_points` Room tables; crash recovery on process restart.
- **Test Evidence**: 26 unit tests in `RecordingControllerTest.kt`, 9 service instrumentation tests in `RecordingServiceInstrumentedTest.kt`, 6 controller tests in `RecordingControllerRustInstrumentedTest.kt`.
- **Missing Work**: Multi-hour physical field test with real GNSS receiver and OEM background battery managers.

---

## 3. Auto-Pause & Standstill Detection
- **Status**: **PARTIAL**
- **Original Swift Source**: `OpenHikes/Recording/AutoPauseWatch.swift`, `OpenHikes/Recording/TrackJournal.swift`, `OpenHikesShared/Recording/AutoPausePolicy.swift`
- **Android / Kotlin Source**: `android/core/model/src/main/kotlin/app/openhikes/core/model/TrackJournal.kt`
- **Rust Components**: `android/core/rust-core/native/core/src/stats.rs`, `trail_runs.rs`
- **User-Visible Functionality**: None in running app (manual pause/resume works via UI; automatic standstill detection is not wired into `RecordingController`).
- **Persistence**: None wired.
- **Test Evidence**: `TrackJournalTest.kt` (1 unit test), Rust unit tests in `stats.rs`.
- **Missing Work**: Wire `TrackJournal` standstill evaluator into `RecordingController.onFix()`.

---

## 4. Trail Following & Waypoint Navigation
- **Status**: **CORE ONLY**
- **Original Swift Source**: `OpenHikes/Map/Location/BackgroundTrailTracker.swift`, `OpenHikes/Hikes/Walks/TrailWalkSession.swift`, `OpenHikes/Hikes/Walks/Junctions/JunctionGuide.swift`, `OpenHikesShared/Trails/JunctionAnnouncer.swift`
- **Android / Kotlin Source**: `android/core/model/src/main/kotlin/app/openhikes/core/model/RouteProfile.kt` (stub)
- **Rust Components**: `android/core/rust-core/native/core/src/follow.rs` (`WatchTrackerHandle`, nearest-segment projection), `profile.rs`
- **User-Visible Functionality**: None.
- **Persistence**: None.
- **Test Evidence**: Rust tests in `follow.rs` and `profile.rs`.
- **Missing Work**: Create trail following session controller in Kotlin, off-trail warning HUD, and audio junction announcements.

---

## 5. Trail Maker & Overpass Routing
- **Status**: **CORE ONLY**
- **Original Swift Source**: `OpenHikes/Hikes/Maker/Tracing/TrailStrokeTracer.swift`, `OpenHikes/Recording/Overpass*.swift`, `OpenHikes/Hikes/Maker/TrailDraftController.swift`
- **Android / Kotlin Source**: None.
- **Rust Components**: `android/core/rust-core/native/core/src/graph.rs`, `routing.rs`, `matching.rs` (`TrailGraphIndex`, Dijkstra / A* route solver)
- **User-Visible Functionality**: None.
- **Persistence**: None.
- **Test Evidence**: Rust routing and graph tests in `routing.rs` and `matching.rs`.
- **Missing Work**: Compose pointer-input stroke tracing canvas, Overpass API client, and trail draft management.

---

## 6. Route Editing & Assembly
- **Status**: **NOT STARTED**
- **Original Swift Source**: `OpenHikesData/Sources/OpenHikesData/Hikes/RouteAssembly.swift`, `RouteTrim.swift`, `RouteStep.swift`
- **Android / Kotlin Source**: None.
- **Rust Components**: RDP simplification in `simplify.rs` (`ffiSimplifyRdp`).
- **User-Visible Functionality**: None.
- **Missing Work**: Implement non-destructive route trimming and step editing in Kotlin/Compose.

---

## 7. Vector Tile Engine & Offline Maps
- **Status**: **PARTIAL** (Online MapLibre SDK complete; Offline tile archives not started)
- **Original Swift Source**: `OpenHikes/Tiles/Vector/`, `OpenHikes/Tiles/Countries/OfflineCountries.swift`, `OfflineCountryStore.swift`
- **Android / Kotlin Source**: `android/feature/map/src/main/kotlin/app/openhikes/feature/map/MapScreen.kt`, `MapStateViewModel.kt`
- **Rust Components**: None in Rust workspace (MVT rasterization is handled natively by MapLibre C++ engine).
- **User-Visible Functionality**: Renders remote demo vector map (`https://demotiles.maplibre.org/style.json`), pan, double-tap zoom, two-finger pinch zoom, camera state restoration.
- **Persistence**: In-memory and disk cache managed by MapLibre Native SDK.
- **Test Evidence**: 9 instrumentation tests in `MapLibreStartupInstrumentedTest.kt`.
- **Missing Work**: Multi-role offline country archive downloader (`basemap`, `detail`, `trails`, `routing`, `places`, `elevation`) and local PMTiles/MBTiles protocol handler.

---

## 8. DEM Relief Shading & Contours
- **Status**: **NOT STARTED**
- **Original Swift Source**: `OpenHikes/Tiles/Relief/ReliefShading.swift`, `ReliefContours.swift`, `ReliefHeights.swift`
- **Android / Kotlin Source**: None.
- **Rust Components**: None (MVT hillshading / Marching Squares not implemented in Rust workspace).
- **Missing Work**: Integration with raster-DEM tile layers in MapLibre style JSON.

---

## 9. Photos & Exif Geotagging
- **Status**: **NOT STARTED** (Data entities exist; UI not started)
- **Original Swift Source**: `OpenHikes/Photos/Gallery/PhotoGallery.swift`, `HikePhotoPicker.swift`, `OpenHikesData/Sources/OpenHikesData/Photos/HikePhoto.swift`
- **Android / Kotlin Source**: `android/core/database/src/main/kotlin/app/openhikes/core/database/entity/Entities.kt` (`HikePhotoEntity`, `HikePhotoDao`)
- **Rust Components**: None.
- **User-Visible Functionality**: None.
- **Missing Work**: Photo picker integration (`PickVisualMedia`), ExifInterface GPS tagging, and Compose gallery viewer.

---

## 10. Community Sharing & Web Links
- **Status**: **NOT STARTED**
- **Original Swift Source**: `OpenHikes/Community/Transport/CloudKitCommunityTransport.swift`, `OpenHikes/Community/Links/HikeShareLink.swift`
- **Android / Kotlin Source**: None.
- **Rust Components**: None.
- **User-Visible Functionality**: None.
- **Missing Work**: REST client for public hike sharing API or CloudKit Web Services adapter.

---

## 11. GPX Import & Export
- **Status**: **CORE ONLY**
- **Original Swift Source**: `OpenHikes/Hikes/GPX/GPXImport.swift`, `OpenHikes/Hikes/GPX/GPXExport.swift`, `GPXDocument.swift`
- **Android / Kotlin Source**: None.
- **Rust Components**: `android/core/rust-core/native/core/src/gpx/` (`parser.rs`, `writer.rs`, `sanitize.rs`, `validate.rs`)
- **User-Visible Functionality**: None.
- **Test Evidence**: 25 fuzz corpus replay tests, 10 hostile XML test cases, property tests in `core/tests/properties.rs`.
- **Missing Work**: Storage Access Framework (SAF) `OpenDocument` and `CreateDocument` intents in Kotlin, connecting `parse_gpx` / `write_gpx` to `HikeDao`.

---

## 12. Health & Workout Integration
- **Status**: **NOT STARTED**
- **Original Swift Source**: `OpenHikes/Health/HealthKitBridge.swift`, `WorkoutTracker.swift`
- **Android / Kotlin Source**: None.
- **Rust Components**: None.
- **User-Visible Functionality**: None.
- **Missing Work**: Android Health Connect permissions and workout record insertion (`HealthConnectClient`).

---

## 13. Glanceables & App Widgets
- **Status**: **PARTIAL** (Ongoing notification complete; Glance AppWidgets not started)
- **Original Swift Source**: `OpenWidget/TrailWidget.swift`, `OpenWidget/TrailStatsWidget.swift`, `OpenWidget/HikeLiveActivity.swift`
- **Android / Kotlin Source**: `android/core/location/src/main/kotlin/app/openhikes/core/location/LocationTrackingService.kt` (Ongoing Notification)
- **Rust Components**: None.
- **User-Visible Functionality**: Foreground notification displays live elapsed time, distance, and recording actions.
- **Test Evidence**: `RecordingServiceInstrumentedTest.kt`.
- **Missing Work**: Home screen widgets via Jetpack Glance (`GlanceAppWidget`) and Quick Settings recording tile (`TileService`).

---

## 14. Wear OS Companion App
- **Status**: **NOT STARTED** (Rust math handles exist; Wear app not started)
- **Original Swift Source**: `OpenHikesWatch/`, `OpenHikesShared/Watch/`, `OpenHikesWatchWidgets/`
- **Android / Kotlin Source**: None.
- **Rust Components**: `android/core/rust-core/native/core/src/follow.rs` (`WatchTrackerHandle`)
- **Missing Work**: Wear OS module, Wear Compose UI, Health Services `ExerciseClient`, Wearable Data Layer API sync.

---

## 15. Settings & Design System
- **Status**: **PARTIAL**
- **Original Swift Source**: `OpenHikes/Settings/SettingsScreen.swift`, `StoredSettings.swift`
- **Android / Kotlin Source**: `android/core/designsystem/src/main/kotlin/app/openhikes/core/designsystem/Theme.kt`, `LiquidGlass.kt`, `RoleButton.kt`
- **Rust Components**: None.
- **User-Visible Functionality**: In-memory theme mode switching (`ThemeMode.GLASS`, `ThemeMode.MATERIAL_EXPRESSIVE`, `ThemeMode.HYBRID`), LiquidGlass modifier.
- **Missing Work**: Persistent settings repository (`DataStore`), unit preferences (metric/imperial), map style selection.

---

## 16. Accessibility & Localization
- **Status**: **NOT STARTED**
- **Original Swift Source**: `OpenHikes/General/Accessibility/`, `OpenHikes/General/Localizable.xcstrings` (20 languages)
- **Android / Kotlin Source**: Hardcoded English string literals with typographic apostrophes `’` in Compose UI.
- **Missing Work**: Extract string resources to `res/values/strings.xml`, provide localized translations, add Compose semantics for screen readers (TalkBack).
