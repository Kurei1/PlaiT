//! Android `plait.backup` v2 and `plait.playlist` v1 JSON serialization and parsing.

use crate::error::CoreError;
use crate::model::{
    FollowedCreator, Preset, PresetTrackRef, SourceKind, Track, TrackKeyframe,
};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

/// Backup format identifier shared with PlaiT Android (`FullBackup.FORMAT`).
pub const BACKUP_FORMAT: &str = "plait.backup";

/// Backup schema version shared with PlaiT Android (`FullBackup.VERSION`).
pub const BACKUP_VERSION: u32 = 2;

/// Single-playlist share format identifier (`PlaylistShare.FORMAT`).
pub const PLAYLIST_SHARE_FORMAT: &str = "plait.playlist";

/// Single-playlist share schema version (`PlaylistShare.VERSION`).
pub const PLAYLIST_SHARE_VERSION: u32 = 1;

/// Selection flags controlling which sections are exported or imported.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BackupSelection {
    pub playlists: bool,
    pub presets: bool,
    pub favourites: bool,
    pub following: bool,
    pub keyframes_and_blurs: bool,
}

impl Default for BackupSelection {
    fn default() -> Self {
        Self {
            playlists: true,
            presets: true,
            favourites: true,
            following: true,
            keyframes_and_blurs: true,
        }
    }
}

impl BackupSelection {
    /// Returns true if at least one category is selected.
    pub fn any_selected(&self) -> bool {
        self.playlists
            || self.presets
            || self.favourites
            || self.following
            || self.keyframes_and_blurs
    }
}

/// Counts of items present in a backup or database export preview.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct BackupCounts {
    pub playlists: usize,
    pub presets: usize,
    pub favourites: usize,
    pub following: usize,
    pub keyframes_and_blurs: usize,
}

/// Portable representation of a track within a backup archive.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SharedTrack {
    pub video_id: String,
    pub title: String,
    pub channel: String,
    pub duration_seconds: i64,
    pub thumbnail_url: Option<String>,
    /// Keyframe values (`track_id` is rebound on import).
    pub keyframe: Option<TrackKeyframe>,
    pub blur_thumb: bool,
}

/// Portable representation of a preset: `(video_id, is_hidden)` entries in order.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SharedPreset {
    pub name: String,
    pub entries: Vec<(String, bool)>,
}

/// Portable representation of a playlist with its tracks and presets.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SharedPlaylist {
    pub playlist_id: String,
    pub title: String,
    pub source_url: String,
    pub tracks: Vec<SharedTrack>,
    pub presets: Vec<SharedPreset>,
}

/// Standalone presets targeting a playlist that was not itself included in the export.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BackupPlaylistPresets {
    pub playlist_id: String,
    pub playlist_title: String,
    pub presets: Vec<SharedPreset>,
}

/// Parsed representation of either `plait.backup` v2 or legacy `plait.playlist` v1.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedBackup {
    pub is_legacy_single_playlist: bool,
    pub playlists: Vec<SharedPlaylist>,
    pub standalone_presets: Vec<BackupPlaylistPresets>,
    pub favourites: Option<SharedPlaylist>,
    pub following: Vec<FollowedCreator>,
    pub keyframe_count: usize,
}

impl ParsedBackup {
    /// Total number of presets across full playlists and standalone presets.
    pub fn total_preset_count(&self) -> usize {
        self.playlists.iter().map(|p| p.presets.len()).sum::<usize>()
            + self
                .standalone_presets
                .iter()
                .map(|p| p.presets.len())
                .sum::<usize>()
    }

    /// Number of tracks inside the favourites playlist, if included.
    pub fn favourite_track_count(&self) -> usize {
        self.favourites.as_ref().map(|f| f.tracks.len()).unwrap_or(0)
    }
}

/// Summary returned after importing a backup into local storage.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SelectiveImportSummary {
    pub playlists_imported: usize,
    pub tracks_imported: usize,
    pub presets_imported: usize,
    pub favourites_imported: usize,
    pub following_imported: usize,
    pub keyframes_imported: usize,
}

