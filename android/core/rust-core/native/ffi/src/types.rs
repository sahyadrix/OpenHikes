//! Records that cross the boundary, and their conversions to and from the
//! core types. Plain data only: no behavior lives here.

use crate::error::to_u32;
use openhikes_core::RoutePoint;
use openhikes_core::elevation::ElevationSummary;
use openhikes_core::error::InputError;
use openhikes_core::follow::{Position, WatchTrailPoint};
use openhikes_core::geo::LatLon;
use openhikes_core::gpx::{self, ExportTrack, OsmElement, Photograph, Place, PlaceSymbol, Track};
use openhikes_core::graph::{Candidate, GraphEdge, GraphNode};
use openhikes_core::matching::{CurrentTrail, MatchAlternative, MatchLeg, MatchResult, RecordingPoint};
use openhikes_core::profile::{ElevationSample, NearestMatch};
use openhikes_core::stats::{RouteElevationSummary, RouteStatistics};

/// A position.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct Coordinate {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
}

impl From<LatLon> for Coordinate {
    fn from(c: LatLon) -> Self {
        Self { lat: c.lat, lon: c.lon }
    }
}

/// One track point (`RouteCoordinate`).
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct TrackPoint {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Metres above sea level.
    pub elevation: Option<f64>,
    /// Seconds since the Unix epoch.
    pub timestamp: Option<f64>,
    /// Position reasoned about rather than measured.
    pub inferred: bool,
    /// A pause arrives at this point.
    pub paused: bool,
    /// Core Motion judged the fix was not on foot.
    pub non_pedestrian: bool,
}

impl From<TrackPoint> for RoutePoint {
    fn from(p: TrackPoint) -> Self {
        Self {
            lat: p.lat,
            lon: p.lon,
            elevation: p.elevation,
            timestamp: p.timestamp,
            inferred: p.inferred,
            paused: p.paused,
            non_pedestrian: p.non_pedestrian,
        }
    }
}

impl From<RoutePoint> for TrackPoint {
    fn from(p: RoutePoint) -> Self {
        Self {
            lat: p.lat,
            lon: p.lon,
            elevation: p.elevation,
            timestamp: p.timestamp,
            inferred: p.inferred,
            paused: p.paused,
            non_pedestrian: p.non_pedestrian,
        }
    }
}

pub(crate) fn route_of(points: Vec<TrackPoint>) -> Vec<RoutePoint> {
    points.into_iter().map(RoutePoint::from).collect()
}

/// Lowest, highest, gained and lost height of a route.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ElevationFigures {
    /// Lowest height.
    pub low_meters: Option<f64>,
    /// Highest height.
    pub high_meters: Option<f64>,
    /// Metres climbed, when at least two heights exist.
    pub gain_meters: Option<f64>,
    /// Metres descended, when at least two heights exist.
    pub loss_meters: Option<f64>,
}

impl From<RouteElevationSummary> for ElevationFigures {
    fn from(s: RouteElevationSummary) -> Self {
        Self { low_meters: s.low_meters, high_meters: s.high_meters, gain_meters: s.gain_meters, loss_meters: s.loss_meters }
    }
}

impl From<ElevationSummary> for ElevationFigures {
    fn from(s: ElevationSummary) -> Self {
        Self { low_meters: s.minimum_meters, high_meters: s.maximum_meters, gain_meters: s.gain_meters, loss_meters: s.loss_meters }
    }
}

/// Everything derived from a route in one pass (`HikeRouteStatistics`).
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct RouteStats {
    /// Number of points.
    pub point_count: u32,
    /// First timestamp.
    pub start: Option<f64>,
    /// Last timestamp.
    pub end: Option<f64>,
    /// Seconds from first stamp to last, if the clock ran forward.
    pub duration: Option<f64>,
    /// Seconds of that spent moving.
    pub moving_duration: Option<f64>,
    /// Elevation figures.
    pub elevation: ElevationFigures,
    /// Timed distance over the whole clock.
    pub average_meters_per_second: Option<f64>,
    /// Timed distance over the moving clock.
    pub moving_average_meters_per_second: Option<f64>,
    /// Fastest sustained pace.
    pub max_meters_per_second: Option<f64>,
    /// Metres of the route that were inferred.
    pub inferred_meters: Option<f64>,
}

