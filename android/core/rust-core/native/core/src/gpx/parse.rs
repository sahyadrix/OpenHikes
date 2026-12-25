//! Streaming GPX reader: XML events into a [`ParsedDocument`], with the same
//! namespace, text-accumulator and nesting rules as the Swift `DocumentParser`.
//! Judgement (which points are usable, how tracks are grouped) lives in
//! [`super::assemble`].
//!
//! Hostile-input posture: bounded nesting depth, bounded point count (the
//! parse is abandoned the moment it is exceeded), no entity expansion beyond
//! the five predefined ones and numeric character references, no DOCTYPE
//! entity declarations, no allocation proportional to anything but the input.

use super::OsmElement;
use super::time::{parse_iso8601, plausible};
use crate::error::GpxError;
use quick_xml::XmlVersion;
use quick_xml::events::{BytesStart, Event};
use quick_xml::name::ResolveResult;
use quick_xml::reader::NsReader;
use std::collections::BTreeMap;

/// Deepest element nesting accepted (libxml2 refuses past 256 as well).
pub(super) const MAX_DEPTH: usize = 256;

#[derive(Debug, Clone, Default)]
pub(super) struct ParsedPoint {
    pub lat: Option<f64>,
    pub lon: Option<f64>,
    pub elevation: Option<f64>,
    pub time: Option<f64>,
    pub name: Option<String>,
    pub symbol: Option<String>,
    pub note: Option<String>,
    /// The OpenStreetMap element a waypoint's `<link href>` names (waypoints only).
    pub osm: Option<OsmElement>,
}

#[derive(Debug, Clone, Default)]
pub(super) struct ParsedSegment {
    pub container_index: usize,
    pub points: Vec<ParsedPoint>,
}

#[derive(Debug, Clone, Default)]
pub(super) struct ContainerEntry {
    pub name: Option<String>,
    pub description: Option<String>,
    pub comment: Option<String>,
}

#[derive(Debug, Clone, Default)]
pub(super) struct ContainerWords {
    pub entries: BTreeMap<usize, ContainerEntry>,
}

impl ContainerWords {
    pub fn of(&self, container: usize) -> ContainerEntry {
        self.entries.get(&container).cloned().unwrap_or_default()
    }
}

#[derive(Debug, Clone, Default)]
pub(super) struct FileWords {
    pub name: Option<String>,
    pub description: Option<String>,
    pub author: Option<String>,
    pub keywords: Option<String>,
    pub time: Option<f64>,
}

#[derive(Debug, Clone, Default)]
pub(super) struct FileWordSources {
    pub metadata: FileWords,
    pub root: FileWords,
    pub has_metadata: bool,
}

impl FileWordSources {
    pub fn chosen(&self) -> &FileWords {
        if self.has_metadata { &self.metadata } else { &self.root }
    }
}

#[derive(Debug, Clone, Default)]
pub(super) struct ParsedDocument {
    pub file_words: FileWordSources,
    pub track_words: ContainerWords,
    pub route_words: ContainerWords,
    pub track_segments: Vec<ParsedSegment>,
    pub route_segments: Vec<ParsedSegment>,
    pub waypoints: Vec<ParsedPoint>,
}

/// The GPX element names the parser distinguishes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum El {
    Gpx,
    Trk,
    Trkseg,
    Trkpt,
    Rte,
    Rtept,
    Wpt,
    Metadata,
    Author,
    Name,
    Desc,
    Cmt,
    Keywords,
    Ele,
    Time,
    Sym,
    Link,
    Other,
    Foreign,
}

