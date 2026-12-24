//! Precomputed distance/elevation index of a route and live-fix matching:
//! a port of Swift `RouteProfile`, `RouteProfile+Climb` and `RouteProgress`.
//!
//! Build once in O(n), then ask in O(log n) (distance lookups) or O(n)
//! (matching a fix onto the trail). Matching is also offered as a *batch*
//! ([`RouteProfile::match_batch`]) so a recorded fix stream crosses FFI once.

use crate::elevation::ElevationAccumulator;
use crate::geo::{LatLon, SegmentProjection, bearing_difference, clamped, distance_meters, interpolate, project, swift_max, swift_min};
use crate::route::RoutePoint;
use crate::stats::RouteElevationSummary;
use crate::trail_runs::TrailRuns;
use std::collections::BTreeSet;

/// How far off the route (metres) a fix can be and still count as on trail.
pub const FOLLOW_MATCH_THRESHOLD_METERS: f64 = 75.0;
/// How far a segment's direction may differ from the hiker's course.
pub const COURSE_AGREEMENT_DEGREES: f64 = 90.0;
/// How much farther off-route a segment may project and still be tied.
pub const TIE_BREAK_TOLERANCE_METERS: f64 = 20.0;
/// How far along the route either side of the last match a fix is searched
/// before the whole route is.
pub const CONTINUITY_SEARCH_RADIUS_METERS: f64 = 1000.0;
/// Upper bound on how many points the elevation chart is asked to draw.
pub const PLOTTED_SAMPLE_BUDGET: usize = 500;

/// One point on the elevation profile.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ElevationSample {
    /// Metres from the start.
    pub distance_meters: f64,
    /// Height in metres.
    pub elevation: f64,
    /// A pause falls between this sample and the one plotted before it.
    pub resumes_after_pause: bool,
    /// How many route samples before this one stand at the same distance.
    pub repeat_index: usize,
}

/// How much of the route a fix may be searched against.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchScope {
    /// Fall back to the rest of the route when the window holds nothing.
    WholeRoute,
    /// Stay inside the window around the last match.
    ContinuityWindow,
}

/// Where a fix landed on the route.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct NearestMatch {
    /// Metres along the route.
    pub distance_along_route: f64,
    /// Metres between the fix and the route.
    pub off_route_meters: f64,
    /// The projected point on the route.
    pub coordinate: LatLon,
}

#[derive(Debug, Clone, Copy)]
struct ClimbMark {
    distance_meters: f64,
    gain_meters: f64,
    loss_meters: f64,
}

#[derive(Debug, Clone, Copy)]
struct Candidate {
    distance_along_route: f64,
    segment_index: usize,
    projection: SegmentProjection,
}

impl Candidate {
    fn off(&self) -> f64 {
        self.projection.off_route_meters
    }
}

/// Distance/elevation index of one route.
#[derive(Debug, Clone)]
pub struct RouteProfile {
    coordinates: Vec<LatLon>,
    distances: Vec<f64>,
    samples: Vec<ElevationSample>,
    sample_distances: Vec<f64>,
    pause_distances: Vec<f64>,
    elevation: RouteElevationSummary,
    climb_marks: Vec<ClimbMark>,
    paused_segments: BTreeSet<usize>,
}

/// Clamped fraction `0..=1`, `None` for a route with no length.
#[must_use]
pub fn progress_fraction(distance: f64, total: f64) -> Option<f64> {
    (total > 0.0).then(|| clamped(distance / total, 0.0, 1.0))
}

/// Distance still to walk, never below zero.
#[must_use]
pub fn progress_remaining(distance: f64, total: f64) -> f64 {
    swift_max(0.0, total - distance)
}

fn partitioning_index(sorted: &[f64], pred: impl Fn(f64) -> bool) -> usize {
    sorted.partition_point(|d| !pred(*d))
}

