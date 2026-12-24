//! The three exported objects (route profile, watch tracker, trail graph),
//! exercised the way Kotlin uses them: build once, query in batches, and
//! hit every error path a caller can reach.

use openhikes_ffi::{
    CoreError, Fix, GapDistance, RouteProfileHandle, TrackPoint, TrailEdge, TrailGraphIndex, TrailNode, TrailPoint, WatchTrackerHandle,
    leg_distances,
};

fn flat(points: &[(f64, f64)]) -> Vec<f64> {
    points.iter().flat_map(|&(lat, lon)| [lat, lon]).collect()
}

/// Five points 111 m apart walking north, climbing 10 m each.
fn climb() -> Vec<TrackPoint> {
    (0..5)
        .map(|i| TrackPoint {
            lat: 47.0 + 0.001 * f64::from(i),
            lon: 11.0,
            elevation: Some(1000.0 + 10.0 * f64::from(i)),
            timestamp: Some(1.7e9 + 60.0 * f64::from(i)),
            inferred: false,
            paused: false,
            non_pedestrian: false,
        })
        .collect()
}

// MARK: route profile

#[test]
fn route_profile_reports_distance_elevation_and_samples() {
    let profile = RouteProfileHandle::new(climb());
    let total = profile.total_distance_meters();
    assert!((total - 444.4).abs() < 1.0, "four legs of about 111 m, got {total}");
    let elevation = profile.elevation();
    assert_eq!((elevation.low_meters, elevation.high_meters), (Some(1000.0), Some(1040.0)));
    assert_eq!((elevation.gain_meters, elevation.loss_meters), (Some(40.0), Some(0.0)));
    let samples = profile.samples();
    assert!(!samples.is_empty() && samples.len() <= 500);
    assert!(samples.windows(2).all(|w| w[0].distance_meters <= w[1].distance_meters));
}

#[test]
fn route_profile_places_distances_and_measures_climbs() {
    let profile = RouteProfileHandle::new(climb());
    let total = profile.total_distance_meters();
    let at = profile.coordinates_at(vec![0.0, total / 2.0, total, f64::NAN]);
    assert_eq!(at.len(), 4);
    assert!((at[0].unwrap().lat - 47.0).abs() < 1e-9);
    assert!((at[1].unwrap().lat - 47.002).abs() < 1e-4);
    assert!((at[2].unwrap().lat - 47.004).abs() < 1e-9);
    assert!(at[3].is_none(), "NaN distance has no coordinate");

    let climb = profile.climb_between(0.0, total).expect("route has heights");
    assert!((climb.gain_meters - 40.0).abs() < 1e-6 && climb.loss_meters.abs() < 1e-6);
}

#[test]
fn route_profile_matches_a_stream_of_fixes() {
    let profile = RouteProfileHandle::new(climb());
    // On the route, then 20 m east of it.
    let fixes = flat(&[(47.001, 11.0), (47.002, 11.0), (47.002, 11.00026)]);
    let matches = profile.match_fixes(fixes, vec![], None).unwrap();
    assert_eq!(matches.len(), 3);
    let first = matches[0].expect("on the route");
    assert!(first.off_route_meters < 1.0 && (first.distance_along_route - 111.1).abs() < 1.0);
    let off = matches[2].expect("close enough to match");
    assert!(off.off_route_meters > 10.0 && off.off_route_meters < 30.0);
}

#[test]
fn route_profile_rejects_malformed_batches() {
    let profile = RouteProfileHandle::new(climb());
    assert!(matches!(profile.match_fixes(vec![47.0, 11.0, 47.1], vec![], None), Err(CoreError::LengthMismatch { .. })));
    assert!(matches!(
        profile.match_fixes(flat(&[(47.0, 11.0), (47.001, 11.0)]), vec![Some(0.0)], None),
        Err(CoreError::LengthMismatch { .. })
    ));
    // A non-finite fix is not an error: it simply has no match.
    let nan = profile.match_fixes(flat(&[(f64::NAN, 11.0)]), vec![], None).unwrap();
    assert_eq!(nan, vec![None]);
}

#[test]
fn route_profile_of_nothing_is_empty_rather_than_an_error() {
    let profile = RouteProfileHandle::new(vec![]);
    assert_eq!(profile.total_distance_meters(), 0.0);
    assert!(profile.samples().is_empty());
    assert!(profile.coordinates_at(vec![0.0]).iter().all(Option::is_none));
    assert!(profile.climb_between(0.0, 10.0).is_none());
}

// MARK: watch tracker

fn trail() -> Vec<TrailPoint> {
    climb().iter().map(|p| TrailPoint { lat: p.lat, lon: p.lon, elevation_meters: p.elevation }).collect()
}

