# Step 15B.1 — GPX export domain: verification

Branch `feature/android-port`. Scope: the export **domain** only (Rust provenance, Kotlin domain, Rust
adapter). Not in scope and **not implemented**: UI, `CreateDocument`, `FileProvider`, Sharesheet, the Room
source. Plan: [`STEP_15B_GPX_EXPORT_PLAN.md`](STEP_15B_GPX_EXPORT_PLAN.md).

## 1. What changed

### Rust (`android/core/rust-core/native/`)
| File | Change |
|---|---|
| `core/src/gpx/export.rs` | New `osm_href()`: validates the element (`node`/`way`/`relation`, `id > 0`), else `InputError::InvalidParameter{field:"osm_element"}`; builds `https://www.openstreetmap.org/{type}/{id}`. `append_places` writes `<link href="…"/>` between `<desc>` and `<sym>` (the Swift order), href XML-escaped. |
| `core/src/gpx/mod.rs` | 4 new tests (link position, no link without provenance, export→import round trip keeping waypoint order, invalid element refused). |
| `ffi/src/types.rs` | `From<GpxExport> for ExportTrack` became `TryFrom`; a type without an id (or the reverse) is `InvalidParameter("osm_element")`. |
| `ffi/src/lib.rs` | `write_gpx` uses `ExportTrack::try_from(track)?`. |
| `ffi/tests/smoke.rs` | 3 new tests (provenance both directions, none stays none, half/invalid is a typed error). |

The FFI **signatures are unchanged**, so the generated Kotlin API is unchanged (verified by compiling
`RustGpxExporter` against the freshly generated bindings). Provenance that is wrong is **refused, never
repaired or dropped**.

### Kotlin `:core:gpx` (`app.openhikes.core.gpx`, pure JVM)
| File | Role |
|---|---|
| `GpxExportModels.kt` | `GpxExportTrack` (what one file says; places/photos reuse `ImportedPlace`/`ImportedPhotograph`), `GpxExportResult` (names and counts, never bytes). |
| `GpxExportFailure.kt` | `GpxExportFailure` (10 typed reasons with user copy) and `GpxExportException`. |
| `GpxExportPorts.kt` | `GpxExportSource`, `GpxSerializer`, `GpxSink`: the seams. |
| `GpxExportFileName.kt` | Port of Swift `fileName(for:)`. |
| `GpxExportValidator.kt` | The export contract's data checks. |
| `GpxExporter.kt` | load → validate → serialize (CPU dispatcher) → check document → write (IO dispatcher), typed error mapping, cancellation. |
| `GpxExportController.kt` | `GpxExportState` machine (`Idle/Loading/Validating/Serializing/Writing/Completed/Failed/Cancelled`), single-flight, `cancel()`, `acknowledge()`. |

### Kotlin `:core:rust-core`
`RustGpxExporter : GpxSerializer` maps `GpxExportTrack` to the generated `GpxExport` and calls the real
`writeGpx`. It writes **no XML**. `CoreException` is mapped (`InvalidParameter`/`LengthMismatch`/
`IndexOutOfRange` → `INVALID_DATA`, `InputTooLarge` → `TOO_LARGE`, anything else →
`SERIALIZATION_FAILED`); `LinkageError` → `ENGINE_UNAVAILABLE`. **No Kotlin fallback**, nothing logged.

`build.gradle.kts` of `:core:rust-core` gained `unitTests.all { it.setForkEvery(1) }` (see §4).

## 2. Export contract as implemented

- **One GPX 1.1 file per hike, one `<trk>`**; a `isPauseBoundary` point opens a new `<trkseg>`. Never `<rte>`.
- `<metadata>`: name, optional desc/author/keywords, time from `dateMs`. No `<extensions>`.
- Point `<ele>` and `<time>` are written only when present; nothing is invented.
- Places are `<wpt>` in stored order: name, desc, `<link>` (OSM), `<sym>`; photographs are `<wpt>` named `Photo`.
- File name: `<stem>-yyyy-MM-dd.gpx`; reserved characters `/\:?%*|"<>`, control, unassigned and surrogate
  characters → `-`; whitespace and `.` trimmed; stem ≤ 64 graphemes; whole name ≤ 255 UTF-8 bytes cut on a
  grapheme boundary; fallback `Hike`.
- Validation (before Rust): 0 points → `NO_POINTS`; 1 → `TOO_SHORT`; route+places+photos > 500,000 or
  document > 32 MiB → `TOO_LARGE`; non-finite or out-of-range lat/lon, non-finite time, half an OSM pair →
  `INVALID_DATA`. A non-finite elevation is allowed (the writer omits it).
