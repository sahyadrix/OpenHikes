# Step 13 — Rust Core: Independent Verification Report

| | |
|---|---|
| Repository | `OpenHikes` (local checkout `c:\IBM_Bob\OpenHikes`, branch `main`, HEAD `771990b6`; the `android/` tree is untracked) |
| Audit date | 2026-12-24 |
| Audit type | Verification only. No production code was modified. The only repository file created is this report. |
| Machine | Windows 11 x64, Intel Core Ultra 5 235U (14 threads), 15.5 GB RAM, JDK 17.0.20, Android SDK + NDK 26.1.10909125, **no device, no AVD** |
| Rust toolchain used | `cargo +stable-x86_64-pc-windows-gnu` (cargo/rustc 1.100.1). The pinned `1.100.1-x86_64-pc-windows-msvc` cannot link here (`link.exe` not found). This is an environment limit, not a code defect. |

> ## Status update after remediation (2026-12-24)
>
> Everything below is the **original audit, kept unchanged as the baseline**. The remediation and its evidence are in [`RUST_CORE_REMEDIATION_REPORT.md`](RUST_CORE_REMEDIATION_REPORT.md). Current status of each blocking issue:
>
> | ID | Original | Now |
> |---|---|---|
> | H-1 packaging / bridge | open | **Resolved** (Android library, JNA aar, `jniLibs`, bridge rewired) |
> | H-2 Android runtime | BLOCKED | **Resolved for x86_64 only**: 28/28 instrumented tests on API 35 emulators with 4 KB and 16 KB pages; arm64/armv7/x86 and physical devices not run |
> | H-3 16 KB alignment | open | **Resolved** (all `PT_LOAD` `0x4000`; `zipalign -P 16` passes; runs on a 16 KB kernel) |
> | H-4 Swift parity | open | **BLOCKED** (no Swift toolchain; `swift.json` absent; dump and comparison code extended but never run against Swift) |
> | H-5 FFI object tests | open | **Resolved** (14 Rust + 28 instrumented tests) |
> | M-1 unbounded `decimate` | open | **Resolved** |
> | M-2 `parse_gpx` buffer copy | open | Open, documented (not fixable in Rust) |
> | M-3, M-4, M-6, M-7 | open | **Resolved** (wrapper + properties, JNA ≥ 5.17 pinned at 5.19.1, 15 benchmarks, `TrackJournal` fix) |
> | M-5 audit / fuzz | BLOCKED | `cargo audit` and `cargo deny` **run, clean**; `cargo fuzz` **BLOCKED** |
> | New | — | `:app:assembleDebug` fails on a pre-existing Room dependency defect in Step 12 code (unrelated to Rust) |
>
> **Verdict at that time: PARTIALLY COMPLETE** (reasons: Swift parity and coverage-guided fuzzing BLOCKED, x86_64-only runtime evidence, app APK not buildable). Rust tests then: 232/232 (original 210).

> ## Status update after the CI, fuzzing and Swift-parity work (2026-12-24, documentation reconciliation)
>
> The table and verdict above are the state after remediation and are kept as history. Later work changed four of those lines. Evidence is in [`RUST_CORE_REMEDIATION_REPORT.md`](RUST_CORE_REMEDIATION_REPORT.md) section 0A, and the cross-milestone summary is in [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md).
>
> | Item in the table above | Now |
> |---|---|
> | "app APK not buildable" ("New") | **Resolved.** `api(libs.androidx.room.runtime)` in `:core:database`; `assembleDebug` is green locally and on Linux CI (run 51546091381). |
> | H-4 Swift parity "BLOCKED" | **DEFERRED, NOT VERIFIED.** Three macOS-runner acquisitions failed (runs 51558910677 twice, 51565618048; no step executed). No genuine `swift.json` exists. Parity is not claimed. |
> | M-5 `cargo fuzz` "BLOCKED" | **Run for one commit.** Run 51556350478, 3 targets × 300 s on `aed94adc`, all passed. Smoke-level evidence, not proof of absence of defects. |
> | "x86_64-only runtime evidence" | **Unchanged: ARM64 runtime PENDING.** |
>
> **Step 13 status (current):** Rust core implementation **COMPLETE**; Rust core verification **CONDITIONALLY ACCEPTED** (conditions: Swift parity DEFERRED - NOT VERIFIED, ARM64 runtime PENDING); Swift parity **DEFERRED - NOT VERIFIED**; ARM64 runtime **PENDING**. Final cleanup commit `d3e8ea0b155834b56730024f35f8191a27ad130a`, Android CI run 51570837723 (success).

## ORIGINAL FINAL VERDICT (superseded by the update above): **PARTIALLY COMPLETE**

The Rust core itself (algorithms, tests, UniFFI surface, four-ABI cross-compile) is real, substantial and passes everything that could be executed here. Step 13 cannot be marked COMPLETE because mandatory Android interoperability is not demonstrated: the native library is not packaged into any Android module, nothing in the app calls the Rust API, the Kotlin bridge still loads a library name that no longer exists, runtime on Android was never exercised, and Swift-to-Rust parity was never measured against Swift output.

---

## 1. Executive summary

