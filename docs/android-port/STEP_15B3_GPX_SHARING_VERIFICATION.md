# Step 15B.3 — Secure GPX sharing (FileProvider + Android Sharesheet)

Branch `feature/android-port`. Everything in Steps 15B.1, 15B.2 and 15B.3 is uncommitted.
Scope: share one hike's GPX through the standard Android Sharesheet. Nothing else was started
(no multi-hike sharing, no Hike Detail navigation, no offline maps, routing UI, Wear OS or sync).

**Status: COMPLETE for the criteria in the task, on an emulator only.** See §8 for what that does and
does not prove.

## 0. Reuse of the existing pipeline

There is still exactly one GPX serializer: the Rust writer behind `RustGpxExporter`. Sharing re-uses
`GpxExportController` (single-flight, cancellable), `GpxExporter`, `RoomGpxExportSource`,
`DocumentGpxSink` and `GpxExportFileName` unchanged. The only new seam is a *sink*: instead of writing to
a `CreateDocument` URI, `StagedGpxSink` writes to a freshly reserved file in the private cache.

| Piece | Where |
|---|---|
| Staging directory, filename safety, purge | `:core:gpx` `GpxShareStaging.kt` |
| `StagedGpxSink`, `GpxShareCoordinator` (share state, one-shot hand-off) | `:core:gpx` `GpxShareCoordinator.kt` |
| `GpxExportFailure.SHARE_STAGING_FAILED` | `:core:gpx` `GpxExportFailure.kt` (one enum value added) |
| FileProvider, paths XML | `:app` `AndroidManifest.xml`, `res/xml/gpx_share_paths.xml` |
| Intent building / launching | `:app` `GpxShareIntents.kt` |
| Start-up purge, coordinator instance | `OpenHikesApplication.kt` |
| Share launch on STARTED, toasts, SAF export routed through the same coordinator | `MainActivity.kt` |
| "Share GPX" button and share-specific wording | `:feature:library` `LibraryScreen.kt` |

## 1. FileProvider configuration

```xml
<provider
    android:name="androidx.core.content.FileProvider"
    android:authorities="${applicationId}.gpxfileprovider"
    android:exported="false"
    android:grantUriPermissions="true">
    <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/gpx_share_paths" />
</provider>
```

```xml
<paths>
    <cache-path name="gpx_exports" path="gpx-exports/" />
</paths>
```

* `exported=false`, `grantUriPermissions=true`; no `readPermission`/`writePermission`, so the only way in
  for another app is a per-URI grant.
* Authority `app.openhikes.gpxfileprovider` (application id + fixed suffix). It is distinct from the
  existing `app.openhikes.androidx-startup`; a test asserts it is unique among every provider of the app
  and of the test APK.
* The only exposed root is `cacheDir/gpx-exports/`. There is no `files-path`, `external-path`,
  `root-path` or whole-`cache-path` entry, so Room databases (`databases/`), `files/`, `shared_prefs/`
  and the rest of the cache cannot be turned into a URI.
* Only `content://` URIs are produced (`FileProvider.getUriForFile`); `file://` is never used.
* No storage permission was added. The manifest's pre-existing permissions are unchanged
  (location, foreground service, notifications, `INTERNET` for map tiles, `WAKE_LOCK`).

## 2. Temporary storage design

`cacheDir/gpx-exports/<random UUID>/<user-facing name>.gpx`, one directory per share operation.

* **Unique:** a random UUID directory per share, so two shares of the same hike never collide.
* **Deterministic user-facing name:** the leaf name is the existing `GpxExportFileName`
  (`<hike name>-<date>.gpx`), so the receiver shows the same name the SAF export would.
