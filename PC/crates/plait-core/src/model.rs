//! Domain data structures for PlaiT PC, aligned with PlaiT Android's Room entities.

use serde::{Deserialize, Serialize};
use std::collections::HashSet;

/// Reserved playlist ID for built-in Favourites (shared with Android).
pub const FAVOURITES_PLAYLIST_ID: &str = "plait_favourites";

/// Default preset name created for every playlist (shared with Android).
pub const DEFAULT_PRESET_NAME: &str = "Original";

/// Supported media source identifiers.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SourceKind {
    YouTube,
    SoundCloud,
    Local,
}

impl SourceKind {
    /// Returns the lowercase wire identifier used in JSON and SQLite.
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::YouTube => "youtube",
            Self::SoundCloud => "soundcloud",
            Self::Local => "local",
        }
    }

    /// Parses a source identifier loosely, defaulting to `YouTube` for unknown remote strings.
    pub fn from_str_loose(raw: &str) -> Self {
        let lower = raw.trim().to_ascii_lowercase();
        if lower == "soundcloud" || lower == "sc" {
            Self::SoundCloud
        } else if lower == "local" {
            Self::Local
        } else {
            Self::YouTube
        }
    }
}

/// Playlist metadata matching Android's `PlaylistEntity`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Playlist {
    pub playlist_id: String,
    pub title: String,
    pub source_url: String,
    pub last_synced_at: i64,
    pub sort_order: i32,
    pub custom_cover_uri: Option<String>,
}

/// Playlist summary with computed track count and cover URL.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PlaylistSummary {
    pub playlist: Playlist,
    pub track_count: usize,
    pub cover_url: Option<String>,
}

/// Track record matching Android's `TrackEntity`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Track {
    pub id: i64,
    pub playlist_id: String,
    pub video_id: String,
    pub title: String,
    pub channel: String,
    pub duration_seconds: i64,
    pub thumbnail_url: Option<String>,
    pub blur_thumb: bool,
    pub local_uri: Option<String>,
    pub size_bytes: i64,
}

/// Offline downloaded track metadata matching Android's `DownloadedTrackEntity`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DownloadedTrack {
    pub video_id: String,
    pub local_path: String,
    pub mime_type: String,
    pub size_bytes: i64,
    pub downloaded_at: i64,
}

/// Named ordering/visibility preset for a playlist matching Android's `PresetEntity`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Preset {
    pub preset_id: i64,
    pub playlist_id: String,
    pub name: String,
    pub created_at: i64,
}

/// Cross-reference entry linking a preset to a track with position and hidden flag.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PresetTrackRef {
    pub preset_id: i64,
    pub track_id: i64,
    pub position: i32,
    pub is_hidden: bool,
}

/// Joined track + preset ordering/visibility row for UI display.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PresetTrackRow {
    pub track: Track,
    pub position: i32,
    pub is_hidden: bool,
}

/// Per-track start/stop keyframes and fade curves matching Android's `TrackKeyframeEntity`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TrackKeyframe {
    pub track_id: i64,
    pub start_ms: Option<i64>,
    pub start_fade_enabled: bool,
    pub start_fade_ms: i64,
    pub start_db: i32,
    pub stop_ms: Option<i64>,
    pub stop_fade_enabled: bool,
    pub stop_fade_ms: i64,
}

impl Default for TrackKeyframe {
    fn default() -> Self {
        Self {
            track_id: 0,
            start_ms: None,
            start_fade_enabled: false,
            start_fade_ms: 2500,
            start_db: -60,
            stop_ms: None,
            stop_fade_enabled: false,
            stop_fade_ms: 2500,
        }
    }
}

/// Followed creator record matching Android's `FollowedCreator`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FollowedCreator {
    pub id: String,
    pub name: String,
    pub channel_url: String,
    pub avatar_url: String,
    pub source: SourceKind,
}

/// Local track search hit paired with its parent playlist title.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TrackSearchHit {
    pub track: Track,
    pub playlist_title: String,
}

/// Normalises song titles so "X - Song (Lyrics)" and "X - Song (Official Video)" compare equal.
pub struct TitleNormalizer;

impl TitleNormalizer {
    const NOISE: &'static [&'static str] = &[
        "lyrics",
        "lyric",
        "lyrical",
        "official",
        "video",
        "music",
        "audio",
        "hd",
        "hq",
        "4k",
        "visualizer",
        "visualiser",
        "with",
        "ft",
        "feat",
        "featuring",
        "remastered",
        "mv",
    ];

    /// Produces a normalized comparison key for duplicate detection.
    pub fn key(title: &str) -> String {
        let noise: HashSet<&'static str> = Self::NOISE.iter().copied().collect();
        let cleaned: String = title
            .to_lowercase()
            .chars()
            .map(|c| if c.is_alphanumeric() { c } else { ' ' })
            .collect();
        cleaned
            .split_whitespace()
            .filter(|tok| !tok.is_empty() && !noise.contains(tok))
            .collect::<Vec<_>>()
            .join(" ")
    }
}
