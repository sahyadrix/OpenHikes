# Step 15B — GPX Export: Planning and Architecture Audit

**Status:** PLANNING ONLY. No production code, schema, test, Gradle, manifest or workflow file was changed to produce this document.
**Repository:** `sahyadrix/OpenHikes`, branch `feature/android-port`
**Verified base:** Step 15A commit `b06c7e6161771b45cc508d55d8a2d076097eba81`; Android CI run `51747813511` — SUCCESS (see `STEP_15A_GPX_IMPORT_VERIFICATION.md` §15).

Paths below are relative to the repository root unless prefixed `android/` (the Gradle project root).
Statements marked **[verify on device]** come from Android platform knowledge, not from this repository, and must be confirmed on the emulator or device during implementation.

---

## 1. Executive summary

- **No Room schema change is required.** The v4 schema can reconstruct recorded hikes (from `recording_points`) and imported hikes (from `hike_route_points`), with places, photo anchors, description, author and keywords. Information lost at import (§4.3) cannot be recovered and is documented, not "fixed".
- **The Rust writer exists and is already exported over UniFFI** (`write_gpx` → Kotlin `writeGpx`). It is a port of the Swift writer and shares its structure (GPX 1.1, one `<trk>`, one `<trkseg>` per pause-delimited run, no extensions). **No production Kotlin calls it yet.**
- **One Rust change is required for faithful parity:** OSM provenance (`<link href=".../{type}/{id}"/>` on place waypoints) is dropped on export because `ffi/src/types.rs` hard-codes `osm: None` and `core/src/gpx/export.rs` never writes `<link>`. Without it, acceptance criterion B4 cannot be met for places.
- **Kotlin work** follows the Step 15A shape: pure-Kotlin ports/controller in `:core:gpx`, a Room source in `:core:database`, a Rust wrapper in `:core:rust-core`, and Android-framework adapters (SAF sink, FileProvider share) in `:app`.
- **UI:** single-hike export only (no multi-select exists). `onSelectHike` in `MainActivity` is a no-op and `HikeDetailScreen` is unreferenced, so the entry point is a per-row action in the Library. This is the one product decision that needs confirmation (§9).
- **Biggest risks:** the missing OSM link (Rust change), unproven large-hike memory behaviour, export of recorded hikes needs a dual-source read (`recording_points` vs `hike_route_points`), CI does not run instrumentation tests so SAF/FileProvider/Sharesheet cannot be machine-verified on Linux CI (§12).

---

## 2. Original Swift export behavior

Primary source: `OpenHikes/OpenHikes/Hikes/GPX/GPXExport.swift` (`xml(for:)`, `fileName(for:)`, `escaped()`, `formattedLongitude`, `writeTemporaryFile`, `HikeGPXFile: Transferable`).

| # | Question | Verified behavior |
|---|----------|-------------------|
| 1 | Recorded hikes | Same code path as every hike: `xml(for: hike)` reads `hike.route` (via `Hike`), no recorded/imported distinction. |
| 2 | Imported hikes | Same path. Imported author is used as fallback: `hike.author ?? hike.importedAuthorName`. |
| 3 | `trk` vs `rte` | **`trk` only; never `<rte>`.** Planned and imported routes are all written as `<trk>`. Rust fuzz regression `android/core/rust-core/native/fuzz/tests/gpx_roundtrip.rs` documents `rte` → `trk`. |
| 4 | Multiple segments | One `<trkseg>` per piece of `route.trailRuns.pieces`, split at pause boundaries. A lone fix between pauses becomes its own segment. An empty route writes one empty `<trkseg>` (still well-formed). Exactly one `<trk>` per file. |
| 5 | Waypoints | Order: `<metadata>`, photo `<wpt>`s, place `<wpt>`s, then `<trk>`. |
| 6 | Hike name | `displayTitle` (`customName` else `title`), written as `<metadata><name>` and `<trk><name>`; XML-escaped. |
| 7 | Elevation | `<ele>` fixed to 2 decimals; non-finite elevation **omitted**. |
| 8 | Timestamps | `<time>` ISO-8601 UTC with milliseconds. Metadata `<time>` = hike date. |
| 9 | Descriptions | `<metadata><desc>` only if present; place `<desc>` = note if non-empty. |
| 10 | OSM provenance | Place `<wpt>` carries `<link href="…">` = the OSM element URL (`TrailPlaceOSM.url`). On import, `TrailPlaceOSM(url:)` reads it back. No GPX extensions. |
| 11 | Photo waypoints | `<wpt>` with time, name (localized "Photo"), optional desc/credit, optional `<link>` and `<sym>Photo</sym>`. Only anchored photos are written. The relative file link is written only inside `HikeArchive` (`Hikes/Library/HikeArchive.swift`), not in the plain export. |
| 12 | Missing values | Optional elements are omitted (author, desc, keywords, ele, time). `<trkpt lat lon/>` is self-closing when neither ele nor time exists. Place name falls back to localized symbol label, then "Place". |
| 13 | Invalid coordinates | Swift performs **no range validation**; non-finite coordinates would be written as text (e.g. `nan`). Longitude is normalised to [-180, 180) (`formattedLongitude`: +180 → −180). Lat/lon printed with 7 decimals, POSIX locale. |
| 14 | File name | `fileName(for:)`: `<stem>-<local yyyy-MM-dd>.gpx`; reserved characters `/\:?%*|"<>` and control/illegal characters → `-`; trims whitespace and leading dots; stem ≤ 64 characters, whole name ≤ 255 UTF-8 bytes, cut on grapheme boundaries; fallback stem `Hike`. |
| 15 | Extensions | **None.** Creator `OpenHikes`, GPX 1.1, xsi `schemaLocation` only. |

