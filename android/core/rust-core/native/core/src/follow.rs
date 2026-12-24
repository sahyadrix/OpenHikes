//! The watch's route tracker: a port of Swift `WatchRouteTracker`.
//!
//! Stateful (it remembers the last match), so it is exposed as an object whose
//! [`WatchRouteTracker::advance_batch`] takes a whole stream of fixes in one
//! call. Its geodesy is the Swift `WatchGeodesy`, which differs from
//! `RouteGeometry` in two harmless-but-real details (see
//! `docs/NUMERICAL_DIFFERENCES.md`): the haversine is clamped with
//! `clamped(to: 0...1)` (NaN becomes 0) and the segment bearing is the raw
//! `atan2` in `-180..=180`.

use crate::geo::{EARTH_RADIUS_METERS, LatLon, clamped, normalized_longitude_delta, project, swift_max, swift_min};
use crate::profile::{
    CONTINUITY_SEARCH_RADIUS_METERS, COURSE_AGREEMENT_DEGREES, FOLLOW_MATCH_THRESHOLD_METERS, RouteProfile, progress_fraction,
    progress_remaining,
};
use core::f64::consts::PI;
use std::collections::BTreeSet;

/// How close two legs' distances from the last match must be for it to have
/// nothing to say.
pub const CONTINUITY_TIE_METERS: f64 = 1.0;

/// One point of the package sent to the watch.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WatchTrailPoint {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Height in metres, if known.
    pub elevation_meters: Option<f64>,
}

/// What one fix resolved to.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Position {
    /// On the trail's own scale.
    pub distance_along_route_meters: f64,
    /// Trail metres still to go.
    pub remaining_meters: f64,
    /// `0..=1`.
    pub fraction_complete: f64,
    /// Distance from the fix to the line.
    pub off_route_meters: f64,
    /// The trail's height where the fix matched.
    pub trail_elevation_meters: Option<f64>,
    /// Within the match threshold.
    pub is_on_trail: bool,
}

#[derive(Debug, Clone, Copy)]
struct Candidate {
    line_distance: f64,
    off_route_meters: f64,
    elevation_meters: Option<f64>,
    runs_with_the_hiker: bool,
}

struct Scan {
    winner: Candidate,
    closest_off_route_meters: f64,
}

/// Where along a trail somebody is standing.
#[derive(Debug, Clone)]
pub struct WatchRouteTracker {
    points: Vec<WatchTrailPoint>,
    line_distances: Vec<f64>,
    paused_segments: BTreeSet<usize>,
    scale: f64,
    total_distance_meters: f64,
    anchor: Option<f64>,
    forgotten_anchor: Option<f64>,
}

fn watch_distance(a: LatLon, b: LatLon) -> f64 {
    let start = a.lat * PI / 180.0;
    let end = b.lat * PI / 180.0;
    let lat_delta = (b.lat - a.lat) * PI / 180.0;
    let lon_delta = normalized_longitude_delta(b.lon - a.lon) * PI / 180.0;
    let lat_term = libm::sin(lat_delta / 2.0);
    let lon_term = libm::sin(lon_delta / 2.0);
    let haversine = lat_term * lat_term + libm::cos(start) * libm::cos(end) * lon_term * lon_term;
    let bounded = clamped(haversine, 0.0, 1.0);
    2.0 * EARTH_RADIUS_METERS * libm::atan2(libm::sqrt(bounded), libm::sqrt(1.0 - bounded))
}

fn is_course(degrees: Option<f64>) -> bool {
    degrees.is_some_and(|d| d.is_finite() && d >= 0.0)
}

impl WatchRouteTracker {
    /// Builds the tracker from the package the phone sends.
    #[must_use]
    pub fn new(points: Vec<WatchTrailPoint>, paused_legs: &[usize], total_distance_meters: f64) -> Self {
        let paused: BTreeSet<usize> = paused_legs.iter().copied().collect();
        let mut cumulative = Vec::with_capacity(points.len());
        let mut running = 0.0;
        for (index, point) in points.iter().enumerate() {
            if index > 0 && !paused.contains(&(index - 1)) {
                let prev = points[index - 1];
                running += watch_distance(LatLon::new(prev.lat, prev.lon), LatLon::new(point.lat, point.lon));
            }
            cumulative.push(running);
        }
        let total = if total_distance_meters > 0.0 { total_distance_meters } else { running };
        let scale = if running > 0.0 && total_distance_meters > 0.0 { total_distance_meters / running } else { 1.0 };
        Self {
            points,
            line_distances: cumulative,
            paused_segments: paused,
            scale,
            total_distance_meters: total,
            anchor: None,
            forgotten_anchor: None,
        }
    }

