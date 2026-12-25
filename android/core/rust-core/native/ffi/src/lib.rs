//! UniFFI surface of the OpenHikes geographic core.
//!
//! **Batch-only.** Every entry point takes a whole route, a whole fix stream
//! or a whole file and returns one result, so a hike of 50 000 points costs
//! one boundary crossing, not 50 000. Coordinates travel as one flat
//! `lat0, lon0, lat1, lon1, ...` list where only positions matter.
//!
//! **No hand-written `unsafe`.** `#![deny(unsafe_code)]` rejects it here. The
//! `unsafe extern "C"` entry points that UniFFI generates are the single
//! allowed exception, scoped to the macro expansions below (see
//! `docs/UNSAFE.md`).
//!
//! Objects ([`RouteProfileHandle`], [`WatchTrackerHandle`], [`TrailGraphIndex`])
//! hold the indexes that are worth building once and querying many times.

#![deny(unsafe_code)]

mod error;
mod types;

pub use error::CoreError;
pub use types::*;

use openhikes_core::follow::WatchRouteTracker;
use openhikes_core::geo::{self, LatLon};
use openhikes_core::gpx::{self as core_gpx, ExportTrack, ParseOptions};
use openhikes_core::graph::{GraphIndex, Network, TrailGraph};
use openhikes_core::matching::{self, RecordingPoint};
use openhikes_core::profile::RouteProfile;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, PoisonError};

uniffi::setup_scaffolding!();

fn pairs(flat: &[f64], field: &str) -> Result<Vec<LatLon>, CoreError> {
    if flat.len() % 2 != 0 {
        return Err(CoreError::LengthMismatch { field: field.to_owned() });
    }
    Ok(flat.chunks_exact(2).map(|p| LatLon::new(p[0], p[1])).collect())
}

fn courses_checked(count: usize, courses: &[Option<f64>]) -> Result<(), CoreError> {
    if !courses.is_empty() && courses.len() != count {
        return Err(CoreError::LengthMismatch { field: "courses".to_owned() });
    }
    Ok(())
}

// MARK: functions

/// Version of the core library, for diagnostics.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_owned()
}

/// Great-circle length in metres of each leg of a flat `lat, lon, ...` line:
/// `n` points give `n - 1` distances.
#[uniffi::export]
pub fn leg_distances(coordinates: Vec<f64>) -> Result<Vec<f64>, CoreError> {
    let line = pairs(&coordinates, "coordinates")?;
    Ok(line.windows(2).map(|w| geo::distance_meters(w[0], w[1])).collect())
}

/// Great-circle length in metres of a flat `lat, lon, ...` line.
#[uniffi::export]
pub fn path_length(coordinates: Vec<f64>) -> Result<f64, CoreError> {
    Ok(geo::length_meters(&pairs(&coordinates, "coordinates")?))
}

/// Indices of the points Ramer-Douglas-Peucker keeps (distance to the
/// segment, in metres).
#[uniffi::export]
pub fn simplify_rdp(coordinates: Vec<f64>, tolerance_meters: f64) -> Result<Vec<u32>, CoreError> {
    let line = pairs(&coordinates, "coordinates")?;
    let kept = openhikes_core::simplify::rdp_indices(&line, tolerance_meters)?;
    Ok(kept.into_iter().map(error::to_u32).collect())
}

/// Which of `count` points a line of at most `max_points` keeps (a fixed
/// stride; first and last always survive). A `count` past
/// [`openhikes_core::simplify::MAX_INDEX_COUNT`] (one million) is
/// [`CoreError::InputTooLarge`], so a caller cannot make the core allocate
/// gigabytes.
#[uniffi::export]
pub fn decimate(count: u32, max_points: i64) -> Result<Vec<u32>, CoreError> {
    let kept = openhikes_core::simplify::decimated_indices_checked(count as usize, max_points)?;
    Ok(kept.into_iter().map(error::to_u32).collect())
}

/// Checks a flat `lat, lon, ...` list: even length, finite, latitude within
/// ±90 and longitude within ±180.
#[uniffi::export]
pub fn validate_coordinates(coordinates: Vec<f64>) -> Result<(), CoreError> {
    Ok(geo::validate_coordinates(&coordinates)?)
}

/// As [`decimate`], keeping every index in `required` and counting it against
/// the budget.
#[uniffi::export]
pub fn decimate_keeping(count: u32, max_points: i64, required: Vec<u32>) -> Result<Vec<u32>, CoreError> {
    let required: Vec<usize> = required.into_iter().map(|i| i as usize).collect();
    let kept = openhikes_core::simplify::decimated_indices_keeping(count as usize, max_points, &required)?;
    Ok(kept.into_iter().map(error::to_u32).collect())
}

