# Step 15B — Final integration, security and cache policy

Branch `feature/android-port`. Everything in Steps 15B.1, 15B.2, 15B.3 and this step is uncommitted.
Scope: final integration and security review of 15B.1–15B.3, the approved temporary-sharing retention
policy, fixed cache limits, manual cleanup and the smallest Settings entry point. No other milestone was
started. Earlier verification documents are preserved; `STEP_15B3_GPX_SHARING_VERIFICATION.md` only gained
"superseded" notes where its statements changed (§3, §5, §8, §9).

**Everything below was verified on a Windows host and one emulator (`openhikes_api35`, API 35, x86_64).
No physical device, no OEM skin, no Linux host.** See §13–§14.

## 1. Architecture verification

```
Room (hikes, hike_route_points | recording_points, trail_points, photographs)
  → RoomGpxExportSource            :core:database   one read transaction, paged
  → GpxExportValidator             :core:gpx        limits, finite values
  → GpxExporter                    :core:gpx        orchestrates, checks the closed document
  → RustGpxExporter                :core:rust-core  maps to FFI records, no XML written here
  → UniFFI writeGpx                ffi/src/lib.rs
  → Rust gpx::write                core/src/gpx/export.rs   the ONLY GPX XML serializer
  → GpxSink
       ├─ ContentResolverGpxSink → DocumentGpxSink   CreateDocument (permanent export)
       └─ StagedGpxSink → GpxShareStaging            private cache → FileProvider → Sharesheet
```

Checked by reading the code and by `grep`: there is no second export pipeline and no XML building in
Kotlin (`RustGpxExporter` only maps records; `GpxExporter` only checks the XML declaration and the
closing `</gpx>\n`). If the native library cannot load the export fails with `ENGINE_UNAVAILABLE`; there
is no fallback writer.

## 2. Rust GPX serialization

One `<trk>`, one `<trkseg>` per pause-delimited run, GPX 1.1, `<ele>` at 2 decimals (omitted when
absent), `<time>` ISO-8601 to the millisecond (omitted when absent), places as `<wpt>` with symbol/note,
OSM provenance as `https://www.openstreetmap.org/<type>/<id>` `<link>`, photograph waypoints, metadata
(name, description, author, keywords, time). Non-finite coordinates or times are an error.

### Round-trip evidence (new, real fixtures)

`core/tests/export_roundtrip_fixtures.rs` (7 tests, all pass) takes every fixture the importer accepts —
the 12 `real/` files and every `synthetic/` file — and does parse → `gpx::write` → parse, then compares:

| Checked | Result |
|---|---|
| point count and **order**, lat/lon to 1e-7 | identical |
| **pause flag of every point** (segments) | identical; `<trkseg>` count = 1 + pauses |
| elevation present/absent, value to 0.005 m | identical |
| timestamp present/absent, value to 1 ms | identical |
| waypoints: position, name, symbol, note | identical |
| **OSM provenance** (type + id) | identical; link text asserted |
| photographs: position, time | identical |
| metadata: name, description, author, keywords | identical |
| a **second** export of the re-imported track | byte-identical (the writer is a fixed point) |
| special characters (`& < > " '`, umlauts, CJK, emoji, newline) | escaped, read back unchanged |
| invalid coordinates (NaN, ∞) | refused with an error, never written |
| missing elevation / missing time | stay missing; no `<ele>`, no per-point `<time>` invented |

The earlier `fixtures_gpx::export_then_parse_gives_the_same_line` (real files) and
`fuzz/tests/gpx_roundtrip.rs` still pass. On the device `GpxExportPipelineInstrumentedTest` runs the same
chain through Room, the real Rust library, a real `ContentResolver` into another process and the real
parser. Kotlin-level coverage of recorded vs imported hikes, multiple segments, large tracks and
multiple imported tracks (one export per hike) is in `RoomGpxExportSourceInstrumentedTest`,
`RustGpxExportThroughDocumentSinkTest` and the memory test (§11).

### Intentional differences from the original Swift writer

