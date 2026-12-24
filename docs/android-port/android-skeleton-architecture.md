# OpenHikes Android Skeleton Architecture & Technical Decisions

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Historical Step 13 skeleton design with as-built Step 14C corrections |
| **Last Reconciled** | 2026-12-24 |

> **Planning & Design Document**: This document records the foundational architectural decisions made during Step 13. For the complete as-built architecture and data flows as of Step 14C, see [`ARCHITECTURE.md`](ARCHITECTURE.md) and [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md).

---

## 1. Modular System Architecture

The Android codebase is organized into 10 layered modules conforming to modern Android architecture principles:

```text
android/
├── app/                        # Application entry point, MainActivity, adaptive windowing
├── core/
│   ├── model/                  # Pure Kotlin domain entities, Geodesy, RouteProfile, TrackJournal
│   ├── rust-core/              # Rust geographic calculation engine + Kotlin fallback bridge
│   ├── database/               # Room SQLite persistence (OpenHikesDatabase v2, HikeEntity, DAOs)
│   ├── location/               # Android LocationManager tracking, Foreground Service, RecordingController
│   └── designsystem/           # Jetpack Compose theme, LiquidGlass styling, RoleButton
└── feature/
    ├── map/                    # MapLibre native map presentation & glass overlays
    ├── library/                # Hike list, history, totals, and search
    ├── recorder/               # Live recording HUD, stats, and pause/stop controls
    └── details/                # Hike inspection and elevation profile chart
```

---

## 2. Key Architectural Decisions

### 2.1 Pure Android `LocationManager` vs Google Play Services
- **Decision**: Primary location tracking is built on top of native Android `LocationManager` rather than hardcoding `FusedLocationProviderClient`.
- **Rationale**: Android location recording uses AOSP `LocationManager` and does not require Google Play Services for location updates, allowing operation on standard AOSP environments without GMS dependencies while retaining high-precision GPS recording. Note that full offline functionality requires offline maps, which are not yet implemented.

### 2.2 Selectable Design Modes (Glass, Material Expressive, Hybrid)
- **Decision**: In addition to replicating the original iOS `LiquidGlass` frosted visual styling via `Modifier.liquidGlass()`, the app introduces dynamic theme switching between:
  1. `ThemeMode.GLASS`: Full frosted glass blur with specular border gradients and subtle shadows.
  2. `ThemeMode.MATERIAL_EXPRESSIVE`: Material 3 expressive containers and dynamic tonal palettes.
  3. `ThemeMode.HYBRID`: High-contrast translucent dark/light surfaces blending both aesthetics.

### 2.3 Rust Native Integration with Kotlin Fallback
- **Decision**: High-performance geographic operations (Douglas-Peucker simplification, Haversine geodesy, GPX processing, spatial indexing) are implemented in Rust (`core/rust-core`) with an automatic pure-Kotlin fallback (`RustGeoEngine` / `OpenHikesCoreBridge`).
- **As-Built Note**: In CI and production builds, the pinned Rust toolchain (1.100.1) and NDK `26.1.10909125` compile `libopenhikes_ffi.so` for all 4 ABIs. The Kotlin fallback operates on host-JVM test runners where JNA shared objects are absent. DEM hillshading and MVT rasterization are handled natively by MapLibre Native rather than custom Rust rasterizers.

### 2.4 Adaptive Multi-Device Layout (Phones, Foldables & Tablets)
- **Decision**: `MainActivity` leverages `calculateWindowSizeClass()`:
  - **Compact Phone (Portrait)**: Renders `MapScreen` with interactive `BottomSheetScaffold` (`MapSheet` equivalent).
  - **Expanded / Tablet / Landscape**: Automatically transitions to a split screen with a permanent leading `MapSidePanel`.

---

## 3. Verification & Build Commands

See [`DEVELOPER_SETUP.md`](DEVELOPER_SETUP.md) and [`TESTING.md`](TESTING.md) for full instructions:

- **Run Core Model Tests**:
  `./gradlew :core:model:test`
- **Run Rust Core Bridge Tests**:
  `./gradlew :core:rust-core:test`
- **Assemble Debug APK**:
  `./gradlew assembleDebug`
- **Run All Instrumented Tests**:
  `./gradlew connectedDebugAndroidTest`