* **Confirmed (executed this session):** `cargo fmt --check`, `check`, `clippy -D warnings`, `test`, `test --release`, `build --release` all exit 0. 210/210 workspace tests pass (debug and release), 5/5 fuzz-replay tests pass. Four Android `.so` files rebuild via `build-android.ps1` (exit 0); ELF headers and UniFFI symbols were inspected.
* **Confirmed (executed this session):** the generated Kotlin bindings compile (Kotlin 1.9.25) and a driver calling 11 exported functions and objects through them against the real native library passed 11/11, including both typed-error paths. This ran on a **Windows x86_64 JVM, not on Android**.
* **Confirmed gaps:** no JNA dependency, no `jniLibs` packaging, `:core:rust-core` is a plain `kotlin.jvm` module that no other module depends on, and `OpenHikesCoreBridge.kt` still loads `openhikes_core`. The `:core:rust-core:test` tests (2/2 pass) therefore exercise only the Kotlin fallback.
* **Not verifiable here:** the Swift-vs-Rust comparison (no `swift.json`, no Swift toolchain), Android runtime loading (no device or AVD), coverage-guided fuzzing (libFuzzer does not build on Windows), `cargo audit`/`cargo deny` (not installed).
* **New findings:** 16 KB page alignment of the 64-bit `.so` files (Play requirement for `targetSdk 35`), unbounded allocation in `decimate`/`decimate_keeping` for large caller-supplied counts, no FFI-level tests for the graph, matching, route-profile and watch-tracker objects, the documented JNA version minimum is wrong in practice (5.6.0 fails to compile the bindings), and the Gradle task cannot take a toolchain override.

## 2. Audit scope and method

Every claim below is tagged **[E]** executed this session, **[R]** established by reading source, or **[U]** unverified or assumed. README, `NUMERICAL_DIFFERENCES.md` and prior summaries were treated as claims to check, not evidence.

**Layout deviation.** The request lists `rust/Cargo.toml`, `geo-core`, `gpx`, `elevation`, `map-matching`, `routing`, `android-ffi` as separate modules. The real layout is `android/core/rust-core/native/` with **two library crates plus a binding generator**: `openhikes-core` (all algorithms as modules) and `openhikes-ffi` (UniFFI). The repo's own design docs (`docs/android-port/android-skeleton-architecture.md:16,41-43`, `dependency-map.md:103,149`) name only `core:rust-core`. I found no document defining a six-crate layout, so the mapping below is by function, not by crate name. **[R]**

## 3. Repository structure verification

| Requested | Actual location | Evidence |
|---|---|---|
| Workspace manifest | `android/core/rust-core/native/Cargo.toml` | `members = ["core","ffi","uniffi-bindgen"]` (l.3), `exclude = ["fuzz"]` (l.6), `resolver = "3"`, edition `2024`, `rust-version = "1.86"` (l.9-11) **[R]** |
| geo-core | `core/src/geo.rs`, `mercator.rs`, `spatial.rs` | `geo::distance_meters` l.76, `length_meters` l.91, `project` l.154, `mercator::project_batch` l.81 |
| gpx | `core/src/gpx/{mod,parse,export,split,text,time}.rs` | `gpx::parse` mod.rs:244, `gpx::write` export.rs:73 |
| elevation | `core/src/elevation.rs` | `ElevationAccumulator::record` l.50, `validated` l.147, `despiked` l.185, `summarize` l.211 |
| map-matching | `core/src/matching.rs`, `graph.rs` | `match_trace` matching.rs:157, `TrailGraph::new` graph.rs:131 |
| routing | `core/src/routing.rs` | `Router::shortest_path` l.241, `path_options` (Yen) l.170, `transition` l.323 |
| android-ffi | `ffi/src/{lib,types,error}.rs` | 13 exported functions plus 3 objects (`RouteProfileHandle`, `WatchTrackerHandle`, `TrailGraphIndex`) |
| UniFFI config | `ffi/uniffi.toml`; `uniffi = "0.33"` | package `app.openhikes.core.rust.ffi`, cdylib `openhikes_ffi` |
| Gradle integration | `rust-core/build.gradle.kts` l.18-33 | opt-in `buildRustAndroid` `Exec` task (added in the session before this audit; not hooked to any lifecycle task) |

Workspace checks:

1. Cargo workspace: **PASS [E]** (`cargo check --workspace --all-targets` exit 0).
2. Dependencies: `libm 0.2.16`, `quick-xml 0.43.0`, `thiserror 2.0.24`, `uniffi 0.33.0`, all resolved in `Cargo.lock` (140 packages) and built with `--locked`.
3. Module separation: sound. Core is `#![forbid(unsafe_code)]` through workspace lints (Cargo.toml l.26-29). The FFI crate uses `#![deny(unsafe_code)]` (`ffi/src/lib.rs:16`) and contains no hand-written `unsafe`. **[R]**
4. Edition 2024 / MSRV 1.86 consistent with pinned toolchain 1.100.1. **[E]**
5. Android targets: `rust-toolchain.toml` pins `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`, `i686-linux-android`. **[E]** all four built (§9).
6. `panic = "unwind"` and `overflow-checks = true` in release (Cargo.toml l.45-47). **[R]**
7. Gradle wiring: see §9. The Rust build is not integrated into the app build.

## 4. Component completion matrix

Status values as defined in the request. "Android" is Android-application integration for that component.

