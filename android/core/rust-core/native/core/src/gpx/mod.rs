//! GPX import and export: ports of Swift `GPXImport` (+ `Placeholders`,
//! `Waypoints`, `Time`, `Limits`, `Contents`), `GPXTrackSplit` and `GPXExport`.
//!
//! [`parse`] takes the whole file as bytes and returns every track at once, so
//! a 500 000-point file costs one FFI call, not 500 000.
//!
//! Not ported, by design: the app's `maximumPlaces` import policy (the caller spends it with
//! [`Track::place_offsets`]), Commons photograph credits (the Swift importer does not read them
//! either), and file naming. A waypoint's OSM `<link>` is read into [`Place::osm`].

mod export;
mod parse;
mod split;
mod text;
pub mod time;

pub use export::{escaped, formatted_longitude, write};
pub use split::{TOUCHED_OFF_ROUTE_METERS, TrackSplit};

use crate::elevation;
use crate::error::GpxError;
use crate::geo::{LatLon, distance_meters};
use crate::mercator;
use crate::route::{self, RoutePoint};
use parse::{ContainerWords, ParsedDocument, ParsedPoint, ParsedSegment};
use text::{CREDIT_CHARACTERS, KEYWORDS_CHARACTERS, NOTES_CHARACTERS, TITLE_CHARACTERS, bounded, bounded_or_empty, eq_fold, non_empty};

/// `GPXExport.photographSymbol`.
pub const PHOTOGRAPH_SYMBOL: &str = "Photo";
/// What a place is called when it has neither a name nor a symbol.
pub const PLACE_FALLBACK_NAME: &str = "Place";
/// `GPXImport.teleportDistanceMeters`.
pub const TELEPORT_DISTANCE_METERS: f64 = 100_000.0;
/// `GPXImport.teleportNeighborSpanMeters`.
pub const TELEPORT_NEIGHBOR_SPAN_METERS: f64 = 5000.0;

/// What one file may cost (`GPXImport.Limits.standard`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Limits {
    /// Largest accepted file.
    pub max_file_size_bytes: usize,
    /// Most `<trkpt>`/`<rtept>`/`<wpt>` elements in one file.
    pub max_point_count: usize,
    /// Most hikes one file may become.
    pub max_track_count: usize,
}

impl Default for Limits {
    fn default() -> Self {
        Self { max_file_size_bytes: 32 * 1024 * 1024, max_point_count: 500_000, max_track_count: 50 }
    }
}

/// Everything the Swift importer read from its environment, made explicit.
#[derive(Debug, Clone, PartialEq)]
pub struct ParseOptions {
    /// Size, point and track bounds.
    pub limits: Limits,
    /// "Now", for the future-timestamp plausibility check.
    pub now_unix_seconds: f64,
    /// Offset applied to a time with no zone designator (the device zone).
    pub local_utc_offset_seconds: i32,
    /// This device's word for a photograph waypoint (Swift
    /// `GPXExport.photographName`).
    pub photograph_name: String,
}

impl ParseOptions {
    /// Standard limits, the given clock, UTC for zoneless times and the
    /// English photograph label.
    #[must_use]
    pub fn new(now_unix_seconds: f64) -> Self {
        Self { limits: Limits::default(), now_unix_seconds, local_utc_offset_seconds: 0, photograph_name: PHOTOGRAPH_SYMBOL.to_owned() }
    }
}

/// One of the eight symbols a place can claim (`TrailPlaceSymbol`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum PlaceSymbol {
    /// `Camp`.
    Camp,
    /// `Caution`.
    Caution,
    /// `Junction`.
    Junction,
    /// `Parking`.
    Parking,
    /// `Shelter`.
    Shelter,
    /// `Summit`.
    Summit,
    /// `Viewpoint`.
    Viewpoint,
    /// `Water`.
    Water,
}

impl PlaceSymbol {
    /// Every symbol, in the Swift `allCases` order.
    pub const ALL: [PlaceSymbol; 8] =
        [Self::Camp, Self::Caution, Self::Junction, Self::Parking, Self::Shelter, Self::Summit, Self::Viewpoint, Self::Water];

    /// The `<sym>` text this app writes.
    #[must_use]
    pub const fn raw_value(self) -> &'static str {
        match self {
            Self::Camp => "Camp",
            Self::Caution => "Caution",
            Self::Junction => "Junction",
            Self::Parking => "Parking",
            Self::Shelter => "Shelter",
            Self::Summit => "Summit",
            Self::Viewpoint => "Viewpoint",
            Self::Water => "Water",
        }
    }

    /// `GPXImport.symbol(named:)`: a case-insensitive match.
    #[must_use]
    pub fn named(raw: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|s| eq_fold(s.raw_value(), raw))
    }
}

