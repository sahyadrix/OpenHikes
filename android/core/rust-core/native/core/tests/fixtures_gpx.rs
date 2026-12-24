//! The GPX fixtures, parsed and held to what the Swift importer is known to do with
//! them. `real/` are copies of the files the iOS app ships for its simulator and UI
//! tests; `synthetic/` and `hostile/` come from `fixtures/generate.py`.
#![allow(missing_docs)]

mod common;

use common::{complaint_about, fixture_bytes, parse_bytes, parse_fixture};
use openhikes_core::error::GpxError;
use openhikes_core::gpx::{self, ExportTrack, ParseOptions, PlaceSymbol};
use openhikes_core::profile::RouteProfile;
use openhikes_core::stats::route_statistics;

/// (fixture, points, length in metres). Lengths are the Rust results, cross-checked
/// against an independent Python haversine in `parity_golden.rs`.
const REAL: [(&str, usize, f64); 12] = [
    ("HammerstielWatzmannhaus", 152, 7394.965),
    ("KoenigsseeGotzenalm", 192, 13463.389),
    ("KoenigsseeMalerwinkel", 112, 3093.333),
    ("KoenigsseeRinnkendlsteig", 507, 10704.622),
    ("ThumseeCrowdedPlaces", 4, 407.748),
    ("ThumseeLoopFast", 330, 9347.756),
    ("ThumseeLoopNoHeights", 15, 7221.787),
    ("ThumseeLoopPlaces", 330, 9347.756),
    ("ThumseeShopStop", 18, 1599.986),
    ("ThumseeTwoDays", 6, 444.780),
    ("ThumseeWalkThenDrive", 31, 6993.257),
    ("ThumseeWalkWithStop", 186, 1103.127),
];

#[test]
fn every_real_fixture_parses_into_usable_tracks() {
    for (name, points, length) in REAL {
        let contents = parse_fixture(&format!("real/{name}.gpx")).unwrap_or_else(|e| panic!("{name}: {e:?}"));
        let track = &contents.tracks[0];
        assert_eq!(track.route.len(), points, "{name}: point count");
        assert!((track.distance_meters - length).abs() < 1e-3, "{name}: {} vs {length}", track.distance_meters);
        for t in &contents.tracks {
            assert_eq!(complaint_about(t), None, "{name}");
        }
    }
}

#[test]
fn a_recorded_hike_has_the_statistics_a_hiker_expects() {
    let track = &parse_fixture("real/KoenigsseeRinnkendlsteig.gpx").unwrap().tracks[0];
    let stats = route_statistics(&track.route);
    assert_eq!(stats.point_count, 507);
    assert_eq!(stats.duration, Some(17054.0)); // 4 h 44 min, from the file's own clock
    let e = stats.elevation;
    assert_eq!((e.low_meters, e.high_meters), (Some(584.4), Some(1426.3)));
    // Up and down: the loop returns to the lake, so gain and loss are within 2.5 % of each other.
    let (gain, loss) = (e.gain_meters.unwrap(), e.loss_meters.unwrap());
    assert!((gain - loss).abs() / gain < 0.025, "gain {gain} loss {loss}");
    assert!(stats.max_meters_per_second.unwrap() < 5.0, "a walk is not a sprint");
    assert!(stats.moving_duration.unwrap() <= stats.duration.unwrap());
}

#[test]
fn a_track_without_heights_or_clock_reports_none_rather_than_zero() {
    let track = &parse_fixture("real/ThumseeLoopNoHeights.gpx").unwrap().tracks[0];
    let stats = route_statistics(&track.route);
    assert_eq!(stats.duration, None);
    assert_eq!(stats.elevation.low_meters, None);
    assert_eq!(stats.elevation.gain_meters, None);
    assert_eq!(RouteProfile::new(&track.route).elevation_range(), None);
}

#[test]
fn two_tracks_in_one_file_stay_two_tracks() {
    let contents = parse_fixture("real/ThumseeTwoDays.gpx").unwrap();
    let names: Vec<_> = contents.tracks.iter().map(|t| t.name.clone().unwrap()).collect();
    assert_eq!(names, ["Thumsee Day 1", "Thumsee Day 2"]);
}

#[test]
fn waypoints_become_places_attached_to_the_track() {
    let contents = parse_fixture("real/ThumseeLoopPlaces.gpx").unwrap();
    assert_eq!(contents.tracks[0].places.len(), 2);
    assert_eq!(contents.tracks[0].place_offsets.len(), 2);
    let crowded = parse_fixture("real/ThumseeCrowdedPlaces.gpx").unwrap();
    assert_eq!(crowded.tracks[0].places.len(), 201, "the importer keeps every one; Swift trims at the call site");
}

#[test]
fn synthetic_waypoints_carry_their_symbols_and_photograph() {
    let contents = parse_fixture("synthetic/waypoints_symbols_photo.gpx").unwrap();
    let track = &contents.tracks[0];
    assert_eq!(track.photographs.len(), 1);
    let symbols: Vec<_> = track.places.iter().map(|p| p.symbol).collect();
    assert!(symbols.contains(&Some(PlaceSymbol::Summit)), "case-insensitive: `summit` is a Summit");
    assert!(symbols.contains(&None), "`Flag` is not one of the eight");
    assert_eq!(track.places.iter().find(|p| p.name == "Place 0").map(|p| p.note.as_str()), Some("note 0 & more"));
}

