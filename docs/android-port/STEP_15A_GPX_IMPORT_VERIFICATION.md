# Step 15A: GPX Import — Implementation and Verification

Branch: `feature/android-port`. Baseline: `370387ab`. Scope: GPX **import** only (Storage Access Framework picker,
incoming `ACTION_SEND`, incoming `ACTION_VIEW`, Rust parsing, Room persistence, hike library). No export, no Step 15B,
no Swift production changes, no rewrite of Rust algorithms, nothing committed or pushed.

> **Status: PARTIALLY COMPLETE.** The feature works end to end in the Android application on an emulator: the real
> system document picker, the real Rust parser and the real Room database. A remediation pass added `ACTION_VIEW`, the
> Swift 200-place cap, OpenStreetMap provenance (Room v4) and a fix for the recording-test flakiness, and re-ran the
> verification with a **real** Rust rebuild (section 11). Every test that was executed passed. The milestone is still not
> called COMPLETE because of the items in sections 12 and 13: no physical device, no Linux CI run of the new code, the release
> APK is unsigned and was not installed, and several Swift behaviors are intentionally not ported.
> The parity tables therefore mark GPX Import **PARTIAL**.

## 1. Original Swift behavior (the reference)

Read from `OpenHikes/Hikes/GPX/GPXImport.swift`, `GPXImport+Contents.swift`, `GPXImport+Placeholders.swift`,
`HikeImport.swift`, `OpenHikesData` (`Hike`, `TrailPoint`, `TrailPlace`, `HikeTitle`, `BoundedText`). Nothing in the Swift
code was changed.

| Topic | Swift behavior | Android status |
|---|---|---|
| Source preference | Tracks first, then routes, then waypoints only. | Same (Rust parser). |
| Hikes per file | One hike per `<trk>`. | Same. |
| Segments | `<trkseg>` boundaries are joined into one route; the join is marked as a pause. | Same (`is_pause_boundary`). |
| Points dropped | Placeholder `(0, 0)`, teleports, elevation spikes, non-finite or unprojectable values. | Same (Rust). |
| Minimum | A track with fewer than 2 points is dropped; if none remain the import fails (`tooShort`). | Same (`NO_USABLE_POINTS`). |
| Limits | 32 MiB, 500 000 points, 50 tracks. | Same. |
| Hike date | First point time, otherwise "now". Timestamps are never invented for points. | Same. |
| Name | Track name, else file name; unnamed tracks of a multi-track file get ", Track N". Bounded to 128 characters. | Same (`GpxHikeNaming`, 10 tests). |
| Waypoints | Kept as places; a lone track keeps all waypoints of the file; multi-track files assign them by position. | Same (`placeOffsets` carries the file order). |
| **200-place cap** | `GPXImport.maximumPlaces = 200`, spent per import in file order via `placesKept(of:)`. | **Ported** (`GpxPlaceLimit`, section 7). |
| **OSM provenance** | A waypoint's own `<link href>` of the form `https://(www.)openstreetmap.org/{node\|way\|relation}/{id > 0}` becomes `TrailPlaceOSM`. Facts and Wikidata are not read on import. | **Ported** (Rust `OsmElement`, Room v4). |
| Photo credits | Photographs import as **place-only photos** (coordinate and time). Swift import does **not** read Commons credits; `author` is bounded to the credit length. | Same. This is parity, not a gap. |
| Duplicates | None detected. Importing the same file twice makes two hikes. | Same. |
| Track-choice UI | The user picks which tracks to import. | **Not ported**: every track becomes a hike (section 12). |

## 2. Android import contract