impl RouteProfile {
    /// Builds the profile in one pass.
    #[must_use]
    pub fn new(route: &[RoutePoint]) -> Self {
        let paused_segments: BTreeSet<usize> = TrailRuns::of_route(route).paused_legs.into_iter().collect();
        let mut coordinates = Vec::with_capacity(route.len());
        let mut distances = Vec::with_capacity(route.len());
        let mut route_samples: Vec<ElevationSample> = Vec::new();
        let mut pause_distances: Vec<f64> = Vec::new();
        let mut elevations = ElevationAccumulator::default();
        let mut climb_marks = Vec::new();

        let mut cumulative = 0.0;
        let mut previous: Option<&RoutePoint> = None;
        let mut repeat_index = 0usize;
        let mut last_sample_distance: Option<f64> = None;
        for (index, point) in route.iter().enumerate() {
            let segment = previous.map_or(0.0, |p| point.leg_meters(p));
            cumulative += segment;
            previous = Some(point);
            coordinates.push(point.coordinate());
            distances.push(cumulative);
            let resumes = index > 0 && paused_segments.contains(&(index - 1));
            if resumes && pause_distances.last() != Some(&cumulative) {
                pause_distances.push(cumulative);
            }
            elevations.record_point(point);
            if let Some(h) = point.elevation.filter(|h| h.is_finite()) {
                repeat_index = if last_sample_distance == Some(cumulative) { repeat_index + 1 } else { 0 };
                last_sample_distance = Some(cumulative);
                append_sample(
                    &mut route_samples,
                    ElevationSample { distance_meters: cumulative, elevation: h, resumes_after_pause: resumes, repeat_index },
                    false,
                );
                climb_marks.push(ClimbMark {
                    distance_meters: cumulative,
                    gain_meters: elevations.gain_meters(),
                    loss_meters: elevations.loss_meters(),
                });
            }
        }

        let samples = downsampled_for_drawing(&route_samples);
        let sample_distances = samples.iter().map(|s| s.distance_meters).collect();
        Self {
            coordinates,
            distances,
            samples,
            sample_distances,
            pause_distances,
            elevation: RouteElevationSummary::new(&elevations),
            climb_marks,
            paused_segments,
        }
    }

    /// All route coordinates.
    #[must_use]
    pub fn coordinates(&self) -> &[LatLon] {
        &self.coordinates
    }
    /// Cumulative walked metres, aligned with the coordinates.
    #[must_use]
    pub fn distances(&self) -> &[f64] {
        &self.distances
    }
    /// Plotted elevation samples (at most [`PLOTTED_SAMPLE_BUDGET`] on long routes).
    #[must_use]
    pub fn samples(&self) -> &[ElevationSample] {
        &self.samples
    }
    /// Distinct distances where a pause falls.
    #[must_use]
    pub fn pause_distances(&self) -> &[f64] {
        &self.pause_distances
    }
    /// Elevation summary of the undownsampled route.
    #[must_use]
    pub fn elevation(&self) -> &RouteElevationSummary {
        &self.elevation
    }
    /// Full length in metres.
    #[must_use]
    pub fn total_distance_meters(&self) -> f64 {
        self.distances.last().copied().unwrap_or(0.0)
    }

    /// Min..max over the plotted samples.
    #[must_use]
    pub fn elevation_range(&self) -> Option<(f64, f64)> {
        let mut it = self.samples.iter().map(|s| s.elevation);
        let first = it.next()?;
        Some(it.fold((first, first), |(lo, hi), e| (lo.min(e), hi.max(e))))
    }

    /// Fraction along the route, clamped to `0..=1`.
    #[must_use]
    pub fn fraction_complete(&self, distance: f64) -> Option<f64> {
        progress_fraction(distance, self.total_distance_meters())
    }

    /// Distance still to walk.
    #[must_use]
    pub fn remaining_distance_meters(&self, distance: f64) -> f64 {
        progress_remaining(distance, self.total_distance_meters())
    }

