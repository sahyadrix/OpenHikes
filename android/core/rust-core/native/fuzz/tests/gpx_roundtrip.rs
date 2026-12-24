//! Regression tests for the GPX round-trip property of the `gpx_parse` fuzz target.
//!
//! Fuzzing run 51550293837 found a 12-point planned route (`<rte>`) with one isolated
//! 111 km jump. The first import keeps all 12 points (the placeholder rule is for
//! recorded tracks only, as in Swift); the exporter writes a recorded `<trk>`; the
//! re-import drops the jump: 11. The old assertion ("same point count") was the defect,
//! not the importer. These tests pin the corrected property from both sides: legitimate
//! behaviour is accepted, real corruption is still reported.
//!
//!     cargo test --no-default-features --release
#![allow(missing_docs)]

use openhikes_core::error::GpxError;
use openhikes_core::gpx::{self, ExportTrack, ParseOptions, Track};
use openhikes_fuzz::{check_reimport, expected_reimport};
use std::path::Path;

fn options() -> ParseOptions {
    ParseOptions::new(1_900_000_000.0)
}

fn file(body: &str) -> Vec<u8> {
    format!("<?xml version=\"1.0\"?><gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">{body}</gpx>").into_bytes()
}

/// A walk of `count` fixes northeast of (47.55, 12.75), roughly 100 m apart.
fn walk(count: usize) -> Vec<(f64, f64)> {
    (0..count).map(|i| (47.55 + 0.001 * i as f64, 12.75 + 0.0007 * i as f64)).collect()
}

fn with_jump(mut points: Vec<(f64, f64)>, at: usize) -> Vec<(f64, f64)> {
    points[at].0 += 1.0; // one degree of latitude: about 111 km
    points
}

/// `<container><point …/>…</container>`.
fn element(container: &str, point: &str, points: &[(f64, f64)]) -> String {
    let inner: String = points.iter().map(|(la, lo)| format!("<{point} lat=\"{la:.6}\" lon=\"{lo:.6}\"/>")).collect();
    format!("<{container}>{inner}</{container}>")
}

fn rte(points: &[(f64, f64)]) -> String {
    element("rte", "rtept", points)
}

fn trk(segments: &[&[(f64, f64)]]) -> String {
    let inner: String = segments.iter().map(|s| element("trkseg", "trkpt", s)).collect();
    format!("<trk>{inner}</trk>")
}

fn export(track: &Track) -> String {
    let route = ExportTrack {
        name: track.name.clone().unwrap_or_default(),
        description: None,
        author: None,
        keywords: None,
        date: 0.0,
        route: track.route.clone(),
        photographs: Vec::new(),
        places: Vec::new(),
    };
    gpx::write(&route, "Photo").expect("a parsed track is always exportable")
}

/// For each track of `bytes`: (points after the first import, points the independent
/// model expects after a re-import, points the re-import returned). Also holds the whole
/// fuzz body to its contract.
fn round_trips(bytes: &[u8]) -> Vec<(usize, usize, usize)> {
    openhikes_fuzz::gpx_parse(bytes);
    gpx::parse(bytes, &options())
        .expect("the file parses")
        .tracks
        .iter()
        .map(|track| {
            let expected = expected_reimport(&track.route);
            let again = gpx::parse(export(track).as_bytes(), &options()).expect("the export parses");
            check_reimport(&expected, &again.tracks[0].route).expect("the re-import holds exactly the expected points");
            (track.route.len(), expected.len(), again.tracks[0].route.len())
        })
        .collect()
}

// ---- the failing input, as found --------------------------------------------------------

#[test]
fn the_original_crash_input_is_accepted() {
    let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("corpus/gpx_parse/roundtrip_planned_route_teleport.gpx");
    let bytes = std::fs::read(path).expect("the permanent regression fixture exists");
    assert!(String::from_utf8_lossy(&bytes).contains("<rte>"), "it is a planned route");
    assert_eq!(round_trips(&bytes), [(12, 11, 11)]);
}

// ---- planned routes ---------------------------------------------------------------------

#[test]
fn planned_route_with_normal_coordinates_keeps_every_point() {
    assert_eq!(round_trips(&file(&rte(&walk(12)))), [(12, 12, 12)]);
}

#[test]
fn planned_route_with_an_isolated_teleport_loses_exactly_that_point_on_reimport() {
    let bytes = file(&rte(&with_jump(walk(12), 3)));
    // First import: the placeholder rule does not apply to a planned route.
    assert_eq!(gpx::parse(&bytes, &options()).unwrap().tracks[0].route.len(), 12);
    // Re-import of the exported recorded track: the rule applies to the one jump only.
    assert_eq!(round_trips(&bytes), [(12, 11, 11)]);
}

#[test]
fn a_teleport_that_is_not_isolated_is_kept() {
    // A real jump of the whole walk: the far fixes are neighbours of each other.
    let mut far = walk(6);
    for p in &mut far[3..] {
        p.0 += 1.0;
    }
    assert_eq!(round_trips(&file(&rte(&far))), [(6, 6, 6)]);
}

// ---- recorded tracks --------------------------------------------------------------------

#[test]
fn recorded_track_with_an_isolated_teleport_loses_it_on_the_first_import() {
    let bytes = file(&trk(&[&with_jump(walk(12), 3)]));
    assert_eq!(gpx::parse(&bytes, &options()).unwrap().tracks[0].route.len(), 11);
    assert_eq!(round_trips(&bytes), [(11, 11, 11)]);
}

#[test]
fn the_placeholder_rule_never_crosses_a_segment_break() {
    // [A1, far] [A2]: two short segments, nothing is a window of three, nothing is lost.
    let mut far = walk(2);
    far[1].0 += 1.0;
    let bytes = file(&trk(&[&far, &walk(3)[2..]]));
    assert_eq!(round_trips(&bytes), [(3, 3, 3)]);
    // An isolated jump inside one segment is still dropped, whatever the other holds.
    let bytes = file(&trk(&[&with_jump(walk(3), 1), &walk(5)[3..]]));
    assert_eq!(round_trips(&bytes), [(4, 4, 4)]);
}

// ---- degenerate routes ------------------------------------------------------------------

#[test]
fn empty_routes_are_a_typed_error() {
    for body in ["<rte></rte>", "<trk><trkseg/></trk>", ""] {
        let bytes = file(body);
        assert_eq!(gpx::parse(&bytes, &options()), Err(GpxError::NoUsablePoints), "{body}");
        openhikes_fuzz::gpx_parse(&bytes);
    }
}

#[test]
fn a_single_point_route_round_trips() {
    assert_eq!(round_trips(&file(&rte(&walk(1)))), [(1, 1, 1)]);
    assert_eq!(round_trips(&file(&trk(&[&walk(1)]))), [(1, 1, 1)]);
}

#[test]
fn repeated_coordinates_are_all_kept() {
    let here = walk(1)[0];
    assert_eq!(round_trips(&file(&rte(&[here; 6]))), [(6, 6, 6)]);
}

#[test]
fn a_jump_among_repeated_coordinates_is_still_one_point() {
    let here = walk(1)[0];
    let mut points = vec![here; 5];
    points[2].0 += 1.0;
    assert_eq!(round_trips(&file(&rte(&points))), [(5, 4, 4)]);
}

#[test]
fn coordinates_that_round_to_the_placeholder_are_not_counted() {
    // 1e-9 degrees is (0, 0) once written with seven decimals; the importer drops it.
    let bytes = file(
        "<rte><rtept lat=\"47.55\" lon=\"12.75\"/><rtept lat=\"0.000000001\" lon=\"0.000000001\"/>\
         <rtept lat=\"47.551\" lon=\"12.7507\"/></rte>",
    );
    assert_eq!(round_trips(&bytes), [(3, 2, 2)]);
}

// ---- malformed coordinates --------------------------------------------------------------

#[test]
fn malformed_coordinates_are_dropped_or_refused_never_round_tripped() {
    let good = walk(4);
    let bad = "<rtept lat=\"abc\" lon=\"12.75\"/><rtept lat=\"95\" lon=\"12.75\"/><rtept lat=\"47.5\" lon=\"NaN\"/>\
               <rtept lat=\"inf\" lon=\"1\"/><rtept lon=\"12.75\"/>";
    let good_points: String = good.iter().map(|(la, lo)| format!("<rtept lat=\"{la:.6}\" lon=\"{lo:.6}\"/>")).collect();
    let bytes = file(&format!("<rte>{good_points}{bad}</rte>"));
    assert_eq!(round_trips(&bytes), [(4, 4, 4)]);

    let only_bad = file(&format!("<rte>{bad}</rte>"));
    assert_eq!(gpx::parse(&only_bad, &options()), Err(GpxError::NoUsablePoints));
    openhikes_fuzz::gpx_parse(&only_bad);
}

// ---- several routes and tracks ----------------------------------------------------------

#[test]
fn several_planned_routes_each_follow_the_same_rule() {
    let bytes = file(&format!("{}{}", rte(&with_jump(walk(12), 3)), rte(&walk(8))));
    assert_eq!(round_trips(&bytes), [(12, 11, 11), (8, 8, 8)]);
}

#[test]
fn several_recorded_tracks_each_follow_the_same_rule() {
    let bytes = file(&format!("{}{}", trk(&[&with_jump(walk(12), 3)]), trk(&[&walk(8)])));
    assert_eq!(round_trips(&bytes), [(11, 11, 11), (8, 8, 8)]);
}

#[test]
fn recorded_tracks_take_precedence_over_planned_routes() {
    // A file with both is read from its tracks; the planned route is ignored.
    let bytes = file(&format!("{}{}", rte(&with_jump(walk(12), 3)), trk(&[&walk(8)])));
    assert_eq!(round_trips(&bytes), [(8, 8, 8)]);
}

// ---- legitimate corruption must still fail ----------------------------------------------

/// The exported text of the original failing input and what a correct re-import returns.
fn reimported_original() -> (String, Vec<(f64, f64)>, Vec<openhikes_core::RoutePoint>) {
    let bytes = file(&rte(&with_jump(walk(12), 3)));
    let track = gpx::parse(&bytes, &options()).unwrap().tracks.remove(0);
    let xml = export(&track);
    let expected = expected_reimport(&track.route);
    let again = gpx::parse(xml.as_bytes(), &options()).unwrap().tracks.remove(0).route;
    assert_eq!(check_reimport(&expected, &again), Ok(()));
    (xml, expected, again)
}

#[test]
fn losing_an_ordinary_point_is_reported() {
    let (_, expected, mut again) = reimported_original();
    again.remove(5);
    let why = check_reimport(&expected, &again).unwrap_err();
    assert!(why.contains("point loss"), "{why}");
}

#[test]
fn duplicating_a_point_is_reported() {
    let (_, expected, mut again) = reimported_original();
    let copy = again[5];
    again.insert(5, copy);
    let why = check_reimport(&expected, &again).unwrap_err();
    assert!(why.contains("duplication"), "{why}");
}

#[test]
fn keeping_the_teleport_that_should_have_gone_is_reported() {
    // The behaviour the old assertion wanted (12 back) is not what the importer is
    // documented to do, and a re-import that kept the jump would be a different bug.
    let bytes = file(&rte(&with_jump(walk(12), 3)));
    let again_as_planned = gpx::parse(&bytes, &options()).unwrap().tracks.remove(0).route;
    let expected = expected_reimport(&again_as_planned);
    assert_eq!(expected.len(), 11);
    let why = check_reimport(&expected, &again_as_planned).unwrap_err();
    assert!(why.contains("duplication"), "{why}");
}

#[test]
fn reordering_or_moving_a_point_is_reported() {
    let (_, expected, again) = reimported_original();
    let mut swapped = again.clone();
    swapped.swap(2, 6);
    assert!(check_reimport(&expected, &swapped).unwrap_err().contains("moved or was reordered"));
    let mut moved = again;
    moved[4].lat += 1e-4;
    assert!(check_reimport(&expected, &moved).unwrap_err().contains("point 4"));
}

#[test]
fn a_tampered_export_is_caught_end_to_end() {
    let (xml, expected, _) = reimported_original();
    // Delete one ordinary point from the exported file, as a lossy exporter would.
    let tampered: String = xml.lines().filter(|l| !l.contains("47.5560000")).collect::<Vec<_>>().join("\n");
    assert_ne!(tampered, xml);
    let again = gpx::parse(tampered.as_bytes(), &options()).unwrap().tracks.remove(0).route;
    assert!(check_reimport(&expected, &again).unwrap_err().contains("point loss"));
}
