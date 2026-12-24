//! The OSM walking graph and the index the matcher and router search: a port
//! of Swift `TrailGraph`, `TrailGraphHighway` and the construction,
//! projection and candidate parts of `TrailMatcherGraphIndex`.
//!
//! Ways are split at every OSM node, so shared node ids are the junctions.

use crate::error::GraphError;
use crate::geo::{LatLon, interpolate, project, swift_max};
use crate::spatial::{EdgeGrid, Segment};
use std::cmp::Ordering;
use std::collections::{BTreeMap, BinaryHeap, HashMap, HashSet};

/// `highway` values and what walking them costs (`TrailGraphHighway`).
pub mod highway {
    /// What a hiker follows: everything a recording is matched against.
    pub const TRAILS: [&str; 7] = ["path", "footway", "track", "bridleway", "steps", "cycleway", "via_ferrata"];

    /// Roads a drawn leg may use to join trails, with how much dearer a metre
    /// of each is than a metre of trail.
    pub const CONNECTOR_COSTS: [(&str, f64); 12] = [
        ("pedestrian", 1.0),
        ("living_street", 1.2),
        ("service", 1.2),
        ("residential", 1.5),
        ("unclassified", 1.5),
        ("road", 1.5),
        ("tertiary", 2.0),
        ("tertiary_link", 2.0),
        ("secondary", 3.0),
        ("secondary_link", 3.0),
        ("primary", 4.0),
        ("primary_link", 4.0),
    ];

    /// Whether a way tagged `highway` is a trail. `None` counts as one:
    /// edges decoded before roads were downloaded were all trails.
    #[must_use]
    pub fn is_trail(highway: Option<&str>) -> bool {
        highway.is_none_or(|h| TRAILS.contains(&h))
    }

    /// What a metre of this way costs a drawn leg, relative to a metre of
    /// trail.
    #[must_use]
    pub fn walking_cost(highway: Option<&str>) -> f64 {
        highway.and_then(|h| CONNECTOR_COSTS.iter().find(|(name, _)| *name == h)).map_or(1.0, |&(_, cost)| cost)
    }

    /// Every `highway` value the graph keeps, sorted.
    #[must_use]
    pub fn all() -> Vec<&'static str> {
        let mut all: Vec<&'static str> = TRAILS.iter().copied().chain(CONNECTOR_COSTS.iter().map(|&(n, _)| n)).collect();
        all.sort_unstable();
        all.dedup();
        all
    }
}

/// An OSM node.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct GraphNode {
    /// OSM node id.
    pub id: i64,
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
}

/// One way segment between two nodes (`TrailGraphEdge`).
#[derive(Debug, Clone, PartialEq, Default)]
pub struct GraphEdge {
    /// OSM way id; with `segment_index` it orders the edges.
    pub way_id: i64,
    /// Position of this segment within its way.
    pub segment_index: i64,
    /// Node the segment starts at.
    pub from_node: i64,
    /// Node the segment ends at.
    pub to_node: i64,
    /// Length in metres.
    pub length_meters: f64,
    /// OSM `name`.
    pub name: Option<String>,
    /// Name of the hiking route relation.
    pub hiking_route_name: Option<String>,
    /// OSM `sac_scale`.
    pub sac_scale: Option<String>,
    /// OSM `trail_visibility`.
    pub trail_visibility: Option<String>,
    /// OSM `access`.
    pub access: Option<String>,
    /// OSM `surface`.
    pub surface: Option<String>,
    /// OSM `tracktype`.
    pub tracktype: Option<String>,
    /// OSM `highway`; `None` on old edges, all of which were trails.
    pub highway: Option<String>,
}

impl GraphEdge {
    /// The hiking route's name, else the way's.
    #[must_use]
    pub fn display_name(&self) -> Option<&str> {
        self.hiking_route_name.as_deref().or(self.name.as_deref())
    }

    /// Whether this is a trail rather than a road joining two.
    #[must_use]
    pub fn is_trail(&self) -> bool {
        highway::is_trail(self.highway.as_deref())
    }
}

