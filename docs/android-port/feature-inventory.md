# OpenHikes Android & Wear OS Port: Feature Inventory

This document provides a granular, feature-by-feature breakdown of all capabilities within the OpenHikes codebase.

---

## 1. Hike Library & Management

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Hikes/`, `OpenHikes/Hikes/ShownLibrary.swift`, `OpenHikes/Hikes/LibraryTotals.swift`, `OpenHikes/Hikes/HikeDetailView.swift`, `OpenHikesData/Sources/OpenHikesData/Hikes/Hike.swift` |
| **Classes & Functions** | `ShownLibrary`, `LibraryTotals.outings(hikes:walks:asOf:)`, `Hike.replaceRoute(with:)`, `HikeDeletion`, `HikeListSort` |
| **Data Dependencies** | `Hike` entities, `RouteProfile`, `HikeLocalState` |
| **Algorithms** | Cumulative distance/time/elevation aggregation, date sorting, search filtering |
| **Apple-Specific APIs** | SwiftData `@Query`, `ModelContext`, SwiftUI `NavigationStack` |
| **Network Dependencies** | None (Local database operations) |
| **Persistence Behavior** | Reads and writes from primary SQLite store; deletion cascades to `HikeLocalState` and local photos |
| **Relevant Tests** | `HikeRouteObservationTests.swift`, `HikeDraftDeletionTests.swift`, `HikeListSortTests.swift` |
| **Android Equivalent** | Jetpack Compose `LazyColumn`, `ViewModel` with Room `Flow<List<HikeEntity>>`, Kotlin Coroutine aggregation |
| **Rust Components** | None required (Standard SQLite queries) |
| **Migration Complexity** | **Low** |

---

## 2. GPS Recording & Live Tracking

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Recording/HikeRecorder.swift`, `OpenHikes/Recording/TrackJournal.swift`, `OpenHikes/Recording/RecordingAssembly.swift`, `OpenHikesShared/Recording/PendingRecordingFixStore.swift` |
| **Classes & Functions** | `HikeRecorder.startRecording()`, `HikeRecorder.stopRecording()`, `TrackJournal.appendFix()`, `TrackJournal.pause()`, `RecordingAssembly.assemble()` |
| **Data Dependencies** | `GPSFix`, `RouteCoordinate`, `TrackJournal`, `PendingRecordingFixStore` |
| **Algorithms** | Fix filtering (`RecordingFixPolicy`), distance accumulator, sustained speed calculation, altitude deadband filtering |
| **Apple-Specific APIs** | `CLLocationManager`, `CLBackgroundActivitySession`, `showsBackgroundLocationIndicator` |
| **Network Dependencies** | None |
| **Persistence Behavior** | Append-only binary/JSON disk journal (`pending-fixes.json` / `journal.bin`) with atomic file locking |
| **Relevant Tests** | `HikeRecorderTests.swift`, `TrackJournalTests.swift`, `PendingRecordingFixStoreTests.swift`, `AutoPauseEvidenceTests.swift` |
| **Android Equivalent** | Foreground Service (`LocationTrackingService`) with `FusedLocationProviderClient`, ongoing notification, Disk-backed `TrackJournal` |
| **Rust Components** | `track_journal` crate for high-performance zero-copy journal serialization and repair |
| **Migration Complexity** | **High** (OEM background lifecycle constraints, sensor precision) |

---