* **Path-traversal safe:** the leaf name must not contain `/`, `\`, `..`, control characters or `:`,
  must end in `.gpx` and be at most 255 UTF-8 bytes; the resulting canonical path must be inside the
  staging root (checked again after creation).
* **Write path:** `DocumentGpxSink` (existing, chunked, cancellable) writes the bytes the Rust writer
  produced as UTF-8. Streams are closed in `use`.
* **Failure handling:** on any write failure, or on cancel, the share directory is deleted, so no
  incomplete file remains, and the failure is reported as `SHARE_STAGING_FAILED` (an actionable message
  in the Library card). Cancelling a share mid-export deletes the partial file.
* **Privacy:** nothing in the new code logs coordinates, file names or paths. On the device the
  directory is `drwx--S---` and the file `-rw-------`, owned by the app's UID (checked with `ls -l`).
* No public or external storage is touched; the file is reachable by other apps only through the
  provider and a grant.

## 3. Cleanup policy

> **Superseded by Step 15B final** (`STEP_15B_FINAL_VERIFICATION.md` §6–§8). The text below records what
> 15B.3 shipped and verified at the time. Since then: the TTL is a user preference of 1, 2, 4 or 8 hours
> (default 1 hour), stamped on each share directory when it is created; there is a fixed cap of 50 staged
> files and 256 MiB; manual cleanup exists; and the symlink behaviour is verified on a device (§7 note).
> The share directory is no longer named by a bare UUID but `s<createdAtMs>-<hours>-<id>`.

* **TTL:** a share directory older than **1 hour** (`GpxShareStaging.DEFAULT_TTL_MS`) is deleted.
* **When:** at app start (`OpenHikesApplication.onCreate` → `purgeExpiredAsync()`, off the main thread)
  and at the start of each share. This is what handles process death and app relaunch: the purge works
  from what is on disk and the clock, not from in-memory state.
* **Active shares:** directories still held by a share in this process (between staging and the
  hand-off to the chooser) are never purged, even if their timestamps look old.
* **Scope:** only direct children of `gpx-exports/` are considered. Unrelated cache files and anything
  outside the directory are never touched (a test asserts an old unrelated cache file survives). User
  documents (SAF exports) are never in this directory.
* **Safety details:** symbolic links are removed, never followed; a modification time in the future is
  treated as expired (a bad clock cannot make files immortal); deletion failures are counted and retried
  on the next purge instead of being fatal.
* **Bounded growth:** every purge removes everything older than an hour, so the directory is bounded by
  *age*, not by *count*.
* **Limitations (deliberate, documented):**
  * Android gives the app **no callback** when a Sharesheet receiver finishes reading, so the file is
    not deleted on completion, and a receiver that is still reading after one hour (for example a
    slow upload that was started late) may lose the file. One hour is a trade-off, not a guarantee.
  * Because it is age-based, someone who shares thousands of hikes within one hour keeps those files for
    that hour; there is no entry-count cap.
  * A purge only happens when the app runs. If the app is never opened again, the files stay until the
    system clears the cache or the app is uninstalled (the cache is private and not world-readable).

## 4. Sharesheet integration

`GpxShareIntents`:

* `Intent.ACTION_SEND`, type `application/gpx+xml`, `EXTRA_STREAM` = the FileProvider URI, plus
  `ClipData` (so the grant reaches the receiver on every supported API level).
* `FLAG_GRANT_READ_URI_PERMISSION` only. No write, persistable or prefix grants (tests assert each
  flag is absent on both the inner intent and the chooser).
* Wrapped in `Intent.createChooser`; the file name is the URI's leaf (the provider also reports it as
  `DISPLAY_NAME` with the byte size). No `EXTRA_TEXT`; the only extra is the stream.
* `EXTRA_EXCLUDE_COMPONENTS` removes OpenHikes' own `MainActivity` (the GPX importer) from the chooser
  where the system honours it.
* `ActivityNotFoundException` → `NO_RECIPIENT` (toast: nothing can receive a GPX file);
  any other launch refusal or a file outside the provider paths → `FAILED`. Neither throws.
* No Google Play Services dependency; only platform and AndroidX Core (`FileProvider`).
* **Re-creation:** the staged file is handed to the Activity once (`take()` is atomic), and the launch
  waits for the Activity to be STARTED. A rotation or recreation therefore yields exactly one chooser
  (tested). Cancelling the chooser simply leaves the file for the TTL purge; there is nothing to
  roll back.
* **A launched chooser is not a delivered file.** `GpxShareOutcome.CHOOSER_OPENED` means "the chooser was
  opened". The app does not and cannot say that any receiver imported, saved or even opened the GPX.

### Library UI

Each hike row has **Share GPX** next to the existing **Export GPX…** (recorded and imported hikes
alike, tag `LibraryTestTags.shareButton(id)`). Share and Export use the same export state, so a second
export or share cannot start while one is in flight (single-flight controller). During preparation the
card reads "Preparing GPX file to share…" with Cancel; failures show the reason; cancel shows
"Share cancelled / No GPX file was shared." There is no success card on completion because the chooser
itself is the feedback. The non-share wording ("Writing GPX file…") and the existing Export GPX…, GPX
import and recording flows are unchanged. Glass styling is the existing library card/button styling.

## 5. Security checks

| Check | Evidence |
|---|---|
| Provider not exported | `PackageManager.resolveContentProvider`: `exported=false` (instrumented test); merged manifest |
| Read-only grants | Intent flags asserted; shell UID with a read grant can read, but `content write` and `content delete` are refused and the file is unchanged; the manual receiver's write/delete were refused with `SecurityException` |
| No grant, no access | Shell UID without a grant: `SecurityException`, no bytes |
| A grant is per-URI | A grant for share A does not open share B's file |
| Only intended paths exposed | `uriFor` throws `IllegalArgumentException` for files in the rest of the cache, `files/`, the Room database, `shared_prefs`, `gpx-exports-evil/`, `../` escapes and the external cache |
| Path traversal / crafted URIs | `…/gpx_exports/../../databases/openhikes.db` (plain and percent-encoded), `/databases/…`, `/cache/…`, and the root URI: nothing is opened under the app's own UID; another UID (shell) is refused every one with `SecurityException` |
| No Room database access | The crafted URIs above, with `openhikes.db` present on the device |
| Cleanup is safe | Tests for expiry, recent kept, unrelated kept, active kept, restart, symlink (JVM, see §7) |
| No broad storage permission | Instrumented test asserts no `READ/WRITE/MANAGE_EXTERNAL_STORAGE` or `READ_MEDIA_IMAGES`; manifest grep |
| No GPX coordinates in logs | `grep Log\.` over the new code finds nothing; the only `Log` calls in touched files are the pre-existing Rust/MapLibre init messages. Logcat of the manual run contains no coordinates (the test receiver logs only byte counts and exception class names) |
| No network upload | No networking code in the new files; the receiver is chosen by the user in the system chooser |
| Backup | The cache directory is not part of Android Auto Backup, so staged GPX files are not backed up (`allowBackup="true"` is pre-existing and unchanged) |

This is a code and runtime review of this feature only. It is not a formal security audit or
certification.

An observation, not a vulnerability: with the bare provider root URI (`content://…/`) FileProvider
itself throws `StringIndexOutOfBoundsException`. ~~That is only reachable by the app's own UID, because
every other UID is refused by the provider's permission check first (verified with the shell UID).~~
**Corrected in Step 15B final (§10.3 of `STEP_15B_FINAL_VERIFICATION.md`):** that statement held only
for a caller *without* any grant. A caller that holds a grant for any file of this authority can reach
`getType` on the bare root; the exception is thrown inside the provider, the app survives, nothing is
disclosed, and the caller just gets `null`.

