//! Shared helpers for the integration tests.
#![allow(dead_code, missing_docs)]

use openhikes_core::elevation;
use openhikes_core::error::GpxError;
use openhikes_core::gpx::{self, Contents, ParseOptions, Track};
use openhikes_core::mercator;
use openhikes_core::profile::RouteProfile;
use openhikes_core::stats::route_statistics;
use std::path::PathBuf;

/// "Now" for every parse: 2030-03-17, later than every fixture timestamp, so the
/// future-timestamp check never decides a test by accident.
pub const NOW: f64 = 1_900_000_000.0;

pub fn fixtures_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../fixtures")
}

pub fn fixture_bytes(relative: &str) -> Vec<u8> {
    let path = fixtures_dir().join(relative);
    std::fs::read(&path).unwrap_or_else(|e| panic!("cannot read fixture {}: {e}", path.display()))
}

pub fn parse_fixture(relative: &str) -> Result<Contents, GpxError> {
    gpx::parse(&fixture_bytes(relative), &ParseOptions::new(NOW))
}

pub fn parse_bytes(bytes: &[u8]) -> Result<Contents, GpxError> {
    gpx::parse(bytes, &ParseOptions::new(NOW))
}

/// The contract from the Swift `GPXFuzzTests`: whatever the import returns must be
/// something the rest of the app can hold. Returns the complaint, if any.
pub fn complaint_about(track: &Track) -> Option<String> {
    if !(track.distance_meters.is_finite() && track.distance_meters >= 0.0) {
        return Some(format!("distance is {}", track.distance_meters));
    }
    if let Some(bad) = track.route.iter().find(|p| !mercator::is_representable(p.lat, p.lon) || p.elevation.is_some_and(|e| !e.is_finite()))
    {
        return Some(format!("kept an unusable point {}, {} ele {:?}", bad.lat, bad.lon, bad.elevation));
    }
    let profile = RouteProfile::new(&track.route);
    if let Some((low, high)) = profile.elevation_range() {
        if !low.is_finite() || !high.is_finite() {
            return Some(format!("elevation domain is {low}..{high}"));
        }
    }
    let stats = route_statistics(&track.route);
    if let Some(speed) = stats.max_meters_per_second {
        if !speed.is_finite() {
            return Some(format!("max speed is {speed}"));
        }
    }
    if let Some(duration) = stats.duration {
        if !duration.is_finite() || duration < 0.0 {
            return Some(format!("duration is {duration}"));
        }
    }
    let summary = elevation::summarize(&track.route);
    for v in [summary.gain_meters, summary.loss_meters, summary.minimum_meters, summary.maximum_meters].into_iter().flatten() {
        if !v.is_finite() {
            return Some(format!("elevation summary has {v}"));
        }
    }
    None
}

/// SplitMix64: a tiny, fixed, well-known generator, so a corpus built from a seed is
/// identical on every machine and every toolchain.
#[derive(Clone)]
pub struct SplitMix64(pub u64);

impl SplitMix64 {
    pub fn next_u64(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    /// Uniform in `lo..=hi`.
    pub fn range(&mut self, lo: usize, hi: usize) -> usize {
        lo + (self.next_u64() % (hi - lo + 1) as u64) as usize
    }
}
