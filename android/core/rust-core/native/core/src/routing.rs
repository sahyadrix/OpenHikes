//! Dijkstra, Yen's k-shortest paths and the HMM transition model: a port of
//! `TrailMatcherGraphIndex+Routing` and the transition part of
//! `TrailMatcherGraphIndex`.
//!
//! Tie-breaking is deliberate and matches Swift: the frontier is ordered by
//! `(distance, node id)`, a node's predecessor is replaced only by a strictly
//! shorter route, neighbors are scanned in edge order, Yen's candidates are
//! ordered by `(distance, edge-index lexicographic)`.

use crate::geo::{LatLon, distance_meters, swift_max};
use crate::graph::{Candidate, Endpoint, GraphIndex};
use std::cmp::{Ordering, Reverse};
use std::collections::{BinaryHeap, HashMap, HashSet};

/// For each reached node, the node and edge it was reached from.
type Predecessors = HashMap<i64, (i64, usize)>;

/// Closest two coordinates may be before the second is dropped, metres.
pub const MINIMUM_COORDINATE_DISTANCE_METERS: f64 = 0.05;
const SIMILARITY_THRESHOLD_FRACTION: f64 = 0.15;
/// A stretch of the start's or end's edge no longer than this still counts as
/// walked when looking for a turn: rounding, not GPS.
const TURN_TOLERANCE_METERS: f64 = 1e-6;

/// A path through nodes: `nodes.len() == edge_indices.len() + 1`.
#[derive(Debug, Clone, PartialEq)]
pub struct NodePath {
    /// Node ids, start first.
    pub nodes: Vec<i64>,
    /// Edge indices walked, in order.
    pub edge_indices: Vec<usize>,
    /// Total weighted cost, metres.
    pub distance: f64,
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct HeapEntry {
    distance: f64,
    node_id: i64,
}

impl Eq for HeapEntry {}
impl Ord for HeapEntry {
    fn cmp(&self, other: &Self) -> Ordering {
        self.distance.total_cmp(&other.distance).then(self.node_id.cmp(&other.node_id))
    }
}
impl PartialOrd for HeapEntry {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Debug, Clone, PartialEq)]
struct RankedPath(NodePath);

impl Eq for RankedPath {}
impl Ord for RankedPath {
    fn cmp(&self, other: &Self) -> Ordering {
        self.0.distance.total_cmp(&other.0.distance).then_with(|| self.0.edge_indices.cmp(&other.0.edge_indices))
    }
}
impl PartialOrd for RankedPath {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

/// One edge walked in one direction.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct Traversal {
    /// Index into the index's edges.
    pub edge_index: usize,
    /// Walked from `from_node` to `to_node`.
    pub is_forward: bool,
}

/// How a transition between two candidates is judged.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TransitionParameters {
    /// Distance the fixes suggest, metres.
    pub expected_distance: f64,
    /// Longest route considered, metres.
    pub maximum_distance: f64,
    /// Scale of the exponential transition penalty, metres.
    pub beta: f64,
    /// Fixes far apart in time or space: several routes are weighed.
    pub is_sparse: bool,
    /// The caller measured the distance (a pedometer), so turns are allowed.
    pub has_distance_evidence: bool,
    /// Edge stretch at the start that is within the fix's accuracy.
    pub start_endpoint_tolerance: f64,
    /// Edge stretch at the end that is within the fix's accuracy.
    pub end_endpoint_tolerance: f64,
}

/// A ranked alternative route of a sparse transition.
#[derive(Debug, Clone, PartialEq)]
pub struct TransitionAlternative {
    /// Route length, metres.
    pub distance_meters: f64,
    /// The route's coordinates.
    pub coordinates: Vec<LatLon>,
    /// Trail names, sorted.
    pub trail_names: Vec<String>,
}

/// The chosen way between two candidates.
#[derive(Debug, Clone, PartialEq)]
pub struct Transition {
    /// Route length, metres.
    pub distance_meters: f64,
    /// The route's coordinates.
    pub coordinates: Vec<LatLon>,
    /// How much likelier the best route is than the runner-up (log units).
    pub likelihood_margin: f64,
    /// Names of the trails walked, first occurrence order.
    pub trail_names: Vec<String>,
    /// The two best routes when sparse, else none.
    pub alternatives: Vec<TransitionAlternative>,
}

