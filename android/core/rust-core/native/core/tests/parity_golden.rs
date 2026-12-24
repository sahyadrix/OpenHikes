//! Compares the Rust core with recorded outputs of another implementation.
//!
//! Two kinds of golden file live in `parity/golden/`:
//!
//! * `swift.json`, written by `parity/swift/ParityDumpTests.swift` on a Mac: the real
//!   Swift implementation. **Absent in this checkout** (there was no Swift toolchain
//!   where the core was written); the test says so and checks only the other file.
//! * `python-reference.json`, written by `parity/reference.py`: an independent
//!   re-derivation of the simple numbers (count, length, height range, clock). Weaker,
//!   but it does not share a bug with the Rust code.
//!
//! The largest deviations seen are printed; run with `-- --nocapture` to read them.
#![allow(missing_docs)]

mod common;

use common::parse_fixture;
use openhikes_core::geo::{LatLon, distance_meters};
use openhikes_core::graph::{GraphEdge, GraphIndex, GraphNode, Network, TrailGraph};
use openhikes_core::matching::{MatchResult, RecordingPoint, match_trace};
use openhikes_core::profile::{RouteProfile, SearchScope};
use openhikes_core::simplify::{decimated_indices, rdp_indices};
use openhikes_core::stats::route_statistics;
use serde_json::Value;
use std::collections::BTreeMap;
use std::path::PathBuf;

/// The pairs `ParityDumpTests.swift` feeds `RouteGeometry.distanceMeters`.
const DISTANCE_CASES: [((f64, f64), (f64, f64)); 5] = [
    ((0.0, 0.0), (0.0, 1.0)),
    ((47.6, 12.8), (47.7, 12.95)),
    ((0.0, 179.9), (0.0, -179.9)),
    ((89.9, 0.0), (89.9, 180.0)),
    ((47.6, 12.8), (47.6, 12.8)),
];

/// The scenario `ParityDumpTests.matchingScenario()` runs: one straight way of two segments
/// (nodes 1, 2, 3) walked east by eight fixes 5 s apart, a few metres north of it.
fn matching_scenario() -> MatchResult {
    let nodes = vec![
        GraphNode { id: 1, lat: 47.63, lon: 12.860 },
        GraphNode { id: 2, lat: 47.63, lon: 12.862 },
        GraphNode { id: 3, lat: 47.63, lon: 12.864 },
    ];
    let edge = |segment_index: i64, from: usize, to: usize| GraphEdge {
        way_id: 10,
        segment_index,
        from_node: nodes[from].id,
        to_node: nodes[to].id,
        length_meters: distance_meters(LatLon::new(nodes[from].lat, nodes[from].lon), LatLon::new(nodes[to].lat, nodes[to].lon)),
        name: Some("Straight Trail".into()),
        ..GraphEdge::default()
    };
    let edges = vec![edge(0, 0, 1), edge(1, 1, 2)];
    let graph = TrailGraph::new(nodes, edges).expect("finite graph");
    let index = GraphIndex::new(&graph, Network::Trails);
    let points: Vec<RecordingPoint> = (0..8)
        .map(|i| RecordingPoint {
            lat: 47.63003,
            lon: 12.8601 + 0.00009 * f64::from(i),
            timestamp: 1.7e9 + 5.0 * f64::from(i),
            horizontal_accuracy: 5.0,
            elevation: None,
            course: None,
            speed: None,
            flags: 0,
        })
        .collect();
    match_trace(&index, &points, &BTreeMap::new()).expect("finite fixes")
}

#[test]
fn matching_scenario_is_self_consistent() {
    let result = matching_scenario();
    assert_eq!(result.matched_trail_name.as_deref(), Some("Straight Trail"));
    assert_eq!(result.legs.len(), 7, "one leg per consecutive pair of fixes");
    assert!(!result.points.is_empty());
    for p in &result.points {
        assert!((p.lat - 47.63).abs() < 1e-4, "matched point strayed off the way: {}", p.lat);
    }
}

fn golden(name: &str) -> Option<Value> {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../parity/golden").join(name);
    let text = std::fs::read_to_string(path).ok()?;
    Some(serde_json::from_str(text.trim_start_matches('\u{FEFF}')).expect("golden file is JSON"))
}

fn relative(a: f64, b: f64) -> f64 {
    if a == b { 0.0 } else { (a - b).abs() / a.abs().max(b.abs()).max(f64::MIN_POSITIVE) }
}

#[derive(Default)]
struct Worst {
    value: f64,
    at: String,
}

