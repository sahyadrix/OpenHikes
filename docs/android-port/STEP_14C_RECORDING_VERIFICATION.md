# Step 14C: GPS Recording — Recovery and Verification

Branch: `feature/android-port`. Scope: Android recording only (foreground service, permissions,
Room persistence, Rust distance). No Step 15 work, no Swift or Rust-algorithm changes.

> **Status (documentation reconciliation, 2026-12-24).** Sections 1 to 10 were written during the recovery, when nothing was
> committed yet ("nothing committed" then). The work was committed afterwards as
> `ab03a33e2218b3e76cb739b6612b234fe427a252` and pushed to `origin/feature/android-port`; section 11 records its CI run.
> **Implementation: COMPLETE. Verification: CONDITIONALLY ACCEPTED** (emulator and simulated GPS only).
>
> | Item | Status |
> |---|---|
> | Room instrumentation tests | 7/7 PASS (local emulator) |
> | Controller instrumentation tests (Rust-backed) | 6/6 PASS (local emulator) |
> | App instrumentation tests | 23/23 PASS (local emulator, simulated GPS) |
> | Linux CI (run 51603386398) | PASS (build, unit tests, test-APK assembly only) |
> | Physical outdoor GPS | **NOT VERIFIED** |
> | Long-duration recording | **NOT VERIFIED** |
> | OEM battery-manager behavior | **NOT VERIFIED** |
> | End-to-end process-death recovery | **NOT VERIFIED** (see section 7) |
> | Instrumentation execution in CI | **NOT CONFIGURED** (CI compiles the test APK only) |
> | Screenshot/visual verification | **NOT PERFORMED** |
>
> Cross-milestone summary: [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md).

## 1. Recovered implementation

The interrupted task left ~24 files modified or added in the working tree. All were kept; none were reset.

| Area | Files |
|---|---|
| Recording model | `core/model/.../Recording.kt` (state, `RecordingFixPolicy`), `RecordingFixPolicyTest` |
| Controller (state machine, filtering, stats) | `core/location/.../RecordingController.kt`, `RecordingRuntime.kt` |
| Permissions | `core/location/.../RecordingPermissions.kt` |
| Foreground service, GPS source | `LocationTrackingService.kt`, `LocationEngine.kt` |
| Room | `Entities.kt` (`recording_sessions`, `recording_points`), `OpenHikesDatabase.kt` (v2, `MIGRATION_1_2`), `RecordingStore.kt` |
| Rust distance | `GeoRepository.calculateLegDistance` (uses the existing `GeoEngine`) |
| UI wiring | `MainActivity.kt`, `MapScreen.kt`, `RecorderHud.kt`, `AndroidManifest.xml`, `OpenHikesApplication.kt` |
| Tests | `RecordingControllerTest`, `RecordingPermissionsTest`, `RecordingControllerRustInstrumentedTest`, `RoomRecordingStoreInstrumentedTest`, `RecordingServiceInstrumentedTest`, `RecordingPermissionDeniedInstrumentedTest` |
| Debug-only | `app/src/debug/AndroidManifest.xml` (`ACCESS_MOCK_LOCATION`, for GPS injection) |

The Step 14B document update (`STEP_14B_RUST_INTEGRATION.md`) was uncommitted at that moment and was not touched by the recovery; it was
committed afterwards in the same commit `ab03a33e`. `AGENTS.md` and `.bob/` were not touched and are not part of that commit.

## 2. Original interruption

The previous task stopped on an IBM Bob tool error ("Image Cannot Be Sent. An image could not be read.") while
inspecting the emulator by screenshot. It had reported 7 Room tests and 6 controller/Rust tests passing and an
`:app:connectedDebugAndroidTest` failure. This recovery used no image reading: logcat, Gradle/instrumentation
XML, `uiautomator dump`, Compose test assertions and Room queries only.

## 3. Instrumentation failure: root causes

The failed run's artifacts were still on disk
(`app/build/outputs/androidTest-results/connected/debug/`). They show: Gradle compilation succeeded, the
instrumentation started on the `openhikes_api35` emulator, one test executed
(`recordingStateSurvivesActivityRecreationAndTheHudReflectsIt`) and failed after 20 s with
`Timed out waiting for: recording started from the UI (state=… status=IDLE …)`. No emulator disconnect, no
timeout of the runner, no `AndroidRuntime` crash, no foreground-service exception, no permission dialog.
The test had granted the permissions itself with `pm grant`. The failure was reproduced.

1. **Record button was covered by the bottom sheet (confirmed defect).** `uiautomator dump` of the phone layout
   contained no `Record` node; the button, drawn at the bottom of the map content, was underneath the 160 dp
   peeking `BottomSheetScaffold` sheet because the scaffold's content padding was ignored. The click therefore
   never reached `onStartRecording`, and the user could not start a recording. (The layout dates from Step 14A.)
   After the fix `Record` is present at y=1576–1708, above the sheet.
