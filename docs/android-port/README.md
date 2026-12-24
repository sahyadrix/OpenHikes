# OpenHikes Android Port: Documentation Index

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` (unmerged work-in-progress branch) |
| **Status** | Central documentation hub and navigation index for the Android port |
| **Last Reconciled** | 2026-12-24 |

---

## 1. Android Port Overview

The OpenHikes Android port brings the core capabilities of the OpenHikes iOS hiking application to Android devices. It preserves the original project’s domain algorithms, offline-first design principles, and visual aesthetic using modern Android and cross-platform native engineering:

- **Jetpack Compose & Material 3 Expressive**: Modern declarative UI shell with custom `LiquidGlass` styling and adaptive layouts (`MapSheet` bottom sheet on compact screens, `MapSidePanel` two-pane row on expanded tablet/desktop displays).
- **AOSP LocationManager & Foreground Service**: High-precision GPS tracking with continuous ongoing notification (`LocationTrackingService`), operating using standard AOSP APIs without requiring Google Play Services for location updates. Full offline operation requires offline map data.
- **Room SQLite Database (v2)**: Local persistence with real-time checkpoints, unfinalized session crash recovery, and cascading data integrity.
- **Shared Rust Core (`openhikes-core`)**: Memory-safe, deterministic geographic math (geodesy, Mercator projections, RDP simplification, GPX parsing, spatial indexing, routing) linked via UniFFI and JNA with an automatic pure-Kotlin fallback on host JVMs.
- **MapLibre Native Android SDK**: High-framerate vector map rendering with gesture handling and camera state restoration.

> **Fork Provenance & Scope Notice**: This port is developed unofficially in the `sahyadrix/OpenHikes` fork on branch `feature/android-port`. It is not merged into upstream `main` and is not an official release.

---

## 2. Recommended Contributor Reading Order

For contributors, auditors, and maintainers, the documentation is structured hierarchically:

```
┌────────────────────────────────────────────────────────┐
│             docs/android-port/README.md                │
│                 (This Index & Hub)                     │
└───────────────────────────┬────────────────────────────┘
                            │
       ┌────────────────────┼────────────────────┐
       ▼                    ▼                    ▼
┌──────────────┐     ┌──────────────┐     ┌──────────────┐
│  MILESTONE_  │     │ DEVELOPER_   │     │ ARCHITECTURE │
│  STATUS.md   │     │  SETUP.md    │     │     .md      │
│Status & Proof│     │Tools & Builds│     │System Design │
└──────┬───────┘     └──────┬───────┘     └──────┬───────┘
       │                    │                    │
       ▼                    ▼                    ▼