    /// Map coordinate at a distance along the route. `None` for an empty
    /// route or a NaN target (Swift would trap on the latter).
    #[must_use]
    pub fn coordinate_at_distance(&self, target: f64) -> Option<LatLon> {
        let first_distance = *self.distances.first()?;
        let last_distance = *self.distances.last()?;
        let first_coordinate = *self.coordinates.first()?;
        if target.is_nan() {
            return None;
        }
        if target <= first_distance {
            return Some(first_coordinate);
        }
        if target >= last_distance {
            let i = partitioning_index(&self.distances, |d| d >= last_distance);
            return Some(self.coordinates[i]);
        }
        let upper = partitioning_index(&self.distances, |d| d >= target);
        // Only a route holding a NaN coordinate (so a NaN distance) can leave
        // `upper` at either end here; Swift traps on that route, we answer with
        // its last coordinate. See NUMERICAL_DIFFERENCES.md.
        let (Some(lower), true) = (upper.checked_sub(1), upper < self.distances.len()) else {
            return self.coordinates.last().copied();
        };
        let segment_length = self.distances[upper] - self.distances[lower];
        if !(segment_length > 0.0) {
            return Some(self.coordinates[upper]);
        }
        let fraction = (target - self.distances[lower]) / segment_length;
        Some(interpolate(self.coordinates[lower], self.coordinates[upper], fraction))
    }

    /// Batch form of [`Self::coordinate_at_distance`].
    #[must_use]
    pub fn coordinates_at_distances(&self, targets: &[f64]) -> Vec<Option<LatLon>> {
        targets.iter().map(|t| self.coordinate_at_distance(*t)).collect()
    }

    /// Elevation sample nearest to a distance along the route.
    #[must_use]
    pub fn sample_at_distance(&self, target: f64) -> Option<ElevationSample> {
        nearest_index(&self.sample_distances, target).map(|i| self.samples[i])
    }

    // ---- climb ------------------------------------------------------------

    /// Ascent and descent between two distances along the route, or `None`
    /// when fewer than two heights fall inside it.
    #[must_use]
    pub fn climb(&self, start: f64, end: f64) -> Option<(f64, f64)> {
        let lower = swift_min(start, end);
        let upper = swift_max(start, end);
        let first = self.climb_marks.partition_point(|m| !(m.distance_meters >= lower));
        let past_rel = self.climb_marks[first..].partition_point(|m| !(m.distance_meters > upper));
        let past = first + past_rel;
        if past - first < 2 {
            return None;
        }
        let entry = self.climb_marks[first];
        let exit = self.climb_marks[past - 1];
        Some((exit.gain_meters - entry.gain_meters, exit.loss_meters - entry.loss_meters))
    }

    /// What `stretches` climb and drop between them, added up.
    #[must_use]
    pub fn climb_over(&self, stretches: &[(f64, f64)]) -> Option<(f64, f64)> {
        let climbs: Vec<(f64, f64)> = stretches.iter().filter_map(|&(a, b)| self.climb(a, b)).collect();
        if climbs.is_empty() {
            return None;
        }
        Some(climbs.iter().fold((0.0, 0.0), |t, c| (t.0 + c.0, t.1 + c.1)))
    }

    // ---- matching ---------------------------------------------------------

    fn segments(&self) -> core::ops::Range<usize> {
        0..self.coordinates.len().saturating_sub(1)
    }

    /// Segments within the continuity radius of `reference_distance`.
    #[must_use]
    pub fn candidate_segment_range(&self, reference_distance: f64) -> core::ops::Range<usize> {
        let segment_count = self.coordinates.len().saturating_sub(1);
        if segment_count == 0 {
            return 0..0;
        }
        let total = self.total_distance_meters();
        let reference = swift_min(swift_max(reference_distance, 0.0), total);
        let lower_distance = swift_max(0.0, reference - CONTINUITY_SEARCH_RADIUS_METERS);
        let upper_distance = swift_min(total, reference + CONTINUITY_SEARCH_RADIUS_METERS);
        let first_at_or_after_lower = partitioning_index(&self.distances, |d| d >= lower_distance);
        let first_after_upper = partitioning_index(&self.distances, |d| d > upper_distance);
        let lower_segment = first_at_or_after_lower.saturating_sub(1);
        let upper_segment = segment_count.min((lower_segment + 1).max(first_after_upper));
        lower_segment..upper_segment
    }

