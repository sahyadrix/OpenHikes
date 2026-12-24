//! ISO 8601 / GPX `<time>` reading and writing, with no clock and no locale.
//!
//! The Swift importer tries four `Date.ISO8601FormatStyle`s in turn; this is
//! one hand-written grammar that accepts the same files (and a few more: see
//! `docs/NUMERICAL_DIFFERENCES.md`). A string with no zone designator is read
//! in the caller-supplied local offset, as the Swift code reads it in the
//! device's zone.

/// 1990-01-01T00:00:00Z, the first instant `PlausibleTimestamp` accepts.
pub const EARLIEST_PLAUSIBLE_UNIX_SECONDS: f64 = 631_152_000.0;
/// How far past `now` a stamp may be: a day.
pub const FUTURE_TOLERANCE_SECONDS: f64 = 86_400.0;

/// `date` if it can be a moment a person walked, as `PlausibleTimestamp`.
#[must_use]
pub fn plausible(date: Option<f64>, now_unix_seconds: f64) -> Option<f64> {
    let d = date?;
    (d.is_finite() && d >= EARLIEST_PLAUSIBLE_UNIX_SECONDS && d <= now_unix_seconds + FUTURE_TOLERANCE_SECONDS).then_some(d)
}

/// Days since 1970-01-01 of a proleptic Gregorian date (Hinnant's algorithm).
fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

fn civil_from_days(z: i64) -> (i64, i64, i64) {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (if m <= 2 { y + 1 } else { y }, m, d)
}

