# OpenHikes Android & Wear OS Port: Dependency Map

This document defines the complete dependency graph and ecosystem translation from Apple platforms (iOS, iPadOS, watchOS) to the Android and Wear OS ecosystem.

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
        FusedLoc[FusedLocationProviderClient + FGS]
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
    CoreLocation --> FusedLoc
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

| Apple Framework | Original Usage | Android & Wear OS Replacement | Target Dependency Coordinates |
|---|---|---|---|
| **`SwiftUI`** | Declarative UI, animations, sheets, panels | **Jetpack Compose + Material 3** | `androidx.compose.material3:material3:1.3.1`<br>`androidx.compose.ui:ui:1.7.6` |
| **`SwiftData`** | Local ORM persistence & CloudKit mirroring | **Jetpack Room** (SQLite) | `androidx.room:room-runtime:2.6.1`<br>`androidx.room:room-ktx:2.6.1` |
| **`MapKit`** | Native map rendering, polylines, overlays | **MapLibre Native Android SDK** | `org.maplibre.gl:android-sdk:11.5.1` |
| **`CoreLocation`** | GPS tracking, heading, geofencing | **Google Play Services Location** | `com.google.android.gms:play-services-location:21.3.0` |
| **`HealthKit`** | Workout recording, active calories, elevation | **Health Connect (Phone)**<br>**Health Services (Wear OS)** | `androidx.health.connect:connect-client:1.1.0-alpha11`<br>`androidx.health:health-services-client:1.1.0-alpha04` |
| **`ActivityKit`** | Dynamic Island & Lock Screen Live Activity | **Ongoing Foreground Notification** (Custom `RemoteViews` / Android 16 Rich Notifications) | `androidx.core:core-ktx:1.15.0` |
| **`WidgetKit`** | Home screen widgets (Trail & Trail Stats) | **Jetpack Glance** | `androidx.glance:glance-appwidget:1.1.1`<br>`androidx.glance:glance-material3:1.1.1` |
| **`WatchConnectivity`** | Phone-Watch communication (`WCSession`) | **Wearable Data Layer API** | `com.google.android.gms:play-services-wearable:18.2.0` |
| **`TipKit`** | Contextual first-run onboarding tips | **Compose Balloon** / Custom Coachmarks | `com.github.skydoves:balloon-compose:1.6.8` |
| **`AppIntents`** | Siri shortcuts & Control Center toggles | **Android App Shortcuts & Quick Settings Tile** | `androidx.core:core-shortcuts:1.0.0` |
| **`UniformTypeIdentifiers`** | GPX file type export & import validation | Android MIME type `application/gpx+xml` | Platform standard |
| **`ImageIO` / `PhotosUI`** | Photo Exif metadata reading & Photo Picker | **AndroidX ExifInterface** + Android Photo Picker | `androidx.exifinterface:exifinterface:1.3.7`<br>`androidx.activity:activity-compose:1.9.3` |
| **`CoreHaptics`** | Tactical haptic vibrations during navigation | **Android Vibrator / VibrationEffect** | Platform standard |

---

### 2.2 Third-Party Swift Packages

| Swift Package | Original Role | Recommended Android Solution | Rationale |
|---|---|---|---|
| **`apple/swift-algorithms`** | `x.indexed()`, chunking, permutations | **Kotlin Standard Library** (`withIndex()`, `chunked()`, `zipWithNext()`) | Kotlin standard library natively provides full parity. |
| **`apple/swift-collections`** | `Deque` (Double-ended queue) for location filtering | **Java/Kotlin `ArrayDeque`** | High-performance, zero external dependency. |
| **`apple/swift-numerics`** | `isApproximatelyEqual(to:absoluteTolerance:)` | **Custom Kotlin Extension / Rust Math Core** | `Float.isApproximatelyEqual` utility function matching IEEE 754 precision. |

---

## 3. Proposed Gradle Multi-Module Project Structure

To maintain separation of concerns and maximize code reuse between Android Phone, Tablet, and Wear OS, the project is structured as a multi-module Gradle build:

```text
OpenHikes-Android/
├── settings.gradle.kts
├── build.gradle.kts
├── core/
│   ├── model/                  # Domain entities (Hike, Coordinate, RouteProfile)
│   ├── common/                 # Dispatchers, logging, extensions, math utilities
│   ├── database/               # Room entities, DAOs, TypeConverters, migrations
│   ├── datastore/              # User preferences, StoredSettings, tile choices
│   ├── location/               # GPS tracking engine, AutoPause, TrackJournal
│   └── rust-core/              # Rust NDK crate (MVT rasterizer, DEM hillshading, geodesy)
├── feature/
│   ├── map/                    # MapLibre presentation, layer controllers, stroke tracing
│   ├── library/                # Hike list, history, totals, search, sorting
│   ├── recorder/               # Recording HUD, controls, camera capture, stop flow
│   ├── maker/                  # Trail maker, finger tracing, Overpass router
│   ├── details/                # Hike inspection, elevation charts, stats, GPX export
│   └── settings/               # Offline downloads, units, auto-save options
├── app-phone/                  # Phone & Tablet application target (Application composition)
├── app-widget/                 # Jetpack Glance widgets (Trail & Stats widgets)
└── app-wear/                   # Wear OS smartwatch standalone application
```

---

## 4. Inter-Module Dependency Rules

```mermaid
graph TD
    AppPhone[app-phone] --> FeatureMap[feature:map]
    AppPhone --> FeatureLibrary[feature:library]
    AppPhone --> FeatureRecorder[feature:recorder]
    AppPhone --> FeatureMaker[feature:maker]
    AppPhone --> FeatureDetails[feature:details]
    AppPhone --> FeatureSettings[feature:settings]
    AppPhone --> CoreDatabase[core:database]
    AppPhone --> CoreLocation[core:location]
    AppPhone --> AppWidget[app-widget]

    AppWear[app-wear] --> CoreModel[core:model]
    AppWear --> CoreLocation[core:location]
    AppWear --> CoreRust[core:rust-core]

    FeatureMap --> CoreModel
    FeatureMap --> CoreDatabase
    FeatureMap --> CoreRust

    FeatureRecorder --> CoreLocation
    FeatureRecorder --> CoreDatabase

    CoreDatabase --> CoreModel
    CoreLocation --> CoreModel
    CoreLocation --> CoreRust
```

1. **`core:model`** has no Android dependencies and can be compiled as pure Kotlin (or Kotlin Multiplatform).
2. **`core:rust-core`** exposes Rust functions through UniFFI bindings and is imported by `core:location` and `feature:map`.
3. **`app-phone`** and **`app-wear`** communicate over `com.google.android.gms:play-services-wearable` using standardized JSON / Protocol Buffer payloads defined in `core:model`.