## 3. Auto-Pause & Standstill Detection

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikesShared/Recording/AutoPauseWatch.swift`, `OpenHikes/Recording/HikeRecorder+AutoPause.swift`, `OpenHikesShared/Recording/AutoPausePolicy.swift` |
| **Classes & Functions** | `AutoPauseWatch.evaluate(fix:)`, `AutoPauseWatch.state`, `TrackJournal.pause(backdatedTo:)` |
| **Data Dependencies** | Raw GPS fixes, timestamps, horizontal accuracy, speed estimates |
| **Algorithms** | Rolling speed window, standstill distance cluster analysis, backdated pause timestamp calculation |
| **Apple-Specific APIs** | `CLLocation` timestamps, speed accuracy |
| **Network Dependencies** | None |
| **Persistence Behavior** | Inserts `RouteBoundary.pause` into `TrackJournal` |
| **Relevant Tests** | `AutoPauseWatchTests.swift`, `AutoPauseWatchTests+Silence.swift`, `AutoPausePolicyParityTests.swift` |
| **Android Equivalent** | Kotlin state machine inside `LocationTrackingService` evaluating `Location` stream |
| **Rust Components** | Shared `autopause` math module (shared between Android Phone & Wear OS) |
| **Migration Complexity** | **Medium** |

---

## 4. Trail Following & Waypoint Navigation

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Hikes/BackgroundTrailTracker.swift`, `OpenHikes/Hikes/TrailWalkSession.swift`, `OpenHikesShared/Trails/JunctionAnnouncer.swift`, `OpenHikes/Hikes/JunctionGuide.swift` |
| **Classes & Functions** | `BackgroundTrailTracker.hikerMoved(to:)`, `JunctionAnnouncer.evaluate(progress:)`, `TrailWalkSession.start()` |
| **Data Dependencies** | `RouteProfile`, `TrailWalk`, `HikeLocalState` |
| **Algorithms** | Nearest-segment projection, off-trail distance thresholding, heading alignment, junction turn angle detection |
| **Apple-Specific APIs** | `AVSpeechSynthesizer` (Voice prompt), `CLLocation` heading |
| **Network Dependencies** | None |
| **Persistence Behavior** | Writes progress milestones to `HikeLocalState` |
| **Relevant Tests** | `TrailWalkCoverageTests.swift`, `TrailWalkDirectionTests.swift`, `JunctionAnnouncerTests.swift` |
| **Android Equivalent** | Background Coroutine worker in `LocationTrackingService`, Android `TextToSpeech` engine |
| **Rust Components** | `route_profile` projection algorithms via UniFFI |
| **Migration Complexity** | **Medium** |

---

## 5. Trail Maker & Routing (Overpass & Stroke Tracing)

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Hikes/Maker/`, `OpenHikes/Hikes/Maker/TrailStrokeTracer.swift`, `OpenHikes/Hikes/Maker/OverpassTrailLegRouter.swift`, `OpenHikes/Hikes/Maker/TrailDraftController.swift` |
| **Classes & Functions** | `TrailStrokeTracer.trace(points:)`, `OverpassTrailLegRouter.route(from:to:mode:)`, `TrailDraft.hold()`, `TrailDraft.settle()` |
| **Data Dependencies** | `TrailDraftRecord`, `TrailLegChoice`, `TrailTravelMode`, OpenStreetMap Overpass API |
| **Algorithms** | Finger stroke decimation, graph snapping, Dijkstra/A* routing over OSM way geometries, stop placement insertion |
| **Apple-Specific APIs** | `UIGestureRecognizer`, `MapKit` coordinate projections |
| **Network Dependencies** | OpenStreetMap Overpass API endpoint (`https://overpass-api.de/api/interpreter`) |
| **Persistence Behavior** | Persists draft in unmirrored local database |
| **Relevant Tests** | `TrailStrokeMarksTests.swift`, `OverpassTrailLegRouterTests.swift`, `TrailStopPlacementTests.swift` |
| **Android Equivalent** | Jetpack Compose `PointerInputScope` gesture tracing, OkHttp/Retrofit Overpass client, local Graphhopper or BRouter fallback |
| **Rust Components** | `trail_graph_router` (Graph routing and stroke simplification) |
| **Migration Complexity** | **High** |

---

## 6. Route Editing & Assembly

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikesData/Sources/OpenHikesData/Hikes/RouteAssembly.swift`, `RouteTrim.swift`, `RouteStep.swift`, `RouteSegments.swift` |
| **Classes & Functions** | `RouteAssembly.line(saved:raw:)`, `RouteAssembly.isSameFix()`, `RouteTrim.cut()`, `RouteSteps.apply()` |
| **Data Dependencies** | `RouteCoordinate`, `RouteBoundary`, `RouteStep`, `Hike` |
| **Algorithms** | Non-destructive step replay, index-based trimming, pause preservation across assemblies |
| **Apple-Specific APIs** | None (Pure SwiftData domain logic) |
| **Network Dependencies** | None |
| **Persistence Behavior** | Saves updated route via `Hike.replaceRoute(with:)` |
| **Relevant Tests** | `RouteAssemblyTests.swift`, `RouteTrimTests.swift`, `RouteStepsTests.swift` |
| **Android Equivalent** | Kotlin pure domain module or compiled Rust module |
| **Rust Components** | `route_assembly` crate |
| **Migration Complexity** | **Medium** |

---

## 7. Custom Vector Tile Engine & Offline Maps

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Tiles/Vector/`, `OpenHikes/Tiles/Vector/VectorTileRasterizer.swift`, `VectorTileClient.swift`, `VectorTileDrawing.swift`, `OpenHikes/Tiles/OfflineCountries.swift` |
| **Classes & Functions** | `VectorTileRasterizer.rasterize(tile:)`, `VectorTileClient.fetch()`, `OfflineCountryArchives.extract()` |
| **Data Dependencies** | Mapbox Vector Tiles (MVT protobuf), Carto style definitions, PMTiles archives |
| **Algorithms** | Protobuf decoding, polygon tessellation, polyline stroke expansion, text placement along curves, collision avoidance |
| **Apple-Specific APIs** | `CoreGraphics` (`CGContext`, `CGPath`), `ImageIO`, `UIImage` |
| **Network Dependencies** | OpenHikes Tile Server (`tiles.openhikes.app`), OpenStreetMap fallback tiles |
| **Persistence Behavior** | Disk-based tile cache with LRU eviction and country-level archive storage |
| **Relevant Tests** | `VectorTileRasterizerTests.swift`, `VectorTileDarkReadabilityTests.swift`, `OfflineCountryStoreTests.swift` |
| **Android Equivalent** | MapLibre Native Android or custom Rust Skia/OpenGL tile renderer |
| **Rust Components** | **`mvt_rasterizer`** (Highly recommended for 60 FPS performance) |
| **Migration Complexity** | **Critical** |

