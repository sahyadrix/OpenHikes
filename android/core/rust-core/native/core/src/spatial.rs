//! Uniform spatial grid over line segments: a port of Swift
//! `TrailMatcherGraphIndex.EdgeGrid`.
//!
//! A fix is projected against the segments near it instead of against every
//! segment in the region (a z12 tile of Alpine mapping is thousands of them).
//!
//! Determinism: cells live in a [`BTreeMap`], so visiting order is the
//! `x`-then-`y` order of the Swift nested loops, with no hash-order
//! dependence. Unlike the Swift loops, a query whose box covers more cells
//! than exist visits only the occupied ones, so a hostile accuracy value
//! cannot make a query take 10^14 steps.

use crate::geo::{LatLon, local_offset};
use std::collections::BTreeMap;

const CELL_SIZE_METERS: f64 = 200.0;
const MARGIN_METERS: f64 = 2.0;
const MAXIMUM_EDGE_REACH_METERS: f64 = 400.0;

type Cell = (i32, i32);

fn cell(x: f64, y: f64) -> Option<Cell> {
    let cell_x = libm::floor(x / CELL_SIZE_METERS);
    let cell_y = libm::floor(y / CELL_SIZE_METERS);
    let limit = f64::from(i32::MAX);
    if !(cell_x.is_finite() && cell_y.is_finite() && cell_x.abs() < limit && cell_y.abs() < limit) {
        return None;
    }
    // In range by the check above; the casts truncate an integral value.
    #[allow(clippy::cast_possible_truncation)]
    Some((cell_x as i32, cell_y as i32))
}

/// A line segment: its two end coordinates.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Segment {
    /// First end.
    pub start: LatLon,
    /// Second end.
    pub end: LatLon,
}

/// Grid over the midpoints of segments, with a side list for very long ones.
#[derive(Debug, Clone)]
pub struct EdgeGrid {
    origin: LatLon,
    cells: BTreeMap<Cell, Vec<usize>>,
    reach_meters: f64,
    always_scanned: Vec<usize>,
}

impl EdgeGrid {
    /// Indexes `segments`; the grid origin is the first segment's start.
    #[must_use]
    pub fn new(segments: &[Segment]) -> Self {
        let Some(first) = segments.first() else {
            return Self { origin: LatLon::new(0.0, 0.0), cells: BTreeMap::new(), reach_meters: 0.0, always_scanned: Vec::new() };
        };
        let origin = first.start;
        let mut cells: BTreeMap<Cell, Vec<usize>> = BTreeMap::new();
        let mut long_edges = Vec::new();
        let mut reach = 0.0_f64;
        for (index, segment) in segments.iter().enumerate() {
            let (sx, sy) = local_offset(origin, segment.start);
            let (ex, ey) = local_offset(origin, segment.end);
            let midpoint_x = (sx + ex) / 2.0;
            let midpoint_y = (sy + ey) / 2.0;
            let half_length = libm::hypot(ex - sx, ey - sy) / 2.0;
            let key = if half_length <= MAXIMUM_EDGE_REACH_METERS { cell(midpoint_x, midpoint_y) } else { None };
            let Some(key) = key else {
                long_edges.push(index);
                continue;
            };
            reach = crate::geo::swift_max(reach, half_length);
            cells.entry(key).or_default().push(index);
        }
        Self { origin, cells, reach_meters: reach, always_scanned: long_edges }
    }

    /// Calls `body` with the index of every segment that may lie within
    /// `radius` metres of `coordinate`: a superset of the ones that do.
    pub fn for_each_near(&self, coordinate: LatLon, radius: f64, mut body: impl FnMut(usize)) {
        for &index in &self.always_scanned {
            body(index);
        }
        if self.cells.is_empty() {
            return;
        }
        let (cx, cy) = local_offset(self.origin, coordinate);
        let expanded = radius + self.reach_meters + MARGIN_METERS;
        let (Some(min), Some(max)) = (cell(cx - expanded, cy - expanded), cell(cx + expanded, cy + expanded)) else {
            return;
        };
        // The same order as the nested x-then-y loops of the Swift code.
        for (&(_, y), bucket) in self.cells.range((min.0, i32::MIN)..=(max.0, i32::MAX)) {
            if y < min.1 || y > max.1 {
                continue;
            }
            for &index in bucket {
                body(index);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn seg(a: (f64, f64), b: (f64, f64)) -> Segment {
        Segment { start: LatLon::new(a.0, a.1), end: LatLon::new(b.0, b.1) }
    }

    fn near(grid: &EdgeGrid, c: (f64, f64), r: f64) -> Vec<usize> {
        let mut out = Vec::new();
        grid.for_each_near(LatLon::new(c.0, c.1), r, |i| out.push(i));
        out
    }

    #[test]
    fn empty_grid_visits_nothing() {
        assert!(near(&EdgeGrid::new(&[]), (0.0, 0.0), 1e9).is_empty());
    }

    #[test]
    fn finds_nearby_and_skips_far_segments() {
        let grid = EdgeGrid::new(&[
            seg((47.0, 11.0), (47.0005, 11.0)),
            seg((47.0, 11.0005), (47.0005, 11.0005)),
            seg((48.0, 12.0), (48.0005, 12.0)),
        ]);
        let found = near(&grid, (47.0002, 11.0002), 50.0);
        assert!(found.contains(&0) && found.contains(&1));
        assert!(!found.contains(&2));
    }

    #[test]
    fn long_segments_are_always_scanned() {
        // About 22 km long: past the 400 m reach.
        let grid = EdgeGrid::new(&[seg((47.0, 11.0), (47.2, 11.0)), seg((47.0, 11.0), (47.0001, 11.0))]);
        assert!(near(&grid, (47.1, 11.0), 10.0).contains(&0));
    }

    #[test]
    fn visit_order_is_x_then_y() {
        let grid = EdgeGrid::new(&[
            seg((47.0, 11.0), (47.0001, 11.0)),
            seg((47.0036, 11.0), (47.0037, 11.0)),
            seg((47.0, 11.0066), (47.0001, 11.0066)),
        ]);
        let found = near(&grid, (47.002, 11.003), 2000.0);
        assert_eq!(found, vec![0, 1, 2]);
    }

    #[test]
    fn absurd_radius_is_cheap_and_complete() {
        let grid = EdgeGrid::new(&[seg((47.0, 11.0), (47.0001, 11.0)), seg((47.1, 11.1), (47.1001, 11.1))]);
        // A radius that would span ~10^14 cells in the naive loop.
        let mut found = near(&grid, (47.0, 11.0), 1e9);
        found.sort_unstable();
        assert_eq!(found, vec![0, 1]);
    }

    #[test]
    fn non_finite_query_visits_only_long_segments() {
        let grid = EdgeGrid::new(&[seg((47.0, 11.0), (47.0001, 11.0))]);
        assert!(near(&grid, (47.0, 11.0), f64::NAN).is_empty());
    }
}