impl Worst {
    fn note(&mut self, deviation: f64, at: impl Into<String>) {
        if deviation > self.value {
            self.value = deviation;
            self.at = at.into();
        }
    }
}

fn number(entry: &Value, key: &str) -> Option<f64> {
    entry.get(key).and_then(Value::as_f64)
}

#[test]
fn python_reference_agrees_with_the_core() {
    let golden = golden("python-reference.json").expect("parity/golden/python-reference.json is committed");
    let mut worst = Worst::default();
    let mut compared = 0;
    for (fixture, value) in golden["fixtures"].as_object().unwrap() {
        let contents = parse_fixture(fixture).unwrap_or_else(|e| panic!("{fixture}: {e:?}"));
        let expected_tracks = value["tracks"].as_array().unwrap();
        assert_eq!(contents.tracks.len(), expected_tracks.len(), "{fixture}: track count");
        for (track, expected) in contents.tracks.iter().zip(expected_tracks) {
            assert_eq!(track.route.len() as u64, expected["points"].as_u64().unwrap(), "{fixture}: points");
            if let Some(d) = number(expected, "distance_meters") {
                let deviation = relative(track.distance_meters, d);
                worst.note(deviation, format!("{fixture} length"));
                assert!(deviation < 1e-9, "{fixture}: length {} vs {d}", track.distance_meters);
            }
            let stats = route_statistics(&track.route);
            if let (Some(low), Some(high)) = (number(expected, "low"), number(expected, "high")) {
                assert_eq!(stats.elevation.low_meters, Some(low), "{fixture}: low");
                assert_eq!(stats.elevation.high_meters, Some(high), "{fixture}: high");
            }
            if let Some(start) = number(expected, "start") {
                assert_eq!(track.start_time, Some(start), "{fixture}: start");
            }
            if let Some(duration) = number(expected, "duration") {
                assert_eq!(stats.duration, Some(duration), "{fixture}: duration");
            }
            compared += 1;
        }
    }
    assert!(compared >= 15, "compared {compared} tracks");
    println!("python reference: {compared} tracks, largest relative length deviation {:.3e} ({})", worst.value, worst.at);
}

