# OpenHikes Android Port: Developer Setup Guide

| | |
|---|---|
| **Repository** | `sahyadrix/OpenHikes` (fork of `ZsomborRajki/OpenHikes`, remote `upstream`) |
| **Branch** | `feature/android-port` |
| **Status** | Authoritative developer setup and toolchain reference for Steps 13–14C |
| **Last Reconciled** | 2026-12-24 |

---

## 1. Required Development Tools

Building and running the OpenHikes Android port requires toolchains for both Android (Gradle/Kotlin/Java) and native Rust (Cargo/UniFFI/NDK).

| Tool | Pinned / Required Version | Source of Truth in Repository |
|---|---|---|
| **Java Development Kit (JDK)** | JDK 17 (Eclipse Temurin 17 or OpenJDK 17) | `android/app/build.gradle.kts` (`JavaVersion.VERSION_17`), `.github/workflows/android-ci.yml` |
| **Android Gradle Plugin (AGP)** | 8.7.3 | `android/gradle/libs.versions.toml` (`agp = "8.7.3"`) |
| **Gradle** | 8.11.1 | `android/gradle/wrapper/gradle-wrapper.properties` |
| **Kotlin** | 2.1.0 | `android/gradle/libs.versions.toml` (`kotlin = "2.1.0"`) |
| **Kotlin Symbol Processing (KSP)** | 2.1.0-1.0.29 | `android/gradle/libs.versions.toml` (`ksp = "2.1.0-1.0.29"`) |
| **Android SDK Platform** | API 35 (`android-35`) | `android/app/build.gradle.kts` (`compileSdk = 35`, `targetSdk = 35`) |
| **Android Build Tools** | 35.0.0 | SDK Manager |
| **Android NDK** | `26.1.10909125` | `android/core/rust-core/build.gradle.kts` (`ndkVersion = "26.1.10909125"`), `build-android.sh`, `build-android.ps1` |
| **Rust Toolchain** | 1.100.1 (channel `1.100.1`, minimal profile) | `android/core/rust-core/native/rust-toolchain.toml` |
| **Rust Targets** | `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`, `i686-linux-android` | `android/core/rust-core/native/rust-toolchain.toml` |
| **UniFFI Bindgen** | 0.33.0 (built from source) | `android/core/rust-core/native/uniffi-bindgen/Cargo.toml` |
| **JNA (Java Native Access)** | 5.19.1 (`@aar` for Android, JAR for host JVM tests) | `android/gradle/libs.versions.toml` (`jna = "5.19.1"`) |

---

## 2. Android Studio Setup