impl From<RouteStatistics> for RouteStats {
    fn from(s: RouteStatistics) -> Self {
        Self {
            point_count: to_u32(s.point_count),
            start: s.start,
            end: s.end,
            duration: s.duration,
            moving_duration: s.moving_duration,
            elevation: s.elevation.into(),
            average_meters_per_second: s.average_meters_per_second,
            moving_average_meters_per_second: s.moving_average_meters_per_second,
            max_meters_per_second: s.max_meters_per_second,
            inferred_meters: s.inferred_meters,
        }
    }
}

/// One point of an elevation profile.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ProfileSample {
    /// Metres from the start.
    pub distance_meters: f64,
    /// Height in metres.
    pub elevation: f64,
    /// A pause falls between this sample and the one plotted before it.
    pub resumes_after_pause: bool,
    /// How many route samples before this one stand at the same distance.
    pub repeat_index: u32,
}

impl From<ElevationSample> for ProfileSample {
    fn from(s: ElevationSample) -> Self {
        Self {
            distance_meters: s.distance_meters,
            elevation: s.elevation,
            resumes_after_pause: s.resumes_after_pause,
            repeat_index: to_u32(s.repeat_index),
        }
    }
}

/// Where a fix landed on a route.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct RouteMatch {
    /// Metres along the route.
    pub distance_along_route: f64,
    /// Metres between the fix and the route.
    pub off_route_meters: f64,
    /// Degrees north of the projected point.
    pub lat: f64,
    /// Degrees east of the projected point.
    pub lon: f64,
}

impl From<NearestMatch> for RouteMatch {
    fn from(m: NearestMatch) -> Self {
        Self {
            distance_along_route: m.distance_along_route,
            off_route_meters: m.off_route_meters,
            lat: m.coordinate.lat,
            lon: m.coordinate.lon,
        }
    }
}

/// A trail point sent to the watch tracker.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct TrailPoint {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Metres above sea level.
    pub elevation_meters: Option<f64>,
}

impl From<TrailPoint> for WatchTrailPoint {
    fn from(p: TrailPoint) -> Self {
        Self { lat: p.lat, lon: p.lon, elevation_meters: p.elevation_meters }
    }
}

/// Where along a trail somebody is standing.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct TrailPosition {
    /// Metres from the start of the trail.
    pub distance_along_route_meters: f64,
    /// Metres to the end.
    pub remaining_meters: f64,
    /// `0...1`.
    pub fraction_complete: f64,
    /// Metres between the fix and the trail.
    pub off_route_meters: f64,
    /// Height of the trail there.
    pub trail_elevation_meters: Option<f64>,
    /// Whether the fix is close enough to count as on the trail.
    pub is_on_trail: bool,
}

impl From<Position> for TrailPosition {
    fn from(p: Position) -> Self {
        Self {
            distance_along_route_meters: p.distance_along_route_meters,
            remaining_meters: p.remaining_meters,
            fraction_complete: p.fraction_complete,
            off_route_meters: p.off_route_meters,
            trail_elevation_meters: p.trail_elevation_meters,
            is_on_trail: p.is_on_trail,
        }
    }
}

// MARK: GPX

/// A photograph waypoint.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct GpxPhotograph {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Seconds since the Unix epoch.
    pub captured_at: f64,
}

/// The eight symbols a place can claim.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GpxPlaceSymbol {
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

impl From<PlaceSymbol> for GpxPlaceSymbol {
    fn from(s: PlaceSymbol) -> Self {
        match s {
            PlaceSymbol::Camp => Self::Camp,
            PlaceSymbol::Caution => Self::Caution,
            PlaceSymbol::Junction => Self::Junction,
            PlaceSymbol::Parking => Self::Parking,
            PlaceSymbol::Shelter => Self::Shelter,
            PlaceSymbol::Summit => Self::Summit,
            PlaceSymbol::Viewpoint => Self::Viewpoint,
            PlaceSymbol::Water => Self::Water,
        }
    }
}

impl From<GpxPlaceSymbol> for PlaceSymbol {
    fn from(s: GpxPlaceSymbol) -> Self {
        match s {
            GpxPlaceSymbol::Camp => Self::Camp,
            GpxPlaceSymbol::Caution => Self::Caution,
            GpxPlaceSymbol::Junction => Self::Junction,
            GpxPlaceSymbol::Parking => Self::Parking,
            GpxPlaceSymbol::Shelter => Self::Shelter,
            GpxPlaceSymbol::Summit => Self::Summit,
            GpxPlaceSymbol::Viewpoint => Self::Viewpoint,
            GpxPlaceSymbol::Water => Self::Water,
        }
    }
}

