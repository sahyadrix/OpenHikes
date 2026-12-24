//! The bodies of the fuzz targets, as plain functions.
//!
//! They live here, not in `fuzz_targets/*.rs`, so that the same code runs under two
//! drivers: libFuzzer (`cargo +nightly fuzz run <target>`, Linux/macOS) and the stable
//! replay in `tests/replay.rs`, which feeds them the seed corpus and a seeded stream of
//! pseudo-random bytes on every machine, Windows included, and in ordinary CI.
#![allow(missing_docs)]

use arbitrary::Arbitrary;
use openhikes_core::RoutePoint;
use openhikes_core::elevation;
use openhikes_core::follow::{WatchRouteTracker, WatchTrailPoint};
use openhikes_core::geo::{self, LatLon};
use openhikes_core::gpx::{self, ExportTrack, Limits, ParseOptions};
use openhikes_core::graph::{GraphEdge, GraphIndex, GraphNode, Network, TrailGraph};
use openhikes_core::matching::{RecordingPoint, match_trace};
use openhikes_core::mercator;
use openhikes_core::profile::RouteProfile;
use openhikes_core::routing::Router;
use openhikes_core::simplify::{decimated_indices, decimated_indices_keeping, rdp_indices};
use openhikes_core::stats::{route_statistics, route_statistics_with_distance};
use std::collections::{BTreeMap, HashSet};

/// Fuzzes the one door untrusted bytes come through.
///
/// Contract (the Swift `GPXFuzzTests` contract, plus two the Rust API makes cheap): the
/// import returns a typed error or tracks the rest of the app can hold; every track it
/// returns can be exported again and re-imported with the same point count.
pub fn gpx_parse(data: &[u8]) {
    let mut options = ParseOptions::new(1_900_000_000.0);
    // Small ceilings keep every execution fast and exercise the refusal paths.
    options.limits = Limits { max_file_size_bytes: 1 << 20, max_point_count: 5_000, ..Limits::default() };
    let Ok(contents) = gpx::parse(data, &options) else { return };
    for track in &contents.tracks {
        assert!(track.distance_meters.is_finite() && track.distance_meters >= 0.0);
        for p in &track.route {
            assert!(mercator::is_representable(p.lat, p.lon));
            assert!(p.elevation.is_none_or(f64::is_finite));
        }
        let stats = route_statistics(&track.route);
        assert!(stats.duration.is_none_or(|d| d.is_finite() && d >= 0.0));
        assert!(stats.max_meters_per_second.is_none_or(f64::is_finite));
        if let Some((lo, hi)) = RouteProfile::new(&track.route).elevation_range() {
            assert!(lo.is_finite() && hi.is_finite());
        }
        // Anything the importer keeps, the exporter must be able to write...
        let export = ExportTrack {
            name: track.name.clone().unwrap_or_default(),
            description: track.description.clone(),
            author: track.author.clone(),
            keywords: track.keywords.clone(),
            date: track.start_time.unwrap_or(0.0),
            route: track.route.clone(),
            photographs: track.photographs.clone(),
            places: track.places.clone(),
        };
        let xml = gpx::write(&export, "Photo").expect("a parsed track is always exportable");
        // ...and the result must be readable as a line of the same length.
        if track.route.len() >= 2 {
            let again = gpx::parse(xml.as_bytes(), &options).expect("exported GPX is readable");
            assert_eq!(again.tracks[0].route.len(), track.route.len());
        }
    }
}

#[derive(Arbitrary, Debug)]
pub struct MatchNode {
    id: u8,
    lat: f64,
    lon: f64,
}

#[derive(Arbitrary, Debug)]
pub struct MatchEdge {
    from: u8,
    to: u8,
    length: f64,
    named: bool,
    highway: u8,
}

#[derive(Arbitrary, Debug)]
pub struct MatchFix {
    lat: f64,
    lon: f64,
    timestamp: f64,
    accuracy: f64,
    flags: u8,
}

/// Structured input for [`match_trace_input`]: hostile numbers (NaN, infinities),
/// duplicate node ids, edges to nodes that do not exist, negative lengths.
#[derive(Arbitrary, Debug)]
pub struct MatchInput {
    nodes: Vec<MatchNode>,
    edges: Vec<MatchEdge>,
    fixes: Vec<MatchFix>,
    gaps: Vec<(u8, f64)>,
}

const HIGHWAYS: [Option<&str>; 5] = [None, Some("footway"), Some("path"), Some("residential"), Some("steps")];