#[derive(Debug, Clone)]
struct PathOption {
    distance: f64,
    coordinates: Vec<LatLon>,
    signature: Vec<Traversal>,
    trail_names: Vec<String>,
}

/// `TrailMatcher.deduplicated`: drops points within 5 cm of the one kept
/// before them.
#[must_use]
pub fn deduplicated(coordinates: &[LatLon]) -> Vec<LatLon> {
    let mut kept: Vec<LatLon> = Vec::with_capacity(coordinates.len());
    for &coordinate in coordinates {
        if let Some(&previous) = kept.last() {
            if distance_meters(previous, coordinate) <= MINIMUM_COORDINATE_DISTANCE_METERS {
                continue;
            }
        }
        kept.push(coordinate);
    }
    kept
}

/// Searches a [`GraphIndex`]. Holds the shortest-path cache, so make one per
/// match to keep results independent of what was asked before.
#[derive(Debug)]
pub struct Router<'a> {
    index: &'a GraphIndex,
    cache: HashMap<(i64, i64), NodePath>,
}

impl<'a> Router<'a> {
    /// A router with an empty cache.
    #[must_use]
    pub fn new(index: &'a GraphIndex) -> Self {
        Self { index, cache: HashMap::new() }
    }

    /// The index searched.
    #[must_use]
    pub fn index(&self) -> &'a GraphIndex {
        self.index
    }

    /// Up to `limit` simple paths from `start` to `end` within
    /// `maximum_distance`, shortest first (Yen).
    pub fn path_options(&mut self, start: i64, end: i64, maximum_distance: f64, limit: usize) -> Vec<NodePath> {
        if limit == 0 {
            return Vec::new();
        }
        let Some(first) = self.shortest_path(start, end, maximum_distance, &HashSet::new(), &HashSet::new()) else {
            return Vec::new();
        };
        if limit <= 1 || first.nodes.len() <= 1 {
            return vec![first];
        }
        let mut seen: HashSet<Vec<usize>> = HashSet::from([first.edge_indices.clone()]);
        let mut accepted = vec![first];
        let mut candidates: BinaryHeap<Reverse<RankedPath>> = BinaryHeap::new();
        while accepted.len() < limit {
            let last = accepted[accepted.len() - 1].clone();
            self.yen_next_iteration(&last, end, maximum_distance, &accepted, &mut seen, &mut candidates);
            let Some(Reverse(next)) = candidates.pop() else { break };
            accepted.push(next.0);
        }
        accepted
    }

    fn yen_next_iteration(
        &mut self,
        previous: &NodePath,
        end: i64,
        maximum_distance: f64,
        accepted: &[NodePath],
        seen: &mut HashSet<Vec<usize>>,
        candidates: &mut BinaryHeap<Reverse<RankedPath>>,
    ) {
        for spur_index in 0..previous.nodes.len().saturating_sub(1) {
            let root_nodes = &previous.nodes[..=spur_index];
            let root_edges = &previous.edge_indices[..spur_index.min(previous.edge_indices.len())];
            let root_distance = root_edges.iter().fold(0.0, |sum, &e| sum + self.index.cost_of_edge(e));
            if !(root_distance <= maximum_distance) {
                continue;
            }
            let mut banned_edges = HashSet::new();
            for path in accepted {
                if path.nodes.len() > spur_index && path.nodes[..=spur_index] == *root_nodes {
                    if let Some(&edge) = path.edge_indices.get(spur_index) {
                        banned_edges.insert(edge);
                    }
                }
            }
            let banned_nodes: HashSet<i64> = root_nodes[..root_nodes.len() - 1].iter().copied().collect();
            let Some(spur) =
                self.shortest_path(root_nodes[root_nodes.len() - 1], end, maximum_distance - root_distance, &banned_nodes, &banned_edges)
            else {
                continue;
            };
            let mut path_nodes: Vec<i64> = root_nodes[..root_nodes.len() - 1].to_vec();
            path_nodes.extend_from_slice(&spur.nodes);
            let unique: HashSet<i64> = path_nodes.iter().copied().collect();
            if unique.len() != path_nodes.len() {
                continue;
            }
            let mut edge_indices = root_edges.to_vec();
            edge_indices.extend_from_slice(&spur.edge_indices);
            if !seen.insert(edge_indices.clone()) {
                continue;
            }
            candidates.push(Reverse(RankedPath(NodePath { nodes: path_nodes, edge_indices, distance: root_distance + spur.distance })));
        }
    }

    /// Shortest path avoiding the banned nodes and edges, or `None` if none
    /// costs at most `maximum_distance`. Unconstrained answers are cached by
    /// unordered node pair, and a cached path is returned reversed when asked
    /// the other way round (as Swift does).
    pub fn shortest_path(
        &mut self,
        start: i64,
        end: i64,
        maximum_distance: f64,
        banned_nodes: &HashSet<i64>,
        banned_edges: &HashSet<usize>,
    ) -> Option<NodePath> {
        if !self.index.nodes.contains_key(&start)
            || !self.index.nodes.contains_key(&end)
            || banned_nodes.contains(&start)
            || banned_nodes.contains(&end)
        {
            return None;
        }
        if start == end {
            return Some(NodePath { nodes: vec![start], edge_indices: Vec::new(), distance: 0.0 });
        }
        let may_use_cache = banned_nodes.is_empty() && banned_edges.is_empty();
        let key = (start.min(end), start.max(end));
        if may_use_cache {
            if let Some(cached) = self.cache.get(&key) {
                if !(cached.distance <= maximum_distance) {
                    return None;
                }
                if cached.nodes.first() == Some(&start) {
                    return Some(cached.clone());
                }
                return Some(NodePath {
                    nodes: cached.nodes.iter().rev().copied().collect(),
                    edge_indices: cached.edge_indices.iter().rev().copied().collect(),
                    distance: cached.distance,
                });
            }
        }
        let (distance, previous) = self.dijkstra(start, end, maximum_distance, banned_nodes, banned_edges)?;
        let path = reconstruct_path(end, start, &previous, distance)?;
        if may_use_cache {
            self.cache.insert(key, path.clone());
        }
        Some(path)
    }

    fn dijkstra(
        &self,
        start: i64,
        end: i64,
        maximum_distance: f64,
        banned_nodes: &HashSet<i64>,
        banned_edges: &HashSet<usize>,
    ) -> Option<(f64, Predecessors)> {
        let mut distances: HashMap<i64, f64> = HashMap::from([(start, 0.0)]);
        let mut previous: Predecessors = HashMap::new();
        let mut frontier: BinaryHeap<Reverse<HeapEntry>> = BinaryHeap::new();
        frontier.push(Reverse(HeapEntry { distance: 0.0, node_id: start }));
        while let Some(Reverse(current)) = frontier.pop() {
            if distances.get(&current.node_id) != Some(&current.distance) || !(current.distance <= maximum_distance) {
                continue;
            }
            if current.node_id == end {
                break;
            }
            let Some(neighbors) = self.index.adjacency.get(&current.node_id) else { continue };
            for neighbor in neighbors {
                if banned_nodes.contains(&neighbor.node_id) || banned_edges.contains(&neighbor.edge_index) {
                    continue;
                }
                let dist = current.distance + neighbor.distance;
                let known = distances.get(&neighbor.node_id).copied().unwrap_or(f64::INFINITY);
                if !(dist <= maximum_distance && dist < known) {
                    continue;
                }
                distances.insert(neighbor.node_id, dist);
                previous.insert(neighbor.node_id, (current.node_id, neighbor.edge_index));
                frontier.push(Reverse(HeapEntry { distance: dist, node_id: neighbor.node_id }));
            }
        }
        distances.get(&end).map(|&d| (d, previous))
    }

    /// The best way between two candidates and what else was possible, or
    /// `None` if nothing fits `parameters.maximum_distance`.
    pub fn transition(&mut self, start: &Candidate, end: &Candidate, parameters: &TransitionParameters) -> Option<Transition> {
        let index = self.index;
        let start_edge = &index.edges[start.edge_index];
        let mut options: Vec<PathOption> = Vec::new();
        if start.edge_index == end.edge_index {
            options.push(PathOption {
                distance: (end.offset_meters - start.offset_meters).abs(),
                coordinates: vec![start.coordinate(), end.coordinate()],
                signature: vec![Traversal { edge_index: start.edge_index, is_forward: end.offset_meters >= start.offset_meters }],
                trail_names: start_edge.display_name().map(|n| vec![n.to_owned()]).unwrap_or_default(),
            });
        }
        options.extend(self.collect_node_path_options(start, end, parameters));

        // Unique by signature, first position kept, shorter distance wins.
        let mut unique: Vec<PathOption> = Vec::new();
        let mut positions: HashMap<Vec<Traversal>, usize> = HashMap::new();
        for option in options {
            if !(option.distance <= parameters.maximum_distance) {
                continue;
            }
            match positions.get(&option.signature) {
                Some(&at) => {
                    if option.distance < unique[at].distance {
                        unique[at] = option;
                    }
                }
                None => {
                    positions.insert(option.signature.clone(), unique.len());
                    unique.push(option);
                }
            }
        }
        let expected = parameters.expected_distance;
        unique.sort_by(|lhs, rhs| {
            let (le, re) = ((lhs.distance - expected).abs(), (rhs.distance - expected).abs());
            if le == re {
                lhs.distance.total_cmp(&rhs.distance)
            } else if le < re {
                Ordering::Less
            } else {
                Ordering::Greater
            }
        });
        let best = unique.first()?;
        let likelihood_margin = likelihood_margin(&unique, parameters);
        let alternatives = if parameters.is_sparse {
            unique
                .iter()
                .take(2)
                .map(|alt| {
                    let mut names = alt.trail_names.clone();
                    names.sort();
                    TransitionAlternative { distance_meters: alt.distance, coordinates: alt.coordinates.clone(), trail_names: names }
                })
                .collect()
        } else {
            Vec::new()
        };
        Some(Transition {
            distance_meters: best.distance,
            coordinates: best.coordinates.clone(),
            likelihood_margin,
            trail_names: best.trail_names.clone(),
            alternatives,
        })
    }

    fn collect_node_path_options(&mut self, start: &Candidate, end: &Candidate, parameters: &TransitionParameters) -> Vec<PathOption> {
        let index = self.index;
        let start_edge = &index.edges[start.edge_index];
        let end_edge = &index.edges[end.edge_index];
        let start_endpoints = index.endpoints(start.edge_index, start.offset_meters, false);
        let end_endpoints = index.endpoints(end.edge_index, end.offset_meters, false);
        let option_limit = if parameters.is_sparse { 5 } else { 1 };
        let mut options = Vec::new();
        for start_endpoint in start_endpoints {
            for end_endpoint in end_endpoints {
                let available = parameters.maximum_distance - start_endpoint.cost - end_endpoint.cost;
                if !(available >= 0.0) {
                    continue;
                }
                for path in self.path_options(start_endpoint.node_id, end_endpoint.node_id, available, option_limit) {
                    if !parameters.has_distance_evidence
                        && doubles_back(
                            index,
                            &path_signature(
                                index,
                                start,
                                &start_endpoint,
                                &path,
                                end,
                                &end_endpoint,
                                (TURN_TOLERANCE_METERS, TURN_TOLERANCE_METERS),
                            ),
                        )
                    {
                        continue;
                    }
                    let mut coordinates = vec![start.coordinate()];
                    coordinates.extend(path.nodes.iter().filter_map(|n| index.nodes.get(n).copied()));
                    coordinates.push(end.coordinate());
                    let mut names: Vec<String> = Vec::new();
                    let named = std::iter::once(start_edge.display_name())
                        .chain(path.edge_indices.iter().map(|&e| index.edges[e].display_name()))
                        .chain(std::iter::once(end_edge.display_name()))
                        .flatten();
                    for name in named {
                        if !names.iter().any(|n| n == name) {
                            names.push(name.to_owned());
                        }
                    }
                    options.push(PathOption {
                        distance: start_endpoint.cost + path.distance + end_endpoint.cost,
                        coordinates: deduplicated(&coordinates),
                        signature: path_signature(
                            index,
                            start,
                            &start_endpoint,
                            &path,
                            end,
                            &end_endpoint,
                            (parameters.start_endpoint_tolerance, parameters.end_endpoint_tolerance),
                        ),
                        trail_names: names,
                    });
                }
            }
        }
        options
    }
}