/// A named waypoint.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct GpxPlace {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Display name.
    pub name: String,
    /// Symbol, if it is one of the eight.
    pub symbol: Option<GpxPlaceSymbol>,
    /// Free-text note.
    pub note: String,
    /// `node`, `way` or `relation` when the waypoint's `<link>` names an OpenStreetMap element; written back as that link on export.
    pub osm_element_type: Option<String>,
    /// The element's number; `Some` exactly when `osm_element_type` is.
    pub osm_element_id: Option<i64>,
}

/// A track read from a GPX file.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct GpxTrack {
    /// Name.
    pub name: Option<String>,
    /// Description.
    pub description: Option<String>,
    /// Author.
    pub author: Option<String>,
    /// Keywords.
    pub keywords: Option<String>,
    /// First timestamp, seconds since the Unix epoch.
    pub start_time: Option<f64>,
    /// The line.
    pub route: Vec<TrackPoint>,
    /// Length of the line in metres.
    pub distance_meters: f64,
    /// Photograph waypoints that fall on this track.
    pub photographs: Vec<GpxPhotograph>,
    /// Place waypoints that fall on this track.
    pub places: Vec<GpxPlace>,
    /// For each place, the route index it sits closest to.
    pub place_offsets: Vec<u32>,
}

/// All tracks of one GPX file.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct GpxContents {
    /// The tracks, in file order.
    pub tracks: Vec<GpxTrack>,
    /// Waypoints that matched no track.
    pub unplaced_waypoints: u32,
}

/// A track to write as GPX.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct GpxExport {
    /// Name.
    pub name: String,
    /// Description.
    pub description: Option<String>,
    /// Author.
    pub author: Option<String>,
    /// Keywords.
    pub keywords: Option<String>,
    /// Recording date, seconds since the Unix epoch.
    pub date: f64,
    /// The line.
    pub route: Vec<TrackPoint>,
    /// Photograph waypoints.
    pub photographs: Vec<GpxPhotograph>,
    /// Place waypoints.
    pub places: Vec<GpxPlace>,
}

impl From<Photograph> for GpxPhotograph {
    fn from(p: Photograph) -> Self {
        Self { lat: p.lat, lon: p.lon, captured_at: p.captured_at }
    }
}

impl From<Place> for GpxPlace {
    fn from(p: Place) -> Self {
        let (osm_element_type, osm_element_id) = match p.osm {
            Some(osm) => (Some(osm.element_type), Some(osm.element_id)),
            None => (None, None),
        };
        Self { lat: p.lat, lon: p.lon, name: p.name, symbol: p.symbol.map(Into::into), note: p.note, osm_element_type, osm_element_id }
    }
}

impl From<Track> for GpxTrack {
    fn from(t: Track) -> Self {
        Self {
            name: t.name,
            description: t.description,
            author: t.author,
            keywords: t.keywords,
            start_time: t.start_time,
            route: t.route.into_iter().map(Into::into).collect(),
            distance_meters: t.distance_meters,
            photographs: t.photographs.into_iter().map(Into::into).collect(),
            places: t.places.into_iter().map(Into::into).collect(),
            place_offsets: t.place_offsets.into_iter().map(to_u32).collect(),
        }
    }
}

impl From<gpx::Contents> for GpxContents {
    fn from(c: gpx::Contents) -> Self {
        Self { tracks: c.tracks.into_iter().map(Into::into).collect(), unplaced_waypoints: to_u32(c.unplaced_waypoints) }
    }
}

/// The element a place names, or an error when its two fields disagree (a type without an id or the
/// reverse): half a provenance is not provenance, and the writer must not invent the other half.
fn osm_of(element_type: Option<String>, element_id: Option<i64>) -> Result<Option<OsmElement>, InputError> {
    match (element_type, element_id) {
        (Some(element_type), Some(element_id)) => Ok(Some(OsmElement { element_type, element_id })),
        (None, None) => Ok(None),
        _ => Err(InputError::InvalidParameter { field: "osm_element" }),
    }
}

impl TryFrom<GpxExport> for ExportTrack {
    type Error = InputError;

