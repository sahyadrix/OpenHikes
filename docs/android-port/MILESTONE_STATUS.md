# OpenHikes Android Port: Milestone Status

Branch: `feature/android-port` (fork `sahyadrix/OpenHikes`). Last reconciled: 2026-12-24.
This is the single summary of Steps 13 to 14C. It does not replace the per-step documents; each section links to them.
Where this file and an older per-step document differ, this file and the status notes at the top of each per-step document apply.
Original statements in the per-step documents are kept as audit history.

Evidence rules used here:

- **Implementation** status (is the code written and merged on the branch) is separate from **verification** status (what has been proven, and where).
- **Linux CI** means GitHub Actions on `ubuntu-latest`, a clean checkout with no excluded Gradle tasks. **Local Windows** builds are cached and exclude `:core:rust-core:buildRustDebug` (the host has no MSVC `link.exe`); they are not clean builds.
- **Emulator** results (`openhikes_api35`, Android 15, x86_64) are not physical-device results. **Simulated GPS** (a `LocationManager` test provider) is not real GPS.
- CI compiles the instrumented test APK but **does not run any instrumented test** (no emulator job).

## 1. Project overview

OpenHikes is an open-source iOS hiking app by Zsombor Rajki (upstream `ZsomborRajki/OpenHikes`, see `LICENSE`). This branch is an
unofficial Android port in the fork `sahyadrix/OpenHikes`, in `android/`. It is **not merged into `main`**, and no pull request exists.
The port reuses the Swift app's algorithms through a shared Rust core (`android/core/rust-core/native`, UniFFI + JNA) and a Kotlin/Compose app.
The Swift app and its original authorship are untouched by this documentation work.

## 2. Milestone status summary

| Step | Milestone | Implementation | Verification | Commit | Linux CI run |
|---|---|---|---|---|---|
| 13 | Rust core | **COMPLETE** | **CONDITIONALLY ACCEPTED** | `5f4a3416` (initial), `d3e8ea0b` (final cleanup) | 51546091381, 51570837723 |
| 13 | Swift-to-Rust parity | n/a | **DEFERRED - NOT VERIFIED** | n/a | runs 51558910677, 51565618048 failed to acquire a runner |
| 13 | ARM64 runtime | n/a | **PENDING** | n/a | n/a |
| 14A | MapLibre initialization and startup | **COMPLETE** | **CONDITIONALLY ACCEPTED** | `f60a8835` | 51585597230 |
| 14B | Rust core integration into the app | **COMPLETE** | **CONDITIONALLY ACCEPTED** | `ec2a8b5d` | 51592163480 |
| 14C | GPS recording and live statistics | **COMPLETE** | **CONDITIONALLY ACCEPTED** | `ab03a33e` | 51603386398 |

"CONDITIONALLY ACCEPTED" always means: proven on the local x86_64 emulator and by a clean Linux CI build, but not on a physical device, and instrumented tests
were not run by CI. The specific extra conditions are in sections 3 to 6 and 10. No milestone is marked BLOCKED; the only DEFERRED and PENDING items are the two Step 13 rows above.

## 3. Step 13: Rust core

Documents: [`RUST_CORE_VERIFICATION_REPORT.md`](RUST_CORE_VERIFICATION_REPORT.md) (original audit, baseline),
[`RUST_CORE_REMEDIATION_REPORT.md`](RUST_CORE_REMEDIATION_REPORT.md) (remediation and final status in section 0A),
[`android-skeleton-architecture.md`](android-skeleton-architecture.md),
`android/core/rust-core/native/README.md` and `native/docs/NUMERICAL_DIFFERENCES.md`.

| Status item | Value |
|---|---|
| Rust core implementation | **COMPLETE** |
| Rust core verification | **CONDITIONALLY ACCEPTED** |
| Swift parity | **DEFERRED - NOT VERIFIED** |
| ARM64 runtime | **PENDING** |

Evidence (all checked against the GitHub Actions API on 2026-12-24 unless noted):

