# Step 13 — Rust Core: Remediation Report

| | |
|---|---|
| Repository | `OpenHikes` (`c:\IBM_Bob\OpenHikes`). Sections written before 2026-12-24 08:30 UTC describe the local `main` working tree; the work is now committed as `5f4a3416` on `feature/android-port` (fork `sahyadrix/OpenHikes`) and pushed. Not merged into `main` |
| Date | 2026-12-24 |
| Input | `RUST_CORE_VERIFICATION_REPORT.md` (original verdict **PARTIALLY COMPLETE**, "not ready for next phase") |
| Machine | Windows 11 x64, JDK 17.0.20, Gradle 8.11.1, AGP 8.7.3, NDK 26.1.10909125, build-tools 36.0.0, Rust via `cargo +stable-x86_64-pc-windows-gnu` (the pinned MSVC host cannot link here) |
| Emulators | `system-images;android-35;default;x86_64` (4 KB pages) and `system-images;android-35;google_apis_ps16k;x86_64` (16 KB pages). Both x86_64 AVDs under WHPX. **No physical device, no arm64 runtime.** |

Status values: PASS / PARTIAL / FAIL / BLOCKED. Tags: **[E]** executed this session, **[R]** read from source.

## FINAL VERDICT: **PARTIALLY COMPLETE** (updated in the completion pass below)

Every defect that could be fixed on this machine is fixed and re-verified: the library is packaged, built by Gradle, loaded and exercised on Android emulators (4 KB and 16 KB pages), 16 KB aligned, bounded against hostile counts, audited and benchmarked. **The application APK now builds and contains the Rust libraries (§0).** Three things cannot be closed here and are reported as **BLOCKED**, not claimed: Swift-vs-Rust parity against real Swift output (no Swift toolchain), coverage-guided fuzzing (libFuzzer does not build on Windows; no WSL, no Docker), and arm64 runtime (no arm64 device or usable emulator image). Runtime evidence covers **x86_64 only**. No workflow has been run on GitHub. Step 14 was not started.

> **Superseded by §0A (kept as history).** The two "FINAL VERDICT" statements (this one and §15) and "No workflow has been run on GitHub. Step 14 was not started." describe the state before the CI, fuzzing and Swift-parity work. **Current Step 13 status (§0A.1):** Rust core implementation **COMPLETE**; Rust core verification **CONDITIONALLY ACCEPTED**; Swift parity **DEFERRED - NOT VERIFIED**; ARM64 runtime **PENDING**. Android CI has passed on Linux (§0.0, §0A.2), libFuzzer ran for one commit (§0A.3), and Steps 14A to 14C have since been completed (see [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md)). The "BLOCKED" statuses in §0.4 and §0.5 are superseded as stated in §0A.3 and §0A.4. The cleanup commit that recorded this status is `d3e8ea0b155834b56730024f35f8191a27ad130a` (§0A.2).

---

## 0A. Status update (2026-12-24, after the CI, fuzzing and macOS-runner work)

**This section supersedes the status statements in the sections below where they differ.** Those sections are kept unchanged as the audit history; each affected one carries a pointer here.

### 0A.1 Step 13 status

| Item | Status |
|---|---|
| Rust core implementation | **COMPLETE** |
| Rust core verification | **CONDITIONALLY ACCEPTED**: Rust tests, lint, fuzz replay, libFuzzer fuzzing (300 s per target), Linux CI and x86_64 emulator runs pass. The conditions are the two items below |
| Swift-to-Rust parity | **DEFERRED, NOT VERIFIED.** No genuine `swift.json` has ever been produced or compared. Complete cross-platform functional equivalence is **not** claimed |
| ARM64 runtime | **PENDING.** Runtime evidence is x86_64 only (4 KB and 16 KB pages) |

The remaining checks are Swift parity, which needs a Mac, and ARM64 runtime, which needs an arm64 device or image. Step 14 was not started *when this section was written*; Steps 14A to 14C were completed afterwards (see [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md)).

### 0A.2 Android CI (Linux) — PASS [E]

All runs are `Android CI` on `ubuntu-latest`, both jobs (`Android Build & Unit Tests`, `Rust core (test, lint, fuzz replay, Android build)`) successful. Source: `gh run list` / `gh run view` on `sahyadrix/OpenHikes`.

| Run | Commit | Result |
|---|---|---|
| 51546091381 | `5f4a3416` | success (details in §0.0) |
| 51556317611 | `aed94adc` | success |
| 51558910590 | `3cb32455` | success |
| 51565618041 | `9d17122b` | success |
| 51570837723 | `d3e8ea0b155834b56730024f35f8191a27ad130a` (Step 13 cleanup: defer Swift parity, finalize status, remove temporary push triggers) | success (both jobs; checked with `gh run view` during the documentation reconciliation) |

* **Fuzz corpus replay count (correction).** The "5 passed" below is the count at `5f4a3416`. From `aed94adc` the replay step also runs the 20 round-trip regression tests (`fuzz/tests/gpx_roundtrip.rs`), so later CI logs (for example run 51603386398, Step 14C) show 20 + 5 passed in that step. The 232 workspace tests are unchanged.
* **Rust unit tests:** 232 passed, 0 failed in CI (158 + 15 + 13 + 3 + 24 + 14 + 5); fuzz corpus replay 5 passed. Re-run locally on 2026-12-24 with `cargo +stable-x86_64-pc-windows-gnu test --workspace --release --locked`: **232 / 232**, `fmt --all --check` clean.
* **Kotlin unit tests:** `:core:model:test :core:rust-core:testDebugUnitTest` pass in CI. Re-run locally with `--rerun --no-build-cache`: **12 / 12**, 0 failures. These run on a desktop JVM and do not prove Android runtime.
* **Android instrumentation:** **28 / 28 on x86_64 emulators, 4 KB and 16 KB pages, run locally (§0.3).** CI has no emulator job, so instrumentation has **no CI evidence**.
* **APK:** `:app:assembleDebug` BUILD SUCCESSFUL in CI and locally (§0.1, §0.2).

### 0A.3 Fuzzing — libFuzzer verified for one commit [E]

| Run | Trigger | Result |
|---|---|---|
| 51549604966 | push, 60 s per target | all 3 targets passed (smoke test) |
| 51550293837 | `workflow_dispatch`, 300 s | **`gpx_parse` failed after about 8 s**; `match_trace` and `numeric_surface` passed |
| 51556350478 | `workflow_dispatch`, 300 s, commit `aed94adc` | **all 3 targets passed** |

* **The failure was a harness defect, not an importer bug.** The harness asserted `again.len() == track.len()` after a GPX round trip (`fuzz/src/lib.rs:61`, 11 vs 12). The importer keeps a `<rte>` as-is but runs a recorded `<trk>` through the teleport (placeholder) filter, and the exporter always writes a `<trk>`. A planned route containing a jump of more than 100 km therefore loses that point on re-import. Rust and Swift agree on this. The crash input is kept as `fuzz/corpus/gpx_parse/roundtrip_planned_route_teleport.gpx`.
* **Fix (commit `aed94adc`):** the harness now checks the round trip against an independent model (`expected_reimport`, `check_reimport`), with 20 regression tests in `fuzz/tests/gpx_roundtrip.rs`. No production Rust code changed.
* **Run 51556350478, 300 s per target:**

