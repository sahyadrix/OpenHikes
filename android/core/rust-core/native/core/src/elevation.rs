//! Climb and descent with a reversal deadband, and the plausibility checks
//! that guard heights read out of untrusted files. Ports of Swift
//! `ElevationAccumulator`, `ElevationAccumulator+Route` and
//! `PlausibleElevation`.

use crate::geo::{LatLon, length_meters as path_length};
use crate::route::RoutePoint;
use crate::trail_runs::TrailRuns;

/// How far elevation has to reverse before the climb it interrupted counts.
pub const REVERSAL_THRESHOLD_METERS: f64 = 3.0;

/// Running elevation totals. Port of Swift `ElevationAccumulator`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ElevationAccumulator {
    count: usize,
    minimum: Option<f64>,
    maximum: Option<f64>,
    threshold: f64,
    committed_gain: f64,
    committed_loss: f64,
    anchor: Option<f64>,
    extreme: Option<f64>,
}

impl Default for ElevationAccumulator {
    fn default() -> Self {
        Self::new(REVERSAL_THRESHOLD_METERS)
    }
}

impl ElevationAccumulator {
    /// An empty accumulator with the given deadband (tests only; callers use
    /// [`Default`]).
    #[must_use]
    pub fn new(reversal_threshold_meters: f64) -> Self {
        Self {
            count: 0,
            minimum: None,
            maximum: None,
            threshold: reversal_threshold_meters,
            committed_gain: 0.0,
            committed_loss: 0.0,
            anchor: None,
            extreme: None,
        }
    }

    /// Feeds one height in. A missing or non-finite height is skipped.
    pub fn record(&mut self, elevation: Option<f64>) {
        let Some(elevation) = elevation.filter(|e| e.is_finite()) else {
            return;
        };
        self.count += 1;
        self.minimum = Some(self.minimum.map_or(elevation, |m| m.min(elevation)));
        self.maximum = Some(self.maximum.map_or(elevation, |m| m.max(elevation)));

        let (Some(run_start), Some(run_peak)) = (self.anchor, self.extreme) else {
            self.anchor = Some(elevation);
            self.extreme = Some(elevation);
            return;
        };

        if run_peak >= run_start {
            if elevation > run_peak {
                self.extreme = Some(elevation);
            } else if run_peak - elevation >= self.threshold {
                self.committed_gain += run_peak - run_start;
                self.anchor = Some(run_peak);
                self.extreme = Some(elevation);
            }
        } else if elevation < run_peak {
            self.extreme = Some(elevation);
        } else if elevation - run_peak >= self.threshold {
            self.committed_loss += run_start - run_peak;
            self.anchor = Some(run_peak);
            self.extreme = Some(elevation);
        }
    }

    /// Feeds one route point in, closing the run first at a pause.
    pub fn record_point(&mut self, point: &RoutePoint) {
        if point.paused {
            self.end_run();
        }
        self.record(point.elevation);
    }

    /// Closes the run in progress.
    pub fn end_run(&mut self) {
        self.committed_gain = self.gain_meters();
        self.committed_loss = self.loss_meters();
        self.anchor = None;
        self.extreme = None;
    }

    /// Metres climbed, the run in progress included.
    #[must_use]
    pub fn gain_meters(&self) -> f64 {
        match (self.anchor, self.extreme) {
            (Some(a), Some(e)) if e > a => self.committed_gain + (e - a),
            _ => self.committed_gain,
        }
    }

    /// Metres descended, the run in progress included.
    #[must_use]
    pub fn loss_meters(&self) -> f64 {
        match (self.anchor, self.extreme) {
            (Some(a), Some(e)) if e < a => self.committed_loss + (a - e),
            _ => self.committed_loss,
        }
    }

    /// Number of finite heights recorded.
    #[must_use]
    pub fn count(&self) -> usize {
        self.count
    }
    /// Lowest recorded height.
    #[must_use]
    pub fn minimum_meters(&self) -> Option<f64> {
        self.minimum
    }
    /// Highest recorded height.
    #[must_use]
    pub fn maximum_meters(&self) -> Option<f64> {
        self.maximum
    }
    /// Whether gain and loss mean anything yet: one height is a position.
    #[must_use]
    pub fn has_change(&self) -> bool {
        self.count > 1
    }
}