2. **Permission denial reported as `SERVICE_FAILURE` (confirmed defect, found when the denial test was run on a
   fresh install; previously it had always been skipped).** logcat:
   `SecurityException: Starting FGS with type location … requires … ACCESS_FINE_LOCATION`. Android refuses a
   location foreground service without location permission, so the service failed to start and the state
   showed the wrong error.
3. **Lint error (`MockLocation`)** on the debug-only manifest entry; false positive for a `src/debug` file.

A separate environment constraint, not a code defect: `:core:rust-core:buildRustDebug` fails on this Windows
host (`linker 'link.exe' not found`, no MSVC Build Tools). That task also **deletes its output directories before
building**, so running it without `-x` wiped `build/generated/{java,jniLibs}/buildRustDebug` during this
recovery. They were restored from `native/target/android` (SHA-256 prefixes identical to the
`buildRustRelease` outputs for the `.kt` binding and all four ABIs).

## 4. Corrections made

| File | Change |
|---|---|
| `app/.../MainActivity.kt` | `BottomSheetScaffold` content now applies `sheetPadding`, so Record sits above the sheet. |
| `core/location/.../LocationTrackingService.kt` | `sendCommand` for START/RESUME checks precise location first; if missing it reports `PERMISSION_DENIED` through the controller and starts no service. |
| `app/src/debug/AndroidManifest.xml` | `tools:ignore="MockLocation"` on the debug-only permission. |

## 5. Recording architecture

`RecordingController` (process-wide, no Android dependencies) owns the state machine
`IDLE → RECORDING ⇄ PAUSED → IDLE` and exposes `StateFlow<RecordingState>`. `LocationTrackingService` is the
executor: it starts GPS capture (`LocationEngine`, GPS provider) and a 1 s ticker, and feeds fixes to
`controller.onFix`. The UI (`MainActivity` → `RecorderHud`) observes the controller directly, so Activity
recreation or backgrounding does not affect the session. Every mutation holds one mutex (fixes processed in order;
none slip in after a pause). `RecordingFixPolicy` rejects invalid coordinates/timestamps, poor accuracy, jitter
and implausible speed jumps; the first fix after a resume starts a new run (no leg is drawn across the gap).

## 6. Permission handling

- Precise location (`ACCESS_FINE_LOCATION`) is required; approximate-only is refused and explained.
- Requested only when the user taps Record (or Resume), with a rationale/"Try again"/"Open Settings" dialog.
- `POST_NOTIFICATIONS` (API 33+) is requested once; refusal only hides the notification, recording still works.
- Background location is deliberately not requested.
- Enforced twice: in the UI before the command is sent, and in `LocationTrackingService.sendCommand`/`handle`.
- `MainActivity.onResume` pauses a recording with `PERMISSION_REVOKED` if permission vanished.

## 7. Foreground service behavior

Declared with `foregroundServiceType="location"`, `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_LOCATION`.
Started only by an explicit user action, `START_NOT_STICKY` (Android 12+ forbids restarting it from the
background). The notification shows state, distance and time and is removed on stop. If the system ends the
service mid-recording the session becomes PAUSED with `SERVICE_FAILURE` and can be resumed. After process
death an unfinalized session is restored as PAUSED (`isRecovered`) by `RecordingController.restore()`.
**Verification level of that recovery:** the Room store's `loadUnfinalizedSession` is covered by
`RoomRecordingStoreInstrumentedTest`, and `RecordingServiceInstrumentedTest` asserts that `restore()` finds nothing after a
normal Stop. **No test kills the app process and checks that the session returns as PAUSED**, so recovery after a real process
death is design intent, not verified behavior.

## 8. Rust distance integration

Every leg length comes from `GeoRepository.calculateLegDistance` → `GeoEngine.calculateDistance`
(`RustGeoEngine`, native UniFFI library). The controller has no distance formula of its own (verified: no
`sin`/haversine/`distanceTo` use in `core/location`). The same value feeds the acceptance policy and the running
total. An FFI failure is caught (`runCatching`) and the fix is rejected as `GEO_ENGINE_ERROR`; the app does not
crash. `RecordingControllerRustInstrumentedTest` and the service test assert `isNativeAvailable` and compare
the recorded distance with the engine's value. No production Rust algorithm was changed.

## 9. Room persistence

Tables `recording_sessions` (status, elapsed, distance, point count) and `recording_points` (ordered by
sequence, pause-boundary flag), database v2 with `MIGRATION_1_2`. Accepted points are appended with the counters
in one transaction (`appendPoints`) and retried if the write fails (`STORAGE_FAILURE`). Stop creates the `hikes`
row and finalizes the session; a PAUSED/RECORDING session is restorable.