impl SelectiveImportSummary {
    /// Formats a user-facing summary string matching PlaiT Android.
    pub fn format_summary(&self) -> String {
        let mut parts = Vec::new();
        if self.playlists_imported > 0 {
            let p_word = if self.playlists_imported == 1 {
                "playlist"
            } else {
                "playlists"
            };
            parts.push(format!(
                "{} {p_word} ({} tracks)",
                self.playlists_imported, self.tracks_imported
            ));
        }
        if self.presets_imported > 0 {
            let word = if self.presets_imported == 1 {
                "preset"
            } else {
                "presets"
            };
            parts.push(format!("{} {word}", self.presets_imported));
        }
        if self.favourites_imported > 0 {
            let word = if self.favourites_imported == 1 {
                "favorite"
            } else {
                "favorites"
            };
            parts.push(format!("{} {word}", self.favourites_imported));
        }
        if self.following_imported > 0 {
            parts.push(format!("{} following", self.following_imported));
        }
        if self.keyframes_imported > 0 {
            let kf_word = if self.keyframes_imported == 1 {
                "keyframe"
            } else {
                "keyframes"
            };
            let b_word = if self.keyframes_imported == 1 {
                "blur"
            } else {
                "blurs"
            };
            parts.push(format!("{} {kf_word}/{b_word}", self.keyframes_imported));
        }
        if parts.is_empty() {
            "Nothing new to import.".to_string()
        } else {
            format!("Imported {}", parts.join(", "))
        }
    }
}

// ── Wire JSON structs matching Android camelCase keys ──────────────────────────

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WireKeyframes {
    #[serde(default)]
    start_ms: Option<i64>,
    #[serde(default)]
    start_fade_enabled: bool,
    #[serde(default = "default_fade_ms")]
    start_fade_ms: i64,
    #[serde(default = "default_start_db")]
    start_db: i32,
    #[serde(default)]
    stop_ms: Option<i64>,
    #[serde(default)]
    stop_fade_enabled: bool,
    #[serde(default = "default_fade_ms")]
    stop_fade_ms: i64,
}

fn default_fade_ms() -> i64 {
    2500
}

fn default_start_db() -> i32 {
    -60
}