┌──────────────┐     ┌──────────────┐     ┌──────────────┐
│   TESTING    │     │    CI.md     │     │   ROADMAP    │
│     .md      │     │  Workflows   │     │     .md      │
│Test Inventory│     │   & Gaps     │     │Candidate Steps│
└──────────────┘     └──────────────┘     └──────────────┘
```

---

## 3. Core Documentation Index

| Document | Purpose | Key Topics Covered |
|---|---|---|
| [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md) | Single Source of Truth for Status | Verified implementation status for Steps 13–14C, CI run IDs, commit SHAs, test counts, limitations. |
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | As-Built Technical Architecture | 10 Gradle modules, dependency graph, Room DB v2, Rust UniFFI/JNA bridge, sequence flows, lifecycle. |
| [`DEVELOPER_SETUP.md`](DEVELOPER_SETUP.md) | Contributor Setup Manual | Toolchains (JDK 17, Android SDK 35, NDK 26.1, Rust 1.100.1), Linux & Windows setup, AVD creation. |
| [`TESTING.md`](TESTING.md) | Testing Guide & Test Inventory | 61 JVM unit tests, 232 Rust tests, 71 instrumentation tests, Room migration tests, 16 KB page checks. |
| [`CI.md`](CI.md) | GitHub Actions CI/CD Reference | `android-ci.yml`, `rust-fuzz.yml`, `swift-parity.yml`, triggers, runners, artifacts, coverage gaps. |
| [`ROADMAP.md`](ROADMAP.md) | Development Roadmap | Completed milestones, deferred verification, 12 candidate milestones (Steps 14D–24), release gating. |
| [`feature-parity-matrix.md`](feature-parity-matrix.md) | Feature Parity Status Matrix | 16 feature domains categorized by `COMPLETE`, `PARTIAL`, `CORE ONLY`, and `NOT STARTED`. |
| [`feature-parity-checklist.md`](feature-parity-checklist.md) | Feature Verification Checklist | Granular component verification checklist with code presence, app wiring, and test evidence. |
| [`feature-inventory.md`](feature-inventory.md) | Granular Feature Breakdown | Cross-reference of original Swift files, Android Kotlin sources, Rust modules, and tests. |
| [`AGENTS_RECONCILIATION.md`](AGENTS_RECONCILIATION.md) | Contributor Guide Reconciliation | Record of Finding A-01 resolution, restoring authoritative 1,944-line `AGENTS.md` and ignoring `.bob/`. |
| [`REPOSITORY_DOCUMENTATION_AUDIT.md`](REPOSITORY_DOCUMENTATION_AUDIT.md) | Repository Gap Audit | 40 audit findings categorized across Groups A (pre-Step 15), B (pre-release), C, and D. |

---

## 4. Current Implementation Status Summary

| Step | Milestone | Implementation | Runtime Verification | CI Build Status |
|---|---|---|---|---|
| **Step 13** | Rust Core & UniFFI Bindings | **COMPLETE** | 232 unit/integration tests passed locally | Clean Linux CI build (`rust-core` job) |
| **Step 14A** | MapLibre Startup & Camera State | **COMPLETE** | 9/9 instrumented tests passed | Clean Linux CI build |
| **Step 14B** | Rust Core Integration into App | **COMPLETE** | 35/35 instrumented tests passed | Clean Linux CI build |
| **Step 14C** | GPS Recording, Service & Room v2 | **COMPLETE** | 23/23 app tests, 7/7 Room tests | Clean Linux CI build |

> **Verification Definition**: "CONDITIONALLY ACCEPTED" means verified on local x86_64 emulators (`openhikes_api35` / Android 15) and by clean Linux CI builds. Physical device field validation, arm64 hardware execution, and real GPS receiver testing remain open release gates. See [`MILESTONE_STATUS.md`](MILESTONE_STATUS.md) for full details.

---

## 5. Architecture Documentation

The Android port architecture is thoroughly detailed in [`ARCHITECTURE.md`](ARCHITECTURE.md):
- **10-Module Gradle Graph**: Strict separation of `:app`, `:feature:*` (`:map`, `:recorder`, `:library`), `:core:*` (`:model`, `:database`, `:location`, `:rust-core`, `:designsystem`), and `:wear-companion`.
- **Rust Core & UniFFI / JNA Bridge**: Direct C-ABI invocations via JNA with dynamic library loading and pure-Kotlin fallbacks.
- **Room SQLite Architecture (v2)**: Reactive data access with Kotlin `StateFlow`, atomic write checkpoints during recording, and automatic session restoration.
- **State Machines & Concurrency**: Coroutine-based `RecordingController` with mutex serialization (`Mutex.withLock`) ensuring race-free location ingestion.

---

## 6. Developer Setup

The complete development environment configuration is documented in [`DEVELOPER_SETUP.md`](DEVELOPER_SETUP.md):
- **Required Toolchains**: JDK 17, Android SDK Platform API 35, Android NDK `26.1.10909125`, Rust 1.100.1, CMake 3.22.1.
- **IDE Recommendations**: Android Studio Ladybug (2024.2.1+) with Gradle JDK set to JDK 17.
- **Environment Variables**: `ANDROID_HOME`, `ANDROID_NDK_HOME`, `CARGO_HOME`.
- **AVD Configuration**: Android 15 (API 35) Google Play x86_64 system image.

---

## 7. Testing Guide

The port testing strategy is documented in [`TESTING.md`](TESTING.md):
- **Rust Unit & Property Tests**: 232 tests covering geodesy, Mercator math, GPX parsing/writing, spatial indexing, simplification, and route profiling.
- **Host-JVM Unit Tests**: 61 Kotlin tests across `:core:model`, `:core:rust-core`, and `:core:location`.
- **Android Instrumentation Tests**: 71 instrumented tests verifying MapLibre lifecycle, Room migrations, and simulated GPS recording.
- **Continuous Fuzzing**: libFuzzer targets (`fuzz_gpx_parser`, `fuzz_simplification`, `fuzz_spatial_index`) run in CI via `rust-fuzz.yml`.

---

## 8. CI/CD Guide

Continuous integration workflows are documented in [`CI.md`](CI.md):
- **`android-ci.yml`**: Validates Rust toolchain, runs Kotlin unit tests, compiles debug APK, and verifies native `.so` ABI packaging (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).
- **`rust-fuzz.yml`**: Scheduled weekly and on-demand fuzzing runs.
- **`swift-parity.yml`**: Multi-job cross-platform numerical parity pipeline comparing Swift iOS outputs against Rust core calculations.

---

## 9. Feature-Parity Matrix and Checklist

- **Matrix**: [`feature-parity-matrix.md`](feature-parity-matrix.md) provides high-level domain tracking across 16 capability areas.
- **Checklist**: [`feature-parity-checklist.md`](feature-parity-checklist.md) provides a component-level breakdown detailing code presence, production wiring status, and test verification.
- **Inventory**: [`feature-inventory.md`](feature-inventory.md) maps original Swift source files to Kotlin and Rust counterparts.

---

## 10. Known Limitations

1. **Map Tile Source**: The map currently loads MapLibre’s public vector tile demo style (`https://demotiles.maplibre.org/style.json`) over the network. Offline country archives and local tile storage are not yet implemented.
2. **Location Provider**: Android location recording uses AOSP `LocationManager` and does not require Google Play Services for location updates. Full offline functionality requires offline maps, which are planned for future milestones.
3. **Rust Core App Surface**: In the running UI, the application calls Rust for distance calculations (`GeoEngine.calculateDistance` / `calculateLegDistance`). GPX parsing, spatial indexing, routing, and watch tracking are fully tested in Rust but await Kotlin UI wiring.
4. **Physical Device Validation**: Outdoor field recording on physical hardware (Pixel, Samsung, Xiaomi) and OEM battery management verification are deferred to release validation.
5. **Swift Parity Execution**: Cross-platform numerical comparison against `swift.json` via `swift-parity.yml` is deferred pending an assigned `macos-26` runner.

