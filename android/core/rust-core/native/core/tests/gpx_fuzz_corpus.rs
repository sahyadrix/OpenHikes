//! A port of the Swift `GPXFuzzTests` / `GPXFuzzCorpus`: damaged documents, generated
//! reproducibly from a seed, held to one contract. The import either returns tracks
//! the rest of the app can hold, or a typed [`GpxError`]. Never a panic, never a hang,
//! never a track carrying a value that poisons whatever reads it next.
#![allow(missing_docs)]

mod common;

use common::{SplitMix64, complaint_about, parse_bytes};
use openhikes_core::error::GpxError;
use openhikes_core::gpx::{Limits, ParseOptions, parse};

const BASE_LAT: f64 = 47.6;
const BASE_LON: f64 = 12.8;
const BASE_ELE: usize = 600;
const NON_FINITE: [&str; 10] = ["NaN", "nan", "-nan", "inf", "INF", "Infinity", "-Infinity", "1e400", "-1e400", "0x1p+1024"];

struct Sample {
    label: String,
    bytes: Vec<u8>,
}

type Damage = fn(&str, &mut SplitMix64) -> String;

fn well_formed(points: usize) -> String {
    let body: String = (0..points)
        .map(|i| {
            format!(
                "<trkpt lat=\"{}\" lon=\"{}\"><ele>{}</ele><time>2024-06-01T08:{:02}:00Z</time></trkpt>",
                BASE_LAT + i as f64 * 0.0001,
                BASE_LON + i as f64 * 0.0001,
                BASE_ELE + i,
                i % 60
            )
        })
        .collect();
    format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx version=\"1.1\" creator=\"fuzz\" xmlns=\"http://www.topografix.com/GPX/1/1\"><metadata><name>Fuzz Walk</name><time>2024-06-01T08:00:00Z</time></metadata><trk><name>Fuzz Track</name><trkseg>{body}</trkseg></trk></gpx>"
    )
}

fn minimal_points(count: usize) -> String {
    let body: String =
        (0..count).map(|i| format!("<trkpt lat=\"{}\" lon=\"{BASE_LON}\"></trkpt>", BASE_LAT + (i % 1000) as f64 * 0.00001)).collect();
    format!("<gpx version=\"1.1\"><trk><trkseg>{body}</trkseg></trk></gpx>")
}

fn replace_first(text: &str, needle: &str, with: &str) -> String {
    text.replacen(needle, with, 1)
}

fn replace_first_attribute(text: &str, name: &str, value: &str) -> String {
    let key = format!("{name}=\"");
    let Some(start) = text.find(&key).map(|i| i + key.len()) else { return text.to_owned() };
    let Some(end) = text[start..].find('"').map(|i| i + start) else { return text.to_owned() };
    format!("{}{}{}", &text[..start], value, &text[end..])
}

/// The nineteen corruptions of the Swift corpus, each carrying its own edit.
fn corruptions() -> Vec<(&'static str, Damage)> {
    vec![
        ("bareAmpersand", |t, _| replace_first(t, "Fuzz Walk", "Fuzz & Walk")),
        ("byteOrderMark", |t, _| format!("\u{FEFF}{t}")),
        ("deepNesting", |t, g| {
            let depth = g.range(200, 2000);
            replace_first(t, "<trkseg>", &format!("<trkseg>{}{}", "<wrap>".repeat(depth), "</wrap>".repeat(depth)))
        }),
        ("duplicateAttribute", |t, _| replace_first(t, "<trkpt lat=", "<trkpt lat=\"1\" lat=")),
        ("emptyCoordinateValue", |t, _| replace_first_attribute(t, "lat", "")),
        ("garbageCoordinate", |t, _| replace_first_attribute(t, "lon", "twelve point eight")),
        ("latin1Bytes", |t, _| replace_first(t, "Fuzz Walk", "Fuzz W\u{00E4}lk\u{00FF}")),
        ("mismatchedEndTag", |t, _| replace_first(t, "</trkpt>", "</trkseg>")),
        ("missingCoordinateAttribute", |t, _| replace_first(t, " lon=", " nol=")),
        ("nonFiniteElevation", |t, g| {
            let spelling = NON_FINITE[g.range(0, NON_FINITE.len() - 1)];
            replace_first(t, &format!("<ele>{BASE_ELE}</ele>"), &format!("<ele>{spelling}</ele>"))
        }),
        ("nullByte", |t, _| replace_first(t, "<ele>", "<ele>\u{0000}")),
        ("outOfRangeCoordinate", |t, _| replace_first_attribute(t, "lat", "91.0")),
        ("quoteInAttribute", |t, _| replace_first(t, "<trkpt lat=\"", "<trkpt lat=\"\"><\"")),
        ("strayEndTag", |t, _| replace_first(t, "<trkseg>", "<trkseg></trkpt></gpx>")),
        ("truncated", |t, g| {
            let scalars: Vec<char> = t.chars().collect();
            if scalars.len() <= 1 {
                return t.to_owned();
            }
            let cut = g.range(1, scalars.len() - 1);
            scalars[..cut].iter().collect()
        }),
        ("undefinedEntity", |t, _| replace_first(t, "Fuzz Walk", "&nbsp;&notreal;")),
        ("unknownNamespace", |t, _| replace_first(t, "http://www.topografix.com/GPX/1/1", "urn:not:gpx")),
        ("unterminatedAttribute", |t, _| replace_first(t, "lon=\"12.8\"", "lon=\"12.8")),
        ("wildExponent", |t, _| replace_first_attribute(t, "lat", &format!("4{}", "7".repeat(400)))),
    ]
}