fn likelihood_margin(ranked: &[PathOption], parameters: &TransitionParameters) -> f64 {
    if !parameters.is_sparse || ranked.len() < 2 {
        return f64::INFINITY;
    }
    let best = &ranked[0];
    let best_error = (best.distance - parameters.expected_distance).abs();
    let next_error = (ranked[1].distance - parameters.expected_distance).abs();
    let similarly_long = !parameters.has_distance_evidence
        && (ranked[1].distance - best.distance).abs() <= swift_max(ranked[1].distance, best.distance) * SIMILARITY_THRESHOLD_FRACTION;
    if similarly_long { 0.0 } else { swift_max(0.0, (next_error - best_error) / parameters.beta) }
}

fn reconstruct_path(end: i64, start: i64, previous: &HashMap<i64, (i64, usize)>, distance: f64) -> Option<NodePath> {
    let mut nodes = vec![end];
    let mut edges = Vec::new();
    let mut cursor = end;
    while cursor != start {
        let &(from, edge) = previous.get(&cursor)?;
        edges.push(edge);
        cursor = from;
        nodes.push(cursor);
    }
    nodes.reverse();
    edges.reverse();
    Some(NodePath { nodes, edge_indices: edges, distance })
}

/// The edges an option walks, in order and each in its direction, leaving out
/// a stretch of the start's or end's edge no longer than that end's tolerance.
fn path_signature(
    index: &GraphIndex,
    start: &Candidate,
    start_endpoint: &Endpoint,
    path: &NodePath,
    end: &Candidate,
    end_endpoint: &Endpoint,
    tolerances: (f64, f64),
) -> Vec<Traversal> {
    let mut traversals = Vec::with_capacity(path.edge_indices.len() + 2);
    if start_endpoint.cost > tolerances.0 {
        traversals
            .push(Traversal { edge_index: start.edge_index, is_forward: start_endpoint.node_id == index.edges[start.edge_index].to_node });
    }
    for (&edge_index, &node) in path.edge_indices.iter().zip(&path.nodes) {
        traversals.push(Traversal { edge_index, is_forward: node == index.edges[edge_index].from_node });
    }
    if end_endpoint.cost > tolerances.1 {
        traversals
            .push(Traversal { edge_index: end.edge_index, is_forward: end_endpoint.node_id == index.edges[end.edge_index].from_node });
    }
    traversals
}

