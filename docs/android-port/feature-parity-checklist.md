# OpenHikes Android & Wear OS Feature Parity Checklist

This checklist tracks feature parity progress across the Android migration.

> **A tick means "code exists in the Android tree", not "verified".** The Rust/Swift parity of the Douglas-Peucker item is not measured against Swift output (Swift parity is DEFERRED), and live GPS recording has been verified on an emulator with simulated GPS only. See [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md) for verification status.

---

## 1. Core Domain & Geometric Math
- [x] WGS84 Geodesy formulas (Haversine distance, Forward Azimuth bearing)
- [x] Web Mercator EPSG:3857 projection calculations
- [x] RouteProfile spatial indexing & cumulative distance calculation
- [x] Elevation deadband filtering (2.5m threshold) & gain/loss calculation
- [x] Douglas-Peucker polyline simplification algorithm (Rust + Kotlin)
- [x] American spelling unit & duration formatters (`HikeFormatters`)

## 2. Persistence & Database (Room)
- [x] `HikeEntity` schema definition (mirrored store equivalent)
- [x] `HikeLocalStateEntity` schema (device-local unmirrored state)
- [x] `TrailPointEntity` (waypoints & POIs)
- [x] `HikePhotoEntity` (geotagged photos)
- [x] `HikeDao`, `TrailPointDao`, `HikePhotoDao`, `HikeLocalStateDao`
- [x] Append-only binary `TrackJournal` serialization & replay

## 3. Location, GPS Tracking & Background Execution
- [x] Android `LocationManager` GPS provider integration (Offline / AOSP / de-Googled)
- [x] `LocationTrackingService` Android Foreground Service
- [x] Ongoing notification with live distance and elapsed duration
- [x] `AutoPauseWatch` stationary detector with rolling speed window & standstill thresholds
- [ ] Barometer sensor listener for relative pressure elevation

## 4. UI, Styling & Design System
- [x] Jetpack Compose Material 3 Expressive theme
- [x] `LiquidGlass` frosted glass modifier (`Modifier.liquidGlass()`)
- [x] Selectable Design Modes (`ThemeMode.GLASS`, `ThemeMode.MATERIAL_EXPRESSIVE`, `ThemeMode.HYBRID`)
- [x] `RoleButton` with primary, secondary, and destructive styling
- [x] Adaptive navigation: Bottom Sheet (`MapSheet`) on phones vs Side Panel (`MapSidePanel`) on tablets/wide screens

## 5. Map & Feature Presentation
- [x] `MapScreen` with MapLibre Native SDK integration
- [x] `LibraryScreen` with hike list and `LibraryTotalsCard`
- [x] `RecorderHud` live recording controls (Pause, Resume, Stop)
- [x] `HikeDetailScreen` with Canvas elevation profile chart
- [ ] Offline country archive downloader & multi-role slice extractor
- [ ] Finger-stroke trail maker with Overpass leg routing

## 6. Wear OS & Glanceables
- [ ] Standalone Wear Compose smartwatch application
- [ ] Health Services for Wear OS active workout tracking
- [ ] Google Play Wearable Data Layer sync
- [ ] Jetpack Glance home screen widgets
- [ ] Quick Settings recording toggle tile