/// Encodes as UTF-8, except a Latin-1 byte (U+00FF in the text) has to survive as a
/// *byte*, because handing the parser text that Rust has already made valid would
/// test nothing.
fn bytes_from(text: &str) -> Vec<u8> {
    if !text.contains('\u{00FF}') {
        return text.as_bytes().to_vec();
    }
    text.chars().map(|c| if (c as u32) < 0x100 { c as u32 as u8 } else { b'?' }).collect()
}

fn generated(count: usize, seed: u64) -> Vec<Sample> {
    let all = corruptions();
    let mut g = SplitMix64(seed);
    (0..count)
        .map(|index| {
            let mut text = well_formed(g.range(1, 6));
            let mut applied = Vec::new();
            for _ in 0..g.range(1, 3) {
                let (name, damage) = all[g.range(0, all.len() - 1)];
                text = damage(&text, &mut g);
                applied.push(name);
            }
            Sample { label: format!("seed {seed} case {index} [{}]", applied.join("+")), bytes: bytes_from(&text) }
        })
        .collect()
}

fn one_of_each(seed: u64) -> Vec<Sample> {
    let mut g = SplitMix64(seed);
    corruptions()
        .into_iter()
        .map(|(name, damage)| Sample { label: format!("{name} (seed {seed})"), bytes: bytes_from(&damage(&well_formed(4), &mut g)) })
        .collect()
}