/// Web Mercator unit-square `x, y` for each flat `lat, lon` pair.
#[uniffi::export]
pub fn project_mercator(coordinates: Vec<f64>) -> Result<Vec<f64>, CoreError> {
    if coordinates.len() % 2 != 0 {
        return Err(CoreError::LengthMismatch { field: "coordinates".to_owned() });
    }
    Ok(openhikes_core::mercator::project_batch(&coordinates))
}

/// Distance, time, speed and elevation figures of a route in one pass.
#[uniffi::export]
pub fn route_statistics(route: Vec<TrackPoint>) -> RouteStats {
    openhikes_core::stats::route_statistics(&types::route_of(route)).into()
}

/// As [`route_statistics`], with a distance measured elsewhere (a pedometer).
#[uniffi::export]
pub fn route_statistics_with_distance(route: Vec<TrackPoint>, distance_meters: f64) -> RouteStats {
    openhikes_core::stats::route_statistics_with_distance(&types::route_of(route), distance_meters).into()
}

/// Gain, loss and extremes of a route's heights; pauses end runs.
#[uniffi::export]
pub fn summarize_elevation(route: Vec<TrackPoint>) -> ElevationFigures {
    openhikes_core::elevation::summarize(&types::route_of(route)).into()
}

/// The route with the height of every placeholder spike emptied.
#[uniffi::export]
pub fn despike_elevations(route: Vec<TrackPoint>) -> Vec<TrackPoint> {
    openhikes_core::elevation::despiked(&types::route_of(route)).into_iter().map(Into::into).collect()
}

/// Reads a GPX file. `now_unix_seconds` is the clock for the future-timestamp
/// check and `local_utc_offset_seconds` the zone for times without one; both
/// are explicit so the same bytes always give the same tracks.
#[uniffi::export]
pub fn parse_gpx(
    bytes: Vec<u8>,
    now_unix_seconds: f64,
    local_utc_offset_seconds: i32,
    photograph_name: String,
) -> Result<GpxContents, CoreError> {
    let mut options = ParseOptions::new(now_unix_seconds);
    options.local_utc_offset_seconds = local_utc_offset_seconds;
    options.photograph_name = photograph_name;
    Ok(core_gpx::parse(&bytes, &options)?.into())
}

/// Writes a track as GPX 1.1.
#[uniffi::export]
pub fn write_gpx(track: GpxExport, photograph_name: String) -> Result<String, CoreError> {
    let track = ExportTrack::try_from(track)?;
    Ok(core_gpx::write(&track, &photograph_name)?)
}

// MARK: route profile

/// A route indexed for repeated queries: distances, an elevation profile and
/// follow-the-trail matching.
#[derive(uniffi::Object)]
pub struct RouteProfileHandle {
    profile: RouteProfile,
}

#[uniffi::export]
impl RouteProfileHandle {
    /// Indexes `route`.
    #[uniffi::constructor]
    pub fn new(route: Vec<TrackPoint>) -> Arc<Self> {
        Arc::new(Self { profile: RouteProfile::new(&types::route_of(route)) })
    }

    /// Length of the walked part of the route.
    pub fn total_distance_meters(&self) -> f64 {
        self.profile.total_distance_meters()
    }

    /// Height figures of the route.
    pub fn elevation(&self) -> ElevationFigures {
        (*self.profile.elevation()).into()
    }

    /// The elevation profile, ready to plot (at most 500 samples).
    pub fn samples(&self) -> Vec<ProfileSample> {
        self.profile.samples().iter().copied().map(Into::into).collect()
    }

    /// Where along the route each distance falls; `None` for a distance
    /// that is NaN or the route has no length.
    pub fn coordinates_at(&self, distances: Vec<f64>) -> Vec<Option<Coordinate>> {
        self.profile.coordinates_at_distances(&distances).into_iter().map(|c| c.map(Into::into)).collect()
    }

    /// Climb and descent between two distances along the route.
    pub fn climb_between(&self, start_meters: f64, end_meters: f64) -> Option<ClimbFigures> {
        self.profile.climb(start_meters, end_meters).map(|(gain, loss)| ClimbFigures { gain_meters: gain, loss_meters: loss })
    }

    /// Matches a whole stream of fixes (flat `lat, lon, ...`), each against
    /// the previous match as continuity reference. `courses` is empty or one
    /// heading per fix.
    pub fn match_fixes(
        &self,
        coordinates: Vec<f64>,
        courses: Vec<Option<f64>>,
        initial_reference_meters: Option<f64>,
    ) -> Result<Vec<Option<RouteMatch>>, CoreError> {
        let fixes = pairs(&coordinates, "coordinates")?;
        courses_checked(fixes.len(), &courses)?;
        let matches = self.profile.match_batch(&fixes, &courses, initial_reference_meters)?;
        Ok(matches.into_iter().map(|m| m.map(Into::into)).collect())
    }
}