1. **Recommended IDE**: Android Studio Ladybug (2024.2.1) or newer.
2. **Open Project**: Open the `android/` directory (not the repository root) in Android Studio.
3. **Configure Gradle JDK**:
   - Go to **Settings / Preferences** → **Build, Execution, Deployment** → **Build Tools** → **Gradle**.
   - Set **Gradle JDK** to **JDK 17** (e.g. Eclipse Temurin 17 or Android Studio's bundled `jbr-17`).
4. **Android SDK & NDK Installation**:
   - Open **SDK Manager** (Tools → SDK Manager).
   - In **SDK Platforms**, install **Android 15.0 (VanillaIceCream) / API Level 35**.
   - In **SDK Tools**, check **Show Package Details**:
     - Check **NDK (Side by side)** → select version **`26.1.10909125`**.
     - Check **Android SDK Command-line Tools (latest)**.
     - Check **Android SDK Platform-Tools** and **Android SDK Build-Tools 35.0.0**.
   - Click **Apply** to install.

---

## 3. Environment Configuration

Set the following environment variables on your system:

### Linux / macOS (`~/.bashrc` or `~/.zshrc`)
```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/26.1.10909125"
export PATH="$HOME/.cargo/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
```

### Windows (PowerShell)
```powershell
[Environment]::SetEnvironmentVariable("ANDROID_HOME", "$env:LOCALAPPDATA\Android\Sdk", "User")
[Environment]::SetEnvironmentVariable("ANDROID_NDK_HOME", "$env:LOCALAPPDATA\Android\Sdk\ndk\26.1.10909125", "User")
# Ensure $HOME\.cargo\bin and platform-tools are on your user PATH
```

---

## 4. Rust Toolchain Setup

The repository uses `rustup` with a directory-pinned `rust-toolchain.toml` located at `android/core/rust-core/native/rust-toolchain.toml`.

To install and verify:

```bash
cd android/core/rust-core/native

# rustup automatically reads rust-toolchain.toml and installs 1.100.1 with components and targets:
rustup show active-toolchain

# If manual installation is required:
rustup toolchain install 1.100.1 --profile minimal --component clippy rustfmt
rustup target add --toolchain 1.100.1 aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
```

---

## 5. Linux Build Setup

Linux (`ubuntu-latest` / Ubuntu 22.04+) is the reference environment used in CI.

### Prerequisites (Ubuntu/Debian)
```bash
sudo apt-get update
sudo apt-get install -y openjdk-17-jdk curl git build-essential pkg-config
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y
```

### Build Commands
```bash
# 1. Verify Rust workspace
cd android/core/rust-core/native
cargo test --locked --workspace
cargo clippy --locked --workspace --all-targets -- -D warnings
cargo fmt --all --check

# 2. Build Android .so files and UniFFI Kotlin bindings directly (optional standalone check)
bash ./scripts/build-android.sh

# 3. Build Android App and Run Unit Tests
cd ../../..  # to android/ directory
./gradlew :core:model:test :core:rust-core:test
./gradlew assembleDebug
./gradlew :app:assembleDebugAndroidTest
```

The resulting debug APK is generated at:
`android/app/build/outputs/apk/debug/app-debug.apk`

---

## 6. Windows Build Setup & Linker Limitations

Developing on Windows requires attention to native compilation and Gradle task interactions.

### Prerequisites
1. **PowerShell 5.1+** (default on Windows 10/11).
2. **Visual Studio C++ Build Tools** (MSVC `link.exe`) OR GNU toolchain (`stable-x86_64-pc-windows-gnu`).
3. Ensure `cargo` (`%USERPROFILE%\.cargo\bin`) is in the system `PATH`.

### Windows Linker Limitation & Workaround
- When running Gradle builds on Windows without MSVC `link.exe`, compiling the UniFFI bindgen host tool can fail if the default host toolchain is MSVC.
- **Workaround 1**: Pass `-Popenhikes.rust.toolchain=stable-x86_64-pc-windows-gnu` or configure `OPENHIKES_RUST_TOOLCHAIN`.
- **Workaround 2 (ABI Filtering)**: Build only the x86_64 ABI for local emulator testing:
  ```powershell
  ./gradlew assembleDebug -Popenhikes.rust.abis=x86_64 -Popenhikes.rust.profile=release
  ```

### Critical Hazard: Task Output Wipe
- The Gradle task `:core:rust-core:buildRustDebug` empties its destination directory (`jniLibs` and generated `kotlin` sources) before invoking the build script (`build-android.ps1`).
- If you run `./gradlew assembleDebug` without a functioning NDK / Rust linker on Windows, the task deletes any previously built native `.so` files and bindings before failing.
- **Recommendation**: To build native artifacts manually on Windows, use:
  ```powershell
  cd android/core/rust-core/native
  .\scripts\build-android.ps1 -NdkHome "$env:ANDROID_NDK_HOME" -OutDir target\android -BuildType release -Abis x86_64 -ApiLevel 26
  ```

---

## 7. Emulator Setup

The Android port requires an x86_64 emulator for local execution and instrumentation tests.

### Creating the Recommended AVD
1. Open Android Studio **Device Manager** → **Create Device**.
2. Select **Phone** → **Pixel 8** or **Pixel 7**.
3. Select System Image: **Android 15.0 ("VanillaIceCream") | API Level 35 | x86_64**.
   - Note: Both 4 KB page-size and 16 KB page-size system images (`VanillaIceCream 16k Page Size`) are supported by OpenHikes native libraries.
4. Name the AVD `openhikes_api35`.

### Testing GPS Injection on Emulator
- The debug build variant automatically includes `app/src/debug/AndroidManifest.xml`, which declares `android.permission.ACCESS_MOCK_LOCATION`.
- Location fixes can be injected via:
  - Android Studio Emulator Extended Controls (**Location** tab).
  - CLI via `adb emu geo fix <longitude> <latitude> [altitude]`.
  - Automated GPS test provider using `RecordingControllerTest` / `LocationTrackingService` test helpers.

---

## 8. Physical Device Setup

1. **Minimum Supported OS**: Android 8.0 Oreo (API Level 26, `minSdk = 26`).
2. **Supported ABIs**: `arm64-v8a` (standard modern 64-bit devices), `armeabi-v7a` (32-bit legacy), `x86_64`, `x86`.
3. **Enable Developer Options**:
   - Go to **Settings** → **About phone** → tap **Build number** 7 times.
   - Go to **Settings** → **System** → **Developer options** → enable **USB debugging**.
4. **Install Debug APK**:
   ```bash
   cd android
   ./gradlew installDebug
   # Or install directly with adb:
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

---

## 9. Gradle Build Commands Reference

All commands run from the `android/` directory:

| Task / Command | Purpose |
|---|---|
| `./gradlew assembleDebug` | Builds full debug APK containing native libraries for all 4 ABIs |
| `./gradlew :core:model:test :core:rust-core:test` | Runs fast JVM unit tests (executed in CI) |
| `./gradlew test` | Runs all JVM unit tests across all 10 modules |
| `./gradlew :app:assembleDebugAndroidTest` | Assembles instrumented test APKs (verifies test compilation without a device) |
| `./gradlew connectedDebugAndroidTest` | Executes all 71 instrumented tests on an active emulator or device |
| `./gradlew :core:database:connectedDebugAndroidTest` | Runs Room persistence and migration tests on device |
| `./gradlew :core:rust-core:connectedDebugAndroidTest` | Runs UniFFI and JNA native bridge tests on device |
| `./gradlew :core:location:connectedDebugAndroidTest` | Runs LocationTrackingService and RecordingController integration tests |

### Custom Gradle Properties for Rust Builds
- `-Popenhikes.rust.abis=x86_64,arm64-v8a`: Restricts compiled native architectures.
- `-Popenhikes.rust.profile=release`: Compiles Rust code with optimizations.
- `-Popenhikes.rust.toolchain=...`: Custom rustup toolchain name.

---

## 10. Common Troubleshooting Steps

| Symptom | Cause | Solution |
|---|---|---|
| `UnsatisfiedLinkError: Unable to load library 'openhikes_ffi'` | Native `.so` missing from APK or host test runner. | In host JVM tests, `RustGeoEngine` automatically catches this and falls back to pure Kotlin. In app runtime, ensure `libopenhikes_ffi.so` is packaged for the target ABI. |
| `cargo: command not found` during Gradle build | Gradle daemon environment does not inherit user PATH from shell. | Add `export PATH="$HOME/.cargo/bin:$PATH"` in shell profile and restart Gradle daemon (`./gradlew --stop`). |
| `MapLibreConfigurationException` at startup | `MapLibre.getInstance()` was not called before inflating `MapView`. | Verify `OpenHikesApplication.onCreate()` executes `MapLibre.getInstance(this)`. |
| NDK mismatch error | Required NDK `26.1.10909125` is not installed. | Install via Android SDK Manager or run `sdkmanager "ndk;26.1.10909125"`. |
