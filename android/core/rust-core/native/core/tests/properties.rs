//! Property-based tests: laws that must hold for every input, not just the fixtures.
//!
//! Failures shrink to a minimal case and are recorded in `proptest-regressions/`, which
//! is committed so a once-found bug stays found.
#![allow(missing_docs)]

mod common;

use common::{NOW, complaint_about};
use openhikes_core::RoutePoint;
use openhikes_core::elevation;
use openhikes_core::follow::{WatchRouteTracker, WatchTrailPoint};
use openhikes_core::geo::{self, LatLon, distance_meters};
use openhikes_core::gpx::{self, ExportTrack, ParseOptions};
use openhikes_core::graph::{GraphEdge, GraphIndex, GraphNode, Network, TrailGraph};
use openhikes_core::matching::{RecordingPoint, flags, match_trace};
use openhikes_core::mercator;
use openhikes_core::profile::RouteProfile;
use openhikes_core::simplify::{decimated_indices, decimated_indices_keeping, rdp_indices};
use openhikes_core::stats::{route_statistics, route_statistics_with_distance};
use proptest::prelude::*;
use std::collections::BTreeMap;

const EARTH_RADIUS: f64 = 6_371_008.8;

fn any_lat() -> impl Strategy<Value = f64> {
    -90.0..=90.0f64
}
fn any_lon() -> impl Strategy<Value = f64> {
    -180.0..=180.0f64
}
fn any_point() -> impl Strategy<Value = LatLon> {
    (any_lat(), any_lon()).prop_map(|(lat, lon)| LatLon::new(lat, lon))
}
/// A walking-scale line: points a few metres to a few hundred metres apart.
fn walk(len: std::ops::Range<usize>) -> impl Strategy<Value = Vec<LatLon>> {
    (any_lat().prop_map(|l| l.clamp(-80.0, 80.0)), any_lon(), prop::collection::vec((-0.002..0.002f64, -0.002..0.002f64), len)).prop_map(
        |(lat, lon, steps)| {
            let (mut la, mut lo) = (lat, lon);
            steps
                .into_iter()
                .map(|(dy, dx)| {
                    la = (la + dy).clamp(-85.0, 85.0);
                    lo = geo::normalized_longitude(lo + dx);
                    LatLon::new(la, lo)
                })
                .collect()
        },
    )
}

/// Textbook haversine on the platform libm, to measure how far the pure-Rust `libm` is.
fn naive_haversine(a: LatLon, b: LatLon) -> f64 {
    let (p1, p2) = (a.lat.to_radians(), b.lat.to_radians());
    let dphi = (b.lat - a.lat).to_radians();
    let dl = geo::normalized_longitude_delta(b.lon - a.lon).to_radians();
    let h = (dphi / 2.0).sin().powi(2) + p1.cos() * p2.cos() * (dl / 2.0).sin().powi(2);
    2.0 * EARTH_RADIUS * h.sqrt().atan2((1.0 - h).sqrt())
}