    fn candidates(&self, coordinate: LatLon, range: core::ops::Range<usize>) -> Vec<Candidate> {
        let mut out = Vec::with_capacity(range.len());
        for index in range {
            if self.paused_segments.contains(&index) {
                continue;
            }
            let projection = project(coordinate, self.coordinates[index], self.coordinates[index + 1]);
            if !projection.off_route_meters.is_finite() {
                continue;
            }
            let mut along = self.distances[index] + projection.fraction * (self.distances[index + 1] - self.distances[index]);
            if along == self.distances[index] && index > 0 && self.paused_segments.contains(&(index - 1)) {
                along = along.next_up();
            }
            out.push(Candidate { distance_along_route: along, segment_index: index, projection });
        }
        out
    }

    fn closest(candidates: &[Candidate]) -> Option<Candidate> {
        let mut best: Option<Candidate> = None;
        for c in candidates {
            match best {
                Some(b) if !(c.off() < b.off()) => {}
                _ => best = Some(*c),
            }
        }
        best
    }

    /// How far off the route a projection may fall and still be tied with the
    /// closest one.
    #[must_use]
    pub fn tie_break_bar(closest_off_route_meters: f64, match_radius: f64) -> f64 {
        let bar = closest_off_route_meters + TIE_BREAK_TOLERANCE_METERS;
        if !(closest_off_route_meters <= match_radius) {
            return bar;
        }
        swift_min(bar, match_radius)
    }

    /// Whether a fix the continuity window held nothing on the trail for is
    /// still read in the window.
    #[must_use]
    pub fn keeps_window_reading(window_closest: f64, route_closest: f64) -> bool {
        route_closest <= FOLLOW_MATCH_THRESHOLD_METERS && window_closest <= route_closest + TIE_BREAK_TOLERANCE_METERS
    }

    fn tied(closest: &Candidate, candidates: &[Candidate], match_radius: f64) -> Vec<Candidate> {
        let bar = Self::tie_break_bar(closest.off(), match_radius);
        candidates.iter().filter(|c| c.off() <= bar).copied().collect()
    }

    fn runs(candidate: &Candidate, course: Option<f64>) -> bool {
        let Some(course) = course else {
            return false;
        };
        bearing_difference(course, candidate.projection.bearing_degrees()) < COURSE_AGREEMENT_DEGREES
    }

    fn break_tie(candidates: &[Candidate], closest: Candidate, anchor: f64, course: Option<f64>, match_radius: f64) -> Candidate {
        let mut tied = vec![closest];
        tied.extend(Self::tied(&closest, candidates, match_radius));
        let with_course: Vec<Candidate> = tied.iter().filter(|c| Self::runs(c, course)).copied().collect();
        let pool = if with_course.is_empty() { &tied } else { &with_course };
        let mut best: Option<Candidate> = None;
        for c in pool {
            match best {
                Some(b) if !((c.distance_along_route - anchor).abs() < (b.distance_along_route - anchor).abs()) => {}
                _ => best = Some(*c),
            }
        }
        best.unwrap_or(closest)
    }

    fn matched(&self, c: &Candidate) -> NearestMatch {
        NearestMatch {
            distance_along_route: c.distance_along_route,
            off_route_meters: c.off(),
            coordinate: interpolate(self.coordinates[c.segment_index], self.coordinates[c.segment_index + 1], c.projection.fraction),
        }
    }

    fn nearest_candidate(&self, coordinate: LatLon, reference: Option<f64>, course: Option<f64>, scope: SearchScope) -> Option<Candidate> {
        let segments = self.segments();
        let range = reference.map_or(segments.clone(), |r| self.candidate_segment_range(r));
        let mut candidates = self.candidates(coordinate, range.clone());
        let mut closest = Self::closest(&candidates);

        let window_closest = closest.map_or(f64::INFINITY, |c| c.off());
        if scope == SearchScope::WholeRoute && range != segments && window_closest > FOLLOW_MATCH_THRESHOLD_METERS {
            let mut whole = candidates.clone();
            whole.extend(self.candidates(coordinate, segments.start..range.start));
            whole.extend(self.candidates(coordinate, range.end..segments.end));
            let route_closest = Self::closest(&whole)?;
            if !Self::keeps_window_reading(window_closest, route_closest.off()) {
                closest = Some(route_closest);
                // Stable sort: ties keep window-first order, as Swift's does.
                whole.sort_by(|a, b| a.distance_along_route.partial_cmp(&b.distance_along_route).unwrap_or(core::cmp::Ordering::Equal));
                candidates = whole;
            }
        }
        let closest = closest?;
        Some(Self::break_tie(&candidates, closest, reference.unwrap_or(0.0), course, FOLLOW_MATCH_THRESHOLD_METERS))
    }