/// A compact walking graph. Edge order is significant (matcher results name
/// edges by index); use [`TrailGraph::sorted`] for the canonical order.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct TrailGraph {
    /// Nodes.
    pub nodes: Vec<GraphNode>,
    /// Edges.
    pub edges: Vec<GraphEdge>,
}

impl TrailGraph {
    /// Validates and wraps `nodes` and `edges`, keeping their order.
    ///
    /// # Errors
    /// [`GraphError::NonFiniteNode`] for a NaN/infinite coordinate;
    /// [`GraphError::InvalidLength`] for a NaN, infinite or negative length.
    pub fn new(nodes: Vec<GraphNode>, edges: Vec<GraphEdge>) -> Result<Self, GraphError> {
        if let Some(node) = nodes.iter().position(|n| !(n.lat.is_finite() && n.lon.is_finite())) {
            return Err(GraphError::NonFiniteNode { node });
        }
        if let Some(edge) = edges.iter().position(|e| !(e.length_meters.is_finite() && e.length_meters >= 0.0)) {
            return Err(GraphError::InvalidLength { edge });
        }
        Ok(Self { nodes, edges })
    }

    /// `TrailGraph(sorting:edges:)`: nodes by id, edges by (way, segment).
    ///
    /// # Errors
    /// As [`TrailGraph::new`].
    pub fn sorted(mut nodes: Vec<GraphNode>, mut edges: Vec<GraphEdge>) -> Result<Self, GraphError> {
        nodes.sort_by_key(|n| n.id);
        edges.sort_by_key(|e| (e.way_id, e.segment_index));
        Self::new(nodes, edges)
    }

    /// `TrailGraph(merging:)`: every node and edge once, the copy of the last
    /// graph that holds an id winning, in canonical order.
    ///
    /// # Errors
    /// As [`TrailGraph::new`].
    pub fn merging(graphs: &[TrailGraph]) -> Result<Self, GraphError> {
        let mut nodes: BTreeMap<i64, GraphNode> = BTreeMap::new();
        let mut edges: BTreeMap<(i64, i64), GraphEdge> = BTreeMap::new();
        for graph in graphs {
            for n in &graph.nodes {
                nodes.insert(n.id, *n);
            }
            for e in &graph.edges {
                edges.insert((e.way_id, e.segment_index), e.clone());
            }
        }
        Self::new(nodes.into_values().collect(), edges.into_values().collect())
    }

    /// No nodes or no edges.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.nodes.is_empty() || self.edges.is_empty()
    }
}

/// Which ways an index covers and what walking one costs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Network {
    /// Trails only, each metre costing a metre: what a recording is matched
    /// against.
    Trails,
    /// Trails and the roads joining them, roads costing more.
    Walking,
}

/// A neighbour reached along an edge.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Adjacency {
    pub node_id: i64,
    pub edge_index: usize,
    pub distance: f64,
}

/// A coordinate projected onto one edge (`EdgeProjection` /
/// `TrailMatcherCandidate`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Candidate {
    /// Index into [`GraphIndex::edges`].
    pub edge_index: usize,
    /// Degrees north of the nearest point on the edge.
    pub lat: f64,
    /// Degrees east of the nearest point on the edge.
    pub lon: f64,
    /// Metres from the edge's `from_node` along the edge to that point.
    pub offset_meters: f64,
    /// Metres from the coordinate to that point.
    pub off_route_meters: f64,
}

impl Candidate {
    /// The projected position.
    #[must_use]
    pub const fn coordinate(&self) -> LatLon {
        LatLon::new(self.lat, self.lon)
    }
}

impl Eq for Candidate {}

impl Ord for Candidate {
    fn cmp(&self, other: &Self) -> Ordering {
        self.off_route_meters.total_cmp(&other.off_route_meters).then(self.edge_index.cmp(&other.edge_index))
    }
}