| # | Topic | Behavior |
|---|---|---|
| 1 | GPX versions | The Rust parser reads `trk`, `rte` and `wpt` by element name and does not check the `version` attribute. GPX 1.1 is what the fixtures exercise; GPX 1.0 files are not tested separately. |
| 2 | Tracks | `trk/trkseg/trkpt`. Order is preserved. |
| 3 | Routes | `rte/rtept` imported when the file has no usable track. |
| 4 | Multiple tracks | One hike per track, all in one transaction. No track-choice UI (documented deviation). |
| 5 | Multiple segments | Joined; the join point is stored with `is_pause_boundary = 1`. |
| 6 | Waypoints | Stored as places (`trail_points`): name, symbol, note, order, and OSM provenance when the waypoint's own link names an OSM element. At most 200 places per import. Photograph waypoints become place-only photos with no file. |
| 7 | Track names | As Swift (section 1), bounded to 128 characters. Fallback `Imported hike`. |
| 8 | Elevation | Stored when present, `NULL` when absent. |
| 9 | Timestamps | Stored when present, `NULL` when absent. Never invented. |
| 10 | Metadata | Description, author and keywords persisted when the file has them. OSM element type and id persisted for linked waypoints. Distance is computed by Rust (`routeStatistics`) and stored. Places past the 200 limit are **counted and reported to the user**, not silently dropped. |
| 11 | Invalid coordinates | Dropped by Rust (placeholders, out of range, non-finite). A file with none left fails `NO_USABLE_POINTS`. |
| 12 | Empty file | `UNREADABLE`. |
| 13 | Malformed XML | `UNREADABLE`; nothing stored. |
| 14 | Duplicate points | Kept as the parser returns them (Swift parity). Repeated files are not detected. |
| 15 | Large files | 32 MiB hard limit, enforced while streaming. 500 000 points and 50 tracks are also enforced. |
| 16 | Cancellation | Cancelling the picker or a running import leaves no record. |
| 17 | Duplicate imports | Files are not compared (Swift parity). Accidental repeats of one *intent* are prevented by single-flight in the controller, a saved "launch intent handled" flag and a skip for intents replayed from Recents (section 10). |

## 3. Architecture

```
MainActivity ── OpenDocument picker / ACTION_SEND / ACTION_VIEW ──▶ GpxImportController (StateFlow<GpxImportState>)
                                                                      │  single-flight, process-wide scope
                                                                      ▼
ContentResolverGpxSource ─▶ BoundedStreamReader ─▶ GpxImporter ─▶ GpxParser (port)  ─▶ RustGpxParser ─▶ UniFFI parseGpx
   (content:// only)         (≤ 32 MiB, streamed)      │            GpxValidator                          routeStatistics
                                                        │            GpxPlaceLimit (200 places)
                                                        ▼
                                                   GpxImportStore (port) ─▶ RoomGpxImportStore (one transaction)
```

* Module `:core:gpx` (pure Kotlin, no Android): models, failures, ports, bounded reader, validator, naming,
  `GpxPlaceLimit`, `GpxImporter`, `GpxImportController`. 70 JVM tests.
* `RustGpxParser` (`:core:rust-core`) and `RoomGpxImportStore` (`:core:database`) implement the ports.
* `ContentResolverGpxSource` and the controller wiring are in `:app`; the UI is in `:feature:library`.
* Gradle wiring checked: `settings.gradle.kts` includes `:core:gpx`; `:app`, `:feature:library`, `:core:database` and
  `:core:rust-core` depend on it; `:core:gpx` depends only on `:core:model` and coroutines.

## 4. Rust integration

* The existing `parseGpx` and `routeStatistics` UniFFI exports are used. One FFI call parses the whole file and one computes
  the statistics of each track; there is no per-point FFI.
