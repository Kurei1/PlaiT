//! Pluggable media source extractors, search, and offline track downloading.

pub mod innertube;
pub mod local;
pub mod ytdlp;

use plait_core::model::SourceKind;
use thiserror::Error;

pub use innertube::{ChannelPageResponse, RemoteChannelInfo, RemoteSearchResponse};
pub use local::{scan_files, scan_folder, LocalFileSource, AUDIO_EXTENSIONS};
pub use ytdlp::{find_cached_audio, webpage_url_for_track, FetchedPlaylist, RemoteTrackInfo, YtDlpSource};

/// Source resolution and download errors.
#[derive(Debug, Error)]
pub enum SourceError {
    #[error("unsupported source url: {0}")]
    UnsupportedUrl(String),

    #[error("yt-dlp was not found on PATH or in settings. Install yt-dlp or select its executable in Settings to import/search YouTube & SoundCloud.")]
    YtDlpNotFound,

    #[error("source command failed: {0}")]
    ProcessFailed(String),

    #[error("failed to parse source metadata: {0}")]
    ParseFailed(String),
}

/// Trait implemented by media extractors (YouTube/SoundCloud via yt-dlp, local files, etc.).
pub trait MediaSource: Send + Sync {
    /// Unique identifier for this source provider.
    fn id(&self) -> &'static str;

    /// Logical source kind handled by this provider.
    fn kind(&self) -> SourceKind;

    /// Returns true if this provider can resolve the given URL or path.
    fn supports(&self, input: &str) -> bool;
}

/// Dynamic registry of active media sources.
#[derive(Default)]
pub struct SourceRegistry {
    sources: Vec<Box<dyn MediaSource>>,
}

impl SourceRegistry {
    /// Creates an empty source registry.
    pub fn new() -> Self {
        Self::default()
    }

    /// Creates a registry pre-populated with built-in local and yt-dlp sources.
    pub fn with_defaults() -> Self {
        let mut reg = Self::new();
        reg.register(Box::new(LocalFileSource));
        reg.register(Box::new(YtDlpSource::default()));
        reg
    }

    /// Registers a new media source implementation.
    pub fn register(&mut self, source: Box<dyn MediaSource>) {
        self.sources.push(source);
    }

    /// Returns the number of registered sources.
    pub fn len(&self) -> usize {
        self.sources.len()
    }

    /// Returns true if no sources are registered.
    pub fn is_empty(&self) -> bool {
        self.sources.is_empty()
    }

    /// Lists `(id, kind)` metadata for UI/diagnostics.
    pub fn list_meta(&self) -> Vec<(&'static str, SourceKind)> {
        self.sources.iter().map(|s| (s.id(), s.kind())).collect()
    }
}
