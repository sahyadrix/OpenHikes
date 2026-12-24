# OpenHikes Android Port: CI/CD Documentation

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Authoritative GitHub Actions CI/CD specification for Steps 13–14C |
| **Last Reconciled** | 2026-12-24 |

---

## 1. Overview of Workflows

The Android port introduces three dedicated GitHub Actions workflows located in `.github/workflows/`:

```
.github/workflows/
  android-ci.yml      # Main gating CI: builds Rust core, Kotlin modules, APK, and unit tests
  rust-fuzz.yml       # Scheduled & manual libFuzzer coverage-guided fuzzing (3 targets)
  swift-parity.yml    # Cross-platform numerical parity comparison against Swift iOS output
```

In addition, the legacy iOS workflow (`.github/workflows/ci.yml`) runs for Swift code.

---

## 2. Workflows & Trigger Matrix

| Workflow | File | Triggers | Runner | Concurrency & Cancel |
|---|---|---|---|---|
| **Android CI** | `android-ci.yml` | • Push to `main`, `feature/**`<br>• Pull Request to `main`<br>• `workflow_dispatch` (Manual) | `ubuntu-latest` | `group: ${{ github.workflow }}-${{ github.ref }}`, `cancel-in-progress: true` |
| **Rust Core Fuzzing** | `rust-fuzz.yml` | • `schedule` (Weekly: `0 3 * * 0`)<br>• `workflow_dispatch` (Manual with `seconds` input) | `ubuntu-latest` | Matrix per target (`fail-fast: false`) |
| **Swift Parity** | `swift-parity.yml` | • `workflow_dispatch` (Manual only) | • `macos-26` (Swift dump)<br>• `ubuntu-latest` (Rust compare) | Sequential 2-job pipeline |

> **Note on Scheduled Fuzzing**: GitHub Actions only evaluates `schedule` (cron) triggers from the repository's **default branch** (`main`). On feature branches, fuzzing must be triggered via `workflow_dispatch`.

---

## 3. Workflow Details: Android CI (`android-ci.yml`)

The primary CI pipeline runs on every push and PR, consisting of two parallel jobs:

### Job 1: `build-and-test` (Android Build & Unit Tests)
- **Environment**: `ubuntu-latest`, JDK 17 (Eclipse Temurin), Gradle 8.11.1 wrapper.
- **Steps**:
  1. Installs pinned Rust toolchain (1.100.1) and Android NDK `26.1.10909125`.
  2. Runs Kotlin unit tests: `./gradlew :core:model:test :core:rust-core:test --stacktrace`.
  3. Builds debug APK: `./gradlew assembleDebug --stacktrace`.
  4. Assembles instrumented test APK: `./gradlew :app:assembleDebugAndroidTest --stacktrace` (validates test compilation without a device).
  5. **ABI Verification Check**: Unzips `app-debug.apk` and asserts that `libopenhikes_ffi.so` and `libjnidispatch.so` are present for all four ABIs (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).
  6. Uploads `openhikes-debug-apk` artifact.

### Job 2: `rust-core` (Rust Core Test, Lint & Standalone Build)
- **Environment**: `ubuntu-latest`, Cargo caching enabled.
- **Steps**:
  1. Installs pinned Rust toolchain (`rustup show active-toolchain`).
  2. Runs formatting check: `cargo fmt --all --check`.
  3. Runs strict linter: `cargo clippy --locked --workspace --all-targets -- -D warnings`.
  4. Runs unit, integration, and property tests: `cargo test --locked --workspace`.
  5. Replays fuzzing corpus (25 cases): `cargo test --locked --no-default-features --release` (in `fuzz/`).
  6. Installs NDK `26.1.10909125` and compiles native libraries and UniFFI Kotlin bindings via `bash ./scripts/build-android.sh`.
  7. Uploads `openhikes-ffi` artifact.

---

## 4. Workflow Details: Rust Core Fuzzing (`rust-fuzz.yml`)

- **Purpose**: Bounded coverage-guided fuzzing of untrusted input using `libFuzzer` and `cargo-fuzz`.
- **Target Matrix**:
  - `gpx_parse`: Hostile XML, unbounded tags, deeply nested elements, coordinate overflow.
  - `match_trace`: Trail matching, OSM graph routing, and boundary fixes.
  - `numeric_surface`: Coordinate validation, decimation, RDP simplification, Mercator projection.
