# OpenHikes Android & Wear OS Port: Apple API Replacements

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | API mapping reference (design targets with as-built Step 14C status notes) |
| **Last Reconciled** | 2026-12-24 |

> **Design & Mapping Reference**: This document maps Apple platform frameworks to their Android equivalents. Items marked **(As Built)** reflect implemented code in Steps 13–14C; items marked **(Target)** represent planned replacements for future milestones. See [`ARCHITECTURE.md`](ARCHITECTURE.md) and [`feature-parity-matrix.md`](feature-parity-matrix.md) for current status.

---

## 1. Core Framework Replacements

```mermaid
graph LR
    subgraph Apple Frameworks
        A1[SwiftUI]
        A2[SwiftData]
        A3[CoreLocation]
        A4[MapKit]
        A5[HealthKit]
        A6[ActivityKit]
        A7[WidgetKit]
        A8[WatchConnectivity]
        A9[TipKit]
        A10[AppIntents]
        A11[CoreMotion]
        A12[CoreHaptics]
    end

    subgraph Android & Wear OS Replacements
        B1[Jetpack Compose & Material 3]
        B2[Jetpack Room SQLite]
        B3[LocationManager / FGS]
        B4[MapLibre Native Android SDK]
        B5[Health Connect & Wear Health Services]
        B6[Ongoing Notification]
        B7[Jetpack Glance AppWidgets]
        B8[Wearable Data Layer API]
        B9[Compose Balloon / Coachmark]
        B10[Android App Shortcuts]
        B11[SensorManager Barometer/Step]
        B12[Android Vibrator & VibrationEffect]
    end

    A1 --> B1
    A2 --> B2
    A3 --> B3
    A4 --> B4
    A5 --> B5
    A6 --> B6
    A7 --> B7
    A8 --> B8
    A9 --> B9
    A10 --> B10
    A11 --> B11
    A12 --> B12
```

---

## 2. Granular API Replacement Dictionary

### 2.1 UI & Presentation (SwiftUI to Jetpack Compose)

| Apple SwiftUI API | Android Jetpack Compose Replacement | Implementation Status |
|---|---|---|
| `View` / `body` | `@Composable fun ...()` | **As Built**: Full Compose UI shell |
| `@State`, `@Binding` | `remember { mutableStateOf() }`, `State<T>`, callbacks | **As Built**: Standard Compose state hoisting |
| `@Observable` / `@Environment` | `StateFlow<T>`, `CompositionLocalProvider` | **As Built**: `StateFlow` in ViewModels and Controllers |
| `NavigationStack` / `NavigationPath` | Jetpack `NavigationCompose` (`NavHost`, `NavBackStackEntry`) | **Target**: `MainActivity` holds root screen scaffolds |
| `.sheet(isPresented:)` | `ModalBottomSheet` (Material 3) / `BottomSheetScaffold` | **As Built**: `BottomSheetScaffold` (`MapSheet`) on phones |
| `MapSidePanel` / adaptive sheet | Split-screen Row layout with window size classes | **As Built**: `MapSidePanel` layout for expanded/tablets |
| `GeometryReader` | `BoxWithConstraints` / `Modifier.onGloballyPositioned` | **As Built**: Window size calculation |
| `Canvas` / `Path` | `androidx.compose.foundation.Canvas`, `Path` | **As Built**: `HikeDetailScreen` elevation chart |
| `Text(timerInterval:)` | `RecordingController` `elapsedRealtimeMs` StateFlow | **As Built**: Live chronometer in `RecorderHud` |
| `.safeAreaInset(edge:)` | `WindowInsets.systemBars`, `Scaffold` `innerPadding` | **As Built**: Edge-to-edge layout padding |
| `UIVisualEffectView` / `MapGlass` | `Modifier.liquidGlass()` | **As Built**: Custom frosted glass styling in `:core:designsystem` |

---

### 2.2 Persistence & Database (SwiftData to Room)

