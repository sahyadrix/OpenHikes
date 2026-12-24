# Numerical and behavioral differences from the Swift implementation

Scope: `openhikes-core` against the Swift sources it ports (`OpenHikesShared` trails/geometry,
`OpenHikesData` hikes, `OpenHikes/Hikes/GPX/*`, `OpenHikes/Recording/TrailMatcher*.swift`).
The goal is the same *observable* result for every valid input. This file lists every place
where that is not literally true, and why.

## 1. How parity was (and was not) verified

| Evidence | Status |
|---|---|
| Algorithms read line by line against the Swift source and ported with the same operation order | done |
| Swift's own fuzz contract (`GPXFuzzTests`, `GPXFuzzCorpus`) ported to `core/tests/gpx_fuzz_corpus.rs` | passes |
| 12 real GPX files from `OpenHikes/SimulatedLocations` parsed; lengths pinned in `core/tests/fixtures_gpx.rs` | passes |
| Independent Python re-implementation (`parity/reference.py`, platform libm) vs Rust on 19 tracks | passes; see §2 |
| Swift output vs Rust output on the same inputs (`parity/swift/ParityDumpTests.swift` → `parity/golden/swift.json`) | **DEFERRED, NOT VERIFIED** (was BLOCKED; three GitHub macOS-runner requests were also never acquired, see `docs/android-port/RUST_CORE_REMEDIATION_REPORT.md` §0A.4): no Swift toolchain was available where this was built; the dump test (per-track statistics, RDP/decimation, `RouteProfile`, five haversine cases, one trail-matching scenario) has never been compiled or run, and the Swift-side comparison branch of `parity_golden.rs` has never executed against real Swift output |
| Property tests (24 properties; laws, round trips, brute-force oracles) | pass |

So Swift-vs-Rust equality is **argued from code reading and checked against an independent Python
implementation, not measured against Swift output.** To close the gap, on a Mac:

```sh
cp android/core/rust-core/native/parity/swift/ParityDumpTests.swift OpenHikesTests/Hikes/ParityDumpTests.swift
N=$PWD/android/core/rust-core/native
# xcodebuild forwards only TEST_RUNNER_-prefixed variables to the test process
TEST_RUNNER_OPENHIKES_FIXTURES=$N/fixtures \
TEST_RUNNER_OPENHIKES_PARITY_OUT=$N/parity/golden/swift.json \
xcodebuild test -project OpenHikes.xcodeproj -scheme OpenHikes \
  -destination "platform=iOS Simulator,id=$udid" -derivedDataPath DerivedData \
  -only-testing:'OpenHikesTests/ParityDumpTests/dump()'
cargo test -p openhikes-core --test parity_golden -- --nocapture   # must not print SKIPPED
```

`.github/workflows/swift-parity.yml` (manual `workflow_dispatch`) runs exactly this on the repository's
`xcode-27` runner and uploads `swift.json`. It has **not been run**: its three attempts (first on `xcode-27`, later on `macos-26`) never acquired a runner and executed no step (`docs/android-port/RUST_CORE_REMEDIATION_REPORT.md` §0A.4).

`parity_golden` skips with an explicit message while `swift.json` is absent, and compares to the
tolerances of §2 once it is present.

## 2. Floating-point results

### libm
Swift calls Apple's libm (`sin`, `cos`, `atan2`, `log`, `exp`, `hypot`, …). Rust's `f64::sin` calls
the platform libm, which differs between Android (Bionic), Linux, macOS and Windows. To make results
identical on every target the core uses the pure-Rust `libm` crate everywhere. Consequence: the
result can differ from Apple's by a few ulp in a transcendental function.

Measured against a Python implementation on the platform libm (19 tracks: 12 real, 7 synthetic):

| Quantity | Largest deviation |
|---|---|
| Track length, relative | **2.47e-15** (about 11 ulp of a ~10 km sum, i.e. below a micrometre) |
| Single haversine leg, all fixtures | < 1e-9 m absolute |
| Mercator round trip | within 1e-9 degrees |

Nothing in the app compares these values bit-exactly, and every decision threshold in the app
(10 m reversal, 25 m snap, 6 s moving, …) is many orders of magnitude coarser. A point whose
distance to a threshold is below ~1e-9 m could in principle land on the other side; no fixture does.

Rust-side determinism is exact: the same input gives bit-identical output on every ABI
(no `fast-math`, no FMA contraction by default, `libm` is software).

### Other numeric notes
* Summation order is the Swift order everywhere (left fold over legs), so accumulated rounding matches.
* `Double` → `Int` conversions that trap in Swift saturate or are rejected in Rust (see §4).
* `format!("{:.7}")` rounds exact decimal ties differently from Swift's `String(format:)` in rare cases,
  so a written coordinate may differ in the 7th decimal (about 1 cm). The parser reads either identically.