    /// Whether there is a line to match against.
    #[must_use]
    pub fn is_usable(&self) -> bool {
        self.points.len() > 1
    }

    /// Trail distance of a coordinate matched onto leg `leg`, or `None` for a
    /// leg the line does not have.
    #[must_use]
    pub fn trail_distance_on_leg(&self, lat: f64, lon: f64, leg: usize) -> Option<f64> {
        if leg + 1 >= self.points.len() {
            return None;
        }
        let (s, e) = (self.points[leg], self.points[leg + 1]);
        let p = project(LatLon::new(lat, lon), LatLon::new(s.lat, s.lon), LatLon::new(e.lat, e.lon));
        let along = self.line_distances[leg] + (self.line_distances[leg + 1] - self.line_distances[leg]) * p.fraction;
        Some(swift_min(swift_max(along * self.scale, 0.0), self.total_distance_meters))
    }

    /// Forgets where the hiker was, so the next fix is looked for along the
    /// whole trail.
    pub fn forget_position(&mut self) {
        if let Some(a) = self.anchor {
            self.forgotten_anchor = Some(a);
        }
        self.anchor = None;
    }

    /// Matches one fix, or `None` with no line to match against.
    pub fn advance(&mut self, lat: f64, lon: f64, course_degrees: Option<f64>) -> Option<Position> {
        let m = self.nearest(lat, lon, course_degrees)?;
        let is_on_trail = m.off_route_meters <= FOLLOW_MATCH_THRESHOLD_METERS;
        if is_on_trail && (self.anchor.is_some() || is_course(course_degrees)) {
            self.anchor = Some(m.line_distance);
        }
        let along = swift_min(swift_max(m.line_distance * self.scale, 0.0), self.total_distance_meters);
        Some(Position {
            distance_along_route_meters: along,
            remaining_meters: progress_remaining(along, self.total_distance_meters),
            fraction_complete: progress_fraction(along, self.total_distance_meters).unwrap_or(0.0),
            off_route_meters: m.off_route_meters,
            trail_elevation_meters: m.elevation_meters,
            is_on_trail,
        })
    }

    /// Matches a whole stream of fixes in one call. `courses` must be empty
    /// or as long as `fixes`.
    ///
    /// # Errors
    /// [`crate::error::InputError::LengthMismatch`] on a length mismatch.
    pub fn advance_batch(&mut self, fixes: &[LatLon], courses: &[Option<f64>]) -> Result<Vec<Option<Position>>, crate::error::InputError> {
        if !courses.is_empty() && courses.len() != fixes.len() {
            return Err(crate::error::InputError::LengthMismatch { field: "courses" });
        }
        Ok(fixes.iter().enumerate().map(|(i, f)| self.advance(f.lat, f.lon, courses.get(i).copied().flatten())).collect())
    }

    fn nearest(&self, lat: f64, lon: f64, course: Option<f64>) -> Option<Candidate> {
        let windowed = self
            .anchor
            .and_then(|a| self.scan(lat, lon, course, Some((a - CONTINUITY_SEARCH_RADIUS_METERS, a + CONTINUITY_SEARCH_RADIUS_METERS))));
        if let Some(w) = &windowed {
            if w.winner.off_route_meters <= FOLLOW_MATCH_THRESHOLD_METERS {
                return Some(w.winner);
            }
        }
        let whole = self.scan(lat, lon, course, None);
        if let (Some(w), Some(r)) = (&windowed, &whole) {
            if RouteProfile::keeps_window_reading(w.closest_off_route_meters, r.closest_off_route_meters) {
                return Some(w.winner);
            }
        }
        whole.map(|s| s.winner)
    }