| # | Component | Status | Source evidence | Test evidence | Android integration | Missing / blocking |
|---|---|---|---|---|---|---|
| 1 | Workspace, toolchain, manifests | PASS | `native/Cargo.toml`, `rust-toolchain.toml` | `cargo check/clippy/fmt/build` exit 0 | n/a | pinned MSVC host unusable on this machine (env) |
| 2 | Geographic distance, projection, bearing, Mercator | PASS | `geo.rs:76,91,154`; `mercator.rs:38-81` | 151 lib tests incl. geo/mercator; parity vs independent Python ≤2.47e-15 relative | PASS on host JVM [E] (`pathLength`, `legDistances`, `projectMercator`); not on Android | no single-pair FFI by design |
| 3 | Coordinate validation | PARTIAL | `LatLon::new` does not validate (`geo.rs:27-31`, mirrors Swift); `mercator::is_representable` l.73; GPX `point()` refuses unprojectable (`gpx/mod.rs:267-273`); graph/matching reject non-finite (`graph.rs:132-135`, `matching.rs:159-163`) | `non_finite_*` tests; property `no_panic_on_any_f64` | none exposed to Kotlin | no public lat/lon range validator for callers; range checking exists only inside GPX import |
| 4 | GPX parsing (hardened) | PASS | `gpx/parse.rs` (MAX_DEPTH 256 l.20, depth check l.255), `gpx/mod.rs` (`Limits` l.47-51: 32 MiB, 500 000 points, 50 tracks) | 15 fixtures (12 real), 13 fuzz-corpus tests, 5 replay tests [E]; Kotlin `parseGpx` on a real fixture: 330 points, 9 347.76 m [E] | PASS host JVM; not on Android | UTF-16 and DOCTYPE entities deliberately refused |
| 5 | GPX serialization | PASS | `gpx/export.rs:73`; `ffi/lib.rs:147` | smoke test `a_real_fixture_round_trips_through_parse_statistics_and_write`; Kotlin `writeGpx` emitted `<gpx>`/`<trkpt>` [E] | PASS host JVM | no byte-level comparison with Swift output; ms-truncated timestamps (documented) |
| 6 | Track statistics | PASS | `stats.rs:335,342` | unit tests (moving time, sustained speed, stationary) | PASS host JVM (`routeStatistics`) | none |
| 7 | Elevation gain/loss, spikes | PASS | `elevation.rs:50-113,147,155,185,211`, compared line by line with Swift `ElevationAccumulator.swift:54-105`: logic identical | 6 `swift_oracle_*` tests; `validated_range` | PASS host JVM (`summarize`/stats gain 495.1 m) | none |
| 8 | Track simplification (RDP, decimate) | PASS | `simplify.rs:20,57,77`, matches Swift `LineThinning.swift:24-51` | unit tests; Kotlin `simplifyRdp` returned `[0, 2]` [E] | PASS host JVM | see finding M-1 (FFI `decimate` allocation) |
| 9 | Spatial indexing | PASS | `spatial.rs:55,82` (`EdgeGrid`) | 6 unit tests; bench build 1.25 ms / 1 000 queries 80.9 µs | internal only (no standalone export) | none |
| 10 | Trail matching | PARTIAL | `matching.rs:157`, `graph.rs`, `ffi/lib.rs:297` | 12 synthetic-lattice tests; no real graph; **no FFI-level test**; no Swift output | not exercised in Kotlin or on Android | no real-data matching fixture; Swift parity unmeasured |
| 11 | Offline routing | PARTIAL | `routing.rs:170,241,323` (Dijkstra, Yen, caches) | 6 unit tests | only reachable through `match_recording` | no standalone export; no benchmark; no FFI test |
| 12 | Route profile / watch follow | PARTIAL | `profile.rs`, `follow.rs`; `ffi/lib.rs:156,223` | unit tests in both files; Kotlin exercised only `RouteProfileHandle.totalDistanceMeters` | partially (1 method) | `WatchTrackerHandle`, `match_fixes`, `climb_between` never called across FFI |
| 13 | UniFFI surface and Kotlin binding generation | PASS | `ffi/src/*.rs`; generated `target/android/kotlin/.../openhikes_ffi.kt` (5 500+ lines) | generation exit 0; bindings **compiled** with Kotlin 1.9.25 [E] | host-JVM PASS | bindings unformatted (ktlint absent) |
| 14 | Android `.so` compile (4 ABIs) | PASS | `scripts/build-android.ps1` | rebuilt exit 0; ELF: AArch64, ARM, AMD64, i386; `uniffi_openhikes_ffi_fn_func_*` exported in all four [E] | n/a | 16 KB alignment, finding H-3 |
| 15 | Native library packaging into the APK | FAIL | no `jniLibs` source set, no JNA in `libs.versions.toml`, `:core:rust-core` is `kotlin.jvm` (`build.gradle.kts:1-3`) | grep over all `*.kts/*.toml/*.kt` [E] | none | needs an Android library module or `jniLibs` + `net.java.dev.jna:jna@aar` |
| 16 | Gradle to Rust build | PARTIAL | `rust-core/build.gradle.kts:18-33` | task runs and reaches cargo; fails here on missing `link.exe` [E] | not in `build`/`assemble` graph | no toolchain parameter; wrapper unusable (below) |
| 17 | Kotlin to Rust call (host JVM) | PASS | driver in Appendix A | 11/11 checks [E] | host only | see 18 |
| 18 | Kotlin to Rust call on Android (runtime) | BLOCKED | n/a | `adb devices` empty, `emulator -list-avds` empty | not tested | needs device/AVD |
| 19 | Rust error propagation to Kotlin | PASS | `ffi/src/error.rs` (`CoreError`, 9 variants) | `GpxUnreadable`, `LengthMismatch` raised and caught in Kotlin [E] | host JVM | other 7 variants not exercised from Kotlin |
| 20 | Rust unit/integration/property tests | PASS | `core/tests/*`, `ffi/tests/smoke.rs` | 210/210 debug, 210/210 release, 5/5 replay [E] | n/a | no measured coverage |
| 21 | Benchmarks | PARTIAL | `core/benches/core.rs` | executed (§12) [E] | n/a | no elevation or routing bench; no Kotlin/Swift comparison; no device numbers |
| 22 | Memory safety and hostile input | PARTIAL | §11 | fuzz corpus replay [E] | n/a | libFuzzer BLOCKED; finding M-1 |
| 23 | Dependency vulnerability/licence scan | BLOCKED | `Cargo.lock` | `cargo-audit`, `cargo-deny` not installed; no `deny.toml` | n/a | licences listed in §11 from `cargo metadata` [E] |
| 24 | Swift to Rust functional parity | PARTIAL | §5 | independent Python on simple figures only | n/a | `parity/golden/swift.json` absent; `ParityDumpTests.swift` never compiled |
| 25 | Kotlin bridge rewired to Rust | FAIL | `OpenHikesCoreBridge.kt:16` `System.loadLibrary("openhikes_core")`; bodies call pure-Kotlin `Geodesy`/`Mercator` | `:core:rust-core:test` 2/2 pass but only test the fallback [E] | not connected | rewire to `app.openhikes.core.rust.ffi` |

