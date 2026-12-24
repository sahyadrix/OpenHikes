# Step 14A: MapLibre Startup Verification

Branch: `feature/android-port`. Emulator: `openhikes_api35` (API 35, x86_64, 1080x2340).
Scope: MapLibre initialization, MapView lifecycle, startup stability, basic map interaction. Step 14B was not started.

**Verdict when this document was first written: PARTIALLY COMPLETE.** Every Step 14A behaviour is verified at runtime, including pinch zoom and landscape.
The one open item was that the Gradle build had not been run end to end here. The Rust task cannot run on this
Windows machine, so all local builds excluded it and used previously built native libraries. See section 6.

> **Status update (documentation reconciliation, 2026-12-24).** That open item is closed: the clean, exclusion-free Linux build passed
> in GitHub Actions run [51585597230](https://github.com/sahyadrix/OpenHikes/actions/runs/51585597230) on commit
> `f60a88351dbe82e8ab67f05ee55379d0787576a3` (section 9). Current status: **implementation COMPLETE; verification CONDITIONALLY ACCEPTED.**
> The conditions are: process-death restoration is **unverified** (section 8, Limits); the instrumented tests ran on the local
> emulator only, because CI only compiles them; and the map uses the remote demo style, so **offline topographic maps are not
> part of Step 14A and are not complete**. The section 6 and 7 text below is kept as the historical record. The
> cross-milestone summary is in [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md).
>
> Provenance: this document was created in `f60a8835`; the section 9 CI record was added later, in `ec2a8b5d` (the Step 14B commit).
> Both are on `origin/feature/android-port`.

## 0. Original startup crash and root cause

Recorded first in [`RUST_CORE_REMEDIATION_REPORT.md`](RUST_CORE_REMEDIATION_REPORT.md) sections 0.3 and 0A.7 (the crash was observed
on the Step 13 APK on an x86_64 emulator):

- Symptom: the app started (`am start` Status ok) and then crashed with
  `MapLibreConfigurationException: Using MapView requires calling MapLibre.getInstance(...)` at `MapScreen.kt:29`.
- Root cause: no code under `android/` called `MapLibre.getInstance`. `MapScreen` creates `MapView(context)` inside
  `AndroidView { factory }`, and `MainActivity` composes it on the first frame, so the first composition threw.
  `OpenHikesApplication.onCreate()` only built the Room database. The `MapView` lifecycle was not forwarded either.
- Fix: sections 2 and 3 below (initialization in `Application.onCreate()`, lifecycle forwarding), and section 8 (camera state).

## 1. Previous image-handling error (resolved)

The interrupted task failed with "Image Cannot Be Sent. An image could not be read." while inspecting
`android/app/build/openhikes_map_initial.png`.

- Root cause: the file was **corrupt**. It was written with PowerShell redirection (`adb exec-out screencap -p > file`),
  which re-encodes the binary stream as UTF-16 text. The file was 1,273,816 bytes and began with
  `FF FE EB 00 50 00 4E 00 ...` (a UTF-16LE BOM with NULs interleaved in the `PNG` signature), not `89 50 4E 47 0D 0A 1A 0A`.
  `System.Drawing` could not decode it.
- Fix: screenshots are taken device-side (`adb shell screencap -p /sdcard/x.png`) and fetched with `adb pull`, into the
  ASCII-only path `android/app/build/verify/`. Every PNG used below was checked for the PNG signature and valid dimensions,
  and was then inspected visually. The old corrupt file was left in place and not read again.

## 2. Step 14A changes (recovered and reviewed)

| File | Change |
|---|---|
| `android/app/build.gradle.kts` | Adds `maplibre.android.sdk` and the androidTest dependencies (`compose-bom` platform, `truth`, `ui-test-junit4`). |
| `android/app/src/main/kotlin/app/openhikes/OpenHikesApplication.kt` | `MapLibre.getInstance(applicationContext)` in `onCreate()`, guarded by `hasInstance()`. Exposes `isMapLibreInitialized` and `mapLibreInitError`. |
| `android/feature/map/.../MapScreen.kt` | Lifecycle-bound `MapView`, a guarded init fallback and a "Map failed to initialize" view. It also drops two unused imports (`CircleShape`, `liquidGlass`). |
| `android/app/src/androidTest/kotlin/app/openhikes/MapLibreStartupInstrumentedTest.kt` (new) | 9 instrumented tests: init, MapView plus `getMapAsync`, background/foreground, recreation, **two-finger pinch**, and 4 camera-restoration tests (section 8). |
| `android/feature/map/.../MapStateViewModel.kt` (new), `MapScreen.kt`, `android/feature/map/build.gradle.kts` | Camera/map state restoration (section 8). `feature:map` gains `androidx.lifecycle.viewmodel.compose`. |
| `.github/workflows/android-ci.yml` | One added step, `:app:assembleDebugAndroidTest`, so the instrumented tests compile on Linux CI. |

Changes made during this final verification:
- Test file: added the pinch test, and earlier fixed `MapLibre.getInstance` to run on the UI thread (it threw `CalledFromWorkerThreadException` on the instrumentation thread).
- `app/build.gradle.kts`: removed two unnecessary test dependencies (`debugImplementation("androidx.compose.ui:ui-test-manifest")`
  and `androidTestImplementation(libs.androidx.test.runner)`). `ui-test-manifest` is only needed for `createComposeRule`, and this test uses
  `createAndroidComposeRule<MainActivity>`. All tests pass without either.
- CI: added the `assembleDebugAndroidTest` step noted above.
- Not touched: `AGENTS.md` and `.bob/`. `AGENTS.md` shows as modified in `git status` from a cause I did not identify, and I did not change it.

## 3. Code review

| Check | Result |
|---|---|
| Correct MapLibre initialization | `MapLibre.getInstance(Context)` runs in `Application.onCreate()`, before any `MapView` exists. Logcat shows "MapLibre initialized successfully". |
| No duplicate initialization | `MapScreen.ensureMapLibreInitialized` only calls `getInstance` when `hasInstance()` is false. `getInstance` is idempotent. The test confirms repeated calls return the same instance. |
| Lifecycle forwarding | `onCreate(restoredState)`, `onStart`, `onResume`, `onPause`, `onStop`, `onDestroy` and `onLowMemory` are forwarded, each guarded by state flags. `onSaveInstanceState` is handled through `MapStateViewModel` (section 8). A `DisposableEffect` tears down in the correct order. |
| Memory leaks | The lifecycle observer and the application-level `ComponentCallbacks` are both removed in `onDispose`. `MapView` is destroyed exactly once (guarded by `isDestroyed`). No leak found in review. A formal leak tool (LeakCanary) was not run. |
| Unnecessary dependencies | Two removed (above). MapLibre is declared in `app` (for `Application` init) and in `feature:map` (for `MapScreen`), which is needed for that split. |
| Unrelated changes | None in the Step 14A files besides the two unused-import removals in `MapScreen.kt`. |
| Architecture preserved | `MapScreen(onStartRecording, modifier)` is unchanged. `MainActivity`, the data layer and the Rust bridge are untouched. |

## 4. Runtime verification

### Startup and rendering
- Launch: `am start -W` returned `Status: ok`, `MainActivity` stayed resumed, and logcat had no `FATAL EXCEPTION`, no `MapLibreConfigurationException`, no ANR.
- `libmaplibre.so` loaded; GL init succeeded on the emulator GPU.
- Rendering (visually inspected, valid PNG): the demotiles world map with coloured country polygons and dashed graticule lines. Style and tile HTTP requests are visible in logcat.
  The style is the remote `https://demotiles.maplibre.org/style.json`, not a topographic style.

### Pan, double-tap zoom, lifecycle (emulator, `adb input`)
- Pan: the map changed (2097/3510 sampled pixels differ), visually confirmed.
- Double-tap zoom: the map zoomed in and zoom-dependent labels appeared (Arctic Circle, Equator, Tropic of Cancer/Capricorn).
- HOME then foreground: the process survived and the map rendered identically.

### Pinch zoom (Task 1): VERIFIED by instrumentation
Test `twoFingerPinchChangesCameraZoomAndMapStaysInteractive` injects genuine two-pointer `MotionEvent`s
(`ACTION_DOWN`, `ACTION_POINTER_DOWN`, 25 two-pointer `ACTION_MOVE`s, `ACTION_POINTER_UP`, `ACTION_UP`, source `TOUCHSCREEN`)
through `Instrumentation.sendPointerSync` into the real `MainActivity`. It reads `MapLibreMap.cameraPosition.zoom`.

| Step | Camera zoom |
|---|---|
| Before | 0.558 |
| After two-finger pinch out (fingers apart) | 2.878 (+2.32) |
| After two-finger pinch in (fingers together) | 0.558 (back at the map's `minZoom`, 0.558) |

- Interactive afterwards: a one-finger drag changed the camera longitude, the "Record" control was still displayed, and the MapView was not destroyed.
- No crashes (the instrumented run is clean).
- **Finding (test harness, not an app bug):** the first attempts left the camera at 0.558. MapLibre's `onScaleBegin` rejects a pinch slower than
  `maplibre_minimum_scale_speed` (0.6 dp/ms), judged from event timestamps, and injected events are tens of ms apart.
  The test therefore stamps the injected events 10 ms apart (about 2.6 px/ms, a normal finger speed).
  A kernel-level attempt (`sendevent` on `/dev/input/event2`) panned correctly for one finger, but its two-finger pinch produced no zoom
  (probably the same speed threshold, since each `sendevent` call takes tens of ms; not confirmed), so it was not relied on.
  `adb shell input` cannot do multitouch. Double-tap zoom was **not** used as a substitute for pinch.

### Landscape rendering (Task 2): VERIFIED
Launched with the display forced to landscape (`user_rotation=1`), captured with `screencap` and `adb pull` (valid PNG, 2340x1080), and visually inspected:
- MapView visible, filling the left pane (bounds `[0,66][1325,1080]`), with the accessibility description "Showing a Map created with MapLibre...".
- Tiles render: the full world map with the graticule. The map is not blank and not clipped.
- Adaptive layout: the "Library Totals / 0 Hikes" card sits in a right-hand pane. The "Record" capsule is at the bottom-left over the map (bounds `[99,926][222,981]`), and the MapLibre logo and attribution "i" sit just below it. Nothing overlaps.
- No fatal exceptions in logcat.
- Rotated back to portrait (1080x2340): the process stayed alive (same PID), a pan and a double-tap zoom both changed the rendered map, and the screenshot was visually confirmed.
- Not tested: tapping "Record" in landscape. The recording feature is out of scope for 14A.

## 5. Test results

| Suite | Result |
|---|---|
| `:app:connectedDebugAndroidTest` (`MapLibreStartupInstrumentedTest`) | **9/9 pass** (5 original + 4 camera-restoration tests) |
| `:core:rust-core:connectedDebugAndroidTest` (`RustCoreFunctionsInstrumentedTest`) | **28/28 pass**, run on the device against the native libraries in use |
| `testDebugUnitTest` (all modules) | `core:rust-core` `OpenHikesCoreBridgeTest` 2/2 pass (task UP-TO-DATE). Other modules have no unit-test sources. |
| `lintDebug` (all modules) | BUILD SUCCESSFUL |
| `:app:assembleDebug`, `:app:assembleDebugAndroidTest` | BUILD SUCCESSFUL, **with `-x :core:rust-core:buildRustDebug`** |

Gradle's connected-test task uninstalls the app afterwards, so the APK must be reinstalled before manual emulator checks.

## 6. Build limitations and native library compatibility (Task 3)

**This is not a clean build.** Every local Gradle run in this environment excluded `:core:rust-core:buildRustDebug`.

- Why it cannot run here: the pinned MSVC toolchain fails with `linker link.exe not found` (Visual Studio Build Tools are not installed).
  The GNU toolchain override (`-Popenhikes.rust.toolchain=stable-x86_64-pc-windows-gnu`) fails with `dlltool.exe: program not found`.
  The Gradle task deletes its output directories before running, so my failed runs removed the generated outputs.
- What was done: I restored the outputs by copying the previously built `native/target/android/{jniLibs,kotlin}` into
  `core/rust-core/build/generated/{jniLibs,java}/buildRustDebug` (git-ignored build output) and excluded the task.
  Production Rust code was not changed, and the working native outputs were not deleted.
- Are the cached libraries compatible with the current source revision? **Probably yes, not proven.** Evidence:
  - `git status` shows no uncommitted change under `android/core/rust-core`.
  - The newest non-test Rust source (`core/src/geo.rs`, `ffi/src/lib.rs`) is dated 12:02. The libraries were built at 12:09–12:10, after it.
  - The commits after the Step-13 commit (`aed94adc`, `3cb32455`) changed only `fuzz/` and a Swift parity file, neither of which is in `libopenhikes_ffi`.
  - The `.so` files restored are byte-identical to the ones inside the installed APK, and a second Gradle build in the build dir differs by 8 bytes (cause not determined).
  - The UniFFI Kotlin bindings load the library and pass 28 on-device tests, so the bindings and the library agree with each other.
  - What is **not** proven: that the libraries are bit-identical to a fresh build of HEAD. Only a real rebuild can prove that.
- Linux CI: `.github/workflows/android-ci.yml` (ubuntu-latest) installs the pinned Rust toolchain and NDK 26.1.10909125, then runs
  `./gradlew assembleDebug` with **no excluded tasks**, which runs the Rust task through `build-android.sh`. It also checks the APK contains
  `libopenhikes_ffi.so` and `libjnidispatch.so` for all four ABIs. I added `:app:assembleDebugAndroidTest`. That workflow has not been run
  from here. Its green run on commit f60a8835 (section 9) is the proof of a clean build.

## 7. Remaining issues (see section 8 for the lifecycle correction)

1. ~~Clean build unverified~~ **Verified on Linux CI** (section 9, run 51585597230). A clean build on Windows is still not possible without VS Build Tools.
2. ~~`onSaveInstanceState` is not forwarded~~ **Fixed**, see section 8. The earlier assumption that rotation keeps the same `MapView` was wrong
   for this layout: `MainActivity` switches between two `MapScreen` call sites on a window-size class change.
3. Instrumented tests do not run on CI (no emulator job); they are only compiled.
4. The map uses the remote demo style (network required). A topographic style belongs to a later step.
5. `AGENTS.md` appears modified in the working tree from an unknown cause, and was left untouched.
6. In landscape the status-bar clock is nearly invisible against the light bar. This is not related to the Step 14A changes.

## 8. Lifecycle correction: camera restoration (MapLibre 11.5.1)

### Root cause
- `MapScreen` called `mapView.onCreate(null)` and never forwarded `onSaveInstanceState`. Every new `MapView` therefore started from the default camera
  (lat/lng 0,0, zoom 0.558).
- Forwarding `onSaveInstanceState` alone is not enough. In MapLibre 11.5.1, `MapView.onCreate(bundle)` only stores the bundle, and the real restore runs
  later in `initializeMap()` on surface creation. So `onCreate(bundle)` must run before the surface exists, and the bundle must be held somewhere that survives
  the recreation.
- A second cause, found while testing: `MainActivity` composes `MapScreen` at two call sites (`Row` when the width class is Expanded, `BottomSheetScaffold`
  otherwise). `android:configChanges` stops the Activity recreating on rotation, but portrait to landscape on this device (about 890 dp wide) moves `MapScreen`
  to the other call site, so the `MapView` is destroyed and rebuilt. State held with `remember`/`rememberSaveable` at the `MapScreen` position would not survive that.

### Implementation
- New `MapStateViewModel(SavedStateHandle)` in `feature:map` (internal). It is Activity-scoped, so it outlives composition changes and configuration recreation.
  - `setSavedStateProvider` writes `MapView.onSaveInstanceState` into the handle at Activity save time (on API < 28 this runs before `onStop`, so `ON_STOP` cannot be relied on). This also covers process death.
  - `detach(mapView)` captures the state before `MapView.onDestroy()`, so a layout-branch change keeps the camera.
  - It holds the `MapView` only between `attach` and `detach`, so there is no leak.
- `MapScreen`: `mapView.onCreate(mapState.restoredMapState)` in the `ON_CREATE` branch (after `ensureMapLibreInitialized`, before surface creation); `attach` and `detach` in the existing `DisposableEffect`.
  No extra MapView is created, and no camera is applied manually, so nothing resets the camera.
- `MapScreen`'s signature, the UI and unrelated state are unchanged.

### Tests (instrumented, `MapLibreStartupInstrumentedTest`)
Each test sets a non-default camera (47.0, 8.0, zoom 6.5, bearing 45, tilt 30), records what MapLibre reports, then checks lat/lng within 1e-4, zoom within 1e-3
and bearing/tilt within 0.1. Each also asserts the camera is not the default, exactly one live `MapView` exists, and a one-finger drag still moves the camera.
- `cameraIsRestoredAfterActivityRecreation`
- `cameraIsRestoredAfterRepeatedActivityRecreation` (3 recreations in a row)
- `cameraIsPreservedAcrossBackgroundForeground`
- `cameraIsPreservedAcrossOrientationChangesAndRecreationInLandscape` (portrait to landscape with MapView rebuild, a different camera in landscape, recreate in landscape, back to portrait; the rotation is restored in `@After`)

**Proof the tests detect the bug.** With the fix temporarily disabled (`onCreate(null)`), 3 of the 4 fail on the camera check: two with the default zoom 0.558 and the landscape test with zoom 0.0. `cameraIsPreservedAcrossBackgroundForeground` passes either way,
because `moveToState(CREATED)` stops the Activity without recreating it. With the fix: **9/9 pass** in `:app:connectedDebugAndroidTest` and **28/28** in `:core:rust-core:connectedDebugAndroidTest`.

Other results: `testDebugUnitTest` 2/2 (`OpenHikesCoreBridgeTest`), `lintDebug`, `assembleDebug` and `assembleDebugAndroidTest` all BUILD SUCCESSFUL.
All of these ran with `-x :core:rust-core:buildRustDebug`. **This is not a clean build** (see section 6).

### Limits
- Process-death restoration relies on `SavedStateHandle`. It is not exercised by a test (no process-kill test was written).
- The tests read the camera from `MapLibreMap`. They do not inspect rendered pixels, and no screenshot was taken for this change.
- The tests need network access to load the remote demo style (they wait for the style to load).
## 9. Linux CI verification (commit f60a8835)

Commit `f60a8835` ("Fix MapLibre startup and preserve map camera state (Step 14A)") was pushed to `origin/feature/android-port`.
GitHub Actions run [51585597230](https://github.com/sahyadrix/OpenHikes/actions/runs/51585597230), workflow "Android CI", conclusion **success** (both jobs, every step green apart from the skipped failure-only report upload).

Checked from the actual logs:

| Check | Evidence |
|---|---|
| Linux runner | ubuntu-latest, both jobs ran |
| Rust native compilation | The "Rust core" job passed (format, clippy, tests, fuzz replay, 4-ABI build). In the Android job, `:core:rust-core:buildRustDebug` ran for real (cargo/uniffi-bindgen output, `libopenhikes_ffi.so` built for x86_64, armeabi-v7a, x86 and arm64-v8a). |
| Kotlin compilation | `assembleDebug` and `:app:assembleDebugAndroidTest` BUILD SUCCESSFUL |
| Debug APK | `./gradlew assembleDebug` BUILD SUCCESSFUL (the Rust task was UP-TO-DATE after the first step, not excluded) |
| Instrumented test APK | `./gradlew :app:assembleDebugAndroidTest` BUILD SUCCESSFUL |
| Unit tests | `./gradlew :core:model:test :core:rust-core:test` BUILD SUCCESSFUL (`testDebugUnitTest` ran). This workflow runs those two modules only. |
| Native packaging | Step "Check the APK contains the Rust library for every ABI" passed (`libopenhikes_ffi.so` and `libjnidispatch.so` for each ABI). The log also shows `libmaplibre.so` packaged. |
| Excluded tasks | None. No `-x` or `--exclude-task` appears in any Gradle command in the workflow. |

Not done on CI: the instrumented tests (MapLibre 9/9, Rust 28/28) are **only compiled** there. They were run on the local emulator only. There is no emulator job in the workflow.

### Status summary
- Verified on the emulator (local): launch, MapLibre init, rendering, pan/pinch, portrait/landscape, camera restore across Activity recreation, layout-branch rebuild and background/foreground (9/9 and 28/28).
- Verified on Linux CI: full build without exclusions, including the Rust compile, the APK, the test APK and native packaging.
- **Not verified:** process-death restoration. It relies on `SavedStateHandle`, and no test kills the process, so it is not marked verified.