---

## 8. DEM Relief Shading & Contours

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Tiles/Relief/ReliefShading.swift`, `ReliefContours.swift`, `ReliefHeights.swift`, `ReliefSquares.swift` |
| **Classes & Functions** | `ReliefShading.render()`, `ReliefContours.generate()`, `ReliefHeights.smoothing()` |
| **Data Dependencies** | HGT / DEM elevation rasters, elevation square archives |
| **Algorithms** | 3x3 Sobel kernel gradient estimation for hillshading, Marching Squares for isoline/contour generation |
| **Apple-Specific APIs** | `Accelerate.framework` (vDSP / SIMD), `CoreGraphics` |
| **Network Dependencies** | Elevation square downloads from tile server |
| **Persistence Behavior** | Cached elevation grid files on disk |
| **Relevant Tests** | `ReliefHeightsTests.swift`, `ElevationSquareGridTests.swift` |
| **Android Equivalent** | Rust NDK module compiling Marching Squares and Hillshading algorithms with NEON SIMD |
| **Rust Components** | **`dem_shading`** (Essential for native performance) |
| **Migration Complexity** | **High** |

---

## 9. Photos & Exif Geotagging

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Photos/HikePhotoStore.swift`, `OpenHikes/Photos/PhotoGallery.swift`, `OpenHikesData/Sources/OpenHikesData/Photos/HikePhoto.swift` |
| **Classes & Functions** | `HikePhotoStore.save(data:metadata:)`, `HikePhotoStore.reclaimOrphans()`, `PhotoGalleryView` |
| **Data Dependencies** | `HikePhoto` model, JPEG/HEIC image byte streams |
| **Algorithms** | Exif GPS tagging, thumbnail downsampling, orphaned image file sweep |
| **Apple-Specific APIs** | `PhotosUI` (`PHPickerViewController`), `ImageIO` (`CGImageSource`), `CoreLocation` |
| **Network Dependencies** | None |
| **Persistence Behavior** | App-private storage directory with thumbnail caching; metadata in Room DB |
| **Relevant Tests** | `HikePhotoTests.swift`, `HikePhotoLicenseTests.swift` |
| **Android Equivalent** | Android Photo Picker (`ActivityResultContracts.PickVisualMedia`), AndroidX `ExifInterface`, Coil for Compose image loading |
| **Rust Components** | None required |
| **Migration Complexity** | **Low** |

---

## 10. Community Sharing & Web Links

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Community/`, `OpenHikes/Community/CloudKitCommunityTransport.swift`, `OpenHikesData/Sources/OpenHikesData/Hikes/HikeShareLink.swift` |
| **Classes & Functions** | `CloudKitCommunityTransport.publish(hike:)`, `CloudKitCommunityTransport.fetch(linkID:)`, `HikeShareLink` |
| **Data Dependencies** | `HikeLink`, `CD_HikeShareLink`, CloudKit Public Database |
| **Algorithms** | Payload compression, cryptographic link ID generation, moderation gate schema |
| **Apple-Specific APIs** | `CKContainer`, `CKDatabase`, `CKRecord` |
| **Network Dependencies** | CloudKit Public REST API / OpenHikes Web Worker (`https://openhikes.app/<id>`) |
| **Persistence Behavior** | Shared links stored in Room and synced to public registry |
| **Relevant Tests** | `CloudKitCommunityTransportTests.swift`, `HikeShareLinkTests.swift` |
| **Android Equivalent** | CloudKit Web Services REST API client or native HTTPS REST backend client |
| **Rust Components** | None |
| **Migration Complexity** | **Medium** |

---

