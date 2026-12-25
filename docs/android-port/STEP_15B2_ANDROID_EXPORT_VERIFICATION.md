# Step 15B.2 — Room export source, Android CreateDocument and Library integration

Status: **implemented and verified on an emulator; not verified on a physical device.**
Scope: Step 15B.2 only. No FileProvider, no Sharesheet, no sharing, no multi-hike export,
no Hike Detail navigation, no schema change (Room stays at v4), no change to the Rust GPX
algorithms. Step 15B.1 files are preserved (two of them gained one small, additive hook, see 4).

Nothing here is committed.

## 1. Room source design

`RoomGpxExportSource(database, pageSize = 5000)` in `:core:database` implements the 15B.1
`GpxExportSource`. It reads through a new read-only `HikeExportDao` (an added DAO is not a schema
change; `OpenHikesDatabase` only gained `abstract fun hikeExportDao()`).

- **Snapshot.** One `database.withTransaction { … }` covers the hike row, every point page, the
  places and the photographs, so a concurrent writer is either entirely before or entirely after the
  export, never between two pages. Test: `aConcurrentWriteIsNeverHalfVisibleInOneExport`.
- **Paging.** Points are read 5000 at a time with `sequence > :after ORDER BY sequence`, inside that
  one transaction. Page boundaries are tested at 1, 5, 10 and 700 rows per page.
- **No mixing.** Imported points are keyed by `hike_id`, recorded points by `session_id`, places and
  photographs by `hike_id`. Tests read two hikes / two sessions side by side.
- **No invention.** Absent elevation stays `null`. A recorded `timestamp_ms <= 0` is read as an absent
  time (not 1970). Blank description/author/keywords become `null`. Stored coordinates are returned as
  stored: the 15B.1 validator, not the source, decides they are invalid.
- **Errors.** Missing hike -> `NOT_FOUND`. Any database exception -> `READ_FAILED` with the cause kept.
  Cancellation is rethrown, never converted.
- The source never writes. Test: `theSourceDoesNotModifyTheDatabase`.

## 2. Recorded hike export

The two kinds of hike do not share point tables.

| | Imported | Recorded |
|---|---|---|
| Hike row | `hikes` | `hikes` (inserted by `RoomRecordingStore.finalizeSession`, `id` = session id) |
| Points | `hike_route_points` (`timestamp_seconds` REAL, `elevation`, `is_pause_boundary`) | `recording_points` (`timestamp_ms` INTEGER, `altitude`, `is_pause_boundary`) keyed by `session_id` |
| Places | `trail_points` (incl. `osm_element_type/id`) | none stored |
| Metadata | description, author, keywords | none stored |

There is no foreign key between `hikes` and `recording_sessions`; the link is the shared id. A recorded
hike therefore exports with no places and no description/author/keywords, because the app does not
store them. Its name is the stored hike name. Recorded `altitude` is the platform's value
(ellipsoid height on most devices); it is exported as `<ele>` unchanged and not converted.

## 3. Imported hike export

Imported points come from `hike_route_points`. A hike with no imported points falls back to
`recording_points` for `session_id = hike.id`; a hike that has imported points never reads recorded
points of the same id (`aHikeWithImportedPointsIgnoresRecordingPointsOfTheSameId`).

Preserved and verified through the real Rust writer and parser: order, elevation, per-point time,
pause boundaries (each becomes a `<trkseg>` boundary and returns as a boundary), name, description,
author, keywords, places with symbol and note, and **OSM provenance** (`osm_element_type/id` becomes
the `https://www.openstreetmap.org/<type>/<id>` link the importer already understands). A place stored
with kind `custom` is exported without a symbol.

## 4. CreateDocument integration

`MainActivity` registers `ActivityResultContracts.CreateDocument("application/gpx+xml")` and launches it
with the deterministic 15B.1 name (`GpxExportFileName`, e.g. `Runtime Loop-2024-06-12.gpx`). No storage
permission and no `MANAGE_EXTERNAL_STORAGE`; the picker returns a `content://` URI and no raw path is
ever used.

- The selected hike id is held in `rememberSaveable`, so it survives Activity recreation; the result
  callback starts the existing `GpxExportController`.
- A `null` result (picker dismissed) returns the controller to idle: nothing was created, nothing to
  clean up. The Back key on the real picker was checked on the emulator.
- While an export runs or a destination is being chosen the per-hike buttons are disabled, and
  `GpxExportController.start` is single-flight and process-wide, so two exports cannot overlap.
- The controller lives on `OpenHikesApplication` (`gpxExportController`), not in the Activity, so a
  recreation neither stops nor repeats an export. There is no second state machine: the Library only
  renders `GpxExportState`.
- The sink is built from the **application** context's `ContentResolver`, so the Activity is not
  retained by a running export. Only the hike id and the `Uri` are held; the GPX text exists only inside
  the export coroutine (never in Compose state). Database, serialisation and writing run off the main
  thread.

