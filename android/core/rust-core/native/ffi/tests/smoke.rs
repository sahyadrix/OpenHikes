//! The exported surface exercised the way Kotlin uses it: whole routes per call.
//! (UniFFI-exported functions are ordinary Rust functions, so this needs no JVM.)

use openhikes_ffi::{
    CoreError, GpxExport, TrackPoint, core_version, decimate, leg_distances, parse_gpx, path_length, project_mercator, route_statistics,
    simplify_rdp, write_gpx,
};

const NOW: f64 = 1.8e9;

fn flat(points: &[(f64, f64)]) -> Vec<f64> {
    points.iter().flat_map(|&(lat, lon)| [lat, lon]).collect()
}

#[test]
fn version_is_the_crate_version() {
    assert_eq!(core_version(), env!("CARGO_PKG_VERSION"));
}

#[test]
fn flat_coordinate_batches_are_validated_not_trusted() {
    assert!(matches!(path_length(vec![47.0, 11.0, 47.1]), Err(CoreError::LengthMismatch { .. })));
    assert_eq!(leg_distances(flat(&[(47.0, 11.0), (47.0, 11.001), (47.001, 11.001)])).unwrap().len(), 2);
    assert_eq!(project_mercator(flat(&[(47.0, 11.0), (48.0, 12.0)])).unwrap().len(), 4);
}

#[test]
fn simplification_keeps_the_ends_and_reports_u32_indices() {
    let line = flat(&[(47.0, 11.0), (47.0005, 11.0005), (47.001, 11.001), (47.001, 11.002)]);
    let kept = simplify_rdp(line, 1.0).unwrap();
    assert_eq!((kept.first().copied(), kept.last().copied()), (Some(0), Some(3)));
    assert!(matches!(simplify_rdp(vec![0.0, 0.0, 1.0, 1.0, 2.0, 2.0], f64::NAN), Err(CoreError::InvalidParameter { .. })));
    assert_eq!(decimate(10, 4).unwrap().len(), 4);
    assert!(matches!(decimate(u32::MAX, 4), Err(CoreError::InputTooLarge { .. })));
    assert_eq!(decimate(0, 4).unwrap(), Vec::<u32>::new());
}

#[test]
fn a_real_fixture_round_trips_through_parse_statistics_and_write() {
    let bytes = std::fs::read(concat!(env!("CARGO_MANIFEST_DIR"), "/../fixtures/real/KoenigsseeRinnkendlsteig.gpx")).unwrap();
    let contents = parse_gpx(bytes, NOW, 0, "Photograph".into()).unwrap();
    let track = &contents.tracks[0];
    assert_eq!(track.route.len(), 507);

    let stats = route_statistics(track.route.clone());
    assert_eq!(stats.point_count, 507);
    assert!((track.distance_meters - 10_704.622).abs() < 0.001);

    let xml = write_gpx(
        GpxExport {
            name: "Round trip".into(),
            description: None,
            author: None,
            keywords: None,
            date: 1.7e9,
            route: track.route.clone(),
            photographs: vec![],
            places: vec![],
        },
        "Photograph".into(),
    )
    .unwrap();
    let again = parse_gpx(xml.into_bytes(), NOW, 0, "Photograph".into()).unwrap();
    assert_eq!(again.tracks[0].route.len(), 507);
}

#[test]
fn hostile_input_is_a_typed_error() {
    assert!(matches!(parse_gpx(b"not xml".to_vec(), NOW, 0, String::new()), Err(CoreError::GpxUnreadable | CoreError::GpxNoUsablePoints)));
    let point = |lat| TrackPoint { lat, lon: 0.0, elevation: None, timestamp: None, inferred: false, paused: false, non_pedestrian: false };
    let bad = GpxExport {
        name: "x".into(),
        description: None,
        author: None,
        keywords: None,
        date: 0.0,
        route: vec![point(f64::NAN), point(1.0)],
        photographs: vec![],
        places: vec![],
    };
    assert!(write_gpx(bad, "Photograph".into()).is_err());
}