**Tally (25 rows):** PASS 13, PARTIAL 8, FAIL 2, BLOCKED 2, NOT APPLICABLE 0.

## 5. Swift-to-Rust parity findings

Swift origins located: `OpenHikesShared/.../Watch/WatchGeodesy.swift`, `ElevationAccumulator.swift`, `WatchRouteTracker.swift`, `Trails/Mercator.swift`; `OpenHikes/General/LineThinning.swift`; `OpenHikes/Hikes/GPX/GPXImport*.swift`, `GPXExport.swift`; `OpenHikes/Recording/TrailMatcher*.swift`; `OpenHikesData/.../RouteProfile*.swift`.

**Compared by reading (confirmed equivalent) [R]:**

* **Haversine** (`WatchGeodesy.swift:22-40` vs `geo.rs:76-86`): same operation order (`x * pi / 180`), same `clamped(0...1)`, same `2 * R * atan2`. The `R` constant is identical, 6 371 008.8.
* **Longitude normalisation / local offset / segment projection** (`WatchGeodesy.swift:44-122` vs `geo.rs:97-170`): same structure.
* **RDP** (`LineThinning.swift:24-51` vs `simplify.rs:20-51`): identical iterative stack algorithm, segment distance, strict `>` tolerance. Difference: Swift takes a distance closure, Rust is fixed to segment projection. Rust rejects NaN/inf/negative tolerance.
* **Elevation accumulator** (`ElevationAccumulator.swift:54-105` vs `elevation.rs:50-113`): branch-for-branch identical, 3 m deadband.

**Numerical difference by design:** Rust uses the pure-Rust `libm` crate, not Apple's libm. Measured against an independent Python implementation: track length ≤ 2.47e-15 relative, single leg < 1e-9 m (`NUMERICAL_DIFFERENCES.md` §2). The Python reference covers count, length, height range and clock only. It does not cover elevation gain, matching or routing. **Swift output was never produced:** `parity/golden/swift.json` does not exist and `parity/swift/ParityDumpTests.swift` has never been compiled. **[E]** (`ls parity/` shows only `python-reference.json`.)

**Not ported or different** (from `NUMERICAL_DIFFERENCES.md` §3, spot-checked against sources):

* `climb(walking:)`; GPX `<link>` handling; `maximumPlaces`, Wikimedia credits, file naming; text bounds count scalars not graphemes; UTF-16 and DOCTYPE refused.
* `TrailMatcherLegs` store-resolving helpers.
* Not in Rust at all: `OverpassTrailGraphProvider`/`OverpassTrailGraphDecoding` (network and JSON), `TrailGraphSquare*`, `TrailGraphCorridor`/`TrailGraphHighway` (storage), `GPXImport+OffMain`.

**External dependencies in the Swift paths:** `Foundation`/`XMLParser`, `ISO8601DateFormatter`, `CLLocationCoordinate2D`, `URLSession` (Overpass download, outside the Rust scope). Rust substitutes `quick-xml` and its own ISO-8601 parser.

**Design docs that promise more Rust than exists:** `feature-parity-matrix.md` lines 12-20, `feature-inventory.md` and `porting-risks.md:49-52` list a Rust MVT rasterizer, DEM hillshading, Marching Squares contours, a track journal, auto-pause and route assembly. None exist in the Rust workspace, and `feature-parity-checklist.md:12` ticks "Douglas-Peucker (Rust + Kotlin)" although no app module calls the Rust one. These were outside this audit's function list but contradict the docs' "100% Full Parity" statements. **[R]**

**Parity verdict: PARTIAL.** Four algorithms confirmed equivalent by reading. Matching, routing, GPX assembly and profile logic are plausible and heavily unit-tested, including tests that port Swift oracles (6 in `elevation.rs`, 1 in `simplify.rs`). Their equality with Swift output is **unverified**.

## 6. Cargo build results

All commands were run from `c:\IBM_Bob\OpenHikes\android\core\rust-core\native` with `cargo +stable-x86_64-pc-windows-gnu`. The full log is `target\audit_p4.log`.

| Command | Exit | Time | Result |
|---|---|---|---|
| `cargo fmt --all -- --check` | 0 | 4 s | clean |
| `cargo check --workspace --all-targets` | 0 | 23 s | no warnings |
| `cargo clippy --workspace --all-targets -- -D warnings` | 0 | 1 s | clean (incrementally cached; an earlier fresh run in this session was also clean) |
| `cargo test --workspace` | 0 | 16 s | 210 passed, 0 failed, 0 ignored |
| `cargo test --workspace --release` | 0 | 20 s | 210 passed, 0 failed, 0 ignored |
| `cargo build --workspace --release` | 0 | 227 s | OK (LTO fat) |
| `(fuzz/) cargo test --locked --no-default-features --release` | 0 | 5 s | 5 passed |
| `cargo test --workspace --locked` (first run, MSVC toolchain) | 1 | n/a | `link.exe not found`, environment; rerun on GNU as above |

Unsupported: `cargo +nightly fuzz run …` is **BLOCKED** (`libfuzzer-sys` does not build on Windows, per `fuzz/Cargo.toml`; not attempted).

## 7. Test execution results