---

## 11. Privacy and Licensing Work Pending

Prior to any public release or distribution, several governance items documented in [`REPOSITORY_DOCUMENTATION_AUDIT.md`](REPOSITORY_DOCUMENTATION_AUDIT.md) must be completed:
- **Privacy Policy & Local Data Storage**: Documenting Room SQLite local persistence, `android:allowBackup` policy, and network tile requests.
- **FOSS Third-Party Notices**: Compiling third-party license notices for MapLibre Native, JNA, AndroidX, and Rust crates (`MPL-2.0`, `Apache-2.0`, `MIT`).
- **Production Map Style Terms & Attribution**: Securing production vector map tile sources and displaying on-screen OpenStreetMap / contributor attributions.
- **Release Signing & R8 Rules**: Configuring release keystores, ProGuard/R8 keep rules for JNA/UniFFI, and reproducible build pipelines.

---

## 12. Contribution Guidance

- **Branch Rules**: All Android port work is staged on `feature/android-port`. The iOS/watchOS codebase on `main` remains untouched.
- **Coding Conventions**: Follow Kotlin coding standards, strict 4-space indentation, American English naming conventions, and typographic apostrophes (`’` / `\u{2019}`) in user-visible text.
- **Pre-PR Checklist**:
  1. Execute host-JVM tests: `cd android && ./gradlew test`
  2. Execute Rust workspace tests: `cd android/core/rust-core/native && cargo test --locked`
  3. Verify code style and lint: `./gradlew lint` (where configured)
  4. Ensure no hardcoded secrets or personal identifiers are committed.