/// Fuzzes map matching. Contract: a typed error or a result with one leg per
/// consecutive pair of fixes (or the input back untouched for an empty graph); never a
/// panic or a hang.
pub fn match_trace_input(input: &MatchInput) {
    if input.nodes.len() > 64 || input.edges.len() > 128 || input.fixes.len() > 64 {
        return;
    }
    let nodes = input.nodes.iter().map(|n| GraphNode { id: i64::from(n.id), lat: n.lat, lon: n.lon }).collect();
    let edges = input
        .edges
        .iter()
        .enumerate()
        .map(|(i, e)| GraphEdge {
            way_id: i as i64,
            from_node: i64::from(e.from),
            to_node: i64::from(e.to),
            length_meters: e.length,
            name: e.named.then(|| format!("Trail {}", i % 3)),
            highway: HIGHWAYS[usize::from(e.highway) % HIGHWAYS.len()].map(str::to_owned),
            ..GraphEdge::default()
        })
        .collect();
    let Ok(graph) = TrailGraph::new(nodes, edges) else { return };
    let index = GraphIndex::new(&graph, Network::Trails);
    let fixes: Vec<RecordingPoint> = input
        .fixes
        .iter()
        .map(|f| RecordingPoint {
            lat: f.lat,
            lon: f.lon,
            timestamp: f.timestamp,
            horizontal_accuracy: f.accuracy,
            elevation: None,
            course: None,
            speed: None,
            flags: u32::from(f.flags),
        })
        .collect();
    let gaps: BTreeMap<usize, f64> = input.gaps.iter().map(|&(i, d)| (usize::from(i), d)).collect();
    if let Ok(result) = match_trace(&index, &fixes, &gaps) {
        if fixes.len() > 1 && !graph.is_empty() {
            assert_eq!(result.legs.len(), fixes.len() - 1);
        }
    }
    // Routing input: hostile node ids, limits and distance budgets straight into the router.
    let mut router = Router::new(&index);
    let ids: Vec<i64> = input.nodes.iter().map(|n| i64::from(n.id)).collect();
    for (k, &(raw, budget)) in input.gaps.iter().take(8).enumerate() {
        let start = ids.get(usize::from(raw) % ids.len().max(1)).copied().unwrap_or(0);
        let end = ids.get((usize::from(raw) / 2 + k) % ids.len().max(1)).copied().unwrap_or(1);
        let _ = router.shortest_path(start, end, budget, &HashSet::new(), &HashSet::new());
        let _ = router.path_options(start, end, budget, 1 + usize::from(raw) % 4);
    }
}

#[derive(Arbitrary, Debug)]
pub struct NumericPoint {
    lat: f64,
    lon: f64,
    elevation: Option<f64>,
    timestamp: Option<f64>,
    flags: u8,
}

/// Any `f64` a Kotlin caller could send across the FFI.
#[derive(Arbitrary, Debug)]
pub struct NumericInput {
    route: Vec<NumericPoint>,
    probes: Vec<(f64, f64, Option<f64>)>,
    scalars: Vec<f64>,
    count: u16,
    max_points: i64,
    required: Vec<u16>,
}

/// Fuzzes the numeric API the FFI exposes. Contract: no panic (results over NaN input
/// are unspecified but must exist).
pub fn numeric_surface(input: &NumericInput) {
    if input.route.len() > 2_000 || input.probes.len() > 200 {
        return;
    }
    let route: Vec<RoutePoint> = input
        .route
        .iter()
        .map(|p| RoutePoint {
            lat: p.lat,
            lon: p.lon,
            elevation: p.elevation,
            timestamp: p.timestamp,
            inferred: p.flags & 1 != 0,
            paused: p.flags & 2 != 0,
            non_pedestrian: p.flags & 4 != 0,
        })
        .collect();
    let first = input.scalars.first().copied().unwrap_or(0.0);
    let second = input.scalars.get(1).copied().unwrap_or(0.0);
    let _ = route_statistics(&route);
    let _ = route_statistics_with_distance(&route, first);
    let _ = elevation::summarize(&route);
    let _ = elevation::despiked(&route);
    let profile = RouteProfile::new(&route);
    let _ = profile.coordinates_at_distances(&input.scalars);
    let _ = profile.climb(first, second);
    let _ = (profile.total_distance_meters(), profile.elevation_range(), profile.samples());
    let fixes: Vec<LatLon> = input.probes.iter().map(|p| LatLon::new(p.0, p.1)).collect();
    let courses: Vec<Option<f64>> = input.probes.iter().map(|p| p.2).collect();
    let _ = profile.match_batch(&fixes, &courses, Some(first));
    let points = route.iter().map(|p| WatchTrailPoint { lat: p.lat, lon: p.lon, elevation_meters: p.elevation }).collect();
    let paused: Vec<usize> = input.required.iter().map(|&i| usize::from(i)).collect();
    let mut tracker = WatchRouteTracker::new(points, &paused, second);
    let _ = tracker.advance_batch(&fixes, &courses);
    tracker.forget_position();
    let line: Vec<LatLon> = route.iter().map(RoutePoint::coordinate).collect();
    let _ = rdp_indices(&line, first);
    let _ = geo::length_meters(&line);
    let _ = decimated_indices(usize::from(input.count), input.max_points);
    let _ = decimated_indices_keeping(usize::from(input.count), input.max_points, &paused);
    let flat: Vec<f64> = input.probes.iter().flat_map(|p| [p.0, p.1]).collect();
    let _ = mercator::project_batch(&flat);
    let _ = geo::validate_coordinates(&flat);
}
