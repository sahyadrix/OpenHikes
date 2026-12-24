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
use openhikes_core::error::GpxError;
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

/// A coordinate as the exporter writes it and the importer then reads it back: latitude
/// to seven decimals, longitude folded into `[-180, 180)` with seven decimals.
fn as_written(lat: f64, lon: f64) -> (f64, f64) {
    let lat = format!("{lat:.7}").parse().unwrap_or(f64::NAN);
    let lon = gpx::formatted_longitude(lon).parse().unwrap_or(f64::NAN);
    (lat, lon)
}

/// The importer's placeholder rule for a recorded track, written out here from its
/// documentation (Swift `GPXImport.droppingPlaceholderFixes`, the Rust
/// `gpx::TELEPORT_*` constants) and not taken from a second import: an interior fix is
/// dropped when it is further than `TELEPORT_DISTANCE_METERS` from both neighbours
/// while those two neighbours lie within `TELEPORT_NEIGHBOR_SPAN_METERS` of each other.
/// One pass; the first and last fix always stay.
fn without_isolated_jumps(points: Vec<(f64, f64)>) -> Vec<(f64, f64)> {
    if points.len() <= 2 {
        return points;
    }
    let apart = |a: (f64, f64), b: (f64, f64)| geo::distance_meters(LatLon::new(a.0, a.1), LatLon::new(b.0, b.1));
    let mut kept = vec![points[0]];
    for w in points.windows(3) {
        let isolated = apart(w[0], w[1]) > gpx::TELEPORT_DISTANCE_METERS
            && apart(w[1], w[2]) > gpx::TELEPORT_DISTANCE_METERS
            && apart(w[0], w[2]) < gpx::TELEPORT_NEIGHBOR_SPAN_METERS;
        if !isolated {
            kept.push(w[1]);
        }
    }
    kept.push(points[points.len() - 1]);
    kept
}

/// The coordinates a re-import of `gpx::write` of `route` must return, worked out from
/// the exported route alone.
///
/// The exporter always writes a recorded `<trk>`, with a `<trkseg>` break at every pause,
/// even when the route came from a planned `<rte>`. The importer runs the placeholder
/// rule on a recorded track and on no planned route, so a route that survived its first
/// import untouched can lose an isolated jump on its second. That is documented
/// behaviour, not corruption. What the re-import may drop is exactly:
///
/// * a fix the seven-decimal rounding turned into `(0, 0)` or one no map can project;
/// * an isolated jump inside one segment ([`without_isolated_jumps`]); windows never
///   span a segment break.
///
/// Everything else must come back, once, in order.
#[must_use]
pub fn expected_reimport(route: &[RoutePoint]) -> Vec<(f64, f64)> {
    let mut segments: Vec<Vec<(f64, f64)>> = Vec::new();
    for (index, p) in route.iter().enumerate() {
        let at = as_written(p.lat, p.lon);
        match segments.last_mut() {
            Some(segment) if index > 0 && !p.paused => segment.push(at),
            _ => segments.push(vec![at]),
        }
    }
    segments
        .into_iter()
        .flat_map(|segment| {
            let located =
                segment.into_iter().filter(|&(lat, lon)| mercator::is_representable(lat, lon) && (lat != 0.0 || lon != 0.0)).collect();
            without_isolated_jumps(located)
        })
        .collect()
}

/// Compares a re-imported route with [`expected_reimport`]; `Err` names the corruption.
///
/// # Errors
/// Point loss, point duplication, or a point that moved or changed place.
pub fn check_reimport(expected: &[(f64, f64)], again: &[RoutePoint]) -> Result<(), String> {
    if again.len() < expected.len() {
        return Err(format!("unexpected point loss: {} points expected after re-import, {} returned", expected.len(), again.len()));
    }
    if again.len() > expected.len() {
        return Err(format!("unexpected point duplication: {} points expected after re-import, {} returned", expected.len(), again.len()));
    }
    for (index, (want, got)) in expected.iter().zip(again).enumerate() {
        // Both sides read the same seven-decimal text, so only a real change exceeds this.
        let same = (want.0 - got.lat).abs() <= 1e-9 && (want.1 - got.lon).abs() <= 1e-9;
        if !same {
            return Err(format!("point {index} moved or was reordered: expected {want:?}, got ({}, {})", got.lat, got.lon));
        }
    }
    Ok(())
}

/// Fuzzes the one door untrusted bytes come through.
///
/// Contract (the Swift `GPXFuzzTests` contract, plus two the Rust API makes cheap): the
/// import returns a typed error or tracks the rest of the app can hold; every track it
/// returns can be exported again, and the re-import returns exactly the points
/// [`expected_reimport`] works out, no more, no fewer, none moved. The count is *not*
/// required to equal the first import's: see [`expected_reimport`].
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
        // ...and the result must be readable, holding exactly the points worked out
        // from the exported route (not from this second import).
        let expected = expected_reimport(&track.route);
        match gpx::parse(xml.as_bytes(), &options) {
            Ok(again) => {
                assert_eq!(again.tracks.len(), 1, "an exported track is one track");
                if let Err(why) = check_reimport(&expected, &again.tracks[0].route) {
                    panic!("{why}");
                }
            }
            // Only when rounding left nothing to keep.
            Err(GpxError::NoUsablePoints) => assert!(expected.is_empty(), "re-import found no points, {} expected", expected.len()),
            Err(other) => panic!("exported GPX is unreadable: {other:?}"),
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
