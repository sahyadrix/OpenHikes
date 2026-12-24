//! Which of a multi-track file's tracks each loose waypoint belongs to: a port
//! of Swift `GPXTrackSplit`.
//!
//! A waypoint belongs to the track whose *walked* ground it lies on (within
//! [`TOUCHED_OFF_ROUTE_METERS`]); the nearest wins, the first on a tie; one on
//! no track is dropped. The leg joining two `<trkseg>`s is a pause, which is
//! not trail.

use crate::geo::{LatLon, cos, distance_meters, normalized_longitude_delta, project, swift_min};
use crate::route::RoutePoint;
use crate::trail_runs::TrailRuns;
use core::f64::consts::PI;

/// `TrailPlaceAnchor.touchedOffRouteMeters`.
pub const TOUCHED_OFF_ROUTE_METERS: f64 = 50.0;
const PIECES_PER_BLOCK: usize = 64;
/// A little under a degree of latitude's length, so the margin it yields is a
/// little over the distance.
const METERS_PER_DEGREE: f64 = 110_000.0;

#[derive(Clone, Copy)]
struct Piece {
    start: LatLon,
    end: Option<LatLon>,
}

impl Piece {
    fn off_route_meters(&self, place: LatLon) -> f64 {
        match self.end {
            None => distance_meters(place, self.start),
            Some(end) => project(place, self.start, end).off_route_meters,
        }
    }
}

struct Block {
    pieces: Vec<Piece>,
    south: f64,
    north: f64,
    west: f64,
    east: f64,
    origin: f64,
}

impl Block {
    fn new(pieces: Vec<Piece>) -> Self {
        let origin = pieces.first().map_or(0.0, |p| p.start.lon);
        let (mut south, mut north) = (f64::INFINITY, f64::NEG_INFINITY);
        let (mut west, mut east) = (0.0_f64, 0.0_f64);
        let mut longitude = 0.0;
        let mut previous = origin;
        for piece in &pieces {
            for point in [piece.start, piece.end.unwrap_or(piece.start)] {
                longitude += normalized_longitude_delta(point.lon - previous);
                previous = point.lon;
                south = south.min(point.lat);
                north = north.max(point.lat);
                west = west.min(longitude);
                east = east.max(longitude);
            }
        }
        Self { pieces, south, north, west, east, origin }
    }

    fn may_touch(&self, place: LatLon) -> bool {
        let margin = TOUCHED_OFF_ROUTE_METERS / METERS_PER_DEGREE;
        if !(place.lat >= self.south - margin && place.lat <= self.north + margin) {
            return false;
        }
        let longitude_margin = margin / cos(place.lat * PI / 180.0);
        if !(self.east - self.west + 2.0 * longitude_margin < 180.0) {
            return true;
        }
        let offset = normalized_longitude_delta(place.lon - self.origin);
        offset >= self.west - longitude_margin && offset <= self.east + longitude_margin
    }

    fn off_route_meters(&self, place: LatLon) -> f64 {
        self.pieces.iter().fold(f64::INFINITY, |m, p| swift_min(m, p.off_route_meters(place)))
    }
}

/// The routes of a file's tracks, indexed for waypoint assignment.
pub struct TrackSplit {
    tracks: Vec<Vec<Block>>,
}

impl TrackSplit {
    /// Indexes `routes`, one per track.
    #[must_use]
    pub fn new(routes: &[Vec<RoutePoint>]) -> Self {
        Self { tracks: routes.iter().map(|r| blocks_of(r)).collect() }
    }