## 3. Behavioral differences, by area

### Distance, geometry, Mercator
* `WatchGeodesy`: the clamp and bearing helpers differ from Swift in edge cases (poles, zero-length
  segments). In-range inputs agree; see the tests in `core/src/follow.rs`.
* `RouteProfile.coordinate_at_distance` with NaN coordinates in the route: **Swift traps**
  (array index from a NaN distance). Rust returns the last coordinate. Found by a property test.
* `climb(walking:)` is not ported (no caller on Android).

### Simplification
* `rdp_indices` returns `InputError::InvalidParameter` for a NaN, infinite or negative tolerance.
  Swift accepted them silently (NaN kept nothing, negative kept everything).
* `decimated_indices` with `max_points <= 1` returns every index, as Swift does. The *keeping*
  variant does the same when `max - required < 2`.
* `decimated_indices_keeping` returns `InputError::IndexOutOfRange` for a required index past the end;
  Swift would trap.

### GPX parsing
Same tracks, segments, pauses, place/photograph assignment, placeholder/teleport/spike filtering and
bounds as Swift, with these differences (all in favor of refusing hostile input):

* UTF-8 only. A UTF-16 BOM or other encoding is `GpxError::Unreadable`.
* `<!DOCTYPE>` entity declarations are refused (billion laughs, external entities).
* Element nesting deeper than 256 is `Unreadable` (Foundation `XMLParser` has no hard limit).
* No hexadecimal floats in coordinates.
* The ISO 8601 parser accepts a superset of Swift's `ISO8601DateFormatter` forms; times without a zone use
  the caller-given `local_utc_offset_seconds` instead of the device zone (deterministic).
* No OSM `<link>` handling; place name fallback differs (Swift consults localized `Locale` names).
* Text bounds (name 256, description 4096, author 64, keywords 256) count Unicode scalars; Swift counts
  grapheme clusters, so a name made of long combining sequences may be cut earlier.
* Not ported (UI/product concerns): `maximumPlaces`, Wikimedia Commons credits, file naming, `placesKept`.

### GPX serialization
* Timestamps are truncated (not rounded) to milliseconds.
* Non-finite coordinates, elevations or times are `InputError` instead of writing `nan`.

### Trail graph, routing, matching
* Graph validation refuses negative, NaN or infinite edge lengths and non-finite nodes (typed
  `GraphError`); the Swift graph is built from trusted app-generated data and does no such validation.
* Duplicate node ids: the last one wins.
* `match_trace` rejects non-finite latitude/longitude/timestamp/accuracy and gap distances with
  `InvalidParameter`; Swift traps or produces NaN scores.
* An empty `TrailGraph` returns the input points with no legs, as Swift does.
* Candidate selection uses a bounded heap rather than sort-and-prefix; ties break on the same keys, so the
  chosen set and order are the same.
* String ordering of names uses UTF-8 byte order; Swift uses Unicode scalar order. These agree for BMP
  text and for all OSM tag values seen in the fixtures; they could differ only for mixed
  supplementary/BMP comparisons.
* `Date` arithmetic: Swift `Date` carries sub-microsecond error from `TimeInterval`; the core uses the
  same `f64` seconds, so sub-µs differences exist only where Swift round-trips through `Date`.
* `EdgeGrid` queries with enormous radii visit only occupied cells instead of iterating every cell
  index (same result, bounded time).
* The Rust `GraphIndex` is reusable across matches. Swift builds a fresh index per `match()`; a per-match
  router cache keeps the result independent of call history, so the output is identical.
* `TrailMatcherLegs` helpers that resolve points from the on-device store are not ported (Kotlin side).

## 4. Hostile and degenerate input (where Swift traps)

| Input | Swift | Rust |
|---|---|---|
| NaN/inf coordinates in a route | arithmetic continues; some paths trap (e.g. the index case below) | no panic anywhere (property `no_panic_on_any_f64`, 20 000 cases) |
| `Int(Double.nan)` style conversions | trap | rejected or saturated |
| Index from NaN distance | trap | last element |
| 5 000-deep XML | stack/parse failure | `Unreadable` |
| Truncated XML | partial parse | partial parse, same points kept |
| `usize` over FFI | n/a | UniFFI has no `usize`; indices are `u32`, counts beyond `u32::MAX` saturate |

## 5. Kotlin interop notes

* One flat `DoubleArray` (`lat, lon, lat, lon, …`) per call for coordinates; records only for
  tracks with metadata. There is no per-point call.
* A flat array of odd length is `CoreError.LengthMismatch`, not undefined behavior.
* The legacy `OpenHikesCoreBridge.kt` loads `openhikes_core` (a name that no longer exists) and therefore
  stays on its pure-Kotlin fallback until it is rewired to the generated
  `app.openhikes.core.rust.ffi` bindings (library `openhikes_ffi`).
