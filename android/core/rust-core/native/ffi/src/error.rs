//! The one error type Kotlin sees.

use openhikes_core::error::{GpxError, GraphError, InputError};

/// Why a call failed. Variants carry only crate-chosen static names and
/// indices, never text from the caller's data, so a message is safe to log.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    /// A GPX file parsed but held no usable track point.
    #[error("GPX has no usable track points")]
    GpxNoUsablePoints,
    /// A GPX file went past a size, point or track limit.
    #[error("GPX exceeds an import limit")]
    GpxTooLarge,
    /// A GPX file held one usable point only.
    #[error("GPX has only one track point")]
    GpxTooShort,
    /// A GPX file was empty, not UTF-8, not well-formed, or used an unresolvable entity.
    #[error("GPX could not be read")]
    GpxUnreadable,
    /// A graph node has a NaN or infinite coordinate.
    #[error("graph node {node} has a non-finite coordinate")]
    GraphNonFiniteNode {
        /// Index of the node in the input list.
        node: u32,
    },
    /// A graph edge has a NaN, infinite or negative length.
    #[error("graph edge {edge} has an invalid length")]
    GraphInvalidLength {
        /// Index of the edge in the input list.
        edge: u32,
    },
    /// A number was NaN, infinite or negative where that is not allowed.
    #[error("invalid numeric parameter `{field}`")]
    InvalidParameter {
        /// Name of the argument.
        field: String,
    },
    /// Parallel arrays differ in length, or a flat coordinate list is odd.
    #[error("length mismatch in `{field}`")]
    LengthMismatch {
        /// Name of the argument.
        field: String,
    },
    /// An index points outside the data it indexes.
    #[error("index out of range in `{field}`")]
    IndexOutOfRange {
        /// Name of the argument.
        field: String,
    },
    /// A count or length is past the largest size the core will allocate for.
    #[error("`{field}` is past the supported size")]
    InputTooLarge {
        /// Name of the argument.
        field: String,
    },
}

/// Index of an input item, saturating (a list that long was refused earlier).
pub(crate) fn to_u32(value: usize) -> u32 {
    u32::try_from(value).unwrap_or(u32::MAX)
}

impl From<GpxError> for CoreError {
    fn from(error: GpxError) -> Self {
        match error {
            GpxError::NoUsablePoints => Self::GpxNoUsablePoints,
            GpxError::TooLarge => Self::GpxTooLarge,
            GpxError::TooShort => Self::GpxTooShort,
            GpxError::Unreadable => Self::GpxUnreadable,
        }
    }
}

impl From<GraphError> for CoreError {
    fn from(error: GraphError) -> Self {
        match error {
            GraphError::NonFiniteNode { node } => Self::GraphNonFiniteNode { node: to_u32(node) },
            GraphError::InvalidLength { edge } => Self::GraphInvalidLength { edge: to_u32(edge) },
        }
    }
}

impl From<InputError> for CoreError {
    fn from(error: InputError) -> Self {
        match error {
            InputError::InvalidParameter { field } => Self::InvalidParameter { field: field.to_owned() },
            InputError::LengthMismatch { field } => Self::LengthMismatch { field: field.to_owned() },
            InputError::IndexOutOfRange { field } => Self::IndexOutOfRange { field: field.to_owned() },
            InputError::TooLarge { field } => Self::InputTooLarge { field: field.to_owned() },
        }
    }
}
