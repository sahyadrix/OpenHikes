# OpenHikes Android & Wear OS Port: Feature Parity Matrix & Roadmap

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Reconciled against Swift, Kotlin, and Rust source code |
| **Last Reconciled** | 2026-12-24 |

---

## 1. Feature Parity Matrix

This matrix reconciles all major OpenHikes feature domains against the actual codebase as of Step 14C.

| Domain / Feature | Original Swift Source | Android / Kotlin Implementation | Native Rust Implementation | Parity Status | User-Visible in App? | Test Evidence |
|---|---|---|---|---|---|---|
| **Hike Library & Totals** | `OpenHikes/Hikes/Library/` | `LibraryScreen.kt`, `HikeDao` | None (SQLite) | **COMPLETE** | Yes (List & Totals) | App Instrumentation, Room Tests |
| **GPS Track Recording** | `OpenHikes/Map/Location/` | `LocationTrackingService.kt`, `RecordingController.kt` | `geo.rs` via `GeoRepository` | **COMPLETE** | Yes (`RecorderHud`) | 35 Emulator Tests, 31 Unit Tests |
| **Map Rendering & Gestures** | `OpenHikes/Tiles/Vector/` | `MapScreen.kt`, `MapStateViewModel.kt` | None (MapLibre C++) | **PARTIAL** | Yes (Remote Demo Map) | 9 MapLibre Startup Tests |
| **Ongoing Notification HUD** | `OpenWidget/HikeLiveActivity.swift` | `LocationTrackingService.kt` | None | **COMPLETE** | Yes (Live Notification) | `RecordingServiceInstrumentedTest.kt` |
| **Adaptive Layouts** | `TrailingBarColumn.swift`, `MapSheet.swift` | `MainActivity.kt` (`MapSheet` / `MapSidePanel`) | None | **COMPLETE** | Yes (Phone / Tablet) | Visual Verification |
| **Geodesy & Math Engine** | `RouteGeometry.swift`, `Mercator.swift` | `Geodesy.kt`, `RustGeoEngine.kt` | `geo.rs`, `mercator.rs` | **COMPLETE** | Yes (via Rust GeoEngine) | 232 Rust Tests, 8 JVM Tests |
| **Auto-Pause Standstill Engine**| `OpenHikes/Recording/AutoPauseWatch.swift` | `TrackJournal.kt` (in `:core:model`) | `stats.rs`, `trail_runs.rs` | **PARTIAL** | No (Code not wired to service) | `TrackJournalTest.kt` |
| **Hike Detail & Elevation Chart**| `OpenHikes/Hikes/Detail/HikeDetailView.swift`| `HikeDetailScreen.kt` | `profile.rs`, `elevation.rs` | **PARTIAL** | No (Navigation hook no-op) | Composable compiles standalone |
| **GPX Import** | `OpenHikes/Hikes/GPX/` | `core/gpx`, `RustGpxParser`, `RoomGpxImportStore`, `LibraryScreen` | `gpx/` (`parser.rs`, additive OSM link field) | **PARTIAL** (emulator-verified; no track-choice UI, OSM facts/Wikidata not imported, no physical device) | Yes (Import GPX, `ACTION_SEND`, `ACTION_VIEW`) | Step 15A: 70 JVM, 46 app import instrumentation tests, 21 Room tests |
| **GPX Export** | `OpenHikes/Hikes/GPX/` | None | `gpx/` (`writer.rs`) | **CORE ONLY** | No | 25 Fuzz Replay Tests, Hostile Fixtures |
| **Trail Following & HUD** | `OpenHikes/Hikes/Walks/` | `RouteProfile.kt` (stub) | `follow.rs`, `profile.rs` | **CORE ONLY** | No | Rust `follow.rs` tests |
| **Overpass Route Solver & Graph**| `OpenHikes/Recording/Overpass*.swift` | None | `graph.rs`, `routing.rs`, `matching.rs` | **CORE ONLY** | No | Rust routing and graph tests |
| **Finger Trail Maker** | `OpenHikes/Hikes/Maker/Tracing/` | None | `simplify.rs` (RDP) | **CORE ONLY** | No | Rust RDP tests |
| **Offline Map Archives** | `OpenHikes/Tiles/Countries/` | None | None | **NOT STARTED**| No | None |
| **Relief Shading & Contours** | `OpenHikes/Tiles/Relief/` | None | None | **NOT STARTED**| No | None |
| **Photo Geotagging & Gallery** | `OpenHikes/Photos/Gallery/` | `HikePhotoEntity.kt` (Database only) | None | **NOT STARTED**| No | Entity unit tests |
| **Community Sharing & Links** | `OpenHikes/Community/` | None | None | **NOT STARTED**| No | None |
| **Health Connect Integration** | `OpenHikes/Health/` | None | None | **NOT STARTED**| No | None |
| **Glance AppWidgets** | `OpenWidget/TrailWidget.swift` | None | None | **NOT STARTED**| No | None |
| **Quick Settings Toggle Tile** | `OpenWidget/HikeRecordingControl.swift` | None | None | **NOT STARTED**| No | None |
| **Wear OS Companion App** | `OpenHikesWatch/` | None | `follow.rs` (`WatchTrackerHandle`) | **NOT STARTED**| No | Rust `WatchTrackerHandle` tests |
| **Localization & Accessibility**| `OpenHikes/General/` (20 languages) | Hardcoded English string literals | None | **NOT STARTED**| No | None |

