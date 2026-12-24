//! Track simplification: ports of Swift `LineThinning.thinned` (iterative
//! Ramer-Douglas-Peucker on segment distance) and `decimatedIndices`.
//! Everything returns *indices*, so a caller applies the result to its own
//! parallel arrays (heights, times) and crosses FFI once.

use crate::error::InputError;
use crate::geo::{LatLon, project};
use std::collections::BTreeSet;

/// Indices of the points RDP keeps: both ends, plus every point that stands
/// more than `tolerance` metres from the segment that would replace it.
///
/// Distance is to the *segment* (`RouteGeometry.project`), never to the
/// infinite line, as in Swift. The spans wait on an explicit stack, so a
/// 100 000-point track cannot overflow the call stack.
///
/// # Errors
/// [`InputError::InvalidParameter`] if `tolerance` is NaN, infinite or
/// negative (Swift silently accepted those; see `NUMERICAL_DIFFERENCES.md`).
pub fn rdp_indices(points: &[LatLon], tolerance: f64) -> Result<Vec<usize>, InputError> {
    if !tolerance.is_finite() || tolerance < 0.0 {
        return Err(InputError::InvalidParameter { field: "tolerance" });
    }
    if points.len() <= 2 {
        return Ok((0..points.len()).collect());
    }
    let mut kept = vec![false; points.len()];
    kept[0] = true;
    kept[points.len() - 1] = true;
    let mut spans = vec![(0usize, points.len() - 1)];
    while let Some((first, last)) = spans.pop() {
        if last <= first + 1 {
            continue;
        }
        let mut farthest = first;
        let mut largest = 0.0;
        for index in (first + 1)..last {
            let measured = project(points[index], points[first], points[last]).off_route_meters;
            if measured > largest {
                largest = measured;
                farthest = index;
            }
        }
        if largest > tolerance {
            kept[farthest] = true;
            spans.push((first, farthest));
            spans.push((farthest, last));
        }
    }
    Ok(kept.iter().enumerate().filter(|(_, k)| **k).map(|(i, _)| i).collect())
}

/// Largest point count the index helpers allocate for. A recorded day is tens
/// of thousands of points and the GPX import limit is 500 000, so one million
/// is well past any real track while keeping a hostile `count` from asking for
/// gigabytes.
pub const MAX_INDEX_COUNT: usize = 1_000_000;

/// Which of `count` points a line of at most `max_points` keeps: a fixed
/// stride that always keeps the first and the last. Pass-through when
/// `count <= max_points` or `max_points <= 1`.
///
/// Allocates `min(count, max_points)` entries (all `count` on pass-through),
/// with no bound of its own: call [`decimated_indices_checked`] when `count`
/// comes from outside the process.
#[must_use]
pub fn decimated_indices(count: usize, max_points: i64) -> Vec<usize> {
    let max = if max_points > 1 { max_points as u64 } else { 0 };
    if max == 0 || (count as u64) <= max {
        return (0..count).collect();
    }
    let last_index = count - 1;
    let step = last_index as f64 / (max - 1) as f64;
    (0..max)
        .map(|i| {
            let v = libm::round(i as f64 * step);
            (v as usize).min(last_index)
        })
        .collect()
}

/// As [`decimated_indices`], refusing a `count` past [`MAX_INDEX_COUNT`].
///
/// # Errors
/// [`InputError::TooLarge`] if `count > MAX_INDEX_COUNT`.
pub fn decimated_indices_checked(count: usize, max_points: i64) -> Result<Vec<usize>, InputError> {
    if count > MAX_INDEX_COUNT {
        return Err(InputError::TooLarge { field: "count" });
    }
    Ok(decimated_indices(count, max_points))
}

