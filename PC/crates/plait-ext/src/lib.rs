//! Extension and plugin system allowing optional features to hook into PlaiT PC.

use plait_core::event::AppEvent;
use thiserror::Error;

/// Extension lifecycle errors.
#[derive(Debug, Error)]
pub enum ExtensionError {
    #[error("extension initialization failed: {0}")]
    InitFailed(String),
}

/// Trait implemented by optional PlaiT PC extensions (e.g., Discord RPC, Lyrics, Stats).
pub trait PlaitExtension: Send + Sync {
    /// Unique extension identifier.
    fn id(&self) -> &'static str;

    /// Display name shown in settings/UI.
    fn name(&self) -> &'static str;

    /// Short summary of what this extension provides.
    fn description(&self) -> &'static str {
        ""
    }

    /// Live status string rendered in the Extensions tab.
    fn status_summary(&self) -> String {
        "Active".to_string()
    }

    /// Called when a core application event is broadcast.
    fn on_event(&mut self, event: &AppEvent);
}

/// Built-in example extension tracking session playback & library events.
#[derive(Debug, Default)]
pub struct SessionStatsExtension {
    pub tracks_played: u64,
    pub backups_imported: u64,
    pub is_playing: bool,
    pub last_track_id: Option<String>,
}

impl PlaitExtension for SessionStatsExtension {
    fn id(&self) -> &'static str {
        "session_stats"
    }

    fn name(&self) -> &'static str {
        "Session Activity & Stats"
    }

    fn description(&self) -> &'static str {
        "Tracks session playback count and library events via the PlaiT EventBus."
    }

    fn status_summary(&self) -> String {
        let state = if self.is_playing { "Playing" } else { "Idle" };
        format!(
            "{state} · {} track changes · {} backups imported",
            self.tracks_played, self.backups_imported
        )
    }

    fn on_event(&mut self, event: &AppEvent) {
        match event {
            AppEvent::TrackChanged { video_id } => {
                if video_id.is_some() && *video_id != self.last_track_id {
                    self.tracks_played += 1;
                }
                self.last_track_id = video_id.clone();
            }
            AppEvent::PlaybackStateChanged { is_playing } => {
                self.is_playing = *is_playing;
            }
            AppEvent::BackupImported { .. } => {
                self.backups_imported += 1;
            }
            _ => {}
        }
    }
}

/// Registry holding active extensions.
#[derive(Default)]
pub struct ExtensionRegistry {
    extensions: Vec<Box<dyn PlaitExtension>>,
}

impl ExtensionRegistry {
    /// Creates an empty extension registry.
    pub fn new() -> Self {
        Self::default()
    }

    /// Creates a registry with built-in extensions registered.
    pub fn with_defaults() -> Self {
        let mut reg = Self::new();
        reg.register(Box::new(SessionStatsExtension::default()));
        reg
    }

    /// Registers an extension.
    pub fn register(&mut self, ext: Box<dyn PlaitExtension>) {
        self.extensions.push(ext);
    }

    /// Broadcasts an event to all registered extensions.
    pub fn dispatch(&mut self, event: &AppEvent) {
        for ext in &mut self.extensions {
            ext.on_event(event);
        }
    }

    /// Returns `(id, name, description, status_summary)` for every registered extension.
    pub fn summaries(&self) -> Vec<(&'static str, &'static str, &'static str, String)> {
        self.extensions
            .iter()
            .map(|e| (e.id(), e.name(), e.description(), e.status_summary()))
            .collect()
    }

    /// Returns the number of registered extensions.
    pub fn len(&self) -> usize {
        self.extensions.len()
    }

    /// Returns true if no extensions are registered.
    pub fn is_empty(&self) -> bool {
        self.extensions.is_empty()
    }
}
