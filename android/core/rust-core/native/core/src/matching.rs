//! HMM map matching of a recorded walk onto a trail graph: a port of
//! `TrailMatcher`, `TrailMatcher+Scoring`, `TrailMatcher+Interpolation` and
//! `TrailMatcherLegs`.
//!
//! The matcher may abstain: a leg it is not sure about stays GPS geometry.
//! The whole recording goes in and the whole result comes out, so one FFI call
//! covers a walk however many fixes it has.
//!
//! What differs from Swift is listed in `docs/NUMERICAL_DIFFERENCES.md`; in
//! short, fixes that would trap Swift (NaN or infinite coordinate, time or
//! accuracy) are refused with [`InputError`].

use crate::error::InputError;
use crate::geo::{LatLon, clamped, distance_meters, swift_max};
use crate::graph::{Candidate, GraphEdge, GraphIndex};
use crate::routing::{Router, Transition, TransitionAlternative, TransitionParameters, deduplicated};
use std::collections::BTreeMap;

/// `RecordingPointFlags` bits.
pub mod flags {
    /// The first fix after a pause.
    pub const RESUMED: u32 = 1 << 0;
    /// Came from the widget rather than the app: less accurate than it says.
    pub const WIDGET_SOURCED: u32 = 1 << 2;
    /// Core Motion called the wearer stationary.
    pub const MOTION_STATIONARY: u32 = 1 << 3;
    /// Core Motion called the wearer in a vehicle.
    pub const NON_PEDESTRIAN: u32 = 1 << 4;
    /// Drawn across ground the recording never observed.
    pub const INFERRED: u32 = 1 << 5;
    /// Carried over from a walk the recording took over from.
    pub const CARRIED: u32 = 1 << 6;
}

const SIGMA_MINIMUM_METERS: f64 = 4.0;
const CONFIDENCE_RATIO: f64 = 1.15;
const SPARSE_INTERVAL: f64 = 90.0;
const SPARSE_DISPLACEMENT: f64 = 200.0;
const SPARSE_MAXIMUM_SPEED: f64 = 2.5;
const DENSE_MAXIMUM_SPEED: f64 = 3.5;
const MINIMUM_TRANSITION_DISTANCE: f64 = 75.0;
const EVIDENCE_DISTANCE_MARGIN_FACTOR: f64 = 1.2;
const MINIMUM_DECLINED_DETOUR: f64 = 20.0;
const WIDGET_SOURCED_ACCURACY_WEIGHT: f64 = 1.5;
const GAP_INTERVAL: f64 = 240.0;
const GAP_DISPLACEMENT: f64 = 400.0;
const MAXIMUM_BRIDGE_DISTANCE: f64 = 3000.0;
const ABSOLUTE_BRIDGE_DISTANCE: f64 = 20_000.0;

/// One GPS fix of a recording (`RecordingPoint`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RecordingPoint {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Seconds since the Unix epoch.
    pub timestamp: f64,
    /// Metres of horizontal uncertainty.
    pub horizontal_accuracy: f64,
    /// Metres above sea level, if known.
    pub elevation: Option<f64>,
    /// Degrees from true north, if known.
    pub course: Option<f64>,
    /// Metres per second, if known.
    pub speed: Option<f64>,
    /// [`flags`] bits.
    pub flags: u32,
}

impl RecordingPoint {
    const fn coordinate(&self) -> LatLon {
        LatLon::new(self.lat, self.lon)
    }

    const fn has(&self, flag: u32) -> bool {
        self.flags & flag != 0
    }
}

/// One alternative route offered for an uncertain leg.
#[derive(Debug, Clone, PartialEq)]
pub struct MatchAlternative {
    /// Position among the leg's alternatives.
    pub id: usize,
    /// The geometry, interpolated between the leg's anchors.
    pub points: Vec<RecordingPoint>,
    /// Route length in metres.
    pub distance_meters: f64,
    /// Trails the route runs along, sorted.
    pub trail_names: Vec<String>,
}