| Target | Executions | Rate | Peak RSS | Coverage |
|---|---|---|---|---|
| `gpx_parse` | 457 998 | 1 521 / s | 487 MB | 3 620 |
| `match_trace` | 1 219 814 | 4 052 / s | 557 MB | 2 518 |
| `numeric_surface` | 59 886 | 198 / s | 429 MB | 1 502 |

  No crash, timeout or out-of-memory artifact. Fuzzing was run for **300 s per target on one commit**. That is a smoke-level result, not a claim of absence of defects.
* **Superseded statements:** "libFuzzer BLOCKED" (§0.4, §10, §11, §13 R-2) is no longer true. The weekly `schedule` trigger in `rust-fuzz.yml` only fires from the default branch.

### 0A.4 Swift parity — three runner-acquisition failures, then deferral

| Attempt | Run | Runner label | Result |
|---|---|---|---|
| 1 | 51558910677, attempt 1 (`3cb32455`) | `xcode-27` | queued 15 min, then cancelled |
| 2 | 51558910677, attempt 2 (re-run of the failed job) | `xcode-27` | queued 15 min, then cancelled |
| 3 | 51565618048 (`9d17122b`) | `macos-26` | queued 15 min, then cancelled |

* All three ended with the annotation "The job was not acquired by Runner of type hosted even after multiple attempts". **No step executed**: no Swift compilation, no simulator, no `ParityDumpTests`, no `swift.json`, no Rust comparison. The `compare` job was skipped each time.
* Linux runners work for the same repository (Android CI above), so Actions is enabled and the workflow files are valid. The repository is public with no self-hosted runners and no Actions restriction found. The cause (macOS capacity or an account-level restriction) is not determined and is not investigated further here.
* **Decision (2026-12-24): Swift-to-Rust parity is deferred. macOS runners are not retried at this stage.** Parity stays **NOT VERIFIED**, not PASS. The existing evidence is unchanged: Python reference vs Rust on 19 tracks (largest relative length deviation 2.47e-15), and an algorithm-by-algorithm reading of the Swift sources (§10).
* **What was prepared and is kept:** `swift-parity.yml` (now two jobs: macOS `swift-dump` that validates `swift.json`, then Linux `compare`), set to `macos-26`, Xcode 26.6, iPhone 17 Pro (`-skipPackagePluginValidation` added). Xcode 26.6 should be able to build the project, since `codeql.yml` already builds the whole scheme with it on `macos-26`. `ParityDumpTests.swift` gained `import CoreLocation` (needed with `MemberImportVisibility`). **The dump test has never been compiled**, so a compile error there is still possible.
* **To resume:** dispatch `swift-parity.yml` once a macOS runner is available, or run the command in the header of `ParityDumpTests.swift` on a Mac and then `cargo test -p openhikes-core --test parity_golden`. Parity may be claimed only if the compare log shows `swift golden: largest relative length deviation ...` and not `SKIPPED`.

### 0A.5 Workflow cleanup

* **`rust-fuzz.yml`:** the temporary `push` trigger (branch `feature/android-port`, path `.github/workflows/rust-fuzz.yml`) is removed, and with it the `github.event_name == 'push' && '60'` expression. Remaining triggers: `workflow_dispatch` (input `seconds`, default 300) and the weekly `schedule`.
* **`swift-parity.yml`:** the temporary `push` trigger is removed. Remaining trigger: `workflow_dispatch`. The header comment now records the deferral.
* Both files are kept. Ordinary Android commits no longer trigger fuzzing or Swift parity; `android-ci.yml` (push to `main` and `feature/**`) is unchanged.
* **Caveat, unverified:** both workflows were registered on GitHub by their push-triggered runs. After this change no push can register them again. They should stay dispatchable from `feature/android-port` because the workflow already exists. If a dispatch is ever refused with "workflow not found", put the files on the default branch of the fork, or restore a temporary push trigger.

### 0A.6 Remaining verification gaps

1. Swift parity: deferred (§0A.4).
2. ARM64 runtime (arm64-v8a, armeabi-v7a, x86) and any physical device: pending.
3. Instrumented tests have no CI job.
4. The running application has never exercised the Rust core (§0A.7). *(Superseded: Step 14B wires the Rust core into the running app, and Step 14C uses it for recording distance; see [`STEP_14B_RUST_INTEGRATION.md`](STEP_14B_RUST_INTEGRATION.md).)*
5. M-2 (a Kotlin-side size guard before `parse_gpx`) and R8/ProGuard keep rules for JNA are open (R-6).
6. Longer fuzzing: only 300 s per target on one commit.

### 0A.7 Android application startup and Rust integration (analysis only, no code changed)

*Historical analysis, kept as written. Its proposals were implemented in Steps 14A to 14C; the outcomes are in [`STEP_14A_STARTUP_VERIFICATION.md`](STEP_14A_STARTUP_VERIFICATION.md), [`STEP_14B_RUST_INTEGRATION.md`](STEP_14B_RUST_INTEGRATION.md) and [`STEP_14C_RECORDING_VERIFICATION.md`](STEP_14C_RECORDING_VERIFICATION.md). Statements below such as "the application has not been launched successfully" describe the state at the time.*

**Observed [E, §0.3]:** the installed APK starts and then crashes with `MapLibreConfigurationException: Using MapView requires calling MapLibre.getInstance(...)`. This was **not** re-run on an emulator in this pass.

