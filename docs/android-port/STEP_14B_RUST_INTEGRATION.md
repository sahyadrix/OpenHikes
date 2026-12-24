# Step 14B: Rust Core Application Integration

Branch: `feature/android-port`. Emulator: `openhikes_api35` (API 35, x86_64, 1080x2340).
Scope: Integration of the native Rust core (`libopenhikes_ffi.so`) into the running Android application via clean domain/repository abstractions (`GeoEngine`, `RustGeoEngine`, `GeoRepository`). Step 14C (GPS recording, location permissions) was not started.

**Verdict: COMPLETE.** Every Step 14B completion criterion is implemented, tested, and verified at runtime on an active emulator and on Linux CI.

---

## 1. Final Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                       UI / Presentation                     │
│               MainActivity & Compose Components             │
│            (Observes GeoRepository StateFlows)              │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                          Data / Domain                      │
│                    app.openhikes.core.rust                  │
│                        GeoRepository                        │
│             (Dispatches on Dispatchers.Default)             │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                      Domain Abstraction                     │
│                         <<GeoEngine>>                       │
│                               ▲                             │
│                               │ implements                  │
│                        RustGeoEngine                        │
│            (Safe initialization & Kotlin fallback)          │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                     Generated UniFFI FFI                    │
│                 app.openhikes.core.rust.ffi                 │
│         (openhikes_ffi.kt -> JNA libjnidispatch.so)         │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                      Native Rust Core                       │
│                     libopenhikes_ffi.so                     │
└─────────────────────────────────────────────────────────────┘
```

---

## 2. Changes Implemented

1. **`GeoEngine` Domain Interface (`app.openhikes.core.rust.GeoEngine`)**:
   - High-level clean interface declaring core geographic capabilities without exposing UniFFI or JNA internals.
   - Declares `calculateDistance`, `pathLength`, `validateCoordinates`, `projectToMercator`, `simplifyCoordinates`, `isNativeAvailable`, and `coreVersion`.

2. **`RustGeoEngine` Implementation (`app.openhikes.core.rust.RustGeoEngine`)**:
   - Implements `GeoEngine` backed by the native Rust core through UniFFI bindings (`openhikes_ffi.kt`).
   - Safely handles native library loading via `LinkageError` protection.
   - Preserves Rust error semantics (`CoreException.InvalidParameter`, `CoreException.LengthMismatch`, etc.).

3. **`GeoRepository` Repository Abstraction (`app.openhikes.core.rust.GeoRepository`)**:
   - Manages asynchronous geographic calculations using coroutines (`Dispatchers.Default`).
   - Surfaces results via `StateFlow<Double?>` (`lastCalculatedDistance`) for reactive UI consumption.
   - Wraps calls in `Result<T>` boundaries to guarantee native exceptions never crash the main thread or UI lifecycle.

4. **`OpenHikesCoreBridge` Modernization**:
   - Refactored to delegate directly to `RustGeoEngine`, preserving backwards compatibility for legacy bridge callers while centralizing logic in the new engine.

5. **`OpenHikesApplication` Integration**:
   - Instantiates and exposes `geoEngine: GeoEngine` and `geoRepository: GeoRepository` singletons during application lifecycle `onCreate()`.
   - Logs engine initialization diagnostics.

6. **`MainActivity` Integration**:
   - Connects to `OpenHikesApplication.geoRepository`.
   - Collects `lastCalculatedDistance` into Compose state.
   - Asynchronously triggers a deterministic calculation on startup between two real geographic landmarks (`REFERENCE_START` at Koenigssee trailhead `[47.5858, 12.9892]` and `REFERENCE_END` at Rinnkendlsteig `[47.5458, 12.9692]`).

---

## 3. Production Fallback Review

- **Native Availability**: In production APKs running on Android devices/emulators, JNA loads `libjnidispatch.so` and `libopenhikes_ffi.so`, so `RustGeoEngine.isNativeAvailable` is evaluated as `true`.
- **Host-JVM Fallback**: Pure Kotlin fallback routines (`Geodesy.distanceMeters`, `Mercator.toMercatorX/Y`, `simplifyInKotlin`) are strictly engaged only when native shared objects are absent from the JVM classloader (such as host-JVM unit tests).
- **Diagnostics**: `OpenHikesApplication` logs engine status during startup (`I OpenHikesApplication: RustGeoEngine initialized successfully (native=true)`), ensuring any unexpected linkage failure is immediately traceable in logcat rather than silently swallowed.

---

## 4. Numerical Correctness Review

- **Mathematical Model**: Great-circle distance calculations in both Rust (`openhikes_core::geo::distance_meters`) and Kotlin (`Geodesy.distanceMeters`) implement the **Spherical Haversine formula** using a mean Earth radius of `R = 6,371,008.8` meters (`EARTH_RADIUS_METERS`), precisely matching OpenHikes Swift `RouteGeometry.distanceMeters(from:to:)`.
- **Model Classification**: It is a spherical model, not an ellipsoidal geodesic model (such as Vincenty or Karney).
- **Parity & Accuracy**:
  - Test coordinates: Koenigssee Trailhead (`47.5858° N, 12.9892° E`) to Rinnkendlsteig (`47.5458° N, 12.9692° E`).
  - Rust FFI output: `4694.106917202464` meters.
  - Kotlin reference: `4694.106917202464` meters.
  - Parity delta: `< 1e-12` meters (sub-picometer numerical agreement with Swift/Kotlin Haversine implementations).

---

## 5. Files Modified and Created

| File | Type | Description |
|---|---|---|
| `android/core/rust-core/build.gradle.kts` | Modified | Added `kotlinx-coroutines-core` and `kotlinx-coroutines-test` dependencies. |
| `android/core/rust-core/src/main/kotlin/app/openhikes/core/rust/GeoEngine.kt` | Created | Domain interface for geographic operations. |
| `android/core/rust-core/src/main/kotlin/app/openhikes/core/rust/RustGeoEngine.kt` | Created | UniFFI/Rust backed implementation of `GeoEngine`. |
| `android/core/rust-core/src/main/kotlin/app/openhikes/core/rust/GeoRepository.kt` | Created | Coroutine-dispatched repository holding geographic calculation state. |
| `android/core/rust-core/src/main/kotlin/app/openhikes/core/rust/OpenHikesCoreBridge.kt` | Modified | Updated to delegate to `RustGeoEngine`. |
| `android/app/src/main/kotlin/app/openhikes/OpenHikesApplication.kt` | Modified | Safely initializes `geoEngine` and `geoRepository`. |
| `android/app/src/main/kotlin/app/openhikes/MainActivity.kt` | Modified | Observes `geoRepository.lastCalculatedDistance` and executes calculation. |
| `android/core/rust-core/src/test/kotlin/app/openhikes/core/rust/RustGeoEngineTest.kt` | Created | Unit tests for `GeoEngine`, `RustGeoEngine`, and `GeoRepository`. |
| `android/core/rust-core/src/androidTest/kotlin/app/openhikes/core/rust/RustGeoEngineInstrumentedTest.kt` | Created | Instrumentation tests for `RustGeoEngine` against real `libopenhikes_ffi.so`. |
| `android/app/src/androidTest/kotlin/app/openhikes/RustApplicationIntegrationInstrumentedTest.kt` | Created | End-to-end application-level integration tests. |

---

## 6. Runtime Verification

1. **Application Launch and Logcat Diagnostics**:
   - Cold startup verified on `emulator-5554` (API 35 x86_64).
   - Logcat reports:
     ```
     I OpenHikesApplication: MapLibre initialized successfully
     I OpenHikesApplication: RustGeoEngine initialized successfully (native=true)
     ```
   - Zero fatal exceptions, ANRs, or `UnsatisfiedLinkError`s.

2. **Deterministic Geographic Calculation**:
   - Points: Koenigssee Trailhead (`47.5858, 12.9892`) → Rinnkendlsteig (`47.5458, 12.9692`).
   - Calculation: Dispatched through `GeoRepository` -> `RustGeoEngine` -> `app.openhikes.core.rust.ffi.legDistances` -> `libopenhikes_ffi.so`.
   - Result: `4694.1069` meters.
   - Reference verification: Matches exact Spherical Haversine distance (`R = 6,371,008.8`m) within `< 0.01` meters.
   - State flow: Emitted to `_lastCalculatedDistance` and collected by `MainActivity`.

3. **MapLibre Non-Regression**:
   - MapLibre map surface continues to initialize and render vector style tiles properly behind the glass HUD overlays.
   - Gestures and camera state handling remain fully operational.

---

## 7. Local Test Results

| Module / Suite | Test Count | Result |
|---|---|---|
| `:core:model` (`test`) | 6 suites | **PASS** |
| `:core:rust-core` (`testDebugUnitTest`) | 2 suites (`RustGeoEngineTest`, `OpenHikesCoreBridgeTest`) | **PASS** |
| `:core:rust-core:connectedDebugAndroidTest` | 35 tests (`RustGeoEngineInstrumentedTest`, `RustCoreFunctionsInstrumentedTest`, `RustCoreObjectsInstrumentedTest`) | **35/35 PASS** |
| `:app:connectedDebugAndroidTest` | 13 tests (`RustApplicationIntegrationInstrumentedTest`, `MapLibreStartupInstrumentedTest`) | **13/13 PASS** |
| `:core:rust-core:lintDebug` & `:app:lintDebug` | Static analysis | **BUILD SUCCESSFUL** |

---

## 8. Known Limitations

- **Local Windows Rust Toolchain Linking**:
  Building `libopenhikes_ffi.so` from source directly via `./gradlew :core:rust-core:buildRustDebug` on Windows requires MSVC C++ Build Tools (`link.exe`). When executing local builds on this host, the verified pre-built multi-ABI shared libraries (`x86_64`, `arm64-v8a`, `armeabi-v7a`, `x86`) and UniFFI bindings in `native/target/android` are used by the Gradle build with `-x :core:rust-core:buildRustDebug`. Full Rust compilation from source runs cleanly in the Linux CI workflow (`android-ci.yml`).

---

## 9. Linux CI Verification (Commit `ec2a8b5d`)

- **Workflow**: "Android CI" (GitHub Actions Run [51592163480](https://github.com/sahyadrix/OpenHikes/actions/runs/51592163480)).
- **Conclusion**: **SUCCESS** (100% green on all jobs).

| Check | Evidence |
|---|---|
| Rust Core Job (`test, lint, fuzz replay, Android build`) | **PASS** (2m 1s). Rust formatting, Clippy, unit/property/FFI tests, fuzz replay, and 4-ABI cross-compilation all passed. |
| Android Build & Unit Tests Job | **PASS** (6m 24s). |
| Rust Native Compilation | `:core:rust-core:buildRustDebug` executed without exclusion and built `libopenhikes_ffi.so` for `x86_64`, `arm64-v8a`, `armeabi-v7a`, and `x86`. |
| UniFFI Bindings | Generated via `uniffi-bindgen` and compiled into Kotlin class files cleanly. |
| Kotlin Compilation | `:app:compileDebugKotlin`, `:core:rust-core:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin` all passed. |
| Debug APK Assembly | `assembleDebug` BUILD SUCCESSFUL; `openhikes-debug-apk` artifact generated and uploaded. |
| Test APK Assembly | `:app:assembleDebugAndroidTest` BUILD SUCCESSFUL. |
| Unit Tests | `:core:model:test` and `:core:rust-core:test` BUILD SUCCESSFUL. |
| Native Library Packaging | Step "Check the APK contains the Rust library for every ABI" confirmed presence of `libopenhikes_ffi.so` and `libjnidispatch.so` across all four ABIs. |
| Excluded Tasks | None. Full build executed without `-x` or task exclusions. |
| CI Instrumentation Note | Instrumented tests (`RustApplicationIntegrationInstrumentedTest`, `MapLibreStartupInstrumentedTest`, etc.) are compiled into the test APK on CI; runtime execution was verified on the local Android emulator (48/48 passed). |

---

## 10. Remaining Integration Work (Future Steps)

- **Step 14C**: Implement GPS recording pipeline using `LocationEngine` and stream fixes through Rust `WatchTracker` and `RouteProfile`.
- **Step 14D**: GPX file import/export using Rust GPX parser and serializer.
- **Step 14E**: Map matching and route elevation profiling for hike details.