| Difference | Why |
|---|---|
| Non-finite lat/lon/time is an **error**; Swift would write `nan` | a strict reader cannot parse that file |
| An OSM element that is not `node`/`way`/`relation` with a positive id is an error | no provenance beats a made-up one |
| Longitude `+180` is written as `-180` | same as Swift (`formattedLongitude`); the round-trip test treats them as the same meridian |
| Recorded hikes export without places, description, author, keywords | the Android app does not store them (15B.2 §2) |
| A planned `<rte>` is written as `<trk>`, and the importer's teleport rule can drop points again on re-import of a planned route | same as Swift; documented in `fuzz/tests/gpx_roundtrip.rs` |
| Timestamps are truncated to the millisecond | `docs/NUMERICAL_DIFFERENCES.md` |
| Staging uses a user-selectable retention and fixed caps; Swift purges at 3600 s with no cap | approved product decision |

## 3. Room export

Unchanged from 15B.2 (single read transaction, 5000-row pages, recorded vs imported never mixed, absent
values stay `null`). Re-run: `:core:database:connectedDebugAndroidTest` → **46 tests, 0 failures**.

## 4. CreateDocument

Unchanged from 15B.2. `GpxExportUiInstrumentedTest` (14) and `ContentResolverGpxSinkInstrumentedTest`
pass in the full app run. Permanent exports are never touched by temporary-file cleanup (tested, §8).

## 5. FileProvider sharing

Unchanged in behaviour (15B.3): not exported, per-URI read grant only, `cacheDir/gpx-exports/` is the only
exposed root. The only change is how staged directories are named and expired (§6). Security review in §10.

## 6. Retention policy (approved: 1 / 2 / 4 / 8 hours, default 1 hour)

* `GpxRetention` (`:core:gpx`): `ONE_HOUR`, `TWO_HOURS`, `FOUR_HOURS`, `EIGHT_HOURS`; `DEFAULT` = 1 h,
  `MAXIMUM` = 8 h. `fromHours` **rejects** an unsupported value. `coerce(Int?)` is what storage uses:
  missing or below 1 → 1 h; 8 or more → 8 h; a value between two options rounds **down** to the shorter
  one (3 → 2 h, 5 → 4 h), so a damaged value can never keep files longer than the person chose.
* Storage: `SharedPreferencesGpxRetentionStore` (private SharedPreferences file `gpx_sharing`, key
  `temporary_share_retention_hours`). No account, no network, no Play Services, no new database. There is
  no DataStore or Settings framework in the app, so SharedPreferences is the existing-infrastructure
  choice. A wrong-typed or out-of-range stored value reads as a supported option **and the corrected
  value is written back** (a defect found by the device test and fixed in this step: a wrong-typed value
  was returned as 1 h but not replaced).
* **Each share directory is stamped when it is created:** `s<createdAtMs>-<hours>-<id>`. Expiry is
  `createdAtMs + hours` read from the name, so it survives a restart (nothing is reset on launch) and is
  **per file**.
* **A retention change affects newly staged shares only.** An existing share keeps the expiry it was
  created with: it is neither extended nor shortened (tests:
  `aNewShareKeepsForTheSelectedRetentionAndNotOneMomentLonger`, `aRestartDoesNotResetTheExpiry`; device
  tests `aChangeAppliesToNewSharesOnlyAndNeverMovesAnExistingOne` and
  `anExistingShareKeepsItsOwnExpiryAcrossARestartAndALaterPreferenceChange`). The dialog says so in words.
* An entry without a stamp (made by 15B.3) falls back to its newest modification time plus the old 1 h.
  A stamp in the future counts as expired, so a bad clock cannot make a file immortal.

## 7. Cache limits (fixed, internal, not shown as settings)

`GpxShareStaging.reserve(fileName, sizeBytes)` is one critical section under a single lock:

1. purge expired entries,
2. reject if staged entries ≥ **50** (`MAX_ENTRIES`) → `SHARE_CACHE_FULL`,
3. reject if staged bytes + the proposed file > **256 MiB** (`MAX_TOTAL_BYTES`) → `SHARE_CACHE_FULL`,
4. reject if `usableSpace` < size + 8 MiB margin → `SHARE_DEVICE_STORAGE_LOW`,
5. only then create the directory.