---

## 2. Roadmap and Step-to-Phase Mapping

The porting effort follows sequential verified milestones:

```mermaid
gantt
    title OpenHikes Android Port Roadmap & Milestone Mapping
    dateFormat  YYYY-MM-DD
    section Completed Milestones
    Step 13: Rust Core Math, Geodesy & UniFFI (Complete)        :done, s13, 2026-01-01, 2026-02-01
    Step 14A: MapLibre Engine Init & Camera State (Complete)    :done, s14a, 2026-02-01, 2026-02-15
    Step 14B: Rust Core Integration via JNA (Complete)          :done, s14b, 2026-02-15, 2026-03-01
    Step 14C: GPS Recording, Service & Room DB v2 (Complete)    :done, s14c, 2026-03-01, 2026-03-20
    Documentation Reconciliation (Steps A, B, C) (Complete)     :done, doc, 2026-03-20, 2026-03-25
    section Planned Milestones
    Step 14D: GPX Import/Export via Storage Access Framework     :active, s14d, 2026-03-25, 20d
    Step 14E: Hike Detail Navigation, Elevation & Profiles      :s14e, after s14d, 20d
    Step 15: Full Library Lifecycle & Auto-Pause Integration     :s15, after s14e, 25d
    Future Phase 6: Offline Map Archive Downloader & Storage     :p6, after s15, 30d
    Future Phase 7: Photos, Geotagging & Exif Integration        :p7, after p6, 20d
    Future Phase 8: Wear OS Companion, Glance Widgets & Health   :p8, after p7, 35d
```

### Detailed Milestone Definitions
- **Step 13 (Rust Core Engine)**: Pure geodesy, Mercator math, GPX parsing/exporting, track statistics, elevation deadband filtering, and UniFFI bindings. *(COMPLETED / CONDITIONALLY ACCEPTED)*
- **Step 14A (MapLibre Engine Startup)**: MapLibre SDK initialization, demo vector tile rendering, camera restoration across Activity lifecycle. *(COMPLETED / CONDITIONALLY ACCEPTED)*
- **Step 14B (Rust Core Application Integration)**: `GeoEngine` / `RustGeoEngine` bridge loading native `.so` via JNA with Kotlin fallback, `GeoRepository` coroutine wrapper. *(COMPLETED / CONDITIONALLY ACCEPTED)*
- **Step 14C (GPS Recording & Live Statistics)**: `LocationTrackingService` foreground service, `RecordingController` state machine, Room DB v2 with checkpoints and session recovery, `RecorderHud` controls. *(COMPLETED / CONDITIONALLY ACCEPTED)*
- **Step 14D (Planned - GPX Import & Export)**: Storage Access Framework (SAF) document picker and creation intents in Kotlin, connecting `parse_gpx` and `write_gpx` from the Rust core into Room `HikeDao`.
- **Step 14E (Planned - Hike Details & Profiles)**: Wire `onSelectHike` navigation from `LibraryScreen` to `HikeDetailScreen`, integrate Canvas elevation profile charts and `RouteProfile` statistics.
- **Step 15 (Planned - Auto-Pause & Trail Following)**: Wire `TrackJournal` standstill auto-pause into live `RecordingController`, add trail following off-route detection.