impl WireKeyframes {
    fn into_track_keyframe(self) -> TrackKeyframe {
        TrackKeyframe {
            track_id: 0,
            start_ms: self.start_ms.map(|ms| ms.max(0)),
            start_fade_enabled: self.start_fade_enabled,
            start_fade_ms: self.start_fade_ms.clamp(0, 600_000),
            start_db: self.start_db.clamp(-60, 0),
            stop_ms: self.stop_ms.map(|ms| ms.max(0)),
            stop_fade_enabled: self.stop_fade_enabled,
            stop_fade_ms: self.stop_fade_ms.clamp(0, 600_000),
        }
    }
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WireTrack {
    video_id: String,
    #[serde(default = "default_untitled")]
    title: String,
    #[serde(default)]
    channel: String,
    #[serde(default)]
    duration_seconds: i64,
    #[serde(default)]
    thumbnail_url: Option<String>,
    #[serde(default, skip_serializing_if = "is_false")]
    blur_thumb: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    keyframes: Option<WireKeyframes>,
}

fn default_untitled() -> String {
    "Untitled".to_string()
}

fn is_false(b: &bool) -> bool {
    !*b
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WirePresetEntry {
    video_id: String,
    #[serde(default)]
    hidden: bool,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WirePreset {
    #[serde(default = "default_preset_name")]
    name: String,
    #[serde(default)]
    order: Vec<WirePresetEntry>,
}

fn default_preset_name() -> String {
    "Preset".to_string()
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WirePlaylist {
    playlist_id: String,
    #[serde(default = "default_playlist_title")]
    title: String,
    #[serde(default)]
    source_url: String,
    #[serde(default)]
    tracks: Vec<WireTrack>,
    #[serde(default)]
    presets: Vec<WirePreset>,
}

fn default_playlist_title() -> String {
    "Playlist".to_string()
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WireStandalonePresets {
    playlist_id: String,
    #[serde(default)]
    playlist_title: String,
    #[serde(default)]
    presets: Vec<WirePreset>,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WireFollowedCreator {
    #[serde(default)]
    id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    channel_url: String,
    #[serde(default)]
    avatar_url: String,
    #[serde(default = "default_youtube_source")]
    source: String,
}

fn default_youtube_source() -> String {
    "youtube".to_string()
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WireFullBackup {
    format: String,
    version: u32,
    #[serde(default)]
    exported_at: i64,
    #[serde(default)]
    playlists: Vec<WirePlaylist>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    standalone_presets: Vec<WireStandalonePresets>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    favourites: Option<WirePlaylist>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    following: Vec<WireFollowedCreator>,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WireIncludes {
    presets: bool,
    keyframes: bool,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WirePlaylistShare {
    format: String,
    version: u32,
    #[serde(default = "default_min_reader")]
    min_reader_version: u32,
    #[serde(default)]
    exported_at: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    includes: Option<WireIncludes>,
    playlist_id: String,
    #[serde(default = "default_playlist_title")]
    title: String,
    #[serde(default)]
    source_url: String,
    #[serde(default)]
    tracks: Vec<WireTrack>,
    #[serde(default)]
    presets: Vec<WirePreset>,
}

fn default_min_reader() -> u32 {
    1
}

/// Input bundle used when encoding a playlist into wire JSON.
pub struct PlaylistExportInput<'a> {
    pub playlist_id: &'a str,
    pub title: &'a str,
    pub source_url: &'a str,
    pub tracks: &'a [Track],
    pub presets: &'a [(Preset, Vec<PresetTrackRef>)],
    pub keyframes: &'a [TrackKeyframe],
}

fn encode_presets_wire(
    tracks: &[Track],
    presets: &[(Preset, Vec<PresetTrackRef>)],
) -> Vec<WirePreset> {
    let id_to_video: HashMap<i64, &str> = tracks
        .iter()
        .map(|t| (t.id, t.video_id.as_str()))
        .collect();
    presets
        .iter()
        .map(|(preset, refs)| {
            let mut sorted_refs = refs.clone();
            sorted_refs.sort_by_key(|r| r.position);
            let order = sorted_refs
                .into_iter()
                .filter_map(|r| {
                    id_to_video.get(&r.track_id).map(|vid| WirePresetEntry {
                        video_id: (*vid).to_string(),
                        hidden: r.is_hidden,
                    })
                })
                .collect();
            WirePreset {
                name: preset.name.clone(),
                order,
            }
        })
        .collect()
}

fn encode_playlist_wire(
    input: &PlaylistExportInput<'_>,
    include_presets: bool,
    include_keyframes: bool,
) -> WirePlaylist {
    let kf_by_track: HashMap<i64, &TrackKeyframe> = input
        .keyframes
        .iter()
        .map(|k| (k.track_id, k))
        .collect();

    let tracks = input
        .tracks
        .iter()
        .map(|t| {
            let blur_thumb = include_keyframes && t.blur_thumb;
            let keyframes = if include_keyframes {
                kf_by_track.get(&t.id).map(|k| WireKeyframes {
                    start_ms: k.start_ms.map(|ms| ms.max(0)),
                    start_fade_enabled: k.start_fade_enabled,
                    start_fade_ms: k.start_fade_ms.clamp(0, 600_000),
                    start_db: k.start_db.clamp(-60, 0),
                    stop_ms: k.stop_ms.map(|ms| ms.max(0)),
                    stop_fade_enabled: k.stop_fade_enabled,
                    stop_fade_ms: k.stop_fade_ms.clamp(0, 600_000),
                })
            } else {
                None
            };
            let thumbnail_url = t
                .thumbnail_url
                .as_ref()
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
                .map(str::to_string);
            WireTrack {
                video_id: t.video_id.clone(),
                title: t.title.clone(),
                channel: t.channel.clone(),
                duration_seconds: t.duration_seconds,
                thumbnail_url,
                blur_thumb,
                keyframes,
            }
        })
        .collect();

    let presets = if include_presets {
        encode_presets_wire(input.tracks, input.presets)
    } else {
        Vec::new()
    };

    WirePlaylist {
        playlist_id: input.playlist_id.to_string(),
        title: input.title.to_string(),
        source_url: input.source_url.to_string(),
        tracks,
        presets,
    }
}

/// Encodes a full selective backup in Android `plait.backup` v2 JSON format.
pub fn encode_full_backup(
    playlists: &[PlaylistExportInput<'_>],
    standalone_presets: &[(&str, &str, &[Track], &[(Preset, Vec<PresetTrackRef>)])],
    favourites: Option<&PlaylistExportInput<'_>>,
    following: &[FollowedCreator],
    selection: &BackupSelection,
    exported_at_ms: i64,
) -> Result<String, CoreError> {
    let wire_playlists = if selection.playlists {
        playlists
            .iter()
            .map(|p| encode_playlist_wire(p, selection.presets, selection.keyframes_and_blurs))
            .collect()
    } else {
        Vec::new()
    };

    let wire_standalone = if selection.presets && !selection.playlists {
        standalone_presets
            .iter()
            .filter(|(_, _, _, presets)| !presets.is_empty())
            .map(|(pid, ptitle, tracks, presets)| WireStandalonePresets {
                playlist_id: (*pid).to_string(),
                playlist_title: (*ptitle).to_string(),
                presets: encode_presets_wire(tracks, presets),
            })
            .collect()
    } else {
        Vec::new()
    };

    let wire_favourites = if selection.favourites {
        favourites.map(|fav| {
            encode_playlist_wire(fav, selection.presets, selection.keyframes_and_blurs)
        })
    } else {
        None
    };

    let wire_following = if selection.following {
        following
            .iter()
            .map(|f| WireFollowedCreator {
                id: f.id.clone(),
                name: f.name.clone(),
                channel_url: f.channel_url.clone(),
                avatar_url: f.avatar_url.clone(),
                source: f.source.as_str().to_string(),
            })
            .collect()
    } else {
        Vec::new()
    };

    let root = WireFullBackup {
        format: BACKUP_FORMAT.to_string(),
        version: BACKUP_VERSION,
        exported_at: exported_at_ms,
        playlists: wire_playlists,
        standalone_presets: wire_standalone,
        favourites: wire_favourites,
        following: wire_following,
    };

    Ok(serde_json::to_string_pretty(&root)?)
}

/// Encodes a single playlist in Android `plait.playlist` v1 share JSON format.
pub fn encode_single_playlist(
    input: &PlaylistExportInput<'_>,
    include_presets: bool,
    include_keyframes: bool,
    exported_at_ms: i64,
) -> Result<String, CoreError> {
    let wire = encode_playlist_wire(input, include_presets, include_keyframes);
    let root = WirePlaylistShare {
        format: PLAYLIST_SHARE_FORMAT.to_string(),
        version: PLAYLIST_SHARE_VERSION,
        min_reader_version: PLAYLIST_SHARE_VERSION,
        exported_at: exported_at_ms,
        includes: Some(WireIncludes {
            presets: include_presets,
            keyframes: include_keyframes,
        }),
        playlist_id: wire.playlist_id,
        title: wire.title,
        source_url: wire.source_url,
        tracks: wire.tracks,
        presets: wire.presets,
    };
    Ok(serde_json::to_string_pretty(&root)?)
}

fn strip_code_fences_and_extract_json(raw: &str) -> Result<&str, CoreError> {
    let trimmed = raw.trim();
    let start = trimmed
        .find('{')
        .ok_or_else(|| CoreError::InvalidBackup("This doesn't look like a PlaiT backup file.".into()))?;
    let end = trimmed
        .rfind('}')
        .ok_or_else(|| CoreError::InvalidBackup("This doesn't look like a PlaiT backup file.".into()))?;
    if end <= start {
        return Err(CoreError::InvalidBackup(
            "This doesn't look like a PlaiT backup file.".into(),
        ));
    }
    Ok(&trimmed[start..=end])
}

fn wire_playlist_to_shared(w: WirePlaylist) -> SharedPlaylist {
    let tracks = w
        .tracks
        .into_iter()
        .map(|t| {
            let keyframe = t.keyframes.map(WireKeyframes::into_track_keyframe);
            let thumbnail_url = t.thumbnail_url.and_then(|s| {
                let tr = s.trim();
                if tr.is_empty() {
                    None
                } else {
                    Some(tr.to_string())
                }
            });
            SharedTrack {
                video_id: t.video_id,
                title: t.title,
                channel: t.channel,
                duration_seconds: t.duration_seconds.max(0),
                thumbnail_url,
                keyframe,
                blur_thumb: t.blur_thumb,
            }
        })
        .collect();

    let presets = w
        .presets
        .into_iter()
        .map(|p| SharedPreset {
            name: p.name,
            entries: p
                .order
                .into_iter()
                .map(|e| (e.video_id, e.hidden))
                .collect(),
        })
        .collect();

    SharedPlaylist {
        playlist_id: w.playlist_id,
        title: w.title,
        source_url: w.source_url,
        tracks,
        presets,
    }
}

/// Parses either a `plait.backup` v2 file or a legacy `plait.playlist` v1 share JSON.
pub fn parse_backup(raw: &str) -> Result<ParsedBackup, CoreError> {
    let json_slice = strip_code_fences_and_extract_json(raw)?;
    let probe: serde_json::Value = serde_json::from_str(json_slice)?;
    let format = probe
        .get("format")
        .and_then(|v| v.as_str())
        .unwrap_or_default();

    if format == PLAYLIST_SHARE_FORMAT {
        let share: WirePlaylistShare = serde_json::from_str(json_slice)?;
        if share.min_reader_version > PLAYLIST_SHARE_VERSION {
            return Err(CoreError::UnsupportedVersion {
                found: share.min_reader_version,
                max_supported: PLAYLIST_SHARE_VERSION,
            });
        }
        let sp = wire_playlist_to_shared(WirePlaylist {
            playlist_id: share.playlist_id,
            title: share.title,
            source_url: share.source_url,
            tracks: share.tracks,
            presets: share.presets,
        });
        let keyframe_count = sp
            .tracks
            .iter()
            .filter(|t| t.keyframe.is_some() || t.blur_thumb)
            .count();
        return Ok(ParsedBackup {
            is_legacy_single_playlist: true,
            playlists: vec![sp],
            standalone_presets: Vec::new(),
            favourites: None,
            following: Vec::new(),
            keyframe_count,
        });
    }

    if format != BACKUP_FORMAT {
        return Err(CoreError::InvalidBackup(
            "Unrecognized backup format. Please choose a PlaiT export file.".into(),
        ));
    }

    let full: WireFullBackup = serde_json::from_str(json_slice)?;
    if full.version > BACKUP_VERSION {
        return Err(CoreError::UnsupportedVersion {
            found: full.version,
            max_supported: BACKUP_VERSION,
        });
    }

    let playlists: Vec<SharedPlaylist> = full
        .playlists
        .into_iter()
        .map(wire_playlist_to_shared)
        .collect();

    let standalone_presets: Vec<BackupPlaylistPresets> = full
        .standalone_presets
        .into_iter()
        .filter_map(|s| {
            let presets: Vec<SharedPreset> = s
                .presets
                .into_iter()
                .map(|p| SharedPreset {
                    name: p.name,
                    entries: p
                        .order
                        .into_iter()
                        .map(|e| (e.video_id, e.hidden))
                        .collect(),
                })
                .collect();
            if presets.is_empty() {
                None
            } else {
                Some(BackupPlaylistPresets {
                    playlist_id: s.playlist_id,
                    playlist_title: s.playlist_title,
                    presets,
                })
            }
        })
        .collect();

    let favourites = full.favourites.map(wire_playlist_to_shared);

    let following: Vec<FollowedCreator> = full
        .following
        .into_iter()
        .filter_map(|f| {
            let name = f.name.trim().to_string();
            if name.is_empty() {
                return None;
            }
            let source = SourceKind::from_str_loose(&f.source);
            let id = if f.id.trim().is_empty() {
                format!("{}_{}", source.as_str(), name.to_lowercase())
            } else {
                f.id
            };
            Some(FollowedCreator {
                id,
                name,
                channel_url: f.channel_url,
                avatar_url: f.avatar_url,
                source,
            })
        })
        .collect();

    let keyframe_count = playlists
        .iter()
        .flat_map(|pl| pl.tracks.iter())
        .filter(|t| t.keyframe.is_some() || t.blur_thumb)
        .count()
        + favourites
            .as_ref()
            .map(|fav| {
                fav.tracks
                    .iter()
                    .filter(|t| t.keyframe.is_some() || t.blur_thumb)
                    .count()
            })
            .unwrap_or(0);

    Ok(ParsedBackup {
        is_legacy_single_playlist: false,
        playlists,
        standalone_presets,
        favourites,
        following,
        keyframe_count,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_track(id: i64, playlist_id: &str, video_id: &str, blur_thumb: bool) -> Track {
        Track {
            id,
            playlist_id: playlist_id.to_string(),
            video_id: video_id.to_string(),
            title: format!("Track {video_id}"),
            channel: "Kurei".to_string(),
            duration_seconds: 185,
            thumbnail_url: Some(format!("https://img.example/{video_id}.jpg")),
            blur_thumb,
            local_uri: None,
            size_bytes: 0,
        }
    }

    #[test]
    fn full_backup_round_trip() {
        let tracks = vec![
            sample_track(1, "pl_1", "yt_abc", true),
            sample_track(2, "pl_1", "sc_xyz", false),
        ];
        let presets = vec![(
            Preset {
                preset_id: 10,
                playlist_id: "pl_1".into(),
                name: "Chill Order".into(),
                created_at: 1000,
            },
            vec![
                PresetTrackRef {
                    preset_id: 10,
                    track_id: 2,
                    position: 0,
                    is_hidden: false,
                },
                PresetTrackRef {
                    preset_id: 10,
                    track_id: 1,
                    position: 1,
                    is_hidden: true,
                },
            ],
        )];
        let keyframes = vec![TrackKeyframe {
            track_id: 1,
            start_ms: Some(1500),
            start_fade_enabled: true,
            start_fade_ms: 3000,
            start_db: -48,
            stop_ms: Some(120_000),
            stop_fade_enabled: true,
            stop_fade_ms: 2500,
        }];
        let fav_tracks = vec![sample_track(3, "plait_favourites", "yt_fav", false)];
        let following = vec![FollowedCreator {
            id: "youtube_kurei".into(),
            name: "Kurei".into(),
            channel_url: "https://youtube.com/@kurei".into(),
            avatar_url: "https://img.example/avatar.jpg".into(),
            source: SourceKind::YouTube,
        }];

        let pl_input = PlaylistExportInput {
            playlist_id: "pl_1",
            title: "Night Mix",
            source_url: "https://youtube.com/playlist?list=1",
            tracks: &tracks,
            presets: &presets,
            keyframes: &keyframes,
        };
        let fav_input = PlaylistExportInput {
            playlist_id: "plait_favourites",
            title: "Favourites",
            source_url: "",
            tracks: &fav_tracks,
            presets: &[],
            keyframes: &[],
        };

        let json = encode_full_backup(
            &[pl_input],
            &[],
            Some(&fav_input),
            &following,
            &BackupSelection::default(),
            1_700_000_000_000,
        )
        .expect("encode should succeed");

        let parsed = parse_backup(&json).expect("parse should succeed");
        assert!(!parsed.is_legacy_single_playlist);
        assert_eq!(parsed.playlists.len(), 1);
        assert_eq!(parsed.playlists[0].title, "Night Mix");
        assert_eq!(parsed.playlists[0].tracks.len(), 2);
        assert!(parsed.playlists[0].tracks[0].blur_thumb);
        assert_eq!(
            parsed.playlists[0].tracks[0]
                .keyframe
                .as_ref()
                .and_then(|k| k.start_ms),
            Some(1500)
        );
        assert_eq!(parsed.total_preset_count(), 1);
        assert_eq!(
            parsed.playlists[0].presets[0].entries,
            vec![("sc_xyz".to_string(), false), ("yt_abc".to_string(), true)]
        );
        assert_eq!(parsed.favourite_track_count(), 1);
        assert_eq!(parsed.following.len(), 1);
        assert_eq!(parsed.keyframe_count, 1);
    }

    #[test]
    fn parse_legacy_single_playlist_with_code_fences() {
        let tracks = vec![sample_track(1, "pl_legacy", "yt_123", false)];
        let input = PlaylistExportInput {
            playlist_id: "pl_legacy",
            title: "Legacy List",
            source_url: "",
            tracks: &tracks,
            presets: &[],
            keyframes: &[],
        };
        let raw = format!(
            "```json\n{}\n```",
            encode_single_playlist(&input, true, true, 12345).unwrap()
        );
        let parsed = parse_backup(&raw).expect("legacy parse should succeed");
        assert!(parsed.is_legacy_single_playlist);
        assert_eq!(parsed.playlists.len(), 1);
        assert_eq!(parsed.playlists[0].playlist_id, "pl_legacy");
    }

    #[test]
    fn wire_keyframes_defaults_start_db_to_minus_60_and_clamps_values() {
        let json = r#"{
            "format": "plait.backup",
            "version": 2,
            "playlists": [{
                "playlistId": "pl_kf",
                "title": "KF Test",
                "tracks": [
                    {
                        "videoId": "vid_defaults",
                        "title": "Defaults",
                        "keyframes": {
                            "startMs": 1000,
                            "startFadeEnabled": true
                        }
                    },
                    {
                        "videoId": "vid_clamped",
                        "title": "Clamped",
                        "durationSeconds": -5,
                        "keyframes": {
                            "startMs": -250,
                            "startFadeEnabled": true,
                            "startFadeMs": -100,
                            "startDb": 15,
                            "stopMs": -90,
                            "stopFadeEnabled": true,
                            "stopFadeMs": 9999999
                        }
                    }
                ]
            }]
        }"#;

        let parsed = parse_backup(json).expect("backup should parse");
        let tracks = &parsed.playlists[0].tracks;

        let kf_def = tracks[0].keyframe.as_ref().unwrap();
        assert_eq!(kf_def.start_db, -60);
        assert_eq!(kf_def.start_fade_ms, 2500);
        assert_eq!(kf_def.stop_fade_ms, 2500);
        assert_eq!(kf_def.start_ms, Some(1000));

        assert_eq!(tracks[1].duration_seconds, 0);
        let kf_clamped = tracks[1].keyframe.as_ref().unwrap();
        assert_eq!(kf_clamped.start_ms, Some(0));
        assert_eq!(kf_clamped.start_fade_ms, 0);
        assert_eq!(kf_clamped.start_db, 0);
        assert_eq!(kf_clamped.stop_ms, Some(0));
        assert_eq!(kf_clamped.stop_fade_ms, 600_000);
    }
}