Because count, size and creation are inside the same lock, concurrent shares cannot both pass the check
(tests with 20 and 120 threads: exactly the allowed number succeed). Held (in-preparation) entries count
toward capacity (the larger of what is on disk and what was reserved) and are never purged or cleared.
Recent valid files are never deleted to make room: a share that does not fit is **rejected**, with a typed,
actionable error (`SHARE_CACHE_FULL`: "Wait for earlier shares to expire, or clear temporary GPX files in
Privacy & Storage. Nothing was shared."; `SHARE_DEVICE_STORAGE_LOW`: "Free up some space and try again."),
never a truncated GPX. Exactly 50 entries / exactly 256 MiB are allowed; one more is refused (tests).
The 256 MiB cap is a policy, not a guarantee of free space, which is why free space is checked too
(`usableSpace`, injectable; also run against the real device cache in the instrumented test).

## 8. Cleanup policy and manual cleanup

| Trigger | Where |
|---|---|
| App start | `OpenHikesApplication.onCreate` → `purgeExpiredAsync()` |
| Each time the Activity starts | `MainActivity.onStart` → `purgeExpiredAsync()` (new) |
| Before every new share | step 1 of `reserve` |
| Manual | Privacy & Storage → *Clear temporary GPX files* → `clearTemporaryFiles()` |

* Only direct children of `cacheDir/gpx-exports` are considered. Symbolic links are **removed, never
  followed**; a symlinked root is never listed or staged into. Nothing outside the directory is touched.
* Active preparations are kept (also by manual clear). Deletion failures are counted
  (`GpxPurgeResult.failed`) and retried on the next trigger. All work is on the IO dispatcher.
* No Sharesheet completion callback is used (Android provides none). No background service or WorkManager
  job was added.
* **Cleanup is best-effort and only runs while the app is open.** If the app is never started again the
  files stay until the system clears the cache or the app is uninstalled; they remain private
  (`drwx--S---`, `-rw-------`, not backed up).
* **A receiver that is still reading after expiry, or after a manual clear, may lose the file.** The
  confirmation dialog says so.
* Manual clear never touches: unrelated cache files, permanent (CreateDocument/`files`) exports, sibling
  directories, active shares. All asserted with real files in `GpxSharePolicyInstrumentedTest` and
  `PrivacyStorageUiInstrumentedTest`.

## 9. Settings integration

There is no Settings screen or preference framework in the Android app. Per the task, the smallest entry
point was built: a **Privacy & Storage** text button directly below the Library Totals card opens a glass
dialog (`TemporaryGpxSharingDialog`, `:feature:library`) with:

* **Keep shared GPX files for** — four radio rows (1 hour (Default), 2, 4, 8 hours), `Role.RadioButton`,
  48 dp rows, grouped with `selectableGroup`;
* **Temporary storage in use** — "N files, X KiB/MiB", read from the real cache each time the dialog opens
  and after a clear;
* **Clear temporary GPX files** — disabled when nothing is staged; opens a confirmation (explains what is
  kept and what may be lost); result text is a polite live region ("Removed 1 temporary GPX file.",
  "…couldn’t be removed. OpenHikes will try again later.", "…still being prepared…").

The 50-file and 256 MiB limits are not shown and not editable (UI test asserts no "256" or "50 files"
text). Liquid Glass (`liquidGlass`) and Material 3 theming are reused; headings use `heading()`.

**Layout defect found by looking at the device and fixed:** the first version stacked the new button under
"Import GPX" inside the totals card; the taller card pushed the entry under the system navigation bar at
the sheet's resting height, and putting both buttons in one row squeezed the title. The final layout keeps
the card exactly as it was and puts the entry below it. At the resting height that entry is below the
fold (as other list content is); the person drags the sheet up. Checked on the emulator by screenshot:
the dialog renders with the default selected, the note, "0 files, 0 bytes" and the disabled Clear button.
**Not verified:** TalkBack on a device, large font scales, dark theme, tablet layout.

## 10. Security findings

### 10.1 FileProvider checklist

| # | Requirement | Evidence |
|---|---|---|
| 1 | `exported=false` | `PackageManager.resolveContentProvider` in `GpxShareFileProviderInstrumentedTest` |
| 2 | Temporary read grants only | Intent flags asserted; shell UID reads the exact bytes with a grant |
| 3 | No write grants | `content write` and `content delete` by the shell UID are refused; file unchanged |
| 4 | No persistable grants | flag absent on the inner intent and the chooser |
| 5 | No prefix grants | flag absent |
| 6 | Restricted paths | only `cache-path gpx-exports/`; `uriFor` rejects 8+ other locations |
| 7 | No Room database exposure | crafted URIs with `openhikes.db` present: nothing opened; new FileProvider symlink-escape test |
| 8 | No path traversal | `..`, `%2e%2e`, `%2F`, absolute and `/cache/` URIs refused under the app UID and the shell UID |
| 9 | No unauthorized deletion | cleanup is confined to `gpx-exports`; symlinks are unlinked, targets untouched (device tests) |
| 10 | No world-readable files | `drwx--S---` / `-rw-------` on the device |

### 10.2 Symlinks

The JVM symlink tests are skipped on this Windows host (5 skipped) because symlink creation needs
elevation. The same behaviour is verified **on the device**, where the app UID can create symlinks
(`GpxSharePolicyInstrumentedTest`, 4 tests): a symlinked share entry is removed and its target kept; a
symlink to a directory outside the cache is not followed by cleanup; a symlinked **root** is not listed,
staged into or cleared; a symlink inside the exposed directory pointing at the Room database cannot be
read through the provider. Linux CI would also run the JVM versions (§12).

### 10.3 The bare-root URI exception (investigated)

`FileProvider.getType(content://app.openhikes.gpxfileprovider/)` throws
`StringIndexOutOfBoundsException: begin 1, end -1, length 1` at
`FileProvider$SimplePathStrategy.getFileForUri` (AndroidX Core 1.15.0; `path.substring(1, indexOf('/', 1))`
with `-1`). The same happens for the empty path.

**Is it reachable by another app?** Partly, and my 15B.3 statement was incomplete. The platform checks
URI permission for `openFile` and `query`, but **not for `getType`**, and a non-exported provider can be
bound by a caller that holds *any* URI grant for the authority. The shell UID (2000) with a read grant for
one staged file was used as the other app (`GpxShareProviderRootProbeInstrumentedTest`, plus logcat):

| Probe from the other UID (with one grant) | Result |
|---|---|
| `getType` on `…/` and on the bare authority | exception logged in the app (`JavaBinder`); caller gets `null` |
| `read` / `query` on `…/` | `SecurityException` (no grant for that URI) |
| `getType` on `…/gpx_exports/../../databases/openhikes.db` | `SecurityException: Resolved path jumped beyond configured root` |
| `read` / `query` on the traversal URI | `SecurityException` |

Impact observed on API 35: **no crash** (the app process kept its PID; the Binder layer logs it as an
uncaught remote exception and returns), **no data disclosed** (caller receives `null`), staged file
intact. It is log noise and a wasted binder call, not a data or integrity issue, and only an app that was
given a share can trigger it. **Not verified:** other Android versions (an exception type that Binder
cannot marshal is handled by the platform, but I did not test API 24–34). **No code change was made:** a
`FileProvider` subclass overriding `getType` would be our own code, not an AndroidX change, but it would
replace the verified provider class for a benign result. Upstream behaviour is AndroidX's; I did not file
or check an upstream issue. Recommended follow-up, not done: re-run the probe on an older API level, and
add the subclass only if one crashes.

### 10.4 Other

No coordinates, file names or paths are logged by the new code (`grep` for `Log.`/`println` in the
`:core:gpx` main sources and the preference store finds nothing); cleanup reports counts only. No new
permission, no network call, no
Play Services. The preference store holds one integer. `allowBackup` is pre-existing; the cache is not
backed up. This is a code and runtime review of this feature, not a formal security audit.

## 11. Memory and storage measurements

The Rust writer builds **one in-memory `String`**; it is **not** a streaming serializer. After it the
document exists as: Rust `String` → UniFFI-lowered buffer → Kotlin `String` → UTF-8 `ByteArray` → (for
staging/export) written in 64 KiB chunks by `DocumentGpxSink`. At the limit those are 3–4 copies at once.

| Measurement | Result |
|---|---|
| Output size, 500,000 points with ele+time (Rust, `export_memory.rs`) | 67.5 MB, **complete**, 500,000 `<trkpt>`, never truncated |
| Output per point | ≈ 135 bytes (with elevation and time) |
| `String` capacity reserved up front | 96 MB (192 bytes/point estimate) → the `String` was **not grown/copied** while writing (asserted) |
| Output at 100,000 points | 13.5 MB (capacity 19.2 MB) |
| Device (emulator), 100,000 points via `RustGpxExporter` | Java heap peak ≈ **53 MiB**, native heap peak ≈ **44 MiB**, 2.4 s |
| Device (emulator), 500,000 points through `GpxExporter` | Java peak ≈ **84 MiB**, native peak ≈ **220 MiB**, 8.2 s; **refused as `TOO_LARGE`**, nothing written to the sink |

Peaks are sampled every 2 ms from the Java heap and `Debug.getNativeHeapAllocatedSize` on an emulator, so
they are lower bounds, not exact; Rust allocator-level tracking was not possible because the workspace
forbids `unsafe`.

What is bounded and what is not:

* **Bounded input:** 500,000 points (`GpxImportLimits.MAX_POINT_COUNT`, validator) and 32 MiB output
  (`MAX_FILE_SIZE_BYTES`, checked in `GpxExporter.requireClosedDocument`) → explicit `TOO_LARGE`, never a
  truncated file. At ≈135 B/point the 32 MiB limit is reached near 250,000 points, so the point limit is
  looser than the size limit.
* **Not bounded early (superseded by §11.1):** the size check happened **after** serialization, so a
  track between ~250k and 500k points made the app allocate the whole document (≈220 MiB native at 500k)
  before refusing it. An `OutOfMemoryError` in load/serialize is also mapped to `TOO_LARGE`. §11.1
  describes the pre-check added afterwards and what it still does not cover.
* **Partial files:** a failed or cancelled share deletes its staged directory; a failed `CreateDocument`
  write is cleaned only when the provider allows it (15B.2 §6). Capacity errors are typed
  (`SHARE_CACHE_FULL`, `SHARE_DEVICE_STORAGE_LOW`) and say what to do.

### 11.1 Pre-serialization memory safeguard

**Previous behavior.** `GpxExportValidator` checked only structure (≥ 2 points, `trkpt + wpt` ≤ 500,000,
finite values). The output limit (32 MiB, `GpxImportLimits.MAX_FILE_SIZE_BYTES`) was checked only on the
serialized `ByteArray` in `GpxExporter.requireClosedDocument`, so a hike of 500,000 points was serialized
in full (Rust `String` → Kotlin `String` → bytes) before being refused.

**Limits found (unchanged):** point limit 500,000 (`trkpt` + `wpt` together); output limit 32 MiB =
33,554,432 bytes; no limit on the length of metadata or waypoint text. The importer keeps at most 200
places; the exporter does not enforce that. The writer reserves
`512 + 96·points + 160·photographs + 220·places` bytes up front.

**New pre-check.** `GpxExportSizeBound` (`:core:gpx`), called last by `GpxExportValidator.validate`:

* It computes a **provable minimum** size of the document with counters only (nothing is serialized or
  allocated) and refuses with `TOO_LARGE` only when that minimum is **greater than** 32 MiB. The exact
  check on the real bytes is unchanged and still runs after serialization.
* What the minimum counts, from `export.rs`: the fixed header, footer and element lines exactly; each
  coordinate as ≥ 9 characters (`{:.7}` always writes a digit, a point and 7 decimals); an elevation (only
  when finite, as the writer omits others) as ≥ 4 characters (`{:.2}`); a timestamp as exactly 24
  characters (`…ss.mmmZ`); name, description, author, keywords, place name and note as the UTF-8 size of
  what survives the writer's escaping (escaping only lengthens; dropped control characters and
  U+FFFE/U+FFFF count 0; a lone surrogate counts 0); one `<trkseg>`.
