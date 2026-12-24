//! Free-text bounds: a port of Swift `BoundedText`.
//!
//! Swift counts `Character`s (grapheme clusters); this counts Unicode scalars,
//! which needs no Unicode segmentation tables. The two agree for everything
//! except combining sequences, flags and ZWJ emoji at the exact cut point
//! (documented in `docs/NUMERICAL_DIFFERENCES.md`). The scalar bound is the
//! stricter byte bound too: 4 UTF-8 bytes per scalar is the Swift ceiling.

pub(super) const TITLE_CHARACTERS: usize = 128;
pub(super) const CREDIT_CHARACTERS: usize = 64;
pub(super) const NOTES_CHARACTERS: usize = 4096;
pub(super) const KEYWORDS_CHARACTERS: usize = 256;

/// `raw` trimmed and cut to `characters` scalars, or `None` when nothing is
/// left.
pub(super) fn bounded(raw: Option<&str>, characters: usize) -> Option<String> {
    let trimmed = raw?.trim();
    if trimmed.is_empty() {
        return None;
    }
    let cut: String = trimmed.chars().take(characters).collect();
    let result = cut.trim();
    (!result.is_empty()).then(|| result.to_owned())
}

/// [`bounded`] for a caller with nowhere to put an absent value.
pub(super) fn bounded_or_empty(raw: Option<&str>, characters: usize) -> String {
    bounded(raw, characters).unwrap_or_default()
}

/// `raw` trimmed, or `None` if that leaves nothing.
pub(super) fn non_empty(raw: Option<&str>) -> Option<String> {
    let trimmed = raw?.trim();
    (!trimmed.is_empty()).then(|| trimmed.to_owned())
}

/// Case-insensitive equality, as Swift's `caseInsensitiveCompare`.
pub(super) fn eq_fold(a: &str, b: &str) -> bool {
    a == b || a.to_lowercase() == b.to_lowercase()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trims_and_drops_empty() {
        assert_eq!(bounded(Some("  hi \n"), 10).as_deref(), Some("hi"));
        assert_eq!(bounded(Some(" \t "), 10), None);
        assert_eq!(bounded(None, 10), None);
        assert_eq!(bounded_or_empty(None, 10), "");
    }

    #[test]
    fn cuts_to_the_bound_and_retrims() {
        assert_eq!(bounded(Some("abc def"), 4).as_deref(), Some("abc"));
        assert_eq!(bounded(Some("é".repeat(10).as_str()), 3).as_deref(), Some("ééé"));
    }

    #[test]
    fn folds_case() {
        assert!(eq_fold("PHOTO", "photo"));
        assert!(!eq_fold("photo", "photos"));
    }
}