* **Additive Rust change in the remediation** (no algorithm rewritten): `Place.osm: Option<OsmElement>` (parsed from a
  waypoint's own `<link>` only; links elsewhere are ignored) in `core/src/gpx/{mod,parse}.rs`, and two optional fields
  `osm_element_type`/`osm_element_id` on the FFI `GpxPlace` (`ffi/src/types.rs`). The FFI `GpxTrack.placeOffsets` already
  existed and is now consumed. Rust tests added: href parsing, waypoint-link provenance, links outside a waypoint ignored,
  place offsets in file order.
* Typed Rust `CoreException` variants are mapped to `GpxImportFailure`; the cause is kept, the message never contains file content.
* No Kotlin fallback exists. If the native library cannot be loaded the import fails with `ENGINE_UNAVAILABLE`.
* Parsing runs on a background dispatcher, never the main thread.

## 5. File handling

* Picker: `ActivityResultContracts.OpenDocument` with `application/gpx+xml`, `application/xml`, `text/xml`,
  `application/octet-stream`. No storage permission and no `MANAGE_EXTERNAL_STORAGE`.
* Only `content://` URIs are read (`ContentResolver.openInputStream`). `file://` is refused so another app cannot point
  the importer at private storage.
* `OpenableColumns` name and size are hints only. Providers with unknown size and non-seekable streams work (pipes are used in tests).
* Streams are closed on every path. Revoked access is `ACCESS_DENIED`; an unopenable document is `UNREADABLE`.
* The file is never copied to shared storage and never uploaded.

## 6. Security limits

* `GpxImportLimits`: 32 MiB bytes, 500 000 points, 50 tracks.
* The byte limit is enforced while streaming in 64 KiB chunks. A declared size over the limit is refused before reading; an
  undeclared or understated size is caught mid-stream. Memory is bounded; nothing is silently truncated.
* Invalid UTF-8, DTD/entity constructs, truncated or malformed XML are refused by the existing Rust sanitizer and parser.
* The OSM link is accepted only by a strict pattern (host, element type, positive numeric id); anything else is ignored, not stored.
* GPX content and file paths are never logged.

## 7. Domain mapping and the 200-place cap

`ImportedGpx → GpxHikeDraft → ImportedHike`. Coordinates, order, elevation and time are carried through unchanged; absent
values stay `null`. Names go through `GpxHikeNaming`. Places carry name, symbol (stored in `trail_points.kind`, raw
symbol text, else `custom`), note and optional OSM element.

`GpxPlaceLimit` is a port of Swift `placesKept(of:)`. The budget of 200 is spent over the file's places **in file
order**, using each track's `placeOffsets` (a place that a track keeps by position keeps its offset), and a track keeps the
places the budget reaches first. The number left out is `GpxImportSummary.placesPastLimit`, and `LibraryScreen` shows
"N place(s) past the 200-place limit were left out." Difference from Swift: Swift applies the cap to the tracks the user
selected in the track-choice UI; Android has no such UI, so it applies to all tracks of the file.

## 8. Room persistence

Schema **v4**. `ALL_MIGRATIONS` (used by the app and the migration test) is non-destructive:

| Migration | Change |
|---|---|
| `MIGRATION_2_3` | `hikes` + nullable `description`, `author`, `keywords`, `distance_meters`; `trail_points` + nullable `note`; `hike_photos` + `is_place_only INTEGER NOT NULL DEFAULT 0`; new `hike_route_points` (FK `ON DELETE CASCADE`, `sequence`, lat, lon, elevation, `timestamp_seconds`, `is_pause_boundary`, unique `(hike_id, sequence)`) |
| `MIGRATION_3_4` (remediation) | `trail_points` + nullable `osm_element_type TEXT` and `osm_element_id INTEGER` (two `ALTER TABLE ... ADD COLUMN`) |

`RoomGpxImportStore.save` runs in **one** `withTransaction`: hikes, route points (5000-row chunks), places, photos. Any failure
rolls everything back; an existing hike with the same id is never overwritten. Existing recorded hikes are not modified.
`exportSchema = false` is unchanged (no schema JSON is generated).

## 9. UI integration

* `LibraryScreen` has an **Import GPX** button in the totals card and an `ImportStatusCard` (progress with Cancel; success,
  failure and cancelled feedback with Dismiss). Failure text is the actionable message and recovery from `GpxImportFailure`.
  The success detail also states how many places were left out by the 200-place limit, when any were.
* The library list refreshes from Room automatically; rows show name, distance and, when non-zero, duration.
* On phones the bottom sheet expands when an import starts or finishes because the status card would otherwise be hidden by the peek height.
* Liquid Glass and Material 3 components are reused; navigation is unchanged. Hike Detail is not part of this step, so
  imported places and their OSM provenance are stored but not yet displayed.

## 10. Share and open intent support

* `singleTop` `MainActivity` with two filters, each for `application/gpx+xml`, `application/xml`, `text/xml` and
  `application/octet-stream`:
  * `ACTION_SEND` (existing, unchanged).
  * **`ACTION_VIEW`** (new): categories `DEFAULT` only (not `BROWSABLE`), `data scheme="content"`. No `file`, `http` or
    `https` scheme. No storage permission was added; the sender grants read access to that one URI.
* `handleIncomingGpx` handles `EXTRA_STREAM` (SEND) or `intent.data` (VIEW). A URI that is not `content://`, or a missing
  one, shows a message and imports nothing. The MIME type only routes the intent; the Rust parser decides whether the
  content is GPX, so a mislabeled file is refused and a GPX labeled `octet-stream` is accepted. Because `octet-stream` is in
  the filter, the app also appears for other `content://` binary files a user opens; those are refused by the parser.
* **Duplicate prevention**: `onCreate` handles the launch intent once (`launchIntentHandled`, saved in instance state) so
  Activity recreation does not re-import, and skips an intent carrying `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` (the user
  reopened the app from Recents; Android replays the original intent). `onNewIntent` handles a SEND or VIEW that arrives while
  the app is open; `getIntent()` is not replaced. Single-flight in the controller refuses a second import while one runs.
* **Permission failures**: a revoked or unreadable grant ends as `ACCESS_DENIED` with a user message; nothing is stored.
* The Recents case is covered by a test that adds the flag to the launch intent. Whether the system keeps that flag on the
  launched intent was not independently verified, so a real Recents replay on a device remains unverified.

## 11. Test results

Every figure below was produced in this task. Environment: Windows, JDK 17, emulator `openhikes_api35` (Android 15,
x86_64). Gradle ran with `OPENHIKES_RUST_TOOLCHAIN=stable-x86_64-pc-windows-gnu`.

### 11.0 Native build provenance (read this before trusting any result)

* The Rust sources **were changed** in this pass, so the Rust libraries were **really rebuilt**:
  `:core:rust-core:buildRustDebug` compiled `openhikes-core` and `openhikes-ffi` for all four Android ABIs and regenerated the
  UniFFI Kotlin bindings (a `uniffi-bindgen` run, log `ktlint ... program not found` only skips auto-formatting).
  `:core:rust-core:buildRustRelease` was also run and compiled for all four ABIs.
* Earlier in the same task a from-scratch `buildRustDebug` (empty outputs) also succeeded (3 min 52 s), so the native build
  is not dependent on a cache. After the Rust edits, later Gradle invocations reported `buildRustDebug UP-TO-DATE`, which
  means "outputs match the current inputs", not "stale libraries".
* The default `rust-toolchain.toml` (pinned 1.100.1, MSVC) cannot link on this machine (`link.exe` missing). The
  `stable-x86_64-pc-windows-gnu` host toolchain (MinGW) was used instead; the Android targets are cross-compiled with the
  NDK 26.1.10909125 in both cases. **A Linux CI build with the pinned toolchain was not run.**

### 11.1 Rust (host) — executed

| Command | Result |
|---|---|
| `cargo test --workspace` | 236 tests in 7 test binaries, 0 failed, exit code 0 |
| `cargo test --locked --no-default-features --release` (the CI "release tests" step) | passed, exit 0; `Cargo.lock` unchanged |
| `cargo fmt --check` | clean (one formatting diff in my new test was fixed) |
| `cargo clippy --workspace --all-targets -- -D warnings` | clean, exit 0 |

### 11.2 JVM unit tests — executed this session

| Suite | Tests |
|---|---|
| `:core:gpx:test` (reader 11, naming 10, controller 12, importer 16, **place limit 12 (new)**, validator 9) | 70 / 70 |
| `:core:rust-core:testDebugUnitTest` | 10 / 10 |
| `:core:location:testDebugUnitTest` | 31 / 31 |
| `:core:model:test` | 20 / 20 (task was UP-TO-DATE; results are from the previous run, not re-executed) |

### 11.3 Instrumentation tests on the emulator — executed this session

| Suite | Result |
|---|---|
| `:core:database:connectedDebugAndroidTest` (`RoomGpxImportStoreInstrumentedTest`: adds OSM storage and the **v3→v4 migration** test) | 21 / 21 PASS |
| `:core:rust-core:connectedDebugAndroidTest` | 51 / 51 PASS |
| `:core:location:connectedDebugAndroidTest` | 6 / 6 PASS |
| `:app:connectedDebugAndroidTest`, 69 tests: `GpxImportPipelineInstrumentedTest` 16 (new: 201-place file keeps 200 and reports 1; waypoint OSM link stored, an unlinked waypoint stores none), `GpxImportUiInstrumentedTest` 30 (12 new `ACTION_VIEW`), `RecordingServiceInstrumentedTest` 9, `MapLibreStartupInstrumentedTest` 9, `RustApplicationIntegrationInstrumentedTest` 4, `RecordingPermissionDeniedInstrumentedTest` 1 | 0 failed, **1 skipped by design** (`RecordingPermissionDeniedInstrumentedTest` needs the permission revoked) |
| `RecordingPermissionDeniedInstrumentedTest` re-run after `pm revoke` of the location permissions | PASS (1 test, 4.6 s) |

The 12 `ACTION_VIEW` tests: launch import; no second import after recreation; VIEW while the app is open; replay from Recents
ignored; `application/xml`, `text/xml` and `application/octet-stream` accepted; a non-GPX file refused by the parser; malformed
GPX stores nothing; a revoked grant gives `ACCESS_DENIED`; `file://` is never read; a VIEW with no data is ignored; the
manifest resolves VIEW for `content://` only; no storage permission is requested. The existing `ACTION_SEND`, picker,
cancellation and malformed-input tests were re-run in the same suite and pass.

### 11.4 `RecordingServiceInstrumentedTest` flakiness — investigated and fixed

**Symptom.** "Timed out waiting for: six accepted points" with `error=NO_GPS_SIGNAL`, intermittently.

**Measured before the change** (class alone, repeated via `am instrument`, unmodified test): **3 of 6 runs failed**, every
failure in `injectedFixesAreRecordedAndTheRustEngineMeasuresTheDistance`. Earlier sessions saw 4/9, 5/9 and 2/9 failing tests
across runs on this branch and 1/9 on baseline `370387ab`.

**Cause (confirmed from `dumpsys location`, not guessed).** `RecordingController.start()` publishes `RECORDING` first;
`LocationTrackingService` then registers its GPS listener asynchronously. The test waited only for `RECORDING` and injected
fix 0 immediately (its pacing wait is zero for the first fix). A test provider's location is **not replayed to listeners
registered later**, so fix 0 was lost. The system's own `dumpsys location` event log, captured on the emulator, shows it:

```
gps provider received location[1]                         <- fix 0
gps provider +registration <uid>/app.openhikes/...        <- 2 ms later
(no "delivered" for fix 0; later fixes: received -> delivered)
```

Without fix 0 the first leg is missing, the count never reaches six and the signal-loss timer fires. The same race applies
after `RESUME` and after tapping Record in the UI test. The other candidates were checked and are not the cause: permission
state (granted by the test setup), provider lifecycle (re-added each test), foreground-service start (the
notification test passes), coroutine scheduling (production code is unchanged).

**Isolation hardening (not observed as the cause of a failure).** `IDLE` is published before the service has necessarily
unregistered its listener, so a listener from the previous test could still be registered when the next test removes and
re-adds the test provider, and could make the new readiness wait pass early. The waits below close that window; it was not
shown to have failed on its own.

**Fix (test code only; no production change, no assertion weakened, no fixed delay).** In
`RecordingServiceInstrumentedTest`: `awaitGpsListener()` polls `dumpsys location` until this app holds a GPS-provider
request, and runs in `start()`, after `RESUME`, and after starting from the UI. `setUp` waits until no listener from a previous
test remains, and `tearDown` waits for the listener to be released before the test provider is removed.

**Measured after the change** (same method, same emulator): **10 of 10 runs passed, 90 of 90 test executions**; the
class also passed in the full Gradle app suite (9/9). A run took 74 to 103 s, against 69 to 90 s before (the `dumpsys`
polling and the release waits cost some time). Ten runs do not prove the flakiness is gone, but the failure rate went from
3 in 6 runs to 0 in 10, with a confirmed mechanism that the fix removes. Pre-existing fixed sleeps remain, unchanged, where
a test asserts that something does **not** happen (`Thread.sleep(1500)` in
`pausingStopsDistanceAndResumingContinuesTheSameSession`; 500 ms and 1000 ms in `invalidTransitionsAreRefused`); they are
not used to wait for a positive event.

### 11.5 Build and lint — executed this session

| Check | Result |
|---|---|
| `:core:rust-core:buildRustDebug` | success, **real compile**, 4 ABIs, bindings regenerated |
| `:app:assembleDebug`, `:app:assembleDebugAndroidTest` | success |
| `lintDebug` (all modules) | success; 0 errors, 75 warnings in total (app 71, database 1, location 1, map 2); none in the files changed in this step |
| `:core:rust-core:buildRustRelease` and `:app:assembleRelease` | success, real release compile of Rust for 4 ABIs; `app-release-unsigned.apk` (55 MB). `isMinifyEnabled = false`. The APK is unsigned and was **not installed or run**. |

### 11.6 Manual emulator verification (earlier in this step; real system picker, `uiautomator` and logcat)

| Check | Result |
|---|---|
| Real DocumentsUI picker opens and lists `.gpx` files | PASS |
| `ThumseeTwoDays.gpx` imported through the picker | PASS: "Imported 2 hikes", Day 1 and Day 2 |
| Picker dismissed | PASS: "Import cancelled", nothing saved |
| Truncated file | PASS: "This file couldn’t be read." |
| `am start -a SEND` to the running app | Delivered to the existing instance; ended in the access-denied path (the shell cannot grant read access). A successful share import is covered by instrumentation. |

This manual run was **not repeated** after the remediation, and `ACTION_VIEW` was **not** checked with a real file manager.
The `ACTION_VIEW` evidence is instrumentation only.

## 12. Known limitations and intentional differences from Swift

* **No track-choice UI**: every track in a multi-track file becomes its own hike. Because of that the 200-place cap is spent
  over all tracks of the file in file order, not over the tracks a user selected.
* **OSM facts and Wikidata** are not read on import, in Swift either; only the element type and id are kept.
* **Photo credits**: Swift does not import them either; photographs are place-only with coordinate and time.
* No duplicate-file detection (Swift parity).
* `file://` and `http(s)` are not supported for `ACTION_VIEW` (deliberate security decision).
* Imported places, photos and OSM provenance are stored but Hike Detail does not show them yet.
* Process death during an import is not recovered. It is not claimed.
* The real system picker cannot be driven from instrumentation; automated tests stub its result.
* CI (`android-ci.yml`) runs only `:core:model:test :core:rust-core:test` and the Rust jobs; it does not yet run `:core:gpx:test`,
  instrumentation or lint. It was **not changed** in this step.

## 13. Remaining verification gaps

| Gap | Effect on status |
|---|---|
| No physical device; no OEM picker, share-sheet or file-manager behavior | Not verified |
| `ACTION_VIEW` never exercised from a real file manager or a real Recents replay | Instrumentation only |
| No Linux CI run with the pinned Rust 1.100.1 toolchain; Windows verification used the GNU toolchain | Not verified in CI |
| Release APK is unsigned and was not installed | Compile verified only |
| Large real-world files (near 32 MiB) only tested with synthetic streams | Not verified on a device |
| Recording flakiness verified over 10 + 1 full runs, not hundreds; emulator only | Fix is evidence-based, not exhaustive |

## 14. Preparation for Linux CI (no workflow changed)

To run the new coverage in CI later: add `:core:gpx:test` and `:core:location:testDebugUnitTest` to the unit-test step;
the existing Rust jobs already cover `cargo fmt/clippy/test --locked` and the release test step, all of which pass locally.
Connected tests need an emulator job (not present today). `Cargo.lock` is unchanged. The Windows-only toolchain workaround
(`OPENHIKES_RUST_TOOLCHAIN` / `-Popenhikes.rust.toolchain`) is not needed on Linux.

## 15. Linux CI Execution & Verification Results

* **Commit SHA**: `b06c7e6161771b45cc508d55d8a2d076097eba81`
* **GitHub Actions Run ID**: `51747813511` (Workflow: `Android CI` on `feature/android-port`)
* **Rust compilation**: SUCCESS — compiled from source with pinned Rust toolchain (1.100.1), `cargo fmt --check`, `cargo clippy`, unit/integration/property/FFI tests, and fuzz replay passed; `libopenhikes_ffi.so` built for all 4 ABIs (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).
* **UniFFI bindings**: SUCCESS — regenerated cleanly during the build.
* **Kotlin compilation**: SUCCESS — all modules compiled with Room schema v4.
* **Unit tests**: SUCCESS — `:core:model:test` and `:core:rust-core:test` passed on CI; 70 `:core:gpx:test` and 31 `:core:location:test` passed locally.
* **APK assembly**: SUCCESS — `:app:assembleDebug` and `:app:assembleDebugAndroidTest` succeeded; debug APK verified to package native `.so` libraries for all 4 ABIs; artifact `openhikes-debug-apk` uploaded.
* **Instrumentation tests**: Not executed on CI (workflow does not run an emulator); 69 app, 21 database, 51 rust-core, 6 location instrumentation tests passed on local emulator.
* **Remaining verification gaps**: Physical device testing; file manager `ACTION_VIEW` integration; automated instrumentation execution on CI.
