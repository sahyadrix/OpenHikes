# Unsafe code

| Crate | `unsafe` policy | Hand-written `unsafe` blocks |
|---|---|---|
| `openhikes-core` | `unsafe_code = "forbid"` (workspace lint; cannot be overridden by an `#[allow]`) | **0** |
| `openhikes-ffi` | `#![deny(unsafe_code)]` on the crate; UniFFI's macro expansion is the only code allowed through | **0** |
| `uniffi-bindgen` | host tool, safe Rust only | 0 |
| `fuzz` | safe Rust only; libFuzzer's own C++ runtime is linked by `libfuzzer-sys` | 0 |

## Why `openhikes-ffi` is not `forbid`

`#[uniffi::export]`, `#[derive(uniffi::Record)]` and `uniffi::setup_scaffolding!()` generate
`#[no_mangle] pub extern "C" fn …` entry points and the lift/lower code for Kotlin. Those are
`unsafe` by nature of the C ABI. `forbid` would reject them, `deny` rejects hand-written `unsafe`
while the generated scaffolding opts itself in. That scaffolding is UniFFI's responsibility
(pinned `uniffi = 0.33`, `Cargo.lock` committed); nothing in `ffi/src` writes `unsafe`.

## Boundary design that keeps the surface small

* Arguments are owned `Vec<f64>`, `Vec<u8>`, records and enums: no raw pointers cross the boundary
  in our code, and Kotlin never holds a reference into Rust memory.
* Handles (`RouteProfileHandle`, `WatchTrackerHandle`, `TrailGraphIndex`) are `Arc` objects managed by UniFFI.
* A malformed batch (odd-length flat array, out-of-range index) is a typed `CoreError`, not undefined behavior.
* `panic = "unwind"` in release so a bug becomes a Kotlin exception rather than aborting the app process.
* `overflow-checks = true` in release: integer overflow is a bug, not a wrap.

## Checking

```sh
grep -rn "unsafe" core/src ffi/src      # expect: only the lint attributes and this explanation
cargo clippy --workspace --all-targets -- -D warnings
```