/// Lowest height a walk can be at, with margin.
pub const PLAUSIBLE_MIN: f64 = -500.0;
/// Highest height a walk can be at, with margin.
pub const PLAUSIBLE_MAX: f64 = 9000.0;
/// How far a lone height must be from both neighbours to count as a
/// placeholder.
pub const SPIKE_METERS: f64 = 100.0;

/// `elevation` if it can be a height on the ground; NaN and infinities fail.
#[must_use]
pub fn validated(elevation: Option<f64>) -> Option<f64> {
    elevation.filter(|e| (PLAUSIBLE_MIN..=PLAUSIBLE_MAX).contains(e))
}

/// Offsets in `samples` whose height is a placeholder sitting inside the
/// plausible range. Median-of-three over the samples that have a height; see
/// the Swift `PlausibleElevation.spikes(in:)`.
#[must_use]
pub fn spikes(samples: &[(LatLon, Option<f64>)]) -> Vec<usize> {
    let measured: Vec<usize> = (0..samples.len()).filter(|&i| samples[i].1.is_some()).collect();
    let mut found = Vec::new();
    for window in measured.windows(3) {
        let (before, here, after) = (window[0], window[1], window[2]);
        let (Some(previous), Some(height), Some(next)) = (samples[before].1, samples[here].1, samples[after].1) else {
            continue;
        };
        let rise = (height - previous).abs();
        let fall = (height - next).abs();
        if !(rise > SPIKE_METERS && fall > SPIKE_METERS && (next - previous).abs() <= SPIKE_METERS) {
            continue;
        }
        let to_before = path_of(&samples[before..=here]);
        let to_after = path_of(&samples[here..=after]);
        if rise > to_before && fall > to_after {
            found.push(here);
        }
    }
    found
}

fn path_of(samples: &[(LatLon, Option<f64>)]) -> f64 {
    let coordinates: Vec<LatLon> = samples.iter().map(|s| s.0).collect();
    path_length(&coordinates)
}

/// `route` with the height of every spike emptied, judged one trail piece at
/// a time (each pause starts a fresh set of neighbours).
#[must_use]
pub fn despiked(route: &[RoutePoint]) -> Vec<RoutePoint> {
    let mut out = route.to_vec();
    for piece in TrailRuns::of_route(route).pieces {
        let samples: Vec<(LatLon, Option<f64>)> = route[piece.clone()].iter().map(|p| (p.coordinate(), p.elevation)).collect();
        for offset in spikes(&samples) {
            out[piece.start + offset].elevation = None;
        }
    }
    out
}

/// Gain, loss and extremes over a route, pauses ending runs.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ElevationSummary {
    /// Metres climbed; present only when at least two heights exist.
    pub gain_meters: Option<f64>,
    /// Metres descended; present only when at least two heights exist.
    pub loss_meters: Option<f64>,
    /// Lowest height.
    pub minimum_meters: Option<f64>,
    /// Highest height.
    pub maximum_meters: Option<f64>,
}