Two additive changes to 15B.1 domain code, both covered by new tests (`GpxExporterDiscardTest`):
`GpxSink.discard()` (default no-op) and its call in `GpxExporter` when the export fails or is cancelled
**before** the write starts, so the empty placeholder the picker created is removed.

## 5. ContentResolver sink

`ContentResolverGpxSink(resolver, uri)` (`:app`) delegates to the platform-neutral `DocumentGpxSink`
(`:core:gpx`), which holds the rules; `ContentResolverGpxDocument` adapts a `Uri`.

- Only `content://` URIs are accepted (anything else is a `SecurityException` -> `ACCESS_DENIED`).
- Opened with `openOutputStream(uri, "wt")`: truncating, so old bytes never trail ours. A provider that
  returns no stream is a `FileNotFoundException`.
- Writes the complete UTF-8 bytes sequentially in 64 KiB chunks. The stream is only written
  sequentially (it may be a pipe: no seek, no `FileDescriptor.sync`). Short or partial writes are the
  stream's business; `flush` and `close` failures are write failures. Streams are closed with `use`.
- Cancellation is checked between chunks.
- Provider failures map to typed `GpxExportFailure` values (`ACCESS_DENIED`, `WRITE_FAILED`, …). No file
  contents or coordinates are logged.

## 6. Partial-output behavior

**Writes are not atomic and this implementation does not claim they are.** The provider decides whether
a half-written document is visible, and the user chose the destination.

- Failure or cancel **before** the first byte (not found, empty, invalid, serialisation error, cancelled
  while loading): `discard()` deletes the picker's placeholder, but only if the provider reports it as
  size 0. Verified for each case.
- Failure or cancel **after** the first byte: the sink deletes the document only if it was reported empty
  before the write began (ownership is then clear); otherwise it is left alone. If the provider cannot
  delete (or reports no size), a partial file can remain. The failure card therefore says: "If a partial
  file was left at the destination, delete it." (also shown after Cancel).
- A document that already had content, or whose size is unknown, is never deleted
  (`aWriteFailureNeverRemovesADocumentThatAlreadyHadContent`, host and device).
- Size is not re-verified after the write: providers may report a stale size, so a "verified" result
  would be a guess. The success card says the app you chose may have renamed the file.

## 7. UI integration

`LibraryScreen` shows **Export GPX…** on every hike row (recorded and imported alike), tagged
`LibraryTestTags.exportButton(id)`, and an `ExportStatusCard` in the same Liquid Glass style as the
import card: progress with Cancel, success ("Exported “name” – N track points saved…"), failure with an
actionable message, and cancelled, each with Dismiss. In the phone layout the bottom sheet is expanded
automatically when export feedback appears (the same approach as import). Hike rows, navigation and
import are unchanged. The tablet side panel passes the same parameters.

Emulator screenshots (API 35 x86_64): the Library list with the button; the real DocumentsUI save picker
pre-filled with `Runtime Loop-2024-06-1…`; the success card after Save.

## 8. Test results

Run against Windows, JDK 17, `OPENHIKES_RUST_TOOLCHAIN=stable-x86_64-pc-windows-gnu`,
`OPENHIKES_RUST_ABIS=x86_64`, emulator `openhikes_api35` (API 35, x86_64).

| Suite | Result |
|---|---|
| `:core:gpx:test` + `:core:model:test` + `:core:rust-core:testDebugUnitTest` | **187 tests, 0 failures, 0 skipped** (the real Rust host library was present, so the Rust-backed tests ran, not skipped) |
| of which new: `DocumentGpxSinkTest` (16), `GpxExporterDiscardTest` (7), `RustGpxExportThroughDocumentSinkTest` (5, real Rust writer + parser + chunked sink) | pass |
| `cargo test --workspace` (gnu toolchain) | 243 passed, 0 failed (Rust code untouched in 15B.2) |
| `:core:database:connectedDebugAndroidTest` (emulator) | **46 tests, 0 failures** (incl. `RoomGpxExportSourceInstrumentedTest`: recorded, imported, ordering across pages, pauses, elevation/time, places, OSM, metadata, no mixing, missing, empty, single point, invalid coordinates, DB error, read-only, concurrent-write snapshot) |
| `:core:rust-core:connectedDebugAndroidTest` (emulator) | 51 tests, 0 failures |
| `:app:connectedDebugAndroidTest` (emulator, final run) | **115 tests, 0 failures** (existing import/recording tests plus `ContentResolverGpxSinkInstrumentedTest`, `GpxExportPipelineInstrumentedTest` real Room + real Rust writer + real ContentResolver sink into another process + real Rust parser, and `GpxExportUiInstrumentedTest` 14 tests on the real `MainActivity` with the picker result stubbed) |
| `lintDebug` (all modules) | 0 errors; no findings in the new files |
| `:app:assembleDebug`, `:app:assembleDebugAndroidTest` | success |