| Evidence | Result |
|---|---|
| Android CI run 51546091381, commit `5f4a341603178397fa3557947c9e761b10eddac3` | success, both jobs |
| Android CI run 51570837723, cleanup commit `d3e8ea0b155834b56730024f35f8191a27ad130a` | success, both jobs |
| Rust fuzzing run 51556350478, commit `aed94adc0b77ee57ac39a63d8e9d78d92ababb1a`, 3 targets × 300 s | success. Smoke-level evidence only |
| Rust tests (local Windows and CI) | 232 passed, 0 failed (158 + 15 + 13 + 3 + 24 + 14 + 5) |
| Fuzz corpus replay on CI | 5 tests at `5f4a3416`; 20 + 5 from `aed94adc` onward |
| Kotlin unit tests (host JVM, local) | 12/12 at the Step 13 remediation point |
| Android instrumentation (local) | 28/28 on x86_64 emulators with 4 KB pages and with 16 KB pages |
| 16 KB page compatibility | all 64-bit `PT_LOAD` segments `0x4000`; `zipalign -P 16` passes; runs on a 16 KB kernel (x86_64 only). Third-party 32-bit `libmaplibre.so` is `0x1000` |
| `cargo audit` / `cargo deny` | run locally, 0 vulnerabilities; 1 unmaintained-crate warning (build-time only) |
| Benchmarks | 15 desktop benchmarks (Criterion `--quick`, ±30 % noise); no Android device numbers; no Rust-vs-Kotlin or Rust-vs-Swift speed claim |

Coverage of the Step 13 topics: workspace architecture, geodesy, GPX parse/export, elevation, simplification, trail matching, spatial index, offline
routing, route profile, watch tracker, UniFFI bindings, Kotlin interop and ABI support are in the verification report sections 3 to 10 and the remediation report
sections 3 to 8. Security, fuzzing and benchmarks are in verification sections 11 and 12 and remediation sections 0A.3, 11 and 12.

## 4. Step 14A: MapLibre initialization and startup

Document: [`STEP_14A_STARTUP_VERIFICATION.md`](STEP_14A_STARTUP_VERIFICATION.md).

- Original crash: `MapLibreConfigurationException`, because `MapLibre.getInstance` was never called (section 0 of that document).
- Commit `f60a88351dbe82e8ab67f05ee55379d0787576a3`; Android CI run 51585597230 success (both jobs, no excluded tasks, the Rust task ran from source).
- Local emulator: `MapLibreStartupInstrumentedTest` 9/9 (init, background/foreground, recreation, two-finger pinch, 4 camera-restoration tests); `RustCoreFunctionsInstrumentedTest` 28/28 at that time. Portrait and landscape rendering were checked visually in that task.
- The final CI record in that document was added in `ec2a8b5d` and is on the remote.

## 5. Step 14B: Rust core integration into the app

Document: [`STEP_14B_RUST_INTEGRATION.md`](STEP_14B_RUST_INTEGRATION.md).

- Commit `ec2a8b5dcc047ca552269e60794263936b1cb126`; Android CI run 51592163480 success (Rust job 2m 1s, Android job 6m 24s, no excluded tasks).
- Architecture: `GeoEngine` → `RustGeoEngine` (UniFFI/JNA, Kotlin fallback only when the native library cannot load) → `GeoRepository` (`Dispatchers.Default`, `StateFlow`, `Result`).
- Local emulator: `:core:rust-core:connectedDebugAndroidTest` 35/35, `:app:connectedDebugAndroidTest` 13/13 (48 in total). Startup log reported `native=true`.
- The 14B document update that was outstanding when 14C was recovered was committed in `ab03a33e2218b3e76cb739b6612b234fe427a252` (CI section and verdict wording; verified in `git show --stat`). The document matches `origin/feature/android-port`.
- Correction made in this reconciliation: the "`< 1e-12` m agreement with Swift/Kotlin" statement was unsupported and was replaced by the measured tolerances.

## 6. Step 14C: GPS recording and live statistics

Document: [`STEP_14C_RECORDING_VERIFICATION.md`](STEP_14C_RECORDING_VERIFICATION.md).

