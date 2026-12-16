//! Storage-layer error types.

use plait_core::error::CoreError;
use thiserror::Error;

/// Errors returned by SQLite, settings persistence, and cache operations.
#[derive(Debug, Error)]
pub enum StorageError {
    #[error("sqlite error: {0}")]
    Sqlite(#[from] rusqlite::Error),

    #[error("io error: {0}")]
    Io(#[from] std::io::Error),

    #[error("failed to parse settings toml: {0}")]
    TomlDe(#[from] toml::de::Error),

    #[error("failed to serialize settings toml: {0}")]
    TomlSer(#[from] toml::ser::Error),

    #[error("core error: {0}")]
    Core(#[from] CoreError),
}