#[test]
fn a_planned_route_is_read_as_a_line() {
    let track = &parse_fixture("synthetic/route_only.gpx").unwrap().tracks[0];
    assert_eq!(track.route.len(), 12);
    assert_eq!(track.name.as_deref(), Some("Planned"));
}

#[test]
fn foreign_extensions_namespaces_and_cdata_are_ignored_or_read() {
    let contents = parse_fixture("synthetic/foreign_extensions.gpx").unwrap();
    assert_eq!(contents.tracks[0].route.len(), 30);
    let prefixed = parse_fixture("synthetic/prefixed_namespace.gpx").unwrap();
    assert_eq!(prefixed.tracks[0].route.len(), 10, "a prefixed root is still GPX");
}

#[test]
fn the_antimeridian_is_crossed_the_short_way() {
    let track = &parse_fixture("synthetic/antimeridian.gpx").unwrap().tracks[0];
    let km = track.distance_meters / 1000.0;
    assert!((29.0..29.5).contains(&km), "19 legs of ~1.54 km, not a trip round the world: {km}");
}

#[test]
fn placeholders_teleports_and_spikes_are_dropped() {
    let track = &parse_fixture("synthetic/placeholders_teleport_spike.gpx").unwrap().tracks[0];
    assert_eq!(track.route.len(), 27, "two 0,0 fixes and one teleport removed");
    assert!(track.route.iter().all(|p| p.lat > 47.0 && p.lat < 48.0));
    let high = route_statistics(&track.route).elevation.high_meters.unwrap();
    assert!(high < 830.0, "the 4000 m spike never became the summit: {high}");
}

#[test]
fn a_pause_between_segments_is_not_walked() {
    let track = &parse_fixture("synthetic/multi_segment_pause.gpx").unwrap().tracks[0];
    assert_eq!(track.route.len(), 80);
    assert_eq!(track.route.iter().filter(|p| p.paused).count(), 1);
    let stats = route_statistics(&track.route);
    assert_eq!(stats.duration, Some(2780.0));
    assert!(stats.moving_duration.unwrap() < stats.duration.unwrap(), "the 20 min coffee stop is not moving time");
}

// MARK: hostile

#[test]
fn hostile_files_are_refused_or_survived_never_crash_and_never_expand() {
    let refused = ["billion_laughs", "external_entity", "deep_nesting_5000", "truncated_mid_tag", "utf16_bom"];
    for name in refused {
        let error = parse_bytes(&fixture_bytes(&format!("hostile/{name}.gpx"))).unwrap_err();
        assert_eq!(error, GpxError::Unreadable, "{name}");
    }
    assert_eq!(parse_bytes(&fixture_bytes("hostile/not_text.bin")).unwrap_err(), GpxError::Unreadable);
    for name in ["huge_attribute", "attribute_flood"] {
        let track = &parse_bytes(&fixture_bytes(&format!("hostile/{name}.gpx"))).unwrap().tracks[0];
        assert_eq!(track.route.len(), 2, "{name}");
    }
}

#[test]
fn non_finite_values_cost_the_value_not_the_point() {
    let track = &parse_fixture("hostile/non_finite_values.gpx").unwrap().tracks[0];
    assert_eq!(track.route.len(), 7, "six points with a bad height keep their position; the bad coordinates are dropped");
    assert_eq!(complaint_about(track), None);
    assert_eq!(route_statistics(&track.route).elevation.low_meters, Some(700.0));
}

#[test]
fn a_nul_byte_in_a_coordinate_drops_that_point_only() {
    let track = &parse_fixture("hostile/nul_in_attribute.gpx").unwrap().tracks[0];
    assert_eq!(track.route.len(), 1);
}

// MARK: round trip

#[test]
fn export_then_parse_gives_the_same_line() {
    for (name, ..) in REAL {
        let contents = parse_fixture(&format!("real/{name}.gpx")).unwrap();
        for track in &contents.tracks {
            let export = ExportTrack {
                name: track.name.clone().unwrap_or_else(|| "Hike".into()),
                description: track.description.clone(),
                author: track.author.clone(),
                keywords: track.keywords.clone(),
                date: track.start_time.unwrap_or(1.7e9),
                route: track.route.clone(),
                photographs: track.photographs.clone(),
                places: track.places.clone(),
            };
            let xml = gpx::write(&export, "Photo").unwrap_or_else(|e| panic!("{name}: {e:?}"));
            let again = &gpx::parse(xml.as_bytes(), &ParseOptions::new(common::NOW)).unwrap_or_else(|e| panic!("{name}: {e:?}")).tracks[0];
            assert_eq!(again.route.len(), track.route.len(), "{name}");
            for (a, b) in again.route.iter().zip(&track.route) {
                assert!((a.lat - b.lat).abs() < 1e-7 && (a.lon - b.lon).abs() < 1e-7, "{name}: position drifted");
                assert_eq!(a.elevation.map(|e| (e * 10.0).round()), b.elevation.map(|e| (e * 10.0).round()), "{name}: height");
                match (a.timestamp, b.timestamp) {
                    (Some(x), Some(y)) => assert!((x - y).abs() < 1e-3, "{name}: time"),
                    (x, y) => assert_eq!(x.is_some(), y.is_some(), "{name}: time presence"),
                }
            }
            assert!((again.distance_meters - track.distance_meters).abs() < 0.5, "{name}: length");
            assert_eq!(again.places.len(), track.places.len(), "{name}: places");
        }
    }
}
