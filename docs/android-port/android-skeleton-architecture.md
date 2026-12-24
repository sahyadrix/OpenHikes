# OpenHikes Android Skeleton Architecture & Technical Decisions

This document details the architectural decisions, design choices, and implementation patterns established in the OpenHikes Android project skeleton.

---

## 1. Modular System Architecture

The Android codebase is organized into clear layered modules conforming to modern Android architecture principles:

```text
android/
├── app/                        # Application entry point, MainActivity, adaptive windowing
├── core/
│   ├── model/                  # Pure Kotlin domain entities, Geodesy, RouteProfile, TrackJournal
│   ├── rust-core/              # Rust geographic calculation engine + Kotlin fallback bridge
│   ├── database/               # Room SQLite persistence (HikeEntity, HikeLocalStateEntity, DAOs)
│   ├── location/               # Android LocationManager tracking, Foreground Service, auto-pause
│   └── designsystem/           # Jetpack Compose theme, LiquidGlass styling, RoleButton
└── feature/
    ├── map/                    # MapLibre native map presentation & glass overlays
    ├── library/                # Hike list, history, totals, and search
    ├── recorder/               # Live recording HUD, stats, and pause/stop controls
    └── details/                # Hike inspection, elevation chart, and GPX export
```

---

## 2. Key Architectural Decisions

### 2.1 Pure Android `LocationManager` vs Google Play Services
- **Decision**: Primary location tracking is built on top of native Android `LocationManager` rather than hardcoding `FusedLocationProviderClient`.
- **Rationale**: Enables OpenHikes to run 100% offline and on de-Googled AOSP devices (GrapheneOS, CalyxOS, LineageOS) without external dependencies while retaining high-precision GPS recording.

### 2.2 Selectable Design Modes (Glass, Material Expressive, Hybrid)
- **Decision**: In addition to replicating the original iOS `LiquidGlass` frosted visual styling via `Modifier.liquidGlass()`, the app introduces dynamic theme switching between:
  1. `ThemeMode.GLASS`: Full frosted glass blur with specular border gradients and subtle shadows.
  2. `ThemeMode.MATERIAL_EXPRESSIVE`: Material 3 expressive containers and dynamic tonal palettes.
  3. `ThemeMode.HYBRID`: High-contrast translucent dark/light surfaces blending both aesthetics.

### 2.3 Rust Native Integration with Zero-Cost Kotlin Fallback
- **Decision**: High-performance geographic operations (Douglas-Peucker simplification, Haversine geodesy, DEM hillshading) are implemented in Rust (`core/rust-core`) with an automatic pure-Kotlin fallback (`OpenHikesCoreBridge`).
- **Rationale**: Guarantees fast execution for high-frequency operations on production builds while ensuring that developer workstations and CI runners without an installed Rust toolchain can still compile and test the app seamlessly.

### 2.4 Adaptive Multi-Device Layout (Phones, Foldables & Tablets)
- **Decision**: `MainActivity` leverages `calculateWindowSizeClass()`:
  - **Compact Phone (Portrait)**: Renders `MapScreen` with interactive `BottomSheetScaffold` (`MapSheet` equivalent).
  - **Expanded / Tablet / Landscape**: Automatically transitions to a split screen with a permanent leading `MapSidePanel`.

---

## 3. Verification & Build Commands

- **Run Core Model Tests**:
  `./gradlew :core:model:test`
- **Run Rust Core Bridge Tests**:
  `./gradlew :core:rust-core:test`
- **Assemble Debug APK**:
  `./gradlew assembleDebug`
