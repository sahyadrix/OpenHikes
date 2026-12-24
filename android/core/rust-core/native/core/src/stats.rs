//! Track statistics: ports of Swift `HikeRouteStatistics`,
//! `MovingTimeAccumulator`, `SustainedSpeedAccumulator`, `TimedCoverage`
//! and `MovementThresholds`. Times are seconds since the Unix epoch.

use crate::elevation::ElevationAccumulator;
use crate::geo::{distance_meters, swift_max, swift_min};
use crate::route::RoutePoint;
use std::collections::VecDeque;

/// Seconds inside one small area before a hiker counts as standing still.
pub const STATIONARY_INTERVAL: f64 = 30.0;
/// How small that area is, metres.
pub const STATIONARY_NET_DISPLACEMENT: f64 = 15.0;
/// Faster than a person moves on foot, metres per second.
pub const MAXIMUM_ON_FOOT_SPEED: f64 = 8.0;
/// Window over which the sustained speed is measured, seconds.
pub const SUSTAINED_SPEED_INTERVAL: f64 = 30.0;

#[derive(Debug, Clone, Copy)]
struct Sample {
    timestamp: f64,
    coordinate: crate::geo::LatLon,
}

/// How much of the clock was spent moving. Port of `MovingTimeAccumulator`.
#[derive(Debug, Clone, Default)]
pub struct MovingTimeAccumulator {
    window: VecDeque<Sample>,
    previous: Option<Sample>,
    seconds: f64,
}

impl MovingTimeAccumulator {
    /// The slowest a hiker can go and still be walking, m/s.
    pub const STILLNESS_RATE: f64 = STATIONARY_NET_DISPLACEMENT / STATIONARY_INTERVAL;

    /// Seconds counted as moving.
    #[must_use]
    pub fn seconds(&self) -> f64 {
        self.seconds
    }

    /// Feeds one point. A sample that does not advance the clock is dropped.
    pub fn record(&mut self, point: &RoutePoint) {
        if point.paused {
            self.reset_segment();
        }
        let Some(timestamp) = point.timestamp else {
            return;
        };
        let elapsed = self.previous.map(|p| timestamp - p.timestamp);
        if let Some(e) = elapsed {
            if !(e > 0.0) {
                return;
            }
        }
        let sample = Sample { timestamp, coordinate: point.coordinate() };
        self.previous = Some(sample);
        self.window.push_back(sample);
        self.trim(timestamp);
        if let Some(elapsed) = elapsed {
            if self.is_moving(&sample) {
                self.seconds += elapsed;
            }
        }
    }

    /// Forgets the samples before a boundary the clock must not cross.
    pub fn reset_segment(&mut self) {
        self.window.clear();
        self.previous = None;
    }

    fn trim(&mut self, newest: f64) {
        while self.window.len() > 1 && newest - self.window[1].timestamp >= STATIONARY_INTERVAL {
            self.window.pop_front();
        }
    }

    fn is_moving(&self, sample: &Sample) -> bool {
        let Some(anchor) = self.window.front() else {
            return true;
        };
        let span = sample.timestamp - anchor.timestamp;
        if !(span >= STATIONARY_INTERVAL) {
            return true;
        }
        let net = distance_meters(anchor.coordinate, sample.coordinate);
        net >= Self::STILLNESS_RATE * span
    }
}

#[derive(Debug, Clone, Copy)]
struct SpeedSample {
    timestamp: f64,
    coordinate: crate::geo::LatLon,
    window_speed: Option<f64>,
    pair_speed: Option<f64>,
}

/// The fastest pace held three windows in a row. Port of
/// `SustainedSpeedAccumulator`.
#[derive(Debug, Clone, Default)]
pub struct SustainedSpeedAccumulator {
    window: VecDeque<SpeedSample>,
    fastest: f64,
}

impl SustainedSpeedAccumulator {
    /// Metres per second, or `None` for a route that never held one.
    #[must_use]
    pub fn meters_per_second(&self) -> Option<f64> {
        (self.fastest > 0.0).then_some(self.fastest)
    }