## 10. Test results (emulator `openhikes_api35`, Android 15, x86_64)

GPS was **simulated** with a `LocationManager` test provider (injected fixes at 1e-4° latitude steps); no real
outdoor recording was done.

| Suite | Result |
|---|---|
| `testDebugUnitTest` (RecordingControllerTest 26, RecordingPermissionsTest 5, RecordingFixPolicyTest 10, model/Rust bridge) | all pass |
| `:core:database:connectedDebugAndroidTest` (Room) | 7/7 pass |
| `:core:location:connectedDebugAndroidTest` (controller + Rust) | 6/6 pass |
| `:app:connectedDebugAndroidTest` | 23/23 pass, 0 skipped (includes the permission-denial test on a fresh install) |
| `lintDebug`, `assembleDebug` | pass |

Runtime behaviors covered by the app tests: permission grant (service starts, notification posted,
`isForeground=true`); permission denial (no service, `PERMISSION_DENIED`, nothing recorded); start; injected fixes
raise distance (≈55.6 m for 5 legs, equals the Rust engine's sum) and elapsed time; pause freezes points,
distance and time while fixes are injected; resume continues the same session, with no leg across the gap; stop
finalizes, stops the service, removes the notification and persists the `hikes`/`recording_sessions`/
`recording_points` rows; capture continues with the screen off and with the Activity stopped (lifecycle
`CREATED`); `Activity.recreate()` keeps state, session id and point count and the recreated HUD's
Pause/Resume/Stop work; service ended by the system leaves a resumable PAUSED session; invalid transitions are
refused. Backgrounding was exercised through Activity lifecycle state and screen-off, not by pressing Home.

Visual verification: **not performed** (no screenshots were taken or read); UI state was checked through
Compose assertions and UIAutomator hierarchy.

## 11. Linux CI verification

- **Commit**: `ab03a33e2218b3e76cb739b6612b234fe427a252` ("Implement GPS recording and live statistics (Step 14C)"),
  pushed to `origin/feature/android-port` (no force-push, no PR, not merged).
- **Workflow**: "Android CI", run [51603386398](https://github.com/sahyadrix/OpenHikes/actions/runs/51603386398),
  conclusion **success** (both jobs).

| Check | Evidence |
|---|---|
| Rust core job | PASS (2m 9s): fmt, Clippy `-D warnings`, unit/property/FFI tests, fuzz replay, 4-ABI Android build. |
| Rust compiles from source | `:core:rust-core:buildRustDebug` ran on Linux with no exclusion (`Compiling openhikes-core` / `openhikes-ffi`). |
| UniFFI bindings | `uniffi-bindgen generate` ran; `:core:rust-core:compileDebugKotlin` passed. |
| Kotlin compilation | `:core:location:compileDebugKotlin`, `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin` passed. |
| Debug APK | `assembleDebug` BUILD SUCCESSFUL. |
| Instrumentation-test APK | `:app:assembleDebugAndroidTest` BUILD SUCCESSFUL. |
| Unit tests run by CI | `:core:model:test :core:rust-core:test` BUILD SUCCESSFUL (includes `RecordingFixPolicyTest`, `RustGeoEngineTest`). |
| Native library packaging | "Check the APK contains the Rust library for every ABI" passed (`libopenhikes_ffi.so` and `libjnidispatch.so`, 4 ABIs). |
| Excluded Gradle tasks | None (no `-x`). |

What CI does **not** do: it does not run any instrumentation test (the test APK is only built), does not run
`:core:location:test` (`RecordingControllerTest`, `RecordingPermissionsTest`; the workflow runs only
`:core:model:test` and `:core:rust-core:test`), and does not run `lintDebug`. Those results come from the local
emulator/host runs in section 10 only.

## 12. Remaining blockers and verification gaps

- `:core:rust-core:buildRustDebug` cannot run on the local Windows host (no MSVC `link.exe`); local Gradle runs used
  `-x :core:rust-core:buildRustDebug` with pre-built native libraries. The clean from-source build is the Linux CI
  run above. Do **not** run that task without `-x` locally: it wipes its outputs.
- Emulator only, with simulated GPS (test provider). No physical-device testing, no real outdoor recording, no
  real GPS-receiver behavior.
- Background recording was verified only by Activity lifecycle state and screen-off on the emulator, over
  seconds. Long-duration background recording and OEM battery managers (which may kill a foreground service) are
  untested. Android 12+ forbids restarting the service from the background, so a killed recording is restored as
  PAUSED when the app is next opened.
- CI does not execute instrumentation tests, `:core:location:test` or lint (see above).
- No visual (screenshot) verification.
