# Step 14B: Rust Core Application Integration

Branch: `feature/android-port`. Emulator: `openhikes_api35` (API 35, x86_64, 1080x2340).
Scope: Integration of the native Rust core (`libopenhikes_ffi.so`) into the running Android application via clean domain/repository abstractions (`GeoEngine`, `RustGeoEngine`, `GeoRepository`). Step 14C (GPS recording, location permissions) had not been started when this was written; it is documented in [`STEP_14C_RECORDING_VERIFICATION.md`](STEP_14C_RECORDING_VERIFICATION.md).

Commit: `ec2a8b5dcc047ca552269e60794263936b1cb126` ("Integrate Rust geographic engine into Android app (Step 14B)"). Linux CI: run [51592163480](https://github.com/sahyadrix/OpenHikes/actions/runs/51592163480), success (section 9). Section 9 (Linux CI verification) and the CI wording of the verdict were added to this document in `ab03a33e2218b3e76cb739b6612b234fe427a252` (the Step 14C commit); both commits are on `origin/feature/android-port`.

**Verdict: COMPLETE** for the implementation. Every Step 14B completion criterion is implemented, tested on the local x86_64 emulator, and built on Linux CI. **Verification status: CONDITIONALLY ACCEPTED.** The instrumented tests (48/48) ran only on the local emulator, because CI compiles them but does not run them; no physical device and no ARM64 runtime was used; and Swift output was never compared (section 4).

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

- **Mathematical Model**: Great-circle distance calculations in both Rust (`openhikes_core::geo::distance_meters`) and Kotlin (`Geodesy.distanceMeters`) implement the **Spherical Haversine formula** using a mean Earth radius of `R = 6,371,008.8` meters (`EARTH_RADIUS_METERS`). The Swift `WatchGeodesy`/`RouteGeometry` haversine was compared with the Rust code **by reading only** (see [`RUST_CORE_VERIFICATION_REPORT.md`](RUST_CORE_VERIFICATION_REPORT.md) section 5). Swift output has never been produced or compared, so Swift numerical parity is **not verified** (Step 13 status: DEFERRED).
- **Model Classification**: It is a spherical model, not an ellipsoidal geodesic model (such as Vincenty or Karney).
- **Parity & Accuracy**:
  - Test coordinates: Koenigssee Trailhead (`47.5858° N, 12.9892° E`) to Rinnkendlsteig (`47.5458° N, 12.9692° E`).
  - Rust FFI output: `4694.106917202464` meters.
  - Kotlin reference: `4694.106917202464` meters.
  - Measured agreement: the instrumented tests assert Rust against the Kotlin implementation within **0.01 m** (`RustGeoEngineInstrumentedTest`, `RustApplicationIntegrationInstrumentedTest`) and against the literal `4694.11` within 1.0 m. An independent double-precision Python haversine with the same radius, computed during this documentation reconciliation, gives `4694.106917202292` m, which differs from the recorded Rust value by about `1.7e-10` m. The earlier wording "`< 1e-12` m, agreement with Swift/Kotlin" was **not supported by any test** (nothing in the test suite asserts 1e-12 for this pair, and Swift was never run), and is withdrawn.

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
   - Reference verification: matches the Spherical Haversine distance (`R = 6,371,008.8`m) within `< 0.01` meters (the tolerance of the tests; the independent recomputation in section 4 agrees much more closely).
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

- **Emulator only.** All runtime results (section 6, section 7) are from the local x86_64 emulator `openhikes_api35` (reported as `emulator-5554` by adb). No physical device, no ARM64 runtime.
- **Instrumented tests are not run by CI** (section 9). The 48 instrumented tests have local-emulator evidence only.
- **Silent Kotlin fallback.** `RustGeoEngine` falls back to Kotlin when the native library cannot be loaded (section 3). The startup log line `native=true` and `isNativeAvailable` assertions in the tests are what prove the native path is in use; a release build is not otherwise protected against a silent fallback.
- **Rust surface used by the application.** `GeoEngine` exposes `calculateDistance`, `pathLength`, `validateCoordinates`, `projectToMercator` and `simplifyCoordinates`, but at this commit the running application only calls `GeoRepository.calculateDistance` (`MainActivity`, reference measurement). GPX parsing/serialization, elevation, trail matching, routing, `RouteProfileHandle` and `WatchTrackerHandle` are **not** called by the application code. (Step 14C adds `calculateLegDistance`; no other Rust call was added there.)
- **Swift parity is not verified** (section 4).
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

- **Step 14C**: *(Planned here; now implemented, see [`STEP_14C_RECORDING_VERIFICATION.md`](STEP_14C_RECORDING_VERIFICATION.md).)* The original plan said to stream fixes through Rust `WatchTracker` and `RouteProfile`. As built, 14C measures each leg with `GeoRepository.calculateLegDistance` → `GeoEngine.calculateDistance` only. `WatchTracker` and `RouteProfile` are **not** used by the recording pipeline.
- **Step 14D**: GPX file import/export using Rust GPX parser and serializer.
- **Step 14E**: Map matching and route elevation profiling for hike details.