## 6. Runtime verification (emulator `openhikes_api35`, API 35, x86_64, AOSP image without Google apps)

Done by hand with adb, `uiautomator dump` and screenshots, with a hike seeded straight into the app
database (4 points, synthetic coordinates) and the instrumentation APK installed as an ordinary app
to act as a **receiver in a separate UID** (`app.openhikes.test`, UID 10209; the app is UID 10208).

1. App launches; the world map renders. ✔
2. Library lists the seeded hike ("1 Hikes • 30:00 active"). ✔ The sheet must be dragged up first
   when it opens at its small detent; that is existing behaviour.
3. **Share GPX** and **Export GPX…** are both visible and accessible on the hike row. ✔
4. Tapping Share GPX ran the Rust serializer and staged
   `cache/gpx-exports/<uuid>/<name>.gpx`, 996 bytes, `-rw-------` in a `drwx--S---` directory. ✔
5. The staged file is valid XML (parses), GPX 1.1 with metadata, one `trk`/`trkseg`, 4 `trkpt` with
   `ele` and `time`, written by the Rust writer. ✔
6. The FileProvider URI resolved and the system `ChooserActivity` (`com.android.intentresolver`) started
   with a `content://` clip (no `file://`). ✔
7. The AOSP emulator image has no GPX app. The only target for `SEND application/gpx+xml` besides
   OpenHikes was the test receiver. The chooser listed only the test receiver and, having a single
   target, **auto-launched it**. This is also evidence that OpenHikes' own importer was excluded
   (`cmd package query-activities` lists both). A multi-target Sharesheet UI was therefore not
   screenshot on this image. ✔ (launch) / ✘ (visual multi-target list)