impl El {
    fn from_local(name: &str) -> Self {
        match name {
            "gpx" => Self::Gpx,
            "trk" => Self::Trk,
            "trkseg" => Self::Trkseg,
            "trkpt" => Self::Trkpt,
            "rte" => Self::Rte,
            "rtept" => Self::Rtept,
            "wpt" => Self::Wpt,
            "metadata" => Self::Metadata,
            "author" => Self::Author,
            "name" => Self::Name,
            "desc" => Self::Desc,
            "cmt" => Self::Cmt,
            "keywords" => Self::Keywords,
            "ele" => Self::Ele,
            "time" => Self::Time,
            "sym" => Self::Sym,
            "link" => Self::Link,
            _ => Self::Other,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Kind {
    Track,
    Route,
    Waypoint,
}

struct Pending {
    kind: Kind,
    element: El,
    value: ParsedPoint,
}

struct Parser {
    now: f64,
    local_offset: i32,
    max_points: usize,
    path: Vec<El>,
    document_namespace: Option<String>,
    saw_root: bool,
    foreign_depth: usize,
    text: String,
    current_track: i64,
    current_route: i64,
    open_track_segment: bool,
    open_route_segment: bool,
    pending: Option<Pending>,
    parsed_points: usize,
    doc: ParsedDocument,
}

/// Parses `bytes` (already size-checked) into a document.
pub(super) fn parse_document(
    bytes: &[u8],
    max_points: usize,
    now_unix_seconds: f64,
    local_utc_offset_seconds: i32,
) -> Result<ParsedDocument, GpxError> {
    let bytes = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF][..]).unwrap_or(bytes);
    if bytes.is_empty() {
        return Err(GpxError::Unreadable);
    }
    let mut p = Parser {
        now: now_unix_seconds,
        local_offset: local_utc_offset_seconds,
        max_points,
        path: Vec::new(),
        document_namespace: None,
        saw_root: false,
        foreign_depth: 0,
        text: String::new(),
        current_track: -1,
        current_route: -1,
        open_track_segment: false,
        open_route_segment: false,
        pending: None,
        parsed_points: 0,
        doc: ParsedDocument::default(),
    };
    let mut reader = NsReader::from_reader(bytes);
    {
        let cfg = reader.config_mut();
        cfg.check_end_names = true;
        cfg.expand_empty_elements = true;
    }
    loop {
        let (ns, event) = reader.read_resolved_event().map_err(|_| GpxError::Unreadable)?;
        match event {
            Event::Start(e) => {
                let namespace = match ns {
                    ResolveResult::Bound(n) if !n.as_ref().is_empty() => Some(n.as_ref().to_owned()),
                    ResolveResult::Unknown(prefix) => Some(format!("?{prefix}")),
                    _ => None,
                };
                let local = e.local_name();
                p.start(&e, local.as_ref(), namespace)?;
            }
            Event::End(_) => p.end()?,
            Event::Text(t) => {
                let s = t.xml10_content();
                p.text.push_str(&s);
            }
            Event::CData(c) => {
                let s = c.xml10_content();
                p.text.push_str(&s);
            }
            Event::GeneralRef(r) => {
                if let Some(c) = r.resolve_char_ref().map_err(|_| GpxError::Unreadable)? {
                    p.text.push(c);
                } else {
                    let name = r.xml10_content();
                    let resolved = quick_xml::escape::resolve_predefined_entity(&name).ok_or(GpxError::Unreadable)?;
                    p.text.push_str(resolved);
                }
            }
            Event::DocType(d) => {
                // Internal entity declarations are where entity-expansion
                // bombs live; a GPX file has no reason to declare any.
                if d.as_ref().contains("<!ENTITY") {
                    return Err(GpxError::Unreadable);
                }
            }
            Event::Eof => break,
            Event::Comment(_) | Event::Decl(_) | Event::PI(_) | Event::Empty(_) => {}
        }
    }
    if !p.path.is_empty() || !p.saw_root {
        return Err(GpxError::Unreadable);
    }
    Ok(p.doc)
}

fn parse_f64(s: &str) -> Option<f64> {
    s.parse::<f64>().ok()
}

impl Parser {
    fn start(&mut self, e: &BytesStart<'_>, local: &str, namespace: Option<String>) -> Result<(), GpxError> {
        self.text.clear();
        if self.path.len() >= MAX_DEPTH {
            return Err(GpxError::Unreadable);
        }
        if self.path.is_empty() {
            if self.saw_root {
                // A second root element: not well-formed.
                return Err(GpxError::Unreadable);
            }
            self.saw_root = true;
            self.document_namespace = namespace.clone();
        }
        if self.foreign_depth > 0 || namespace != self.document_namespace {
            self.foreign_depth += 1;
            self.path.push(El::Foreign);
            return Ok(());
        }
        let el = El::from_local(local);
        self.path.push(el);
        match el {
            El::Trk => {
                self.current_track += 1;
                self.open_track_segment = false;
            }
            El::Trkseg => self.open_track_segment_now(),
            El::Metadata => self.doc.file_words.has_metadata = true,
            El::Rte => {
                self.current_route += 1;
                self.open_route_segment = false;
                self.open_route_segment_now();
            }
            El::Trkpt => {
                self.pending = Some(Pending { kind: Kind::Track, element: el, value: point_from(e)? });
            }
            El::Rtept => {
                self.pending = Some(Pending { kind: Kind::Route, element: el, value: point_from(e)? });
            }
            El::Wpt => {
                self.pending = Some(Pending { kind: Kind::Waypoint, element: el, value: point_from(e)? });
            }
            // A waypoint's own `<link>`; the element is already on `path`, so its parent is one back.
            El::Link => {
                let parent = self.parent();
                if let Some(pending) = self.pending.as_mut().filter(|p| p.kind == Kind::Waypoint && Some(p.element) == parent) {
                    if let Some(osm) = href_of(e)?.as_deref().and_then(OsmElement::from_href) {
                        pending.value.osm = Some(osm);
                    }
                }
            }
            _ => {}
        }
        Ok(())
    }