Escaping (`escaped()`): `& < > " '` are entity-escaped; control characters other than tab/LF/CR and U+FFFE/U+FFFF are dropped.

Staging and sharing (iOS): `writeTemporaryFile` (`@concurrent`, not cancellable) writes `tmp/GPXExports/<UUID>/<name>` atomically after `StagedFiles.purge` (`General/StagedFiles.swift`) removes files older than 3600 s. `HikeGPXFile: Transferable` (`UTType.gpx`) feeds a `ShareLink` in `Hikes/Detail/HikeActionRow.swift` (`gpxLink`, "Share GPX File"), disabled when `line.pointCount <= 1`.

Swift tests (behavioral reference): `OpenHikesTests/Hikes/GPXExportTests*.swift` (~49 `@Test`: round trip, precision, fractional seconds, schema order, omitted metadata, empty route, escaping, control characters, filename, antimeridian, photographs, staging/purge, delivery), plus `GPXPauseRoundTripTests` and `GPXPlaceRoundTripTests`.

---

## 3. Existing Rust capabilities

Workspace: `android/core/rust-core/native/`.

| Item | Location |
|------|----------|
| Writer | `core/src/gpx/export.rs` — `write(&ExportTrack, photograph_name) -> Result<String, InputError>`, `escaped`, `formatted_longitude` |
| Models | `core/src/gpx/mod.rs` — `ExportTrack`, `Place` (has `osm`), `Photograph`, `PlaceSymbol`, `PLACE_FALLBACK_NAME` |
| UniFFI export | `ffi/src/lib.rs` — `write_gpx(track: GpxExport, photograph_name: String) -> Result<String, CoreError>` |
| FFI records | `ffi/src/types.rs` — `GpxExport`, `TrackPoint`, `GpxPlace`, `GpxPhotograph`, `GpxPlaceSymbol` |
| Errors | `core/src/error.rs` `InputError::InvalidParameter{field}` → `CoreException.InvalidParameter` (`ffi/src/error.rs`) |
| Tests | unit tests in `export.rs` and `mod.rs` (`export_then_import_round_trips`, `export_rejects_non_finite_input`, `export_has_the_documented_shape`); `ffi/tests/smoke.rs`; `fuzz/tests/gpx_roundtrip.rs`; Kotlin `RustCoreFunctionsInstrumentedTest` (`gpxSerializeAndParseRoundTrip`, `anUnwritableTrackIsATypedError`) |
| Fuzz | `fuzz_targets/gpx_parse.rs` only — **no write fuzz target** |
| Kotlin wrapper model | `android/core/rust-core/src/main/kotlin/app/openhikes/core/rust/RustGpxParser.kt` (catches `CoreException`; `LinkageError` → engine unavailable; no Kotlin fallback) |

Capability matrix:

| Capability | Rust writer |
|------------|-------------|
| GPX 1.1 | Yes (same header/creator/schemaLocation as Swift) |
| Tracks | Yes, one `<trk>` |
| Routes (`<rte>`) | No (matches Swift: trk only) |
| Multiple segments | Yes, via `TrailRuns::of_route` |
| Waypoints | Yes (photo then place) |
| Elevation | Yes, 2 decimals, omitted if non-finite |
| Timestamps | Yes, truncated to milliseconds (`docs/NUMERICAL_DIFFERENCES.md`) |
| Metadata | Yes (name, desc?, author?, time, keywords?) |
| OSM provenance | **No** (see gap 1) |
| XML escaping | Yes (same rule set as Swift) |
| Optional values | Yes |

Input/output limits: the writer has **no size limit** and returns one `String` (no streaming). The matching parser (`parse`) enforces 32 MiB, 500,000 points and 50 tracks; export should stay under those so the app can re-import its own files.

### Differences from Swift