#[test]
fn swift_golden_agrees_with_the_core() {
    let Some(golden) = golden("swift.json") else {
        eprintln!(
            "SKIPPED: parity/golden/swift.json is absent. Generate it on a Mac with \
             parity/swift/ParityDumpTests.swift (see docs/NUMERICAL_DIFFERENCES.md); \
             until then Swift parity rests on the oracle values ported from the Swift tests."
        );
        return;
    };
    assert_eq!(golden["producer"], "swift");
    let mut worst_length = Worst::default();
    let mut worst_leg = Worst::default();
    for (fixture, value) in golden["fixtures"].as_object().unwrap() {
        if value.get("refused").is_some() {
            assert!(parse_fixture(fixture).is_err(), "{fixture}: Swift refused it, Rust did not");
            continue;
        }
        let contents = parse_fixture(fixture).unwrap_or_else(|e| panic!("{fixture}: Rust refused what Swift read: {e:?}"));
        let expected_tracks = value["tracks"].as_array().unwrap();
        assert_eq!(contents.tracks.len(), expected_tracks.len(), "{fixture}: track count");
        for (track, expected) in contents.tracks.iter().zip(expected_tracks) {
            assert_eq!(track.route.len() as u64, expected["points"].as_u64().unwrap(), "{fixture}: points");
            let d = number(expected, "distance_meters").unwrap();
            worst_length.note(relative(track.distance_meters, d), format!("{fixture} length"));
            assert!(relative(track.distance_meters, d) < 1e-9, "{fixture}: length {} vs {d}", track.distance_meters);
            let stats = route_statistics(&track.route);
            for (key, got) in [
                ("duration", stats.duration),
                ("moving_duration", stats.moving_duration),
                ("low", stats.elevation.low_meters),
                ("high", stats.elevation.high_meters),
                ("gain", stats.elevation.gain_meters),
                ("loss", stats.elevation.loss_meters),
                ("average_mps", stats.average_meters_per_second),
                ("moving_average_mps", stats.moving_average_meters_per_second),
                ("max_mps", stats.max_meters_per_second),
            ] {
                match (number(expected, key), got) {
                    (Some(e), Some(g)) => assert!(relative(e, g) < 1e-9 || (e - g).abs() < 1e-9, "{fixture}: {key} Swift {e} Rust {g}"),
                    (None, None) => {}
                    (e, g) => panic!("{fixture}: {key} presence differs, Swift {e:?} Rust {g:?}"),
                }
            }
            let line: Vec<LatLon> = track.route.iter().map(|p| LatLon::new(p.lat, p.lon)).collect();
            if let Some(legs) = expected.get("leg_distances_first_20").and_then(Value::as_array) {
                for (i, (leg, e)) in line.windows(2).zip(legs).enumerate() {
                    let g = openhikes_core::geo::distance_meters(leg[0], leg[1]);
                    worst_leg.note(relative(g, e.as_f64().unwrap()), format!("{fixture} leg {i}"));
                }
            }
            if let Some(kept) = expected.get("rdp_kept").and_then(Value::as_object) {
                for (tolerance, count) in kept {
                    let got = rdp_indices(&line, tolerance.parse().unwrap()).unwrap().len();
                    assert_eq!(got as u64, count.as_u64().unwrap(), "{fixture}: RDP at {tolerance} m");
                }
            }
            if let Some(indices) = expected.get("decimated_180").and_then(Value::as_array) {
                let want: Vec<u64> = indices.iter().map(|v| v.as_u64().unwrap()).collect();
                let got: Vec<u64> = decimated_indices(line.len(), 180).into_iter().map(|i| i as u64).collect();
                assert_eq!(got, want, "{fixture}: decimation");
            }
            if let Some(profile) = expected.get("profile") {
                let rust = RouteProfile::new(&track.route);
                let total = number(profile, "total_distance_meters").unwrap();
                assert!(relative(rust.total_distance_meters(), total) < 1e-9, "{fixture}: profile length");
                assert_eq!(rust.samples().len() as u64, profile["sample_count"].as_u64().unwrap(), "{fixture}: profile samples");
                if let Some(middle) = profile.get("middle").and_then(Value::as_array) {
                    let got = rust.coordinate_at_distance(rust.total_distance_meters() / 2.0).expect("profile has a middle");
                    assert!((got.lat - middle[0].as_f64().unwrap()).abs() < 1e-9, "{fixture}: middle lat");
                    assert!((got.lon - middle[1].as_f64().unwrap()).abs() < 1e-9, "{fixture}: middle lon");
                }
                if let (Some(nearest), Some(last)) = (profile.get("nearest_to_last").and_then(Value::as_array), line.last()) {
                    let got = rust.nearest_point(*last, None, None, false, SearchScope::WholeRoute).expect("a nearest point");
                    let (along, off) = (nearest[0].as_f64().unwrap(), nearest[1].as_f64().unwrap());
                    assert!(
                        (got.distance_along_route - along).abs() < 1e-6,
                        "{fixture}: nearest along {} vs {along}",
                        got.distance_along_route
                    );
                    assert!((got.off_route_meters - off).abs() < 1e-6, "{fixture}: nearest off {} vs {off}", got.off_route_meters);
                }
            }
        }
    }
    if let Some(scenarios) = golden.get("scenarios") {
        let cases = scenarios["distance_cases"].as_array().expect("distance_cases");
        assert_eq!(cases.len(), DISTANCE_CASES.len());
        for (((a_lat, a_lon), (b_lat, b_lon)), want) in DISTANCE_CASES.iter().zip(cases) {
            let got = distance_meters(LatLon::new(*a_lat, *a_lon), LatLon::new(*b_lat, *b_lon));
            let want = want.as_f64().unwrap();
            assert!(
                relative(got, want) < 1e-12 || (got - want).abs() < 1e-9,
                "distance ({a_lat},{a_lon})-({b_lat},{b_lon}): Swift {want} Rust {got}"
            );
        }
        let matching = &scenarios["matching"];
        let rust = matching_scenario();
        assert_eq!(matching["matched_trail_name"].as_str(), rust.matched_trail_name.as_deref(), "matched trail name");
        assert_eq!(matching["leg_count"].as_u64().unwrap(), rust.legs.len() as u64, "leg count");
        let points = matching["points"].as_array().unwrap();
        assert_eq!(points.len(), rust.points.len(), "matched point count");
        for (i, (p, want)) in rust.points.iter().zip(points).enumerate() {
            assert!((p.lat - want[0].as_f64().unwrap()).abs() < 1e-9, "point {i} lat");
            assert!((p.lon - want[1].as_f64().unwrap()).abs() < 1e-9, "point {i} lon");
            assert!((p.timestamp - want[2].as_f64().unwrap()).abs() < 1e-3, "point {i} time");
        }
    }
    println!(
        "swift golden: largest relative length deviation {:.3e} ({}), largest leg deviation {:.3e} ({})",
        worst_length.value, worst_length.at, worst_leg.value, worst_leg.at
    );
    assert!(worst_leg.value < 1e-12, "a single haversine leg should agree to a few ulp");
}