- Commit `ab03a33e2218b3e76cb739b6612b234fe427a252`; Android CI run 51603386398 success (Rust job 2m 9s, Android job 7m 13s, no excluded tasks).
- The CI section (section 11) and the revised blockers (section 12) of the 14C document were **uncommitted** in the working tree before this reconciliation. They were preserved and completed (status table, process-death note), and are listed in section 11 below as requiring a commit.

| Item | Status |
|---|---|
| Room instrumentation tests | 7/7 PASS (local emulator) |
| Controller instrumentation tests (Rust-backed) | 6/6 PASS (local emulator) |
| App instrumentation tests | 23/23 PASS (local emulator, simulated GPS) |
| Unit tests (`RecordingControllerTest` 26, `RecordingPermissionsTest` 5, `RecordingFixPolicyTest` 10) | PASS locally; only `RecordingFixPolicyTest` (in `:core:model`) runs on CI |
| Linux CI | PASS |
| Physical outdoor GPS | **NOT VERIFIED** |
| Long-duration recording | **NOT VERIFIED** |
| OEM battery-manager behavior | **NOT VERIFIED** |
| End-to-end process-death recovery | **NOT VERIFIED** (store load is tested; no process-kill test) |
| CI instrumentation execution | **NOT CONFIGURED** |

## 7. Verified functionality

- The Rust core builds from source on Linux for four ABIs, passes 232 tests, lint, and a 300 s libFuzzer smoke run per target.
- The app starts on the emulator, initializes MapLibre, renders the remote demo map, handles pan, double-tap and pinch zoom, and restores the camera across Activity recreation, rotation and background/foreground.
- The running app calls the Rust core through `GeoEngine` (reference distance at startup; leg distances during recording).
- Recording on the emulator with injected GPS fixes: permission grant and denial, foreground service and notification, live distance and time, pause/resume/stop, Room persistence, screen-off and Activity-stopped capture, Activity recreation.

## 8. Deferred and unverified

| Item | Status | Needed to close |
|---|---|---|
| Swift-to-Rust functional parity | DEFERRED - NOT VERIFIED | A Mac or an available hosted macOS runner; run `ParityDumpTests`, then `parity_golden` and see no `SKIPPED`. `ParityDumpTests.swift` has never been compiled |
| ARM64 and 32-bit runtime (`arm64-v8a`, `armeabi-v7a`, `x86`) | PENDING | An arm64 device or image; the instrumented suite is ready |
| Process-death restoration of the map camera (14A) | NOT VERIFIED | A test that kills the process |
| Process-death recovery of a recording (14C) | NOT VERIFIED | Same |
| Physical device, real GPS, long recordings, OEM battery managers | NOT VERIFIED | Field testing |
| Instrumented tests in CI | NOT CONFIGURED | An emulator job |
| Visual verification of the recording UI | NOT PERFORMED | Screenshots |

## 9. Outstanding release-validation tasks

1. Run the instrumented suites on at least one physical arm64 device, and record the results separately from emulator results.
2. Outdoor recording with a real GPS receiver, including a long (hours) recording with the screen off, on several OEM devices with battery optimization enabled.
3. Process-kill tests for map camera and recording recovery.
4. Add a CI emulator job, or record that instrumentation stays local.
5. Run `:core:location:test` and `lintDebug` in CI (the workflow runs `:core:model:test :core:rust-core:test` only).
6. Swift parity (section 8), and longer fuzzing than 300 s on one commit.
7. R8/ProGuard keep rules for JNA in a minified build, and a Kotlin-side size guard before `parse_gpx` (open items R-6/M-2 in the remediation report).
8. Confirm the license policy for the MPL-2.0 `uniffi*` crates linked into the shipped library.

## 10. Known technical limitations