fn is_leap(y: i64) -> bool {
    (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
}

fn days_in_month(y: i64, m: i64) -> i64 {
    match m {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        _ => {
            if is_leap(y) {
                29
            } else {
                28
            }
        }
    }
}

fn digits(b: &[u8], n: usize) -> Option<i64> {
    if b.len() < n || !b[..n].iter().all(u8::is_ascii_digit) {
        return None;
    }
    Some(b[..n].iter().fold(0i64, |a, d| a * 10 + i64::from(d - b'0')))
}

/// Parses `YYYY-MM-DDThh:mm:ss[.fff][Z|(+|-)hh[:]mm|(+|-)hh]` into Unix
/// seconds. Without a designator the string is read at
/// `local_utc_offset_seconds` east of UTC. The result is *not* range checked;
/// pair with [`plausible`].
#[must_use]
pub fn parse_iso8601(value: &str, local_utc_offset_seconds: i32) -> Option<f64> {
    let b = value.as_bytes();
    let year = digits(b, 4)?;
    let mut i = 4;
    if b.get(i) != Some(&b'-') {
        return None;
    }
    i += 1;
    let month = digits(&b[i..], 2)?;
    i += 2;
    if b.get(i) != Some(&b'-') {
        return None;
    }
    i += 1;
    let day = digits(&b[i..], 2)?;
    i += 2;
    if !(1..=12).contains(&month) || day < 1 || day > days_in_month(year, month) {
        return None;
    }
    if b.get(i) != Some(&b'T') {
        return None;
    }
    i += 1;
    let hour = digits(&b[i..], 2)?;
    i += 2;
    if b.get(i) != Some(&b':') {
        return None;
    }
    i += 1;
    let minute = digits(&b[i..], 2)?;
    i += 2;
    if b.get(i) != Some(&b':') {
        return None;
    }
    i += 1;
    let second = digits(&b[i..], 2)?;
    i += 2;
    if hour > 23 || minute > 59 || second > 59 {
        return None;
    }
    let mut fraction = 0.0;
    if b.get(i) == Some(&b'.') {
        i += 1;
        let start = i;
        while b.get(i).is_some_and(u8::is_ascii_digit) {
            i += 1;
        }
        if i == start {
            return None;
        }
        // Digits past the 15th cannot change an f64 fraction of a second.
        let used = &b[start..i.min(start + 15)];
        let numerator = used.iter().fold(0u64, |a, d| a * 10 + u64::from(d - b'0'));
        fraction = numerator as f64 / 10f64.powi(i32::try_from(used.len()).ok()?);
    }
    let offset: i64 = match b.get(i) {
        None => i64::from(local_utc_offset_seconds),
        Some(b'Z') => {
            i += 1;
            0
        }
        Some(&sign @ (b'+' | b'-')) => {
            i += 1;
            let h = digits(&b[i..], 2)?;
            i += 2;
            if b.get(i) == Some(&b':') {
                i += 1;
            }
            let m = if i < b.len() {
                let m = digits(&b[i..], 2)?;
                i += 2;
                m
            } else {
                0
            };
            if h > 23 || m > 59 {
                return None;
            }
            let o = h * 3600 + m * 60;
            if sign == b'-' { -o } else { o }
        }
        Some(_) => return None,
    };
    if i != b.len() {
        return None;
    }
    let days = days_from_civil(year, month, day);
    let seconds = days * 86_400 + hour * 3600 + minute * 60 + second - offset;
    Some(seconds as f64 + fraction)
}

/// `YYYY-MM-DDThh:mm:ss.mmmZ` for Unix seconds, truncating to the
/// millisecond. `None` for a non-finite or absurdly large value.
#[must_use]
pub fn format_iso8601(unix_seconds: f64) -> Option<String> {
    if !unix_seconds.is_finite() || unix_seconds.abs() > 2.5e11 {
        return None;
    }
    let total_ms = libm::floor(unix_seconds * 1000.0) as i64;
    let secs = total_ms.div_euclid(1000);
    let ms = total_ms.rem_euclid(1000);
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    if !(0..=9999).contains(&y) {
        return None;
    }
    Some(format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}.{ms:03}Z", rem / 3600, rem % 3600 / 60, rem % 60))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn epoch_and_known_dates() {
        assert_eq!(parse_iso8601("1970-01-01T00:00:00Z", 0), Some(0.0));
        assert_eq!(parse_iso8601("1990-01-01T00:00:00Z", 0), Some(631_152_000.0));
        assert_eq!(parse_iso8601("2000-02-29T12:00:00Z", 0), Some(951_825_600.0));
        assert_eq!(parse_iso8601("2024-06-12T08:30:15.250Z", 0), Some(1_718_181_015.25));
    }

    #[test]
    fn offsets_and_local() {
        assert_eq!(parse_iso8601("2020-01-01T10:00:00+02:00", 0), Some(1_577_865_600.0));
        assert_eq!(parse_iso8601("2020-01-01T10:00:00+0200", 0), Some(1_577_865_600.0));
        assert_eq!(parse_iso8601("2020-01-01T10:00:00-05", 0), Some(1_577_890_800.0));
        // No designator: the caller's offset (UTC+1 here).
        assert_eq!(parse_iso8601("2020-01-01T10:00:00", 3600), Some(1_577_869_200.0));
        assert_eq!(parse_iso8601("2020-01-01T10:00:00.5", 0), Some(1_577_872_800.5));
    }

    #[test]
    fn rejects_garbage() {
        for s in [
            "",
            "2020",
            "2020-13-01T00:00:00Z",
            "2021-02-29T00:00:00Z",
            "2020-01-01 00:00:00Z",
            "2020-01-01T24:00:00Z",
            "2020-01-01T00:60:00Z",
            "2020-01-01T00:00:60Z",
            "2020-01-01T00:00:00.Z",
            "2020-01-01T00:00:00Zjunk",
            "2020-01-01T00:00:00+2",
            "２０２０-01-01T00:00:00Z",
            "-001-01-01T00:00:00Z",
        ] {
            assert_eq!(parse_iso8601(s, 0), None, "{s:?}");
        }
    }

    #[test]
    fn plausibility_window() {
        let now = 1_700_000_000.0;
        assert_eq!(plausible(Some(0.0), now), None);
        assert_eq!(plausible(Some(631_151_999.0), now), None);
        assert_eq!(plausible(Some(631_152_000.0), now), Some(631_152_000.0));
        assert_eq!(plausible(Some(now + 86_400.0), now), Some(now + 86_400.0));
        assert_eq!(plausible(Some(now + 86_401.0), now), None);
        assert_eq!(plausible(Some(f64::NAN), now), None);
        assert_eq!(plausible(None, now), None);
    }

    #[test]
    fn format_round_trips() {
        for t in [0.0, 631_152_000.0, 1_718_181_015.25, 1_718_181_015.999, 4_102_444_800.0] {
            let s = format_iso8601(t).unwrap();
            assert_eq!(parse_iso8601(&s, 0), Some(libm::floor(t * 1000.0) / 1000.0), "{s}");
        }
        assert_eq!(format_iso8601(1_718_181_015.25).as_deref(), Some("2024-06-12T08:30:15.250Z"));
        assert_eq!(format_iso8601(f64::NAN), None);
    }

    #[test]
    fn negative_times_format() {
        assert_eq!(format_iso8601(-0.5).as_deref(), Some("1969-12-31T23:59:59.500Z"));
    }
}
