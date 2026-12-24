//! Great-circle and local-plane geometry: a port of the Swift `RouteGeometry`
//! (`HikeSupportingTypes.swift`) and `WatchGeodesy`.
//!
//! Every formula keeps the Swift operation order, because float arithmetic is
//! not associative: `x * .pi / 180` is `((x * pi) / 180)`, which is not
//! `x.to_radians()` (`x * (pi / 180)`) in the last bit.

use core::f64::consts::PI;

use crate::error::InputError;

/// Mean earth radius in metres, as in Swift `RouteGeometry.earthRadiusMeters`.
pub const EARTH_RADIUS_METERS: f64 = 6_371_008.8;

/// Ground metres in one degree of latitude, as in Swift
/// `RouteGeometry.metersPerDegreeLatitude`. For sizing buffers only.
pub const METERS_PER_DEGREE_LATITUDE: f64 = 111_320.0;

/// A WGS-84 position in degrees.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct LatLon {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
}

impl LatLon {
    /// Builds a position. No validation: Swift's `CLLocationCoordinate2D`
    /// does none either.
    #[must_use]
    pub const fn new(lat: f64, lon: f64) -> Self {
        Self { lat, lon }
    }
}

/// Swift `max(x, y)`: `y >= x ? y : x`. NaN in `x` survives, NaN in `y` is
/// dropped; `f64::max` treats both the other way round.
#[inline]
#[must_use]
pub fn swift_max(x: f64, y: f64) -> f64 {
    if y >= x { y } else { x }
}

/// Swift `min(x, y)`: `y < x ? y : x`.
#[inline]
#[must_use]
pub fn swift_min(x: f64, y: f64) -> f64 {
    if y < x { y } else { x }
}

/// Swift `Comparable.clamped(to: lower...upper)`: NaN becomes `lower`.
#[inline]
#[must_use]
pub fn clamped(value: f64, lower: f64, upper: f64) -> f64 {
    if value > upper {
        upper
    } else if value >= lower {
        value
    } else {
        lower
    }
}

#[inline]
fn sin(x: f64) -> f64 {
    libm::sin(x)
}
#[inline]
pub(crate) fn cos(x: f64) -> f64 {
    libm::cos(x)
}

/// Great-circle (haversine) distance in metres.
///
/// Port of `RouteGeometry.distanceMeters(from:to:)`.
#[must_use]
pub fn distance_meters(start: LatLon, end: LatLon) -> f64 {
    let start_lat = start.lat * PI / 180.0;
    let end_lat = end.lat * PI / 180.0;
    let lat_delta = (end.lat - start.lat) * PI / 180.0;
    let lon_delta = normalized_longitude_delta(end.lon - start.lon) * PI / 180.0;
    let lat_term = sin(lat_delta / 2.0);
    let lon_term = sin(lon_delta / 2.0);
    let haversine = lat_term * lat_term + cos(start_lat) * cos(end_lat) * lon_term * lon_term;
    let bounded = swift_min(swift_max(haversine, 0.0), 1.0);
    2.0 * EARTH_RADIUS_METERS * libm::atan2(libm::sqrt(bounded), libm::sqrt(1.0 - bounded))
}

/// Length of the polyline through `points`: a left fold of
/// [`distance_meters`]. Zero for fewer than two points.
#[must_use]
pub fn length_meters(points: &[LatLon]) -> f64 {
    points.windows(2).fold(0.0, |total, leg| total + distance_meters(leg[0], leg[1]))
}

/// Longitude difference folded into `[-180, 180]` the short way round.
#[must_use]
pub fn normalized_longitude_delta(delta: f64) -> f64 {
    let mut normalized = delta % 360.0;
    if normalized > 180.0 {
        normalized -= 360.0;
    }
    if normalized < -180.0 {
        normalized += 360.0;
    }
    normalized
}

/// Longitude brought back into `[-180, 180)`.
#[must_use]
pub fn normalized_longitude(longitude: f64) -> f64 {
    let mut normalized = longitude % 360.0;
    if normalized >= 180.0 {
        normalized -= 360.0;
    }
    if normalized < -180.0 {
        normalized += 360.0;
    }
    normalized
}

/// Local tangent-plane offset `(east, north)` in metres of `to` seen from
/// `origin`. Port of `RouteGeometry.localOffset(from:to:)`.
#[must_use]
pub fn local_offset(origin: LatLon, to: LatLon) -> (f64, f64) {
    let lat_radians = origin.lat * PI / 180.0;
    let lon_delta = normalized_longitude_delta(to.lon - origin.lon);
    (lon_delta * PI / 180.0 * EARTH_RADIUS_METERS * cos(lat_radians), (to.lat - origin.lat) * PI / 180.0 * EARTH_RADIUS_METERS)
}