    /// The nearest point of the trail to `coordinate`. `None` for a route with
    /// no walked leg. See the Swift `RouteProfile.nearestPoint` documentation.
    #[must_use]
    pub fn nearest_point(
        &self,
        coordinate: LatLon,
        near: Option<f64>,
        heading: Option<f64>,
        heading_overrides_reference: bool,
        scope: SearchScope,
    ) -> Option<NearestMatch> {
        if self.coordinates.is_empty() {
            return None;
        }
        if self.coordinates.len() == 1 {
            let only = self.coordinates[0];
            return Some(NearestMatch { distance_along_route: 0.0, off_route_meters: distance_meters(coordinate, only), coordinate: only });
        }
        let course = if near.is_none() || heading_overrides_reference { heading } else { None };
        self.nearest_candidate(coordinate, near, course, scope).map(|c| self.matched(&c))
    }

    /// As [`Self::nearest_point`], with a usable course outranking continuity
    /// on every fix (the background feed and the watch).
    #[must_use]
    pub fn nearest_point_heading_first(&self, coordinate: LatLon, near: Option<f64>, heading: Option<f64>) -> Option<NearestMatch> {
        let (Some(reference), Some(heading)) = (near, heading) else {
            return self.nearest_point(coordinate, near, heading, false, SearchScope::WholeRoute);
        };
        if self.coordinates.len() <= 1 {
            return self.nearest_point(coordinate, near, Some(heading), false, SearchScope::WholeRoute);
        }
        let windowed = self.nearest_candidate(coordinate, Some(reference), Some(heading), SearchScope::WholeRoute)?;
        if Self::runs(&windowed, Some(heading)) {
            return Some(self.matched(&windowed));
        }
        let candidates = self.candidates(coordinate, self.segments());
        let Some(closest) = Self::closest(&candidates) else {
            return Some(self.matched(&windowed));
        };
        let route_wide = Self::break_tie(&candidates, closest, reference, Some(heading), FOLLOW_MATCH_THRESHOLD_METERS);
        if !(Self::runs(&route_wide, Some(heading)) && route_wide.off() <= FOLLOW_MATCH_THRESHOLD_METERS) {
            return Some(self.matched(&windowed));
        }
        Some(self.matched(&route_wide))
    }

    /// The nearest point as the plain search answers it with no reference,
    /// except that among the projections tied with the closest, the closest
    /// that `is_preferred` accepts wins.
    #[must_use]
    pub fn nearest_point_preferring(
        &self,
        coordinate: LatLon,
        match_radius: f64,
        is_preferred: impl Fn(f64) -> bool,
    ) -> Option<NearestMatch> {
        if self.coordinates.len() <= 1 {
            return self.nearest_point(coordinate, None, None, false, SearchScope::WholeRoute);
        }
        let candidates = self.candidates(coordinate, self.segments());
        let closest = Self::closest(&candidates)?;
        let tied: Vec<Candidate> =
            Self::tied(&closest, &candidates, match_radius).into_iter().filter(|c| is_preferred(c.distance_along_route)).collect();
        let preferred = Self::closest(&tied);
        let chosen = preferred.unwrap_or_else(|| Self::break_tie(&candidates, closest, 0.0, None, match_radius));
        Some(self.matched(&chosen))
    }