| Suite | Discovered | Executed | Passed | Failed | Ignored |
|---|---|---|---|---|---|
| `openhikes-core` lib unit tests | 151 | 151 | 151 | 0 | 0 |
| `fixtures_gpx` (12 real + synthetic) | 15 | 15 | 15 | 0 | 0 |
| `gpx_fuzz_corpus` | 13 | 13 | 13 | 0 | 0 |
| `parity_golden` | 2 | 2 | 2 | 0 | 0 |
| `properties` (proptest) | 24 | 24 | 24 | 0 | 0 |
| `ffi/tests/smoke.rs` | 5 | 5 | 5 | 0 | 0 |
| **Workspace total** (debug = release) | **210** | **210** | **210** | **0** | **0** |
| `fuzz/tests/replay.rs` (separate workspace) | 5 | 5 | 5 | 0 | 0 |
| Kotlin: `:core:rust-core:test` (fallback only) | 2 | 2 | 2 | 0 | 0 |
| Kotlin: `:core:model:test` | 10 | 10 | 9 | **1** | 0 |
| Kotlin interop driver (Appendix A) | 11 checks | 11 | 11 | 0 | n/a |

* `:core:model:test` failure: `TrackJournalTest.testAppendAndReadAllCoordinates` (expected 2 coordinates, read 0), `core/model/src/test/.../TrackJournalTest.kt:39`. Not Rust and outside Step 13, but it keeps `./gradlew test` red.
* **`parity_golden` caveat:** one of its two tests passes because `swift.json` is absent (the file skips Swift comparison with a message); the other compares to Python only.
* **Coverage:** not measured; no coverage tool was run, so no percentage is claimed.

**Scenario coverage (by test-name and source inspection, not coverage tooling):**

| Scenario | Covered? |
|---|---|
| Distance/geodesy, Mercator | yes (unit + property + Python reference) |
| GPX parse, round-trip, invalid, hostile (billion laughs, external entity, 5 000-deep nesting, truncated, UTF-16, NaN, NUL) | yes (10 hostile + 8 synthetic fixtures) |
| Empty / single-point tracks | yes (`GpxTooShort`, `empty`/`single` tests) |
| Antimeridian | yes (fixture + 5 tests) |
| Duplicate coordinates | yes (2 tests) |
| Extreme latitudes / poles | **thin**: 1 test matched; Mercator clamp covered |
| Elevation anomalies | yes (spikes, placeholders, -9999, NaN) |
| Simplification | yes |
| Map matching | synthetic lattice only |
| Offline routing | synthetic lattice only |
| FFI interoperability | 5 Rust-side smoke tests; the graph, matching, route-profile and watch-tracker FFI objects have **no Rust FFI test**; Kotlin exercised one method of one of them |
| Large-input / exhaustion at FFI | none |

## 8. UniFFI integration results

* `uniffi 0.33.0`, `uniffi_bindgen 0.33.0` pinned in `Cargo.lock`; `uniffi-bindgen` workspace binary generates bindings from the built library. **[E]** (script exit 0)
* Exports confirmed in the generated file: functions `coreVersion` (l.5336), `decimate` (5350), `legDistances` (5399), `parseGpx` (5416), `pathLength` (5434), `projectMercator` (5449), `routeStatistics` (5463), `simplifyRdp` (5494) and others; objects `RouteProfileHandle` (1574), `TrailGraphIndex` (1962), `WatchTrackerHandle` (2298); `sealed class CoreException` (4180). **[E]**
* Data crossing: flat `List<Double>` coordinate lists, `ByteArray`, records with nullable fields, `List<UInt>`. This is batch-oriented with no per-point call. **[E]** `TrackPoint`/`GpxContents` round-trip verified with a real file.
* **Finding:** the generated code requires a recent JNA. It references `com.sun.jna.internal.Cleaner` (`openhikes_ffi.kt:1198,1205`). Compiling against JNA **5.6.0 fails** (`unresolved reference: Cleaner`); **5.17.0** (SHA-1 `33d12735…` matches Maven Central) compiles and runs. `README.md` only says "`jna:5.x@aar`", which is misleading. **[E]**
* The generated bindings were **not auto-formatted**: `ktlint` is absent (script warning). Cosmetic.

## 9. Android compilation results

* `build-android.ps1 -Toolchain stable-x86_64-pc-windows-gnu` **exit 0 [E]**, `--locked --release -p openhikes-ffi` per target. Most steps were incremental/cached, so this is a rebuild, not a clean-room one.
* Artifacts and ELF facts **[E]** (`llvm-readelf` from NDK 26.1.10909125):

| ABI | Size (bytes) | ELF | NEEDED | SHA-256 (first 16) |
|---|---|---|---|---|
| arm64-v8a | 874 016 | ELF64 AArch64 | `libdl.so`, `libc.so` | `D0DF4C16FC1EE93F` |
| armeabi-v7a | 622 252 | ELF32 ARM | `libdl.so`, `libc.so` | `7606D5F8748478F9` |
| x86_64 | 983 816 | ELF64 x86-64 | `libdl.so`, `libc.so` | `8831F652618A0BB6` |
| x86 | 1 047 756 | ELF32 i386 | `libdl.so`, `libc.so` | `D6388E2050128335` |

  Hashes are identical to the pre-existing artifacts. All four export the UniFFI contract-version and function symbols.