    /// Feeds one point.
    pub fn record(&mut self, point: &RoutePoint) {
        if point.paused || point.inferred {
            self.window.clear();
        }
        let Some(timestamp) = point.timestamp else {
            return;
        };
        let coordinate = point.coordinate();
        if let Some(latest) = self.window.back() {
            let elapsed = timestamp - latest.timestamp;
            if !(elapsed > 0.0) {
                return;
            }
            let meters = distance_meters(latest.coordinate, coordinate);
            if meters > MAXIMUM_ON_FOOT_SPEED * elapsed {
                self.window.clear();
            }
        }

        self.trim(timestamp);
        let speed = self.window_speed(coordinate, timestamp);
        let before = self.window.front().copied();
        if let (Some(speed), Some(earlier)) = (speed, before.and_then(|b| b.pair_speed)) {
            self.fastest = swift_max(self.fastest, swift_min(speed, earlier));
        }
        let pair_speed = speed.and_then(|s| before.and_then(|b| b.window_speed).map(|w| swift_min(s, w)));
        self.window.push_back(SpeedSample { timestamp, coordinate, window_speed: speed, pair_speed });
    }

    fn trim(&mut self, newest: f64) {
        while self.window.len() > 1 && newest - self.window[1].timestamp >= SUSTAINED_SPEED_INTERVAL {
            self.window.pop_front();
        }
    }

    fn window_speed(&self, coordinate: crate::geo::LatLon, timestamp: f64) -> Option<f64> {
        let anchor = self.window.front()?;
        let span = timestamp - anchor.timestamp;
        if !(span >= SUSTAINED_SPEED_INTERVAL) {
            return None;
        }
        Some(distance_meters(anchor.coordinate, coordinate) / span)
    }
}

/// The clock over a line and the share of its length the clock covers.
/// Port of `TimedCoverage`.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct TimedCoverage {
    first_timestamp: Option<f64>,
    last_timestamp: Option<f64>,
    meters: f64,
    timed_meters: f64,
    pending_meters: f64,
}

impl TimedCoverage {
    /// Share of the length between the first stamp and the last (1 for a line
    /// with no length).
    #[must_use]
    pub fn fraction(&self) -> f64 {
        if !(self.meters > 0.0) {
            return 1.0;
        }
        swift_min(self.timed_meters / self.meters, 1.0)
    }

    /// Records a point and the length of the leg arriving at it.
    pub fn record(&mut self, timestamp: Option<f64>, leg_meters: f64) {
        self.meters += leg_meters;
        if self.first_timestamp.is_some() {
            self.pending_meters += leg_meters;
        }
        let Some(timestamp) = timestamp else {
            return;
        };
        self.timed_meters += self.pending_meters;
        self.pending_meters = 0.0;
        self.first_timestamp = self.first_timestamp.or(Some(timestamp));
        self.last_timestamp = Some(timestamp);
    }
}

/// What a route's elevations add up to.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct RouteElevationSummary {
    /// Lowest height.
    pub low_meters: Option<f64>,
    /// Highest height.
    pub high_meters: Option<f64>,
    /// Metres climbed, when at least two heights exist.
    pub gain_meters: Option<f64>,
    /// Metres descended, when at least two heights exist.
    pub loss_meters: Option<f64>,
}

impl RouteElevationSummary {
    /// Reads the accumulator.
    #[must_use]
    pub fn new(a: &ElevationAccumulator) -> Self {
        let change = a.has_change();
        Self {
            low_meters: a.minimum_meters(),
            high_meters: a.maximum_meters(),
            gain_meters: change.then(|| a.gain_meters()),
            loss_meters: change.then(|| a.loss_meters()),
        }
    }
}

/// Everything derived from a route in one pass. Port of
/// `HikeRouteStatistics`.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct RouteStatistics {
    /// Number of points.
    pub point_count: usize,
    /// First timestamp.
    pub start: Option<f64>,
    /// Last timestamp recorded.
    pub end: Option<f64>,
    /// Seconds from first stamp to last, if the clock ran forward.
    pub duration: Option<f64>,
    /// Seconds of that spent moving.
    pub moving_duration: Option<f64>,
    /// Elevation figures.
    pub elevation: RouteElevationSummary,
    /// Timed distance over the whole clock.
    pub average_meters_per_second: Option<f64>,
    /// Timed distance over the moving clock.
    pub moving_average_meters_per_second: Option<f64>,
    /// Fastest sustained pace.
    pub max_meters_per_second: Option<f64>,
    /// Metres of the route that were inferred.
    pub inferred_meters: Option<f64>,
}

