//! Step 15B final verification: every real and synthetic GPX fixture is parsed, written by the one
//! Rust serializer and parsed again, and what the app stores must come back unchanged to the
//! precision the writer documents (7 decimals for position, 2 for height, milliseconds for time).
//!
//! `fixtures_gpx::export_then_parse_gives_the_same_line` already covers the real files for position,
//! height, time, length and the number of places. This test adds what that one leaves out: pause
//! flags, the place's name / symbol / note / OSM provenance, photographs and the metadata, and it
//! also covers the synthetic fixtures (multiple segments, waypoints, antimeridian, routes).
#![allow(missing_docs)]

mod common;

use common::{fixtures_dir, parse_bytes};
use openhikes_core::gpx::{self, ExportTrack, ParseOptions, Track};

fn fixtures_in(directory: &str) -> Vec<(String, Vec<u8>)> {
    let mut found: Vec<_> = std::fs::read_dir(fixtures_dir().join(directory))
        .unwrap_or_else(|e| panic!("{directory}: {e}"))
        .map(|entry| entry.unwrap().path())
        .filter(|path| path.extension().is_some_and(|e| e == "gpx"))
        .map(|path| (path.file_stem().unwrap().to_string_lossy().into_owned(), std::fs::read(&path).unwrap()))
        .collect();
    found.sort_by(|a, b| a.0.cmp(&b.0));
    found
}

fn export_of(track: &Track) -> ExportTrack {
    ExportTrack {
        name: track.name.clone().unwrap_or_else(|| "Hike".into()),
        description: track.description.clone(),
        author: track.author.clone(),
        keywords: track.keywords.clone(),
        date: track.start_time.unwrap_or(1.7e9),
        route: track.route.clone(),
        photographs: track.photographs.clone(),
        places: track.places.clone(),
    }
}

/// Longitude within the writer's 7 decimals. The writer normalizes +180° to −180° (as the Swift
/// writer does), so two longitudes that differ by exactly 360° are the same meridian.
fn same_longitude(a: f64, b: f64) -> bool {
    let difference = (a - b).abs();
    difference < 1e-7 || (difference - 360.0).abs() < 1e-7
}

fn assert_same_track(label: &str, before: &Track, after: &Track) {
    // Point order, count, pause-delimited segments, elevation and time.
    assert_eq!(after.route.len(), before.route.len(), "{label}: point count");
    for (i, (a, b)) in after.route.iter().zip(&before.route).enumerate() {
        assert!((a.lat - b.lat).abs() < 1e-7, "{label}: latitude of point {i}");
        assert!(same_longitude(a.lon, b.lon), "{label}: longitude of point {i}: {} vs {}", a.lon, b.lon);
        assert_eq!(a.paused, b.paused, "{label}: pause flag of point {i}");
        match (a.elevation, b.elevation) {
            (Some(x), Some(y)) => assert!((x - y).abs() <= 0.005 + 1e-9, "{label}: elevation of point {i}: {x} vs {y}"),
            (x, y) => assert_eq!(x.is_some(), y.is_some(), "{label}: elevation presence of point {i}"),
        }
        match (a.timestamp, b.timestamp) {
            (Some(x), Some(y)) => assert!((x - y).abs() < 1e-3, "{label}: time of point {i}"),
            (x, y) => assert_eq!(x.is_some(), y.is_some(), "{label}: time presence of point {i}"),
        }
    }
    // Waypoints and their OSM provenance.
    assert_eq!(after.places.len(), before.places.len(), "{label}: places");
    for (a, b) in after.places.iter().zip(&before.places) {
        assert!((a.lat - b.lat).abs() < 1e-7 && (a.lon - b.lon).abs() < 1e-7, "{label}: place position");
        assert_eq!(a.name, b.name, "{label}: place name");
        assert_eq!(a.symbol, b.symbol, "{label}: place symbol of {}", b.name);
        assert_eq!(a.note, b.note, "{label}: place note of {}", b.name);
        assert_eq!(a.osm, b.osm, "{label}: OSM provenance of {}", b.name);
    }
    assert_eq!(after.photographs.len(), before.photographs.len(), "{label}: photographs");
    for (a, b) in after.photographs.iter().zip(&before.photographs) {
        assert!((a.lat - b.lat).abs() < 1e-7 && (a.lon - b.lon).abs() < 1e-7, "{label}: photograph position");
        assert!((a.captured_at - b.captured_at).abs() < 1e-3, "{label}: photograph time");
    }
    // Supported metadata.
    assert_eq!(after.name, before.name.clone().or(Some("Hike".into())), "{label}: name");
    assert_eq!(after.description, before.description, "{label}: description");
    assert_eq!(after.author, before.author, "{label}: author");
    assert_eq!(after.keywords, before.keywords, "{label}: keywords");
}

/// Writes then parses `track` and checks it, then writes the result again: a second export of what
/// was just parsed must be byte-identical, so the writer is a fixed point and nothing keeps drifting.
fn assert_round_trip(label: &str, track: &Track) {
    let xml = gpx::write(&export_of(track), "Photo").unwrap_or_else(|e| panic!("{label}: {e:?}"));
    assert!(xml.starts_with("<?xml"), "{label}: XML declaration");
    assert!(xml.ends_with("</gpx>\n"), "{label}: closed document");
    let again = gpx::parse(xml.as_bytes(), &ParseOptions::new(common::NOW)).unwrap_or_else(|e| panic!("{label}: reparse {e:?}"));
    assert_eq!(again.tracks.len(), 1, "{label}: one <trk> per export");
    assert_same_track(label, track, &again.tracks[0]);

    let second = gpx::write(&export_of(&again.tracks[0]), "Photo").unwrap();
    assert_eq!(second, xml, "{label}: a second export of the re-imported track is byte-identical");
}