    /// `items` by track, in the order tracks and items were given: each on the
    /// nearest track it lies on (the first on a tie), or on none.
    #[must_use]
    pub fn assign<T>(&self, items: Vec<T>, at: impl Fn(&T) -> LatLon) -> Vec<Vec<T>> {
        let mut assigned: Vec<Vec<T>> = self.tracks.iter().map(|_| Vec::new()).collect();
        for item in items {
            let place = at(&item);
            let mut nearest: Option<(usize, f64)> = None;
            for (index, blocks) in self.tracks.iter().enumerate() {
                let Some(distance) = off_route_of(place, blocks) else { continue };
                if nearest.is_none_or(|(_, best)| distance < best) {
                    nearest = Some((index, distance));
                }
            }
            if let Some((index, distance)) = nearest {
                if distance <= TOUCHED_OFF_ROUTE_METERS {
                    assigned[index].push(item);
                }
            }
        }
        assigned
    }
}

fn off_route_of(place: LatLon, blocks: &[Block]) -> Option<f64> {
    let mut best: Option<f64> = None;
    for block in blocks.iter().filter(|b| b.may_touch(place)) {
        let d = block.off_route_meters(place);
        if best.is_none_or(|b| d < b) {
            best = Some(d);
        }
    }
    best
}

fn blocks_of(route: &[RoutePoint]) -> Vec<Block> {
    // The import leaves a one-point track out after this split.
    if route.len() < 2 {
        return Vec::new();
    }
    let runs = TrailRuns::of_route(route);
    let mut pieces: Vec<Piece> =
        runs.walked_legs().map(|i| Piece { start: route[i].coordinate(), end: Some(route[i + 1].coordinate()) }).collect();
    pieces.extend(runs.lone_fixes().into_iter().map(|i| Piece { start: route[i].coordinate(), end: None }));
    pieces.chunks(PIECES_PER_BLOCK).map(|c| Block::new(c.to_vec())).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn line(points: &[(f64, f64)], pauses: &[usize]) -> Vec<RoutePoint> {
        points.iter().enumerate().map(|(i, &(lat, lon))| RoutePoint { paused: pauses.contains(&i), ..RoutePoint::at(lat, lon) }).collect()
    }

    #[test]
    fn waypoint_goes_to_the_nearest_track_within_range() {
        let a = line(&[(47.0, 11.0), (47.0, 11.01)], &[]);
        let b = line(&[(47.001, 11.0), (47.001, 11.01)], &[]);
        let split = TrackSplit::new(&[a, b]);
        // ~11 m from track a, ~100 m from track b.
        let out = split.assign(vec![(47.0001, 11.005), (47.1, 11.005)], |p| LatLon::new(p.0, p.1));
        assert_eq!(out[0].len(), 1);
        assert!(out[1].is_empty());
    }

    #[test]
    fn tie_goes_to_the_first_track() {
        let a = line(&[(47.0, 11.0), (47.0, 11.01)], &[]);
        let split = TrackSplit::new(&[a.clone(), a]);
        let out = split.assign(vec![(47.0, 11.005)], |p| LatLon::new(p.0, p.1));
        assert_eq!((out[0].len(), out[1].len()), (1, 0));
    }

    #[test]
    fn a_pause_join_is_not_trail() {
        // Two segments 0.01° apart; the join leg is paused.
        let a = line(&[(47.0, 11.0), (47.0, 11.001), (47.0, 11.01), (47.0, 11.011)], &[2]);
        let split = TrackSplit::new(&[a, line(&[(48.0, 12.0), (48.0, 12.001)], &[])]);
        let out = split.assign(vec![(47.0, 11.005)], |p| LatLon::new(p.0, p.1));
        assert!(out.iter().all(Vec::is_empty));
    }

    #[test]
    fn works_across_the_antimeridian() {
        let a = line(&[(10.0, 179.999), (10.0, -179.999)], &[]);
        let split = TrackSplit::new(&[a]);
        let out = split.assign(vec![(10.0, 180.0), (10.0, 0.0)], |p| LatLon::new(p.0, p.1));
        assert_eq!(out[0].len(), 1);
    }

    #[test]
    fn single_point_tracks_take_nothing() {
        let split = TrackSplit::new(&[line(&[(1.0, 1.0)], &[])]);
        let out = split.assign(vec![(1.0, 1.0)], |p| LatLon::new(p.0, p.1));
        assert!(out[0].is_empty());
    }
}