* **16 KB page size (finding H-3):** the `PT_LOAD` segments of the 64-bit libraries are aligned to `0x1000` (4 KiB). `app/build.gradle.kts` sets `targetSdk = 35`, and Google Play requires 16 KB-aligned native libraries for apps targeting Android 15+ on new submissions. NDK r26 defaults to 4 KiB alignment, so the build would need `-Wl,-z,max-page-size=16384` (or NDK r27+). **[E]** for alignment, **[U]** for the Play enforcement date and impact.
* **Gradle:**
  * `android/gradlew` and the wrapper jar do **not exist** (only `gradle-wrapper.properties`, which asks for 8.11.1). I used the cached Gradle **8.10.2** instead, a deviation.
  * `gradle --offline :core:rust-core:test` failed (AGP 8.7.3 not cached). The online run then compiled and passed `:core:rust-core:test` (2/2) and ran `:core:model:test` (9/10, one unrelated failure, §7). **[E]**
  * `gradle :core:rust-core:buildRustAndroid` ran the PowerShell script and cargo, then failed with `linker link.exe not found` (the script uses the pinned MSVC toolchain with no `-Toolchain` option). **Classification: wiring works, execution BLOCKED by environment.** **[E]** The task also has no way to pass a toolchain. **[R]**
  * The task is not hooked to `build`, `assemble` or `preBuild`, and nothing consumes its output.

## 10. Runtime interoperability results

**Host-JVM runtime (compile-time plus real native calls): PASS [E].** Setup: the generated `openhikes_ffi.kt` plus a 40-line driver (Appendix A) compiled with Kotlin 1.9.25; JNA 5.17.0; the host `openhikes_ffi.dll` (`target\release`, GNU toolchain, x86_64 Windows) loaded through `-Djna.library.path`. Output:

```
PASS coreVersion :: 0.1.0
PASS pathLength 1deg lon at equator :: 111195.0802335329
PASS legDistances size=2 :: [111.19508023327376, 75.8334430012328]
PASS simplifyRdp keeps ends, drops near-collinear :: [0, 2]
PASS projectMercator origin = (0.5,0.5) :: [0.5, 0.5]
PASS parseGpx real fixture :: points=330 distance=9347.755646137895
PASS routeStatistics pointCount matches :: pointCount=330 gain=495.1
PASS RouteProfileHandle object round trip :: 9347.755646137895
PASS writeGpx returns GPX text :: len=7192
PASS empty GPX -> CoreException.GpxUnreadable
PASS odd flat list -> CoreException.LengthMismatch :: field=coordinates
ALL KOTLIN->RUST CHECKS PASSED
```

(Process note: my first run failed on `pathLength` because I typed the expected constant wrongly, 111 194.9266 instead of R·π/180 = 111 195.0802 m. The Rust result was correct and I fixed the driver, not the library.)

This proves the UniFFI contract/checksum handshake, marshalling of lists, bytes, records, objects and nullable values, and typed exceptions. It does **not** prove: loading of the Android `.so` files by Bionic, JNA on Android, `System.loadLibrary` resolution, packaging in an APK/AAB, or ABI selection on a device. **Android runtime: BLOCKED** (no device, no AVD; `adb devices` empty, `emulator -list-avds` empty).

## 11. Security findings