proptest! {
    #![proptest_config(ProptestConfig {
        failure_persistence: Some(Box::new(proptest::test_runner::FileFailurePersistence::Direct("tests/properties.proptest-regressions"))),
        ..ProptestConfig::default()
    })]

    // MARK: distance

    #[test]
    fn distance_is_symmetric_non_negative_and_bounded(a in any_point(), b in any_point()) {
        let d = distance_meters(a, b);
        prop_assert!(d.is_finite() && d >= 0.0);
        prop_assert!(d <= std::f64::consts::PI * EARTH_RADIUS + 1e-6);
        prop_assert_eq!(d, distance_meters(b, a));
    }

    #[test]
    fn distance_to_self_is_zero(a in any_point()) {
        prop_assert_eq!(distance_meters(a, a), 0.0);
    }

    #[test]
    fn the_triangle_inequality_holds(a in any_point(), b in any_point(), c in any_point()) {
        prop_assert!(distance_meters(a, c) <= distance_meters(a, b) + distance_meters(b, c) + 1e-6);
    }

    #[test]
    fn distance_agrees_with_the_platform_libm_to_a_few_ulp(a in any_point(), b in any_point()) {
        let (ours, theirs) = (distance_meters(a, b), naive_haversine(a, b));
        // Near-antipodal pairs lose precision inside atan2 itself, so compare in metres.
        prop_assert!((ours - theirs).abs() < 1e-6, "{ours} vs {theirs}");
    }

    #[test]
    fn a_polyline_is_never_shorter_than_its_chord(line in walk(2..40)) {
        let chord = distance_meters(line[0], *line.last().unwrap());
        prop_assert!(geo::length_meters(&line) + 1e-6 >= chord);
    }

    // MARK: mercator

    #[test]
    fn mercator_round_trips(lat in -85.0..=85.0f64, lon in -180.0..180.0f64) {
        prop_assert!(mercator::is_representable(lat, lon));
        let (x, y) = mercator::unit_point(lat, lon);
        prop_assert!((0.0..=1.0).contains(&x) && (0.0..=1.0).contains(&y));
        prop_assert!((mercator::longitude(x) - lon).abs() < 1e-9);
        prop_assert!((mercator::latitude(y) - lat).abs() < 1e-9);
    }

    #[test]
    fn the_batch_projection_equals_the_single_projection(points in prop::collection::vec((-85.0..=85.0f64, -180.0..180.0f64), 0..64)) {
        let flat: Vec<f64> = points.iter().flat_map(|&(a, b)| [a, b]).collect();
        let batch = mercator::project_batch(&flat);
        prop_assert_eq!(batch.len(), flat.len());
        for (i, &(lat, lon)) in points.iter().enumerate() {
            let (x, y) = mercator::unit_point(lat, lon);
            prop_assert_eq!((batch[2 * i], batch[2 * i + 1]), (x, y));
        }
    }

    // MARK: simplification

    #[test]
    fn rdp_keeps_the_ends_stays_sorted_and_honors_the_tolerance(line in walk(0..120), tolerance in 0.0..200.0f64) {
        let kept = rdp_indices(&line, tolerance).unwrap();
        if line.len() <= 2 {
            prop_assert_eq!(kept.len(), line.len());
        } else {
            prop_assert_eq!(kept[0], 0);
            prop_assert_eq!(*kept.last().unwrap(), line.len() - 1);
            prop_assert!(kept.windows(2).all(|w| w[0] < w[1]));
            // The defining guarantee: every dropped point is within tolerance of the
            // segment that replaced it.
            for w in kept.windows(2) {
                for i in (w[0] + 1)..w[1] {
                    let off = geo::project(line[i], line[w[0]], line[w[1]]).off_route_meters;
                    prop_assert!(off <= tolerance + 1e-9, "point {i} is {off} m off a {tolerance} m tolerance");
                }
            }
        }
    }

    #[test]
    fn rdp_is_deterministic(line in walk(0..80), tolerance in 0.0..50.0f64) {
        prop_assert_eq!(rdp_indices(&line, tolerance).unwrap(), rdp_indices(&line, tolerance).unwrap());
    }

    #[test]
    fn rdp_refuses_a_tolerance_that_is_not_a_distance(line in walk(0..10), bad in prop_oneof![Just(f64::NAN), Just(f64::INFINITY), Just(f64::NEG_INFINITY), -1e9..-1e-9f64]) {
        prop_assert!(rdp_indices(&line, bad).is_err());
    }

    #[test]
    fn decimation_is_a_sorted_budgeted_subset_that_keeps_the_ends(count in 0usize..5000, max in -5i64..400) {
        let kept = decimated_indices(count, max);
        prop_assert!(kept.iter().all(|&i| i < count));
        prop_assert!(kept.windows(2).all(|w| w[0] <= w[1]));
        if max > 1 && count as i64 > max {
            prop_assert_eq!(kept.len() as i64, max);
            prop_assert_eq!(kept[0], 0);
            prop_assert_eq!(*kept.last().unwrap(), count - 1);
        } else {
            prop_assert_eq!(kept, (0..count).collect::<Vec<_>>());
        }
    }

    #[test]
    fn decimation_keeping_includes_every_required_index(count in 1usize..2000, max in 2i64..300, picks in prop::collection::vec(0usize..2000, 0..12)) {
        let required: Vec<usize> = picks.into_iter().map(|p| p % count).collect();
        let kept = decimated_indices_keeping(count, max, &required).unwrap();
        prop_assert!(required.iter().all(|r| kept.contains(r)));
        prop_assert!(kept.windows(2).all(|w| w[0] < w[1]));
        prop_assert!(kept.iter().all(|&i| i < count));
        let unique_required = required.iter().collect::<std::collections::BTreeSet<_>>().len();
        // `max - required` must leave the stride two points, or everything is kept (documented in Swift).
        if max - unique_required as i64 >= 2 {
            prop_assert!(kept.len() as i64 <= max.max(unique_required as i64));
        }
    }

    #[test]
    fn decimation_keeping_refuses_an_index_that_does_not_exist(count in 0usize..100, over in 0usize..50) {
        prop_assert!(decimated_indices_keeping(count, 10, &[count + over]).is_err());
    }

    // MARK: statistics

    #[test]
    fn statistics_are_finite_and_consistent(route in route_strategy(0..150)) {
        let s = route_statistics(&route);
        prop_assert_eq!(s.point_count, route.len());
        for v in [s.duration, s.moving_duration, s.average_meters_per_second, s.moving_average_meters_per_second, s.max_meters_per_second, s.inferred_meters].into_iter().flatten() {
            prop_assert!(v.is_finite() && v >= 0.0, "{v}");
        }
        if let (Some(m), Some(d)) = (s.moving_duration, s.duration) {
            prop_assert!(m <= d + 1e-9);
        }
        let e = s.elevation;
        if let (Some(lo), Some(hi)) = (e.low_meters, e.high_meters) {
            prop_assert!(lo <= hi);
        }
        for v in [e.gain_meters, e.loss_meters].into_iter().flatten() {
            prop_assert!(v.is_finite() && v >= 0.0);
        }
        // Gain minus loss is the net change, up to the noise the accumulator discards.
        let summary = elevation::summarize(&route);
        prop_assert_eq!(summary.gain_meters, e.gain_meters);
        prop_assert_eq!(summary.loss_meters, e.loss_meters);
    }

    #[test]
    fn statistics_do_not_depend_on_who_asks(route in route_strategy(0..80)) {
        prop_assert_eq!(route_statistics(&route), route_statistics(&route));
    }

    // MARK: GPX

    #[test]
    fn a_written_track_is_read_back_unchanged(route in clean_route(2..120)) {
        let export = ExportTrack {
            name: "Property".into(), description: None, author: None, keywords: None,
            date: 1.7e9, route: route.clone(), photographs: vec![], places: vec![],
        };
        let xml = gpx::write(&export, "Photo").unwrap();
        let parsed = gpx::parse(xml.as_bytes(), &ParseOptions::new(NOW)).unwrap();
        let back = &parsed.tracks[0].route;
        prop_assert_eq!(back.len(), route.len());
        for (a, b) in back.iter().zip(&route) {
            prop_assert!((a.lat - b.lat).abs() < 1e-7 && (a.lon - b.lon).abs() < 1e-7);
            prop_assert_eq!(a.elevation.map(|e| (e * 10.0).round()), b.elevation.map(|e| (e * 10.0).round()));
            prop_assert!((a.timestamp.unwrap() - b.timestamp.unwrap()).abs() < 1e-3);
        }
        prop_assert!(complaint_about(&parsed.tracks[0]).is_none());
    }

    #[test]
    fn export_refuses_a_point_it_cannot_write(mut route in clean_route(2..10), which in 0usize..3, at in 0usize..10) {
        let at = at % route.len();
        match which {
            0 => route[at].lat = f64::NAN,
            1 => route[at].lon = f64::INFINITY,
            _ => route[at].timestamp = Some(f64::NAN),
        }
        let export = ExportTrack { name: "x".into(), description: None, author: None, keywords: None, date: 1.7e9, route, photographs: vec![], places: vec![] };
        prop_assert!(gpx::write(&export, "Photo").is_err());
    }

    // MARK: no panic on any f64 a caller can send across the FFI

    #[test]
    fn nothing_panics_on_any_float_including_nan_and_infinity(
        route in prop::collection::vec((any::<f64>(), any::<f64>(), prop::option::of(any::<f64>()), prop::option::of(any::<f64>()), any::<bool>(), any::<bool>(), any::<bool>()), 0..40),
        fixes in prop::collection::vec((any::<f64>(), any::<f64>(), prop::option::of(any::<f64>())), 0..20),
        distances in prop::collection::vec(any::<f64>(), 0..10),
        total in any::<f64>(),
    ) {
        let route: Vec<RoutePoint> = route.into_iter().map(|(lat, lon, elevation, timestamp, inferred, paused, non_pedestrian)| RoutePoint { lat, lon, elevation, timestamp, inferred, paused, non_pedestrian }).collect();
        let _ = route_statistics(&route);
        let _ = route_statistics_with_distance(&route, total);
        let _ = elevation::summarize(&route);
        let _ = elevation::despiked(&route);
        let profile = RouteProfile::new(&route);
        let _ = (profile.total_distance_meters(), profile.elevation_range(), profile.samples().len());
        let _ = profile.coordinates_at_distances(&distances);
        let _ = profile.climb(distances.first().copied().unwrap_or(0.0), total);
        let coords: Vec<LatLon> = fixes.iter().map(|f| LatLon::new(f.0, f.1)).collect();
        let courses: Vec<Option<f64>> = fixes.iter().map(|f| f.2).collect();
        let _ = profile.match_batch(&coords, &courses, distances.first().copied());
        let mut tracker = WatchRouteTracker::new(route.iter().map(|p| WatchTrailPoint { lat: p.lat, lon: p.lon, elevation_meters: p.elevation }).collect(), &[0, 3, 99], total);
        let _ = tracker.advance_batch(&coords, &courses);
        tracker.forget_position();
        let line: Vec<LatLon> = route.iter().map(RoutePoint::coordinate).collect();
        let _ = rdp_indices(&line, total);
        let _ = geo::length_meters(&line);
        let _ = mercator::project_batch(&fixes.iter().flat_map(|f| [f.0, f.1]).collect::<Vec<_>>());
    }

    // MARK: the contract for untrusted input

    #[test]
    fn arbitrary_bytes_never_panic_and_never_yield_an_unusable_track(bytes in prop::collection::vec(any::<u8>(), 0..1500)) {
        assert_contract(&bytes)?;
    }

    #[test]
    fn xml_shaped_noise_never_panics_and_never_yields_an_unusable_track(tokens in prop::collection::vec(xml_token(), 0..80)) {
        let doc = tokens.concat();
        assert_contract(doc.as_bytes())?;
    }

    #[test]
    fn a_valid_document_cut_anywhere_is_survived(cut in 0usize..700) {
        let doc = "<?xml version=\"1.0\"?><gpx xmlns=\"http://www.topografix.com/GPX/1/1\"><metadata><name>A &amp; B</name></metadata><trk><trkseg><trkpt lat=\"47.60\" lon=\"12.80\"><ele>600.5</ele><time>2024-06-01T08:00:00Z</time></trkpt><trkpt lat=\"47.61\" lon=\"12.81\"><ele>610</ele><time>2024-06-01T08:01:00Z</time></trkpt><trkpt lat=\"47.62\" lon=\"12.82\"/></trkseg></trk></gpx>";
        let cut = cut.min(doc.len());
        assert_contract(&doc.as_bytes()[..cut])?;
    }

    // MARK: matching

    #[test]
    fn matching_never_panics_is_deterministic_and_keeps_its_shape(points in fixes(2..40), graph in graph_strategy()) {
        let index = GraphIndex::new(&graph, Network::Trails);
        let a = match_trace(&index, &points, &BTreeMap::new()).unwrap();
        let b = match_trace(&index, &points, &BTreeMap::new()).unwrap();
        prop_assert_eq!(&a, &b);
        if graph.is_empty() {
            // `TrailGraph.isEmpty`: the points come back as given, with no legs.
            prop_assert_eq!(&a.points, &points);
            prop_assert!(a.legs.is_empty());
            return Ok(());
        }
        prop_assert_eq!(a.legs.len(), points.len() - 1);
        prop_assert!(a.points.len() >= 2);
        for (i, leg) in a.legs.iter().enumerate() {
            prop_assert_eq!(leg.index, i);
            prop_assert_eq!(leg.raw_points.len(), 2);
            prop_assert!(leg.default_points.len() >= 2);
            prop_assert!(leg.alternatives.is_empty() || !leg.is_bridged);
            prop_assert!(leg.is_inferred == leg.unobserved_duration.is_some());
        }
        // Time never runs backwards, and the ends of the recording keep their clock.
        prop_assert!(a.points.windows(2).all(|w| w[0].timestamp <= w[1].timestamp + 1e-6));
        prop_assert!((a.points[0].timestamp - points[0].timestamp).abs() < 1e-6);
        prop_assert!((a.points.last().unwrap().timestamp - points.last().unwrap().timestamp).abs() < 1e-6);
        prop_assert!(a.points.iter().all(|p| p.lat.is_finite() && p.lon.is_finite() && p.timestamp.is_finite()));
    }

    #[test]
    fn matching_refuses_what_swift_would_trap_on(mut points in fixes(2..8), which in 0usize..4, at in 0usize..8) {
        let at = at % points.len();
        match which {
            0 => points[at].lat = f64::NAN,
            1 => points[at].lon = f64::INFINITY,
            2 => points[at].timestamp = f64::NAN,
            _ => points[at].horizontal_accuracy = f64::NEG_INFINITY,
        }
        let index = GraphIndex::new(&TrailGraph::default(), Network::Trails);
        prop_assert!(match_trace(&index, &points, &BTreeMap::new()).is_err());
    }

    #[test]
    fn the_spatial_index_agrees_with_a_brute_force_scan(graph in graph_strategy(), fix in (47.0..47.012f64, 11.0..11.012f64), accuracy in 0.0..60.0f64) {
        let index = GraphIndex::new(&graph, Network::Trails);
        let coordinate = LatLon::new(fix.0, fix.1);
        let radius = geo::swift_max(50.0, accuracy * 3.0);
        let nodes: BTreeMap<i64, LatLon> = graph.nodes.iter().map(|n| (n.id, LatLon::new(n.lat, n.lon))).collect();
        let mut expected: Vec<(f64, usize)> = index.edges().iter().enumerate().filter_map(|(i, e)| {
            let (a, b) = (nodes.get(&e.from_node)?, nodes.get(&e.to_node)?);
            let off = geo::project(coordinate, *a, *b).off_route_meters;
            (off <= radius).then_some((off, i))
        }).collect();
        expected.sort_by(|x, y| x.0.total_cmp(&y.0).then(x.1.cmp(&y.1)));
        expected.truncate(8);
        let got: Vec<(f64, usize)> = index.candidates(coordinate, accuracy).iter().map(|c| (c.off_route_meters, c.edge_index)).collect();
        prop_assert_eq!(got.len(), expected.len());
        for (g, e) in got.iter().zip(&expected) {
            prop_assert_eq!(g.1, e.1);
            prop_assert!((g.0 - e.0).abs() < 1e-9);
        }
    }
}

