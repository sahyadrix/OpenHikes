# OpenHikes Android & Wear OS Port: Apple API Replacements

This document provides a comprehensive, 1:1 replacement dictionary for all Apple-specific APIs used across the iOS, iPadOS, and watchOS targets of OpenHikes.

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
        B3[FusedLocationProviderClient + FGS]
        B4[MapLibre Native Android SDK]
        B5[Health Connect & Wear Health Services]
        B6[Ongoing Notification & MediaStyle]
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

| Apple SwiftUI API | Android Jetpack Compose Replacement | Implementation Notes |
|---|---|---|
| `View` / `body` | `@Composable fun ...()` | Declarative UI unit |
| `@State`, `@Binding` | `remember { mutableStateOf() }`, `State<T>`, callbacks | Standard Compose state hoisting |
| `@Observable` / `@Environment` | `StateFlow<T>`, `CompositionLocalProvider` | ViewModels emit `StateFlow`, injected via Hilt/Koin |
| `NavigationStack` / `NavigationPath` | Jetpack `NavigationCompose` (`NavHost`, `NavBackStackEntry`) | Type-safe navigation routes |
| `.sheet(isPresented:)` | `ModalBottomSheet` (Material 3) | Bottom sheet for `MapSheet` |
| `MapSidePanel` / adaptive sheet | `SupportingPaneScaffold` / `ListDetailPaneScaffold` | Jetpack Compose Adaptive layouts |
| `GeometryReader` | `BoxWithConstraints` / `Modifier.onGloballyPositioned` | Window size & bounds inspection |
| `Canvas` / `Path` | `androidx.compose.foundation.Canvas`, `androidx.compose.ui.graphics.Path` | Route profile & elevation rendering |
| `Text(timerInterval:)` | Custom Compose chronometer or `LaunchedEffect(Unit)` tick | Active elapsed time ticker |
| `.safeAreaInset(edge:)` | `WindowInsets.systemBars`, `WindowInsets.safeDrawing` | Edge-to-edge layout padding |
| `UIVisualEffectView` / `MapGlass` | `Modifier.blur(radius)` or Material 3 Surface with alpha | Frosted glass look on map controls |

---

### 2.2 Persistence & Database (SwiftData to Room)

| Apple SwiftData API | Android Room / SQLite Replacement | Implementation Notes |
|---|---|---|
| `@Model class Hike` | `@Entity(tableName = "hikes") data class HikeEntity` | Room table mapping |
| `@Attribute(.unique) var id: UUID` | `@PrimaryKey val id: String` | String UUID primary key |
| `@Relationship(deleteRule: .cascade)` | `@ForeignKey(onDelete = CASCADE)` | Relational foreign key enforcement |
| `@Attribute(.externalStorage)` | File-based storage + file path column | Polylines saved as compressed binary files |
| `ModelContainer.openHikes(...)` | `Room.databaseBuilder(context, AppDatabase::class.java, "openhikes.db")` | Room database instantiation |
| `@Query var hikes: [Hike]` | `@Dao fun getHikes(): Flow<List<HikeEntity>>` | Reactive database streams |
| `modelContext.insert(hike)` | `@Insert(onConflict = REPLACE) suspend fun insert(hike: HikeEntity)` | Asynchronous Room DAO operations |
| `modelContext.delete(hike)` | `@Delete suspend fun delete(hike: HikeEntity)` | Cascading entity deletion |

---

### 2.3 Location & Background Tracking (CoreLocation to FusedLocation)

| Apple CoreLocation API | Android Location Replacement | Implementation Notes |
|---|---|---|
| `CLLocationManager` | `LocationServices.getFusedLocationProviderClient(context)` | High-accuracy Google Play Location API |
| `CLBackgroundActivitySession` | **Foreground Service** with `ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION` | Mandatory ongoing notification |
| `showsBackgroundLocationIndicator` | Ongoing system status bar icon for Foreground Service | Automatic in Android |
| `didUpdateLocations` delegate | `LocationCallback.onLocationResult(LocationResult)` | Delivered on worker thread Coroutine |
| `CLLocation.coordinate` | `Location.latitude`, `Location.longitude` | Geodetic coordinates |
| `CLLocation.altitude` | `Location.altitude` | WGS84 ellipsoidal height |
| `CLLocation.course` / `heading` | `Location.bearing` + `SensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)` | Compass orientation |
| `CLLocation.speed` / `speedAccuracy` | `Location.speed`, `Location.speedAccuracyMetersPerSecond` | Velocity estimates |