8. **Receiver consumption (separate UID):** the receiver was started with `action=SEND`,
   `type=application/gpx+xml`, read grant present, write grant absent, and logged
   `read bytes=996; write refused=SecurityException; delete refused=SecurityException`. The 996 bytes
   equal the staged file size. ✔ This is a *test* receiver; no real third-party app was used.
9. Start-up purge across a process restart: a share directory aged by about two days was removed by
   `force-stop` + relaunch while the share created minutes earlier was kept. ✔
10. `logcat`: no `FATAL EXCEPTION` and no `AndroidRuntime` errors during the manual run. The
    `SecurityException` lines from `DatabaseUtils` in the system log are the *refused* write/delete of
    the receiver, which is the intended result. ✔

The first manual receiver run read 0 bytes (`NoClassDefFoundError`): the test receiver used a Kotlin
stdlib function that the test APK's class loader does not have. That was a defect in the test receiver
(now plain `java.io`), not in the product; the second run produced the result in item 8.

The seeded hike, staged files and the receiver APK were removed from the emulator afterwards.

## 7. Test results

Windows/Rust workaround (as in 15B.2): `OPENHIKES_RUST_TOOLCHAIN=stable-x86_64-pc-windows-gnu`,
`OPENHIKES_RUST_ABIS=x86_64` (the MSVC toolchain and the arm ABIs are not built on this machine).

| Command | Result |
|---|---|
| `:core:gpx:test` | **179 tests, 0 failures, 1 skipped** (new: `GpxShareStagingTest` 16, `StagedGpxSinkTest` 7, `GpxShareCoordinatorTest` 16) |
| `:core:model:test`, `:core:rust-core:testDebugUnitTest` | 20 and 27 tests, 0 failures |
| `cargo +stable-x86_64-pc-windows-gnu test --workspace` (`core/rust-core/native`) | **243 passed, 0 failed** (166 + 15 + 13 + 3 + 24 + 14 + 8) |
| `:app:connectedDebugAndroidTest` (emulator) | **142 tests, 0 failures** (115 before this step + 27 new) |
| `:core:database:connectedDebugAndroidTest` (emulator) | 46 tests, 0 failures |
| `:core:rust-core:connectedDebugAndroidTest` (emulator) | 51 tests, 0 failures |
| `lintDebug` (all modules) | 0 errors; warnings are pre-existing, none in the new files |
| `:app:assembleDebug`, `:app:assembleDebugAndroidTest` | success |

The skipped test is `GpxShareStagingTest.aSymbolicLinkIsRemovedAndNeverFollowedOutOfTheDirectory`: it
needs symlink creation, which is not permitted without elevation on this Windows host. The symlink
behaviour is therefore **not exercised** in any run recorded here.

New instrumented tests (27, all on the real `MainActivity`, real Room, real Rust writer, real
`FileProvider`, real cache):

* `GpxShareFileProviderInstrumentedTest` (20): provider not exported / grants / dedicated authority /
  no read or write permission; authority uniqueness; no storage permissions; `content://` URIs, never
  `file://`; only the export directory is shareable (10 rejected locations); crafted URIs under the app's
  UID; crafted URIs from another UID (shell); no-grant refusal; read-only grant reads exact bytes,
  write/delete refused, revoke works; a grant does not cross files; provider `DISPLAY_NAME`/`SIZE`;
  chooser structure and flags; self-exclusion; no recipient; refused launch; stray file not launched;
  storage in private cache; real-cache expiry; active share kept; start-up purge via the
  application object.
