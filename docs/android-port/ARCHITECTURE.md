# OpenHikes Android Port: As-Built Architecture

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Authoritative as-built architecture for Steps 13–14C |
| **Last Reconciled** | 2026-12-24 |

---

## 1. System Overview

The OpenHikes Android port brings the core capabilities of the OpenHikes iOS application to Android using modern Jetpack Compose, Room persistence, MapLibre Native map rendering, and a shared native Rust geographic core linked via UniFFI and JNA.

```
┌────────────────────────────────────────────────────────────────────────┐
│                        :app (Application Root)                         │
│   OpenHikesApplication • MainActivity • Navigation • Adaptive Shell   │
└───────┬───────────────────────────────┬────────────────────────┬───────┘
        │                               │                        │
        ▼                               ▼                        ▼
┌───────────────────┐         ┌───────────────────┐    ┌─────────────────┐
│   :feature:map    │         │ :feature:recorder │    │:feature:library │
│ MapScreen, Camera │         │    RecorderHud    │    │  LibraryScreen  │
└───────┬───────────┘         └─────────┬─────────┘    └────────┬────────┘
        │                               │                       │
        │       ┌───────────────────────┴───────────────────────┤
        ▼       ▼                                               ▼
┌────────────────────────────────────────────────────────────────────────┐
│                        :core:location (GPS & Service)                  │
│   LocationTrackingService • RecordingController • RecordingPermissions │
└───────┬───────────────────────────────┬────────────────────────────────┘
        │                               │
        ▼                               ▼
┌───────────────────┐         ┌──────────────────────────────────────────┐
│  :core:database   │         │           :core:rust-core (Native)       │
│ OpenHikesDatabase │         │   GeoRepository • GeoEngine • JNA Bridge │
│ RoomRecordingStore│         │       UniFFI • libopenhikes_ffi.so       │
└───────┬───────────┘         └─────────────────┬────────────────────────┘
        │                                       │
        └───────────────────┬───────────────────┘
                            ▼
┌────────────────────────────────────────────────────────────────────────┐
│                         :core:model (Domain Entities)                  │
│    GeoCoordinate • RouteCoordinate • RecordingState • Formatters       │
└────────────────────────────────────────────────────────────────────────┘
```

---

## 2. Module Graph and Responsibilities

The codebase is structured into **10 Gradle modules** with strict dependency boundaries:

| Module | Namespace | Role & Key Classes | Dependencies |
|---|---|---|---|
| **`:app`** | `app.openhikes` | Application entry point (`OpenHikesApplication`), single Activity (`MainActivity`), adaptive window size layouts (`MapSheet` bottom sheet / `MapSidePanel` tablet row), permissions orchestration. | All 9 modules |
| **`:core:model`** | `app.openhikes.core.model` | Pure Kotlin domain models (`GeoCoordinate`, `RouteCoordinate`, `RecordingState`, `RecordingStatus`, `RecordingFixPolicy`, `FixRejection`, `HikeFormatters`, `TrackJournal`). Zero Android dependencies. | None (base model) |
| **`:core:rust-core`** | `app.openhikes.core.rust` | Native Rust integration (`native/`), UniFFI Kotlin bindings (`openhikes_ffi.kt`), `GeoEngine` interface, `RustGeoEngine` (with JNA fallback), and `GeoRepository`. | `:core:model`, JNA |
| **`:core:database`** | `app.openhikes.core.database` | SQLite persistence via Room (`OpenHikesDatabase` v2, `MIGRATION_1_2`), 6 entities, DAOs, and `RoomRecordingStore`. | `:core:model` |
| **`:core:location`** | `app.openhikes.core.location` | GPS tracking service (`LocationTrackingService`), mutex-serialized recording state machine (`RecordingController`), permission checks (`RecordingPermissions`), and `RecordingRuntime`. | `:core:model`, `:core:database`, `:core:rust-core` |
| **`:core:designsystem`**| `app.openhikes.core.designsystem`| UI theme, LiquidGlass styling (`liquidGlass` modifier), custom buttons (`RoleButton`), typography, and color tokens. | None |
| **`:feature:map`** | `app.openhikes.feature.map` | MapLibre map screen (`MapScreen`), camera state viewmodel (`MapStateViewModel`), camera lifecycle restoration. | `:core:model`, `:core:database`, `:core:location`, `:core:designsystem`, MapLibre SDK |
| **`:feature:recorder`**| `app.openhikes.feature.recorder` | HUD overlay (`RecorderHud`) showing live elapsed time, distance, elevation gain, pace, pause/resume/stop buttons. | `:core:model`, `:core:database`, `:core:location`, `:core:designsystem` |
| **`:feature:library`** | `app.openhikes.feature.library` | Completed hikes list (`LibraryScreen`), total statistics calculation. | `:core:model`, `:core:database`, `:core:designsystem` |
| **`:feature:details`** | `app.openhikes.feature.details` | Completed hike detail view (`HikeDetailScreen`), elevation charts, route overview. | `:core:model`, `:core:database`, `:core:designsystem` |