---

### 2.4 Map & Overlays (MapKit to MapLibre Native)

| Apple MapKit API | Android MapLibre Native Replacement | Implementation Notes |
|---|---|---|
| `MKMapView` | `org.maplibre.android.maps.MapView` | OpenGL / Vulkan based native map |
| `MKPolyline` / `MKPolylineRenderer` | `LineLayer` + `GeoJsonSource` | GPU-accelerated polyline rendering |
| `MKOverlayRenderer` (Custom Tiles) | `RasterLayer` + Custom `TileSet` or `LocalTileServer` | Custom tile provider integration |
| `MKAnnotationView` / `MKPointAnnotation` | `SymbolLayer` or Compose Map Marker overlay | Waypoint pins & bubble annotations |
| `MKLocalSearch` / `MKLocalSearchCompleter` | **Nominatim OSM Geocoding API** or MapLibre Geocoding API | Offline and online place search |
| `MKCoordinateRegion` / `setRegion` | `CameraPosition`, `MapLibreMap.animateCamera(CameraUpdateFactory)` | Viewport manipulation |

---

### 2.5 Health & Wearable Integration (HealthKit to Health Connect & Wear Health Services)

| Apple HealthKit & WatchKit API | Android Replacement | Implementation Notes |
|---|---|---|
| `HKHealthStore` | `HealthConnectClient.getOrCreate(context)` | Android Phone Health Connect API |
| `HKWorkoutSession` (Watch) | `ExerciseClient.startExerciseAsync(ExerciseConfig.HIKING)` | **Health Services for Wear OS** |
| `HKLiveWorkoutBuilder` | `ExerciseUpdateCallback` | Real-time heart rate, calories, distance |
| `WCSession.default.sendMessage()` | `Wearable.getMessageClient(context).sendMessage()` | Instant phone-watch IPC |
| `WCSession.default.transferFile()` | `Wearable.getChannelClient(context).openChannel()` | High-volume GPS journal sync |
| `WCSession.updateApplicationContext()` | `Wearable.getDataClient(context).putDataItem()` | Synced state key-value store |

---

### 2.6 Widgets, Live Activities & Quick Controls

| Apple Widget & ActivityKit API | Android Replacement | Implementation Notes |
|---|---|---|
| `WidgetKit` (`StaticConfiguration`) | **Jetpack Glance** (`GlanceAppWidget`, `GlanceAppWidgetReceiver`) | Home screen interactive widgets |
| `ActivityKit` (Dynamic Island / Live Activity) | **Ongoing Notification** with custom `RemoteViews` / Android 16 Rich Notifications | Lock screen and status bar persistent live HUD |
| `AppIntent` (Control Center Control) | **Android Quick Settings Tile** (`TileService`) | Notification shade recording toggle |
| `AppShortcutsProvider` | `ShortcutManagerCompat.addDynamicShortcuts()` | Launcher shortcuts and Assistant integration |

---

### 2.7 Sensors, Haptics & Media

| Apple API | Android Replacement | Implementation Notes |
|---|---|---|
| `CMAltimeter` | `SensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)` | Barometric pressure for relative elevation |
| `CMMotionActivityManager` | `SensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)` | Stationary sleep detection |
| `UIImpactFeedbackGenerator` | `Vibrator.vibrate(VibrationEffect.createPredefined(CLICK))` | Haptic button taps |
| `CoreHaptics` (Custom pattern) | `VibrationEffect.createWaveform(timings, amplitudes, -1)` | Dynamic junction alert buzzes |
| `PHPickerViewController` | `ActivityResultContracts.PickVisualMedia()` | Privacy-preserving photo picker |
| `ImageIO` Exif dictionary | `androidx.exifinterface.media.ExifInterface` | GPS coordinates and timestamp tagging |