/// Whether `traversals` walks between two nodes and then straight back
/// between them, along the same edge or another over the same two nodes.
fn doubles_back(index: &GraphIndex, traversals: &[Traversal]) -> bool {
    let ends = |t: &Traversal| {
        let edge = &index.edges[t.edge_index];
        if t.is_forward { (edge.from_node, edge.to_node) } else { (edge.to_node, edge.from_node) }
    };
    traversals.windows(2).any(|w| {
        let (walked_from, walked_to) = ends(&w[0]);
        let (next_from, next_to) = ends(&w[1]);
        next_from == walked_to && next_to == walked_from
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::graph::Network;
    use crate::graph::fixtures::lattice;

    fn params(expected: f64, maximum: f64, sparse: bool) -> TransitionParameters {
        TransitionParameters {
            expected_distance: expected,
            maximum_distance: maximum,
            beta: 10.0,
            is_sparse: sparse,
            has_distance_evidence: false,
            start_endpoint_tolerance: 4.0,
            end_endpoint_tolerance: 4.0,
        }
    }

    #[test]
    fn dijkstra_finds_the_shortest_lattice_path() {
        let index = GraphIndex::new(&lattice(), Network::Trails);
        let mut router = Router::new(&index);
        let none = HashSet::new();
        let none_e = HashSet::new();
        let path = router.shortest_path(0, 22, 1e6, &none, &none_e).unwrap();
        assert_eq!(path.nodes.first(), Some(&0));
        assert_eq!(path.nodes.last(), Some(&22));
        assert_eq!(path.edge_indices.len(), 4);
        assert_eq!(path.nodes.len(), 5);
        assert!(router.shortest_path(0, 22, 10.0, &none, &none_e).is_none());
        assert!(router.shortest_path(0, 999, 1e6, &none, &none_e).is_none());
        let same = router.shortest_path(0, 0, 0.0, &none, &none_e).unwrap();
        assert_eq!((same.nodes, same.distance), (vec![0], 0.0));
    }

    #[test]
    fn cache_returns_the_reverse_for_the_opposite_query() {
        let index = GraphIndex::new(&lattice(), Network::Trails);
        let mut router = Router::new(&index);
        let none = HashSet::new();
        let none_e = HashSet::new();
        let there = router.shortest_path(0, 22, 1e6, &none, &none_e).unwrap();
        let back = router.shortest_path(22, 0, 1e6, &none, &none_e).unwrap();
        let mut reversed = there.nodes.clone();
        reversed.reverse();
        assert_eq!(back.nodes, reversed);
        assert_eq!(back.distance, there.distance);
    }

    #[test]
    fn yen_returns_distinct_simple_paths_in_cost_order() {
        let index = GraphIndex::new(&lattice(), Network::Trails);
        let mut router = Router::new(&index);
        let paths = router.path_options(0, 22, 1e6, 5);
        assert_eq!(paths.len(), 5);
        assert!(paths.windows(2).all(|w| w[0].distance <= w[1].distance));
        let signatures: HashSet<_> = paths.iter().map(|p| p.edge_indices.clone()).collect();
        assert_eq!(signatures.len(), paths.len());
        for p in &paths {
            let unique: HashSet<_> = p.nodes.iter().collect();
            assert_eq!(unique.len(), p.nodes.len());
        }
        assert!(router.path_options(0, 22, 1e6, 0).is_empty());
        assert_eq!(router.path_options(0, 22, 1e6, 1).len(), 1);
    }

    #[test]
    fn same_edge_transition_is_the_offset_difference() {
        let index = GraphIndex::new(&lattice(), Network::Trails);
        let mut router = Router::new(&index);
        let edge = &index.edges()[0];
        let at =
            |offset: f64| Candidate { edge_index: 0, lat: 47.0, lon: 11.0 + offset * 1e-5, offset_meters: offset, off_route_meters: 0.0 };
        let (a, b) = (at(5.0), at(30.0));
        assert!(edge.length_meters > 30.0);
        let t = router.transition(&a, &b, &params(25.0, 200.0, false)).unwrap();
        assert!((t.distance_meters - 25.0).abs() < 1e-9);
        assert_eq!(t.trail_names, vec!["Row".to_string()]);
        assert!(t.alternatives.is_empty());
        assert_eq!(t.likelihood_margin, f64::INFINITY);
        // Too far for the budget: abstain.
        assert!(router.transition(&a, &b, &params(25.0, 10.0, false)).is_none());
    }

    #[test]
    fn sparse_transition_offers_at_most_two_ranked_alternatives() {
        let index = GraphIndex::new(&lattice(), Network::Trails);
        let mut router = Router::new(&index);
        let len = index.edges()[0].length_meters;
        let cand = |offset: f64| Candidate { edge_index: 0, lat: 47.0, lon: 11.0, offset_meters: offset, off_route_meters: 0.0 };
        let t = router.transition(&cand(len * 0.8), &cand(len * 0.2), &params(len * 0.6, 500.0, true)).unwrap();
        assert!((t.distance_meters - len * 0.6).abs() < 1e-9);
        assert!(!t.alternatives.is_empty() && t.alternatives.len() <= 2);
    }

    #[test]
    fn dedup_drops_coincident_points() {
        let a = LatLon::new(47.0, 11.0);
        let out = deduplicated(&[a, a, LatLon::new(47.0, 11.000_000_1), LatLon::new(47.001, 11.0)]);
        assert_eq!(out.len(), 2);
    }
}