    fn end(&mut self) -> Result<(), GpxError> {
        if self.foreign_depth > 0 {
            self.foreign_depth -= 1;
            self.path.pop();
            self.text.clear();
            return Ok(());
        }
        let element = *self.path.last().ok_or(GpxError::Unreadable)?;
        let value = self.text.trim().to_owned();
        self.update_pending(element, &value);
        self.apply(&value, element);
        match element {
            El::Trkseg | El::Trk => self.open_track_segment = false,
            El::Rte => self.open_route_segment = false,
            _ => {}
        }
        self.path.pop();
        self.text.clear();
        if self.parsed_points > self.max_points {
            return Err(GpxError::TooLarge);
        }
        Ok(())
    }

    fn parent(&self) -> Option<El> {
        self.path.len().checked_sub(2).map(|i| self.path[i])
    }

    fn update_pending(&mut self, element: El, value: &str) {
        let parent = self.parent();
        let date = self.date(value);
        let Some(pending) = self.pending.as_mut() else { return };
        if parent != Some(pending.element) {
            return;
        }
        let is_wpt = pending.kind == Kind::Waypoint;
        match element {
            El::Ele => pending.value.elevation = parse_f64(value),
            El::Time => pending.value.time = date,
            El::Name if is_wpt => pending.value.name = Some(value.to_owned()),
            El::Sym if is_wpt => pending.value.symbol = Some(value.to_owned()),
            El::Desc if is_wpt => pending.value.note = Some(value.to_owned()),
            _ => {}
        }
    }

    fn date(&self, value: &str) -> Option<f64> {
        if value.is_empty() {
            return None;
        }
        plausible(parse_iso8601(value, self.local_offset), self.now)
    }

    fn is_direct_child_of(&self, parent: El) -> bool {
        self.parent() == Some(parent)
    }

    fn is_root_child(&self) -> bool {
        self.path.len() == 2 && self.is_direct_child_of(El::Gpx)
    }

    fn apply(&mut self, value: &str, element: El) {
        match element {
            El::Trkpt | El::Rtept | El::Wpt => self.finish_point(element),
            El::Name if self.is_metadata_author_child() => {
                self.doc.file_words.metadata.author = Some(value.to_owned());
            }
            El::Author if self.is_root_child() => {
                self.doc.file_words.root.author = Some(value.to_owned());
            }
            _ if self.is_root_child() => {
                let (now, off) = (self.now, self.local_offset);
                read_file_word(&mut self.doc.file_words.root, value, element, now, off);
            }
            _ if self.is_direct_child_of(El::Metadata) => {
                let (now, off) = (self.now, self.local_offset);
                read_file_word(&mut self.doc.file_words.metadata, value, element, now, off);
            }
            _ => self.apply_container_word(value, element),
        }
    }