* `GpxShareUiInstrumentedTest` (7): Share GPX is offered for an imported and for a recorded hike and
  opens the chooser with a read-only URI for the Rust-written file (chooser launch stubbed with
  Espresso Intents); no export card and the controller back to Idle once the chooser is open; a hike
  with no points shows an actionable error, opens no chooser and stages nothing; dismissing the error
  returns to Idle; recreating the Activity never opens the chooser twice; Export GPX… and the other
  library actions are still present. The progress/Cancel wording is covered at the coordinator level
  (JVM), not by a UI test.
* JVM: filename safety and traversal, unique directories, UTF-8, failure/cancel cleanup, TTL boundaries,
  active-share preservation, a fresh instance after "restart", unrelated files kept, deletion failures
  counted, one-shot `take()`, discard, single-flight, cancellation, and error mapping.
* Existing export tests (`GpxExportUiInstrumentedTest` 14, `GpxExportPipelineInstrumentedTest`,
  `ContentResolverGpxSinkInstrumentedTest`) and the GPX import and recording tests passed unchanged in
  the full `:app` run.

**How "another app" is tested.** Instrumentation runs in the app's own UID, so the test context cannot
stand in for a different app (an earlier attempt that did so proved nothing and was discarded). Where
another UID matters, the tests use the **shell UID (2000)** as a real second UID: the grant is made
exactly as a share intent makes it (`grantUriPermission` with the read flag) and `content read/write/delete`
is the receiver. These tests need API 31+ (`executeShellCommandRwe`) and are skipped below that.

## 8. Known limitations

* **Emulator only.** No physical device, no OEM skin (Samsung, Xiaomi, Oppo, …), no API level other than
  35. Sharesheet behaviour varies by device.
* **No real receiving app.** The image has no GPX app and no Google apps. Receiver behaviour was checked
  with a test receiver in another UID and the shell UID, not with Gmail, Drive, Komoot, Organic Maps, etc.
  A successful Sharesheet launch does not show that any real receiver imported the file.
* **Multi-target Sharesheet UI** was not seen because the image resolved to one target and
  auto-launched it.
* **Cleanup is age-based and best-effort** (§3): no completion callback, 1-hour trade-off, no entry
  cap, purge needs the app to run. *(Entry cap and retention choice: resolved in Step 15B final.)*
* **Symlink test skipped on Windows** (§7). Android's file API supports symlinks, but this test could
  not run here. *(Resolved in Step 15B final: the symlink cases run as on-device instrumented tests.)*
* **x86_64-only native build** with the GNU toolchain on this Windows machine; the arm64/armv7 native
  libraries and the MSVC toolchain were not built here, so this is not a clean full-matrix build.
* **CI:** the GitHub workflows were not touched or run. Per the earlier Step 15B inspection they do not
  run `:core:gpx:test` or the instrumented tests, so these tests run only locally.
* The deterministic file name is only as good as the existing `GpxExportFileName`; the seeded test hike
  had a 1970 date in its name because of the synthetic `created_at` I seeded, not because of a bug.

## 9. Remaining Step 15B work

* Run the share on a physical device and on at least one OEM skin, with a real GPX-capable receiver
  (and with a "save to Files"-type target), and record what each does.
* Decide whether the 1-hour TTL and the lack of an entry cap are acceptable after that testing.
  *(Decided and implemented in Step 15B final: selectable 1/2/4/8 h, default 1 h; 50 files / 256 MiB.)*
* Add the `:core:gpx` JVM tests and an instrumented smoke test to CI (not done: workflows are out of
  scope for this step).
* Run the skipped symlink test on a host where symlinks can be created (Linux/macOS CI).
* Re-run the Rust and Kotlin suites with the MSVC toolchain and the arm ABIs when available.
* Decide whether hike detail should also offer Share/Export once Hike Detail navigation exists
  (explicitly not part of 15B.3).
* Commit/push is pending authorization; nothing in Step 15B has been committed.