    fn scan(&self, lat: f64, lon: f64, course: Option<f64>, window: Option<(f64, f64)>) -> Option<Scan> {
        if self.points.len() <= 1 {
            return None;
        }
        let fix = LatLon::new(lat, lon);
        let mut closest = f64::INFINITY;
        let mut contenders: Vec<Candidate> = Vec::new();
        for index in 0..self.points.len() - 1 {
            if self.paused_segments.contains(&index) {
                continue;
            }
            if let Some((lo, hi)) = window {
                if self.line_distances[index + 1] < lo || self.line_distances[index] > hi {
                    continue;
                }
            }
            let (s, e) = (self.points[index], self.points[index + 1]);
            let p = project(fix, LatLon::new(s.lat, s.lon), LatLon::new(e.lat, e.lon));
            if !(p.off_route_meters <= RouteProfile::tie_break_bar(closest, FOLLOW_MATCH_THRESHOLD_METERS)) {
                continue;
            }
            closest = swift_min(closest, p.off_route_meters);
            let segment_length = self.line_distances[index + 1] - self.line_distances[index];
            let runs = is_course(course) && (p.dx != 0.0 || p.dy != 0.0) && {
                let bearing = libm::atan2(p.dx, p.dy) * 180.0 / PI;
                let mut difference = (bearing - course.unwrap_or(0.0)).abs() % 360.0;
                if difference > 180.0 {
                    difference = 360.0 - difference;
                }
                difference < COURSE_AGREEMENT_DEGREES
            };
            contenders.push(Candidate {
                line_distance: self.line_distances[index] + segment_length * p.fraction,
                off_route_meters: p.off_route_meters,
                elevation_meters: leg_elevation(s, e, p.fraction),
                runs_with_the_hiker: runs,
            });
        }
        let bar = RouteProfile::tie_break_bar(closest, FOLLOW_MATCH_THRESHOLD_METERS);
        contenders.retain(|c| !(c.off_route_meters > bar));
        self.preferred(&contenders).map(|winner| Scan { winner, closest_off_route_meters: closest })
    }

    fn preferred(&self, contenders: &[Candidate]) -> Option<Candidate> {
        if contenders.len() <= 1 {
            return contenders.first().copied();
        }
        let agreeing: Vec<Candidate> = contenders.iter().filter(|c| c.runs_with_the_hiker).copied().collect();
        let shortlist: &[Candidate] = if agreeing.is_empty() { contenders } else { &agreeing };
        let Some(anchor) = self.anchor.or(self.forgotten_anchor) else {
            return shortlist.first().copied();
        };
        let mut best = *shortlist.first()?;
        for c in &shortlist[1..] {
            let left = (c.line_distance - anchor).abs();
            let right = (best.line_distance - anchor).abs();
            if (left - right).abs() > CONTINUITY_TIE_METERS && left < right {
                best = *c;
            }
        }
        Some(best)
    }
}

