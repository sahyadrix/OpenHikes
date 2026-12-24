//! OpenHikes geographic core.
//!
//! A deterministic, allocation-conscious port of the algorithms in the Swift
//! packages `OpenHikesShared` and `OpenHikesData` (and the GPX / trail-matching
//! code of the app target), for the Android port.
//!
//! Design rules, each of which is tested:
//!
//! * **No `unsafe`** (`#![forbid(unsafe_code)]` via the workspace lints). The
//!   only `unsafe` in the shipped library is the FFI scaffolding that UniFFI
//!   generates in the separate `openhikes-ffi` crate.
//! * **No network, no clock, no locale, no threads.** Anything the Swift code
//!   read from the environment (`Date.now`, the device time zone) is an explicit
//!   input here, so the same input always gives the same bytes out.
//! * **Bit-reproducible floating point.** Transcendental functions come from
//!   the pure-Rust `libm` crate instead of the platform libm, and every
//!   formula keeps the Swift operation order (`x * .pi / 180`, not
//!   `x.to_radians()`).
//! * **Typed errors.** Fallible entry points return [`Error`] variants, never
//!   strings; hostile input cannot panic (fuzzed).
//! * **Batch oriented.** Every public algorithm takes whole routes or whole
//!   fix streams; nothing here is meant to be called per GPS point across FFI.

pub mod elevation;
pub mod error;
pub mod follow;
pub mod geo;
pub mod gpx;
pub mod graph;
pub mod matching;
pub mod mercator;
pub mod profile;
pub mod route;
pub mod routing;
pub mod simplify;
pub mod spatial;
pub mod stats;
pub mod trail_runs;

pub use error::Error;
pub use geo::LatLon;
pub use route::RoutePoint;
