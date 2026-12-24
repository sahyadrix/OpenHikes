# OpenHikes Android & Wear OS Port: Dependency Map

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Dependency mapping reference (Step 12 design with as-built Step 14C status notes) |
| **Last Reconciled** | 2026-12-24 |

> **Planning & Dependency Reference**: This document maps Apple platform dependencies to their Android ecosystem equivalents. Sections 1–2 record the dependency mapping; Section 3 reconciles the planned 13-module proposal with the actual as-built 10-module Gradle architecture. See [`ARCHITECTURE.md`](ARCHITECTURE.md) for the live module graph.

---

## 1. Apple to Android Dependency Mapping

```mermaid
graph LR
    subgraph Apple Ecosystem [Apple Platform Dependencies]
        SwiftUI[SwiftUI]
        SwiftData[SwiftData]
        MapKit[MapKit]
        CoreLocation[CoreLocation]
        HealthKit[HealthKit]
        ActivityKit[ActivityKit]
        WidgetKit[WidgetKit]
        WatchConn[WatchConnectivity]
        TipKit[TipKit]
        AppIntents[AppIntents]
        Algorithms[swift-algorithms]
        Numerics[swift-numerics]
    end

    subgraph Android Ecosystem [Android / Wear OS Equivalent]
        Compose[Jetpack Compose]
        Room[Jetpack Room SQLite]
        MapLibre[MapLibre Native Android]
        LocationMgr[LocationManager + FGS]
        HealthConn[Health Connect + Wear Health Services]
        OngoingNotif[Ongoing Notification]
        Glance[Jetpack Glance]
        WearData[Wearable Data Layer API]
        Balloon[Compose Coachmark / Balloon]
        AppShortcuts[Android App Shortcuts]
        KotlinStd[Kotlin Collections / stdlib]
        RustCore[Rust Math Core via UniFFI]
    end

    SwiftUI --> Compose
    SwiftData --> Room
    MapKit --> MapLibre
    CoreLocation --> LocationMgr
    HealthKit --> HealthConn
    ActivityKit --> OngoingNotif
    WidgetKit --> Glance
    WatchConn --> WearData
    TipKit --> Balloon
    AppIntents --> AppShortcuts
    Algorithms --> KotlinStd
    Numerics --> RustCore
```

---

## 2. Granular Dependency Translation Matrix

### 2.1 First-Party Platform Frameworks

| Apple Framework | Original Usage | Android & Wear OS Replacement | Target Dependency Coordinates | Status |
|---|---|---|---|---|
| **`SwiftUI`** | Declarative UI, animations, sheets, panels | **Jetpack Compose + Material 3** | `androidx.compose.material3:material3:1.3.1`<br>`androidx.compose.ui:ui:1.7.6` | **As Built** |
| **`SwiftData`** | Local ORM persistence & CloudKit mirroring | **Jetpack Room** (SQLite) | `androidx.room:room-runtime:2.6.1`<br>`androidx.room:room-ktx:2.6.1` | **As Built** |
| **`MapKit`** | Native map rendering, polylines, overlays | **MapLibre Native Android SDK** | `org.maplibre.gl:android-sdk:11.5.1` | **As Built** |
| **`CoreLocation`** | GPS tracking, heading, geofencing | **Android AOSP LocationManager** | Platform standard (`android.location.LocationManager`) | **As Built** |
| **`ActivityKit`** | Dynamic Island & Lock Screen Live Activity | **Ongoing Foreground Notification** | `androidx.core:core-ktx:1.15.0` | **As Built** |
| **`HealthKit`** | Workout recording, active calories, elevation | **Health Connect (Phone)**<br>**Health Services (Wear OS)** | `androidx.health.connect:connect-client:1.1.0-alpha11` | **Planned** |
| **`WidgetKit`** | Home screen widgets (Trail & Trail Stats) | **Jetpack Glance** | `androidx.glance:glance-appwidget:1.1.1` | **Planned** |
| **`WatchConnectivity`** | Phone-Watch communication (`WCSession`) | **Wearable Data Layer API** | `com.google.android.gms:play-services-wearable:18.2.0` | **Planned** |

---

## 3. As-Built vs Proposed Module Graph

### Planned Step 12 Proposal (13 modules)
The initial Step 12 architecture proposal outlined 13 modules including `core:common`, `core:datastore`, `feature:maker`, `feature:settings`, `app-phone`, `app-widget`, and `app-wear`.

### Realized As-Built Architecture (10 modules in `settings.gradle.kts`)
The actual codebase consolidates the architecture into **10 active modules**:

```text
android/
├── app/                        # Application composition, MainActivity, adaptive shells
├── core/
│   ├── model/                  # Domain entities, Geodesy, RouteProfile, TrackJournal
│   ├── rust-core/              # Native Rust engine + UniFFI Kotlin bindings + JNA bridge
│   ├── database/               # Room SQLite persistence (OpenHikesDatabase v2, 6 entities)
│   ├── location/               # LocationTrackingService, RecordingController, RecordingPermissions
│   └── designsystem/           # LiquidGlass styling, Material 3 theme, RoleButton
└── feature/
    ├── map/                    # MapLibre MapScreen, MapStateViewModel, camera restoration
    ├── library/                # LibraryScreen hike list, totals aggregation
    ├── recorder/               # RecorderHud live controls (Pause, Resume, Stop, Discard)
    └── details/                # HikeDetailScreen inspection and Canvas elevation chart
```

### Realized Inter-Module Dependencies
- `:app` depends on all 9 modules.
- `:feature:map` depends on `:core:model`, `:core:database`, `:core:location`, `:core:designsystem`, MapLibre SDK.
- `:feature:recorder` depends on `:core:model`, `:core:database`, `:core:location`, `:core:designsystem`.
- `:feature:library` and `:feature:details` depend on `:core:model`, `:core:database`, `:core:designsystem`.
- `:core:location` depends on `:core:model`, `:core:database`, `:core:rust-core`.
- `:core:database` depends on `:core:model`.
- `:core:rust-core` depends on `:core:model`, JNA.
