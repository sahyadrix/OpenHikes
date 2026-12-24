//! Typed errors. No variant carries a free-form message built from untrusted
//! input, so an error can be logged or shown without leaking file contents.

use thiserror::Error;

/// Why a GPX file could not become tracks. Mirrors `GPXImport.ImportFailure`
/// in the Swift app one to one.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum GpxError {
    /// Parsed, but nothing in it carried a coordinate that can be projected.
    #[error("no usable track points")]
    NoUsablePoints,
    /// Past one of the configured limits (bytes, points, tracks).
    #[error("file exceeds an import limit")]
    TooLarge,
    /// One usable point: no length and nothing to draw. Only produced by
    /// [`crate::gpx::Contents::require_line`], as in the Swift import policy.
    #[error("only one track point")]
    TooShort,
    /// Empty, not well-formed XML, not UTF-8, or using an unresolvable entity.
    #[error("file could not be read")]
    Unreadable,
}

/// Why a routing / map-matching graph was rejected.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum GraphError {
    /// A node coordinate is NaN or infinite.
    #[error("non-finite coordinate in node {node}")]
    NonFiniteNode {
        /// Index of the offending node in the input.
        node: usize,
    },
    /// An edge length is NaN, infinite or negative. (A negative cost makes
    /// shortest-path search loop forever, so it is refused up front.)
    #[error("invalid length in edge {edge}")]
    InvalidLength {
        /// Index of the offending edge in the input.
        edge: usize,
    },
}
/// Why an argument was refused. The field is a static name from this crate.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum InputError {
    /// A tolerance, radius or budget was NaN, infinite or negative.
    #[error("invalid numeric parameter `{field}`")]
    InvalidParameter {
        /// Which argument.
        field: &'static str,
    },
    /// Two parallel arrays differ in length.
    #[error("length mismatch in `{field}`")]
    LengthMismatch {
        /// Which argument.
        field: &'static str,
    },
    /// An index points outside the data it indexes.
    #[error("index out of range in `{field}`")]
    IndexOutOfRange {
        /// Which argument.
        field: &'static str,
    },
    /// A count or length is past the largest size the crate will allocate for.
    #[error("`{field}` is past the supported size")]
    TooLarge {
        /// Which argument.
        field: &'static str,
    },
}

/// Every error the crate can return.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum Error {
    /// See [`GpxError`].
    #[error(transparent)]
    Gpx(#[from] GpxError),
    /// See [`GraphError`].
    #[error(transparent)]
    Graph(#[from] GraphError),
    /// See [`InputError`].
    #[error(transparent)]
    Input(#[from] InputError),
}