## 11. GPX Import & Export

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Hikes/GPXImport.swift`, `OpenHikes/Hikes/GPXExport.swift` |
| **Classes & Functions** | `GPXImport.parse(url:)`, `GPXExport.generate(hike:)` |
| **Data Dependencies** | XML GPX 1.1 documents, `RouteCoordinate`, `TrailPoint` |
| **Algorithms** | Streaming XML parsing, ISO 8601 timestamp parsing, track segment pause preservation |
| **Apple-Specific APIs** | `XMLParser`, `UniformTypeIdentifiers` (`UTType`) |
| **Network Dependencies** | None |
| **Persistence Behavior** | Imports into `HikeEntity` in Room; exports to external file via Storage Access Framework |
| **Relevant Tests** | `GPXImportTests.swift`, `GPXExportTests.swift` |
| **Android Equivalent** | Android `XmlPullParser`, Kotlinx Serialization / fast XML parser, SAF `CreateDocument` intent |
| **Rust Components** | `gpx_io` (Optional for ultra-fast multi-megabyte parsing) |
| **Migration Complexity** | **Low** |

---

## 12. Health & Workout Integration

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikes/Health/HikeWorkoutExport.swift`, `OpenHikesWatch/Connectivity/WatchWorkoutManager.swift` |
| **Classes & Functions** | `HikeWorkoutExport.export()`, `WatchWorkoutManager.startWorkout()` |
| **Data Dependencies** | Start/end times, active energy (calories), distance, elevation gain, heart rate |
| **Algorithms** | Active duration calculation excluding pauses |
| **Apple-Specific APIs** | `HealthKit` (`HKHealthStore`, `HKWorkoutSession`, `HKLiveWorkoutBuilder`) |
| **Network Dependencies** | None |
| **Persistence Behavior** | Syncs workout session records to platform health store |
| **Relevant Tests** | `HikeWorkoutExportTests.swift`, `WatchWorkoutCollectionTests.swift` |
| **Android Equivalent** | **Android Health Connect** on Phone (`HealthConnectClient.insertRecords`), **Health Services for Wear OS** on Watch (`ExerciseClient`) |
| **Rust Components** | None |
| **Migration Complexity** | **Medium** |

---

## 13. Glanceables & App Widgets

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenWidget/TrailWidget.swift`, `OpenWidget/TrailStatsWidget.swift`, `OpenWidget/HikeLiveActivity.swift` |
| **Classes & Functions** | `TrailWidgetProvider`, `TrailStatsContent`, `HikeLiveActivityViews` |
| **Data Dependencies** | `SharedTrailSnapshot`, `SharedRecordingSnapshot`, `HikeActivityAttributes` |
| **Algorithms** | Compact trail thumbnail projection, ribbon height calculation |
| **Apple-Specific APIs** | `WidgetKit`, `ActivityKit` (Dynamic Island / Lock screen) |
| **Network Dependencies** | None |
| **Persistence Behavior** | Reads snapshots from shared atomic storage |
| **Relevant Tests** | `TrailWidgetDeepLinkTests.swift`, `HikeActivityTests.swift` |
| **Android Equivalent** | **Jetpack Glance** for Home Screen App Widgets; **Ongoing Rich Notification** for Live Activity equivalent |
| **Rust Components** | None |
| **Migration Complexity** | **Medium** |

---

## 14. Wear OS Companion App

| Attribute | Specification |
|---|---|
| **Original Source Files** | `OpenHikesWatch/`, `OpenHikesShared/Watch/`, `OpenHikesWatchWidgets/` |
| **Classes & Functions** | `WatchSessionCoordinator`, `WatchRecorder`, `WatchRouteTracker`, `WatchWorkoutManager` |
| **Data Dependencies** | `WatchRecordedWalk`, `WatchSentHike`, `WatchGlance` |
| **Algorithms** | Standalone watch GPS deadband filtering, offline trail following, bi-directional queue sync |
| **Apple-Specific APIs** | `WatchKit`, `WatchConnectivity` (`WCSession`), `WidgetKit` complications |
| **Network Dependencies** | None (syncs over Bluetooth/Wi-Fi to Phone) |
| **Persistence Behavior** | Local SQLite storage on Watch; syncing queue with retry policy |
| **Relevant Tests** | `WatchRouteTrackerTests.swift`, `WatchWalkQueueTests.swift`, `WatchRecordingJournalTests.swift` |
| **Android Equivalent** | **Wear Compose** UI, **Health Services for Wear OS**, **Wearable Data Layer API** (`DataClient`, `MessageClient`), **Wear OS Tiles & Complications** |
| **Rust Components** | Shared core math library compiled for Wear OS (`aarch64-linux-android` / `armv7-linux-androideabi`) |
| **Migration Complexity** | **High** |
