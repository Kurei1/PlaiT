//! Application-wide event types for decoupled communication and extensions.

/// Events emitted by core services, playback, and library mutations.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AppEvent {
    /// Emitted when the workspace core initializes.
    Initialized,
    /// Emitted when playlists, tracks, or presets change on disk.
    LibraryChanged,
    /// Emitted when a specific playlist is created, synced, or edited.
    PlaylistUpdated { playlist_id: String },
    /// Emitted when the active playing track changes.
    TrackChanged { video_id: Option<String> },
    /// Emitted when playback starts or pauses.
    PlaybackStateChanged { is_playing: bool },
    /// Emitted when application settings are modified.
    SettingsChanged,
    /// Emitted after a backup archive is imported.
    BackupImported { summary: String },
}