/// The reviewable record of the stretch between two consecutive fixes.
#[derive(Debug, Clone, PartialEq)]
pub struct MatchLeg {
    /// Index of the leg: it spans fixes `index` and `index + 1`.
    pub index: usize,
    /// What the matcher drew.
    pub default_points: Vec<RecordingPoint>,
    /// The two recorded fixes, for a hiker who picks GPS-only.
    pub raw_points: Vec<RecordingPoint>,
    /// What else the leg could have been; empty for a confident leg.
    pub alternatives: Vec<MatchAlternative>,
    /// Trails the matched geometry runs along, empty when it abstained.
    pub trail_names: Vec<String>,
    /// Whether the ground went unobserved.
    pub is_inferred: bool,
    /// Seconds without a fix across the leg; `Some` only if inferred.
    pub unobserved_duration: Option<f64>,
    /// Whether the matcher found a mapped route across the leg.
    pub is_bridged: bool,
}

/// The trail under the hiker at the end of the window.
#[derive(Debug, Clone, PartialEq)]
pub struct CurrentTrail {
    /// Smallest trail name of the last leg, if it has one.
    pub name: Option<String>,
    /// The edge the last fix was matched to.
    pub edge: GraphEdge,
}

/// What [`match_trace`] returns (`TrailMatchResult`).
#[derive(Debug, Clone, PartialEq)]
pub struct MatchResult {
    /// The route, anchored to the trail where the matcher was confident.
    pub points: Vec<RecordingPoint>,
    /// The trail most confident legs run along.
    pub matched_trail_name: Option<String>,
    /// The trail at the end of the window, if the last leg was confident.
    pub current_trail: Option<CurrentTrail>,
    /// One entry per consecutive pair of fixes.
    pub legs: Vec<MatchLeg>,
}

struct LegState {
    transition: Option<Transition>,
    is_confident: bool,
    is_gap: bool,
}

struct Selection {
    selected: Vec<Option<Candidate>>,
    score_margins: Vec<f64>,
    block_ids: Vec<Option<usize>>,
}

/// Matches `points` onto `index` (build it with `Network::Trails`).
///
/// `gap_distances` maps a fix index to the distance a pedometer measured
/// between it and the fix before: evidence for a leg with no fixes in it.
///
/// # Errors
/// [`InputError::InvalidParameter`] if a fix has a NaN or infinite coordinate,
/// time or accuracy, or a gap distance is NaN or infinite.
pub fn match_trace(index: &GraphIndex, points: &[RecordingPoint], gap_distances: &BTreeMap<usize, f64>) -> Result<MatchResult, InputError> {
    for point in points {
        if !(point.lat.is_finite() && point.lon.is_finite() && point.timestamp.is_finite() && point.horizontal_accuracy.is_finite()) {
            return Err(InputError::InvalidParameter { field: "points" });
        }
    }
    if gap_distances.values().any(|d| !d.is_finite()) {
        return Err(InputError::InvalidParameter { field: "gap_distances" });
    }
    if points.len() <= 1 || index.source_is_empty() {
        return Ok(MatchResult { points: points.to_vec(), matched_trail_name: None, current_trail: None, legs: Vec::new() });
    }
    let mut router = Router::new(index);
    let candidates: Vec<Vec<Candidate>> = points.iter().map(|p| index.candidates(p.coordinate(), p.horizontal_accuracy)).collect();
    let selection = viterbi_and_backtrack(points, &candidates, gap_distances, &mut router);
    let legs = build_legs(points, &selection, gap_distances, &mut router);
    let anchors = build_anchored_points(points, &legs, &selection.selected);
    let (output, match_legs) = build_output_segments(points, &legs, &anchors);
    Ok(MatchResult {
        points: output,
        matched_trail_name: matched_trail_name(&legs),
        current_trail: current_trail(&legs, &selection.selected, index),
        legs: match_legs,
    })
}

// MARK: gaps and parameters

fn are_apart(previous: &RecordingPoint, current: &RecordingPoint, interval: f64, displacement: f64) -> bool {
    if current.has(flags::RESUMED) {
        return false;
    }
    current.timestamp - previous.timestamp > interval || distance_meters(previous.coordinate(), current.coordinate()) > displacement
}