impl PartialOrd for Candidate {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

/// One side an edge can be left through, and what reaching it costs.
#[derive(Debug, Clone, Copy)]
pub struct Endpoint {
    /// The node.
    pub node_id: i64,
    /// Metres (or weighted metres) from the offset to the node.
    pub cost: f64,
}

/// Most candidate edges kept per fix.
pub const MAXIMUM_CANDIDATES_PER_FIX: usize = 8;
const CANDIDATE_SEARCH_RADIUS_METERS: f64 = 50.0;
const CANDIDATE_SEARCH_ACCURACY_FACTOR: f64 = 3.0;

/// The searchable form of a [`TrailGraph`]. Immutable once built, so one
/// index serves any number of matches; the shortest-path cache that
/// `TrailMatcherGraphIndex` kept inside itself lives in the per-call
/// [`crate::routing::Router`] instead, which keeps results independent of
/// call history.
#[derive(Debug, Clone)]
pub struct GraphIndex {
    pub(crate) nodes: HashMap<i64, LatLon>,
    pub(crate) edges: Vec<GraphEdge>,
    pub(crate) edge_endpoints: Vec<Segment>,
    pub(crate) edge_weights: Vec<f64>,
    pub(crate) adjacency: HashMap<i64, Vec<Adjacency>>,
    grid: EdgeGrid,
    source_empty: bool,
}

impl GraphIndex {
    /// Builds the index. Edges whose nodes are missing are skipped, as in
    /// Swift; for [`Network::Trails`] so are roads.
    #[must_use]
    pub fn new(graph: &TrailGraph, network: Network) -> Self {
        let node_map: HashMap<i64, LatLon> = graph.nodes.iter().map(|n| (n.id, LatLon::new(n.lat, n.lon))).collect();
        let mut edges = Vec::with_capacity(graph.edges.len());
        let mut edge_endpoints = Vec::with_capacity(graph.edges.len());
        for edge in &graph.edges {
            if network == Network::Trails && !edge.is_trail() {
                continue;
            }
            let (Some(&start), Some(&end)) = (node_map.get(&edge.from_node), node_map.get(&edge.to_node)) else {
                continue;
            };
            edges.push(edge.clone());
            edge_endpoints.push(Segment { start, end });
        }
        // Only the nodes a kept edge touches, so that a trails index holds the
        // same whether or not its graph has roads in it.
        let nodes = if network == Network::Walking {
            node_map
        } else {
            let touched: HashSet<i64> = edges.iter().flat_map(|e| [e.from_node, e.to_node]).collect();
            node_map.into_iter().filter(|(id, _)| touched.contains(id)).collect()
        };
        let edge_weights: Vec<f64> =
            edges.iter().map(|e| if network == Network::Walking { highway::walking_cost(e.highway.as_deref()) } else { 1.0 }).collect();
        let mut adjacency: HashMap<i64, Vec<Adjacency>> = HashMap::new();
        for (edge_index, edge) in edges.iter().enumerate() {
            let cost = edge.length_meters * edge_weights[edge_index];
            adjacency.entry(edge.from_node).or_default().push(Adjacency { node_id: edge.to_node, edge_index, distance: cost });
            adjacency.entry(edge.to_node).or_default().push(Adjacency { node_id: edge.from_node, edge_index, distance: cost });
        }
        let grid = EdgeGrid::new(&edge_endpoints);
        Self { nodes, edges, edge_endpoints, edge_weights, adjacency, grid, source_empty: graph.is_empty() }
    }

    /// Whether the graph this index was built from had no nodes or no edges,
    /// which the matcher answers with the points it was given (TrailGraph.isEmpty).
    #[must_use]
    pub const fn source_is_empty(&self) -> bool {
        self.source_empty
    }

    /// The edges the index kept, in the order [`Candidate::edge_index`] names.
    #[must_use]
    pub fn edges(&self) -> &[GraphEdge] {
        &self.edges
    }

    /// What crossing all of edge `index` costs a route.
    #[must_use]
    pub fn cost_of_edge(&self, index: usize) -> f64 {
        self.edges[index].length_meters * self.edge_weights[index]
    }