- **Maps:** the map uses a remote demo style and needs a network. **Offline topographic maps are not implemented and not part of Steps 14A to 14C.**
- **Rust surface used by the app:** distance calculation (`calculateDistance`, `calculateLegDistance`) and, since Step 15A, GPX parsing and track statistics (`parseGpx`, `routeStatistics`). GPX export, elevation, trail matching, routing, `RouteProfile` and `WatchTracker` are in the Rust core and tested there, but are not called by the app.
- **Fallback:** `RustGeoEngine` falls back to Kotlin if the native library fails to load; tests assert `isNativeAvailable` to prove the native path.
- **Recording:** foreground service is `START_NOT_STICKY`; a service killed by the system leaves a PAUSED session. Background location permission is deliberately not requested.
- **Local Windows builds** are cached and exclude the Rust Gradle task; only Linux CI is a clean from-source build. Running `:core:rust-core:buildRustDebug` locally on Windows wipes its outputs.
- **Design docs:** `feature-parity-matrix.md` and `feature-parity-checklist.md` are Step 12 planning documents; their "100% Full Parity" values and ticks are not verification evidence (notes added at their tops).
- **Documentation Finding A-01 Resolved:** `AGENTS.md` was restored from `HEAD` (preserving the original 1,944-line contributor guide and fixing cross-references). Concise IBM Bob agent prompt rules are preserved separately under `.bob/rules-*/`, and `.bob/` is excluded from version control via `.gitignore`.

## 11. Documentation status

| File | State |
|---|---|
| `RUST_CORE_VERIFICATION_REPORT.md` | status update added (this reconciliation); original audit text unchanged |
| `RUST_CORE_REMEDIATION_REPORT.md` | supersession notes, d3e8ea0b/run 51570837723 and fuzz-replay count correction added; history unchanged |
| `STEP_14A_STARTUP_VERIFICATION.md` | status update and root-cause section added; history unchanged |
| `STEP_14B_RUST_INTEGRATION.md` | commit/CI references, numerical-claim correction, limitations added |
| `STEP_14C_RECORDING_VERIFICATION.md` | CI sections (previously uncommitted) preserved; status table and process-death note added |
| `MILESTONE_STATUS.md` | new |
| `REPOSITORY_DOCUMENTATION_AUDIT.md` | repository-wide documentation audit report (40 findings across Groups A-D) |
| `AGENTS_RECONCILIATION.md` | finding A-01 resolution report: original 1,944-line `AGENTS.md` restored, `.bob/` ignored |
| `DEVELOPER_SETUP.md` | complete developer setup and toolchain reference for Linux and Windows |
| `TESTING.md` | comprehensive testing manual (JVM unit tests, Rust tests, instrumented tests, 16 KB) |
| `CI.md` | GitHub Actions workflow specification, triggers, runners, artifacts, and gaps |
| `ARCHITECTURE.md` | as-built Android architecture, module graph, Room DB v2, and sequence flows |
| `feature-inventory.md`, `feature-parity-matrix.md`, `feature-parity-checklist.md` | reconciled feature parity against Swift, Kotlin, and Rust source trees |
| `android-skeleton-architecture.md`, `apple-api-replacements.md`, `architecture-audit.md` | planning documents corrected with as-built Step 14C status notes |
| `data-models.md`, `dependency-map.md`, `porting-risks.md` | schema v2, module graph, and background execution status reconciled |
| `android/core/rust-core/native/README.md`, `native/docs/NUMERICAL_DIFFERENCES.md` | stale BLOCKED statuses for fuzzing and Swift parity updated |

All relative links in `docs/android-port/*.md` resolve. All commit SHAs and run IDs above were checked with `git` and `gh run view`.

## 12. Readiness for Step 15

Step 15A (GPX import, including the remediation pass: `ACTION_VIEW`, the 200-place cap, OSM provenance, Room v4 and the recording-test isolation fix) is implemented in the working tree and **uncommitted**: **PARTIALLY COMPLETE**, emulator-verified only. See [`STEP_15A_GPX_IMPORT_VERIFICATION.md`](STEP_15A_GPX_IMPORT_VERIFICATION.md). Step 15B has **not** been started. The documented Steps 13 to 14C are internally consistent and recorded against real commits and CI runs.
Nothing marked BLOCKED prevents starting Step 15 work that does not depend on the deferred items. Step 15 must not rely on: Swift parity, ARM64 or physical-device behavior,
real-GPS behavior, offline maps, or process-death recovery, because all are unverified. Release readiness is a separate gate; the tasks in section 9 stay open.