* Per point: 47 bytes minimum without elevation and time, 131 bytes with both (real output ≈ 135).
* Left out, so it can only under-count: extra `<trkseg>` for pauses, place symbols and the OSM link beyond
  its fixed part, the fallback name of a nameless place, the photograph name and symbol, digits beyond the
  minimum.
* Sums and products use `Math.addExact` / `multiplyExact`; an overflow is a typed `TOO_LARGE`.
* It runs after the existing validation, so a malformed hike is still `INVALID_DATA`. Typed errors are
  preserved, nothing is truncated, the GPX format, the Rust writer and every limit are unchanged.
* No bytes-per-point threshold was invented: the constants are the lengths of the writer's literal text.

**What it catches.** Hikes whose points carry elevation **and** time (the normal recorded case) are
refused early from about 256,100 points. Hikes of bare points are never refused early at the point limit
(500,000 × 47 B = 23.5 MB < 32 MiB, and their real document, 24.5 MB, fits). Between the real limit (about
249,000 points with elevation and time) and the provable minimum (about 256,100) the hike is still
serialized and then refused by the exact check.

**Soundness against the real writer** (`GpxExportMemoryInstrumentedTest`, real Rust library): for seven
kinds of content (special/Unicode/control characters, no metadata, bare points, pauses, non-finite
elevation, coordinate/elevation/time extremes, places with OSM links plus photographs) the bound was below
the real size every time (bound vs real, bytes: 7,139/7,719; 6,862/7,322; 2,669/2,849; 5,869/6,504;
1,259/1,459; 2,059/2,429; 7,762/8,476).