fn is_gap(previous: &RecordingPoint, current: &RecordingPoint) -> bool {
    are_apart(previous, current, GAP_INTERVAL, GAP_DISPLACEMENT)
}

/// Whether a leg is long enough that it needs a measured distance to be
/// trusted (`TrailMatcher.needsDistanceEvidence`).
#[must_use]
pub fn needs_distance_evidence(previous: &RecordingPoint, current: &RecordingPoint) -> bool {
    are_apart(previous, current, SPARSE_INTERVAL, SPARSE_DISPLACEMENT)
}

fn transition_parameters(previous: &RecordingPoint, current: &RecordingPoint, evidence: Option<f64>) -> TransitionParameters {
    let interval = swift_max(1.0, current.timestamp - previous.timestamp);
    let direct = distance_meters(previous.coordinate(), current.coordinate());
    let sparse = interval > SPARSE_INTERVAL || direct > SPARSE_DISPLACEMENT;
    let expected = swift_max(0.0, evidence.unwrap_or(direct));
    let maximum_speed = if sparse { SPARSE_MAXIMUM_SPEED } else { DENSE_MAXIMUM_SPEED };
    let accuracy_allowance = previous.horizontal_accuracy + current.horizontal_accuracy;
    let evidence_bound = evidence.map_or(0.0, |d| d * EVIDENCE_DISTANCE_MARGIN_FACTOR + accuracy_allowance);
    let ceiling = clamped(evidence_bound, MAXIMUM_BRIDGE_DISTANCE, ABSOLUTE_BRIDGE_DISTANCE);
    let maximum_distance =
        clamped(swift_max(interval * maximum_speed + accuracy_allowance, evidence_bound), MINIMUM_TRANSITION_DISTANCE, ceiling);
    TransitionParameters {
        expected_distance: expected,
        maximum_distance,
        beta: clamped(interval * 0.5, 10.0, 180.0),
        is_sparse: sparse,
        has_distance_evidence: evidence.is_some(),
        start_endpoint_tolerance: swift_max(SIGMA_MINIMUM_METERS, previous.horizontal_accuracy),
        end_endpoint_tolerance: swift_max(SIGMA_MINIMUM_METERS, current.horizontal_accuracy),
    }
}

fn emission_log_probability(candidate: &Candidate, point: &RecordingPoint) -> f64 {
    let weight = if point.has(flags::WIDGET_SOURCED) { WIDGET_SOURCED_ACCURACY_WEIGHT } else { 1.0 };
    let sigma = swift_max(SIGMA_MINIMUM_METERS, point.horizontal_accuracy * weight);
    -(candidate.off_route_meters * candidate.off_route_meters) / (2.0 * sigma * sigma)
}

fn transition_log_probability(route_distance: f64, parameters: &TransitionParameters) -> f64 {
    -(route_distance - parameters.expected_distance).abs() / parameters.beta
}

/// The first index holding the largest finite score. (`Iterator::max_by`
/// would return the last of equals; Swift's `max(by:)` the first.)
fn best_index(scores: &[f64]) -> Option<usize> {
    let mut best: Option<usize> = None;
    for (i, &score) in scores.iter().enumerate() {
        if !score.is_finite() {
            continue;
        }
        match best {
            Some(b) if !(scores[b] < score) => {}
            _ => best = Some(i),
        }
    }
    best
}

fn margin(selected_index: usize, scores: &[f64], candidates: &[Candidate]) -> f64 {
    let selected = scores[selected_index];
    let selected_coordinate = candidates[selected_index].coordinate();
    let mut runner_up: Option<f64> = None;
    for (i, &score) in scores.iter().enumerate() {
        if i == selected_index || !score.is_finite() || distance_meters(candidates[i].coordinate(), selected_coordinate) <= 1.0 {
            continue;
        }
        runner_up = Some(runner_up.map_or(score, |best| if score > best { score } else { best }));
    }
    runner_up.map_or(f64::INFINITY, |best| selected - best)
}

// MARK: Viterbi