    fn try_from(t: GpxExport) -> Result<Self, InputError> {
        let places = t
            .places
            .into_iter()
            .map(|p| {
                Ok(Place {
                    lat: p.lat,
                    lon: p.lon,
                    name: p.name,
                    symbol: p.symbol.map(Into::into),
                    note: p.note,
                    osm: osm_of(p.osm_element_type, p.osm_element_id)?,
                })
            })
            .collect::<Result<Vec<_>, InputError>>()?;
        Ok(Self {
            name: t.name,
            description: t.description,
            author: t.author,
            keywords: t.keywords,
            date: t.date,
            route: route_of(t.route),
            photographs: t.photographs.into_iter().map(|p| Photograph { lat: p.lat, lon: p.lon, captured_at: p.captured_at }).collect(),
            places,
        })
    }
}

// MARK: graph and matching

/// A graph vertex.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct TrailNode {
    /// OSM node id.
    pub id: i64,
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
}

impl From<TrailNode> for GraphNode {
    fn from(n: TrailNode) -> Self {
        Self { id: n.id, lat: n.lat, lon: n.lon }
    }
}

/// A graph edge: one segment of an OSM way.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TrailEdge {
    /// OSM way id.
    pub way_id: i64,
    /// Position of the segment within the way.
    pub segment_index: i64,
    /// Node the edge starts at.
    pub from_node: i64,
    /// Node the edge ends at.
    pub to_node: i64,
    /// Length in metres.
    pub length_meters: f64,
    /// `name` tag.
    pub name: Option<String>,
    /// Name of the hiking route relation.
    pub hiking_route_name: Option<String>,
    /// `sac_scale` tag.
    pub sac_scale: Option<String>,
    /// `trail_visibility` tag.
    pub trail_visibility: Option<String>,
    /// `access` tag.
    pub access: Option<String>,
    /// `surface` tag.
    pub surface: Option<String>,
    /// `tracktype` tag.
    pub tracktype: Option<String>,
    /// `highway` tag.
    pub highway: Option<String>,
}

impl From<TrailEdge> for GraphEdge {
    fn from(e: TrailEdge) -> Self {
        Self {
            way_id: e.way_id,
            segment_index: e.segment_index,
            from_node: e.from_node,
            to_node: e.to_node,
            length_meters: e.length_meters,
            name: e.name,
            hiking_route_name: e.hiking_route_name,
            sac_scale: e.sac_scale,
            trail_visibility: e.trail_visibility,
            access: e.access,
            surface: e.surface,
            tracktype: e.tracktype,
            highway: e.highway,
        }
    }
}

impl From<&GraphEdge> for TrailEdge {
    fn from(e: &GraphEdge) -> Self {
        Self {
            way_id: e.way_id,
            segment_index: e.segment_index,
            from_node: e.from_node,
            to_node: e.to_node,
            length_meters: e.length_meters,
            name: e.name.clone(),
            hiking_route_name: e.hiking_route_name.clone(),
            sac_scale: e.sac_scale.clone(),
            trail_visibility: e.trail_visibility.clone(),
            access: e.access.clone(),
            surface: e.surface.clone(),
            tracktype: e.tracktype.clone(),
            highway: e.highway.clone(),
        }
    }
}

/// A fix projected onto one graph edge.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct EdgeCandidate {
    /// Index into the index's edge list.
    pub edge_index: u32,
    /// Degrees north of the nearest point on the edge.
    pub lat: f64,
    /// Degrees east of the nearest point on the edge.
    pub lon: f64,
    /// Metres from the edge's start node to that point.
    pub offset_meters: f64,
    /// Metres from the fix to that point.
    pub off_route_meters: f64,
}

impl From<Candidate> for EdgeCandidate {
    fn from(c: Candidate) -> Self {
        Self {
            edge_index: to_u32(c.edge_index),
            lat: c.lat,
            lon: c.lon,
            offset_meters: c.offset_meters,
            off_route_meters: c.off_route_meters,
        }
    }
}

/// One GPS fix of a recording (`RecordingPoint`).
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct Fix {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Seconds since the Unix epoch.
    pub timestamp: f64,
    /// Metres of horizontal uncertainty.
    pub horizontal_accuracy: f64,
    /// Metres above sea level.
    pub elevation: Option<f64>,
    /// Degrees from true north.
    pub course: Option<f64>,
    /// Metres per second.
    pub speed: Option<f64>,
    /// Bit set: resumed 1, widget 4, stationary 8, non-pedestrian 16, inferred 32, carried 64.
    pub flags: u32,
}