### Confirmed good
* No hand-written `unsafe` in either crate (`forbid` in core, `deny` in ffi). The only `unsafe` is UniFFI macro expansion. **[R]**
* A scan of production code (everything before each file's `#[cfg(test)]`) across 6 242 production lines found **no** `unwrap()`, `expect()`, `panic!`, `todo!`, `unimplemented!` or `unreachable!`. Poisoned mutexes are recovered via `PoisonError::into_inner` (`ffi/lib.rs:239,244,252`). **[E]**
* No `TODO`/`FIXME`/placeholder implementations or hard-coded returns found in production code. "placeholder" occurrences in `gpx/mod.rs:276-297` are the domain concept of placeholder GPS points being filtered. **[E]**
* Hostile GPX: size cap 32 MiB (`gpx/mod.rs:245`), 500 000 points, 50 tracks (`:368`), depth 256 (`parse.rs:255`), DOCTYPE entity declarations refused, NUL/huge-attribute/attribute-flood/non-finite fixtures all return typed errors. Corpus replay 5/5 and 13 corpus tests pass. **[E]**
* Floating-point edge cases: NaN/inf handled explicitly in matching, graph, simplify and export, and a 20 000-case NaN/inf property test passed. **[E]**
* Overflow checks are on in release (`Cargo.toml:47`). **[R]**
* Typed errors cross FFI with crate-chosen static text only (`ffi/src/error.rs`). **[R]**

### Findings

| ID | Severity | Finding | Evidence |
|---|---|---|---|
| M-1 | Medium | **Unbounded allocation from a caller-supplied count.** `decimate(count: u32, max_points: i64)` returns `(0..count).collect()` when `count <= max_points`, so a count near `u32::MAX` asks for about 32 GB. `decimate_keeping` additionally builds an `others` vector of `count` entries. A failed allocation aborts the process; it does not unwind. Not reachable from file input, only from a buggy or hostile Kotlin caller. | `simplify.rs:57-61,82`; `ffi/lib.rs:83-94` **[R]**, not executed (it would terminate the host) |
| M-2 | Medium | `parse_gpx(bytes: Vec<u8>)` copies the whole caller buffer into Rust memory before the 32 MiB limit is checked. | `ffi/lib.rs:133-143`, `gpx/mod.rs:245` **[R]** |
| L-1 | Low | `rdp_indices` is O(n²) worst case (62-86 ms at 100 k points, typical data). A worst-case adversarial line was not measured. | `simplify.rs:31-49` **[R]** |
| L-2 | Low | `uniffi` default features pull build/CLI crates (`cargo_metadata`, `toml`, `tempfile`, `rustix`) into the normal dependency graph of `openhikes-ffi`. Whether they are linked into the `.so` was not measured. | `cargo tree -p openhikes-ffi --target aarch64-linux-android -e normal` **[E]** |

**Not verified:** `cargo audit`/`cargo deny` (**BLOCKED**, not installed, no `deny.toml`); coverage-guided fuzzing (**BLOCKED**); thread-safety beyond reading (`WatchTrackerHandle` guards state with a `Mutex`; the other two objects are immutable after construction **[R]**).

**Licences (from `cargo metadata`, 140 packages) [E]:** 71 `MIT OR Apache-2.0`, 20 `MIT`, 10 `Apache-2.0 OR MIT`, 9 `MIT/Apache-2.0`, **9 `MPL-2.0`** (all `uniffi*` 0.33.0), 4 `Apache-2.0`, plus Unlicense/BSD/Unicode combinations. `r-efi` is `MIT OR Apache-2.0 OR LGPL-2.1-or-later` (permissive option exists). MPL-2.0 is file-level copyleft and applies to the UniFFI runtime linked into the shipped `.so`; confirm this with whoever owns licence policy. No vulnerability claim is made.

## 12. Performance findings

Command (workspace dir above): `cargo +stable-x86_64-pc-windows-gnu bench -p openhikes-core --bench core --locked -- --quick`, exit 0. Environment as in the header. Criterion `--quick`, so wide intervals. Datasets are synthetic: 100 000 points for geometry/GPX, 20 000 segments, a 60×60 lattice, and 1 000 fixes for matching.

| Benchmark | Time (low–high) |
|---|---|
| `geometry/haversine_path_length_100k` | 4.27 ms (4.24–4.37) |
| `geometry/route_statistics_100k` | 22.2 ms (22.0–23.0) |
| `geometry/rdp_100k_tolerance_5m` | 86.0 ms (85.4–88.4) |
| `geometry/decimate_100k_to_1000` | 3.02 µs |
| `geometry/mercator_project_batch_100k` | 1.85 ms |
| `gpx/parse_100k_points` | 94.6 ms (91.4–95.4) |
| `spatial/edge_grid_build_20k` | 1.25 ms |
| `spatial/edge_grid_query_1000` | 80.9 µs |
| `spatial/graph_index_build_lattice_60` | 2.59 ms |
| `spatial/graph_candidates` | 28.0 µs |
| `matching/match_trace_1000_fixes_lattice_60` | 187 ms (181–188) |

* These are laptop numbers. The README's earlier numbers (e.g. RDP 62 ms) differ by up to 40 % between runs, because `--quick` on a shared machine is noisy (Criterion's own change report had p > 0.05).
* **Missing benchmarks:** elevation calculations, offline routing, route-profile/watch tracker, and the FFI boundary itself. **No Kotlin or Swift comparison exists**, so no claim that Rust is faster is made.
* **FFI batching: confirmed [R].** Every export takes a whole route or stream (`ffi/lib.rs:1-13`, docs and `types.rs`); there is no per-point function. `TrailGraphIndex`/`RouteProfileHandle` are built once and reused.
* No Android device timings exist.

## 13. Missing functionality

1. Android packaging: no `jniLibs`, no JNA dependency, no Android library module around the Rust output.
2. `OpenHikesCoreBridge.kt` is not rewired, and no module (`core:location`, `feature:map`) depends on `:core:rust-core` although `dependency-map.md:149` says they do.
3. No on-device or emulator run of the native libraries.
4. No Swift output comparison (`swift.json`).
5. No FFI tests for `TrailGraphIndex`, `RouteProfileHandle.match_fixes`/`climb_between`, `WatchTrackerHandle`.
6. No real-graph (OSM-derived) matching or routing fixtures; no routing export.
7. No benchmarks for elevation or routing.
8. No dependency-audit tooling configured (`deny.toml`, `cargo audit`).
9. Promised in design docs but absent from the Rust core: MVT rasterizer, DEM hillshading/contours, track journal, auto-pause, route assembly.
10. No public coordinate-range validator.

## 14. Blocking issues

| ID | Severity | Issue |
|---|---|---|
| H-1 | High | Native library is not packaged and the app/bridge do not use the Rust API, so Android interoperability does not exist yet (rows 15, 25). |
| H-2 | High | No Android runtime verification (no device/AVD), so loading, ABI selection and JNA on Bionic are untested. |
| H-3 | High | 64-bit `.so` files are 4 KiB-aligned while `targetSdk = 35`; the build needs 16 KB alignment for Play compliance. |
| H-4 | High | Swift parity not measured against real Swift output; matching, routing and profile logic rest on reading and synthetic tests. |
| H-5 | High | FFI paths for matching, routing, profile and watch tracker have no automated test. |
| M-1…M-2 | Medium | See §11. |
| M-3 | Medium | `buildRustAndroid` cannot take a toolchain override and fails without MSVC; no Gradle wrapper script/jar exists to run it reproducibly. |
| M-4 | Medium | JNA minimum version undocumented/wrong (needs ≥ a release with `com.sun.jna.internal.Cleaner`; 5.17.0 works). |
| M-5 | Medium | `cargo audit`/`deny` not run (BLOCKED); libFuzzer not run (BLOCKED). |
| M-6 | Medium | Benchmarks incomplete; no comparative or device measurements. |
| M-7 | Medium | `:core:model:test` has one failing test (`TrackJournalTest`), unrelated to Rust but blocks a green `./gradlew test`. |
| L-1, L-2 | Low | See §11. |

**Counts:** Critical 0, High 5, Medium 7, Low 2.

## 15. Prioritized remediation checklist