/// Climb and descent over part of a route.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ClimbFigures {
    /// Metres climbed.
    pub gain_meters: f64,
    /// Metres descended.
    pub loss_meters: f64,
}

// MARK: watch tracker

/// Where-along-the-trail tracker (the watch's follow mode).
#[derive(uniffi::Object)]
pub struct WatchTrackerHandle {
    tracker: Mutex<WatchRouteTracker>,
}

#[uniffi::export]
impl WatchTrackerHandle {
    /// Builds the tracker. `paused_legs` are the leg indices a pause opened.
    #[uniffi::constructor]
    pub fn new(points: Vec<TrailPoint>, paused_legs: Vec<u32>, total_distance_meters: f64) -> Arc<Self> {
        let points = points.into_iter().map(Into::into).collect();
        let paused: Vec<usize> = paused_legs.into_iter().map(|i| i as usize).collect();
        Arc::new(Self { tracker: Mutex::new(WatchRouteTracker::new(points, &paused, total_distance_meters)) })
    }

    /// Whether there is a line to match against.
    pub fn is_usable(&self) -> bool {
        self.tracker.lock().unwrap_or_else(PoisonError::into_inner).is_usable()
    }

    /// Forgets the last position, so the next fix is looked for along the whole trail.
    pub fn forget_position(&self) {
        self.tracker.lock().unwrap_or_else(PoisonError::into_inner).forget_position();
    }

    /// Matches a stream of fixes (flat `lat, lon, ...`) in order. `courses`
    /// is empty or one heading per fix.
    pub fn advance_batch(&self, coordinates: Vec<f64>, courses: Vec<Option<f64>>) -> Result<Vec<Option<TrailPosition>>, CoreError> {
        let fixes = pairs(&coordinates, "coordinates")?;
        courses_checked(fixes.len(), &courses)?;
        let mut tracker = self.tracker.lock().unwrap_or_else(PoisonError::into_inner);
        let positions = tracker.advance_batch(&fixes, &courses)?;
        Ok(positions.into_iter().map(|p| p.map(Into::into)).collect())
    }
}

// MARK: trail graph

/// A trail graph indexed for candidate lookup and map matching. Build once
/// per downloaded area and reuse across recordings.
#[derive(uniffi::Object)]
pub struct TrailGraphIndex {
    index: GraphIndex,
}

#[uniffi::export]
impl TrailGraphIndex {
    /// Indexes the trails of a graph (roads are left out).
    #[uniffi::constructor]
    pub fn new(nodes: Vec<TrailNode>, edges: Vec<TrailEdge>) -> Result<Arc<Self>, CoreError> {
        let graph = TrailGraph::new(nodes.into_iter().map(Into::into).collect(), edges.into_iter().map(Into::into).collect())?;
        Ok(Arc::new(Self { index: GraphIndex::new(&graph, Network::Trails) }))
    }

    /// How many trail edges the index holds.
    pub fn edge_count(&self) -> u32 {
        error::to_u32(self.index.edges().len())
    }

    /// For each fix (flat `lat, lon, ...`, with its horizontal accuracy) the
    /// up-to-eight closest edges, nearest first.
    pub fn nearest_edges(&self, coordinates: Vec<f64>, accuracies: Vec<f64>) -> Result<Vec<Vec<EdgeCandidate>>, CoreError> {
        let fixes = pairs(&coordinates, "coordinates")?;
        if accuracies.len() != fixes.len() {
            return Err(CoreError::LengthMismatch { field: "accuracies".to_owned() });
        }
        Ok(fixes
            .iter()
            .zip(&accuracies)
            .map(|(fix, &accuracy)| self.index.candidates(*fix, accuracy).into_iter().map(Into::into).collect())
            .collect())
    }

    /// Matches a whole recording onto the trails. `gap_distances` carries
    /// pedometer distances for legs with no fixes in them.
    pub fn match_recording(&self, fixes: Vec<Fix>, gap_distances: Vec<GapDistance>) -> Result<TrailMatch, CoreError> {
        let points: Vec<RecordingPoint> = fixes.into_iter().map(Into::into).collect();
        let gaps: BTreeMap<usize, f64> = gap_distances.into_iter().map(|g| (g.fix_index as usize, g.meters)).collect();
        Ok(matching::match_trace(&self.index, &points, &gaps)?.into())
    }
}