fn viterbi_and_backtrack(
    points: &[RecordingPoint],
    candidates: &[Vec<Candidate>],
    gap_distances: &BTreeMap<usize, f64>,
    router: &mut Router<'_>,
) -> Selection {
    let n = points.len();
    let mut selection = Selection { selected: vec![None; n], score_margins: vec![f64::NEG_INFINITY; n], block_ids: vec![None; n] };
    let mut block_id = 0;
    let mut start = 0;
    while start < n {
        while start < n && candidates[start].is_empty() {
            start += 1;
        }
        if start >= n {
            break;
        }
        let (score_history, back_history, end) = forward_pass(start, points, candidates, gap_distances, router);
        let Some(best_final) = score_history.last().and_then(|scores| best_index(scores)) else {
            start += 1;
            continue;
        };
        let mut chosen = best_final;
        for local in (0..score_history.len()).rev() {
            let point_index = start + local;
            selection.selected[point_index] = Some(candidates[point_index][chosen]);
            selection.score_margins[point_index] = margin(chosen, &score_history[local], &candidates[point_index]);
            selection.block_ids[point_index] = Some(block_id);
            if local > 0 {
                // A finite score always has a predecessor; `None` cannot occur.
                match back_history[local - 1][chosen] {
                    Some(previous) => chosen = previous,
                    None => break,
                }
            }
        }
        block_id += 1;
        start = end + 1;
    }
    selection
}

type History = (Vec<Vec<f64>>, Vec<Vec<Option<usize>>>, usize);

fn forward_pass(
    start: usize,
    points: &[RecordingPoint],
    candidates: &[Vec<Candidate>],
    gap_distances: &BTreeMap<usize, f64>,
    router: &mut Router<'_>,
) -> History {
    let mut score_history = vec![candidates[start].iter().map(|c| emission_log_probability(c, &points[start])).collect::<Vec<_>>()];
    let mut back_history: Vec<Vec<Option<usize>>> = Vec::new();
    let mut end = start;
    while end + 1 < points.len() {
        let next = end + 1;
        if points[next].has(flags::RESUMED) || candidates[next].is_empty() {
            break;
        }
        let previous_scores = &score_history[score_history.len() - 1];
        let mut next_scores = vec![f64::NEG_INFINITY; candidates[next].len()];
        let mut next_back: Vec<Option<usize>> = vec![None; candidates[next].len()];
        let parameters = transition_parameters(&points[end], &points[next], gap_distances.get(&next).copied());
        for (current_index, current) in candidates[next].iter().enumerate() {
            for (previous_index, previous) in candidates[end].iter().enumerate() {
                if !previous_scores[previous_index].is_finite() {
                    continue;
                }
                let Some(transition) = router.transition(previous, current, &parameters) else {
                    continue;
                };
                let score = previous_scores[previous_index]
                    + transition_log_probability(transition.distance_meters, &parameters)
                    + emission_log_probability(current, &points[next]);
                if score > next_scores[current_index] {
                    next_scores[current_index] = score;
                    next_back[current_index] = Some(previous_index);
                }
            }
        }
        if !next_scores.iter().any(|s| s.is_finite()) {
            break;
        }
        score_history.push(next_scores);
        back_history.push(next_back);
        end = next;
    }
    (score_history, back_history, end)
}

// MARK: legs

fn build_legs(
    points: &[RecordingPoint],
    selection: &Selection,
    gap_distances: &BTreeMap<usize, f64>,
    router: &mut Router<'_>,
) -> Vec<LegState> {
    let confidence_log_margin = CONFIDENCE_RATIO.ln();
    (1..points.len())
        .map(|i| {
            let previous_index = i - 1;
            let gap = is_gap(&points[previous_index], &points[i]);
            let abstain = LegState { transition: None, is_confident: false, is_gap: gap };
            let (Some(previous), Some(current)) = (&selection.selected[previous_index], &selection.selected[i]) else {
                return abstain;
            };
            if selection.block_ids[previous_index] != selection.block_ids[i] || points[i].has(flags::RESUMED) {
                return abstain;
            }
            let parameters = transition_parameters(&points[previous_index], &points[i], gap_distances.get(&i).copied());
            let Some(transition) = router.transition(previous, current, &parameters) else {
                return abstain;
            };
            let confident = selection.score_margins[previous_index] >= confidence_log_margin
                && selection.score_margins[i] >= confidence_log_margin
                && (!parameters.is_sparse || transition.likelihood_margin >= confidence_log_margin);
            LegState { transition: Some(transition), is_confident: confident, is_gap: gap }
        })
        .collect()
}