/// Takes the route one point at a time. Port of
/// `HikeRouteStatistics.Builder`.
#[derive(Debug, Clone)]
pub struct StatisticsBuilder {
    distance_meters: f64,
    point_count: usize,
    coverage: TimedCoverage,
    elevation: ElevationAccumulator,
    moving: MovingTimeAccumulator,
    sustained: SustainedSpeedAccumulator,
    inferred_meters: f64,
}

impl StatisticsBuilder {
    /// A builder for a route of the given total length.
    #[must_use]
    pub fn new(distance_meters: f64) -> Self {
        Self {
            distance_meters,
            point_count: 0,
            coverage: TimedCoverage::default(),
            elevation: ElevationAccumulator::default(),
            moving: MovingTimeAccumulator::default(),
            sustained: SustainedSpeedAccumulator::default(),
            inferred_meters: 0.0,
        }
    }

    /// `segment_meters` is the length of the leg arriving at `point`, 0 for
    /// the first.
    pub fn consume(&mut self, point: &RoutePoint, segment_meters: f64) {
        self.point_count += 1;
        self.coverage.record(point.timestamp, segment_meters);
        self.elevation.record_point(point);
        self.moving.record(point);
        self.sustained.record(point);
        if point.inferred {
            self.inferred_meters += segment_meters;
        }
    }

    /// Closes the builder.
    #[must_use]
    pub fn finish(self) -> RouteStatistics {
        let elapsed = clock(self.coverage.first_timestamp, self.coverage.last_timestamp);
        let moving = elapsed.and_then(|e| {
            let m = swift_min(self.moving.seconds(), e);
            (m > 0.0).then_some(m)
        });
        let timed_distance = self.distance_meters * self.coverage.fraction();
        RouteStatistics {
            point_count: self.point_count,
            start: self.coverage.first_timestamp,
            end: self.coverage.last_timestamp,
            duration: elapsed,
            moving_duration: moving,
            elevation: RouteElevationSummary::new(&self.elevation),
            average_meters_per_second: elapsed.map(|e| timed_distance / e),
            moving_average_meters_per_second: moving.map(|m| timed_distance / m),
            max_meters_per_second: self.sustained.meters_per_second(),
            inferred_meters: (self.inferred_meters > 0.0).then_some(self.inferred_meters),
        }
    }
}

fn clock(first: Option<f64>, last: Option<f64>) -> Option<f64> {
    match (first, last) {
        (Some(f), Some(l)) if l > f => Some(l - f),
        _ => None,
    }
}

/// Seconds from the first stamp to the last, or `None` unless the clock ran
/// forward. Port of `HikeRouteStatistics.duration(of:)`.
#[must_use]
pub fn duration_of(route: &[RoutePoint]) -> Option<f64> {
    clock(route.iter().find_map(|p| p.timestamp), route.iter().rev().find_map(|p| p.timestamp))
}

/// Statistics of a whole route in one batch call, the distance taken as the
/// left-fold sum of its legs (pauses excluded).
#[must_use]
pub fn route_statistics(route: &[RoutePoint]) -> RouteStatistics {
    route_statistics_with_distance(route, crate::route::length_meters(route))
}