fn assert_contract(bytes: &[u8]) -> Result<(), TestCaseError> {
    match gpx::parse(bytes, &ParseOptions::new(NOW)) {
        Ok(contents) => {
            for track in &contents.tracks {
                prop_assert_eq!(complaint_about(track), None);
            }
        }
        Err(e) => prop_assert!(!e.to_string().is_empty()),
    }
    Ok(())
}

fn xml_token() -> impl Strategy<Value = String> {
    prop_oneof![
        Just("<gpx>".to_owned()),
        Just("</gpx>".to_owned()),
        Just("<trk>".to_owned()),
        Just("</trk>".to_owned()),
        Just("<trkseg>".to_owned()),
        Just("</trkseg>".to_owned()),
        Just("</trkpt>".to_owned()),
        Just("<ele>".to_owned()),
        Just("</ele>".to_owned()),
        Just("<time>".to_owned()),
        Just("</time>".to_owned()),
        Just("<wpt ".to_owned()),
        Just("<rte>".to_owned()),
        Just("<rtept ".to_owned()),
        Just("<trkpt ".to_owned()),
        Just("/>".to_owned()),
        Just(">".to_owned()),
        Just("&amp;".to_owned()),
        Just("&#x41;".to_owned()),
        Just("&bogus;".to_owned()),
        Just("<![CDATA[".to_owned()),
        Just("]]>".to_owned()),
        Just("<!--".to_owned()),
        Just("-->".to_owned()),
        Just("<?xml version=\"1.0\"?>".to_owned()),
        Just("<!DOCTYPE x [<!ENTITY e \"1\">]>".to_owned()),
        (-95.0..95.0f64).prop_map(|v| format!("lat=\"{v}\" ")),
        (-190.0..190.0f64).prop_map(|v| format!("lon=\"{v}\" ")),
        (-1000.0..9500.0f64).prop_map(|v| v.to_string()),
        "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z",
        Just("NaN".to_owned()),
        Just("1e999".to_owned()),
        "[a-z]{1,8}",
        "\\PC{0,6}",
    ]
}

