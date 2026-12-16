//! Core error types for PlaiT domain operations.

use thiserror::Error;

/// Top-level error type for core domain operations.
#[derive(Debug, Error)]
pub enum CoreError {
    #[error("invalid backup format: {0}")]
    InvalidBackup(String),

    #[error("unsupported backup version {found} (max supported: {max_supported})")]
    UnsupportedVersion { found: u32, max_supported: u32 },

    #[error("json error: {0}")]
    Json(#[from] serde_json::Error),

    #[error("validation error: {0}")]
    Validation(String),
}