fn leg_elevation(start: WatchTrailPoint, end: WatchTrailPoint, fraction: f64) -> Option<f64> {
    match (start.elevation_meters, end.elevation_meters) {
        (Some(low), Some(high)) => Some(low + (high - low) * fraction),
        (Some(low), None) => Some(low),
        (None, Some(high)) => Some(high),
        (None, None) => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEG_PER_M: f64 = 1.0 / 111_195.080_233_532_9;

    fn pt(east: f64, north: f64, ele: Option<f64>) -> WatchTrailPoint {
        WatchTrailPoint { lat: north * DEG_PER_M, lon: east * DEG_PER_M, elevation_meters: ele }
    }

    fn straight() -> WatchRouteTracker {
        let pts = (0..=10).map(|i| pt(i as f64 * 100.0, 0.0, Some(i as f64 * 10.0))).collect();
        WatchRouteTracker::new(pts, &[], 1000.0)
    }

    #[test]
    fn matches_along_a_straight_line() {
        let mut t = straight();
        let p = t.advance(0.0 + 2.0 * DEG_PER_M, 450.0 * DEG_PER_M, None).unwrap();
        assert!((p.distance_along_route_meters - 450.0).abs() < 0.1);
        assert!((p.fraction_complete - 0.45).abs() < 1e-3);
        assert!(p.is_on_trail);
        assert!((p.trail_elevation_meters.unwrap() - 45.0).abs() < 0.1);
        assert!((p.remaining_meters - 550.0).abs() < 0.1);
    }

    #[test]
    fn off_trail_is_reported_not_hidden() {
        let mut t = straight();
        let p = t.advance(180.0 * DEG_PER_M, 500.0 * DEG_PER_M, None).unwrap();
        assert!(!p.is_on_trail);
        assert!((p.off_route_meters - 180.0).abs() < 0.5);
    }

    #[test]
    fn scale_follows_the_package_length() {
        let pts = (0..=10).map(|i| pt(i as f64 * 100.0, 0.0, None)).collect();
        let mut t = WatchRouteTracker::new(pts, &[], 2000.0); // trail twice the line
        let p = t.advance(0.0, 500.0 * DEG_PER_M, None).unwrap();
        assert!((p.distance_along_route_meters - 1000.0).abs() < 0.2);
    }

    #[test]
    fn unusable_with_one_point() {
        let mut t = WatchRouteTracker::new(vec![pt(0.0, 0.0, None)], &[], 0.0);
        assert!(!t.is_usable());
        assert!(t.advance(0.0, 0.0, None).is_none());
    }

    fn out_and_back() -> WatchRouteTracker {
        let mut pts: Vec<_> = (0..=10).map(|i| pt(i as f64 * 100.0, 0.0, None)).collect();
        pts.extend((0..=10).rev().map(|i| pt(i as f64 * 100.0, 4.0, None)));
        WatchRouteTracker::new(pts, &[], 0.0)
    }

    #[test]
    fn course_picks_the_leg_on_an_out_and_back() {
        let mut t = out_and_back();
        let west = t.advance(2.0 * DEG_PER_M, 500.0 * DEG_PER_M, Some(270.0)).unwrap();
        assert!(west.distance_along_route_meters > 1000.0, "{west:?}");
        let mut t = out_and_back();
        let east = t.advance(2.0 * DEG_PER_M, 500.0 * DEG_PER_M, Some(90.0)).unwrap();
        assert!(east.distance_along_route_meters < 600.0, "{east:?}");
    }

    #[test]
    fn a_guess_between_legs_is_not_kept() {
        let mut t = out_and_back();
        let first = t.advance(2.0 * DEG_PER_M, 500.0 * DEG_PER_M, None).unwrap();
        assert!(first.distance_along_route_meters < 600.0);
        assert!(t.anchor.is_none());
        t.advance(2.0 * DEG_PER_M, 500.0 * DEG_PER_M, Some(90.0)).unwrap();
        assert!(t.anchor.is_some());
    }

    #[test]
    fn negative_course_means_no_course() {
        assert!(!is_course(Some(-1.0)));
        assert!(!is_course(Some(f64::NAN)));
        assert!(is_course(Some(0.0)));
    }

    #[test]
    fn forgotten_anchor_is_only_a_tie_break() {
        let mut t = out_and_back();
        t.advance(2.0 * DEG_PER_M, 900.0 * DEG_PER_M, Some(270.0)).unwrap();
        let before = t.anchor;
        t.forget_position();
        assert!(t.anchor.is_none() && t.forgotten_anchor == before);
    }

    #[test]
    fn paused_legs_are_never_matched_and_add_no_distance() {
        let pts = vec![pt(0.0, 0.0, None), pt(100.0, 0.0, None), pt(50_000.0, 0.0, None), pt(50_100.0, 0.0, None)];
        let mut t = WatchRouteTracker::new(pts, &[1], 0.0);
        let p = t.advance(0.0, 25_000.0 * DEG_PER_M, None).unwrap();
        assert!(p.off_route_meters > 20_000.0);
        let q = t.advance(0.0, 50_050.0 * DEG_PER_M, None).unwrap();
        assert!((q.distance_along_route_meters - 150.0).abs() < 0.5, "{q:?}");
    }

    #[test]
    fn batch_equals_sequential() {
        let fixes: Vec<LatLon> = (0..40).map(|i| LatLon::new(2.0 * DEG_PER_M, i as f64 * 25.0 * DEG_PER_M)).collect();
        let mut a = straight();
        let mut b = straight();
        let batch = a.advance_batch(&fixes, &[]).unwrap();
        let seq: Vec<_> = fixes.iter().map(|f| b.advance(f.lat, f.lon, None)).collect();
        assert_eq!(batch, seq);
        assert!(a.advance_batch(&fixes, &[None]).is_err());
    }

    #[test]
    fn trail_distance_on_a_leg() {
        let t = straight();
        let d = t.trail_distance_on_leg(0.0, 250.0 * DEG_PER_M, 2).unwrap();
        assert!((d - 250.0).abs() < 0.1);
        assert_eq!(t.trail_distance_on_leg(0.0, 0.0, 10), None);
    }
}