| Apple SwiftData API | Android Room / SQLite Replacement | Implementation Status |
|---|---|---|
| `@Model class Hike` | `@Entity(tableName = "hikes") data class HikeEntity` | **As Built**: `OpenHikesDatabase` v2 |
| `@Attribute(.unique) var id: UUID` | `@PrimaryKey val id: String` | **As Built**: UUID string primary keys |
| `@Relationship(deleteRule: .cascade)` | `@ForeignKey(onDelete = CASCADE)` | **As Built**: `recording_points` cascade to `recording_sessions` |
| `ModelContainer.openHikes(...)` | `OpenHikesDatabase` v2 with `MIGRATION_1_2` | **As Built**: Application-scoped Room singleton |
| `@Query var hikes: [Hike]` | `@Dao fun getAllHikes(): Flow<List<HikeEntity>>` | **As Built**: Reactive DAO Flow |
| `modelContext.insert(hike)` | `@Insert(onConflict = REPLACE) suspend fun insert(...)` | **As Built**: Coroutine DAO operations |
| `modelContext.delete(hike)` | `@Delete suspend fun deleteHikeById(id: String)` | **As Built**: Room DAO deletion |

---

### 2.3 Location & Background Tracking (CoreLocation to LocationManager)

| Apple CoreLocation API | Android Location Replacement | Implementation Status |
|---|---|---|
| `CLLocationManager` | Android AOSP `LocationManager` (`GPS_PROVIDER`) | **As Built**: De-Googled `LocationEngine` |
| `CLBackgroundActivitySession` | `LocationTrackingService` (`FOREGROUND_SERVICE_TYPE_LOCATION`) | **As Built**: Persistent Foreground Service |
| `showsBackgroundLocationIndicator` | Foreground Service Ongoing Notification | **As Built**: Required for continuous capture |
| `didUpdateLocations` delegate | `LocationListener.onLocationChanged(Location)` | **As Built**: Processed via Coroutines in `RecordingController` |
| `CLLocation.coordinate` | `Location.latitude`, `Location.longitude` (`GeoCoordinate`) | **As Built**: Domain coordinates |
| `CLLocation.altitude` | `Location.altitude` | **As Built**: Ellipsoidal height |
| `CLLocation.speed` / `speedAccuracy` | `Location.speed`, `Location.speedAccuracyMetersPerSecond` | **As Built**: Evaluated in `RecordingFixPolicy` |

---

### 2.4 Map & Overlays (MapKit to MapLibre Native)

| Apple MapKit API | Android MapLibre Native Replacement | Implementation Status |
|---|---|---|
| `MKMapView` | `org.maplibre.android.maps.MapView` (`MapScreen`) | **As Built**: OpenGL vector map rendering |
| `MKCoordinateRegion` / `setRegion` | `CameraPosition`, `MapLibreMap.animateCamera(...)` | **As Built**: `MapStateViewModel` lifecycle restoration |
| `MKPolyline` / `MKPolylineRenderer` | MapLibre `LineLayer` + `GeoJsonSource` | **Target**: Planned for recorded track rendering |
| `MKOverlayRenderer` (Custom Tiles) | MapLibre Style JSON vector tile sources | **As Built**: Hosted demo style |
| `MKLocalSearch` | Nominatim / MapLibre Geocoding API | **Target**: Planned for place search |

---

### 2.5 Health & Wearable Integration (HealthKit to Health Connect & Wear Health Services)

| Apple HealthKit & WatchKit API | Android Replacement | Implementation Status |
|---|---|---|
| `HKHealthStore` | `HealthConnectClient.getOrCreate(context)` | **Target**: Planned for Phase 7 |
| `HKWorkoutSession` (Watch) | `ExerciseClient.startExerciseAsync(...)` (Health Services) | **Target**: Planned for Phase 6 |
| `WCSession.default.sendMessage()` | `Wearable.getMessageClient(context).sendMessage()` | **Target**: Planned for Phase 6 |

---

### 2.6 Widgets, Live Activities & Quick Controls

| Apple Widget & ActivityKit API | Android Replacement | Implementation Status |
|---|---|---|
| `WidgetKit` (`StaticConfiguration`) | Jetpack Glance (`GlanceAppWidget`) | **Target**: Planned for Phase 7 |
| `ActivityKit` (Dynamic Island / Live Activity) | Ongoing Foreground Notification with custom layout | **As Built**: Live elapsed time and distance notification |
| `AppIntent` (Control Center Control) | Android Quick Settings Tile (`TileService`) | **Target**: Planned for Phase 7 |

---

### 2.7 Sensors, Haptics & Media

| Apple API | Android Replacement | Implementation Status |
|---|---|---|
| `CMAltimeter` | `SensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)` | **Target**: Planned for relative elevation |
| `PHPickerViewController` | `ActivityResultContracts.PickVisualMedia()` | **Target**: Planned for photo picker |
| `ImageIO` Exif dictionary | `androidx.exifinterface.media.ExifInterface` | **Target**: Planned for geotag inspection |