---

## 3. Rust Core & UniFFI Integration

The native geographic engine lives under `android/core/rust-core/native/`.

```
native/
  core/            openhikes-core: algorithms in pure Rust (`forbid(unsafe_code)`, `libm`)
  ffi/             openhikes-ffi: UniFFI export declarations (`libopenhikes_ffi.so`)
  uniffi-bindgen/  pinned binding generator (UniFFI 0.33)
  fixtures/        GPX test fixtures (12 real, 8 synthetic, 10 hostile)
  parity/          Python reference runner and Swift parity harness
  fuzz/            libFuzzer bodies and corpus replay (separate workspace)
  scripts/         build-android.sh and build-android.ps1
```

### Key Architectural Invariants of the Rust Core:
1. **Deterministic & Self-Contained**: No network access, no system clock, no randomness, no custom `unsafe` code.
2. **Target-Independent Math**: Uses the pure-Rust `libm` crate instead of host libc math functions to ensure identical floating-point results across ARM, x86, Linux, and Windows.
3. **UniFFI + JNA Bridge**: Kotlin interacts with `libopenhikes_ffi.so` via UniFFI-generated C-ABI bindings loaded dynamically through JNA (`com.sun.jna.Native`).
4. **Fallback Mechanism**: `RustGeoEngine` detects native library availability. If JNA fails to load `libopenhikes_ffi.so` (e.g. in host-JVM unit tests), it transparently falls back to pure-Kotlin geodesic math.

---

## 4. Location Ingestion & Recording Pipeline

GPS recording is managed by a foreground service and an actor-like serialized controller:

```
[ Android LocationManager ]
            │ (GPS Location Fix)
            ▼
[ LocationTrackingService ] (Foreground Service + Persistent Notification)
            │
            ▼
[ RecordingController.onFix ] (Holding Mutex)
   ├── 1. Evaluate RecordingFixPolicy (accuracy ≤ 30m, speed ≤ 30m/s)
   ├── 2. Calculate Leg Distance via GeoRepository (Rust Core)
   ├── 3. Accumulate active elapsedRealtimeMs
   ├── 4. Buffer fix point in uncommitted list
   └── 5. Periodic Checkpoint to Room Database (recording_sessions / recording_points)
            │
            ▼
[ StateFlow<RecordingState> ] ──► Observed by RecorderHud & Notification
```

### Components:
- **`LocationTrackingService`**: Runs as a `FOREGROUND_SERVICE_LOCATION` with a persistent notification. Configured as `START_NOT_STICKY` so system kills leave sessions in a recoverable state rather than corrupting data.
- **`RecordingController`**: The single source of truth for recording state. Every mutation holds a coroutine `Mutex`.
- **`RecordingFixPolicy`**: Filters out invalid coordinates, fixes with horizontal accuracy worse than 30 meters, and non-physical speed spikes (> 108 km/h).
- **`RecordingRuntime`**: Application-scoped container providing the shared singleton instances of `RecordingController`, `RecordingStore`, `GeoRepository`, and `OpenHikesDatabase`.

---

## 5. Room Persistence Architecture

Persistence is implemented using AndroidX Room with SQLite:

```
┌────────────────────────────────────────────────────────┐
│                  OpenHikesDatabase (v2)                │
└───────────────────────────┬────────────────────────────┘
                            │
       ┌────────────────────┼────────────────────┐
       ▼                    ▼                    ▼
┌──────────────┐     ┌──────────────┐     ┌──────────────┐
│  HikeEntity  │     │TrailPointEnt.│     │HikePhotoEnt. │
└──────────────┘     └──────────────┘     └──────────────┘
       ▲                    ▲
       │ (On Finalize)      │ (On Finalize)
┌──────┴───────────────┐ ┌──┴────────────────────────────┐
│RecordingSessionEntity│ │    RecordingPointEntity       │
│  status, elapsed_ms, │ │  session_id (FK), sequence,   │
│  distance_meters     │ │  lat, lon, altitude, accuracy │
└──────────────────────┘ └───────────────────────────────┘
```

### Schema & Migration:
- **Entities**:
  1. `hikes`: Finalized hike metadata (title, start/end timestamps, distance, duration, elevation stats).
  2. `trail_points`: Finalized route coordinates with timestamps and elevations.
  3. `hike_photos`: Photo references associated with a hike.
  4. `hike_local_state`: Per-device state (sync status, draft notes).
  5. `recording_sessions`: Live recording state (`RECORDING`, `PAUSED`, `FINALIZED`).
  6. `recording_points`: Raw GPS fixes captured during an active session with foreign-key cascade deletion.
- **Migration**: `MIGRATION_1_2` adds the `recording_sessions` and `recording_points` tables without affecting existing finalized hikes.

---

## 6. MapLibre Map Integration

- **Initialization**: `MapLibre.getInstance(this)` is invoked inside `OpenHikesApplication.onCreate()` before any UI inflation.
- **Map View**: Wrapped in a Compose `AndroidView` inside `MapScreen.kt`.
- **Style Source**: Uses MapLibre's public vector tile demo style (`https://demotiles.maplibre.org/style.json`).
- **Camera Lifecycle**: Camera center (latitude, longitude, zoom, bearing, tilt) is preserved across configuration changes, Activity recreation, and process suspension via `MapStateViewModel`.

---

## 7. Status & Implementation Matrix

| Subsystem / Feature | Implementation Status | Where Verified | Notes |
|---|---|---|---|
| **Rust Core Workspace** | **COMPLETE** | CI & Local Unit Tests (232 tests) | Pure algorithms, UniFFI C-ABI |
| **Rust FFI / JNA Bridge** | **COMPLETE** | Emulator Instrumentation Tests (35 tests) | UniFFI generated bindings loaded via JNA |
| **MapLibre Engine** | **COMPLETE** | Emulator Instrumentation Tests (9 tests) | Demo style, camera state restoration |
| **Foreground GPS Recording** | **COMPLETE** | Emulator Instrumentation Tests (35 tests) | LocationTrackingService, RecordingController |
| **Room Persistence & DB v2** | **COMPLETE** | Emulator Instrumentation Tests (7 tests) | Checkpoints, crash recovery, MIGRATION_1_2 |
| **Adaptive Compose UI** | **COMPLETE** | Local Emulator Visual Inspection | Phone bottom sheet / tablet side-panel |
| **AutoPause / TrackJournal** | **PARTIAL** | Host Unit Tests (`TrackJournalTest.kt`) | Algorithm implemented; not yet wired to live service |
| **Hike Details Screen** | **PARTIAL** | Compiles; standalone composable | `HikeDetailScreen.kt` exists; navigation hook pending |
| **GPX Import** | **IMPLEMENTED** (Step 15A, emulator-verified, partial parity) | `STEP_15A_GPX_IMPORT_VERIFICATION.md` | SAF picker, `ACTION_SEND`, `ACTION_VIEW`, `RustGpxParser`, Room schema v4 |
| **GPX Export** | **PLANNED** | Rust tests only (`gpx/`) | Rust writer complete; no Kotlin UI |
| **Offline Map Tiles** | **PLANNED** | None | Not yet implemented |
| **Wear OS Companion** | **PLANNED** | None | Planned for Phase 7 |