fn build_anchored_points(points: &[RecordingPoint], legs: &[LegState], selected: &[Option<Candidate>]) -> Vec<RecordingPoint> {
    let mut anchored = vec![false; points.len()];
    for (i, leg) in legs.iter().enumerate() {
        if leg.is_confident {
            anchored[i] = true;
            anchored[i + 1] = true;
        }
    }
    points
        .iter()
        .zip(anchored.iter().zip(selected))
        .map(|(raw, (&is_anchored, candidate))| match (is_anchored, candidate) {
            (true, Some(c)) => RecordingPoint { lat: c.lat, lon: c.lon, ..*raw },
            _ => *raw,
        })
        .collect()
}

fn build_output_segments(points: &[RecordingPoint], legs: &[LegState], anchors: &[RecordingPoint]) -> (Vec<RecordingPoint>, Vec<MatchLeg>) {
    let mut output: Vec<RecordingPoint> = Vec::new();
    let mut match_legs = Vec::with_capacity(legs.len());
    for i in 1..points.len() {
        let previous_index = i - 1;
        let leg = &legs[previous_index];
        let (coordinates, trail_names): (Vec<LatLon>, Vec<String>) = match (&leg.transition, leg.is_confident) {
            (Some(t), true) => (t.coordinates.clone(), t.trail_names.clone()),
            _ => (vec![anchors[previous_index].coordinate(), anchors[i].coordinate()], Vec::new()),
        };
        let segment = recording_points(&coordinates, &anchors[previous_index], &anchors[i], leg.is_gap);
        let alternatives = build_alternatives(leg, &anchors[previous_index], &anchors[i]);
        let mut raw_end = points[i];
        if leg.is_gap {
            raw_end.flags |= flags::INFERRED;
        }
        match_legs.push(MatchLeg {
            index: previous_index,
            default_points: segment.clone(),
            raw_points: vec![points[previous_index], raw_end],
            alternatives,
            trail_names,
            is_inferred: leg.is_gap,
            unobserved_duration: leg.is_gap.then(|| points[i].timestamp - points[previous_index].timestamp),
            is_bridged: leg.is_confident && leg.transition.is_some(),
        });
        if output.is_empty() {
            output.extend(segment);
        } else {
            output.extend(segment.into_iter().skip(1));
        }
    }
    (output, match_legs)
}

fn build_alternatives(leg: &LegState, from: &RecordingPoint, to: &RecordingPoint) -> Vec<MatchAlternative> {
    let Some(transition) = leg.transition.as_ref().filter(|_| !leg.is_confident) else {
        return Vec::new();
    };
    transition_candidates(transition, from, to)
        .into_iter()
        .enumerate()
        .map(|(id, alternative)| MatchAlternative {
            id,
            points: recording_points(&alternative.coordinates, from, to, leg.is_gap),
            distance_meters: alternative.distance_meters,
            trail_names: alternative.trail_names,
        })
        .collect()
}

fn transition_candidates(transition: &Transition, from: &RecordingPoint, to: &RecordingPoint) -> Vec<TransitionAlternative> {
    if !transition.alternatives.is_empty() {
        return transition.alternatives.clone();
    }
    let drawn = distance_meters(from.coordinate(), to.coordinate());
    if transition.distance_meters - drawn < MINIMUM_DECLINED_DETOUR {
        return Vec::new();
    }
    let mut names = transition.trail_names.clone();
    names.sort();
    vec![TransitionAlternative {
        distance_meters: transition.distance_meters,
        coordinates: transition.coordinates.clone(),
        trail_names: names,
    }]
}

/// The trail most confident legs run along; the first by name of two that
/// share the most.
fn matched_trail_name(legs: &[LegState]) -> Option<String> {
    let mut counts: BTreeMap<&str, usize> = BTreeMap::new();
    for leg in legs.iter().filter(|l| l.is_confident) {
        for name in leg.transition.iter().flat_map(|t| &t.trail_names) {
            *counts.entry(name.as_str()).or_insert(0) += 1;
        }
    }
    let mut best: Option<(&str, usize)> = None;
    for (name, count) in counts {
        if best.is_none_or(|(_, c)| count > c) {
            best = Some((name, count));
        }
    }
    best.map(|(name, _)| name.to_owned())
}