impl From<Fix> for RecordingPoint {
    fn from(f: Fix) -> Self {
        Self {
            lat: f.lat,
            lon: f.lon,
            timestamp: f.timestamp,
            horizontal_accuracy: f.horizontal_accuracy,
            elevation: f.elevation,
            course: f.course,
            speed: f.speed,
            flags: f.flags,
        }
    }
}

impl From<RecordingPoint> for Fix {
    fn from(f: RecordingPoint) -> Self {
        Self {
            lat: f.lat,
            lon: f.lon,
            timestamp: f.timestamp,
            horizontal_accuracy: f.horizontal_accuracy,
            elevation: f.elevation,
            course: f.course,
            speed: f.speed,
            flags: f.flags,
        }
    }
}

/// Distance a pedometer measured between fix `fix_index` and the fix before.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct GapDistance {
    /// Index of the later fix.
    pub fix_index: u32,
    /// Metres.
    pub meters: f64,
}

/// Another route an uncertain leg could have taken.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LegAlternative {
    /// Position among the leg's alternatives.
    pub id: u32,
    /// The geometry.
    pub points: Vec<Fix>,
    /// Route length in metres.
    pub distance_meters: f64,
    /// Trails the route runs along, sorted.
    pub trail_names: Vec<String>,
}

impl From<MatchAlternative> for LegAlternative {
    fn from(a: MatchAlternative) -> Self {
        Self {
            id: to_u32(a.id),
            points: a.points.into_iter().map(Into::into).collect(),
            distance_meters: a.distance_meters,
            trail_names: a.trail_names,
        }
    }
}

/// The stretch between two consecutive fixes.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TrailLeg {
    /// The leg spans fixes `index` and `index + 1`.
    pub index: u32,
    /// What the matcher drew.
    pub default_points: Vec<Fix>,
    /// The two recorded fixes.
    pub raw_points: Vec<Fix>,
    /// What else the leg could have been.
    pub alternatives: Vec<LegAlternative>,
    /// Trails the geometry runs along; empty if the matcher abstained.
    pub trail_names: Vec<String>,
    /// Whether the ground went unobserved.
    pub is_inferred: bool,
    /// Seconds without a fix across the leg, if inferred.
    pub unobserved_duration: Option<f64>,
    /// Whether the matcher found a mapped route across the leg.
    pub is_bridged: bool,
}

impl From<MatchLeg> for TrailLeg {
    fn from(l: MatchLeg) -> Self {
        Self {
            index: to_u32(l.index),
            default_points: l.default_points.into_iter().map(Into::into).collect(),
            raw_points: l.raw_points.into_iter().map(Into::into).collect(),
            alternatives: l.alternatives.into_iter().map(Into::into).collect(),
            trail_names: l.trail_names,
            is_inferred: l.is_inferred,
            unobserved_duration: l.unobserved_duration,
            is_bridged: l.is_bridged,
        }
    }
}

/// The trail under the hiker at the end of the window.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CurrentTrailInfo {
    /// Smallest trail name of the last leg.
    pub name: Option<String>,
    /// The edge the last fix was matched to.
    pub edge: TrailEdge,
}

impl From<CurrentTrail> for CurrentTrailInfo {
    fn from(c: CurrentTrail) -> Self {
        Self { name: c.name, edge: TrailEdge::from(&c.edge) }
    }
}

/// What matching a recording returns.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TrailMatch {
    /// The route, anchored to the trail where the matcher was confident.
    pub points: Vec<Fix>,
    /// The trail most confident legs run along.
    pub matched_trail_name: Option<String>,
    /// The trail at the end of the window, if the last leg was confident.
    pub current_trail: Option<CurrentTrailInfo>,
    /// One entry per consecutive pair of fixes.
    pub legs: Vec<TrailLeg>,
}

impl From<MatchResult> for TrailMatch {
    fn from(r: MatchResult) -> Self {
        Self {
            points: r.points.into_iter().map(Into::into).collect(),
            matched_trail_name: r.matched_trail_name,
            current_trail: r.current_trail.map(Into::into),
            legs: r.legs.into_iter().map(Into::into).collect(),
        }
    }
}