1. **OSM provenance lost (REQUIRED fix).** `export.rs` `append_places` never writes `<link>`; `ffi/src/types.rs` `From<GpxExport> for ExportTrack` hard-codes `osm: None` although `GpxPlace` carries `osm_element_type` and `osm_element_id`. Fix = (a) map the FFI fields to `osm`, (b) write `<link href="https://www.openstreetmap.org/{type}/{id}"/>` between `<desc>` and `<sym>` (Swift order), (c) tests.
2. Photograph waypoints have no desc/credit/`<link>` (Commons credit "not ported by design", header of `mod.rs`). Android has no such data. LOW; no action.
3. Place fallback name uses the raw symbol value, not a localized label.
4. Non-finite coordinates/time → typed error (Swift would write `nan`). Intentional and safer.
5. Only finiteness is validated; a finite latitude outside ±90 is written. Optional hardening (§9/§12); the Kotlin layer will pre-validate.
6. Swift-vs-Rust golden output comparison is **DEFERRED / NOT VERIFIED** (`NUMERICAL_DIFFERENCES.md` §1). Byte parity is claimed by construction (same source structure), not by test.

---

## 4. Room schema assessment

Sources: `android/core/database/src/main/kotlin/app/openhikes/core/database/OpenHikesDatabase.kt`, `entity/Entities.kt`, `RoomGpxImportStore.kt`, `RecordingStore.kt`.

### 4.1 Entities relevant to export

| Entity (table) | Relevant columns |
|----------------|------------------|
| `HikeEntity` (`hikes`) | `id`, `name`, `created_at` (ms), `summary`, `duration_seconds`, `description`, `author`, `keywords`, `distance_meters?`, `line_revision`; `*_route_file_path` columns are unused |
| `HikeRoutePointEntity` (`hike_route_points`) | `sequence`, `lat`, `lon`, `elevation?`, `timestamp_seconds?` (REAL), `is_pause_boundary` — **imported hikes only** (written by `RoomGpxImportStore`) |
| `RecordingSessionEntity` / `RecordingPointEntity` (`recording_points`) | `sequence`, `timestamp_ms`, `lat`, `lon`, `altitude?`, `accuracy?`, `speed?`, `is_pause_boundary` |
| `TrailPointEntity` (`trail_points`) | places: `name`, `kind`, `note?`, `sequence_index`, `osm_element_type?`, `osm_element_id?`, `wikidata_id` |
| `HikePhotoEntity` | `is_place_only`, `lat`, `lon`, `captured_at` (ms), `license` |
| `HikeLocalStateEntity` | not relevant to export |

Existing DAO reads: `HikeImportDao.getRoutePoints`, `getPlaces`, `getPhotos` (ordered); `HikeDao.getHikeById`; `RecordingDao.getPoints`. **No transactional multi-table export read exists.**

### 4.2 Reconstruction capability

| # | Item | Can the DB reconstruct it? |
|---|------|----------------------------|
| 1 | Recorded hikes | **Yes, via a different table.** `RoomRecordingStore.finalizeSession` inserts a `HikeEntity` whose `id` equals the recording session id; points remain in `recording_points`, not in `hike_route_points`. Recorded hikes have null description/author/keywords. |
| 2 | Imported hikes | Yes, from `hike_route_points`. |
| 3 | Planned routes | Stored as imported points; `rte` origin is not retained (exports as `trk`, same as Swift). |
| 4 | Multiple segments | Yes, via `is_pause_boundary`. Segment *joins* (multi-`trkseg` GPX) survive only as pause boundaries. |
| 5 | Waypoints | Places yes (`trail_points`); photos only as place-only anchors (no file). |
| 6 | Elevation | Yes (`elevation` / `altitude`). See elevation caveat below. |
| 7 | Timestamps | Yes (`timestamp_seconds` REAL for imports; `timestamp_ms` Long for recordings; always present for recordings, `RecordingFixPolicy.precheck` requires > 0). |
| 8 | Descriptions | Imported hikes: yes (`description`). Recorded: none exist. |
| 9 | OSM provenance | Place `osm_element_type`/`osm_element_id`: yes. OSM facts and wikidata are not read at import. |
| 10 | Supported metadata | name, description, author, keywords, created_at: yes. `customName`, `kind`, `importedAuthorName` and source/origin: **no columns**. |

**Export route source rule:** use `hike_route_points` when the hike has any; otherwise use `recording_points WHERE session_id = hike.id`. This rule is the only coupling and lives in `RoomGpxExportSource`.

### 4.3 Information lost at Step 15A import (cannot be recovered)

- Photograph files (photos are place-only anchors).
- `<rte>` vs `<trk>` origin (exports as `trk`, matching Swift).
- Multiple `<trk>` elements (each becomes its own hike).
- Place ordering: capped at 200 per import, stored in file order (Swift orders places along the route).
- OSM facts, wikidata linkage.
- Unnamed places get an empty name; `kind` holds a capitalised symbol or `custom`.
- Dropped placeholders/teleports.
- Segment joins other than pause boundaries.
- Hike date is `created_at` (first timestamp, else import time).

### 4.4 Other findings

- **Orphan data.** There is no FK between `hikes` and `recording_sessions`; `deleteHikeById` does not remove `recording_points`. No production caller of `deleteHike*` exists today (callers are only tests), so this is latent. Record as a known limitation; fix when delete UI is added.
- **Elevation datum.** `android/core/location/.../LocationEngine.kt` `toRouteCoordinate` stores `Location.altitude`, which on Android is **WGS84 ellipsoid height, not mean sea level** [verify against Android docs]. GPX `<ele>` is conventionally MSL, so recorded elevations may be offset by tens of metres. Export preserves stored values; this is a data-quality limitation of recording, not an export bug. `Location.getMslAltitudeMeters()` requires API 34; minSdk is 26.
- **Schema change: not justified.** Everything required exists. Do not add columns for `customName`/`kind`/source.

