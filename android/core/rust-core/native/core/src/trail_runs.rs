//! A line cut at its pauses: a port of Swift `TrailRuns` and
//! `[RouteCoordinate].trailRuns`.

use crate::route::RoutePoint;
use core::ops::Range;

/// A line of `point_count` points cut at its pauses.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TrailRuns {
    /// Every index named below is less than this.
    pub point_count: usize,
    /// Paused legs, each by the index of the point it leaves.
    pub paused_legs: Vec<usize>,
    /// Walked stretches of two or more points.
    pub walked_runs: Vec<Range<usize>>,
    /// The line cut at every paused leg: every point is in exactly one piece.
    pub pieces: Vec<Range<usize>>,
    /// Stretches nobody walked; adjacent paused legs are one stretch.
    pub paused_stretches: Vec<Range<usize>>,
}

impl TrailRuns {
    /// `pause_indices` are the indices of the points a pause arrives at.
    /// Indices that the line cannot hold (`0`, `>= point_count`) are dropped.
    #[must_use]
    pub fn new(point_count: usize, pause_indices: impl IntoIterator<Item = usize>) -> Self {
        let mut legs: Vec<usize> = pause_indices.into_iter().filter(|&i| i > 0 && i < point_count).map(|i| i - 1).collect();
        legs.sort_unstable();
        legs.dedup();
        let pieces = Self::cut(point_count, &legs);
        let walked_runs = pieces.iter().filter(|p| p.len() > 1).cloned().collect();
        let paused_stretches = Self::stretches(&legs);
        Self { point_count, paused_legs: legs, walked_runs, pieces, paused_stretches }
    }

    /// The route cut at its pauses.
    #[must_use]
    pub fn of_route(route: &[RoutePoint]) -> Self {
        Self::cut_at(route, |p| p.paused)
    }

    /// The route cut at every point `is_cut` holds for.
    #[must_use]
    pub fn cut_at(route: &[RoutePoint], is_cut: impl Fn(&RoutePoint) -> bool) -> Self {
        Self::new(route.len(), route.iter().enumerate().filter(|(_, p)| is_cut(p)).map(|(i, _)| i))
    }

    /// Whether any leg was a pause.
    #[must_use]
    pub fn is_paused(&self) -> bool {
        !self.paused_legs.is_empty()
    }

    /// Every walked leg, each by the index of the point it leaves.
    pub fn walked_legs(&self) -> impl Iterator<Item = usize> + '_ {
        self.walked_runs.iter().flat_map(|r| r.start..r.end - 1)
    }

    /// Points no leg was walked to or from.
    #[must_use]
    pub fn lone_fixes(&self) -> Vec<usize> {
        self.pieces.iter().filter(|p| p.len() == 1).map(|p| p.start).collect()
    }

    fn cut(point_count: usize, legs: &[usize]) -> Vec<Range<usize>> {
        if point_count == 0 {
            return Vec::new();
        }
        let mut cut = Vec::with_capacity(legs.len() + 1);
        let mut start = 0;
        for &leg in legs {
            cut.push(start..leg + 1);
            start = leg + 1;
        }
        cut.push(start..point_count);
        cut
    }

    fn stretches(legs: &[usize]) -> Vec<Range<usize>> {
        let mut out: Vec<Range<usize>> = Vec::new();
        for &leg in legs {
            match out.last_mut() {
                Some(last) if last.end == leg + 1 => last.end = leg + 2,
                _ => out.push(leg..leg + 2),
            }
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_pauses_is_one_piece() {
        let r = TrailRuns::new(5, []);
        assert_eq!(r.pieces, vec![0..5]);
        assert_eq!(r.walked_runs, vec![0..5]);
        assert!(!r.is_paused());
        assert_eq!(r.walked_legs().collect::<Vec<_>>(), vec![0, 1, 2, 3]);
    }

    #[test]
    fn pause_index_names_the_arrival_point() {
        let r = TrailRuns::new(6, [3]);
        assert_eq!(r.paused_legs, vec![2]);
        assert_eq!(r.pieces, vec![0..3, 3..6]);
        assert_eq!(r.paused_stretches, vec![2..4]);
    }

    #[test]
    fn out_of_range_indices_are_dropped() {
        let r = TrailRuns::new(4, [0, 4, 9]);
        assert!(r.paused_legs.is_empty());
    }

    #[test]
    fn lone_fix_between_two_pauses() {
        let r = TrailRuns::new(5, [2, 3]);
        assert_eq!(r.pieces, vec![0..2, 2..3, 3..5]);
        assert_eq!(r.walked_runs, vec![0..2, 3..5]);
        assert_eq!(r.lone_fixes(), vec![2]);
        // Adjacent paused legs are one stretch.
        assert_eq!(r.paused_stretches, vec![1..4]);
    }

    #[test]
    fn duplicate_indices_collapse() {
        assert_eq!(TrailRuns::new(5, [2, 2, 2]).paused_legs, vec![1]);
    }

    #[test]
    fn empty_line_has_no_pieces() {
        let r = TrailRuns::new(0, [1]);
        assert!(r.pieces.is_empty());
    }

    #[test]
    fn all_legs_paused_walks_nothing() {
        let r = TrailRuns::new(3, [1, 2]);
        assert!(r.walked_runs.is_empty());
        assert_eq!(r.lone_fixes(), vec![0, 1, 2]);
    }
}