1. [ ] (H-1) Make an Android library module (or add `jniLibs` + `jna@aar`) that packages `target/android/jniLibs/<abi>/libopenhikes_ffi.so` and the generated `.kt`; make `core:location`/`feature:map` depend on it.
2. [ ] (H-1, M-3) Hook `buildRustAndroid` into `preBuild` (or a documented CI step), add a toolchain/NDK parameter, commit the Gradle wrapper (`gradlew`, `gradle-wrapper.jar`).
3. [ ] (H-1) Rewire `OpenHikesCoreBridge.kt` to `app.openhikes.core.rust.ffi` (`System.loadLibrary("openhikes_ffi")` via JNA), keep the Kotlin fallback only if wanted, and add a test that proves the native path is the one in use.
4. [ ] (H-2) Run an instrumented test on an arm64 device/AVD (and x86_64 AVD) that loads the library and calls `coreVersion`, `parseGpx`, `matchRecording`.
5. [ ] (H-3) Link with `-Wl,-z,max-page-size=16384` (or NDK r27+) and re-check `PT_LOAD` alignment.
6. [ ] (H-4) On a Mac, run `ParityDumpTests`, add `swift.json`, and re-run `parity_golden`; extend the Python/Swift reference to elevation gain, matching and routing.
7. [ ] (H-5) Add Rust FFI tests for `TrailGraphIndex.match_recording`/`nearest_edges`, `RouteProfileHandle.match_fixes`/`climb_between`, `WatchTrackerHandle.advance_batch`; add a real OSM-derived graph fixture.
8. [ ] (M-1) Cap `count`/`max_points` in `decimate*` or return `InputError` above a documented limit.
9. [ ] (M-2) Check `bytes.len()` against the limit as early as the FFI allows, and document the cap for Kotlin callers.
10. [ ] (M-5) Install and run `cargo audit` and `cargo deny` (add `deny.toml`); run `cargo fuzz` on Linux/macOS.
11. [ ] (M-6) Add benchmarks for elevation and routing; measure on a device class you care about before any speed claim.
12. [ ] (M-4) Document and pin the minimum JNA version (≥5.17.0 verified).
13. [ ] (M-7) Fix `TrackJournalTest.testAppendAndReadAllCoordinates`.
14. [ ] Decide whether the design-doc promises in §13 item 9 belong to later steps and correct the "100% Full Parity" wording accordingly.

## 16. Final completion verdict

| # | Question | Answer |
|---|---|---|
| 1 | Rust workspace correctly configured? | **Yes [E]**; the layout differs from the six-module naming of the request (§2) |
| 2 | All required modules implemented? | **Yes for the algorithm modules [E]**; the design docs' MVT/DEM/journal/auto-pause modules do not exist |
| 3 | Geographic algorithms functional? | **Yes [E]** |
| 4 | GPX import/export fully functional? | **Yes [E]** (hardened parser, writer, round trip, Kotlin call); Swift output comparison missing |
| 5 | Elevation calculations implemented? | **Yes [E][R]** |
| 6 | Track simplification implemented? | **Yes [E]** (see M-1 for the FFI count issue) |
| 7 | Trail matching functional? | **Partially**: unit-tested on synthetic graphs, not exercised through FFI, no real-graph test |
| 8 | Spatial indexing implemented? | **Yes [E]** |
| 9 | Offline routing implemented? | **Yes in core [E]**; only reachable via matching, with no standalone export or benchmark |
| 10 | Does UniFFI work? | **Yes [E]** (generated bindings compiled and called) |
| 11 | Does Kotlin successfully call Rust? | **Yes on a host JVM [E]; Android runtime BLOCKED** |
| 12 | Do Android native libraries compile? | **Yes [E]**, all four ABIs (see H-3 for alignment) |
| 13 | Rust unit tests pass? | **Yes [E]**: 151/151 |
| 14 | Rust integration tests pass? | **Yes [E]**: 59/59 (15 + 13 + 2 + 24 + 5), plus 5/5 replay |
| 15 | Swift-to-Rust parity verified? | **No**: PARTIAL, by reading plus Python only |
| 16 | Benchmarks available and executed? | **Partly**: 11 executed [E]; elevation and routing missing |
| 17 | Critical safety issues resolved? | **No Critical issues found**; Medium M-1/M-2 open; fuzz/audit tools BLOCKED |
| 18 | Placeholder implementations? | **None found in production code [E]** |
| 19 | Rust core ready for Android integration? | **The Rust side is ready to integrate**; the integration itself is absent |
| 20 | Can Step 13 be marked complete? | **No** |

**FINAL VERDICT: PARTIALLY COMPLETE**

---

## Appendix A: host-JVM interop driver (temporary, not committed)

Written to `%TEMP%\kt_interop\Driver.kt`, outside the repository. The compiler was `K2JVMCompiler` from the cached `kotlin-compiler-embeddable-1.9.25`, with `kotlin-stdlib-1.9.25` and `jna-5.17.0.jar`. The program was run as `java -Djna.library.path=…\native\target\release -cp out;jna;stdlib DriverKt <fixture.gpx>`. It uses `ThumseeLoopFast.gpx` from `native/fixtures/real/`. It calls `coreVersion`, `pathLength`, `legDistances`, `simplifyRdp`, `projectMercator`, `parseGpx`, `routeStatistics`, `RouteProfileHandle`, `writeGpx`, and the two error paths described in §10.

## Appendix B: audit side effects

* Created: this report. Temporary files under `%TEMP%` (`kt_interop`, logs) and `native/target/audit_p4.log`.
* Gradle runs created `android/.gradle`, `android/.kotlin` and `build/` directories; they were **deleted** afterwards (`git status` shows the same set as before the audit).
* `native/target/**` build outputs were regenerated (git-ignored).
* The `buildRustAndroid` task audited here was added in the session immediately before this audit, so it is not independent work; it is reported on as found.
* `OpenHikes/AGENTS.md` remains modified (4.8 KB replacement identical to `c:\IBM_Bob\AGENTS.md`); not touched by this audit.
