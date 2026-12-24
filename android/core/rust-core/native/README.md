# OpenHikes Rust core

Deterministic, memory-safe Rust port of the OpenHikes geographic algorithms, with UniFFI Kotlin
bindings for the Android app. No network, no clock, no randomness, no `unsafe` of our own.

```
native/
  core/            openhikes-core: the algorithms (pure Rust, `forbid(unsafe_code)`)
  ffi/             openhikes-ffi: UniFFI surface (cdylib libopenhikes_ffi.so)
  uniffi-bindgen/  pinned binding generator (uniffi 0.33)
  fixtures/        real/ (12 GPX from OpenHikes/SimulatedLocations), synthetic/ (8), hostile/ (10); generate.py
  parity/          reference.py (independent Python), golden/, swift/ParityDumpTests.swift
  fuzz/            fuzz bodies + libFuzzer targets + corpus (separate workspace)
  scripts/         build-android.ps1 / build-android.sh
  docs/            NUMERICAL_DIFFERENCES.md, UNSAFE.md
```

## What is ported

| Area | Module (`core/src`) | Swift origin |
|---|---|---|
| Distance, bearing, segment projection | `geo` | `RouteGeometry`, `WatchGeodesy` |
| Web Mercator, batch projection | `mercator` | `Mercator` |
| GPX parse (hardened) / write | `gpx/*` | `OpenHikes/Hikes/GPX/*` |
| Track statistics, pauses, speeds | `stats`, `trail_runs` | `Hike` statistics |
| Elevation gain/loss, spike removal | `elevation` | `ElevationAccumulator` |
| Simplification (RDP, decimation) | `simplify` | `LineThinning`, `decimatedIndices` |
| Route profile, nearest point, splits | `profile`, `follow` | `RouteProfile`, watch tracker |
| Spatial index | `spatial` | `EdgeGrid` |
| Trail graph, offline routing, trail matching | `graph`, `routing`, `matching` | `TrailMatcher*` |

Offline routing is included because the Swift trail matcher already routes through the OSM trail
graph (shortest path between consecutive snapped fixes) and needs no network.

## Commands

All commands run from `android/core/rust-core/native`. `rust-toolchain.toml` pins Rust 1.100.1 and
the four Android targets.

```sh
cargo test --workspace                               # unit, integration, property, FFI smoke
cargo test --workspace --release                     # the same, optimized
PROPTEST_CASES=3000 cargo test -p openhikes-core --test properties --release
cargo clippy --workspace --all-targets -- -D warnings
cargo fmt --all --check
cargo bench -p openhikes-core --bench core -- --quick   # criterion; omit --quick for statistics

# Fuzzing untrusted GPX: stable replay of the corpus + generated hostile input (any OS)
(cd fuzz && cargo test --no-default-features --release)
# Real coverage-guided fuzzing (Linux/macOS, nightly, cargo-fuzz):
(cd fuzz && cargo +nightly fuzz run gpx_parse corpus/gpx_parse -- -dict=gpx.dict -max_len=65536)
(cd fuzz && cargo +nightly fuzz run match_trace)
(cd fuzz && cargo +nightly fuzz run numeric_surface)

# Android: .so for arm64-v8a, armeabi-v7a, x86_64, x86 + Kotlin bindings
./scripts/build-android.sh                           # Linux/macOS, ANDROID_NDK_HOME or $ANDROID_HOME/ndk/26.1.10909125
.\scripts\build-android.ps1                          # Windows
# -> target/android/jniLibs/<abi>/libopenhikes_ffi.so
# -> target/android/kotlin/app/openhikes/core/rust/ffi/openhikes_ffi.kt
```

Reproducibility inputs: `rust-toolchain.toml` (compiler), `Cargo.lock` (every crate, `--locked`),
NDK `26.1.10909125`, API level 26 (the app's `minSdk`), fixed release profile (`lto = "fat"`,
`codegen-units = 1`). Floating point is made target-independent by using the pure-Rust `libm`
crate rather than the platform libm.

## Kotlin usage (design)

The API is batch-first. One FFI call handles a whole route:

```kotlin
val coords = DoubleArray(n * 2)                  // lat, lon, lat, lon, ...
val kept: List<UInt> = simplifyRdp(coords, toleranceMeters = 5.0)
val lengthMeters: Double = pathLength(coords)
val contents = parseGpx(bytes, nowUnixSeconds, localUtcOffsetSeconds, "Photograph")
val index = TrailGraphIndex(nodes, edges)        // build once, reuse for many matches
val match = index.matchRecording(fixes, gapDistances)
```

* Coordinates cross as a flat `List<Double>`; indices come back as `UInt` (UniFFI has no `usize`).
* There is deliberately no `distance(a, b)` for a single pair: call `legDistances` with the whole line.
* Errors are `CoreException` subclasses (`GpxUnreadable`, `GpxTooShort`, `LengthMismatch`, …), never strings to parse.
* The `:core:rust-core` Gradle module (an Android library) builds the `.so` files and bindings per variant
  (`buildRust<Variant>`), packages them under `jniLibs/` and compiles the generated Kotlin. Properties:
  `openhikes.rust.toolchain`, `openhikes.rust.abis`, `openhikes.rust.profile` (env `OPENHIKES_RUST_*`).