/// As [`decimated_indices`], with every index in `required` kept and counted
/// against the budget; the stride runs over the other points only.
///
/// # Errors
/// [`InputError::TooLarge`] if `count > MAX_INDEX_COUNT`;
/// [`InputError::IndexOutOfRange`] if a required index is `>= count`.
pub fn decimated_indices_keeping(count: usize, max_points: i64, required: &[usize]) -> Result<Vec<usize>, InputError> {
    if count > MAX_INDEX_COUNT {
        return Err(InputError::TooLarge { field: "count" });
    }
    let required: BTreeSet<usize> = required.iter().copied().collect();
    if required.iter().any(|&i| i >= count) {
        return Err(InputError::IndexOutOfRange { field: "required" });
    }
    let others: Vec<usize> = (0..count).filter(|i| !required.contains(i)).collect();
    let budget = max_points.saturating_sub(required.len() as i64);
    let strided = decimated_indices(others.len(), budget);
    let mut out: BTreeSet<usize> = required;
    out.extend(strided.into_iter().map(|i| others[i]));
    Ok(out.into_iter().collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    // Oracles from OpenHikesShared/Tests/.../Trails/DecimateTests.swift
    #[test]
    fn short_tracks_untouched() {
        for n in [0usize, 1, 2, 50, 180] {
            assert_eq!(decimated_indices(n, 180), (0..n).collect::<Vec<_>>());
        }
    }

    #[test]
    fn long_tracks_reduced_to_budget() {
        assert_eq!(decimated_indices(10_000, 180).len(), 180);
        assert_eq!(decimated_indices(181, 180).len(), 180);
    }

    #[test]
    fn ends_kept_order_preserved() {
        let kept = decimated_indices(5000, 180);
        assert_eq!(kept.first(), Some(&0));
        assert_eq!(kept.last(), Some(&4999));
        assert!(kept.windows(2).all(|w| w[0] < w[1]));
    }

    #[test]
    fn evenly_spaced() {
        let kept = decimated_indices(3600, 180);
        let gaps: Vec<usize> = kept.windows(2).map(|w| w[1] - w[0]).collect();
        let (min, max) = (*gaps.iter().min().unwrap(), *gaps.iter().max().unwrap());
        assert!(max - min <= 1 && min > 0);
    }

    #[test]
    fn nonsense_budget_passes_through() {
        for m in [0, 1, -5] {
            assert_eq!(decimated_indices(500, m), (0..500).collect::<Vec<_>>());
        }
    }

    #[test]
    fn keeping_counts_required_against_the_budget() {
        let kept = decimated_indices_keeping(1000, 100, &[0, 500, 999, 42]).unwrap();
        assert_eq!(kept.len(), 100);
        assert!(kept.windows(2).all(|w| w[0] < w[1]));
        for r in [0, 42, 500, 999] {
            assert!(kept.contains(&r));
        }
    }

    #[test]
    fn keeping_rejects_out_of_range() {
        assert_eq!(decimated_indices_keeping(10, 5, &[10]), Err(InputError::IndexOutOfRange { field: "required" }));
    }

    #[test]
    fn keeping_a_short_line_keeps_everything() {
        assert_eq!(decimated_indices_keeping(5, 100, &[2]).unwrap(), vec![0, 1, 2, 3, 4]);
    }

    fn line(n: usize) -> Vec<LatLon> {
        (0..n).map(|i| LatLon::new(0.0, i as f64 * 1e-4)).collect()
    }

    #[test]
    fn straight_line_collapses_to_its_ends() {
        let kept = rdp_indices(&line(500), 1.0).unwrap();
        assert_eq!(kept, vec![0, 499]);
    }

    #[test]
    fn a_corner_survives() {
        let mut pts = line(100);
        for (i, p) in pts.iter_mut().enumerate().skip(50) {
            p.lat = (i - 50) as f64 * 1e-4;
        }
        let kept = rdp_indices(&pts, 2.0).unwrap();
        assert_eq!(kept, vec![0, 50, 99]);
    }

    #[test]
    fn out_and_back_keeps_the_turn() {
        // Distance to the segment, not the line: the end-to-end chord of an
        // out-and-back is a point, so every distance is to that point.
        let pts =
            vec![LatLon::new(0.0, 0.0), LatLon::new(0.0, 0.001), LatLon::new(0.0, 0.002), LatLon::new(0.0, 0.001), LatLon::new(0.0, 0.0)];
        let kept = rdp_indices(&pts, 5.0).unwrap();
        assert_eq!(kept, vec![0, 2, 4]);
    }

    #[test]
    fn zero_tolerance_keeps_every_deviation() {
        let pts = vec![LatLon::new(0.0, 0.0), LatLon::new(0.0001, 0.001), LatLon::new(0.0, 0.002)];
        assert_eq!(rdp_indices(&pts, 0.0).unwrap(), vec![0, 1, 2]);
    }

    #[test]
    fn rejects_bad_tolerance() {
        for t in [f64::NAN, f64::INFINITY, -1.0] {
            assert!(rdp_indices(&line(5), t).is_err());
        }
    }

    // Regression tests for the unbounded-allocation finding (audit M-1).
    #[test]
    fn checked_decimation_matches_the_unchecked_one_for_valid_counts() {
        for (n, m) in [(0usize, 180i64), (1, 180), (2, 180), (5000, 180), (500, 0), (500, -5), (500, 1)] {
            assert_eq!(decimated_indices_checked(n, m).unwrap(), decimated_indices(n, m), "count {n} budget {m}");
        }
    }

    #[test]
    fn zero_and_single_point_tracks_decimate_without_error() {
        assert_eq!(decimated_indices_checked(0, 180).unwrap(), Vec::<usize>::new());
        assert_eq!(decimated_indices_checked(1, 180).unwrap(), vec![0]);
        assert_eq!(decimated_indices_keeping(0, 180, &[]).unwrap(), Vec::<usize>::new());
        assert_eq!(decimated_indices_keeping(1, 180, &[0]).unwrap(), vec![0]);
        assert_eq!(decimated_indices_keeping(1, 1, &[]).unwrap(), vec![0]);
    }

    #[test]
    fn the_maximum_supported_track_is_accepted_and_thinned() {
        let kept = decimated_indices_checked(MAX_INDEX_COUNT, 180).unwrap();
        assert_eq!(kept.len(), 180);
        assert_eq!((kept[0], kept[179]), (0, MAX_INDEX_COUNT - 1));
        let all = decimated_indices_checked(MAX_INDEX_COUNT, i64::MAX).unwrap();
        assert_eq!(all.len(), MAX_INDEX_COUNT);
        let keeping = decimated_indices_keeping(MAX_INDEX_COUNT, 1000, &[0, MAX_INDEX_COUNT - 1]).unwrap();
        assert_eq!(keeping.len(), 1000);
    }

    #[test]
    fn a_count_past_the_limit_is_a_typed_error_not_an_allocation() {
        let too_big = InputError::TooLarge { field: "count" };
        for count in [MAX_INDEX_COUNT + 1, u32::MAX as usize, usize::MAX] {
            assert_eq!(decimated_indices_checked(count, 180), Err(too_big), "count {count}");
            assert_eq!(decimated_indices_checked(count, i64::MAX), Err(too_big), "count {count}");
            assert_eq!(decimated_indices_keeping(count, 180, &[]), Err(too_big), "count {count}");
        }
    }

    #[test]
    fn extreme_budgets_never_overflow() {
        for m in [i64::MIN, i64::MIN + 1, -1, 0, 1, 2, i64::MAX - 1, i64::MAX] {
            let kept = decimated_indices_checked(1000, m).unwrap();
            assert!(kept.len() <= 1000 && kept.windows(2).all(|w| w[0] < w[1]), "budget {m}");
            let keeping = decimated_indices_keeping(1000, m, &[0, 999]).unwrap();
            assert!(keeping.len() <= 1000 && keeping.windows(2).all(|w| w[0] < w[1]), "budget {m}");
        }
    }

    #[test]
    fn empty_and_single_point_lines_simplify_to_themselves() {
        assert_eq!(rdp_indices(&[], 5.0).unwrap(), Vec::<usize>::new());
        assert_eq!(rdp_indices(&[LatLon::new(1.0, 2.0)], 5.0).unwrap(), vec![0]);
        assert_eq!(rdp_indices(&[LatLon::new(1.0, 2.0), LatLon::new(1.0, 2.0)], 5.0).unwrap(), vec![0, 1]);
    }

    #[test]
    fn deep_worst_case_does_not_overflow_the_stack() {
        let pts: Vec<LatLon> = (0..20_000)
            .map(|i| {
                let f = i as f64;
                LatLon::new(f * 1e-6, (f * f) * 1e-10)
            })
            .collect();
        let kept = rdp_indices(&pts, 0.001).unwrap();
        assert!(kept.len() >= 2);
    }
}