    /// Matches a whole stream of fixes in one call, each against the previous
    /// match as continuity reference (the live-follow loop), and returns one
    /// result per fix. `courses[i]` is the fix's heading, if it has one.
    ///
    /// `courses` must be empty or the same length as `fixes`.
    ///
    /// # Errors
    /// [`crate::error::InputError::LengthMismatch`] on a length mismatch.
    pub fn match_batch(
        &self,
        fixes: &[LatLon],
        courses: &[Option<f64>],
        initial_reference: Option<f64>,
    ) -> Result<Vec<Option<NearestMatch>>, crate::error::InputError> {
        if !courses.is_empty() && courses.len() != fixes.len() {
            return Err(crate::error::InputError::LengthMismatch { field: "courses" });
        }
        let mut reference = initial_reference;
        let mut out = Vec::with_capacity(fixes.len());
        for (i, fix) in fixes.iter().enumerate() {
            let heading = courses.get(i).copied().flatten();
            let m = self.nearest_point_heading_first(*fix, reference, heading);
            if let Some(m) = m {
                if m.off_route_meters <= FOLLOW_MATCH_THRESHOLD_METERS {
                    reference = Some(m.distance_along_route);
                }
            }
            out.push(m);
        }
        Ok(out)
    }
}

fn nearest_index(sorted: &[f64], target: f64) -> Option<usize> {
    let first = *sorted.first()?;
    let last = *sorted.last()?;
    if target.is_nan() {
        return None;
    }
    if target <= first {
        return Some(0);
    }
    if target >= last {
        return Some(partitioning_index(sorted, |d| d >= last));
    }
    let upper = partitioning_index(sorted, |d| d >= target);
    let lower = upper - 1;
    Some(if (sorted[upper] - target).abs() < (sorted[lower] - target).abs() { upper } else { lower })
}

fn append_sample(series: &mut Vec<ElevationSample>, sample: ElevationSample, merging_repeats: bool) {
    let Some(last) = series.last().copied() else {
        series.push(sample);
        return;
    };
    if !(sample.distance_meters <= last.distance_meters) {
        series.push(sample);
        return;
    }
    if sample.resumes_after_pause && !last.resumes_after_pause {
        series.push(sample);
    } else if last.resumes_after_pause || sample.resumes_after_pause || merging_repeats {
        let n = series.len();
        series[n - 1] = ElevationSample {
            distance_meters: sample.distance_meters,
            elevation: sample.elevation,
            resumes_after_pause: last.resumes_after_pause || sample.resumes_after_pause,
            repeat_index: sample.repeat_index,
        };
    } else {
        series.push(sample);
    }
}