---

## 5. Export contract

**Format:** GPX 1.1, creator `OpenHikes`, UTF-8, no BOM, no application extensions. Produced exclusively by the Rust `write_gpx`.

**Root structure (parity with Swift):** `<metadata>` (name, desc?, author?, time, keywords?) → photo `<wpt>`s → place `<wpt>`s → one `<trk>` with one `<trkseg>` per pause-delimited run.

| Topic | Contract |
|-------|----------|
| Track vs route | `<trk>` only. Planned routes export as `trk` (Swift parity). |
| Multiple tracks | One `<trk>` per file. A hike is exactly one track. Original multi-`trk` files were split into hikes at import (documented difference of import, not of export). |
| Segments | Preserve `is_pause_boundary` → new `<trkseg>`, via Rust `TrailRuns`. |
| Waypoints | Places → `<wpt>` with name/desc/OSM `<link>`/sym (after the Rust fix). Photos → `<wpt>` anchors, `sym Photo`, no file link (Android has no photo files). Photo name argument = localized "Photo" string from `strings.xml`. |
| Timestamps | UTC, ISO-8601, millisecond precision. Recordings: `timestamp_ms` ÷ 1000.0. Imports: `timestamp_seconds`. Points without a timestamp omit `<time>`. |
| Elevation | `<ele>` 2 decimals; null/non-finite omitted. No datum conversion (§4.4). |
| Coordinates | 7 decimals; longitude normalised to [-180,180). |
| Metadata | name = `HikeEntity.name`; desc = `description` if non-blank; author = `author` if non-blank; keywords = `keywords` if non-blank; time = `created_at`. |
| Filename | Port of Swift `fileName(for:)` rules (§2 #14) into a pure Kotlin function in `:core:gpx` (this is naming, not GPX serialization, so no logic duplication of the writer). Date uses device local time zone. |
| XML encoding | Handled entirely by Rust `escaped()`. Kotlin does not build XML. Bytes written as UTF-8. |
| Invalid data | Kotlin pre-validation rejects points with non-finite or out-of-range (`|lat| > 90`, `|lon| > 180` before normalisation) values — skip or fail? **Decision:** fail the export with `InvalidData` (never silently alter user data). Rust additionally returns `InvalidParameter` for non-finite/out-of-range time. |
| Empty hikes | A hike with fewer than 2 points is **not exportable** (matches Swift `pointCount <= 1` disabling). UI disables; the controller also rejects with `NothingToExport`. |
| Large hikes | Pre-check point count against the import cap (500,000) and estimated size against 32 MiB (~136 B per timed point); exceed → typed `TooLarge` error rather than OOM. Thresholds tuned after a measurement spike (§12 R5). |
| Cancellation | Cooperative before serialization and before opening the destination. Rust serialization is a single blocking call and is **not interruptible**; cancellation after that point discards the string. Writes are chunked so cancel is honored mid-write (§7). |
| Errors | Typed, no raw exception text to UI: `NothingToExport`, `InvalidData`, `TooLarge`, `EngineUnavailable`, `Serialization`, `DestinationUnavailable`, `WriteFailed`, `Cancelled`. Mirror `GpxImportFailure` style. |

**Intentional Android differences from Swift**

1. Export source is dual-table (recordings vs imports).
2. No `customName`, `importedAuthorName`, `kind`; metadata reflects what Room stores.
3. No photo file links (no photo files).
4. Invalid coordinates fail instead of being written.
5. Millisecond truncation of timestamps (Rust note).
6. Cancellation is possible before/while writing; Swift's staging is not cancellable.
7. Staged-file TTL is an Android cache directory instead of `tmp/`.

**Parity not claimed:** place ordering along route, OSM facts, photo files, multi-track origin, and byte-level parity with Swift (golden comparison deferred).

---

## 6. Proposed Kotlin architecture

Smallest design consistent with Step 15A (`GpxImporter` / `GpxImportController` / `ContentResolverGpxSource` / `RoomGpxImportStore` / `RustGpxParser`). Pure-Kotlin logic stays in `:core:gpx` so it is JVM-testable on Windows.

| Component | Module | Responsibility |
|-----------|--------|----------------|
| `GpxExportRequest`, `GpxExportTrack` (+ point/place/photo models), `GpxExportResult`, `GpxExportFailure` | `:core:gpx` | Domain models and typed errors (no Android, no Rust types) |
| `GpxExportSource` (port) | `:core:gpx` | `suspend fun load(hikeId): GpxExportTrack` |
| `GpxSerializer` (port) | `:core:gpx` | `suspend fun serialize(track): ByteArray` |
| `GpxSink` (port) | `:core:gpx` | `write(bytes)` to a destination; the SAF variant writes to a `Uri`, the share variant stages to cache |
| `GpxFileNaming` | `:core:gpx` | Filename generation (Swift `fileName(for:)` port) |
| `GpxExporter` | `:core:gpx` | Orchestration: load → validate → serialize → sink; cancellation checkpoints; failure mapping |
| `GpxExportController` | `:core:gpx` | `StateFlow<GpxExportState>` (Idle/Working/Success/Failure), single-flight, process-wide scope; same pattern as `GpxImportController` |
| `RoomGpxExportSource` | `:core:database` | Transactional read (`withTransaction`, Room 2.6.1) of hike + route (imported or recording) + places + photos; chunked/paged point reads |
| `RustGpxExporter` | `:core:rust-core` | Maps `GpxExportTrack` → UniFFI `GpxExport`, calls `writeGpx`, `CoreException` → failure, `LinkageError` → `EngineUnavailable`, UTF-8 encode |
| `ContentResolverGpxSink` | `:app` | SAF write (§7) |
| `FileProviderGpxShare` | `:app` | Cache staging, FileProvider URI, chooser intent, cleanup (§8) |
| Wiring | `OpenHikesApplication` (new `initializeGpxExport`, mirroring `initializeGpxImport`) | Constructs controller and exposes it to `MainActivity` |

Rules: Compose screens only observe controller state and invoke callbacks; **no Rust calls and no XML building in Kotlin** (B3). Coroutine patterns and error-handling reuse Step 15A (`CancellationException` is always rethrown, `Dispatchers.IO` injected for tests).

Rejected: a `GpxExportRepository` layer (adds nothing over the ports); separate recorded/imported exporters (a single source with the table rule is smaller).

---

## 7. Storage Access Framework design

Contract: `ActivityResultContracts.CreateDocument("application/gpx+xml")` (activity-compose 1.9.3 / activity ≥ 1.7 is present). The suggested name is the generated filename.

1. **Flow:** user taps Export → launcher is started with the suggested filename → on `Uri?` callback: `null` = user cancelled (no state change beyond Idle, no error) → otherwise controller `export(hikeId, uri)`.
2. **Serialize before open.** The bytes are produced fully (Rust) *before* the provider stream opens, so validation/serialization failures never touch the destination. The Rust call is the memory peak (§12 R5).
3. **Write:** `contentResolver.openOutputStream(uri, "wt")` [verify "wt" behavior on target providers]; sequential write in fixed chunks (e.g. 64 KiB) with a cancellation check between chunks; **no seek, no `FileDescriptor.sync()`** (fails on pipes/non-seekable). Flush then `close()`.
4. **Close/flush errors are failures.** Unlike `ContentResolverGpxSource` (input; close errors swallowed), `close()` and `flush()` `IOException` on output mean data may be lost and must map to `WriteFailed`.
5. **Provider failures:** `null` stream, `FileNotFoundException`, `SecurityException`, `IllegalArgumentException`, `IOException` → `DestinationUnavailable` / `WriteFailed`. Never show exception messages.
6. **Partial output cleanup.** Atomic writes are **not assumed**. Before opening, best-effort query `OpenableColumns.SIZE` of the new document. On failure/cancel after writing started, attempt `DocumentsContract.deleteDocument(resolver, uri)` **only if the document was empty (size 0 or unknown from `CreateDocument` creation) before our write**. Never delete a pre-existing non-empty document. If delete fails or is unsupported, report `WriteFailed` and tell the user a partial file may remain.
7. **Display name.** Providers may rename or append an extension; read back `OpenableColumns.DISPLAY_NAME` best-effort for the success message.
8. **Permissions:** none. SAF grants write access to the single URI for this operation; no `READ/WRITE_EXTERNAL_STORAGE`, no `MANAGE_EXTERNAL_STORAGE`, no persistable permission requested.
9. **Privacy:** destination is chosen by the user; the app does not upload anything. The user may select a cloud-backed provider, which is outside app control (document in UI copy/limitations).
10. **Large files:** whole-document `String` from Rust is the unavoidable limit (§3); mitigation is the pre-check plus chunked writes. True streaming requires a Rust API change and is out of scope.
11. **Lifecycle:** the controller scope is process-wide (as 15A), so a configuration change does not abort an in-flight write; process death mid-write leaves a possible partial file (documented).

---

## 8. Sharesheet design

1. **Staging:** serialize with the same pipeline, write to `cacheDir/gpx-exports/<UUID>/<filename>` (private app cache; no external storage). Create directory via `File.mkdirs`; files are app-private by default (not world-readable).
2. **FileProvider** (androidx.core 1.15.0, already a dependency): new `<provider>` in `app/src/main/AndroidManifest.xml` with `android:exported="false"`, `android:grantUriPermissions="true"`, a unique authority `${applicationId}.gpxfileprovider`, and `res/xml/gpx_file_paths.xml` containing `<cache-path name="gpx_exports" path="gpx-exports/"/>` — **only that subdirectory**, never the whole cache.
3. **Intent:** `ShareCompat.IntentBuilder` (or `ACTION_SEND`) with type `application/gpx+xml`, `EXTRA_STREAM` = FileProvider URI, `ClipData` set, `FLAG_GRANT_READ_URI_PERMISSION`, launched through `Intent.createChooser`. Some receivers only accept `application/octet-stream` or `text/xml`; keep `application/gpx+xml` as primary [verify on device with common receivers]. No Google Play Services dependency.
4. **No upload by the app.** The app only hands the URI to the user-selected target.
5. **Self-listing:** `MainActivity` declares a SEND filter for GPX, so OpenHikes would appear in its own Sharesheet. Options: accept (importing your own export is harmless) or exclude via `Intent.EXTRA_EXCLUDE_COMPONENTS`. **Recommendation:** exclude our own `MainActivity` component to avoid a confusing loop.
6. **Cache lifecycle (no permanent accumulation):**
   - Purge `gpx-exports` entries older than 1 hour at the start of every export/share (parity with Swift `StagedFiles.purge`, 3600 s) and once at app start.
   - Delete the previous export directory before staging a new one.
   - Call `revokeUriPermission` when the controller returns to Idle/next export, but do not rely on it: Android gives no reliable "share completed" callback [verify]. TTL purge is the guarantee.
7. **Revocation behavior:** permission grants are tied to the receiving app's task/process lifetime; files are deleted by TTL regardless.
8. **Manifest impact:** add the `<provider>` only. **No new permissions.** The existing `INTERNET` permission belongs to MapLibre and is unrelated. Note `allowBackup="true"` (§10).

---

## 9. UI integration

Findings: `LibraryScreen` (`android/feature/library/.../LibraryScreen.kt`) hosts `LibraryTotalsCard` (Import GPX `TextButton`), `ImportStatusCard` (progress/Cancel/Dismiss, tags in `LibraryTestTags`) and `HikeRowCard` (clickable `liquidGlass` card). `MainActivity` passes `onSelectHike = {}` in both layouts. `HikeDetailScreen` (`android/feature/details`) already has an `onExportGpx` parameter and an "Export GPX" `RoleButton` but is **not referenced anywhere**. No multi-select exists.

**Proposal (no redesign):**

- **Entry point:** a per-row overflow action on `HikeRowCard` with "Export GPX…" (SAF) and "Share GPX" (Sharesheet). This is the smallest surface because row selection and the detail screen are not wired, and the user excluded unrelated Hike Detail navigation.
- **Deferred:** wiring `HikeDetailScreen.onExportGpx` is *not* part of 15B; the same controller can be reused later.
- **Scope:** single-hike export only. Multi-select export is not supported (no multi-select exists).
- **Both recorded and imported hikes** use the same entry; action disabled when the hike has fewer than 2 points (`NothingToExport`).
- **Feedback:** reuse the `ImportStatusCard` pattern for an `ExportStatusCard`: Working (progress, Cancel), Success (file name + Dismiss), Failure (typed message + Dismiss), Cancelled (silent return to Idle). New `LibraryTestTags` entries are needed for tests.
- **Wiring:** `MainActivity` owns the `CreateDocument` launcher (as it already owns the `OpenDocument` launcher) and passes callbacks into `LibraryScreen`.
- **Decision needed:** confirm the per-row overflow as the entry point (alternative: wait for hike selection/detail navigation, which would defer 15B UI).

---

## 10. Security and privacy

| Topic | Treatment |
|-------|-----------|
| XML escaping | Only via Rust `escaped()`; Kotlin does not concatenate XML. Add tests with `& < > " '`, control characters and U+FFFE/U+FFFF in name/desc/author/keywords/place names. |
| Malformed stored data | Kotlin pre-validation (finite, in-range, ordered) → `InvalidData`; Rust returns `InvalidParameter` for non-finite/out-of-range time. Optional Rust latitude/longitude range guard. |
| Sensitive location metadata | GPX files contain a full location history with timestamps, which can reveal home/work addresses and routines. UI should state this before sharing. No stripping/obfuscation is part of 15B (no such feature in Swift). |
| Temporary files | App-private cache subdir, not world-readable, unique UUID directory, TTL purge. |
| FileProvider exposure | `exported=false`, `grantUriPermissions=true`, path restricted to `gpx-exports/`. Read-only grant. |
| Cache cleanup | §8.6. |
| Output size/memory | Pre-check limits (§5), chunked writes, no streaming (limitation). |
| Exceptions | Typed failures only; no stack traces or raw messages to UI; logs must not include coordinates or file contents. |
| Network | None introduced. No upload code, no Play Services. |
| Backup | `android:allowBackup="true"` lets cached files be backed up unless excluded. **Mitigation:** exclude `cache` (already excluded by default on Android for the cache dir) and verify with the backup rules; note in limitations. |
| Logging | Never log GPX content or hike coordinates (security rule: no sensitive data in logs). |

---

## 11. Test strategy

### 11.1 Executable on Windows (host)

| Layer | Tests |
|-------|-------|
| `:core:gpx` JVM | Filename generation (Swift `GPXExportFilenameTests` parity: reserved characters, 64-char stem, 255-byte limit, grapheme boundaries, fallback `Hike`, local-date); domain model conversion; `GpxExporter` with fakes (success, `InvalidData`, `NothingToExport`, `TooLarge`, serializer/sink failures, cancellation before/during write); `GpxExportController` state transitions with Turbine (single-flight, Cancel, Dismiss, error propagation) |
| `:core:rust-core` JVM | `RustGpxExporter` mapping with the Kotlin fallback path / mocked `writeGpx` (error mapping, `LinkageError` → `EngineUnavailable`) |
| Rust (`cargo test`) | Serialization shape, XML escaping, optional fields, multiple segments, waypoints, OSM `<link>` (new), round trip write → parse, non-finite/out-of-range input, existing `fuzz/tests/gpx_roundtrip.rs`. Windows requires `OPENHIKES_RUST_TOOLCHAIN=stable-x86_64-pc-windows-gnu`. Optionally add a `gpx_write` fuzz target |

### 11.2 Requires Android runtime (emulator `openhikes_api35` or device)

| Area | Tests |
|------|-------|
| Room | `RoomGpxExportSource`: recorded-hike export reads `recording_points`; imported-hike export reads `hike_route_points`; metadata preservation; point ordering by `sequence`; transactional consistency under concurrent insert; places/photos; empty hike |
| UniFFI/JNA | Real `writeGpx` with native library; real round trip through `RustGpxParser`; OSM link round trip |
| SAF | `CreateDocument` flow with Espresso Intents stubbing the result; `ContentResolver` writes to a test `DocumentsProvider`/in-memory provider; provider failure (null stream, throws on write/close); cancel; partial-write cleanup (empty vs pre-existing non-empty document); non-seekable pipe stream |
| Sharesheet/FileProvider | URI authority and path; read grant works for a receiver; no access without grant; chooser intent contents (type, flags, ClipData); cache purge by TTL; revocation |
| Regression | GPX import (`GpxImportUiInstrumentedTest`), GPS recording, MapLibre rendering, existing hikes unchanged after export |

### 11.3 CI note

`.github/workflows/android-ci.yml` runs `:core:model:test :core:rust-core:test`, `assembleDebug`, `assembleDebugAndroidTest`, an ABI check and the Rust job. It does **not** run `:core:gpx:test`, instrumentation tests or lint, and has no emulator job. Plan: add `:core:gpx:test` to the Linux CI as part of 15B implementation (workflow change requires explicit authorization at that time), and record instrumentation results as manual verification evidence unless an emulator job is approved.

---

## 12. Risks and dependencies

| ID | Risk | Rank | Mitigation |
|----|------|------|------------|
| R1 | OSM provenance not written (Rust + FFI gap) | **HIGH** | Required Rust change with tests; gate B4 on it |
| R2 | Recorded hikes live in `recording_points`; wrong-table read exports an empty or incorrect file | **HIGH** | Explicit source rule + Room instrumentation tests for both kinds |
| R3 | Partial/corrupt output at SAF destination (no atomic writes) | **HIGH** | Serialize first, chunked write, close errors fatal, conditional delete-if-empty, user-visible warning |
| R4 | Instrumentation (SAF, FileProvider, Sharesheet) is not run in CI | **HIGH** | Manual device/emulator verification evidence in the verification doc; consider approving an emulator CI job |
| R5 | Large-hike memory pressure (whole-document `String` + FFI lowering + Kotlin copies; estimate ~68 MB output for 500k points, peak potentially several hundred MB; **unmeasured**) | **MEDIUM** | Measurement spike on emulator/device early; point/size pre-check; typed `TooLarge`; streaming deferred |
| R6 | Export over 32 MiB cannot be re-imported by the app | **MEDIUM** | Pre-check and advisory |
| R7 | FileProvider misconfiguration (too-broad `cache-path`, `exported=true`) | **MEDIUM** | Restrict path, test URI/no-grant access |
| R8 | Lifecycle: process death or activity recreation mid-export | **MEDIUM** | Process-wide controller scope (15A pattern); TTL cleanup |
| R9 | Ellipsoid vs MSL elevations written for recorded hikes | **MEDIUM** | Document as limitation; separate recording-side fix |
| R10 | Information lost at import cannot be recovered (places order/cap, photos, multi-track) | **MEDIUM** | Document; do not claim parity |
| R11 | Orphaned `recording_points` after hike delete (no FK) | **LOW** (no delete UI today) | Fix when delete UI is added |
| R12 | Provider renames file or ignores MIME type | **LOW** | Read back display name |
| R13 | Swift-vs-Rust golden parity not verified | **LOW** | Rust structural tests plus optional golden comparison later |
| R14 | OpenHikes lists itself in its own Sharesheet | **LOW** | `EXTRA_EXCLUDE_COMPONENTS` |
| R15 | `allowBackup="true"` could back up exported cache | **LOW** | Rely on cache exclusion; verify |

**Dependencies:** Rust change (R1) before the round-trip OSM tests; a measurement spike before final size thresholds; product confirmation of the UI entry point; authorization to touch CI for `:core:gpx:test`.

---

## 13. Implementation sequence

Each step ends with a verification checkpoint; none of this is authorized until requested.

1. **Rust:** OSM `<link>` in `export.rs`, `osm` mapping in `ffi/src/types.rs`, unit + FFI + round-trip tests. Optional range guard.
2. **`:core:gpx`:** models, ports, `GpxFileNaming`, `GpxExporter`, `GpxExportController` + JVM tests.
3. **`:core:rust-core`:** `RustGpxExporter` + tests.
4. **`:core:database`:** transactional export DAO reads, `RoomGpxExportSource` + instrumentation tests.
5. **Measurement spike:** large hike memory/time on emulator; fix limits.
6. **`:app` SAF path:** `ContentResolverGpxSink`, `MainActivity` launcher, minimal Library UI action and status card.
7. **`:app` Share path:** FileProvider manifest and paths, `FileProviderGpxShare`, cleanup.
8. **Instrumentation tests** (SAF, FileProvider, Sharesheet) and regression run.
9. **CI:** add `:core:gpx:test` (needs approval); run Linux CI.
10. **Documentation:** `STEP_15B_GPX_EXPORT_VERIFICATION.md`.

---

## 14. Acceptance criteria

| ID | Criterion (measurable) | Status vs current schema/platform |
|----|------------------------|-----------------------------------|
| B1 | Recorded hike exports a valid GPX 1.1 file whose point count and order equal `recording_points` | Achievable |
| B2 | Imported hike exports a valid GPX 1.1 file whose point count and order equal `hike_route_points` | Achievable |
| B3 | Serialization performed only by Rust `write_gpx`; zero XML-building code in Kotlin (grep-verifiable) | Achievable |
| B4 | name, description, author, keywords, hike date, places (name, note, symbol, **OSM link**) preserved | **Blocked on Rust OSM change (R1)**; `customName`/`kind`/origin not representable (documented) |
| B5 | Point order preserved (`sequence`), segments equal pause boundaries | Achievable |
| B6 | Elevation (2 decimals) and timestamps (ms precision) preserved; null stays omitted | Achievable; recorded elevations carry ellipsoid datum (R9) |
| B7 | `CreateDocument` writes the file to a user-chosen URI through `ContentResolver`, with no storage permissions added | Achievable |
| B8 | Sharesheet launches with a FileProvider URI, `application/gpx+xml`, read-only grant | Achievable; receiver acceptance varies |
| B9 | Cancel before/during export leaves Idle state and no residual file where deletable; every failure maps to a typed error with no raw exception text | Achievable; deletion depends on provider support |
| B10 | Cache files in private dir only, provider `exported=false`, path-restricted, purged ≤ 1 h; no `READ/WRITE_EXTERNAL_STORAGE` | Achievable |
| B11 | Write → `RustGpxParser` round trip preserves coordinates (1e-7), elevation (0.01), time (1 ms), segments, places | Achievable (OSM part after R1) |
| B12 | Existing `:core:*` tests, import/recording/MapLibre instrumentation tests unchanged and green; existing rows in `hikes` unchanged | Achievable |
| B13 | New instrumentation tests (§11.2) pass on emulator `openhikes_api35` | Achievable locally; **not run by CI today** |
| B14 | Clean Linux CI green (`:core:model`, `:core:rust-core`, `:core:gpx` tests, `assembleDebug`, `assembleDebugAndroidTest`, Rust job) | Achievable; `:core:gpx:test` requires workflow change |
| B15 | `STEP_15B_GPX_EXPORT_VERIFICATION.md` with commit, CI run id, device/emulator evidence and limitations | Achievable |

Blocked or partial: **B4** (Rust change; plus unrecoverable fields), **B13/B14** (platform/CI infrastructure).

---

## 15. Known limitations

- No Room schema change: `customName`, hike kind, source/origin, `importedAuthorName` are not exported because they are not stored.
- Photo file links are not exported; only anchors.
- Original multi-`<trk>` files cannot be re-exported as one file; `<rte>` origin is not kept.
- Places were capped at 200 and unordered at import; export cannot restore either.
- Recorded elevations may be ellipsoid heights (no MSL conversion).
- Export is limited by a whole-document in-memory `String`; no streaming, so huge hikes fail with `TooLarge`.
- Rust cannot be interrupted mid-serialization; cancellation takes effect before/after it.
- Some document providers cannot delete partial files; a partial file may remain after a failure.
- Sharesheet gives no completion callback; cleanup is time-based.
- Single-hike export only; no multi-select; Hike Detail export is not wired.
- Instrumentation tests are not run in CI today.
- Swift-vs-Rust golden output comparison is still deferred.
- Orphaned `recording_points` after hike deletion (no FK; no delete UI today).
- Exported files expose full location history; no anonymization is offered.