fn current_trail(legs: &[LegState], selected: &[Option<Candidate>], index: &GraphIndex) -> Option<CurrentTrail> {
    let last = legs.last().filter(|l| l.is_confident)?;
    let transition = last.transition.as_ref()?;
    let candidate = selected.last().copied().flatten()?;
    let edge = index.edges().get(candidate.edge_index)?;
    Some(CurrentTrail { name: transition.trail_names.iter().min().cloned(), edge: edge.clone() })
}

// MARK: interpolation

/// Fixes along `raw` between `start` and `end`, the time, accuracy and
/// elevation spread in proportion to the distance walked.
#[must_use]
pub fn recording_points(raw: &[LatLon], start: &RecordingPoint, end: &RecordingPoint, inferred: bool) -> Vec<RecordingPoint> {
    let mut joined = Vec::with_capacity(raw.len() + 2);
    joined.push(start.coordinate());
    joined.extend_from_slice(raw);
    joined.push(end.coordinate());
    let mut coordinates = deduplicated(&joined);
    if coordinates.len() < 2 {
        coordinates = vec![start.coordinate(), end.coordinate()];
    }
    let mut distances = Vec::with_capacity(coordinates.len());
    let mut traveled = 0.0;
    distances.push(traveled);
    for pair in coordinates.windows(2) {
        traveled += distance_meters(pair[0], pair[1]);
        distances.push(traveled);
    }
    let total = traveled;
    let duration = end.timestamp - start.timestamp;
    let carries_non_pedestrian = start.has(flags::NON_PEDESTRIAN) || end.has(flags::NON_PEDESTRIAN);
    let carries_stationary = !inferred && start.has(flags::MOTION_STATIONARY) && end.has(flags::MOTION_STATIONARY);
    let is_carried = start.has(flags::CARRIED) && end.has(flags::CARRIED);
    let last = coordinates.len() - 1;
    coordinates
        .iter()
        .enumerate()
        .map(|(i, coordinate)| {
            let fraction = if total > 0.0 { distances[i] / total } else { i as f64 / swift_max(1.0, last as f64) };
            let elevation = match (start.elevation, end.elevation) {
                (Some(s), Some(e)) => Some(s + (e - s) * fraction),
                _ if i == 0 => start.elevation,
                _ if i == last => end.elevation,
                _ => None,
            };
            let mut bits = if carries_non_pedestrian { flags::NON_PEDESTRIAN } else { 0 };
            if carries_stationary {
                bits |= flags::MOTION_STATIONARY;
            }
            if inferred && i > 0 {
                bits |= flags::INFERRED;
            }
            if is_carried && i > 0 {
                bits |= flags::CARRIED;
            }
            if i == 0 {
                bits |= start.flags;
            } else if i == last {
                bits |= end.flags;
            }
            RecordingPoint {
                lat: coordinate.lat,
                lon: coordinate.lon,
                timestamp: start.timestamp + duration * fraction,
                horizontal_accuracy: start.horizontal_accuracy + (end.horizontal_accuracy - start.horizontal_accuracy) * fraction,
                elevation,
                course: if i == 0 {
                    start.course
                } else if i == last {
                    end.course
                } else {
                    None
                },
                speed: if i == 0 {
                    start.speed
                } else if i == last {
                    end.speed
                } else {
                    None
                },
                flags: bits,
            }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::graph::{Network, fixtures::lattice};

    fn fix(lat: f64, lon: f64, t: f64) -> RecordingPoint {
        RecordingPoint { lat, lon, timestamp: t, horizontal_accuracy: 5.0, elevation: None, course: None, speed: None, flags: 0 }
    }

    fn index() -> GraphIndex {
        GraphIndex::new(&lattice(), Network::Trails)
    }

    /// Fixes 5 s apart walking east along row 0 of the lattice, a few metres
    /// north of the path. They stay clear of the junctions at both
    /// ends of the first edge, where a crossing footway is a genuine rival.
    fn walk_east() -> Vec<RecordingPoint> {
        (0..6).map(|i| fix(47.00003, 11.0002 + 0.00009 * f64::from(i), 1000.0 + 5.0 * f64::from(i))).collect()
    }

    #[test]
    fn one_fix_or_no_graph_returns_the_points_as_given() {
        let idx = index();
        let one = [fix(47.0, 11.0, 0.0)];
        let result = match_trace(&idx, &one, &BTreeMap::new()).unwrap();
        assert_eq!(result.points, one);
        assert!(result.legs.is_empty() && result.matched_trail_name.is_none());
        let empty = GraphIndex::new(&crate::graph::TrailGraph::default(), Network::Trails);
        let two = [fix(47.0, 11.0, 0.0), fix(47.0, 11.001, 10.0)];
        assert_eq!(match_trace(&empty, &two, &BTreeMap::new()).unwrap().points, two);
    }

    #[test]
    fn non_finite_fixes_and_evidence_are_typed_errors() {
        let idx = index();
        let mut pts = walk_east();
        pts[3].lat = f64::NAN;
        assert_eq!(match_trace(&idx, &pts, &BTreeMap::new()), Err(InputError::InvalidParameter { field: "points" }));
        let mut gaps = BTreeMap::new();
        gaps.insert(1, f64::INFINITY);
        assert_eq!(match_trace(&idx, &walk_east(), &gaps), Err(InputError::InvalidParameter { field: "gap_distances" }));
    }

    #[test]
    fn a_walk_along_a_path_is_matched_and_named() {
        let idx = index();
        let result = match_trace(&idx, &walk_east(), &BTreeMap::new()).unwrap();
        assert_eq!(result.legs.len(), 5);
        assert!(result.legs.iter().all(|l| l.is_bridged && l.alternatives.is_empty()));
        assert_eq!(result.matched_trail_name.as_deref(), Some("Row"));
        let current = result.current_trail.expect("last leg is confident");
        assert_eq!(current.name.as_deref(), Some("Row"));
        // Anchored onto the path: latitude 47.0 exactly.
        assert!(result.points.iter().all(|p| (p.lat - 47.0).abs() < 1e-9));
        // Times stay ordered and the ends keep their own time.
        assert!(result.points.windows(2).all(|w| w[0].timestamp <= w[1].timestamp));
        assert_eq!(result.points.first().unwrap().timestamp, 1000.0);
        assert_eq!(result.points.last().unwrap().timestamp, 1025.0);
    }

    #[test]
    fn matching_is_deterministic() {
        let idx = index();
        let a = match_trace(&idx, &walk_east(), &BTreeMap::new()).unwrap();
        let b = match_trace(&idx, &walk_east(), &BTreeMap::new()).unwrap();
        assert_eq!(a, b);
    }

    #[test]
    fn fixes_far_from_any_trail_stay_raw() {
        let idx = index();
        let pts: Vec<_> = (0..5).map(|i| fix(48.0, 12.0 + 0.0001 * f64::from(i), 10.0 * f64::from(i))).collect();
        let result = match_trace(&idx, &pts, &BTreeMap::new()).unwrap();
        assert!(result.matched_trail_name.is_none() && result.current_trail.is_none());
        assert!(result.legs.iter().all(|l| !l.is_bridged && l.trail_names.is_empty()));
        assert_eq!(result.points.len(), pts.len());
        for (out, raw) in result.points.iter().zip(&pts) {
            assert_eq!((out.lat, out.lon), (raw.lat, raw.lon));
        }
    }

    #[test]
    fn a_long_silence_is_a_gap_and_marks_inferred() {
        let idx = index();
        let a = fix(47.0, 11.0, 0.0);
        let b = fix(47.0, 11.0015, 600.0);
        let result = match_trace(&idx, &[a, b], &BTreeMap::new()).unwrap();
        let leg = &result.legs[0];
        assert!(leg.is_inferred);
        assert_eq!(leg.unobserved_duration, Some(600.0));
        assert_eq!(leg.raw_points[0], a);
        assert!(leg.raw_points[1].flags & flags::INFERRED != 0);
        assert!(result.points[1..].iter().all(|p| p.flags & flags::INFERRED != 0));
        assert_eq!(result.points[0].flags & flags::INFERRED, 0);
    }

    #[test]
    fn a_resumed_fix_starts_a_new_block() {
        let idx = index();
        let mut pts = walk_east();
        pts[3].flags |= flags::RESUMED;
        let result = match_trace(&idx, &pts, &BTreeMap::new()).unwrap();
        assert!(!result.legs[2].is_bridged, "nothing is routed across a pause");
        assert!(!result.legs[2].is_inferred);
    }

    #[test]
    fn best_index_keeps_the_first_of_equals() {
        assert_eq!(best_index(&[1.0, 3.0, 3.0, f64::NEG_INFINITY]), Some(1));
        assert_eq!(best_index(&[f64::NEG_INFINITY, f64::NAN]), None);
    }

    #[test]
    fn interpolation_spreads_time_accuracy_and_elevation() {
        let mut a = fix(47.0, 11.0, 100.0);
        let mut b = fix(47.0, 11.001, 200.0);
        a.elevation = Some(1000.0);
        b.elevation = Some(1010.0);
        b.horizontal_accuracy = 15.0;
        b.course = Some(90.0);
        let mid = LatLon::new(47.0, 11.0005);
        let out = recording_points(&[mid], &a, &b, false);
        assert_eq!(out.len(), 3);
        assert!((out[1].timestamp - 150.0).abs() < 0.01);
        assert!((out[1].horizontal_accuracy - 10.0).abs() < 0.01);
        assert!((out[1].elevation.unwrap() - 1005.0).abs() < 0.01);
        assert_eq!((out[0].course, out[1].course, out[2].course), (None, None, Some(90.0)));
    }

    #[test]
    fn interpolation_flags_follow_the_swift_rules() {
        let mut a = fix(47.0, 11.0, 0.0);
        let mut b = fix(47.0, 11.001, 10.0);
        a.flags = flags::MOTION_STATIONARY | flags::CARRIED;
        b.flags = flags::MOTION_STATIONARY | flags::CARRIED | flags::NON_PEDESTRIAN;
        let mid = LatLon::new(47.0, 11.0005);
        let observed = recording_points(&[mid], &a, &b, false);
        assert_eq!(observed[1].flags, flags::NON_PEDESTRIAN | flags::MOTION_STATIONARY | flags::CARRIED);
        assert_eq!(observed[0].flags, flags::NON_PEDESTRIAN | flags::MOTION_STATIONARY | flags::CARRIED);
        let inferred = recording_points(&[mid], &a, &b, true);
        assert_eq!(inferred[1].flags, flags::NON_PEDESTRIAN | flags::INFERRED | flags::CARRIED);
        assert_eq!(inferred[0].flags & flags::INFERRED, 0);
    }

    #[test]
    fn coincident_ends_fall_back_to_two_points() {
        let a = fix(47.0, 11.0, 0.0);
        let b = fix(47.0, 11.0, 10.0);
        let out = recording_points(&[], &a, &b, false);
        assert_eq!(out.len(), 2);
        assert_eq!(out[1].timestamp, 10.0);
    }

    #[test]
    fn transition_parameters_follow_the_swift_formulas() {
        let a = fix(47.0, 11.0, 0.0);
        let b = fix(47.0, 11.0003, 20.0);
        let p = transition_parameters(&a, &b, None);
        assert!(!p.is_sparse && !p.has_distance_evidence);
        assert!((p.maximum_distance - (20.0 * 3.5 + 10.0)).abs() < 1e-9);
        assert_eq!(p.beta, 10.0);
        let far = fix(47.0, 11.0, 1000.0);
        let q = transition_parameters(&a, &far, Some(500.0));
        assert!(q.is_sparse && q.has_distance_evidence);
        assert_eq!(q.expected_distance, 500.0);
        assert_eq!(q.beta, 180.0);
        assert!((q.maximum_distance - 2510.0).abs() < 1e-9, "reachable distance beats the 610 m evidence bound");
    }
}
