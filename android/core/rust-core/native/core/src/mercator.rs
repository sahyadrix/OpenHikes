//! Spherical Web Mercator in unit space: a port of Swift `Mercator`.
//! The world is `0..=1` on both axes, x growing east from the antimeridian
//! and y growing south.

use crate::geo::{clamped, cos};
use core::f64::consts::PI;

/// Latitude where the projected world is exactly square.
pub const LATITUDE_LIMIT: f64 = 85.051_128_779_806_6;
/// Ground metres spanned by one unit at the equator.
pub const EQUATORIAL_CIRCUMFERENCE_METERS: f64 = 40_075_016.686;

/// Longitude to unit x. Deliberately not clamped to +-180.
#[must_use]
pub fn unit_x(longitude: f64) -> f64 {
    (longitude + 180.0) / 360.0
}

/// `unit_x` brought inside `0..1`. Non-finite input is returned untouched.
#[must_use]
pub fn wrapped_unit_x(unit_x: f64) -> f64 {
    if !unit_x.is_finite() {
        return unit_x;
    }
    let wrapped = unit_x - libm::floor(unit_x);
    if wrapped < 1.0 { wrapped } else { 0.0 }
}

/// Signed distance in unit x the short way round, `-0.5..0.5`.
#[must_use]
pub fn unit_x_offset(start: f64, end: f64) -> f64 {
    let delta = wrapped_unit_x(end - start);
    if delta < 0.5 { delta } else { delta - 1.0 }
}

/// Latitude to unit y, clamped to the projection's limits.
#[must_use]
pub fn unit_y(latitude: f64) -> f64 {
    let clamped_lat = clamped(latitude, -LATITUDE_LIMIT, LATITUDE_LIMIT);
    let sin_lat = libm::sin(clamped_lat * PI / 180.0);
    let y = 0.5 - libm::log((1.0 + sin_lat) / (1.0 - sin_lat)) / (4.0 * PI);
    clamped(y, 0.0, 1.0)
}

/// `(x, y)` in unit space.
#[must_use]
pub fn unit_point(latitude: f64, longitude: f64) -> (f64, f64) {
    (unit_x(longitude), unit_y(latitude))
}

/// Unit x back to longitude.
#[must_use]
pub fn longitude(unit_x: f64) -> f64 {
    unit_x * 360.0 - 180.0
}

/// Unit y back to latitude.
#[must_use]
pub fn latitude(unit_y: f64) -> f64 {
    let n = PI - 2.0 * PI * unit_y;
    180.0 / PI * libm::atan(libm::sinh(n))
}

/// Ground metres spanned by one unit at `latitude`.
#[must_use]
pub fn meters_per_unit(latitude: f64) -> f64 {
    let clamped_lat = clamped(latitude, -LATITUDE_LIMIT, LATITUDE_LIMIT);
    EQUATORIAL_CIRCUMFERENCE_METERS * cos(clamped_lat * PI / 180.0)
}

/// Whether a coordinate is representable without clamping. NaN is not.
#[must_use]
pub fn is_representable(latitude: f64, longitude: f64) -> bool {
    (-LATITUDE_LIMIT..=LATITUDE_LIMIT).contains(&latitude) && (-180.0..=180.0).contains(&longitude)
}

/// Batch projection of `[lat0, lon0, lat1, lon1, ...]` into
/// `[x0, y0, x1, y1, ...]`; one call instead of one per point. A trailing odd
/// value is ignored.
#[must_use]
pub fn project_batch(lat_lon_pairs: &[f64]) -> Vec<f64> {
    let mut out = Vec::with_capacity(lat_lon_pairs.len() / 2 * 2);
    for pair in lat_lon_pairs.chunks_exact(2) {
        let (x, y) = unit_point(pair[0], pair[1]);
        out.push(x);
        out.push(y);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn equator_and_prime_meridian_are_the_centre() {
        assert_eq!(unit_x(0.0), 0.5);
        assert!((unit_y(0.0) - 0.5).abs() < 1e-15);
    }

    #[test]
    fn limit_maps_to_the_world_edge() {
        assert!(unit_y(LATITUDE_LIMIT) >= 0.0 && unit_y(LATITUDE_LIMIT) < 1e-12);
        assert_eq!(unit_y(90.0), unit_y(LATITUDE_LIMIT));
        assert_eq!(unit_y(-90.0), unit_y(-LATITUDE_LIMIT));
        assert!(unit_y(-LATITUDE_LIMIT) <= 1.0);
    }

    #[test]
    fn round_trip() {
        for lat in [-80.0, -45.5, 0.0, 12.25, 47.3769, 80.0] {
            assert!((latitude(unit_y(lat)) - lat).abs() < 1e-9, "{lat}");
        }
        for lon in [-180.0, -77.7, 0.0, 8.5417, 179.9] {
            assert!((longitude(unit_x(lon)) - lon).abs() < 1e-12, "{lon}");
        }
    }

    #[test]
    fn wrapping() {
        assert_eq!(wrapped_unit_x(1.0), 0.0);
        assert_eq!(wrapped_unit_x(-0.25), 0.75);
        assert_eq!(wrapped_unit_x(f64::INFINITY), f64::INFINITY);
        assert!(wrapped_unit_x(f64::NAN).is_nan());
        assert!((unit_x_offset(0.9, 0.1) - 0.2).abs() < 1e-12);
        assert!((unit_x_offset(0.1, 0.9) + 0.2).abs() < 1e-12);
    }

    #[test]
    fn representable() {
        assert!(is_representable(0.0, 180.0));
        assert!(!is_representable(86.0, 0.0));
        assert!(!is_representable(f64::NAN, 0.0));
        assert!(!is_representable(0.0, 180.0001));
    }

    #[test]
    fn scale_shrinks_towards_the_poles() {
        assert!(meters_per_unit(60.0) < meters_per_unit(0.0) * 0.5000001);
    }

    #[test]
    fn batch_matches_scalar() {
        let out = project_batch(&[10.0, 20.0, 30.0, 40.0, 1.0]);
        assert_eq!(out, vec![unit_x(20.0), unit_y(10.0), unit_x(40.0), unit_y(30.0)]);
    }
}