**Measured** (emulator `openhikes_api35`, points with elevation and time unless noted; peaks sampled every
2 ms, so they are lower bounds; the track is built before the measurement and not counted):

| Points | Early rejection | Java peak | Native peak | Time | Result |
|---|---|---|---|---|---|
| 100,000 | no (valid) | 44 MiB | 44 MiB | 1.6 s | exported, 13,500,450 bytes |
| 250,000 | **no** (minimum 32.75 MB < 32 MiB; real 33,750,450 B) | 112 MiB | 110 MiB | 5.8 s | `TOO_LARGE` after serialization, nothing written |
| 500,000 | **yes** (minimum ≈ 65.5 MB) | 0 MiB | 0 MiB | 0.12 s | `TOO_LARGE`, serializer never called, nothing written |
| 500,000, no elevation/time | no (valid) | 2 MiB | 92 MiB | 4.8 s | exported, 24,500,450 bytes |

The same inputs **without** the pre-check (serializer called directly, then the size rule, as the old
path did):

| Points | Java peak | Native peak | Time | Result |
|---|---|---|---|---|
| 250,000 | 68 MiB | 110 MiB | 3.9 s | document of 33,750,450 B, refused as `TOO_LARGE` |
| 500,000 | 21 MiB | 220 MiB | 8.9 s | `OutOfMemoryError` turning the 67.5 MB result into a Kotlin `String` (this emulator's Java heap limit is 192 MiB); `GpxExporter` maps that to `TOO_LARGE` |

At 500,000 points with elevation and time the serialization and the ≈220 MiB native allocation are
therefore avoided (measured). The 250,000-point case is **not** improved. The earlier "84 MiB Java" figure
in §11 came from a run that also built and mapped the track, so it is not comparable one to one with the
direct figures here. Loading the route from Room (the Java-heap cost of holding the track) still happens
before the check.

**Remaining limitations.** (1) A hike between the real limit and the provable minimum (about 249,000–
256,100 points with elevation and time) is still serialized before it is refused; closing that gap would
need an estimate (not done, by decision) or a Rust-side output limit or streaming (out of scope). (2) Valid
hikes near the point limit with few attributes still cost ≈ 90 MiB native. (3) The writer still builds one
in-memory `String` and the chain still holds 3–4 copies of the document. (4) The Kotlin constants mirror
`export.rs`; if the writer's format changes, the instrumented soundness test is what reveals a bound that
has become too high. (5) Emulator measurements only.


## 12. CI readiness (`.github/workflows/android-ci.yml` read only; **no workflow was changed**)

Today the Android CI (Ubuntu) runs `:core:model:test :core:rust-core:test`, `assembleDebug`,
`:app:assembleDebugAndroidTest`, an APK ABI check, and in the `rust-core` job `cargo fmt/clippy/test` +
fuzz replay + a 4-ABI native build. It does **not** run `:core:gpx:test`, `:app:testDebugUnitTest`, or any
instrumented test.

Smallest proposed changes (for later authorization):

1. In the *Run Core Model & Rust Tests* step add `:core:gpx:test` (about 216 JVM tests; runs the 5
   symlink tests on Linux that are skipped here) and `:app:testDebugUnitTest`.
2. Nothing for the new Rust tests: `cargo test --locked --workspace` already picks up
   `export_roundtrip_fixtures` and `export_memory` (the latter allocates ≈100–200 MB for a moment). The new
   files pass `cargo fmt --check` and `cargo clippy --all-targets -D warnings` locally (gnu toolchain).
3. Check that the host `openhikes_ffi` library exists for `:core:rust-core:test`; otherwise the Rust-backed
   Kotlin writer tests **skip** instead of failing. Here they ran (`27` tests).
4. Optional emulator job (e.g. `reactivecircus/android-emulator-runner`, API 34/35 x86_64) running
   `:core:rust-core:connectedDebugAndroidTest`, `:core:database:connectedDebugAndroidTest` and
   `:app:connectedDebugAndroidTest` (≈7 min locally). These are the tests that exercise FileProvider,
   symlinks, the shell-UID checks and the Compose UI. Not feasible without a hardware-accelerated runner.

## 13. Test results

Windows host, JDK 17, `OPENHIKES_RUST_TOOLCHAIN=stable-x86_64-pc-windows-gnu`, `OPENHIKES_RUST_ABIS=x86_64`,
emulator API 35. Running connected tests uninstalls the app and wipes its data.

| Command | Result |
|---|---|
| `:core:gpx:test` | **216 tests, 0 failures, 5 skipped** (symlink tests; need elevation on Windows). After §11.1: **231 tests (+15 `GpxExportSizeBoundTest`), 0 failures, 5 skipped** |
| `:core:model:test` / `:core:rust-core:testDebugUnitTest` | 20 / 27 tests, 0 failures |
| `:app:testDebugUnitTest` | no unit tests in this module |
| `cargo test --workspace` (gnu) | **252 passed, 0 failed** (243 before + 7 round-trip tests + 2 memory tests); the memory tests also pass with `--release` |
| `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -D warnings` | clean |
| `:core:rust-core:connectedDebugAndroidTest` | **53 tests, 0 failures** (51 + 2 new memory tests). After §11.1: **58 tests, 0 failures** (the memory class now has 7) |
| `:core:database:connectedDebugAndroidTest` | **46 tests, 0 failures** (re-run after §11.1: 46, 0 failures) |
| After §11.1: `cargo test --workspace` (gnu) | 252 passed, 0 failed (Rust unchanged) |
| After §11.1: `:app:connectedDebugAndroidTest` | **163 tests, 0 failures** (export, sharing and GPX import UI/regression tests included; the earlier intermittent import-UI timeout did not recur) |
| After §11.1: `:core:model:test`, `:core:rust-core:testDebugUnitTest` | 20 and 27 tests, 0 failures |
| `:app:connectedDebugAndroidTest` | 163 tests after the final library-card layout fix: 161 pass, 1 skipped (an assumption-gated test), 1 timeout in `GpxImportUiInstrumentedTest.aViewedFileThatIsNotGpxIsRefusedByTheRustParserWhateverItsMimeType` (a 30 s `waitUntil` under full-suite load). The same test passed in the earlier full run (163/163, 0 failures) and the whole class passes when re-run alone (30/30, 0 failures). The test and the code it covers were not changed in this step, so it is recorded as an intermittent timing flake, not a regression. It is not fixed here. |
| `lintDebug` (all modules) | 0 errors; no finding in a new or edited file |
| `:app:assembleDebug`, `:app:assembleDebugAndroidTest` | success |

New tests in this step:

* **Retention** (`GpxRetentionTest` 8; staging policy tests; `GpxSharePolicyInstrumentedTest`): default 1 h,
  each of 2/4/8 h, unsupported values rejected, invalid stored values healed, expiry timestamps,
  persistence on disk, a restarted staging object, per-share stamps.
* **Capacity** (`GpxShareStagingPolicyTest` 29): 50-file limit exact and +1, 256 MiB exact and +1,
  expired removed first, active kept, device storage insufficient, 20- and 120-thread concurrency;
  a real 50-file limit through the real app (`SHARE_CACHE_FULL`) and real-device free space.
* **Manual cleanup**: eligible removed, active kept, unrelated/permanent/sibling kept, deletion failure
  counted and retried (JVM + device + Compose UI).
* **Security**: traversal, 4 device symlink tests, FileProvider symlink escape, the shell-UID bare-root
  probe, read-only grants (existing).
* **UI** (`PrivacyStorageUiInstrumentedTest` 6, on the real `MainActivity`): four radio choices and
  default, persistence, no limits shown, usage, confirm/cancel, result text.
* **Round trip / memory** (Rust 7 + 2, `GpxExportMemoryInstrumentedTest` 2).
* **Regression**: the existing GPX import, GPX export, GPX sharing, recording, MapLibre startup
  and Room tests are part of the `:app` run above and passed unchanged (the library card layout was
  restored so the existing tests keep working).

## 14. Remaining verification gaps

* Emulator only (API 35, x86_64): no physical device, no OEM skin, no other API level, no arm64/armv7
  native build, no MSVC toolchain, no Linux host (JVM symlink tests skipped).
* No real third-party receiving app; receivers were the shell UID and a test receiver in another UID.
* Bare-root `getType` behaviour verified on API 35 only (§10.3).
* Memory numbers are sampled on an emulator; no low-memory device; a hike between the real size limit and the
  provable minimum is still refused only after serialization (§11.1).
* TalkBack, large font, dark theme and tablet layout of the new dialog were not tested.
* CI changes in §12 are proposals; nothing was run in GitHub Actions.
* Cleanup depends on the app being opened; a receiver reading after expiry or a manual clear may lose the file.

## 15. Commit readiness

* Nothing was committed, pushed, merged or opened as a PR. `AGENTS.md`, `.bob/`, Swift sources and the
  GitHub workflows were not modified. Rust GPX algorithms were not rewritten (two test files were added).
* Files changed or added in this step: `GpxRetention.kt`, `GpxShareStaging.kt`, `GpxShareCoordinator.kt`,
  `GpxExportFailure.kt` (`:core:gpx`); `SharedPreferencesGpxRetentionStore.kt`, `OpenHikesApplication.kt`,
  `MainActivity.kt` (`:app`); `TemporaryGpxSharingDialog.kt`, `LibraryScreen.kt` (`:feature:library`);
  tests listed in §13; `export_roundtrip_fixtures.rs`, `export_memory.rs`; this document and notes in
  `STEP_15B3_GPX_SHARING_VERIFICATION.md`.
* §11.1 (memory safeguard) added: `GpxExportSizeBound.kt` and `GpxExportSizeBoundTest.kt` (new, `:core:gpx`),
  `GpxExportValidator.kt` (one call), `GpxExportMemoryInstrumentedTest.kt` (extended, `:core:rust-core`) and
  this document. No Rust, Swift, workflow, `AGENTS.md` or `.bob/` file was touched; nothing was committed.

* Verdict and open items: see the final report. The open items that are *not* blockers for committing to
  the feature branch are the physical-device, older-API and CI items above; the late `TOO_LARGE` memory
  behaviour (§11) is a documented limitation to decide on before release.