/// `GPXImport.isPhotograph(symbol:name:isTimed:photographName:)`.
///
/// The symbol decides first; the name only beside a time.
#[must_use]
pub fn is_photograph(symbol: Option<&str>, name: Option<&str>, is_timed: bool, photograph_name: &str) -> bool {
    let label = |l: &str| eq_fold(l, PHOTOGRAPH_SYMBOL) || eq_fold(l, photograph_name);
    if let Some(symbol) = symbol {
        if label(symbol) {
            return true;
        }
        if PlaceSymbol::named(symbol).is_some() {
            return false;
        }
    }
    match name {
        Some(name) if is_timed => label(name),
        _ => false,
    }
}

/// A `<wpt>` the file marked as a photograph.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Photograph {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Unix seconds. Required: a stand-in would sort it where it was not taken.
    pub captured_at: f64,
}

/// The OpenStreetMap element a place was exported from (`TrailPlaceOSM`, without its facts).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OsmElement {
    /// `node`, `way` or `relation`.
    pub element_type: String,
    /// The element's number, always positive.
    pub element_id: i64,
}

impl OsmElement {
    /// The element a place-page link names (`TrailPlaceOSM.init?(url:)`): `https://www.openstreetmap.org/node/123`.
    /// `None` for any other URL.
    #[must_use]
    pub fn from_href(href: &str) -> Option<Self> {
        let (_, rest) = href.split_once("://")?;
        let (authority, path) = rest.split_once('/')?;
        let host = authority.split(':').next()?;
        if host != "www.openstreetmap.org" && host != "openstreetmap.org" {
            return None;
        }
        let path = path.split(['?', '#']).next()?;
        let parts: Vec<&str> = path.split('/').filter(|s| !s.is_empty()).collect();
        let [element_type, id] = parts[..] else { return None };
        if !matches!(element_type, "node" | "way" | "relation") {
            return None;
        }
        let element_id: i64 = id.parse().ok()?;
        (element_id > 0).then(|| Self { element_type: element_type.to_owned(), element_id })
    }
}

/// A marked place (`TrailPlace`).
#[derive(Debug, Clone, PartialEq)]
pub struct Place {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Bounded to 128 characters; empty when the file gave none.
    pub name: String,
    /// One of the eight symbols, if the file named one.
    pub symbol: Option<PlaceSymbol>,
    /// Bounded to 4096 characters; empty when the file gave none.
    pub note: String,
    /// The OpenStreetMap element the waypoint's `<link>` names, if it names one.
    pub osm: Option<OsmElement>,
}

/// One track of a file.
#[derive(Debug, Clone, PartialEq)]
pub struct Track {
    /// Track name.
    pub name: Option<String>,
    /// Description, bounded to 4096 characters.
    pub description: Option<String>,
    /// Author, bounded to 64 characters.
    pub author: Option<String>,
    /// Keywords, bounded to 256 characters.
    pub keywords: Option<String>,
    /// First timestamped point (or, for a lone track with none, the file time).
    pub start_time: Option<f64>,
    /// The line, with each segment join marked `paused`.
    pub route: Vec<RoutePoint>,
    /// [`route::length_meters`] of `route`.
    pub distance_meters: f64,
    /// Photographs lying on this track.
    pub photographs: Vec<Photograph>,
    /// Places lying on this track, in file order.
    pub places: Vec<Place>,
    /// Where each of `places` stands among the file's places, rising.
    pub place_offsets: Vec<usize>,
}

/// What a file becomes.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct Contents {
    /// The tracks, in file order.
    pub tracks: Vec<Track>,
    /// Loose waypoints that lay on none of several tracks.
    pub unplaced_waypoints: usize,
}

impl Contents {
    /// The import policy of the app: a file whose longest track has fewer
    /// than two points is refused.
    ///
    /// # Errors
    /// [`GpxError::TooShort`].
    pub fn require_line(&self) -> Result<(), GpxError> {
        if self.tracks.iter().any(|t| t.route.len() >= 2) { Ok(()) } else { Err(GpxError::TooShort) }
    }
}

/// What the serializer needs (`GPXExport.Track`).
#[derive(Debug, Clone, PartialEq)]
pub struct ExportTrack {
    /// Track and metadata name.
    pub name: String,
    /// Optional description.
    pub description: Option<String>,
    /// Optional author.
    pub author: Option<String>,
    /// Optional keywords.
    pub keywords: Option<String>,
    /// Metadata `<time>`, Unix seconds.
    pub date: f64,
    /// The line; pauses become `<trkseg>` breaks.
    pub route: Vec<RoutePoint>,
    /// Photograph waypoints.
    pub photographs: Vec<Photograph>,
    /// Place waypoints.
    pub places: Vec<Place>,
}