fn named() -> Vec<Sample> {
    let s = |label: &str, text: &str| Sample { label: label.to_owned(), bytes: bytes_from(text) };
    let coordinate_doc = |pairs: &[(&str, &str)]| {
        let points: String =
            pairs.iter().map(|(lat, lon)| format!("<trkpt lat=\"{lat}\" lon=\"{lon}\"><ele>{BASE_ELE}</ele></trkpt>")).collect();
        format!("<gpx><trk><trkseg>{points}</trkseg></trk></gpx>")
    };
    let elevation_doc = {
        let points: String = NON_FINITE
            .iter()
            .enumerate()
            .map(|(i, e)| format!("<trkpt lat=\"{}\" lon=\"{BASE_LON}\"><ele>{e}</ele></trkpt>", BASE_LAT + i as f64 * 0.001))
            .collect();
        format!("<gpx><trk><trkseg>{points}</trkseg></trk></gpx>")
    };
    let time_doc = {
        let times = [
            "2024-06-01T08:00:00Z",
            "2024-06-01T08:00:00",
            "2024-06-01T08:00:00+02:00",
            "2024-06-01T08:00:00.123Z",
            "",
            "yesterday",
            "0000-00-00T00:00:00Z",
            "2024-06-01 08:00:00",
            "999999999999-06-01T08:00:00Z",
        ];
        let points: String = times
            .iter()
            .enumerate()
            .map(|(i, t)| format!("<trkpt lat=\"{}\" lon=\"{BASE_LON}\"><time>{t}</time></trkpt>", BASE_LAT + i as f64 * 0.001))
            .collect();
        format!("<gpx><trk><trkseg>{points}</trkseg></trk></gpx>")
    };
    let mut nul = b"<gpx><trk><trkseg><trkpt lat=\"47.6\" lon=\"1".to_vec();
    nul.push(0);
    nul.extend_from_slice(b"2.8\"/></trkseg></trk></gpx>");
    let mut utf16 = vec![0xFF, 0xFE];
    utf16.extend_from_slice(well_formed(3).as_bytes());
    vec![
        s("an empty file", ""),
        s("nothing but whitespace", "   \n\t  \n"),
        s("a lone BOM", "\u{FEFF}"),
        s("valid XML that is not GPX", "<html><body><p>Not a hike</p></body></html>"),
        s("a GPX root with nothing in it", "<gpx version=\"1.1\"></gpx>"),
        s("a GPX root that never closes", "<gpx version=\"1.1\"><trk><trkseg>"),
        s("an XML declaration and nothing else", "<?xml version=\"1.0\"?>"),
        s("a track segment with no points", "<gpx><trk><trkseg></trkseg></trk></gpx>"),
        s("a track point with no attributes", "<gpx><trk><trkseg><trkpt></trkpt><trkpt></trkpt></trkseg></trk></gpx>"),
        s("a closing tag with no opening tag", "<gpx><trk><trkseg></trkpt></trkseg></trk></gpx>"),
        s("an end tag for an ancestor still open", "<gpx><trk><trkseg><trkpt lat=\"47.6\" lon=\"12.8\"></gpx>"),
        s("elevations that are not numbers", &elevation_doc),
        s(
            "coordinates past the poles and the antimeridian",
            &coordinate_doc(&[
                ("91.0", "12.8"),
                ("-91.0", "12.8"),
                ("47.6", "181.0"),
                ("47.6", "-181.0"),
                ("86.0", "12.8"),
                ("-0.0", "-0.0"),
            ]),
        ),
        s(
            "coordinates that are not numbers",
            &coordinate_doc(&[("", "12.8"), ("north", "12.8"), ("47.6", ""), ("NaN", "12.8"), ("47.6", "Infinity"), ("47,6", "12,8")]),
        ),
        s("a point count of one", "<gpx><trk><trkseg><trkpt lat=\"47.6\" lon=\"12.8\"/></trkseg></trk></gpx>"),
        s("times in every shape an exporter writes", &time_doc),
        Sample {
            label: "bytes that are not text in any encoding".into(),
            bytes: vec![0xFF, 0xFE, 0x00, 0x00, 0xC0, 0x80, 0xED, 0xA0, 0x80, 0x41],
        },
        Sample { label: "a UTF-16 BOM on a UTF-8 document".into(), bytes: utf16 },
        Sample { label: "a NUL in the middle of a track point".into(), bytes: nul },
        s(
            "a billion laughs",
            "<!DOCTYPE l [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;\"><!ENTITY c \"&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;\">]><gpx><metadata><name>&c;</name></metadata></gpx>",
        ),
        s(
            "an external entity",
            "<!DOCTYPE gpx [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><gpx><metadata><name>&x;</name></metadata></gpx>",
        ),
    ]
}

fn assert_outcome(bytes: &[u8], label: &str) {
    match parse_bytes(bytes) {
        Ok(contents) => {
            for track in &contents.tracks {
                if let Some(complaint) = complaint_about(track) {
                    panic!("{label}: {complaint}");
                }
            }
        }
        // A typed refusal is a pass; the error must have a message for the reader.
        Err(error) => assert!(!error.to_string().is_empty(), "{label}: {error:?} has no message"),
    }
}

fn assert_contract(corpus: &[Sample]) {
    for sample in corpus {
        assert_outcome(&sample.bytes, &sample.label);
    }
}

const SEED: u64 = 0x0BAD_C0DE_F00D_BEEF;

#[test]
fn generated_corpus_holds_the_contract() {
    let corpus = generated(300, SEED);
    assert_eq!(corpus.len(), 300);
    assert_contract(&corpus);
}

#[test]
fn every_kind_of_damage_is_exercised_at_least_once() {
    let corpus = one_of_each(SEED);
    assert_eq!(corpus.len(), corruptions().len());
    assert_eq!(corpus.len(), 19, "the Swift corpus has nineteen corruptions");
    assert_contract(&corpus);
}

#[test]
fn named_corpus_holds_the_contract() {
    assert_contract(&named());
}

#[test]
fn damage_stacked_on_damage_still_holds_the_contract() {
    for offset in 0..4u64 {
        let seed = SEED.wrapping_add(offset.wrapping_mul(0x9E37_79B9));
        assert_contract(&generated(150, seed));
    }
}

#[test]
fn the_generator_is_reproducible() {
    let a = generated(40, 7);
    let b = generated(40, 7);
    assert!(a.iter().zip(&b).all(|(x, y)| x.bytes == y.bytes && x.label == y.label));
    assert!(generated(40, 8).iter().zip(&a).any(|(x, y)| x.bytes != y.bytes));
}

// MARK: shapes pinned by name (Swift: nonFiniteElevationsAreDropped and friends)