    fn is_metadata_author_child(&self) -> bool {
        let n = self.path.len();
        n >= 3 && self.path[n - 2] == El::Author && self.path[n - 3] == El::Metadata
    }

    fn apply_container_word(&mut self, value: &str, element: El) {
        if !matches!(element, El::Name | El::Desc | El::Cmt) {
            return;
        }
        let set = |entry: &mut ContainerEntry| match element {
            El::Name => entry.name = Some(value.to_owned()),
            El::Desc => entry.description = Some(value.to_owned()),
            _ => entry.comment = Some(value.to_owned()),
        };
        if self.current_track >= 0 && self.is_direct_child_of(El::Trk) {
            set(self.doc.track_words.entries.entry(self.current_track as usize).or_default());
        } else if self.current_route >= 0 && self.is_direct_child_of(El::Rte) {
            set(self.doc.route_words.entries.entry(self.current_route as usize).or_default());
        }
    }

    fn open_track_segment_now(&mut self) {
        self.doc.track_segments.push(ParsedSegment { container_index: self.current_track.max(0) as usize, points: Vec::new() });
        self.open_track_segment = true;
    }

    fn open_route_segment_now(&mut self) {
        self.doc.route_segments.push(ParsedSegment { container_index: self.current_route.max(0) as usize, points: Vec::new() });
        self.open_route_segment = true;
    }

    fn finish_point(&mut self, element: El) {
        let Some(point) = self.pending.take_if(|p| p.element == element) else {
            return;
        };
        match point.kind {
            Kind::Track => {
                if !self.open_track_segment {
                    self.open_track_segment_now();
                }
                if let Some(seg) = self.doc.track_segments.last_mut() {
                    seg.points.push(point.value);
                }
            }
            Kind::Route => {
                if !self.open_route_segment {
                    self.open_route_segment_now();
                }
                if let Some(seg) = self.doc.route_segments.last_mut() {
                    seg.points.push(point.value);
                }
            }
            Kind::Waypoint => self.doc.waypoints.push(point.value),
        }
        self.parsed_points += 1;
    }
}

fn read_file_word(words: &mut FileWords, value: &str, element: El, now: f64, offset: i32) {
    match element {
        El::Name => words.name = Some(value.to_owned()),
        El::Desc => words.description = Some(value.to_owned()),
        El::Keywords => words.keywords = Some(value.to_owned()),
        El::Time => words.time = if value.is_empty() { None } else { plausible(parse_iso8601(value, offset), now) },
        _ => {}
    }
}

/// The unprefixed `href` attribute of `e`, as Swift reads `attributeDict["href"]`.
fn href_of(e: &BytesStart<'_>) -> Result<Option<String>, GpxError> {
    for attribute in e.attributes() {
        let attribute = attribute.map_err(|_| GpxError::Unreadable)?;
        if attribute.key.as_ref() == "href" {
            let value = attribute.normalized_value(XmlVersion::Implicit1_0).map_err(|_| GpxError::Unreadable)?;
            return Ok(Some(value.into_owned()));
        }
    }
    Ok(None)
}

fn point_from(e: &BytesStart<'_>) -> Result<ParsedPoint, GpxError> {
    let mut point = ParsedPoint::default();
    for attribute in e.attributes() {
        let attribute = attribute.map_err(|_| GpxError::Unreadable)?;
        // Swift reads `attributeDict["lat"]`: the unprefixed name only.
        let key = attribute.key.as_ref();
        if key != "lat" && key != "lon" {
            continue;
        }
        let value = attribute.normalized_value(XmlVersion::Implicit1_0).map_err(|_| GpxError::Unreadable)?;
        let parsed = parse_f64(&value);
        if key == "lat" {
            point.lat = parsed;
        } else {
            point.lon = parsed;
        }
    }
    Ok(point)
}