/// Where a fix falls on one segment. Port of `RouteGeometry.SegmentProjection`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SegmentProjection {
    /// How far along the segment the closest point is, clamped to `0..=1`.
    pub fraction: f64,
    /// Distance from the fix to that closest point, metres.
    pub off_route_meters: f64,
    /// East component of the segment's direction, metres.
    pub dx: f64,
    /// North component of the segment's direction, metres.
    pub dy: f64,
}

impl SegmentProjection {
    /// Compass bearing the segment runs on, `0..360`.
    #[must_use]
    pub fn bearing_degrees(&self) -> f64 {
        bearing_from_offset(self.dx, self.dy)
    }
}

/// Projects `coordinate` onto the segment `start`..`end` in the fix's own
/// tangent plane. Port of `RouteGeometry.project(_:onSegmentFrom:to:)`.
#[must_use]
pub fn project(coordinate: LatLon, start: LatLon, end: LatLon) -> SegmentProjection {
    let (sx, sy) = local_offset(coordinate, start);
    let (ex, ey) = local_offset(coordinate, end);
    let mut dx = ex - sx;
    let half_turn = PI * EARTH_RADIUS_METERS * cos(coordinate.lat * PI / 180.0);
    if dx > half_turn {
        dx -= 2.0 * half_turn;
    } else if dx < -half_turn {
        dx += 2.0 * half_turn;
    }
    let dy = ey - sy;
    let length_squared = dx * dx + dy * dy;
    let fraction = if length_squared > 0.0 { clamped(-(sx * dx + sy * dy) / length_squared, 0.0, 1.0) } else { 0.0 };
    SegmentProjection { fraction, off_route_meters: libm::hypot(sx + fraction * dx, sy + fraction * dy), dx, dy }
}

/// Point `fraction` (clamped to `0..=1`) of the way from `start` to `end`,
/// taking the short way across the antimeridian.
#[must_use]
pub fn interpolate(start: LatLon, end: LatLon, fraction: f64) -> LatLon {
    let bounded = swift_min(swift_max(fraction, 0.0), 1.0);
    let lon = start.lon + normalized_longitude_delta(end.lon - start.lon) * bounded;
    LatLon::new(start.lat + (end.lat - start.lat) * bounded, normalized_longitude(lon))
}

/// Smallest absolute angle between two compass bearings, `0..=180`.
#[must_use]
pub fn bearing_difference(first: f64, second: f64) -> f64 {
    let delta = (first - second).abs() % 360.0;
    if delta > 180.0 { 360.0 - delta } else { delta }
}

/// Compass bearing from `start` to `end`, `0..360`.
#[must_use]
pub fn bearing(start: LatLon, end: LatLon) -> f64 {
    let (east, north) = local_offset(start, end);
    bearing_from_offset(east, north)
}

/// Compass bearing of a local east/north offset: north 0, east 90. A zero
/// offset reads as 0.
#[must_use]
pub fn bearing_from_offset(east: f64, north: f64) -> f64 {
    let degrees = libm::atan2(east, north) * 180.0 / PI;
    let wrapped = if degrees < 0.0 { degrees + 360.0 } else { degrees };
    if wrapped >= 360.0 { 0.0 } else { wrapped }
}