#[test]
fn watch_tracker_follows_a_hiker_up_the_trail() {
    let total = leg_distances(flat(&[(47.0, 11.0), (47.001, 11.0), (47.002, 11.0), (47.003, 11.0), (47.004, 11.0)])).unwrap().iter().sum();
    let tracker = WatchTrackerHandle::new(trail(), vec![], total);
    assert!(tracker.is_usable());
    let fixes = flat(&[(47.0005, 11.0), (47.002, 11.0), (47.0035, 11.0)]);
    let positions = tracker.advance_batch(fixes, vec![]).unwrap();
    assert_eq!(positions.len(), 3);
    let (a, b, c) = (positions[0].unwrap(), positions[1].unwrap(), positions[2].unwrap());
    assert!(a.is_on_trail && b.is_on_trail && c.is_on_trail);
    assert!(a.distance_along_route_meters < b.distance_along_route_meters && b.distance_along_route_meters < c.distance_along_route_meters);
    assert!((a.fraction_complete + (a.remaining_meters / total) - 1.0).abs() < 1e-6);
    assert!((b.trail_elevation_meters.unwrap() - 1020.0).abs() < 1.0);

    tracker.forget_position();
    assert_eq!(tracker.advance_batch(flat(&[(47.0005, 11.0)]), vec![]).unwrap().len(), 1);
}

#[test]
fn watch_tracker_reports_a_fix_far_from_the_trail_as_off_trail() {
    let tracker = WatchTrackerHandle::new(trail(), vec![], 444.4);
    let positions = tracker.advance_batch(flat(&[(47.002, 11.01)]), vec![]).unwrap();
    assert!(positions[0].is_none_or(|p| !p.is_on_trail));
}

#[test]
fn watch_tracker_validates_its_batches_and_a_degenerate_trail_is_unusable() {
    let tracker = WatchTrackerHandle::new(trail(), vec![2], 444.4);
    assert!(matches!(tracker.advance_batch(vec![47.0], vec![]), Err(CoreError::LengthMismatch { .. })));
    assert!(matches!(tracker.advance_batch(flat(&[(47.0, 11.0), (47.1, 11.0)]), vec![None]), Err(CoreError::LengthMismatch { .. })));
    // A non-finite fix is not an error: it simply has no position.
    let inf = tracker.advance_batch(flat(&[(f64::INFINITY, 11.0)]), vec![]).unwrap();
    assert_eq!(inf, vec![None]);

    let nothing = WatchTrackerHandle::new(vec![], vec![], 0.0);
    assert!(!nothing.is_usable());
    let one = WatchTrackerHandle::new(trail().into_iter().take(1).collect(), vec![], 0.0);
    assert!(!one.is_usable());
}

// MARK: trail graph

/// Two footpaths meeting at a junction: a west-east "Row" of two edges, and
/// a "Spur" going north; plus a service road that a trails index leaves out.
fn graph() -> (Vec<TrailNode>, Vec<TrailEdge>) {
    let nodes = vec![
        TrailNode { id: 1, lat: 47.0, lon: 11.0 },
        TrailNode { id: 2, lat: 47.0, lon: 11.0008 },
        TrailNode { id: 3, lat: 47.0, lon: 11.0016 },
        TrailNode { id: 4, lat: 47.0008, lon: 11.0008 },
        TrailNode { id: 5, lat: 46.999, lon: 11.0 },
    ];
    let length = |a: usize, b: usize| leg_distances(flat(&[(nodes[a].lat, nodes[a].lon), (nodes[b].lat, nodes[b].lon)])).unwrap()[0];
    let edge = |way_id, segment_index, from: usize, to: usize, highway: &str, name: &str| TrailEdge {
        way_id,
        segment_index,
        from_node: nodes[from].id,
        to_node: nodes[to].id,
        length_meters: length(from, to),
        name: Some(name.to_owned()),
        hiking_route_name: None,
        sac_scale: None,
        trail_visibility: None,
        access: None,
        surface: None,
        tracktype: None,
        highway: Some(highway.to_owned()),
    };
    let edges = vec![
        edge(100, 0, 0, 1, "path", "Row"),
        edge(100, 1, 1, 2, "path", "Row"),
        edge(200, 0, 1, 3, "footway", "Spur"),
        edge(300, 0, 0, 4, "residential", "Lane"),
    ];
    (nodes, edges)
}

fn fix(lat: f64, lon: f64, t: f64) -> Fix {
    Fix { lat, lon, timestamp: t, horizontal_accuracy: 5.0, elevation: None, course: None, speed: None, flags: 0 }
}