- **Execution**: Installs `nightly` Rust toolchain and `cargo-fuzz`, running each target for `$SECONDS_PER_TARGET` (default 300 seconds) with memory cap (`-rss_limit_mb=2048`) and timeout (`-timeout=10`).
- **Artifacts**: Uploads `fuzz-<target>` (logs and reproduction crash inputs) with 30-day retention.

---

## 5. Workflow Details: Swift Parity (`swift-parity.yml`)

- **Purpose**: Verifies that the Rust core produces numerically identical outputs to the upstream Swift implementation.
- **Two-Stage Pipeline**:
  1. **`swift-dump` (macOS 26 runner)**:
     - Boots iOS simulator runtime (iPhone 17 Pro / iOS 26.5).
     - Copies `ParityDumpTests.swift` into `OpenHikesTests/Hikes/`.
     - Executes `xcodebuild test ... -only-testing:'OpenHikesTests/ParityDumpTests/dump()'`.
     - Dumps `swift.json` containing ground-truth geodesic and matching results across 15+ GPX fixtures.
     - Uploads `swift-parity-golden` artifact (14-day retention).
  2. **`compare` (Linux runner)**:
     - Downloads `swift.json`.
     - Runs `cargo test --locked -p openhikes-core --test parity_golden`.
     - Asserts maximum relative deviation thresholds (e.g. `< 1e-6`).

---

## 6. Artifact Retention Reference

| Artifact Name | Produced By | File Contents | Retention |
|---|---|---|---|
| `openhikes-debug-apk` | `android-ci.yml` (`build-and-test`) | `app-debug.apk` (packaged with all 4 ABI `.so` files) | Default (90 days) |
| `openhikes-ffi` | `android-ci.yml` (`rust-core`) | `target/android/` (compiled `.so` files and `openhikes_ffi.kt`) | Default (90 days) |
| `gradle-reports` | `android-ci.yml` (on failure only) | `build/reports`, `build/test-results` | Default (90 days) |
| `fuzz-<target>` | `rust-fuzz.yml` | `artifacts/` (crash inputs) and `fuzz-<target>.log` | 30 days |
| `swift-parity-golden` | `swift-parity.yml` (`swift-dump`) | `swift.json` ground-truth golden file | 14 days |
| `swift-parity-log` | `swift-parity.yml` (`compare`) | `parity.log` comparison report | 14 days |

---

## 7. Current CI Coverage Gaps & Limitations

| Gap | Description | Impact |
|---|---|---|
| **No Android Emulator in CI** | CI compiles instrumented tests (`:app:assembleDebugAndroidTest`) but does not boot an AVD to execute them. | MapLibre, Room, and LocationService instrumentation must be validated locally. |
| **Partial JVM Unit Test Execution** | `android-ci.yml` runs `:core:model:test :core:rust-core:test` (30 tests), omitting `:core:location:test` (31 tests). | `:core:location:test` must be verified in local test runs. |
| **No Android Lint in CI** | `lintDebug` is not executed in the CI workflow. | Static analysis relies on Kotlin compiler warnings and local inspection. |
| **No Cargo Security Scans in CI** | `cargo audit` and `cargo deny` are not run automatically in CI. | Dependency security audits are performed locally. |
| **Side Effect on iOS CI** | `Scripts/ci-changed-code.sh` lacks an `android/` rule, so pull requests modifying `android/` trigger full iOS CI jobs. | Workaround: iOS CI completes or can be filtered once path rules are added. |
| **Swift Parity Runner Constraint** | `swift-parity.yml` requires an available `macos-26` runner with Xcode 26.6, which has historically experienced runner queue timeouts. | Parity workflow is manual-only and currently deferred. |

---

## 8. Workflow Troubleshooting

| Error | Cause | Fix |
|---|---|---|
| `missing <abi>` during APK ABI check | Rust build script failed to compile `.so` for one or more architectures. | Check NDK installation and ensure `build-android.sh` completes for `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`. |
| `cargo clippy` failure in CI | Unused import or style warning in native code. | Run `cargo clippy --locked --workspace --all-targets -- -D warnings` locally and resolve all warnings. |
| `swift.json was not read` in parity compare | Step 1 (`swift-dump`) failed to produce golden output. | Check Xcode test runner log in the `swift-dump` job. |
| Gradle build fails with OutOfMemoryError | Worker daemon memory limit exceeded. | GitHub runner has 7 GB RAM; avoid passing excessive `-Xmx` values in `gradle.properties`. |