* The generated code needs **JNA ≥ 5.17** (`com.sun.jna.internal.Cleaner`; 5.6.0 does not compile). The catalog pins
  5.19.1 and the module depends on the `@aar` so `libjnidispatch.so` is packaged.
* `OpenHikesCoreBridge.kt` calls the generated `app.openhikes.core.rust.ffi` API and falls back to pure Kotlin only on
  `LinkageError` (`OpenHikesCoreBridge.isUsingNative`).
* `parseGpx` takes a `ByteArray`: UniFFI copies it into Rust before the 32 MiB limit is checked, so Kotlin callers
  should reject larger inputs themselves.

## Measured

Test counts on the verification machine (Windows, `stable-x86_64-pc-windows-gnu`), `cargo test --locked --workspace`,
identical in debug and `--release`: 158 lib unit, 15 real-fixture, 13 GPX fuzz-corpus, 3 parity, 24 property
(3 000 cases, and 20 000 for the NaN/inf property), 14 FFI object, 5 FFI smoke = 232; plus 5 fuzz-replay.
Android instrumented: 28/28 on an API 35 x86_64 emulator, at both 4 KB and 16 KB page size
(see `docs/android-port/RUST_CORE_REMEDIATION_REPORT.md`).

Criterion `--quick`, same machine, 100 000-point synthetic track (low / estimate / high, no other load):

| Benchmark | Time |
|---|---|
| Haversine path length | 4.11 / 4.17 / 4.19 ms |
| Route statistics (distance, time, elevation, speeds) | 22.9 / 23.0 / 23.3 ms |
| RDP at 5 m | 78 / 80 / 81 ms |
| Decimate to 1 000 | 2.9 µs |
| Mercator batch projection | 1.8 ms |
| Elevation `summarize` / `despiked` | 0.56 ms / 2.8 ms |
| GPX parse of 100 000 points | 92.5 / 96.6 / 97.6 ms |
| `EdgeGrid` build, 20 000 segments | 1.07 ms |
| 1 000 grid queries | 85 µs |
| `GraphIndex` build, 60×60 lattice | 2.5 ms |
| `candidates` for one fix | 22.9 µs |
| `shortest_path` corner to corner, 60×60 lattice | 1.12 ms |
| `path_options` ×3, same lattice | 41.5 ms |
| `match_trace`, 1 000 fixes on that lattice | 229 / 236 / 238 ms |

`--quick` runs are noisy (the same benchmark moved by up to 60 % between runs). These are developer-machine
numbers, not Android numbers; re-run on a device class you care about.

## Honest limits

* **Swift outputs were never produced (status: DEFERRED, NOT VERIFIED).** There was no Swift toolchain here, and three GitHub
  macOS-runner requests were never acquired (see `docs/android-port/RUST_CORE_REMEDIATION_REPORT.md` §0A.4). Parity was checked against
  the Swift source by reading, the ported Swift fuzz contract, and an independent Python implementation (largest
  difference 2.47e-15 relative). `parity/swift/ParityDumpTests.swift` has never been compiled, and the
  Swift-side branch of `core/tests/parity_golden.rs` has never run against real Swift output.
  See `docs/NUMERICAL_DIFFERENCES.md` §1 for the exact steps that close this.
* **libFuzzer cannot run on Windows.** `libfuzzer-sys` does not build there and there is no WSL, so locally only the
  corpus replay driver (`fuzz/tests/replay.rs`) runs. Coverage-guided fuzzing has run on Linux through the
  `Rust core fuzzing` workflow: run 51556350478, 3 targets × 300 s on commit `aed94adc`, all passed (smoke-level evidence only; see
  `docs/android-port/RUST_CORE_REMEDIATION_REPORT.md` §0A.3).
* Only **x86_64** was executed on an emulator. arm64-v8a, armeabi-v7a and x86 were cross-compiled, linked, packaged
  and ELF/zipalign-checked, but never run; no physical device was used.
* On this Windows host a first-time *debug* host build of `getrandom`'s build dependency needs a full mingw
  `dlltool`, so local Gradle runs pass `-Popenhikes.rust.profile=release`. CI on Linux is not affected.
* Reproducibility was checked once: deleting `target/aarch64-linux-android` and rebuilding gave a byte-identical
  `arm64-v8a/libopenhikes_ffi.so` (same SHA-256) on the same machine and paths. Cross-machine identity is not claimed.
* On Windows the NDK `*-clang.cmd` wrappers break rustc's `-Wl,--version-script=` argument, so the PowerShell script
  calls `clang.exe --target=…` directly. On a machine without the MSVC linker pass `-Toolchain stable-x86_64-pc-windows-gnu`.