/// As [`route_statistics`], with a caller-supplied total length (the Swift
/// `init(distanceMeters:route:)`).
#[must_use]
pub fn route_statistics_with_distance(route: &[RoutePoint], distance_meters: f64) -> RouteStatistics {
    let mut builder = StatisticsBuilder::new(distance_meters);
    let mut previous: Option<&RoutePoint> = None;
    for point in route {
        builder.consume(point, previous.map_or(0.0, |p| point.leg_meters(p)));
        previous = Some(point);
    }
    builder.finish()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A walk due east at `speed` m/s, one fix per `step` seconds.
    fn walk(n: usize, step: f64, speed: f64) -> Vec<RoutePoint> {
        let deg_per_m = 1.0 / 111_195.080_233_532_9;
        (0..n)
            .map(|i| RoutePoint {
                timestamp: Some(1_700_000_000.0 + i as f64 * step),
                ..RoutePoint::at(0.0, i as f64 * step * speed * deg_per_m)
            })
            .collect()
    }

    #[test]
    fn empty_route() {
        let s = route_statistics(&[]);
        assert_eq!(s, RouteStatistics::default());
    }

    #[test]
    fn steady_walk() {
        let route = walk(121, 10.0, 1.5); // 20 minutes
        let s = route_statistics(&route);
        assert_eq!(s.point_count, 121);
        assert_eq!(s.duration, Some(1200.0));
        assert!((s.moving_duration.unwrap() - 1200.0).abs() < 1e-9);
        assert!((s.average_meters_per_second.unwrap() - 1.5).abs() < 1e-3);
        let max = s.max_meters_per_second.unwrap();
        assert!((max - 1.5).abs() < 1e-3, "{max}");
    }

    #[test]
    fn standing_still_is_not_moving() {
        let mut route = walk(30, 10.0, 1.5);
        let last = *route.last().unwrap();
        for i in 1..=60 {
            route.push(RoutePoint { timestamp: Some(last.timestamp.unwrap() + f64::from(i) * 10.0), ..last });
        }
        let s = route_statistics(&route);
        let moving = s.moving_duration.unwrap();
        assert!(moving < s.duration.unwrap() * 0.5, "{moving}");
    }

    #[test]
    fn untimed_route_has_no_clock() {
        let route = vec![RoutePoint::at(0.0, 0.0), RoutePoint::at(0.0, 0.01)];
        let s = route_statistics(&route);
        assert_eq!(s.duration, None);
        assert_eq!(s.average_meters_per_second, None);
        assert_eq!(duration_of(&route), None);
    }

    #[test]
    fn clock_must_run_forward() {
        let mut route = walk(3, 10.0, 1.0);
        route[2].timestamp = Some(0.0);
        assert_eq!(route_statistics(&route).duration, None);
    }

    #[test]
    fn coverage_cuts_the_distance_to_the_timed_part() {
        // 4 legs; only the last two carry a clock.
        let mut c = TimedCoverage::default();
        c.record(None, 0.0);
        c.record(None, 100.0);
        c.record(Some(0.0), 100.0);
        c.record(Some(10.0), 100.0);
        c.record(Some(20.0), 100.0);
        // The leg arriving at the first stamp is never timed: 200 of 400.
        assert_eq!(c.fraction(), 0.5);
        // The untimed tail is never claimed.
        c.record(None, 400.0);
        assert!((c.fraction() - 200.0 / 800.0).abs() < 1e-15);
        assert_eq!(TimedCoverage::default().fraction(), 1.0);
    }

    #[test]
    fn a_teleport_is_not_a_speed() {
        // 2 hours of a walk, with one 50 km jump: no window may span it.
        let mut route = walk(60, 10.0, 1.4);
        for p in route.iter_mut().skip(30) {
            p.lon += 0.5;
        }
        let max = route_statistics(&route).max_meters_per_second.unwrap();
        assert!(max < 2.0, "{max}");
    }

    #[test]
    fn paused_leg_adds_no_distance_or_moving_time() {
        let mut route = walk(20, 10.0, 1.5);
        route[10].paused = true;
        route[10].lon += 1.0; // a drive across the pause
        for p in route.iter_mut().skip(11) {
            p.lon += 1.0;
        }
        let s = route_statistics(&route);
        let d = crate::route::length_meters(&route);
        assert!(d < 1000.0, "{d}");
        assert!(s.average_meters_per_second.unwrap() < 2.0);
    }

    #[test]
    fn inferred_meters() {
        let mut route = walk(5, 10.0, 1.5);
        route[2].inferred = true;
        route[3].inferred = true;
        let s = route_statistics(&route);
        let expected = route[2].leg_meters(&route[1]) + route[3].leg_meters(&route[2]);
        assert_eq!(s.inferred_meters, Some(expected));
    }

    #[test]
    fn duration_of_uses_first_and_last_stamp() {
        let mut route = walk(5, 10.0, 1.5);
        route[0].timestamp = None;
        route[4].timestamp = None;
        assert_eq!(duration_of(&route), Some(20.0));
    }
}