/// Parses a GPX file into one track per `<trk>` (or `<rte>`) carrying usable
/// points, in file order.
///
/// A one-point file parses successfully; use [`Contents::require_line`] for
/// the app's refusal.
///
/// # Errors
/// [`GpxError::TooLarge`], [`GpxError::Unreadable`], [`GpxError::NoUsablePoints`].
pub fn parse(bytes: &[u8], options: &ParseOptions) -> Result<Contents, GpxError> {
    if bytes.len() > options.limits.max_file_size_bytes {
        return Err(GpxError::TooLarge);
    }
    let document =
        parse::parse_document(bytes, options.limits.max_point_count, options.now_unix_seconds, options.local_utc_offset_seconds)?;
    assemble(document, options)
}

#[derive(Debug, Clone, Copy)]
struct Pt {
    lat: f64,
    lon: f64,
    elevation: Option<f64>,
    time: Option<f64>,
}

impl Pt {
    fn at(&self) -> LatLon {
        LatLon::new(self.lat, self.lon)
    }
}

/// `GPXImport.point(_:)`: refused unless projectable; height validated.
fn point(w: &ParsedPoint) -> Option<Pt> {
    let (lat, lon) = (w.lat?, w.lon?);
    if !mercator::is_representable(lat, lon) {
        return None;
    }
    Some(Pt { lat, lon, elevation: elevation::validated(w.elevation), time: w.time })
}

fn dropping_placeholders(points: Vec<Pt>, is_recorded_track: bool) -> Vec<Pt> {
    let located: Vec<Pt> = points.into_iter().filter(|p| p.lat != 0.0 || p.lon != 0.0).collect();
    let fixed = if is_recorded_track && located.len() > 2 {
        let mut kept = Vec::with_capacity(located.len());
        kept.push(located[0]);
        for w in located.windows(3) {
            let isolated = distance_meters(w[0].at(), w[1].at()) > TELEPORT_DISTANCE_METERS
                && distance_meters(w[1].at(), w[2].at()) > TELEPORT_DISTANCE_METERS
                && distance_meters(w[0].at(), w[2].at()) < TELEPORT_NEIGHBOR_SPAN_METERS;
            if !isolated {
                kept.push(w[1]);
            }
        }
        kept.push(located[located.len() - 1]);
        kept
    } else {
        located
    };
    dropping_placeholder_heights(fixed)
}

fn dropping_placeholder_heights(mut points: Vec<Pt>) -> Vec<Pt> {
    let samples: Vec<(LatLon, Option<f64>)> = points.iter().map(|p| (p.at(), p.elevation)).collect();
    for index in elevation::spikes(&samples) {
        points[index].elevation = None;
    }
    points
}

fn route_of(segments: &[Vec<Pt>]) -> Vec<RoutePoint> {
    let mut route = Vec::with_capacity(segments.iter().map(Vec::len).sum());
    for (offset, segment) in segments.iter().enumerate() {
        for (index, p) in segment.iter().enumerate() {
            route.push(RoutePoint {
                lat: p.lat,
                lon: p.lon,
                elevation: p.elevation,
                timestamp: p.time,
                // The mark belongs to the point a segment opens with.
                paused: offset > 0 && index == 0,
                ..RoutePoint::default()
            });
        }
    }
    route
}

fn first_stamp(segments: &[Vec<Pt>]) -> Option<f64> {
    segments.iter().flatten().find_map(|p| p.time)
}

struct Container {
    index: usize,
    segments: Vec<Vec<Pt>>,
}

fn is_line(segments: &[Vec<Pt>]) -> bool {
    segments.iter().map(Vec::len).sum::<usize>() >= 2
}

