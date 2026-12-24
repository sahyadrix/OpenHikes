<#
.SYNOPSIS
  Reproducible Android build of libopenhikes_ffi.so for the four ABIs, plus the Kotlin bindings.

.DESCRIPTION
  Uses the NDK's own clang as the linker (no cargo-ndk), so the only inputs are the
  pinned Rust toolchain (rust-toolchain.toml), Cargo.lock (--locked) and the NDK
  version below. Output:
    <OutDir>/jniLibs/<abi>/libopenhikes_ffi.so
    <OutDir>/kotlin/app/openhikes/core/rust/ffi/openhikes_ffi.kt

.PARAMETER NdkHome
  Android NDK root. Defaults to $env:ANDROID_NDK_HOME, then <ANDROID_HOME>/ndk/26.1.10909125.
.PARAMETER Toolchain
  Optional rustup toolchain override (e.g. stable-x86_64-pc-windows-gnu on a machine
  without the MSVC linker). Default: whatever rust-toolchain.toml pins.
.PARAMETER BuildType
  'release' (default) or 'debug'.
.PARAMETER Abis
  Android ABIs to build. Default: arm64-v8a, armeabi-v7a, x86_64, x86.

  Every library is linked with max-page-size=16384 so its LOAD segments are 16 KB
  aligned (Android 15+ devices with 16 KB pages refuse to load 4 KB-aligned ones).
#>
param(
    [string]$NdkHome = $env:ANDROID_NDK_HOME,
    [string]$OutDir = (Join-Path $PSScriptRoot '..\target\android'),
    [string]$Toolchain = '',
    [ValidateSet('release', 'debug')][string]$BuildType = 'release',
    [string[]]$Abis = @('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86'),
    [int]$ApiLevel = 26,
    [switch]$SkipBindings
)
$ErrorActionPreference = 'Stop'
# 'powershell -File' cannot pass an array: accept 'a,b' as well.
$Abis = @($Abis | ForEach-Object { $_ -split ',' } | Where-Object { $_ })
$ExpectedNdk = '26.1.10909125'
$root = Resolve-Path (Join-Path $PSScriptRoot '..')

if (-not $NdkHome) {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $NdkHome = Join-Path $sdk "ndk\$ExpectedNdk"
}
if (-not (Test-Path $NdkHome)) { throw "NDK not found at '$NdkHome'. Install NDK $ExpectedNdk or set ANDROID_NDK_HOME." }
if ((Split-Path $NdkHome -Leaf) -ne $ExpectedNdk) { Write-Warning "NDK is '$(Split-Path $NdkHome -Leaf)', builds are verified with $ExpectedNdk." }

$bin = Join-Path $NdkHome 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$prefix = @()
if ($Toolchain) { $prefix = @("+$Toolchain") }

# rust target, ABI directory, NDK clang triple prefix
$targets = @(
    @{ Rust = 'aarch64-linux-android';   Abi = 'arm64-v8a';   Clang = 'aarch64-linux-android' },
    @{ Rust = 'armv7-linux-androideabi'; Abi = 'armeabi-v7a'; Clang = 'armv7a-linux-androideabi' },
    @{ Rust = 'x86_64-linux-android';    Abi = 'x86_64';      Clang = 'x86_64-linux-android' },
    @{ Rust = 'i686-linux-android';      Abi = 'x86';         Clang = 'i686-linux-android' }
)

$unknown = $Abis | Where-Object { $_ -notin $targets.Abi }
if ($unknown) { throw "Unknown ABI(s): $($unknown -join ', '). Known: $($targets.Abi -join ', ')." }
[string[]]$cargoProfile = if ($BuildType -eq 'release') { @('--release') } else { @() }

Push-Location $root
try {
    foreach ($t in $targets | Where-Object { $_.Abi -in $Abis }) {
        $upper = $t.Rust.ToUpper().Replace('-', '_')
        # clang.exe + --target, not the NDK's *-clang.cmd wrappers: cmd.exe mangles the
        # `-Wl,--version-script=...` argument rustc passes.
        $linker = Join-Path $bin 'clang.exe'
        Set-Item "env:CARGO_TARGET_${upper}_LINKER" $linker
        Set-Item "env:CARGO_TARGET_${upper}_RUSTFLAGS" "-Clink-arg=--target=$($t.Clang)$ApiLevel -Clink-arg=-Wl,-z,max-page-size=16384"
        Set-Item "env:CC_$($t.Rust.Replace('-', '_'))" $linker
        Set-Item "env:CFLAGS_$($t.Rust.Replace('-', '_'))" "--target=$($t.Clang)$ApiLevel"
        Set-Item "env:AR_$($t.Rust.Replace('-', '_'))" (Join-Path $bin 'llvm-ar.exe')

        & cargo @prefix build --locked @cargoProfile -p openhikes-ffi --target $t.Rust
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed for $($t.Rust)" }

        $dest = Join-Path $OutDir "jniLibs\$($t.Abi)"
        New-Item -ItemType Directory -Force $dest | Out-Null
        Copy-Item "target\$($t.Rust)\$BuildType\libopenhikes_ffi.so" $dest -Force
    }

    if (-not $SkipBindings) {
        # Bindings are generated from a host build of the same crate (library mode reads
        # the UniFFI metadata embedded in it), so they always match the shipped API.
        & cargo @prefix build --locked -p openhikes-ffi
        if ($LASTEXITCODE -ne 0) { throw 'host build failed' }
        $hostLib = Get-ChildItem target\debug -Filter 'openhikes_ffi.dll' | Select-Object -First 1
        $kotlinOut = Join-Path $OutDir 'kotlin'
        & cargo @prefix run --locked -p uniffi-bindgen -- generate --library $hostLib.FullName --language kotlin --out-dir $kotlinOut
        if ($LASTEXITCODE -ne 0) { throw 'binding generation failed' }
    }
}
finally { Pop-Location }

Get-ChildItem (Join-Path $OutDir 'jniLibs') -Recurse -Filter *.so | ForEach-Object {
    '{0,-14} {1,10:N0} bytes  sha256 {2}' -f (Split-Path $_.DirectoryName -Leaf), $_.Length, (Get-FileHash $_.FullName).Hash.Substring(0, 16)
}