**Root cause [R]:** `grep` finds no call to `MapLibre.getInstance` anywhere under `android/`. `MapScreen.kt` creates `MapView(context)` inside `AndroidView { factory }`, and `MainActivity` composes it on the first frame, so the first composition throws. `OpenHikesApplication.onCreate()` only builds the Room database. MapLibre 11.5.1 has `MapLibre.getInstance(Context)` (checked in the SDK's `classes.jar`), which is the call the crash message asks for.

**Further defects on the path to a working map [R]:**

| # | Finding | Effect |
|---|---|---|
| 1 | `MapView` lifecycle is not forwarded (`onCreate`, `onStart`, `onResume`, `onPause`, `onStop`, `onDestroy`, `onLowMemory`; all exist on the SDK's `MapView`) | After fix 1, the view is created but the map does not render reliably, and native resources are not released |
| 2 | The style is a remote demo style (`demotiles.maplibre.org`) | Needs network. It shows a map, not a hiking map |
| 3 | No runtime permission request for location or notifications | Tapping Record calls `startService`, and the service calls `startForeground(..., TYPE_LOCATION)` without a granted location permission. It throws `SecurityException` on Android 14 or later. This is a second crash path, reached only on Record |
| 4 | `LocationTrackingService` never updates its `distanceMeters` / `elapsedSeconds` flows (a comment says "Update live stats") | The recorder HUD stays at 0 |

**Rust integration state [R]:**

* `:app` depends on `:core:rust-core`, and the APK contains `libopenhikes_ffi.so` and JNA for all four ABIs (§0.2).
* **No application code references `OpenHikesCoreBridge`** or any `app.openhikes.core.rust.ffi` symbol. `LocationTrackingService`, `MainActivity` and the feature modules use only the Kotlin `:core:model` implementations (`Geodesy`, `AutoPauseWatch`, `TrackJournal`).
* There are **no Kotlin repository classes** over Rust. The Rust core exposes functions (`parse_gpx`, `write_gpx`, `route_statistics`, `simplify_rdp`, `decimate`, ...) and three handles (`RouteProfileHandle`, `WatchTrackerHandle`, `TrailGraphIndex`). `OpenHikesCoreBridge` wraps only `calculateDistance`, `projectToMercator` and `simplifyCoordinates`.
* `:core:location` and the feature modules do not depend on `:core:rust-core`.
* There is no app-level instrumented test.

**Minimum changes for Step 14 (proposed, not authorized, not implemented):**

1. `:feature:map` gets a small initializer that calls `MapLibre.getInstance(context.applicationContext)`. `OpenHikesApplication.onCreate()` calls it before anything else. `:app` already depends on `:feature:map`, so MapLibre stays encapsulated there.
2. `MapScreen` forwards the host lifecycle to the `MapView` (a `DisposableEffect` with a `LifecycleEventObserver`). This needs `androidx.lifecycle:lifecycle-runtime-compose` (lifecycle 2.8.7 is already in the version catalog; it needs a new library entry).
3. `OpenHikesApplication` touches `OpenHikesCoreBridge.isUsingNative` once and logs `native=<bool> version=<coreVersion()>`. `:app` already depends on `:core:rust-core`.
4. One real call path from the running app into Rust: `LocationTrackingService` computes the live distance with `OpenHikesCoreBridge.calculateDistance` (and fills `distanceMeters` / `elapsedSeconds`). This needs `:core:location` to depend on `:core:rust-core`.
5. Request the location and notification permissions before starting the service (fixes finding 3).
6. An app-level instrumented smoke test (`ActivityScenario<MainActivity>`).

**Acceptance criteria:**

| # | Criterion | Evidence required |
|---|---|---|
| A1 | `:app:assembleDebug` succeeds; `:core:model:test`, `:core:rust-core:testDebugUnitTest`, `cargo test --workspace` unchanged and green | local and CI logs |
| A2 | The app starts on an x86_64 emulator with no crash within 10 s | `adb logcat` has no `FATAL EXCEPTION`; `dumpsys activity` shows `MainActivity` resumed |
| A3 | A `MapView` is created and the style loads (`onDidFinishLoadingStyle`) | a screenshot **and** a log or test assertion; a screenshot alone does not count |
| A4 | The running app logs `native=true` and a non-empty core version, from the real `libopenhikes_ffi.so` | logcat line from the app process |
| A5 | A Rust-backed value reaches the UI or service from the running app (live distance from `calculateDistance`) | instrumented test assertion on the real device or emulator |
| A6 | Tapping Record without permission does not crash; with permission the service starts | instrumented test or manual log |
| A7 | The smoke test passes on a 4 KB and a 16 KB page emulator | test reports |
| A8 | No Swift file, no Rust algorithm and no parity or fuzz test is changed | `git diff --stat` |

Runtime verification is claimed only when A2 to A5 have actually run on an emulator or device. As of this report **the application has not been launched successfully**.

**Proposed Step 14 sequence:** (1) MapLibre initializer plus lifecycle forwarding; (2) launch on the x86_64 emulator and capture logcat (A2, A3); (3) bridge touch-point and log (A4); (4) permissions flow (A6); (5) service live distance through the bridge (A5); (6) app-level smoke test on both page-size emulators (A7); (7) update this report and run CI. ARM64 stays pending until an arm64 target exists.


## 0. Completion pass (2026-12-24): remaining Step 13 blockers

Machine as above; Rust through `cargo +stable-x86_64-pc-windows-gnu`; Gradle with `-Popenhikes.rust.toolchain=stable-x86_64-pc-windows-gnu -Popenhikes.rust.profile=release`. Nothing was committed or pushed; no remote workflow was triggered.

### 0.0 Linux CI verification (2026-12-24) — **Android CI: PASS [E]**

Source: `gh run view 51546091381 --repo sahyadrix/OpenHikes` (read-only; nothing dispatched).

| Item | Value |
|---|---|
| Run | [51546091381](https://github.com/sahyadrix/OpenHikes/actions/runs/51546091381), workflow `Android CI`, event `push` |
| Ref / commit | `feature/android-port` / `5f4a341603178397fa3557947c9e761b10eddac3` (equals the current remote head) |
| Started / finished | 2026-12-24 08:30:52Z / 08:37:44Z, conclusion **success** |
| Runner | `ubuntu-latest` (both jobs) |

**Job `Rust core (test, lint, fuzz replay, Android build)` — success.** Pinned toolchain install, `fmt`, `clippy`, `cargo test --locked --workspace`, fuzz corpus replay, NDK install, `libopenhikes_ffi.so` for 4 ABIs plus Kotlin bindings, artifact upload. Test binaries (from the log): 158 + 15 + 13 + 3 + 24 + 14 + 5 = **232 passed, 0 failed**; fuzz replay **5 passed** in 5.85 s. This is the same 232 / 5 as the local Windows run (§0.7).

**Job `Android Build & Unit Tests` — success.** JDK 17, Gradle, pinned Rust, NDK, `:core:model:test :core:rust-core:test` (BUILD SUCCESSFUL, 4m 12s), `assembleDebug` (BUILD SUCCESSFUL, 1m 38s), APK ABI/JNA presence check, APK upload. The failure-report upload step was skipped, as intended.

This closes **R-5** (debug-profile Rust build on Linux) and **R-7** (`build-android.sh` ran on Linux, through Gradle's `buildRustDebug` / `buildRustRelease`). It also gives Linux evidence for the packaging check in §0.2.

Warnings in the run, none failing it: `ktlint` not found (generated `openhikes_ffi.kt` is not auto-formatted); Gradle home cache restore returned HTTP 400 (cold cache); `setup-java@v4` deprecated; Node 20 actions forced onto Node 24; `rustup` "auto-installation is deprecated". `android-ci.yml` uses tag-pinned actions (`@v4`, `@v3`), while the repository's other workflows pin full commit SHAs.

**Not covered by this run:** Swift parity, libFuzzer fuzzing, instrumented tests (no emulator job), arm64 runtime.

### 0.0.1 Pre-dispatch review of the remaining workflows (read-only, 2026-12-24)

*Historical. The registration question was settled by temporary push triggers and `rust-fuzz.yml` has since run (§0A.3); `swift-parity.yml` could not get a macOS runner (§0A.4); the triggers are removed (§0A.5). The runner name and statuses in the table below are as they were at the time.*

| | `swift-parity.yml` | `rust-fuzz.yml` |
|---|---|---|
| Status | **NOT RUN — READY only once the registration and runner questions below are settled** | **NOT RUN — READY to dispatch once registered** |
| Triggers | `workflow_dispatch` only | `workflow_dispatch` (input `seconds`, default 300) and weekly cron `0 3 * * 0` |
| Runner | `xcode-27` (preview macOS image label, also used by `ci.yml` and `testflight.yml`) | `ubuntu-latest` |
| Registered on GitHub | **No.** Not in `gh workflow list --all` | **No.** Not in `gh workflow list --all` |
| Files on remote | present on `feature/android-port`, absent on `main` | same |
| Inputs it needs | `Scripts/lib/simulator.sh`, `.github/actions/verify-xcode`, `OpenHikesTests/`, `android/.../fixtures`, `parity/swift/ParityDumpTests.swift`: all present in the commit | `fuzz/Cargo.toml`, `fuzz/Cargo.lock`, `gpx.dict`, targets `gpx_parse`, `match_trace`, `numeric_surface`: all present |
| Success criteria | `swift.json` non-empty; `parity_golden` output has `swift golden: largest relative length deviation` and no `SKIPPED` | each target runs `-max_total_time`; artifacts uploaded |
| Secrets / permissions | `contents: read` | `contents: read` |

Restrictions found:

1. **Registration.** The fork's Actions API lists only `Android CI`, which has a `push` trigger and ran. A workflow whose only trigger is `workflow_dispatch` is not registered, and so cannot be dispatched, until its file is on the default branch (`main`). GitHub documents that a `workflow_dispatch` workflow must be on the default branch. `rust-fuzz.yml` is dispatchable the same way. So neither can be run from `feature/android-port` as things stand. `gh workflow run <file> --ref feature/android-port` is therefore expected to fail; it was **not** tried.
2. **`xcode-27` runner.** The fork has **0 self-hosted runners**. `xcode-27` therefore has to be a GitHub-hosted label the fork's account can use. `ci.yml` calls it a preview image that can be unstable and slow to get a machine. The one successful upstream `ci.yml` run inspected had every `xcode-27` job skipped, and a scan of the last 30 upstream runs found no `xcode-27` job that had been assigned a runner, so availability **for this fork is not verified**. If no machine is ever assigned, the job waits in the queue (`timeout-minutes` counts execution, not queueing) and must be cancelled by hand. The pinned `Xcode_27.2` path and the simulator `iPhone 18 Pro` are checked by `verify-xcode` and `Scripts/lib/simulator.sh` at run time.
3. **`rust-fuzz.yml` cron** runs only from the default branch, so it will not fire from the feature branch. It is also a public-fork schedule: GitHub disables scheduled workflows in forks until enabled.
4. **`rust-fuzz.yml`** installs `cargo-fuzz` from source each run (minutes of the 30-minute budget); 300 s per target leaves room. `fail-fast: false`, so one target's finding does not hide the others.
5. `swift-parity.yml` copies `ParityDumpTests.swift` into `OpenHikesTests/Hikes/` on the runner only. The original Swift sources are not modified in the repository.

Safest execution path (nothing has been done yet; each step needs explicit authorization): see "Recommended next actions" in the hand-off for this pass. In short, put **only** `rust-fuzz.yml` and `swift-parity.yml` on a throw-away branch off `main` of the fork (or open the PR against the fork's own `main` without merging), so that they register, dispatch them with `--ref feature/android-port`, and never merge the throw-away branch.

### 0.1 Task 1 — `:app:assembleDebug` — **PASS [E]**

* **Reproduced** first: `:app:compileDebugKotlin` failed with `Cannot access 'androidx.room.RoomDatabase' which is a supertype of 'OpenHikesDatabase'` (`MainActivity.kt:45`) and `Unresolved reference 'Room'` (`OpenHikesApplication.kt:4,14`).
* **Root cause:** `:core:database` declared `androidx.room:room-runtime` with `implementation`. `OpenHikesDatabase` is a public class that extends `RoomDatabase`, and `:app` calls `Room.databaseBuilder(...)`, so `:app` needs Room on its *compile* classpath; `implementation` hides it.
* **Fix (one line, `android/core/database/build.gradle.kts`):** `implementation(libs.androidx.room.runtime)` → `api(libs.androidx.room.runtime)`. `room-ktx`, `kotlinx-coroutines-core`, the KSP compiler and `:core:model` stay `implementation`; `:app` gained no new direct dependency.
* **Command** (from `android/`): `.\gradlew.bat :app:assembleDebug --no-daemon -Popenhikes.rust.toolchain=stable-x86_64-pc-windows-gnu -Popenhikes.rust.profile=release` → **BUILD SUCCESSFUL** (2m 7s). Also `.\gradlew.bat assembleDebug` (the CI command, all modules) → BUILD SUCCESSFUL.
* APK: `android/app/build/outputs/apk/debug/app-debug.apk`, 58 881 829 B, SHA-256 `A66050EA85AF365E29717D345CF689AA01A7448333A0D5E3B9ADC4F621832C68`.

### 0.2 Task 2 — application APK packaging — **PASS [E]**

Inspected the **app** APK (not the androidTest APK).

| Check | Result |
|---|---|
| Rust library name | `libopenhikes_ffi.so`; the generated `openhikes_ffi.kt` loads `"openhikes_ffi"` (JNA `Native.register`) |
| ABIs with `libopenhikes_ffi.so` | arm64-v8a 876 896 B, armeabi-v7a 624 588 B, x86 1 051 692 B, x86_64 986 984 B |
| JNA | `jna` 5.19.1 as `@aar`; `libjnidispatch.so` present for all four ABIs (plus legacy `armeabi`, `mips`, `mips64`, harmless); `com.sun.jna.Native` is in `classes3.dex` and `classes11.dex` |
| Duplicates | none: no repeated `lib/**` entry name in the zip |
| Storage | all `lib/*.so` stored uncompressed (compressed size = size) |
| 16 KB ELF alignment (`llvm-readelf -lW`, NDK 26.1) | every `PT_LOAD` is `0x4000` for all 64-bit libraries (arm64-v8a and x86_64: `libopenhikes_ffi`, `libjnidispatch`, `libmaplibre`, `libandroidx.graphics.path`) **and** for the 32-bit Rust and JNA libraries. **Exception:** `libmaplibre.so` for armeabi-v7a and x86 is `0x1000` (third-party; 32-bit ABIs are outside Google Play's 16 KB requirement) |
| `zipalign -c -P 16 -v 4 app-debug.apk` (build-tools 37.0.0) | every `lib/*.so` **OK**, `Verification successful` |

### 0.3 Task 3 — Android integration — **PASS on x86_64 [E]; ARM64 BLOCKED**

| Run | Command | Result |
|---|---|---|
| AOSP API 35 x86_64, 4 KB pages (`openhikes_api35`) | `.\gradlew.bat :core:rust-core:connectedDebugAndroidTest :app:installDebug …` | **28 / 28**, 0 failures/errors/skipped |
| Google APIs API 35 x86_64, **16 KB pages** (`openhikes_api35_16k`, `getconf PAGE_SIZE` = 16384, kernel 6.6.50) | `.\gradlew.bat :core:rust-core:connectedDebugAndroidTest …` | **28 / 28**, 0 failures/errors/skipped |

Covered by those 28 tests: native library load and UniFFI handshake, `isUsingNative`, Kotlin→Rust calls, typed Rust→Kotlin error propagation, GPX parse/round-trip and real fixtures, geographic calculations and coordinate validation, simplification, elevation, route profile, map matching, routing, watch tracker, concurrent calls.

* **ARM64: BLOCKED.** Only x86_64 AVDs exist; no arm64 system image is installed, no physical device is attached, and the x86 host cannot run an arm64 Android 15 image at usable speed. Instrumented tests were **not** run on arm64-v8a, armeabi-v7a or x86. arm64 is verified at ELF/zip level only (§0.2).
* **App launch (finding, not Step 13 code):** the installed app APK starts (`am start` Status ok) and then crashes with `MapLibreConfigurationException: Using MapView requires calling MapLibre.getInstance(...)` at `MapScreen.kt:29`. `MapLibre.getInstance` is never called anywhere in `android/`. This is a Step 12 skeleton defect, unrelated to Rust. Also, **no app code calls `OpenHikesCoreBridge` yet**, so Rust is proven at library level on Android and packaged in the app, but not exercised from the running app. Both were left alone (Step 14 / app integration).
* The instrumented suite lives in `:core:rust-core`; there is no app-level instrumented test.

### 0.4 Task 4 — Fuzzing — **BLOCKED (executed: stable replay only)**

* Existing targets (`fuzz/fuzz_targets`): `gpx_parse` (malformed GPX, with `gpx.dict` and 30 seeds), `match_trace` (map matching), `numeric_surface` (everything numeric the FFI exposes).
* **Gaps found against the requested priorities:** `validate_coordinates` and direct routing calls were not exercised. Added to the shared bodies in `fuzz/src/lib.rs`: `geo::validate_coordinates` in `numeric_surface`, and `Router::shortest_path` / `path_options` with hostile node ids and budgets in `match_trace_input`. Simplification (`rdp_indices`, `decimated_indices*`) was already covered.
* **Linux execution unavailable:** no WSL (`wsl --status`: not installed), no Docker, `cargo fuzz` not installed; libFuzzer does not build on this Windows host. Nothing was fuzzed by libFuzzer. Duration of coverage-guided fuzzing: **0 s**. Findings: none (none could be produced).
* **Executed instead (regression replay, not fuzzing):** `cargo +stable-x86_64-pc-windows-gnu test --locked --no-default-features --release` in `native/fuzz`: exit 0, **5 / 5** replay tests in 12.26 s, after the new target code (seed corpus, 4 000 mutated GPX inputs, 3 000 random GPX inputs, 3 000 structured matching/routing inputs, 3 000 structured numeric inputs).
* **CI workflow added:** `.github/workflows/rust-fuzz.yml` (manual and weekly, ubuntu, nightly, `cargo fuzz run <target> -- -max_total_time=<s, default 300> -rss_limit_mb=2048 -max_len=65536 -timeout=10`, one job per target, artifacts and log uploaded). **Never run; its commands are unverified.**

### 0.5 Task 5 — Swift parity — **BLOCKED** — *now DEFERRED, NOT VERIFIED (§0A.4)*

* No macOS, no Swift toolchain. `swift.json` does not exist and was not fabricated. **Swift parity is not claimed.**
* **Format check (by reading, [R]):** every key `ParityDumpTests.swift` writes (`producer`, `fixtures[*].refused|tracks[*].{points, distance_meters, name, start, duration, moving_duration, low, high, gain, loss, average_mps, moving_average_mps, max_mps, leg_distances_first_20, rdp_kept, decimated_180, profile.{total_distance_meters, sample_count, middle, nearest_to_last}}`, `scenarios.{distance_cases, matching.{matched_trail_name, leg_count, points}}`) is read by `swift_golden_agrees_with_the_core` in `parity_golden.rs` with the same name and JSON type; a null `matched_trail_name` maps to `as_str() == None`. The Swift symbols it calls (`GPXImport.loadAll`, `HikeRouteStatistics`, `CommunityRouteOutline.simplify`, `decimatedIndices`, `RouteProfile`, `RouteGeometry.distanceMeters`, `TrailGraph(points:ways:)`, `FixtureWay`, `TrailMatcher.match(points:graph:)`) all exist in the repository with matching labels. **Neither the Swift file nor the Swift→Rust path has been compiled or executed.**
* **Defect fixed:** the documented command passed `OPENHIKES_FIXTURES` / `OPENHIKES_PARITY_OUT` to `xcodebuild` unprefixed, which does not reach the test process. They must be `TEST_RUNNER_OPENHIKES_FIXTURES` / `TEST_RUNNER_OPENHIKES_PARITY_OUT`. Corrected in `ParityDumpTests.swift` (header comment) and `docs/NUMERICAL_DIFFERENCES.md`.
* **CI workflow added:** `.github/workflows/swift-parity.yml` (manual, runner label `xcode-27` as used by `ci.yml`): copies the test into `OpenHikesTests/Hikes/`, runs `dump()`, **fails if `swift.json` is missing** (the Rust test otherwise returns success when it is absent), runs `parity_golden -- --nocapture`, **fails on `SKIPPED`**, uploads `swift.json`. **Never run.**

### 0.6 Task 6 — GitHub Actions — **`android-ci.yml` PASS (run 51546091381, §0.0); `swift-parity.yml` and `rust-fuzz.yml` NOT RUN**

Written before the first run; kept as the original review. `android-ci.yml` has since executed successfully on Linux (§0.0). The two manual workflows have not executed.

| Item | Status |
|---|---|
| Rust toolchain installation | present (`rustup show active-toolchain \|\| rustup toolchain install`, both jobs; reads `rust-toolchain.toml`) |
| Android SDK | relies on the `ubuntu-latest` image's preinstalled SDK/cmdline-tools; not installed by the workflow |
| Android NDK | present (`sdkmanager "ndk;26.1.10909125"`), both jobs; the single `echo "y"` answers one licence prompt only, which the image's pre-accepted licences should make moot — unverified |
| Gradle configuration | `setup-gradle@v3`, JDK 17, `chmod +x gradlew` |
| Native library compilation | Gradle job: `buildRust<Variant>` runs `scripts/build-android.sh` on Linux (**that bash script has never run**); Rust job runs it directly and uploads `target/android` |
| Kotlin compilation / unit tests | `:core:model:test :core:rust-core:test`, then `assembleDebug` |
| Rust tests | `fmt --check`, `clippy -D warnings`, `cargo test --locked --workspace`, fuzz replay |
| APK build | `assembleDebug` |
| Artifact upload | **added**: APK (`openhikes-debug-apk`) and an ABI/JNA presence check on the APK |
| Failure reporting | **added**: `gradle-reports` upload on failure (previously none) |
| Not covered | instrumented tests (no emulator job), arm64, Swift, libFuzzer — the last two have their own manual workflows above |

### 0.7 Final check results (this pass)

| Check | Command | Result |
|---|---|---|
| Android APK build | `gradlew :app:assembleDebug` / `assembleDebug` | **PASS** |
| Native packaging | §0.2 | **PASS** (app APK, 4 ABIs, 16 KB, no duplicates) |
| Rust tests | `cargo +stable-x86_64-pc-windows-gnu test --workspace --release --locked` (in `native/`) | exit 0, **232 / 232**; `fmt --all --check` exit 0 |
| Fuzz replay | see §0.4 | 5 / 5 |
| Kotlin unit tests | `gradlew :core:model:test :core:database:testDebugUnitTest :core:rust-core:testDebugUnitTest` | BUILD SUCCESSFUL; 12 / 12 (`:core:database` has no tests) |
| Android instrumentation | §0.3 | **28 / 28 on x86_64, 4 KB and 16 KB pages** |
| ARM64 runtime | — | **BLOCKED** (not run) |
| 16 KB compatibility | §0.2, §0.3 | **PASS** for Rust, JNA, MapLibre-64-bit and AndroidX libs (ELF + `zipalign -P 16` + runtime on a 16 KB kernel, x86_64); arm64 not run; third-party `libmaplibre.so` 32-bit is 4 KB |
| Swift parity | — | **BLOCKED** |
| Fuzzing | — | **BLOCKED** (replay only) |
| GitHub Actions execution | run 51546091381 | **`Android CI` PASS (both jobs, Linux)**; `swift-parity.yml` and `rust-fuzz.yml` **NOT RUN** |

Verdict of this pass: **Step 13 is NOT COMPLETE.** Mandatory items still unverified: Swift parity (R-1), libFuzzer fuzzing (R-2), arm64 runtime (R-3). The Room/app-APK blocker (R-4) and, since the Linux CI run (§0.0), R-5 and R-7 are closed.

---

## 1. Issues resolved

| ID | Original finding | Result |
|---|---|---|
| H-1 | Library not packaged; bridge not wired | **Resolved [E]** — §4, §5, §9 |
| H-2 | No Android runtime verification | **Resolved for x86_64 [E]**; arm64/armv7/x86 and physical devices **not run** |
| H-3 | 64-bit `.so` 4 KiB aligned | **Resolved [E]** — every `PT_LOAD` is `0x4000` in all four ABIs and in JNA's `libjnidispatch.so`; `zipalign -c -P 16` passes; 28/28 tests pass on a real 16 KB-page kernel |
| H-4 | Swift parity not measured | **Not resolved — BLOCKED.** The dump and comparison were extended (§10) but have never run against Swift |
| H-5 | No FFI tests for matching, routing, profile, tracker | **Resolved [E]** — 14 new Rust tests, 28 Kotlin instrumented tests |
| M-1 | Unbounded allocation in `decimate*` | **Resolved [E]** — `MAX_INDEX_COUNT = 1_000_000`, typed `InputTooLarge` |
| M-2 | `parse_gpx` copies the buffer before the size check | **Not fixable on the Rust side**; documented, Kotlin callers must guard (README) |
| M-3 | Gradle task: no toolchain override, no wrapper | **Resolved [E]** — wrapper added, properties `openhikes.rust.*` |
| M-4 | JNA minimum undocumented | **Resolved** — ≥ 5.17 documented, 5.19.1 pinned and tested |
| M-5 | `cargo audit` / `deny` not run; fuzz not run | audit and deny **Resolved [E]**; `cargo fuzz` **BLOCKED** |
| M-6 | Incomplete benchmarks | **Resolved [E]** — elevation and routing added; 15 benchmarks run |
| M-7 | `TrackJournalTest` failing | **Resolved [E]** — production fix, test unchanged |
| §13.10 | No public coordinate validator | **Resolved [E]** — `validate_coordinates` exported |
| L-1, L-2 | RDP worst case; uniffi build crates | Unchanged, documented (not blocking) |

## 2. Files modified

All paths relative to `c:\IBM_Bob\OpenHikes`.

**Rust (`android/core/rust-core/native/`)**
* `core/src/error.rs`, `core/src/simplify.rs`, `core/src/geo.rs` — bounded decimation, `InputError::TooLarge`, `validate_coordinates`
* `ffi/src/lib.rs`, `ffi/src/error.rs` — `decimate` returns `Result`; `validate_coordinates` exported; `CoreError::InputTooLarge`
* `ffi/tests/smoke.rs` (updated), `ffi/tests/objects.rs` (**new**, 14 tests)
* `core/tests/parity_golden.rs` — Swift-golden comparisons for profile, distance cases and matching; self-consistency test
* `core/benches/core.rs` — elevation and routing benchmarks
* `parity/swift/ParityDumpTests.swift` — profile and scenario dump (never compiled)
* `scripts/build-android.ps1`, `scripts/build-android.sh` — 16 KB link flag; `-BuildType`, `-Abis`, `TOOLCHAIN`
* `deny.toml` (**new**), `README.md`, `docs/NUMERICAL_DIFFERENCES.md`

**Android (`android/`)**
* `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar` (**new**), `gradle/wrapper/gradle-wrapper.properties` (`networkTimeout` 120000)
* `gradle/libs.versions.toml` — `jna 5.19.1`, `androidx-test-runner 1.7.0`
* `core/rust-core/build.gradle.kts` — rewritten as an Android library with a per-variant `BuildRustAndroid` task
* `core/rust-core/src/main/kotlin/.../OpenHikesCoreBridge.kt` — rewired to the generated API
* `core/rust-core/src/androidTest/kotlin/.../RustCoreFunctionsInstrumentedTest.kt`, `RustCoreObjectsInstrumentedTest.kt` (**new**)
* `core/model/src/main/kotlin/.../TrackJournal.kt` — header fix
* `app/build.gradle.kts` — depends on `:core:rust-core`

**Other:** `.github/workflows/android-ci.yml` (Rust, NDK and `chmod +x gradlew` steps for the Gradle job), `docs/android-port/RUST_CORE_VERIFICATION_REPORT.md` (status update), this report.

## 3. Architecture changes

* **One FFI architecture only:** UniFFI 0.33 + JNA, as before. No second binding path was introduced.
* `:core:rust-core` changed from `kotlin.jvm` to an Android library (`com.android.library`, namespace `app.openhikes.core.rust`, minSdk 26, NDK 26.1.10909125).
* The opt-in `buildRustAndroid` `Exec` task was replaced by a cacheable `BuildRustAndroid` task per variant (`buildRustDebug`, `buildRustRelease`), registered through `androidComponents.onVariants`; its output feeds `variant.sources.jniLibs` and `variant.sources.java`. Inputs: Rust sources, Cargo files, scripts, build type, ABIs, toolchain, API level, NDK version. The NDK path is derived as `sdkDirectory/ndk/<ndkVersion>` because `sdkComponents.ndkDirectory` resolved empty here.
* **Mercator contract:** Rust `project_mercator` returns unit-square coordinates; Kotlin's `Mercator` uses EPSG:3857 metres. The bridge converts with `(ux − 0.5)·WORLD`, `(0.5 − uy)·WORLD`.
* **Behaviour decisions:** `RouteProfile.match_fixes` and `WatchTracker.advance_batch` return `None` for a non-finite fix instead of raising (documented in tests). The bridge falls back to Kotlin only on `LinkageError`, and exposes `isUsingNative` so tests can prove which path ran.
* The default JNA `Cleaner` path is used on Android (no `System.loadLibrary("openhikes_core")` any more).

## 4. Native packaging results

**Packaging [E].** APK inspected: `core/rust-core/build/outputs/apk/androidTest/debug/rust-core-debug-androidTest.apk` (the library's instrumentation APK).

| ABI | `libopenhikes_ffi.so` | `libjnidispatch.so` | Stored uncompressed |
|---|---|---|---|
| arm64-v8a | 876 888 B | 165 992 B | yes |
| armeabi-v7a | 624 580 B | 116 344 B | yes |
| x86_64 | 986 976 B | 116 904 B | yes |
| x86 | 1 051 684 B | 116 260 B | yes |

JNA also ships legacy `armeabi`, `mips`, `mips64` copies of `libjnidispatch.so`; they are harmless.

**Superseded by §0.1:** at the time of this section the `:app` APK was not produced: `:app:assembleDebug` failed in `:app:compileDebugKotlin` (`Cannot access 'androidx.room.RoomDatabase' … supertype of OpenHikesDatabase`, `Unresolved reference 'Room'`). Cause: `:core:database` declared Room with `implementation`. Fixed afterwards with `api`; the app APK builds and is inspected in §0.2.

## 5. Gradle results

| Command (from `android/`, `JAVA_HOME` = JDK 17) | Result |
|---|---|
| `gradle wrapper --gradle-version 8.11.1` | wrapper generated; distribution SHA-256 `f397b287…` matches the published checksum |
| `gradlew :core:model:test :core:rust-core:testDebugUnitTest --no-daemon -Popenhikes.rust.toolchain=stable-x86_64-pc-windows-gnu -Popenhikes.rust.profile=release` | **exit 0**, BUILD SUCCESSFUL; task chain `buildRustDebug → compileDebugKotlin → testDebugUnitTest` [E] |
| `gradlew :core:rust-core:connectedDebugAndroidTest …` | **BUILD SUCCESSFUL** on both AVDs (§7) |
| `gradlew :app:assembleDebug …` | **FAILED** — pre-existing Room visibility defect (§4) |

Environment limit: a first-time *debug* host build of `getrandom`'s build dependency needs a full mingw `dlltool`, which this machine lacks, so local runs use `-Popenhikes.rust.profile=release` even for the debug variant. The tests therefore ran against release-profile `.so` files. A Linux CI runner is unaffected; CI was not run.

## 6. ABI and 16 KB results

`llvm-readelf -lW` on the files inside the APK **[E]**:

| ABI | `libopenhikes_ffi.so` LOAD `Align` | `libjnidispatch.so` LOAD `Align` |
|---|---|---|
| arm64-v8a | `0x4000` ×4 | `0x4000` ×2 |
| x86_64 | `0x4000` ×4 | `0x4000` ×2 |
| armeabi-v7a | `0x4000` ×4 | `0x4000` ×2 |
| x86 | `0x4000` ×4 | `0x4000` ×2 |

* Fix: `-Clink-arg=-Wl,-z,max-page-size=16384` in both build scripts (previously `0x1000`).
* `zipalign -c -P 16 -v 4` (build-tools 36.0.0) on the APK: every `lib/*.so` entry **OK**, `Verification successful`, exit 0 **[E]**.
* **Runtime on 16 KB pages [E]:** AVD `openhikes_api35_16k`, `getconf PAGE_SIZE` = 16384, kernel `6.6.50-android15`, x86_64. 28/28 instrumented tests pass (§7).
* Google Play's 16 KB requirement concerns 64-bit ABIs; arm64-v8a was verified at ELF/zip level only, not at runtime.

## 7. Rust, Kotlin and instrumentation test results

**Rust** — final run after the last source edit, `cargo +stable-x86_64-pc-windows-gnu … --locked`:

| Command | Exit | Result |
|---|---|---|
| `cargo fmt --all --check` | 0 | clean (after `cargo fmt --all` reformatted the newly added test code; an earlier check exited 1 for that reason) |
| `cargo clippy --workspace --all-targets -- -D warnings` | 0 | clean |
| `cargo test --workspace` | 0 | **232 / 232** |
| `cargo test --workspace --release` | 0 | **232 / 232** |
| `cargo build --workspace --release` | 0 | OK |
| `cargo test --no-default-features --release --manifest-path fuzz/Cargo.toml` | 0 | 5 / 5 replay tests |

Breakdown (debug = release): lib 158, `fixtures_gpx` 15, `gpx_fuzz_corpus` 13, `parity_golden` 3, `properties` 24, `ffi/tests/objects.rs` 14, `ffi/tests/smoke.rs` 5. Original audit: 210. New: +7 core safety tests, +14 FFI object tests, +1 parity self-consistency test. No coverage tool was run, so no percentage is claimed.

**Kotlin unit (host JVM)** — `:core:model:test` and `:core:rust-core:testDebugUnitTest`, exit 0: `AutoPauseWatchTest` 1, `GeodesyTest` 2, `HikeFormattersTest` 2, `MercatorTest` 2, `RouteProfileTest` 2, **`TrackJournalTest` 1**, `OpenHikesCoreBridgeTest` 2 = 12 / 12, 0 failures. (Original: 9/10 on the model suite.) These run on a desktop JVM and **do not prove Android runtime**.

**Kotlin instrumented (Android)** — `RustCoreFunctionsInstrumentedTest` (+ objects), 28 tests, 0 failures, 0 errors, 0 skipped:

| AVD | Page size | Result |
|---|---|---|
| `openhikes_api35` (AOSP, API 35, x86_64) | 4096 | 28 / 28 **[E]** |
| `openhikes_api35_16k` (`google_apis_ps16k`, API 35, x86_64) | 16384 | 28 / 28 **[E]** |

Covered: library load and UniFFI handshake, `isUsingNative`, `pathLength`/`legDistances`, GPX parse and round-trip, two real fixtures (330 and 507 points), typed error propagation, coordinate validation, RDP and bounded decimation, elevation, `RouteProfileHandle`, `WatchTrackerHandle`, `TrailGraphIndex` matching, routing, and concurrent calls. Fixtures are served as test assets.

Not run: arm64-v8a, armeabi-v7a and x86 at runtime; any physical device; instrumented tests against a *debug-profile* `.so` (host limit, §5).

## 8. Kotlin–Rust interoperability

* **PASS on x86_64 Android, 4 KB and 16 KB pages [E]**, release-profile library, JNA 5.19.1.
* The earlier desktop-JVM driver (11/11 with JNA 5.17.0) was not rerun with 5.19.1; it is superseded by the emulator runs.
* JNA's `Cleaner` fallback is what Android uses; no leak or lifecycle failure appeared in the object tests, but a long-running leak test was not performed.
* Not demonstrated: ABI selection on an arm64 device, Play/AAB packaging, ProGuard/R8 behaviour (JNA needs keep rules in a minified build; none are configured because `:app` does not build yet).

## 9. Packaging verdict

Native packaging **PASS** at library level (all four ABIs, uncompressed, 16 KB aligned, verified in the APK) **and, since §0.2, in the application APK.**

## 10. Swift parity results — **BLOCKED**

* `parity/golden/swift.json` does **not** exist; no Swift toolchain was available (Windows). No file was fabricated.
* `ParityDumpTests.swift` now also dumps `RouteProfile` figures (total length, sample count, midpoint, nearest point to the last fix), five haversine cases (equator, antimeridian, pole, identical points, ordinary leg) and one trail-matching scenario. **It has never been compiled or run.**
* `parity_golden.rs` gained the matching comparison code for all of the above. When `swift.json` is absent the Swift test prints `SKIPPED` and returns; **that branch has never executed against Swift output**. A Rust-only test (`matching_scenario_is_self_consistent`) pins the matching scenario's shape and is not Swift evidence.
* Existing evidence, unchanged: Python reference vs Rust on 19 tracks, largest relative length deviation **2.47e-15**; algorithm-by-algorithm reading of four Swift files.
* To close it: on a Mac run the command in `docs/NUMERICAL_DIFFERENCES.md` §1, then `cargo test -p openhikes-core --test parity_golden`.

## 11. Security findings

| Item | Result |
|---|---|
| `cargo audit` 0.23.0 (`audit --file Cargo.lock`), 140 crates | **exit 0, 0 vulnerabilities.** 1 warning: RUSTSEC-2026-0374 `basic-toml` 0.1.10 unmaintained, reached only through `uniffi_bindgen → askama_derive` (build-time, not linked into the `.so`). The binary's SHA-256 could not be checked: no checksum is published for this release |
| `cargo deny` 0.22.3 (`check`) with the new `deny.toml` | **exit 0**: advisories ok, bans ok, licenses ok, sources ok. Warnings only: duplicate `syn`, `windows-link`, `windows-sys`; unused license allowances. Binary SHA-256 verified |
| `cargo fuzz` | **BLOCKED** — libFuzzer does not build on Windows; no WSL. The 5 replay tests over the committed corpus are a regression check, **not** fuzzing |
| M-1 allocation bound | Fixed: counts above 1 000 000 return `InputTooLarge` instead of allocating up to ~32 GB; 7 tests |
| M-2 | Open, documented: UniFFI copies the `ByteArray` before Rust checks the 32 MiB cap. Mitigation is on the Kotlin caller |
| MPL-2.0 | The 9 `uniffi*` crates are MPL-2.0 and are linked into the shipped library; license policy owner should confirm |
| `unsafe` | None hand-written; core `forbid`, ffi `deny` |

Open and unverified: Kotlin-side input guard for M-2 was **not** added (out of the Rust scope), L-1 worst-case RDP not measured.

## 12. Benchmarks

`cargo +stable-x86_64-pc-windows-gnu bench -p openhikes-core --bench core --locked -- --quick`, exit 0, run with no emulator or Gradle process active. Criterion `--quick` (low / estimate / high). Desktop numbers only; **no Android device timings exist** and no Kotlin or Swift comparison, so no speed-up claim is made.

| Benchmark | Time |
|---|---|
| `geometry/haversine_path_length_100k` | 4.11 / 4.17 / 4.19 ms |
| `geometry/route_statistics_100k` | 22.9 / 23.0 / 23.3 ms |
| `geometry/rdp_100k_tolerance_5m` | 78.4 / 80.3 / 80.8 ms |
| `geometry/decimate_100k_to_1000` | 2.92 / 2.94 / 3.04 µs |
| `geometry/mercator_project_batch_100k` | 1.80 / 1.82 / 1.89 ms |
| `elevation/summarize_100k` (new) | 0.559 / 0.563 / 0.581 ms |
| `elevation/despiked_100k` (new) | 2.77 / 2.79 / 2.84 ms |
| `gpx/parse_100k_points` | 92.5 / 96.6 / 97.6 ms |
| `spatial/edge_grid_build_20k` | 1.04 / 1.07 / 1.07 ms |
| `spatial/edge_grid_query_1000` | 84.4 / 84.9 / 87.0 µs |
| `spatial/graph_index_build_lattice_60` | 2.41 / 2.49 / 2.51 ms |
| `spatial/graph_candidates` | 22.9 / 22.9 / 22.9 µs |
| `routing/shortest_path_corner_to_corner_lattice_60` (new) | 1.11 / 1.12 / 1.15 ms |
| `routing/path_options_3_lattice_60` (new) | 41.2 / 41.5 / 42.8 ms |
| `matching/match_trace_1000_fixes_lattice_60` | 229 / 236 / 238 ms |

The same benchmarks differ by up to ~60 % from the earlier audit's run (`match_trace` 187 ms then, 236 ms now) — `--quick` noise on a laptop. Treat each as ±30 %.

## 13. Remaining blockers

| ID | Status | Item | Needed to close |
|---|---|---|---|
| R-1 | **DEFERRED, NOT VERIFIED (§0A.4)** | Swift functional parity (no `swift.json`); three macOS runner acquisitions failed | A Mac with Xcode, or an available hosted macOS runner; run `ParityDumpTests`, then `parity_golden` |
| R-2 | **Closed for one commit (§0A.3)** | Coverage-guided fuzzing | Run 51556350478: 3 targets × 300 s passed on `aed94adc`. Longer runs remain optional |
| R-3 | Open (**PENDING**) | arm64-v8a / armeabi-v7a / x86 runtime; physical-device run | An arm64 device or emulator image; the instrumented suite is ready |
| R-4 | **Closed (§0.1)** | `:app:assembleDebug` failed because `:core:database` hid `room-runtime` behind `implementation` | Fixed with `api(libs.androidx.room.runtime)`; app APK inspected in §0.2 |
| R-5 | **Closed (§0.0)** | Debug-profile Rust build not possible on this Windows host | Linux CI run 51546091381 built debug and release on `ubuntu-latest` |
| R-6 | Open | M-2 Kotlin-side size guard; ProGuard/R8 keep rules for JNA | Step 14 / app integration |
| R-7 | **Closed (§0.0)** | `build-android.sh` (bash) was untested | Ran on Linux in run 51546091381 (both jobs) |
| R-8 | Note | `OpenHikes/AGENTS.md` shows as modified (2 000+ lines replaced by a 4.8 KB file identical to `c:\IBM_Bob\AGENTS.md`), written before this work and not touched by it. `git checkout -- AGENTS.md` inside `OpenHikes` restores it if unintended | User decision |

## 14. Side effects and cleanup

* Created under `%TEMP%`: audit tools, logs, a Gradle distribution cache entry under `%USERPROFILE%\.gradle`, two AVDs and two SDK system images under the Android SDK (outside the repository).
* Gradle runs created `android/.gradle`, `android/.kotlin` and `build/` directories; they were removed at the end of this task. `native/target/**` is git-ignored build output.
* Nothing was committed, pushed or changed remotely.

## 15. Final verdict

**PARTIALLY COMPLETE** (state before the §0 completion pass; the app APK blocker R-4 has since been closed, the rest stands). The Rust core is implemented, hardened, benchmarked, audited (audit and deny only), packaged, 16 KB aligned, wired into Kotlin, and passes 232/232 Rust tests, 12/12 Kotlin unit tests and 28/28 instrumented tests on x86_64 emulators at both page sizes. It is not COMPLETE because Swift parity (R-1) and coverage-guided fuzzing (R-2) are BLOCKED, runtime evidence is x86_64 only (R-3), and CI has never run.

**Before Step 14 (updated):** (1) run `ParityDumpTests` on a Mac (`swift-parity.yml`) and `cargo fuzz` on Linux (`rust-fuzz.yml`); (2) run the instrumented suite once on an arm64 image or device; (3) run `android-ci.yml` once; (4) separately, initialise MapLibre and call the bridge from the app (Step 12/14 code). The R-4 fix and the app-APK inspection are done (§0).
