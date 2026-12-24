//! The stored route point and the leg rule every sum along a route uses.

use crate::geo::{LatLon, distance_meters};

/// One track point: a port of Swift `RouteCoordinate`. Timestamps are seconds
/// since the Unix epoch (`Date.timeIntervalSince1970`).
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct RoutePoint {
    /// Degrees north.
    pub lat: f64,
    /// Degrees east.
    pub lon: f64,
    /// Metres above sea level, if measured.
    pub elevation: Option<f64>,
    /// Seconds since the Unix epoch, if recorded.
    pub timestamp: Option<f64>,
    /// Position reasoned about rather than measured (`RouteProvenance.inferred`).
    pub inferred: bool,
    /// A pause arrives at this point (`RouteBoundary.paused`).
    pub paused: bool,
    /// Core Motion judged the fix was not on foot (`RouteMotion.nonPedestrian`).
    pub non_pedestrian: bool,
}

impl RoutePoint {
    /// A bare position.
    #[must_use]
    pub fn at(lat: f64, lon: f64) -> Self {
        Self { lat, lon, ..Self::default() }
    }

    /// The position only.
    #[must_use]
    pub const fn coordinate(&self) -> LatLon {
        LatLon::new(self.lat, self.lon)
    }

    /// Length of the leg arriving at `self` from `previous`: the great-circle
    /// distance, or nothing when a pause opened it.
    #[must_use]
    pub fn leg_meters(&self, previous: &RoutePoint) -> f64 {
        if self.paused { 0.0 } else { distance_meters(previous.coordinate(), self.coordinate()) }
    }
}

/// Length of the line through `route`, less every leg a pause opened.
#[must_use]
pub fn length_meters(route: &[RoutePoint]) -> f64 {
    route.windows(2).fold(0.0, |total, leg| total + leg[1].leg_meters(&leg[0]))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_pause_adds_no_distance() {
        let mut b = RoutePoint::at(0.0, 1.0);
        let a = RoutePoint::at(0.0, 0.0);
        assert!(length_meters(&[a, b]) > 100_000.0);
        b.paused = true;
        assert_eq!(length_meters(&[a, b]), 0.0);
    }

    #[test]
    fn short_routes_are_zero() {
        assert_eq!(length_meters(&[]), 0.0);
        assert_eq!(length_meters(&[RoutePoint::at(1.0, 1.0)]), 0.0);
    }
}