    /// Calls `body` with `coordinate`'s projection onto every edge within
    /// `radius_meters`, in grid order.
    pub fn for_each_projection(&self, coordinate: LatLon, radius_meters: f64, mut body: impl FnMut(Candidate)) {
        self.grid.for_each_near(coordinate, radius_meters, |edge_index| {
            let ends = self.edge_endpoints[edge_index];
            let projection = project(coordinate, ends.start, ends.end);
            if !(projection.off_route_meters <= radius_meters) {
                return;
            }
            let at = interpolate(ends.start, ends.end, projection.fraction);
            body(Candidate {
                edge_index,
                lat: at.lat,
                lon: at.lon,
                offset_meters: self.edges[edge_index].length_meters * projection.fraction,
                off_route_meters: projection.off_route_meters,
            });
        });
    }

    /// The (at most eight) closest edges to a fix, nearest first, ties by
    /// edge index.
    #[must_use]
    pub fn candidates(&self, coordinate: LatLon, horizontal_accuracy: f64) -> Vec<Candidate> {
        let radius = swift_max(CANDIDATE_SEARCH_RADIUS_METERS, horizontal_accuracy * CANDIDATE_SEARCH_ACCURACY_FACTOR);
        let mut closest: BinaryHeap<Candidate> = BinaryHeap::with_capacity(MAXIMUM_CANDIDATES_PER_FIX + 1);
        self.for_each_projection(coordinate, radius, |candidate| {
            closest.push(candidate);
            if closest.len() > MAXIMUM_CANDIDATES_PER_FIX {
                closest.pop();
            }
        });
        closest.into_sorted_vec()
    }

    /// The two nodes a point `offset_meters` along edge `edge_index` can leave
    /// it through, from-node first. Neither cost is below zero.
    #[must_use]
    pub fn endpoints(&self, edge_index: usize, offset_meters: f64, weighted: bool) -> [Endpoint; 2] {
        let edge = &self.edges[edge_index];
        let weight = if weighted { self.edge_weights[edge_index] } else { 1.0 };
        [
            Endpoint { node_id: edge.from_node, cost: swift_max(0.0, offset_meters) * weight },
            Endpoint { node_id: edge.to_node, cost: swift_max(0.0, edge.length_meters - offset_meters) * weight },
        ]
    }
}

#[cfg(test)]
pub(crate) mod fixtures {
    use super::*;

    /// A 3x3 lattice of footpaths with ~55 m spacing, node id = 10*row+col,
    /// plus a parallel service road along the south side.
    pub fn lattice() -> TrailGraph {
        let (lat0, lon0, step) = (47.0, 11.0, 0.0005);
        let mut nodes = Vec::new();
        for r in 0..3 {
            for c in 0..3 {
                nodes.push(GraphNode { id: 10 * r + c, lat: lat0 + step * r as f64, lon: lon0 + step * 1.5 * c as f64 });
            }
        }
        let by_id = |id: i64| nodes.iter().find(|n| n.id == id).copied().unwrap();
        let mut edges = Vec::new();
        let mut add = |way: i64, seg: i64, a: i64, b: i64, highway: &str, name: Option<&str>| {
            let (na, nb) = (by_id(a), by_id(b));
            let length = crate::geo::distance_meters(LatLon::new(na.lat, na.lon), LatLon::new(nb.lat, nb.lon));
            edges.push(GraphEdge {
                way_id: way,
                segment_index: seg,
                from_node: a,
                to_node: b,
                length_meters: length,
                name: name.map(str::to_owned),
                highway: Some(highway.to_owned()),
                ..GraphEdge::default()
            });
        };
        for r in 0..3 {
            add(100 + r, 0, 10 * r, 10 * r + 1, "path", Some("Row"));
            add(100 + r, 1, 10 * r + 1, 10 * r + 2, "path", Some("Row"));
        }
        for c in 0..3 {
            add(200 + c, 0, c, 10 + c, "footway", None);
            add(200 + c, 1, 10 + c, 20 + c, "footway", None);
        }
        add(300, 0, 0, 1, "residential", Some("Lane"));
        TrailGraph::new(nodes, edges).unwrap()
    }
}

#[cfg(test)]
mod tests {
    use super::fixtures::lattice;
    use super::*;