#[test]
fn every_real_fixture_survives_export_and_reimport_with_pauses_places_osm_and_metadata() {
    let fixtures = fixtures_in("real");
    assert_eq!(fixtures.len(), 12);
    for (name, bytes) in fixtures {
        let contents = parse_bytes(&bytes).unwrap_or_else(|e| panic!("{name}: {e:?}"));
        for (i, track) in contents.tracks.iter().enumerate() {
            assert_round_trip(&format!("real/{name}#{i}"), track);
        }
    }
}

#[test]
fn every_synthetic_fixture_that_imports_survives_export_and_reimport() {
    let mut checked = 0;
    for (name, bytes) in fixtures_in("synthetic") {
        let Ok(contents) = parse_bytes(&bytes) else { continue };
        for (i, track) in contents.tracks.iter().enumerate() {
            if track.route.is_empty() {
                continue;
            }
            assert_round_trip(&format!("synthetic/{name}#{i}"), track);
            checked += 1;
        }
    }
    assert!(checked >= 8, "the synthetic set is much larger than {checked}");
}

#[test]
fn pause_delimited_segments_come_back_as_the_same_segments() {
    let track = &common::parse_fixture("synthetic/multi_segment_pause.gpx").unwrap().tracks[0];
    let xml = gpx::write(&export_of(track), "Photo").unwrap();
    assert_eq!(xml.matches("<trkseg>").count(), 1 + track.route.iter().filter(|p| p.paused).count());
    assert_eq!(xml.matches("<trk>").count(), 1);
}

#[test]
fn osm_provenance_is_written_as_the_openstreetmap_link_and_read_back() {
    let mut found = 0;
    for (name, bytes) in fixtures_in("real").into_iter().chain(fixtures_in("synthetic")) {
        let Ok(contents) = parse_bytes(&bytes) else { continue };
        for track in &contents.tracks {
            for place in track.places.iter().filter(|p| p.osm.is_some()) {
                let osm = place.osm.as_ref().unwrap();
                let xml = gpx::write(&export_of(track), "Photo").unwrap();
                let expected = format!("openstreetmap.org/{}/{}", osm.element_type, osm.element_id);
                assert!(xml.contains(&expected), "{name}: {expected} missing from the export");
                found += 1;
            }
        }
    }
    assert!(found > 0, "no fixture carries an OSM link, so this test would prove nothing");
}

#[test]
fn special_characters_in_names_are_escaped_and_read_back_unchanged() {
    let mut track = common::parse_fixture("real/ThumseeLoopPlaces.gpx").unwrap().tracks.remove(0);
    track.name = Some("Tom & Jerry's <\"loop\"> – Müller 山 😀".into());
    track.description = Some("a < b && c > d".into());
    track.author = Some("O'Neil \"Ö\"".into());
    track.keywords = Some("ä, ß, 山".into());
    track.places[0].name = "Hütte & <Bar>".into();
    track.places[0].note = "Zwei\nZeilen".into();

    let xml = gpx::write(&export_of(&track), "Photo").unwrap();
    assert!(!xml.contains("<Bar>"), "an unescaped tag would break the document");
    let again = &gpx::parse(xml.as_bytes(), &ParseOptions::new(common::NOW)).unwrap().tracks[0];

    assert_eq!(again.name, track.name);
    assert_eq!(again.description, track.description);
    assert_eq!(again.author, track.author);
    assert_eq!(again.keywords, track.keywords);
    assert_eq!(again.places[0].name, track.places[0].name);
}

#[test]
fn invalid_coordinates_are_refused_by_the_writer_instead_of_written() {
    let mut track = common::parse_fixture("real/ThumseeShopStop.gpx").unwrap().tracks.remove(0);
    track.route[1].lat = f64::NAN;
    assert!(gpx::write(&export_of(&track), "Photo").is_err(), "NaN latitude must not be serialized");

    let mut track = common::parse_fixture("real/ThumseeShopStop.gpx").unwrap().tracks.remove(0);
    track.route[1].lon = f64::INFINITY;
    assert!(gpx::write(&export_of(&track), "Photo").is_err(), "infinite longitude must not be serialized");

    let mut track = common::parse_fixture("real/ThumseeShopStop.gpx").unwrap().tracks.remove(0);
    track.route[1].elevation = Some(f64::NAN);
    let xml = gpx::write(&export_of(&track), "Photo");
    // The writer either refuses or omits a non-finite height; it never writes "NaN".
    if let Ok(xml) = xml {
        assert!(!xml.to_ascii_lowercase().contains("nan"), "NaN height reached the document");
    }
}

#[test]
fn a_missing_elevation_and_a_missing_time_stay_missing() {
    let track = &common::parse_fixture("real/ThumseeLoopNoHeights.gpx").unwrap().tracks[0];
    assert!(track.route.iter().all(|p| p.elevation.is_none() && p.timestamp.is_none()));
    let xml = gpx::write(&export_of(track), "Photo").unwrap();
    assert!(!xml.contains("<ele>"), "an elevation was invented");
    // Only the metadata time may appear: no trackpoint gets one.
    assert_eq!(xml.matches("<time>").count(), 1, "a per-point time was invented");
}