#[test]
fn a_height_that_is_not_a_number_never_becomes_one() {
    for spelling in NON_FINITE {
        let doc = format!(
            "<gpx><trk><trkseg><trkpt lat=\"47.6\" lon=\"12.8\"><ele>{spelling}</ele></trkpt><trkpt lat=\"47.7\" lon=\"12.9\"><ele>700</ele></trkpt></trkseg></trk></gpx>"
        );
        let contents = parse_bytes(doc.as_bytes()).unwrap();
        let track = &contents.tracks[0];
        assert_eq!(track.route.len(), 2, "a bad height must not cost the point its coordinate");
        assert_eq!(track.route[0].elevation, None, "{spelling} was kept as an elevation");
        assert_eq!(track.route[1].elevation, Some(700.0));
        let profile = openhikes_core::profile::RouteProfile::new(&track.route);
        assert_eq!(profile.elevation_range(), Some((700.0, 700.0)));
    }
}

#[test]
fn an_end_tag_with_nothing_open_never_unbalances_the_parser() {
    let mut documents = vec![
        "</trkpt>".to_owned(),
        "<gpx></trkpt></gpx>".to_owned(),
        "<gpx><trk><trkseg></trkpt></trkseg></trk></gpx>".to_owned(),
        "<gpx><trk><trkseg><trkpt lat=\"47.6\" lon=\"12.8\"/></trkpt></trkseg></trk></gpx>".to_owned(),
    ];
    documents.push("</gpx>".repeat(64));
    for d in documents {
        assert_outcome(d.as_bytes(), &d);
    }
}

#[test]
fn unprojectable_points_are_dropped_without_taking_the_route_with_them() {
    let doc = "<gpx><trk><trkseg><trkpt lat=\"91.0\" lon=\"12.8\"/><trkpt lat=\"47.6\" lon=\"12.8\"/><trkpt lat=\"47.6\" lon=\"181.0\"/><trkpt lat=\"47.7\" lon=\"12.9\"/><trkpt lat=\"NaN\" lon=\"12.8\"/></trkseg></trk></gpx>";
    let track = &parse_bytes(doc.as_bytes()).unwrap().tracks[0];
    assert_eq!(track.route.len(), 2);
    assert!(track.route.iter().all(|p| openhikes_core::mercator::is_representable(p.lat, p.lon)));
    assert!(track.distance_meters > 0.0);
}

#[test]
fn a_file_that_is_not_gpx_is_refused_for_the_reason_it_actually_failed() {
    assert_eq!(parse_bytes(b"<html><body><p>Not a hike</p></body></html>").unwrap_err(), GpxError::NoUsablePoints);
    assert_eq!(parse_bytes(b"this is a photograph, not a track").unwrap_err(), GpxError::Unreadable);
    assert_eq!(parse_bytes(b"").unwrap_err(), GpxError::Unreadable);
}

// MARK: the ceilings

fn limited(max_bytes: usize, max_points: usize) -> ParseOptions {
    let mut options = ParseOptions::new(common::NOW);
    options.limits = Limits { max_file_size_bytes: max_bytes, max_point_count: max_points, ..Limits::default() };
    options
}

#[test]
fn the_point_ceiling_is_inclusive_at_the_cap_and_refuses_the_next_one() {
    let cap = 50;
    let at_cap = parse(minimal_points(cap).as_bytes(), &limited(1 << 20, cap)).unwrap();
    assert_eq!(at_cap.tracks[0].route.len(), cap);
    assert_eq!(parse(minimal_points(cap + 1).as_bytes(), &limited(1 << 20, cap)).unwrap_err(), GpxError::TooLarge);
}

#[test]
fn the_byte_ceiling_is_inclusive_at_the_cap_and_refuses_the_next_one() {
    let doc = minimal_points(8);
    let size = doc.len();
    assert_eq!(parse(doc.as_bytes(), &limited(size, 1000)).unwrap().tracks[0].route.len(), 8);
    assert_eq!(parse(doc.as_bytes(), &limited(size - 1, 1000)).unwrap_err(), GpxError::TooLarge);
}

#[test]
fn a_truncated_document_past_the_point_cap_still_reports_the_cap() {
    let mut doc = minimal_points(40);
    doc.truncate(doc.len() - "</trkseg></trk></gpx>".len());
    assert_eq!(parse(doc.as_bytes(), &limited(1 << 20, 4)).unwrap_err(), GpxError::TooLarge);
}

#[test]
fn the_shipping_ceilings_are_the_ones_that_were_argued_for() {
    let limits = Limits::default();
    assert_eq!(limits.max_file_size_bytes, 32 * 1024 * 1024);
    assert_eq!(limits.max_point_count, 500_000);
}