/// Checks a flat `lat, lon, lat, lon, ...` list: even length, every value
/// finite, latitude in `-90..=90` and longitude in `-180..=180`.
///
/// [`LatLon::new`] does not validate (neither does Swift's
/// `CLLocationCoordinate2D`); this is the check for coordinates that come
/// from outside the app. An empty list is valid.
///
/// # Errors
/// [`InputError::LengthMismatch`] for an odd length;
/// [`InputError::InvalidParameter`] for a NaN, infinite or out-of-range value.
pub fn validate_coordinates(flat: &[f64]) -> Result<(), InputError> {
    if flat.len() % 2 != 0 {
        return Err(InputError::LengthMismatch { field: "coordinates" });
    }
    let all_valid = flat.chunks_exact(2).all(|p| p[0].is_finite() && p[1].is_finite() && p[0].abs() <= 90.0 && p[1].abs() <= 180.0);
    if all_valid { Ok(()) } else { Err(InputError::InvalidParameter { field: "coordinates" }) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn coordinate_validation() {
        assert_eq!(validate_coordinates(&[]), Ok(()));
        assert_eq!(validate_coordinates(&[0.0, 0.0, 90.0, 180.0, -90.0, -180.0]), Ok(()));
        assert_eq!(validate_coordinates(&[47.0, 11.0, 1.0]), Err(InputError::LengthMismatch { field: "coordinates" }));
        let bad = InputError::InvalidParameter { field: "coordinates" };
        for v in [
            [90.000_001, 0.0],
            [-90.000_001, 0.0],
            [0.0, 180.000_001],
            [0.0, -180.000_001],
            [f64::NAN, 0.0],
            [0.0, f64::NAN],
            [f64::INFINITY, 0.0],
            [0.0, f64::NEG_INFINITY],
        ] {
            assert_eq!(validate_coordinates(&v), Err(bad), "{v:?}");
        }
        assert_eq!(validate_coordinates(&[1.0, 2.0, 91.0, 2.0]), Err(bad));
    }

    fn close(a: f64, b: f64, tol: f64) -> bool {
        (a - b).abs() <= tol
    }

    #[test]
    fn zero_distance_for_identical_points() {
        let p = LatLon::new(47.0, 8.0);
        assert_eq!(distance_meters(p, p), 0.0);
    }

    #[test]
    fn one_degree_of_latitude() {
        let d = distance_meters(LatLon::new(0.0, 0.0), LatLon::new(1.0, 0.0));
        // R * pi / 180 for the Swift radius.
        assert!(close(d, 111_195.080_233_532_9, 1e-6), "{d}");
    }

    #[test]
    fn crossing_the_antimeridian_is_short() {
        let d = distance_meters(LatLon::new(0.0, 179.9), LatLon::new(0.0, -179.9));
        assert!(close(d, 22_239.0, 1.0), "{d}");
    }

    #[test]
    fn longitude_delta_folds() {
        assert_eq!(normalized_longitude_delta(359.0), -1.0);
        assert_eq!(normalized_longitude_delta(-359.0), 1.0);
        assert_eq!(normalized_longitude_delta(180.0), 180.0);
        assert_eq!(normalized_longitude(180.0), -180.0);
        assert_eq!(normalized_longitude(-180.0), -180.0);
        assert_eq!(normalized_longitude(540.0), -180.0);
    }

    #[test]
    fn swift_min_max_nan_semantics() {
        assert!(swift_max(f64::NAN, 0.0).is_nan());
        assert_eq!(swift_max(0.0, f64::NAN), 0.0);
        assert!(swift_min(f64::NAN, 1.0).is_nan());
        assert_eq!(clamped(f64::NAN, 0.0, 1.0), 0.0);
        assert_eq!(clamped(2.0, 0.0, 1.0), 1.0);
        assert_eq!(clamped(-2.0, 0.0, 1.0), 0.0);
    }

    #[test]
    fn projection_midpoint_and_clamp() {
        let a = LatLon::new(0.0, 0.0);
        let b = LatLon::new(0.0, 0.002);
        let p = project(LatLon::new(0.0005, 0.001), a, b);
        assert!(close(p.fraction, 0.5, 1e-9));
        assert!(close(p.off_route_meters, 55.597_540_116_766_45, 1e-6));
        let beyond = project(LatLon::new(0.0, 0.01), a, b);
        assert_eq!(beyond.fraction, 1.0);
        let before = project(LatLon::new(0.0, -0.01), a, b);
        assert_eq!(before.fraction, 0.0);
    }

    #[test]
    fn projection_across_the_antimeridian() {
        let p = project(LatLon::new(0.0, 180.0), LatLon::new(0.0, 179.999), LatLon::new(0.0, -179.999));
        assert!(close(p.fraction, 0.5, 1e-9), "{p:?}");
        assert!(p.off_route_meters < 1e-6, "{p:?}");
    }

    #[test]
    fn degenerate_segment_has_zero_fraction() {
        let p = project(LatLon::new(1.0, 1.0), LatLon::new(2.0, 2.0), LatLon::new(2.0, 2.0));
        assert_eq!(p.fraction, 0.0);
    }

    #[test]
    fn bearings() {
        assert_eq!(bearing_from_offset(0.0, 0.0), 0.0);
        assert_eq!(bearing_from_offset(1.0, 0.0), 90.0);
        assert_eq!(bearing_from_offset(-1.0, 0.0), 270.0);
        assert_eq!(bearing_from_offset(0.0, -1.0), 180.0);
        assert_eq!(bearing_difference(350.0, 10.0), 20.0);
        assert_eq!(bearing_difference(10.0, 350.0), 20.0);
    }

    #[test]
    fn interpolate_wraps() {
        let m = interpolate(LatLon::new(0.0, 179.0), LatLon::new(0.0, -179.0), 0.5);
        assert_eq!(m.lon, -180.0);
        let clamped_end = interpolate(LatLon::new(0.0, 0.0), LatLon::new(10.0, 10.0), 7.0);
        assert_eq!(clamped_end, LatLon::new(10.0, 10.0));
    }
}