fn downsampled_for_drawing(samples: &[ElevationSample]) -> Vec<ElevationSample> {
    let bucket_count = (PLOTTED_SAMPLE_BUDGET - 2) / 2;
    if samples.len() <= PLOTTED_SAMPLE_BUDGET || bucket_count == 0 {
        return samples.to_vec();
    }
    let last = samples.len() - 1;
    let mut picked: Vec<usize> = Vec::with_capacity(PLOTTED_SAMPLE_BUDGET);
    picked.push(0);
    let interior = last - 1;
    for bucket in 0..bucket_count {
        let start = 1 + interior * bucket / bucket_count;
        let end = 1 + interior * (bucket + 1) / bucket_count;
        if start >= end {
            continue;
        }
        let mut lowest = start;
        let mut highest = start;
        for index in start..end {
            if samples[index].elevation < samples[lowest].elevation {
                lowest = index;
            }
            if samples[index].elevation > samples[highest].elevation {
                highest = index;
            }
        }
        if lowest == highest {
            picked.push(lowest);
        } else {
            picked.push(lowest.min(highest));
            picked.push(lowest.max(highest));
        }
    }
    picked.push(last);

    let mut plotted: Vec<ElevationSample> = Vec::with_capacity(picked.len());
    let mut next_start = 0usize;
    for index in picked {
        let sample = samples[index];
        let resumes = samples[next_start..=index].iter().any(|s| s.resumes_after_pause);
        next_start = index + 1;
        append_sample(
            &mut plotted,
            ElevationSample {
                distance_meters: sample.distance_meters,
                elevation: sample.elevation,
                resumes_after_pause: resumes,
                repeat_index: sample.repeat_index,
            },
            true,
        );
    }
    plotted
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEG_PER_M: f64 = 1.0 / 111_195.080_233_532_9;

    /// A straight eastbound route, `n` points `step` metres apart.
    fn east(n: usize, step: f64) -> Vec<RoutePoint> {
        (0..n).map(|i| RoutePoint { elevation: Some(1000.0 + i as f64), ..RoutePoint::at(0.0, i as f64 * step * DEG_PER_M) }).collect()
    }

    fn fix(meters_east: f64, meters_north: f64) -> LatLon {
        LatLon::new(meters_north * DEG_PER_M, meters_east * DEG_PER_M)
    }

    #[test]
    fn distances_and_total() {
        let p = RouteProfile::new(&east(11, 100.0));
        assert!((p.total_distance_meters() - 1000.0).abs() < 1e-6);
        assert_eq!(p.distances().len(), 11);
        assert_eq!(p.distances()[0], 0.0);
    }

    #[test]
    fn coordinate_at_distance_interpolates() {
        let p = RouteProfile::new(&east(11, 100.0));
        let c = p.coordinate_at_distance(250.0).unwrap();
        assert!((c.lon - 250.0 * DEG_PER_M).abs() < 1e-9);
        assert_eq!(p.coordinate_at_distance(-5.0), Some(p.coordinates()[0]));
        assert_eq!(p.coordinate_at_distance(1e9), Some(p.coordinates()[10]));
        assert_eq!(p.coordinate_at_distance(f64::NAN), None);
    }

    #[test]
    fn progress() {
        assert_eq!(progress_fraction(5.0, 0.0), None);
        assert_eq!(progress_fraction(-5.0, 10.0), Some(0.0));
        assert_eq!(progress_fraction(50.0, 10.0), Some(1.0));
        assert_eq!(progress_remaining(50.0, 10.0), 0.0);
        assert_eq!(progress_remaining(4.0, 10.0), 6.0);
    }

    #[test]
    fn nearest_point_projects_and_measures() {
        let p = RouteProfile::new(&east(11, 100.0));
        let m = p.nearest_point(fix(350.0, 30.0), None, None, false, SearchScope::WholeRoute).unwrap();
        assert!((m.distance_along_route - 350.0).abs() < 0.01, "{m:?}");
        assert!((m.off_route_meters - 30.0).abs() < 0.01, "{m:?}");
    }

    #[test]
    fn out_and_back_follows_the_reference_not_the_other_leg() {
        // Out 0..1000 east, back along the same line with a 5 m offset.
        let mut route = east(11, 100.0);
        for i in (0..10).rev() {
            let mut q = route[i];
            q.lat = 5.0 * DEG_PER_M;
            route.push(q);
        }
        let p = RouteProfile::new(&route);
        let total = p.total_distance_meters();
        let f = fix(500.0, 2.0);
        let outbound = p.nearest_point(f, Some(500.0), None, false, SearchScope::WholeRoute).unwrap();
        assert!((outbound.distance_along_route - 500.0).abs() < 1.0);
        let inbound = p.nearest_point(f, Some(total - 500.0), None, false, SearchScope::WholeRoute).unwrap();
        assert!((inbound.distance_along_route - (total - 500.0)).abs() < 1.0);
        // With no reference, the earliest leg; with a course heading west, the
        // return leg.
        let first = p.nearest_point(f, None, None, false, SearchScope::WholeRoute).unwrap();
        assert!((first.distance_along_route - 500.0).abs() < 1.0);
        let west = p.nearest_point(f, None, Some(270.0), false, SearchScope::WholeRoute).unwrap();
        assert!(west.distance_along_route > total / 2.0, "{west:?}");
    }

    #[test]
    fn heading_first_turns_back_onto_the_return_leg() {
        let mut route = east(11, 100.0);
        for i in (0..10).rev() {
            let mut q = route[i];
            q.lat = 5.0 * DEG_PER_M;
            route.push(q);
        }
        let p = RouteProfile::new(&route);
        let m = p.nearest_point_heading_first(fix(500.0, 4.0), Some(500.0), Some(270.0)).unwrap();
        assert!(m.distance_along_route > p.total_distance_meters() / 2.0, "{m:?}");
    }

    #[test]
    fn window_then_whole_route_when_far_from_the_reference() {
        let p = RouteProfile::new(&east(101, 100.0)); // 10 km
        let m = p.nearest_point(fix(8000.0, 1.0), Some(100.0), None, false, SearchScope::WholeRoute).unwrap();
        assert!((m.distance_along_route - 8000.0).abs() < 0.1);
        let stay = p.nearest_point(fix(8000.0, 1.0), Some(100.0), None, false, SearchScope::ContinuityWindow).unwrap();
        assert!(stay.distance_along_route < 1200.0);
    }

    #[test]
    fn pauses_are_never_matched_against() {
        let mut route = east(5, 100.0);
        for p in route.iter_mut().skip(2) {
            p.lon += 0.5; // a drive
        }
        route[2].paused = true;
        let p = RouteProfile::new(&route);
        assert_eq!(p.pause_distances().len(), 1);
        // A fix in the middle of the drive is far from both pieces.
        let m = p.nearest_point(LatLon::new(0.0, 0.25), None, None, false, SearchScope::WholeRoute).unwrap();
        assert!(m.off_route_meters > 10_000.0, "{m:?}");
    }

    #[test]
    fn climb_between_distances() {
        let p = RouteProfile::new(&east(11, 100.0));
        let (g, l) = p.climb(150.0, 750.0).unwrap();
        assert_eq!((g, l), (5.0, 0.0));
        assert_eq!(p.climb(0.0, 0.0).map(|c| c.0), None);
        assert_eq!(p.climb_over(&[(0.0, 350.0), (450.0, 850.0)]), Some((6.0, 0.0)));
        let (g2, _) = p.climb(750.0, 150.0).unwrap();
        assert_eq!(g2, 5.0);
    }

    #[test]
    fn downsampling_keeps_ends_and_extremes() {
        let mut route = east(5000, 10.0);
        route[2500].elevation = Some(8000.0);
        route[3700].elevation = Some(-100.0);
        let p = RouteProfile::new(&route);
        assert!(p.samples().len() <= PLOTTED_SAMPLE_BUDGET);
        assert_eq!(p.samples().first().unwrap().distance_meters, 0.0);
        assert_eq!(p.samples().last().unwrap().distance_meters, p.total_distance_meters());
        assert_eq!(p.elevation_range(), Some((-100.0, 8000.0)));
        assert_eq!(p.elevation().high_meters, Some(8000.0));
    }

    #[test]
    fn pause_gives_two_samples_at_the_join() {
        let mut route = east(6, 100.0);
        route[3].paused = true;
        let p = RouteProfile::new(&route);
        let at_join: Vec<_> = p.samples().iter().filter(|s| s.distance_meters == p.pause_distances()[0]).collect();
        assert_eq!(at_join.len(), 2);
        assert!(at_join[1].resumes_after_pause);
    }

    #[test]
    fn single_point_route() {
        let p = RouteProfile::new(&[RoutePoint::at(0.0, 0.0)]);
        let m = p.nearest_point(fix(0.0, 10.0), None, None, false, SearchScope::WholeRoute).unwrap();
        assert!((m.off_route_meters - 10.0).abs() < 0.01);
        assert!(RouteProfile::new(&[]).nearest_point(fix(0.0, 0.0), None, None, false, SearchScope::WholeRoute).is_none());
    }

    #[test]
    fn tie_break_bar_caps_at_the_match_radius() {
        assert_eq!(RouteProfile::tie_break_bar(10.0, 75.0), 30.0);
        assert_eq!(RouteProfile::tie_break_bar(70.0, 75.0), 75.0);
        assert_eq!(RouteProfile::tie_break_bar(100.0, 75.0), 120.0);
    }

    #[test]
    fn batch_matches_walk_in_order() {
        let p = RouteProfile::new(&east(101, 100.0));
        let fixes: Vec<LatLon> = (0..50).map(|i| fix(i as f64 * 150.0, 3.0)).collect();
        let r = p.match_batch(&fixes, &[], None).unwrap();
        assert_eq!(r.len(), 50);
        for (i, m) in r.iter().enumerate() {
            assert!((m.unwrap().distance_along_route - i as f64 * 150.0).abs() < 0.1);
        }
        assert!(p.match_batch(&fixes, &[None], None).is_err());
    }
}