/// Summarizes a whole route in one pass.
#[must_use]
pub fn summarize(route: &[RoutePoint]) -> ElevationSummary {
    let mut acc = ElevationAccumulator::default();
    for p in route {
        acc.record_point(p);
    }
    let change = acc.has_change();
    ElevationSummary {
        gain_meters: change.then(|| acc.gain_meters()),
        loss_meters: change.then(|| acc.loss_meters()),
        minimum_meters: acc.minimum_meters(),
        maximum_meters: acc.maximum_meters(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(heights: &[f64]) -> ElevationAccumulator {
        let mut a = ElevationAccumulator::default();
        for &h in heights {
            a.record(Some(h));
        }
        a
    }

    // Oracles from OpenHikesShared/Tests/.../Watch/ElevationDeadbandTests.swift
    #[test]
    fn swift_oracle_mixed_route() {
        let a = run(&[100.0, 150.0, 220.0, 180.0, 260.0, 240.0]);
        assert_eq!((a.gain_meters(), a.loss_meters()), (200.0, 60.0));
    }

    #[test]
    fn swift_oracle_noise_inside_deadband() {
        let a = run(&[500.0, 520.0, 518.0, 540.0]);
        assert_eq!(a.gain_meters(), 40.0);
        let b = run(&[500.0, 600.0, 599.0, 590.0]);
        assert_eq!((b.gain_meters(), b.loss_meters()), (100.0, 10.0));
        let c = run(&[900.0, 800.0, 802.0, 750.0]);
        assert_eq!(c.loss_meters(), 150.0);
    }

    #[test]
    fn swift_oracle_threshold_edges() {
        assert_eq!(run(&[100.0, 97.1]).loss_meters(), 0.0);
        assert_eq!(run(&[100.0, 97.0]).loss_meters(), 3.0);
    }

    #[test]
    fn swift_oracle_non_finite_is_skipped() {
        let mut a = ElevationAccumulator::default();
        for h in [f64::NAN, 500.0, f64::INFINITY, 600.0, f64::NEG_INFINITY, 550.0] {
            a.record(Some(h));
        }
        assert_eq!(a.count(), 3);
        assert_eq!(a.gain_meters(), 100.0);
        assert_eq!(a.loss_meters(), 50.0);
    }

    #[test]
    fn swift_oracle_alternating_noise() {
        let mut a = ElevationAccumulator::default();
        for i in 0..1000 {
            a.record(Some(if i % 2 == 0 { 601.0 } else { 599.0 }));
        }
        assert!(a.gain_meters() <= 2.0 && a.loss_meters() <= 2.0);
    }

    #[test]
    fn zero_threshold_accumulates_noise() {
        let mut a = ElevationAccumulator::new(0.0);
        for i in 0..1000 {
            a.record(Some(if i % 2 == 0 { 601.0 } else { 599.0 }));
        }
        assert!(a.gain_meters() > 900.0);
    }

    #[test]
    fn a_pause_ends_the_run() {
        let mut a = ElevationAccumulator::default();
        let mut p = RoutePoint::at(0.0, 0.0);
        p.elevation = Some(100.0);
        a.record_point(&p);
        p.elevation = Some(1000.0);
        p.paused = true;
        a.record_point(&p);
        assert_eq!(a.gain_meters(), 0.0);
        assert_eq!(a.maximum_meters(), Some(1000.0));
    }

    #[test]
    fn single_height_has_no_change() {
        let route = [RoutePoint { elevation: Some(5.0), ..RoutePoint::at(0.0, 0.0) }];
        let s = summarize(&route);
        assert_eq!(s.gain_meters, None);
        assert_eq!(s.minimum_meters, Some(5.0));
    }

    #[test]
    fn validated_range() {
        assert_eq!(validated(Some(-9999.0)), None);
        assert_eq!(validated(Some(-32768.0)), None);
        assert_eq!(validated(Some(f64::NAN)), None);
        assert_eq!(validated(Some(9000.0)), Some(9000.0));
        assert_eq!(validated(Some(-500.0)), Some(-500.0));
        assert_eq!(validated(None), None);
    }

    fn line(heights: &[Option<f64>], step_deg: f64) -> Vec<(LatLon, Option<f64>)> {
        heights.iter().enumerate().map(|(i, h)| (LatLon::new(0.0, i as f64 * step_deg), *h)).collect()
    }

    #[test]
    fn lone_zero_on_a_high_walk_is_a_spike() {
        let s = line(&[Some(1000.0), Some(0.0), Some(1000.0)], 0.0001);
        assert_eq!(spikes(&s), vec![1]);
    }

    #[test]
    fn steep_but_real_summit_is_kept() {
        // 500 m above two stops a kilometre either side is a steep path.
        let s = line(&[Some(1000.0), Some(1500.0), Some(1000.0)], 0.01);
        assert!(spikes(&s).is_empty());
    }

    #[test]
    fn two_placeholders_in_a_row_vouch_for_each_other() {
        let s = line(&[Some(1000.0), Some(0.0), Some(0.0), Some(1000.0)], 0.0001);
        assert!(spikes(&s).is_empty());
    }

    #[test]
    fn despike_works_piece_by_piece() {
        let mut route: Vec<RoutePoint> = [1000.0, 0.0, 1000.0]
            .iter()
            .enumerate()
            .map(|(i, h)| RoutePoint { elevation: Some(*h), ..RoutePoint::at(0.0, i as f64 * 0.0001) })
            .collect();
        assert_eq!(despiked(&route)[1].elevation, None);
        // A pause before the middle point leaves it with one neighbour.
        route[1].paused = true;
        assert_eq!(despiked(&route)[1].elevation, Some(0.0));
    }
}
