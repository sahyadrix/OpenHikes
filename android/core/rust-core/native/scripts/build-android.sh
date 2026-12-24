#!/usr/bin/env bash
# Reproducible Android build of libopenhikes_ffi.so for the four ABIs, plus the Kotlin bindings.
#
# Inputs are pinned: rust-toolchain.toml, Cargo.lock (--locked) and the NDK version below.
# The NDK's own clang is the linker, so cargo-ndk is not needed.
#
#   ANDROID_NDK_HOME   NDK root (default: $ANDROID_HOME/ndk/26.1.10909125)
#   OUT_DIR            output root (default: target/android)
#   API_LEVEL          Android API level for the linker (default: 26 = the app's minSdk)
#   BUILD_TYPE         release (default) or debug
#   ABIS               space-separated ABIs (default: "arm64-v8a armeabi-v7a x86_64 x86")
#   TOOLCHAIN          optional rustup toolchain override (cargo +$TOOLCHAIN)
#   SKIP_BINDINGS=1    skip the Kotlin binding generation
#
# Every library is linked with max-page-size=16384 so its LOAD segments are 16 KB aligned.
#
# Output:
#   $OUT_DIR/jniLibs/<abi>/libopenhikes_ffi.so
#   $OUT_DIR/kotlin/app/openhikes/core/rust/ffi/openhikes_ffi.kt
set -euo pipefail

EXPECTED_NDK="26.1.10909125"
API_LEVEL="${API_LEVEL:-26}"
BUILD_TYPE="${BUILD_TYPE:-release}"
ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64 x86}"
cargo_prefix=()
[ -z "${TOOLCHAIN:-}" ] || cargo_prefix=("+$TOOLCHAIN")
case "$BUILD_TYPE" in
  release) profile_flag=(--release) ;;
  debug)   profile_flag=() ;;
  *)       echo "BUILD_TYPE must be release or debug" >&2; exit 1 ;;
esac
cd "$(dirname "$0")/.."
OUT_DIR="${OUT_DIR:-target/android}"

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
NDK="${ANDROID_NDK_HOME:-$sdk/ndk/$EXPECTED_NDK}"
[ -d "$NDK" ] || { echo "NDK not found at '$NDK'. Install NDK $EXPECTED_NDK or set ANDROID_NDK_HOME." >&2; exit 1; }
[ "$(basename "$NDK")" = "$EXPECTED_NDK" ] || echo "warning: NDK is $(basename "$NDK"); builds are verified with $EXPECTED_NDK" >&2

case "$(uname -s)" in
  Linux)  host_tag="linux-x86_64" ;;
  Darwin) host_tag="darwin-x86_64" ;;
  *)      echo "Unsupported host $(uname -s); use build-android.ps1 on Windows." >&2; exit 1 ;;
esac
bin="$NDK/toolchains/llvm/prebuilt/$host_tag/bin"

# rust target : ABI directory : NDK clang triple prefix
targets=(
  "aarch64-linux-android:arm64-v8a:aarch64-linux-android"
  "armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi"
  "x86_64-linux-android:x86_64:x86_64-linux-android"
  "i686-linux-android:x86:i686-linux-android"
)

for abi_wanted in $ABIS; do
  case " arm64-v8a armeabi-v7a x86_64 x86 " in *" $abi_wanted "*) ;; *) echo "Unknown ABI '$abi_wanted'" >&2; exit 1 ;; esac
done

for entry in "${targets[@]}"; do
  IFS=: read -r rust abi clang <<<"$entry"
  case " $ABIS " in *" $abi "*) ;; *) continue ;; esac
  underscored="${rust//-/_}"
  upper="$(echo "$underscored" | tr '[:lower:]' '[:upper:]')"
  linker="$bin/${clang}${API_LEVEL}-clang"
  export "CARGO_TARGET_${upper}_LINKER=$linker"
  export "CARGO_TARGET_${upper}_RUSTFLAGS=-Clink-arg=-Wl,-z,max-page-size=16384"
  export "CC_${underscored}=$linker"
  export "AR_${underscored}=$bin/llvm-ar"

  cargo ${cargo_prefix[@]+"${cargo_prefix[@]}"} build --locked ${profile_flag[@]+"${profile_flag[@]}"} -p openhikes-ffi --target "$rust"
  mkdir -p "$OUT_DIR/jniLibs/$abi"
  cp "target/$rust/$BUILD_TYPE/libopenhikes_ffi.so" "$OUT_DIR/jniLibs/$abi/"
done

if [ "${SKIP_BINDINGS:-0}" != "1" ]; then
  # Library mode reads the UniFFI metadata embedded in a host build of the same crate,
  # so the bindings always match the shipped API.
  cargo ${cargo_prefix[@]+"${cargo_prefix[@]}"} build --locked -p openhikes-ffi
  case "$(uname -s)" in Darwin) ext=dylib ;; *) ext=so ;; esac
  cargo ${cargo_prefix[@]+"${cargo_prefix[@]}"} run --locked -p uniffi-bindgen -- generate \
    --library "target/debug/libopenhikes_ffi.$ext" --language kotlin \
    --out-dir "$OUT_DIR/kotlin"
fi

( cd "$OUT_DIR/jniLibs" && find . -name '*.so' -exec sh -c 'printf "%-24s %10s bytes  sha256 %s\n" "$1" "$(wc -c <"$1")" "$(sha256sum "$1" | cut -c1-16)"' _ {} \; )