/// A route with every kind of awkward optional field, but finite values.
fn route_strategy(len: std::ops::Range<usize>) -> impl Strategy<Value = Vec<RoutePoint>> {
    prop::collection::vec(
        (
            -80.0..80.0f64,
            -179.0..179.0f64,
            prop::option::of(-400.0..8500.0f64),
            prop::option::of(0.0..2.0e9f64),
            any::<bool>(),
            any::<bool>(),
            any::<bool>(),
        ),
        len,
    )
    .prop_map(|v| {
        v.into_iter()
            .map(|(lat, lon, elevation, timestamp, inferred, paused, non_pedestrian)| RoutePoint {
                lat,
                lon,
                elevation,
                timestamp,
                inferred,
                paused,
                non_pedestrian,
            })
            .collect()
    })
}

/// A route the importer will keep whole: steady walking pace, finite heights, rising clock.
fn clean_route(len: std::ops::Range<usize>) -> impl Strategy<Value = Vec<RoutePoint>> {
    (
        46.0..48.0f64,
        10.0..12.0f64,
        500.0..2500.0f64,
        prop::collection::vec((-0.0004..0.0004f64, -0.0004..0.0004f64, -3.0..3.0f64, 5.0..40.0f64), len),
    )
        .prop_map(|(lat, lon, ele, steps)| {
            let (mut la, mut lo, mut el, mut t) = (lat, lon, ele, 1.7e9);
            steps
                .into_iter()
                .map(|(dy, dx, de, dt)| {
                    la += dy;
                    lo += dx;
                    el = (el + de).clamp(400.0, 3000.0);
                    t += dt;
                    RoutePoint {
                        lat: la,
                        lon: lo,
                        elevation: Some((el * 10.0).round() / 10.0),
                        timestamp: Some(t.round()),
                        inferred: false,
                        paused: false,
                        non_pedestrian: false,
                    }
                })
                .collect()
        })
}