- Cancellation is honored at every stage, including `Writing`; `ensureActive()` runs before the sink is touched.
- Document check: starts with `<?xml version="1.0" encoding="UTF-8"?>`, ends with `</gpx>\n`.

## 3. Test results (this machine)

| Suite | Command | Result |
|---|---|---|
| Rust workspace | `cargo test --workspace` | **243 passed, 0 failed** (7 new OSM tests among them) |
| Rust format | `cargo fmt --all -- --check` | clean |
| Rust lint | `cargo clippy --workspace --all-targets -- -D warnings` | clean |
| `:core:model` | `:core:model:test` | 20 passed |
| `:core:gpx` | `:core:gpx:test` | **117 passed, 0 failed** — 70 existing import tests unchanged, 47 new (controller 12, exporter 12, file name 12, validator 11) |
| `:core:rust-core` | `:core:rust-core:testDebugUnitTest` | **22 passed, 0 failed, 0 skipped** — 10 existing, 12 new |

All were run after a `--rerun-tasks`. The 11 `RustGpxExporterTest` cases that use the writer ran **against the
real Rust code** (host build of the same `openhikes-ffi` crate), and read the output back with the real Rust
parser: recorded-style and imported-style hikes, point order and elevation/time round trip, pause boundaries
→ 3 `<trkseg>`, no `<ele>` when absent, places + OSM `<link>` + symbols, photograph, XML escaping, four
invalid OSM variants → `INVALID_DATA`, and the whole `GpxExporter` pipeline with a recording sink.
`RustGpxExporterUnavailableTest` proves the no-library path ends in `ENGINE_UNAVAILABLE`.

### Environment used
- Rust: the pinned `rust-toolchain.toml` (1.100.1 msvc) cannot link here (`link.exe` missing), so everything
  ran on `stable-x86_64-pc-windows-gnu` (also 1.100.1). Gradle used
  `OPENHIKES_RUST_TOOLCHAIN=stable-x86_64-pc-windows-gnu OPENHIKES_RUST_ABIS=x86_64`.
- The host-JVM writer tests need `native/target/debug/openhikes_ffi.dll` (`cargo build -p openhikes-ffi`, which
  Gradle's `buildRustDebug` also does). If it is missing they are **skipped, not passed**.
- JDK 17 (Temurin). The grapheme-boundary file-name tests pass on JDK 17.

### Not run
- **No Android instrumentation test** was written or run for the exporter, and no device/emulator exists here.
  Real-`.so` coverage on Android (`RustGpxParserInstrumentedTest` style) is still owed.
- **Swift-vs-Rust golden parity** is not checked; the Swift tests were read, not executed (no Xcode here).

## 4. Decisions worth reviewing

- **`setForkEvery(1)`**: the first test class to touch the UniFFI bindings decides for the whole JVM whether
  the native library loaded; a failed load is permanent. One JVM per class lets the writer tests load the host
  library without changing how `RustGeoEngineTest` (which runs on the Kotlin fallback) behaves. Cost: a JVM
  start per class in this module.
- **`TryFrom` at the FFI**: a half or invalid OSM element could previously not be represented as a typed
  error; now `write_gpx` returns `InvalidParameter("osm_element")`. The Kotlin validator rejects it first, so
  this is the second line of defence.
- **No `Selecting` state** in `GpxExportController`: choosing the destination is 15B.2.

## 5. Known limitations

1. The writer returns one in-memory `String` (≤ 32 MiB gated); there is no streaming.
2. A running Rust call cannot be interrupted; cancellation takes effect when it returns.
3. No sink exists yet: SAF `CreateDocument`, partial-output cleanup, `FileProvider` and Sharesheet are 15B.2/15B.3.
4. No `RoomGpxExportSource` yet (no Room code in 15B.1). Room cannot store `inferred`/`nonPedestrian`, photo
   credits/links, or a hike's OSM provenance beyond places; those are not exported.
5. Recorded elevations may be ellipsoid heights; they are exported as stored.
6. **CI does not run `:core:gpx:test`** (`.github/workflows/android-ci.yml`, deliberately not changed here), so
   the 117 tests above are not yet gated. It must also build the host `openhikes_ffi` for the writer tests to run
   rather than skip.

## 6. Remaining for 15B.2

`RoomGpxExportSource` (one read transaction, ordered points); SAF `CreateDocument` sink with cleanup of partial
output; Library UI entry and progress/success/failure/cancel surfaces; then the `FileProvider`/Sharesheet sink
(15B.3). The plan document is unchanged by this step.