#[test]
fn graph_index_keeps_trails_and_finds_the_nearest_edge_first() {
    let (nodes, edges) = graph();
    let index = TrailGraphIndex::new(nodes, edges).unwrap();
    assert_eq!(index.edge_count(), 3, "the residential road is left out of a trails index");

    let near = index.nearest_edges(flat(&[(47.00002, 11.0004), (48.0, 12.0)]), vec![5.0, 5.0]).unwrap();
    assert_eq!(near.len(), 2);
    assert!(!near[0].is_empty() && near[0].len() <= 8);
    assert!(near[0].windows(2).all(|w| w[0].off_route_meters <= w[1].off_route_meters));
    assert!(near[0][0].off_route_meters < 5.0);
    assert!(near[1].is_empty(), "a fix 100 km away has no candidates");
}

#[test]
fn graph_index_matches_a_recording_and_names_the_trail() {
    let (nodes, edges) = graph();
    let index = TrailGraphIndex::new(nodes, edges).unwrap();
    let fixes: Vec<Fix> = (0..6).map(|i| fix(47.00003, 11.0001 + 0.00009 * f64::from(i), 1000.0 + 5.0 * f64::from(i))).collect();
    let result = index.match_recording(fixes.clone(), vec![]).unwrap();
    assert_eq!(result.legs.len(), 5);
    assert_eq!(result.points.len(), result.points.iter().filter(|p| p.timestamp >= 1000.0).count());
    assert_eq!(result.matched_trail_name.as_deref(), Some("Row"));
    assert_eq!(result.current_trail.as_ref().and_then(|c| c.name.as_deref()), Some("Row"));
    assert_eq!(result.points.first().map(|p| p.timestamp), Some(1000.0));
    assert_eq!(result.points.last().map(|p| p.timestamp), Some(1025.0));

    let again = index.match_recording(fixes, vec![]).unwrap();
    assert_eq!(result, again, "matching is deterministic and the index is reusable");
}

#[test]
fn graph_index_carries_pedometer_gaps_and_marks_silence_inferred() {
    let (nodes, edges) = graph();
    let index = TrailGraphIndex::new(nodes, edges).unwrap();
    let fixes = vec![fix(47.0, 11.0, 0.0), fix(47.0, 11.0012, 600.0)];
    let result = index.match_recording(fixes, vec![GapDistance { fix_index: 1, meters: 90.0 }]).unwrap();
    assert!(result.legs[0].is_inferred);
    assert_eq!(result.legs[0].unobserved_duration, Some(600.0));
}

#[test]
fn graph_index_error_paths_are_typed() {
    let (mut nodes, mut edges) = graph();
    nodes[1].lat = f64::NAN;
    assert!(matches!(TrailGraphIndex::new(nodes, edges.clone()), Err(CoreError::GraphNonFiniteNode { node: 1 })));

    let (nodes, _) = graph();
    edges[2].length_meters = -1.0;
    assert!(matches!(TrailGraphIndex::new(nodes, edges), Err(CoreError::GraphInvalidLength { edge: 2 })));

    let (nodes, edges) = graph();
    let index = TrailGraphIndex::new(nodes, edges).unwrap();
    assert!(matches!(index.nearest_edges(vec![47.0, 11.0, 47.0], vec![5.0]), Err(CoreError::LengthMismatch { .. })));
    assert!(matches!(index.nearest_edges(flat(&[(47.0, 11.0)]), vec![]), Err(CoreError::LengthMismatch { .. })));
    let bad = vec![fix(47.0, 11.0, 0.0), fix(f64::NAN, 11.0, 5.0), fix(47.0, 11.0002, 10.0)];
    assert!(matches!(index.match_recording(bad, vec![]), Err(CoreError::InvalidParameter { .. })));
    let gaps = vec![GapDistance { fix_index: 1, meters: f64::INFINITY }];
    assert!(index.match_recording(vec![fix(47.0, 11.0, 0.0), fix(47.0, 11.0002, 5.0)], gaps).is_err());
}

#[test]
fn an_empty_graph_hands_the_fixes_back() {
    let index = TrailGraphIndex::new(vec![], vec![]).unwrap();
    assert_eq!(index.edge_count(), 0);
    let fixes = vec![fix(47.0, 11.0, 0.0), fix(47.0, 11.001, 10.0)];
    assert_eq!(index.match_recording(fixes.clone(), vec![]).unwrap().points, fixes);
}

#[test]
fn objects_can_be_shared_across_threads() {
    let (nodes, edges) = graph();
    let index = TrailGraphIndex::new(nodes, edges).unwrap();
    let tracker = WatchTrackerHandle::new(trail(), vec![], 444.4);
    std::thread::scope(|scope| {
        for _ in 0..4 {
            scope.spawn(|| {
                for _ in 0..20 {
                    assert!(index.nearest_edges(flat(&[(47.0, 11.0004)]), vec![5.0]).is_ok());
                    assert!(tracker.advance_batch(flat(&[(47.002, 11.0)]), vec![]).is_ok());
                }
            });
        }
    });
}