fn assemble(document: ParsedDocument, options: &ParseOptions) -> Result<Contents, GpxError> {
    let has_track_points = document.track_segments.iter().any(|s| !s.points.is_empty());
    let has_geometry_of_its_own = has_track_points || document.route_segments.iter().any(|s| !s.points.is_empty());
    let ParsedDocument { file_words, track_words, route_words, track_segments, route_segments, waypoints } = document;
    let (source, words): (Vec<ParsedSegment>, ContainerWords) = if has_track_points {
        (track_segments, track_words)
    } else if has_geometry_of_its_own {
        (route_segments, route_words)
    } else {
        // Waypoints are loose children of `<gpx>`: the file is their container.
        (vec![ParsedSegment { container_index: 0, points: waypoints.clone() }], track_words)
    };

    // Segments that survive, grouped by consecutive container index.
    let mut grouped: Vec<Container> = Vec::new();
    for segment in source {
        let points: Vec<Pt> = segment.points.iter().filter_map(point).collect();
        let points = dropping_placeholders(points, has_track_points);
        if points.is_empty() {
            continue;
        }
        match grouped.last_mut() {
            Some(last) if last.index == segment.container_index => last.segments.push(points),
            _ => grouped.push(Container { index: segment.container_index, segments: vec![points] }),
        }
    }
    if grouped.is_empty() {
        return Err(GpxError::NoUsablePoints);
    }
    if grouped.iter().any(|c| is_line(&c.segments)) {
        grouped.retain(|c| is_line(&c.segments));
    }
    if grouped.len() > options.limits.max_track_count {
        return Err(GpxError::TooLarge);
    }

    let chosen = file_words.chosen();
    let photograph_name = options.photograph_name.as_str();
    let place_of = |w: &ParsedPoint| -> Option<Place> {
        if is_photograph(w.symbol.as_deref(), w.name.as_deref(), w.time.is_some(), photograph_name) {
            return None;
        }
        let p = point(w)?;
        Some(Place {
            lat: p.lat,
            lon: p.lon,
            name: bounded_or_empty(w.name.as_deref(), TITLE_CHARACTERS),
            symbol: w.symbol.as_deref().and_then(PlaceSymbol::named),
            note: bounded_or_empty(w.note.as_deref(), NOTES_CHARACTERS),
            osm: w.osm.clone(),
        })
    };
    let photograph_of = |w: &ParsedPoint| -> Option<Photograph> {
        if !is_photograph(w.symbol.as_deref(), w.name.as_deref(), w.time.is_some(), photograph_name) {
            return None;
        }
        let p = point(w)?;
        Some(Photograph { lat: p.lat, lon: p.lon, captured_at: p.time? })
    };

    if grouped.len() == 1 {
        let only = grouped.remove(0);
        let own = words.of(only.index);
        let route = route_of(&only.segments);
        let (photographs, places, place_offsets) = if has_geometry_of_its_own {
            let places: Vec<Place> = waypoints.iter().filter_map(place_of).collect();
            let offsets = (0..places.len()).collect();
            (waypoints.iter().filter_map(photograph_of).collect(), places, offsets)
        } else {
            (Vec::new(), Vec::new(), Vec::new())
        };
        return Ok(Contents {
            tracks: vec![Track {
                name: non_empty(own.name.as_deref()).or_else(|| non_empty(chosen.name.as_deref())),
                description: bounded(
                    non_empty(own.description.as_deref())
                        .or_else(|| non_empty(own.comment.as_deref()))
                        .or_else(|| non_empty(chosen.description.as_deref()))
                        .as_deref(),
                    NOTES_CHARACTERS,
                ),
                author: bounded(chosen.author.as_deref(), CREDIT_CHARACTERS),
                keywords: bounded(chosen.keywords.as_deref(), KEYWORDS_CHARACTERS),
                start_time: first_stamp(&only.segments).or(chosen.time),
                distance_meters: route::length_meters(&route),
                route,
                photographs,
                places,
                place_offsets,
            }],
            unplaced_waypoints: 0,
        });
    }

    let routes: Vec<Vec<RoutePoint>> = grouped.iter().map(|c| route_of(&c.segments)).collect();
    let places: Vec<(usize, Place)> = waypoints.iter().filter_map(place_of).enumerate().collect();
    let photographs: Vec<Photograph> = waypoints.iter().filter_map(photograph_of).collect();
    let (place_total, photograph_total) = (places.len(), photographs.len());
    let split = TrackSplit::new(&routes);
    let mut places_by_track = split.assign(places, |p| LatLon::new(p.1.lat, p.1.lon));
    let mut photographs_by_track = split.assign(photographs, |p| LatLon::new(p.lat, p.lon));
    let placed: usize = places_by_track.iter().map(Vec::len).sum::<usize>() + photographs_by_track.iter().map(Vec::len).sum::<usize>();

    let mut tracks = Vec::with_capacity(grouped.len());
    for (offset, (container, route)) in grouped.iter().zip(routes).enumerate() {
        let own = words.of(container.index);
        let (place_offsets, places): (Vec<usize>, Vec<Place>) = std::mem::take(&mut places_by_track[offset]).into_iter().unzip();
        tracks.push(Track {
            name: non_empty(own.name.as_deref()),
            description: bounded(
                non_empty(own.description.as_deref()).or_else(|| non_empty(own.comment.as_deref())).as_deref(),
                NOTES_CHARACTERS,
            ),
            author: bounded(chosen.author.as_deref(), CREDIT_CHARACTERS),
            keywords: bounded(chosen.keywords.as_deref(), KEYWORDS_CHARACTERS),
            start_time: first_stamp(&container.segments),
            distance_meters: route::length_meters(&route),
            route,
            photographs: std::mem::take(&mut photographs_by_track[offset]),
            places,
            place_offsets,
        });
    }
    Ok(Contents { tracks, unplaced_waypoints: place_total + photograph_total - placed })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::InputError;

    const NOW: f64 = 1_800_000_000.0;

    fn opts() -> ParseOptions {
        ParseOptions::new(NOW)
    }

    fn gpx(body: &str) -> Vec<u8> {
        format!("<?xml version=\"1.0\"?><gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">{body}</gpx>").into_bytes()
    }

    #[test]
    fn photograph_rule_matches_the_swift_suite() {
        let p = |s, n, t| is_photograph(s, n, t, "Photo");
        assert!(p(Some("Photo"), None, false));
        assert!(p(Some("photo"), Some("x"), false));
        // The symbol decides first: a spring called "Photo" is a place.
        assert!(!p(Some("Water"), Some("Photo"), true));
        assert!(!p(None, Some("Photo"), false));
        assert!(p(None, Some("Photo"), true));
        assert!(is_photograph(Some("Foto"), None, false, "Foto"));
    }

    #[test]
    fn symbol_lookup_is_case_insensitive() {
        assert_eq!(PlaceSymbol::named("vIEWPOINT"), Some(PlaceSymbol::Viewpoint));
        assert_eq!(PlaceSymbol::named("flag"), None);
    }

    #[test]
    fn simple_track_with_words_and_clock() {
        let bytes = gpx("<metadata><name>File</name><author><name>Ann</name></author><time>2024-06-12T08:00:00Z</time>\
             <keywords>alps</keywords></metadata>\
             <trk><name> Loop </name><desc>Nice</desc><trkseg>\
             <trkpt lat=\"47.0\" lon=\"11.0\"><ele>1000</ele><time>2024-06-12T08:30:00Z</time></trkpt>\
             <trkpt lat=\"47.001\" lon=\"11.0\"><ele>1010</ele><time>2024-06-12T08:31:00Z</time></trkpt>\
             </trkseg></trk>");
        let c = parse(&bytes, &opts()).unwrap();
        assert_eq!(c.tracks.len(), 1);
        let t = &c.tracks[0];
        assert_eq!(t.name.as_deref(), Some("Loop"));
        assert_eq!(t.description.as_deref(), Some("Nice"));
        assert_eq!(t.author.as_deref(), Some("Ann"));
        assert_eq!(t.keywords.as_deref(), Some("alps"));
        assert_eq!(t.route.len(), 2);
        assert_eq!(t.start_time, Some(1_718_181_000.0));
        assert!((t.distance_meters - 111.19).abs() < 0.1);
        assert!(c.require_line().is_ok());
    }

    #[test]
    fn segment_join_is_a_pause() {
        let bytes = gpx("<trk><trkseg><trkpt lat=\"47\" lon=\"11\"/><trkpt lat=\"47.001\" lon=\"11\"/></trkseg>\
             <trkseg><trkpt lat=\"47.5\" lon=\"11\"/><trkpt lat=\"47.501\" lon=\"11\"/></trkseg></trk>");
        let t = &parse(&bytes, &opts()).unwrap().tracks[0];
        assert_eq!(t.route.iter().map(|p| p.paused).collect::<Vec<_>>(), [false, false, true, false]);
        assert!((t.distance_meters - 2.0 * 111.19).abs() < 0.5);
    }

    #[test]
    fn waypoint_only_file_has_no_places_on_its_own_geometry() {
        let bytes = gpx("<wpt lat=\"47\" lon=\"11\"><name>A</name></wpt><wpt lat=\"47.01\" lon=\"11\"><name>B</name></wpt>");
        let t = &parse(&bytes, &opts()).unwrap().tracks[0];
        assert_eq!(t.route.len(), 2);
        assert!(t.places.is_empty() && t.photographs.is_empty());
    }

    #[test]
    fn route_is_used_when_there_is_no_track() {
        let bytes = gpx("<rte><name>R</name><rtept lat=\"47\" lon=\"11\"/><rtept lat=\"47.01\" lon=\"11\"/></rte>\
             <wpt lat=\"47\" lon=\"11\"><name>Hut</name><sym>shelter</sym><desc> warm </desc></wpt>");
        let t = &parse(&bytes, &opts()).unwrap().tracks[0];
        assert_eq!(t.name.as_deref(), Some("R"));
        assert_eq!(t.places.len(), 1);
        assert_eq!(t.places[0].symbol, Some(PlaceSymbol::Shelter));
        assert_eq!(t.places[0].note, "warm");
        assert_eq!(t.places[0].osm, None);
    }

    #[test]
    fn osm_links_are_read_the_way_the_swift_place_reads_them() {
        let osm = |t: &str, id: i64| Some(OsmElement { element_type: t.into(), element_id: id });
        assert_eq!(OsmElement::from_href("https://www.openstreetmap.org/node/123"), osm("node", 123));
        assert_eq!(OsmElement::from_href("http://openstreetmap.org/way/9876543210/"), osm("way", 9_876_543_210));
        assert_eq!(OsmElement::from_href("https://www.openstreetmap.org/relation/7?x=1#top"), osm("relation", 7));
        for refused in [
            "https://example.org/node/1",
            "https://www.openstreetmap.org/node",
            "https://www.openstreetmap.org/node/1/history",
            "https://www.openstreetmap.org/changeset/1",
            "https://www.openstreetmap.org/node/0",
            "https://www.openstreetmap.org/node/-5",
            "https://www.openstreetmap.org/node/abc",
            "https://www.openstreetmap.org",
            "www.openstreetmap.org/node/1",
        ] {
            assert_eq!(OsmElement::from_href(refused), None, "{refused}");
        }
    }

    #[test]
    fn a_waypoints_own_osm_link_becomes_its_place_provenance() {
        let bytes = gpx("<trk><trkseg><trkpt lat=\"47\" lon=\"11\"/><trkpt lat=\"47.01\" lon=\"11\"/></trkseg></trk>\
             <wpt lat=\"47.001\" lon=\"11\"><name>Hut</name><link href=\"https://www.openstreetmap.org/way/42\"><text>OSM</text></link></wpt>\
             <wpt lat=\"47.002\" lon=\"11\"><name>Other link</name><link href=\"https://example.org/\"/></wpt>\
             <wpt lat=\"47.003\" lon=\"11\"><name>No link</name></wpt>");
        let t = &parse(&bytes, &opts()).unwrap().tracks[0];
        let osm: Vec<_> = t.places.iter().map(|p| p.osm.clone()).collect();
        assert_eq!(osm, [Some(OsmElement { element_type: "way".into(), element_id: 42 }), None, None]);
    }

    #[test]
    fn an_osm_link_outside_a_waypoint_is_not_provenance() {
        let bytes = gpx("<metadata><link href=\"https://www.openstreetmap.org/node/1\"/></metadata>\
             <trk><link href=\"https://www.openstreetmap.org/node/2\"/><trkseg>\
             <trkpt lat=\"47\" lon=\"11\"><link href=\"https://www.openstreetmap.org/node/3\"/></trkpt>\
             <trkpt lat=\"47.01\" lon=\"11\"/></trkseg></trk>\
             <wpt lat=\"47.001\" lon=\"11\"><name>Plain</name></wpt>");
        let t = &parse(&bytes, &opts()).unwrap().tracks[0];
        assert_eq!(t.places.len(), 1);
        assert_eq!(t.places[0].osm, None);
    }

    #[test]
    fn place_offsets_are_the_file_order_of_the_places() {
        let bytes = gpx("<trk><name>A</name><trkseg><trkpt lat=\"47\" lon=\"11\"/><trkpt lat=\"47.01\" lon=\"11\"/></trkseg></trk>\
             <trk><name>B</name><trkseg><trkpt lat=\"48\" lon=\"11\"/><trkpt lat=\"48.01\" lon=\"11\"/></trkseg></trk>\
             <wpt lat=\"48.005\" lon=\"11\"><name>on B first</name></wpt>\
             <wpt lat=\"47.005\" lon=\"11\"><name>on A</name></wpt>\
             <wpt lat=\"48.006\" lon=\"11\"><name>on B second</name></wpt>");
        let c = parse(&bytes, &opts()).unwrap();
        assert_eq!(c.tracks[0].place_offsets, [1]);
        assert_eq!(c.tracks[1].place_offsets, [0, 2]);
    }

    #[test]
    fn placeholders_and_teleports_are_dropped() {
        let bytes = gpx("<trk><trkseg>\
             <trkpt lat=\"47.000\" lon=\"11\"/><trkpt lat=\"0\" lon=\"0\"/>\
             <trkpt lat=\"47.001\" lon=\"11\"/><trkpt lat=\"10\" lon=\"11\"/>\
             <trkpt lat=\"47.002\" lon=\"11\"/><trkpt lat=\"47.003\" lon=\"11\"/></trkseg></trk>");
        let t = &parse(&bytes, &opts()).unwrap().tracks[0];
        assert_eq!(t.route.len(), 4);
    }

    #[test]
    fn height_spike_is_emptied_but_the_point_stays() {
        let pt = |lat: f64, e: f64| format!("<trkpt lat=\"{lat}\" lon=\"11\"><ele>{e}</ele></trkpt>");
        let bytes = gpx(&format!("<trk><trkseg>{}{}{}</trkseg></trk>", pt(47.0, 1000.0), pt(47.0001, 0.0), pt(47.0002, 1000.0)));
        let t = &parse(&bytes, &opts()).unwrap().tracks[0];
        assert_eq!(t.route.len(), 3);
        assert_eq!(t.route[1].elevation, None);
        assert_eq!(t.route[0].elevation, Some(1000.0));
    }

    #[test]
    fn multi_track_file_shares_waypoints_by_proximity() {
        let bytes = gpx("<trk><name>Day 1</name><trkseg><trkpt lat=\"47\" lon=\"11\"/><trkpt lat=\"47\" lon=\"11.01\"/></trkseg></trk>\
             <trk><name>Day 2</name><trkseg><trkpt lat=\"48\" lon=\"11\"/><trkpt lat=\"48\" lon=\"11.01\"/></trkseg></trk>\
             <wpt lat=\"48.0001\" lon=\"11.005\"><name>Hut</name></wpt>\
             <wpt lat=\"50\" lon=\"11\"><name>Lost</name></wpt>");
        let c = parse(&bytes, &opts()).unwrap();
        assert_eq!(c.tracks.len(), 2);
        assert_eq!(c.tracks[0].name.as_deref(), Some("Day 1"));
        assert!(c.tracks[0].places.is_empty());
        assert_eq!(c.tracks[1].places[0].name, "Hut");
        assert_eq!(c.tracks[1].place_offsets, [0]);
        assert_eq!(c.unplaced_waypoints, 1);
    }

    #[test]
    fn stray_one_point_track_beside_a_real_one_is_left_out() {
        let bytes = gpx("<trk><trkseg><trkpt lat=\"47\" lon=\"11\"/></trkseg></trk>\
             <trk><trkseg><trkpt lat=\"48\" lon=\"11\"/><trkpt lat=\"48.001\" lon=\"11\"/></trkseg></trk>");
        assert_eq!(parse(&bytes, &opts()).unwrap().tracks.len(), 1);
    }

    #[test]
    fn a_single_point_parses_but_is_too_short() {
        let c = parse(&gpx("<trk><trkseg><trkpt lat=\"47\" lon=\"11\"/></trkseg></trk>"), &opts()).unwrap();
        assert_eq!(c.require_line(), Err(GpxError::TooShort));
    }

    #[test]
    fn typed_failures() {
        assert_eq!(parse(b"", &opts()), Err(GpxError::Unreadable));
        assert_eq!(parse(b"<gpx", &opts()), Err(GpxError::Unreadable));
        assert_eq!(parse(&gpx(""), &opts()), Err(GpxError::NoUsablePoints));
        assert_eq!(parse(&gpx("<trk><trkseg><trkpt lat=\"95\" lon=\"11\"/></trkseg></trk>"), &opts()), Err(GpxError::NoUsablePoints));
        let mut tight = opts();
        tight.limits.max_file_size_bytes = 10;
        assert_eq!(parse(&gpx(""), &tight), Err(GpxError::TooLarge));
        let mut few = opts();
        few.limits.max_point_count = 1;
        let two = gpx("<trk><trkseg><trkpt lat=\"47\" lon=\"11\"/><trkpt lat=\"47.1\" lon=\"11\"/></trkseg></trk>");
        assert_eq!(parse(&two, &few), Err(GpxError::TooLarge));
        let mut one_track = opts();
        one_track.limits.max_track_count = 1;
        let t = "<trk><trkseg><trkpt lat=\"47\" lon=\"11\"/><trkpt lat=\"47.1\" lon=\"11\"/></trkseg></trk>";
        assert_eq!(parse(&gpx(&format!("{t}{t}")), &one_track), Err(GpxError::TooLarge));
    }

    #[test]
    fn foreign_namespace_elements_are_ignored() {
        let bytes = "<gpx xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:x=\"urn:x\"><trk><trkseg>\
             <trkpt lat=\"47\" lon=\"11\"><extensions><x:trkpt lat=\"1\" lon=\"1\"/></extensions></trkpt>\
             <trkpt lat=\"47.001\" lon=\"11\"/></trkseg></trk></gpx>";
        assert_eq!(parse(bytes.as_bytes(), &opts()).unwrap().tracks[0].route.len(), 2);
    }

    #[test]
    fn entity_declarations_are_refused() {
        let bytes = b"<?xml version=\"1.0\"?><!DOCTYPE gpx [<!ENTITY a \"aaaa\">]><gpx/>";
        assert_eq!(parse(bytes, &opts()), Err(GpxError::Unreadable));
    }

    #[test]
    fn export_then_import_round_trips() {
        let route: Vec<RoutePoint> = (0..5)
            .map(|i| RoutePoint {
                lat: 47.0 + f64::from(i) * 0.001,
                lon: 11.0,
                elevation: Some(1000.0 + f64::from(i)),
                timestamp: Some(1_718_181_000.0 + f64::from(i) * 10.0),
                paused: i == 3,
                ..RoutePoint::default()
            })
            .collect();
        let track = ExportTrack {
            name: "Loop & <more>".into(),
            description: Some("d".into()),
            author: Some("A".into()),
            keywords: None,
            date: 1_718_181_000.0,
            route: route.clone(),
            photographs: vec![Photograph { lat: 47.0005, lon: 11.0, captured_at: 1_718_181_005.0 }],
            places: vec![Place {
                lat: 47.0015,
                lon: 11.0,
                name: String::new(),
                symbol: Some(PlaceSymbol::Water),
                note: "cold".into(),
                osm: None,
            }],
        };
        let xml = write(&track, "Photo").unwrap();
        let back = &parse(xml.as_bytes(), &opts()).unwrap().tracks[0];
        assert_eq!(back.name.as_deref(), Some("Loop & <more>"));
        assert_eq!(back.route.len(), 5);
        assert!(back.route[3].paused);
        assert_eq!(back.photographs.len(), 1);
        assert_eq!(back.places.len(), 1);
        // The displayed name an exporter wrote for an unnamed place.
        assert_eq!(back.places[0].name, "Water");
        assert_eq!(back.places[0].symbol, Some(PlaceSymbol::Water));
        assert_eq!(back.start_time, Some(1_718_181_000.0));
    }
    fn track_with_places(places: Vec<Place>) -> ExportTrack {
        ExportTrack {
            name: "N".into(),
            description: None,
            author: None,
            keywords: None,
            date: 1_718_181_000.0,
            route: vec![RoutePoint::at(47.0, 11.0), RoutePoint::at(47.01, 11.0)],
            photographs: vec![],
            places,
        }
    }

    fn place(name: &str, osm: Option<OsmElement>) -> Place {
        Place { lat: 47.001, lon: 11.0, name: name.into(), symbol: Some(PlaceSymbol::Summit), note: "n".into(), osm }
    }

    fn element(element_type: &str, element_id: i64) -> Option<OsmElement> {
        Some(OsmElement { element_type: element_type.into(), element_id })
    }

    #[test]
    fn an_osm_element_is_written_as_its_place_page_link_between_desc_and_sym() {
        let xml = write(&track_with_places(vec![place("Hut", element("way", 9_876_543_210))]), "Photo").unwrap();
        assert!(
            xml.contains("    <desc>n</desc>\n    <link href=\"https://www.openstreetmap.org/way/9876543210\"/>\n    <sym>Summit</sym>\n"),
            "{xml}"
        );
    }

    #[test]
    fn a_place_without_provenance_gets_no_link() {
        let xml = write(&track_with_places(vec![place("Hut", None)]), "Photo").unwrap();
        assert!(!xml.contains("<link"), "{xml}");
    }

    #[test]
    fn osm_provenance_survives_export_then_import_and_keeps_waypoint_order() {
        let places = vec![place("A", element("node", 1)), place("B", None), place("C", element("relation", 77))];
        let xml = write(&track_with_places(places), "Photo").unwrap();
        let back = &parse(xml.as_bytes(), &opts()).unwrap().tracks[0];
        let names: Vec<_> = back.places.iter().map(|p| p.name.as_str()).collect();
        assert_eq!(names, ["A", "B", "C"]);
        let osm: Vec<_> = back.places.iter().map(|p| p.osm.clone()).collect();
        assert_eq!(osm, [element("node", 1), None, element("relation", 77)]);
    }

    #[test]
    fn an_invalid_osm_element_is_refused_not_repaired() {
        for (element_type, id) in [("node", 0), ("node", -3), ("way\"><x/>", 5), ("Node", 5), ("", 5), ("area", 5)] {
            let err = write(&track_with_places(vec![place("Hut", element(element_type, id))]), "Photo");
            assert_eq!(err, Err(InputError::InvalidParameter { field: "osm_element" }), "{element_type} {id}");
        }
    }

    #[test]
    fn export_rejects_non_finite_input() {
        let mut t = ExportTrack {
            name: "x".into(),
            description: None,
            author: None,
            keywords: None,
            date: 1_718_181_000.0,
            route: vec![RoutePoint::at(f64::NAN, 1.0)],
            photographs: vec![],
            places: vec![],
        };
        assert!(write(&t, "Photo").is_err());
        t.route = vec![RoutePoint::at(1.0, 1.0)];
        t.date = f64::INFINITY;
        assert!(write(&t, "Photo").is_err());
    }

    #[test]
    fn export_has_the_documented_shape() {
        let t = ExportTrack {
            name: "N".into(),
            description: None,
            author: None,
            keywords: None,
            date: 1_718_181_015.25,
            route: vec![
                RoutePoint::at(47.0, 11.0),
                RoutePoint { elevation: Some(1000.456), timestamp: Some(1_718_181_015.25), ..RoutePoint::at(47.1, 11.1) },
            ],
            photographs: vec![],
            places: vec![],
        };
        let xml = write(&t, "Photo").unwrap();
        assert!(xml.starts_with("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"OpenHikes\""));
        assert!(xml.contains("    <time>2024-06-12T08:30:15.250Z</time>\n"));
        assert!(xml.contains("      <trkpt lat=\"47.0000000\" lon=\"11.0000000\"/>\n"));
        assert!(xml.contains("        <ele>1000.46</ele>\n"));
        assert!(xml.ends_with("    </trkseg>\n  </trk>\n</gpx>\n"));
    }
}