    #[test]
    fn highway_tables() {
        assert!(highway::is_trail(None));
        assert!(highway::is_trail(Some("path")));
        assert!(!highway::is_trail(Some("residential")));
        assert_eq!(highway::walking_cost(Some("primary_link")), 4.0);
        assert_eq!(highway::walking_cost(Some("motorway")), 1.0);
        assert_eq!(highway::walking_cost(None), 1.0);
        let all = highway::all();
        assert_eq!(all.len(), 19);
        assert!(all.windows(2).all(|w| w[0] < w[1]));
    }

    #[test]
    fn graph_validation_is_typed() {
        let node = |id, lat| GraphNode { id, lat, lon: 0.0 };
        assert_eq!(TrailGraph::new(vec![node(1, f64::NAN)], vec![]), Err(GraphError::NonFiniteNode { node: 0 }));
        let edge = |len| GraphEdge { length_meters: len, ..GraphEdge::default() };
        assert_eq!(TrailGraph::new(vec![], vec![edge(1.0), edge(-1.0)]), Err(GraphError::InvalidLength { edge: 1 }));
        assert_eq!(TrailGraph::new(vec![], vec![edge(f64::INFINITY)]), Err(GraphError::InvalidLength { edge: 0 }));
    }

    #[test]
    fn sorting_and_merging() {
        let mut g = lattice();
        g.nodes.reverse();
        g.edges.reverse();
        let sorted = TrailGraph::sorted(g.nodes.clone(), g.edges.clone()).unwrap();
        assert!(sorted.nodes.windows(2).all(|w| w[0].id < w[1].id));
        assert!(sorted.edges.windows(2).all(|w| (w[0].way_id, w[0].segment_index) < (w[1].way_id, w[1].segment_index)));
        let mut changed = sorted.clone();
        changed.edges[0].name = Some("Newer".into());
        let merged = TrailGraph::merging(&[sorted.clone(), changed]).unwrap();
        assert_eq!(merged.edges.len(), sorted.edges.len());
        assert_eq!(merged.edges[0].name.as_deref(), Some("Newer"));
    }

    #[test]
    fn trails_index_leaves_the_road_out() {
        let g = lattice();
        let trails = GraphIndex::new(&g, Network::Trails);
        let walking = GraphIndex::new(&g, Network::Walking);
        assert_eq!(trails.edges().len(), g.edges.len() - 1);
        assert_eq!(walking.edges().len(), g.edges.len());
        assert!((walking.cost_of_edge(walking.edges().len() - 1) - 1.5 * walking.edges().last().unwrap().length_meters).abs() < 1e-9);
    }

    #[test]
    fn candidates_are_nearest_first_and_capped() {
        let index = GraphIndex::new(&lattice(), Network::Trails);
        // On the middle of the south row's first edge.
        let c = index.candidates(LatLon::new(47.0, 11.00037), 5.0);
        assert!(!c.is_empty() && c.len() <= MAXIMUM_CANDIDATES_PER_FIX);
        assert!(c.windows(2).all(|w| w[0] <= w[1]));
        assert!(c[0].off_route_meters < 1e-6);
        assert_eq!(index.edges()[c[0].edge_index].way_id, 100);
        // A far-away fix has none.
        assert!(index.candidates(LatLon::new(48.0, 12.0), 5.0).is_empty());
    }

    #[test]
    fn endpoints_never_cost_less_than_zero() {
        let index = GraphIndex::new(&lattice(), Network::Trails);
        let len = index.edges()[0].length_meters;
        let e = index.endpoints(0, len + 1e-9, false);
        assert_eq!(e[1].cost, 0.0);
        assert!((e[0].cost - (len + 1e-9)).abs() < 1e-9);
        assert_eq!(index.endpoints(0, -5.0, false)[0].cost, 0.0);
    }
}