Native compilation was **not bypassed**: the device `libopenhikes_ffi.so` (x86_64 only, for the
emulator) was built by Gradle with the gnu Rust toolchain. Because only `x86_64` was built, arm64 was
not compiled in this run.

### Emulator runtime verification (emulator only, not a physical device)

Done by hand with adb and screenshots, with a hike seeded straight into the app database
(an imported-style hike with a pause, an OSM place and metadata):

1. App launches; MapLibre renders the world map; the Library lists the hike (seeded hike: 1 hike, 4:30).
2. **Export GPX…** is reachable and opens the real DocumentsUI `CreateDocument` picker with the
   deterministic name.
3. Save wrote `Runtime Loop-2024-06-12.gpx` (2154 bytes) to Downloads; the app showed the success card.
4. The file is well-formed XML, GPX 1.1: 2 `<trkseg>` (the pause), 10 `<trkpt>` with `<ele>` and `<time>`,
   the waypoint with `<sym>`, its note, and the `openstreetmap.org/node/4242` link, plus metadata.
5. Re-import by the Rust parser is covered by `GpxExportPipelineInstrumentedTest` (parse of the exported
   bytes: points, elevation, time, pauses, place and OSM id, metadata). The exported file was **not**
   re-imported through the real Import picker by hand.
6. Cancel: opening the picker and pressing Back returned to the app and created no file.
7. Write and access failures were exercised in instrumented tests with a provider in the test APK
   (`readonly`, `failafter`); they were not forced on the real DocumentsUI provider.
8. `logcat`: no `FATAL EXCEPTION` and no `AndroidRuntime` errors during the manual run. The seeded hike
   and the exported file were removed afterwards.

## 9. Known limitations

- **No atomic writes.** Partial output is possible when a write fails after it started and the provider
  cannot delete the document; the app says so rather than hide it.
- A single blocked `write` call cannot be interrupted: cancellation is observed at the next chunk.
- `"wt"` is not supported by every document provider; such a provider is reported as a write failure.
- The export transaction briefly blocks recording writes for large hikes.
- The whole GPX string (up to 32 MiB, the existing writer limit) is held in memory during the export.
- Recorded elevation is the platform's (ellipsoid) height and is exported unchanged.
- The provider may rename the file (for example to avoid a clash); the success card says so.
- Recorded hikes carry no places or description/author/keywords because none are stored.
- **Emulator only.** No physical-device verification (no OEM or real cloud-provider coverage) was done.
- **Resolved: Library UI-test delivery flake.**
  - **Root cause:** `MainActivity` previously collected `db.hikeDao().getAllHikes()` inside `LaunchedEffect(Unit) { ... collectLatest { hikes = it } }` into a `remember { mutableStateOf(...) }`. Under `createEmptyComposeRule()`, the Compose test `Recomposer` runs `LaunchedEffect` with `ApplyingContinuationInterceptor` (without `AndroidUiDispatcher`), so the Room `Flow` collector resumed on Room's `arch_disk_io_*` background thread and wrote `hikes = it` off the main thread while `BottomSheetScaffold` (`SubcomposeLayout`) was in initial composition on `main`. That cross-thread Snapshot write raced with initial composition and dropped the invalidation, leaving `LibraryTotalsCard` and `LibraryScreen` stuck on `0 Hikes`.
  - **Fix:** `MainActivity` now remembers `db.hikeDao().getAllHikes()` and collects it with `collectAsState(initial = emptyList(), context = Dispatchers.Main.immediate)`, guaranteeing main-thread state updates serialized on the Main Looper. The bounded `ActivityScenario.recreate()` retry workaround (`MAX_RECREATIONS = 3`) in `GpxExportUiInstrumentedTest.awaitRow` was removed.
  - **Verification:**
    - `GpxExportUiInstrumentedTest#exportIsOfferedForAnImportedHikeAndOpensCreateDocumentWithTheDeterministicName`: 10/10 consecutive passes (0 failures).
    - `GpxExportUiInstrumentedTest`: 14/14 passed (0 failures, no recreations needed).
    - `:core:database:connectedDebugAndroidTest`: 46/46 passed (0 failures).
    - `:app:connectedDebugAndroidTest`: 115/115 completed, 0 failed (1 skipped: `RecordingPermissionDeniedInstrumentedTest`).
    - `:core:gpx:test`, `:core:model:test`, `:core:rust-core:testDebugUnitTest`, `:app:testDebugUnitTest`, `:app:lintDebug`: passed.
- Running connected tests uninstalls the app and wipes its emulator data.
- CI does not run `:core:gpx:test` or any instrumentation tests, so none of the above is covered there.

## 10. Remaining Step 15B.3 work (not started)

- Sharesheet / `ACTION_SEND` with a `FileProvider`, and the temporary-file lifecycle that goes with it.
- Sharing UX, including multi-hike export and any Hike Detail entry point.
- Physical-device and OEM verification of the CreateDocument flow, and of cloud providers.
- Wiring `:core:gpx:test` and instrumentation tests into CI.