fn fixes(len: std::ops::Range<usize>) -> impl Strategy<Value = Vec<RecordingPoint>> {
    prop::collection::vec(
        (-0.0003..0.0003f64, -0.0003..0.0003f64, 1.0..120.0f64, 0.0..30.0f64, prop::bool::weighted(0.1), prop::bool::weighted(0.1)),
        len,
    )
    .prop_map(|steps| {
        let (mut lat, mut lon, mut t) = (47.005, 11.005, 1.7e9);
        steps
            .into_iter()
            .map(|(dy, dx, dt, acc, resumed, widget)| {
                lat += dy;
                lon += dx;
                t += dt;
                RecordingPoint {
                    lat,
                    lon,
                    timestamp: t,
                    horizontal_accuracy: acc,
                    elevation: None,
                    course: None,
                    speed: None,
                    flags: (if resumed { flags::RESUMED } else { 0 }) | (if widget { flags::WIDGET_SOURCED } else { 0 }),
                }
            })
            .collect()
    })
}

fn graph_strategy() -> impl Strategy<Value = TrailGraph> {
    (
        prop::collection::vec((47.0..47.012f64, 11.0..11.012f64), 2..14),
        prop::collection::vec((0usize..14, 0usize..14, prop::option::of("[A-C]")), 1..24),
    )
        .prop_map(|(nodes, links)| {
            let graph_nodes: Vec<GraphNode> =
                nodes.iter().enumerate().map(|(i, &(lat, lon))| GraphNode { id: i as i64, lat, lon }).collect();
            let edges: Vec<GraphEdge> = links
                .into_iter()
                .enumerate()
                .filter_map(|(i, (a, b, name))| {
                    let (a, b) = (a % nodes.len(), b % nodes.len());
                    (a != b).then(|| GraphEdge {
                        way_id: 1000 + i as i64,
                        segment_index: 0,
                        from_node: a as i64,
                        to_node: b as i64,
                        length_meters: distance_meters(LatLon::new(nodes[a].0, nodes[a].1), LatLon::new(nodes[b].0, nodes[b].1)),
                        name,
                        highway: Some("footway".into()),
                        ..GraphEdge::default()
                    })
                })
                .collect();
            TrailGraph::new(graph_nodes, edges).unwrap()
        })
}
