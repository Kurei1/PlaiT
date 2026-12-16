//! SQLite persistence mirroring PlaiT Android's Room schema and backup integration.

use crate::error::StorageError;
use plait_core::backup::{
    encode_full_backup, BackupSelection, ParsedBackup, PlaylistExportInput, SelectiveImportSummary,
    SharedPlaylist,
};
use plait_core::model::{
    DownloadedTrack, FollowedCreator, Playlist, PlaylistSummary, Preset, PresetTrackRef,
    PresetTrackRow, SourceKind, Track, TrackKeyframe, TrackSearchHit, DEFAULT_PRESET_NAME,
    FAVOURITES_PLAYLIST_ID,
};
use rusqlite::{params, Connection, OptionalExtension, Transaction};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::Path;
use std::time::Duration;

const CURRENT_SCHEMA_VERSION: i32 = 1;

const SCHEMA_SQL: &str = r#"
CREATE TABLE IF NOT EXISTS playlists (
    playlist_id TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL,
    source_url TEXT NOT NULL,
    last_synced_at INTEGER NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    custom_cover_uri TEXT
);

CREATE TABLE IF NOT EXISTS tracks (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    playlist_id TEXT NOT NULL,
    video_id TEXT NOT NULL,
    title TEXT NOT NULL,
    channel TEXT NOT NULL,
    duration_seconds INTEGER NOT NULL,
    thumbnail_url TEXT,
    blur_thumb INTEGER NOT NULL DEFAULT 0,
    local_uri TEXT,
    size_bytes INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY(playlist_id) REFERENCES playlists(playlist_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_tracks_playlist_id ON tracks(playlist_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_tracks_playlist_video ON tracks(playlist_id, video_id);

CREATE TABLE IF NOT EXISTS downloaded_tracks (
    video_id TEXT PRIMARY KEY NOT NULL,
    local_path TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    downloaded_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS presets (
    preset_id INTEGER PRIMARY KEY AUTOINCREMENT,
    playlist_id TEXT NOT NULL,
    name TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    FOREIGN KEY(playlist_id) REFERENCES playlists(playlist_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_presets_playlist_id ON presets(playlist_id);

CREATE TABLE IF NOT EXISTS track_keyframes (
    track_id INTEGER PRIMARY KEY NOT NULL,
    start_ms INTEGER,
    start_fade_enabled INTEGER NOT NULL,
    start_fade_ms INTEGER NOT NULL,
    start_db INTEGER NOT NULL,
    stop_ms INTEGER,
    stop_fade_enabled INTEGER NOT NULL,
    stop_fade_ms INTEGER NOT NULL,
    FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS preset_tracks (
    preset_id INTEGER NOT NULL,
    track_id INTEGER NOT NULL,
    position INTEGER NOT NULL,
    is_hidden INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY(preset_id, track_id),
    FOREIGN KEY(preset_id) REFERENCES presets(preset_id) ON DELETE CASCADE,
    FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_preset_tracks_track_id ON preset_tracks(track_id);

CREATE TABLE IF NOT EXISTS followed_creators (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    channel_url TEXT NOT NULL,
    avatar_url TEXT NOT NULL,
    source TEXT NOT NULL
);
"#;

/// Local SQLite database wrapper.
pub struct Database {
    conn: Connection,
}

impl Database {
    /// Opens or creates a persistent SQLite database at `path` with WAL mode enabled.
    pub fn open(path: &Path) -> Result<Self, StorageError> {
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let conn = Connection::open(path)?;
        conn.busy_timeout(Duration::from_millis(5000))?;
        conn.execute_batch(
            "PRAGMA foreign_keys = ON;
             PRAGMA journal_mode = WAL;
             PRAGMA synchronous = NORMAL;",
        )?;
        let db = Self { conn };
        db.migrate()?;
        Ok(db)
    }

    /// Opens an in-memory SQLite database (useful for tests and dry runs).
    pub fn open_in_memory() -> Result<Self, StorageError> {
        let conn = Connection::open_in_memory()?;
        conn.execute_batch("PRAGMA foreign_keys = ON;")?;
        let db = Self { conn };
        db.migrate()?;
        Ok(db)
    }

    fn migrate(&self) -> Result<(), StorageError> {
        let user_version: i32 = self
            .conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))?;
        if user_version < CURRENT_SCHEMA_VERSION {
            self.conn.execute_batch(SCHEMA_SQL)?;
            self.conn
                .execute_batch(&format!("PRAGMA user_version = {CURRENT_SCHEMA_VERSION};"))?;
        }
        Ok(())
    }

    // ── Playlists ──────────────────────────────────────────────────────────

    /// Inserts or updates a playlist row.
    pub fn upsert_playlist(&self, playlist: &Playlist) -> Result<(), StorageError> {
        let custom_cover_uri = playlist
            .custom_cover_uri
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty());
        self.conn.execute(
            "INSERT INTO playlists (playlist_id, title, source_url, last_synced_at, sort_order, custom_cover_uri)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(playlist_id) DO UPDATE SET
                 title = excluded.title,
                 source_url = excluded.source_url,
                 last_synced_at = excluded.last_synced_at,
                 sort_order = excluded.sort_order,
                 custom_cover_uri = COALESCE(excluded.custom_cover_uri, playlists.custom_cover_uri)",
            params![
                playlist.playlist_id,
                playlist.title,
                playlist.source_url,
                playlist.last_synced_at,
                playlist.sort_order,
                custom_cover_uri,
            ],
        )?;
        Ok(())
    }

    /// Fetches a single playlist by ID.
    pub fn get_playlist(&self, playlist_id: &str) -> Result<Option<Playlist>, StorageError> {
        let row = self
            .conn
            .query_row(
                "SELECT playlist_id, title, source_url, last_synced_at, sort_order, custom_cover_uri
                 FROM playlists WHERE playlist_id = ?1",
                params![playlist_id],
                |r| {
                    Ok(Playlist {
                        playlist_id: r.get(0)?,
                        title: r.get(1)?,
                        source_url: r.get(2)?,
                        last_synced_at: r.get(3)?,
                        sort_order: r.get(4)?,
                        custom_cover_uri: r.get(5)?,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }

    /// Lists all playlists ordered by `sort_order` and title, with track counts and cover URLs.
    pub fn list_playlist_summaries(&self) -> Result<Vec<PlaylistSummary>, StorageError> {
        let mut stmt = self.conn.prepare(
            "SELECT p.playlist_id, p.title, p.source_url, p.last_synced_at, p.sort_order, p.custom_cover_uri,
                    (SELECT COUNT(*) FROM tracks t WHERE t.playlist_id = p.playlist_id) AS track_count,
                    COALESCE(
                        NULLIF(TRIM(p.custom_cover_uri), ''),
                        (SELECT NULLIF(TRIM(t.thumbnail_url), '')
                         FROM tracks t
                         WHERE t.playlist_id = p.playlist_id
                           AND t.thumbnail_url IS NOT NULL
                           AND TRIM(t.thumbnail_url) != ''
                         ORDER BY t.id ASC
                         LIMIT 1)
                    ) AS cover_url
             FROM playlists p
             ORDER BY p.sort_order ASC, p.title COLLATE NOCASE ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            let count: i64 = r.get(6)?;
            Ok(PlaylistSummary {
                playlist: Playlist {
                    playlist_id: r.get(0)?,
                    title: r.get(1)?,
                    source_url: r.get(2)?,
                    last_synced_at: r.get(3)?,
                    sort_order: r.get(4)?,
                    custom_cover_uri: r.get(5)?,
                },
                track_count: count.max(0) as usize,
                cover_url: r.get(7)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    /// Updates a playlist's title and custom cover URI.
    pub fn update_playlist_meta(
        &self,
        playlist_id: &str,
        title: &str,
        custom_cover_uri: Option<&str>,
    ) -> Result<(), StorageError> {
        self.conn.execute(
            "UPDATE playlists SET title = ?1, custom_cover_uri = ?2 WHERE playlist_id = ?3",
            params![title, custom_cover_uri, playlist_id],
        )?;
        Ok(())
    }

    /// Updates a playlist's sort order.
    pub fn set_playlist_order(&self, playlist_id: &str, sort_order: i32) -> Result<(), StorageError> {
        self.conn.execute(
            "UPDATE playlists SET sort_order = ?1 WHERE playlist_id = ?2",
            params![sort_order, playlist_id],
        )?;
        Ok(())
    }

    /// Deletes a playlist (cascading to tracks, presets, preset_tracks, and track_keyframes).
    pub fn delete_playlist(&self, playlist_id: &str) -> Result<(), StorageError> {
        self.conn.execute(
            "DELETE FROM playlists WHERE playlist_id = ?1",
            params![playlist_id],
        )?;
        Ok(())
    }

    // ── Tracks ─────────────────────────────────────────────────────────────

    /// Inserts or updates a track within a playlist and returns its `id`.
    pub fn upsert_track(&self, track: &Track) -> Result<i64, StorageError> {
        upsert_track_conn(&self.conn, track)
    }

    /// Lists all tracks belonging to `playlist_id` ordered by insertion `id`.
    pub fn get_tracks(&self, playlist_id: &str) -> Result<Vec<Track>, StorageError> {
        let mut stmt = self.conn.prepare(
            "SELECT id, playlist_id, video_id, title, channel, duration_seconds, thumbnail_url, blur_thumb, local_uri, size_bytes
             FROM tracks WHERE playlist_id = ?1 ORDER BY id ASC",
        )?;
        let rows = stmt.query_map(params![playlist_id], map_track_row)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    /// Deletes a specific track from a playlist by `(playlist_id, video_id)`.
    pub fn delete_track_from_playlist(
        &self,
        playlist_id: &str,
        video_id: &str,
    ) -> Result<(), StorageError> {
        self.conn.execute(
            "DELETE FROM tracks WHERE playlist_id = ?1 AND video_id = ?2",
            params![playlist_id, video_id],
        )?;
        Ok(())
    }

    /// Updates `blur_thumb` across all playlist occurrences of `video_id`.
    pub fn set_blur_by_video_id(&self, video_id: &str, blur: bool) -> Result<(), StorageError> {
        self.conn.execute(
            "UPDATE tracks SET blur_thumb = ?1 WHERE video_id = ?2",
            params![i32::from(blur), video_id],
        )?;
        Ok(())
    }

    /// Updates `local_uri` and `size_bytes` across all playlist occurrences of `video_id`.
    pub fn set_local_uri_by_video_id(
        &self,
        video_id: &str,
        local_uri: Option<&str>,
        size_bytes: i64,
    ) -> Result<(), StorageError> {
        let normalized = local_uri.map(str::trim).filter(|s| !s.is_empty());
        self.conn.execute(
            "UPDATE tracks SET local_uri = ?1, size_bytes = ?2 WHERE video_id = ?3",
            params![normalized, size_bytes.max(0), video_id],
        )?;
        Ok(())
    }

    /// Clears `local_uri` and resets `size_bytes` to 0 across all occurrences of `video_id`.
    pub fn clear_local_uri_by_video_id(&self, video_id: &str) -> Result<(), StorageError> {
        self.set_local_uri_by_video_id(video_id, None, 0)
    }

    /// Searches tracks across all playlists by title or channel substring.
    pub fn search_tracks(&self, query: &str) -> Result<Vec<TrackSearchHit>, StorageError> {
        let escaped = escape_like_pattern(query.trim());
        let pattern = format!("%{escaped}%");
        let mut stmt = self.conn.prepare(
            "SELECT t.id, t.playlist_id, t.video_id, t.title, t.channel, t.duration_seconds,
                    t.thumbnail_url, t.blur_thumb, t.local_uri, t.size_bytes, p.title
             FROM tracks t
             INNER JOIN playlists p ON p.playlist_id = t.playlist_id
             WHERE t.title LIKE ?1 ESCAPE '\\' OR t.channel LIKE ?1 ESCAPE '\\'
             ORDER BY CASE WHEN p.playlist_id = ?2 THEN 1 ELSE 0 END, p.sort_order ASC, t.id ASC
             LIMIT 80",
        )?;
        let rows = stmt.query_map(params![pattern, FAVOURITES_PLAYLIST_ID], |r| {
            Ok(TrackSearchHit {
                track: map_track_row(r)?,
                playlist_title: r.get(10)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    // ── Presets ────────────────────────────────────────────────────────────

    /// Creates a new preset for `playlist_id` and returns its `preset_id`.
    pub fn create_preset(
        &self,
        playlist_id: &str,
        name: &str,
        created_at: i64,
    ) -> Result<i64, StorageError> {
        self.conn.execute(
            "INSERT INTO presets (playlist_id, name, created_at) VALUES (?1, ?2, ?3)",
            params![playlist_id, name, created_at],
        )?;
        Ok(self.conn.last_insert_rowid())
    }

    /// Lists all presets for `playlist_id` ordered by creation time and `preset_id`.
    pub fn list_presets(&self, playlist_id: &str) -> Result<Vec<Preset>, StorageError> {
        let mut stmt = self.conn.prepare(
            "SELECT preset_id, playlist_id, name, created_at
             FROM presets WHERE playlist_id = ?1 ORDER BY created_at ASC, preset_id ASC",
        )?;
        let rows = stmt.query_map(params![playlist_id], |r| {
            Ok(Preset {
                preset_id: r.get(0)?,
                playlist_id: r.get(1)?,
                name: r.get(2)?,
                created_at: r.get(3)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    /// Replaces the ordered track entries for a preset inside a transaction.
    pub fn set_preset_tracks(
        &mut self,
        preset_id: i64,
        entries: &[(i64, bool)],
    ) -> Result<(), StorageError> {
        let tx = self.conn.transaction()?;
        set_preset_tracks_tx(&tx, preset_id, entries)?;
        tx.commit()?;
        Ok(())
    }

    /// Returns the ordered tracks (and hidden flags) for a preset.
    pub fn get_preset_rows(&self, preset_id: i64) -> Result<Vec<PresetTrackRow>, StorageError> {
        let mut stmt = self.conn.prepare(
            "SELECT t.id, t.playlist_id, t.video_id, t.title, t.channel, t.duration_seconds,
                    t.thumbnail_url, t.blur_thumb, t.local_uri, t.size_bytes,
                    pt.position, pt.is_hidden
             FROM preset_tracks pt
             INNER JOIN tracks t ON t.id = pt.track_id
             WHERE pt.preset_id = ?1
             ORDER BY pt.position ASC",
        )?;
        let rows = stmt.query_map(params![preset_id], |r| {
            let hidden: i32 = r.get(11)?;
            Ok(PresetTrackRow {
                track: map_track_row(r)?,
                position: r.get(10)?,
                is_hidden: hidden != 0,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    /// Deletes a preset by ID.
    pub fn delete_preset(&self, preset_id: i64) -> Result<(), StorageError> {
        self.conn.execute(
            "DELETE FROM presets WHERE preset_id = ?1",
            params![preset_id],
        )?;
        Ok(())
    }

    // ── Keyframes ──────────────────────────────────────────────────────────

    /// Inserts or updates a track's keyframe configuration.
    pub fn upsert_keyframe(&self, kf: &TrackKeyframe) -> Result<(), StorageError> {
        upsert_keyframe_conn(&self.conn, kf)
    }

    /// Fetches a single track's keyframe configuration.
    pub fn get_keyframe(&self, track_id: i64) -> Result<Option<TrackKeyframe>, StorageError> {
        let row = self
            .conn
            .query_row(
                "SELECT track_id, start_ms, start_fade_enabled, start_fade_ms, start_db,
                        stop_ms, stop_fade_enabled, stop_fade_ms
                 FROM track_keyframes WHERE track_id = ?1",
                params![track_id],
                map_keyframe_row,
            )
            .optional()?;
        Ok(row)
    }

    /// Fetches all keyframes belonging to tracks in `playlist_id`.
    pub fn get_keyframes_for_playlist(
        &self,
        playlist_id: &str,
    ) -> Result<Vec<TrackKeyframe>, StorageError> {
        let mut stmt = self.conn.prepare(
            "SELECT k.track_id, k.start_ms, k.start_fade_enabled, k.start_fade_ms, k.start_db,
                    k.stop_ms, k.stop_fade_enabled, k.stop_fade_ms
             FROM track_keyframes k
             INNER JOIN tracks t ON t.id = k.track_id
             WHERE t.playlist_id = ?1",
        )?;
        let rows = stmt.query_map(params![playlist_id], map_keyframe_row)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    /// Deletes a track's keyframe configuration.
    pub fn delete_keyframe(&self, track_id: i64) -> Result<(), StorageError> {
        self.conn.execute(
            "DELETE FROM track_keyframes WHERE track_id = ?1",
            params![track_id],
        )?;
        Ok(())
    }

    // ── Downloads ──────────────────────────────────────────────────────────

    /// Records or updates an offline downloaded track.
    pub fn upsert_downloaded(&self, dl: &DownloadedTrack) -> Result<(), StorageError> {
        self.conn.execute(
            "INSERT INTO downloaded_tracks (video_id, local_path, mime_type, size_bytes, downloaded_at)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(video_id) DO UPDATE SET
                 local_path = excluded.local_path,
                 mime_type = excluded.mime_type,
                 size_bytes = excluded.size_bytes,
                 downloaded_at = excluded.downloaded_at",
            params![
                dl.video_id,
                dl.local_path,
                dl.mime_type,
                dl.size_bytes,
                dl.downloaded_at
            ],
        )?;
        Ok(())
    }

    /// Fetches download metadata for `video_id`.
    pub fn get_downloaded(&self, video_id: &str) -> Result<Option<DownloadedTrack>, StorageError> {
        let row = self
            .conn
            .query_row(
                "SELECT video_id, local_path, mime_type, size_bytes, downloaded_at
                 FROM downloaded_tracks WHERE video_id = ?1",
                params![video_id],
                |r| {
                    Ok(DownloadedTrack {
                        video_id: r.get(0)?,
                        local_path: r.get(1)?,
                        mime_type: r.get(2)?,
                        size_bytes: r.get(3)?,
                        downloaded_at: r.get(4)?,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }

    /// Lists all downloaded `video_id`s.
    pub fn list_downloaded_video_ids(&self) -> Result<Vec<String>, StorageError> {
        let mut stmt = self
            .conn
            .prepare("SELECT video_id FROM downloaded_tracks ORDER BY downloaded_at DESC")?;
        let rows = stmt.query_map([], |r| r.get(0))?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    /// Deletes a downloaded track record.
    pub fn delete_downloaded(&self, video_id: &str) -> Result<(), StorageError> {
        self.conn.execute(
            "DELETE FROM downloaded_tracks WHERE video_id = ?1",
            params![video_id],
        )?;
        Ok(())
    }

    // ── Following ──────────────────────────────────────────────────────────

    /// Follows or updates a creator entry.
    pub fn upsert_followed_creator(&self, creator: &FollowedCreator) -> Result<(), StorageError> {
        self.conn.execute(
            "INSERT INTO followed_creators (id, name, channel_url, avatar_url, source)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(id) DO UPDATE SET
                 name = excluded.name,
                 channel_url = excluded.channel_url,
                 avatar_url = excluded.avatar_url,
                 source = excluded.source",
            params![
                creator.id,
                creator.name,
                creator.channel_url,
                creator.avatar_url,
                creator.source.as_str(),
            ],
        )?;
        Ok(())
    }

    /// Lists all followed creators ordered by name.
    pub fn list_followed_creators(&self) -> Result<Vec<FollowedCreator>, StorageError> {
        let mut stmt = self.conn.prepare(
            "SELECT id, name, channel_url, avatar_url, source
             FROM followed_creators ORDER BY name COLLATE NOCASE ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            let source_raw: String = r.get(4)?;
            Ok(FollowedCreator {
                id: r.get(0)?,
                name: r.get(1)?,
                channel_url: r.get(2)?,
                avatar_url: r.get(3)?,
                source: SourceKind::from_str_loose(&source_raw),
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }

    /// Removes a followed creator by ID.
    pub fn unfollow_creator(&self, id: &str) -> Result<(), StorageError> {
        self.conn.execute(
            "DELETE FROM followed_creators WHERE id = ?1",
            params![id],
        )?;
        Ok(())
    }

    // ── Backup Export / Import ─────────────────────────────────────────────

    /// Exports selected categories into Android `plait.backup` v2 JSON
    /// inside a deferred read transaction for point-in-time snapshot consistency.
    pub fn export_backup(
        &self,
        selection: &BackupSelection,
        exported_at_ms: i64,
    ) -> Result<String, StorageError> {
        let tx = self.conn.unchecked_transaction()?;
        let summaries = self.list_playlist_summaries()?;
        struct LoadedPlaylist {
            playlist: Playlist,
            tracks: Vec<Track>,
            presets: Vec<(Preset, Vec<PresetTrackRef>)>,
            keyframes: Vec<TrackKeyframe>,
        }

        let mut regular = Vec::new();
        let mut favourites_loaded: Option<LoadedPlaylist> = None;

        for summary in summaries {
            let tracks = self.get_tracks(&summary.playlist.playlist_id)?;
            let preset_list = self.list_presets(&summary.playlist.playlist_id)?;
            let mut presets = Vec::with_capacity(preset_list.len());
            for p in preset_list {
                let refs = self.get_preset_refs(p.preset_id)?;
                presets.push((p, refs));
            }
            let keyframes = self.get_keyframes_for_playlist(&summary.playlist.playlist_id)?;
            let is_fav = summary.playlist.playlist_id == FAVOURITES_PLAYLIST_ID;
            let loaded = LoadedPlaylist {
                playlist: summary.playlist,
                tracks,
                presets,
                keyframes,
            };
            if is_fav {
                favourites_loaded = Some(loaded);
            } else {
                regular.push(loaded);
            }
        }

        let playlist_inputs: Vec<PlaylistExportInput<'_>> = regular
            .iter()
            .map(|lp| PlaylistExportInput {
                playlist_id: &lp.playlist.playlist_id,
                title: &lp.playlist.title,
                source_url: &lp.playlist.source_url,
                tracks: &lp.tracks,
                presets: &lp.presets,
                keyframes: &lp.keyframes,
            })
            .collect();

        let standalone_inputs: Vec<(&str, &str, &[Track], &[(Preset, Vec<PresetTrackRef>)])> =
            if selection.presets && !selection.playlists {
                regular
                    .iter()
                    .map(|lp| {
                        (
                            lp.playlist.playlist_id.as_str(),
                            lp.playlist.title.as_str(),
                            lp.tracks.as_slice(),
                            lp.presets.as_slice(),
                        )
                    })
                    .collect()
            } else {
                Vec::new()
            };

        let fav_input = favourites_loaded.as_ref().map(|lp| PlaylistExportInput {
            playlist_id: &lp.playlist.playlist_id,
            title: &lp.playlist.title,
            source_url: &lp.playlist.source_url,
            tracks: &lp.tracks,
            presets: &lp.presets,
            keyframes: &lp.keyframes,
        });

        let following = if selection.following {
            self.list_followed_creators()?
        } else {
            Vec::new()
        };
        tx.commit()?;

        let json = encode_full_backup(
            &playlist_inputs,
            &standalone_inputs,
            fav_input.as_ref(),
            &following,
            selection,
            exported_at_ms,
        )?;
        Ok(json)
    }

    /// Imports selected categories from a parsed backup inside a single SQLite transaction.
    pub fn import_backup(
        &mut self,
        parsed: &ParsedBackup,
        selection: &BackupSelection,
        now_ms: i64,
    ) -> Result<SelectiveImportSummary, StorageError> {
        let tx = self.conn.transaction()?;
        let mut summary = SelectiveImportSummary::default();

        if selection.playlists {
            for sp in &parsed.playlists {
                if sp.playlist_id == FAVOURITES_PLAYLIST_ID {
                    continue;
                }
                let (tracks_added, presets_added, kf_added) = import_shared_playlist_tx(
                    &tx,
                    sp,
                    selection.presets,
                    selection.keyframes_and_blurs,
                    now_ms,
                )?;
                summary.playlists_imported += 1;
                summary.tracks_imported += tracks_added;
                summary.presets_imported += presets_added;
                summary.keyframes_imported += kf_added;
            }
        }

        // Import standalone presets (or presets on existing playlists when playlists toggle is off).
        if selection.presets && !selection.playlists {
            for sp in &parsed.playlists {
                if sp.playlist_id == FAVOURITES_PLAYLIST_ID {
                    continue;
                }
                if playlist_exists_tx(&tx, &sp.playlist_id)? {
                    summary.presets_imported +=
                        import_presets_for_existing_playlist_tx(&tx, &sp.playlist_id, &sp.presets, now_ms)?;
                }
            }
            for st in &parsed.standalone_presets {
                if playlist_exists_tx(&tx, &st.playlist_id)? {
                    summary.presets_imported += import_presets_for_existing_playlist_tx(
                        &tx,
                        &st.playlist_id,
                        &st.presets,
                        now_ms,
                    )?;
                }
            }
        }

        if selection.favourites {
            if let Some(fav) = &parsed.favourites {
                let (tracks_added, presets_added, kf_added) = import_shared_playlist_tx(
                    &tx,
                    fav,
                    selection.presets,
                    selection.keyframes_and_blurs,
                    now_ms,
                )?;
                summary.favourites_imported += tracks_added;
                summary.presets_imported += presets_added;
                summary.keyframes_imported += kf_added;
            }
        }

        if selection.following {
            for creator in &parsed.following {
                tx.execute(
                    "INSERT INTO followed_creators (id, name, channel_url, avatar_url, source)
                     VALUES (?1, ?2, ?3, ?4, ?5)
                     ON CONFLICT(id) DO UPDATE SET
                         name = excluded.name,
                         channel_url = excluded.channel_url,
                         avatar_url = excluded.avatar_url,
                         source = excluded.source",
                    params![
                        creator.id,
                        creator.name,
                        creator.channel_url,
                        creator.avatar_url,
                        creator.source.as_str(),
                    ],
                )?;
                summary.following_imported += 1;
            }
        }

        // Apply keyframes & blurs onto already-existing tracks even when playlists wasn't selected.
        if selection.keyframes_and_blurs && !selection.playlists {
            for sp in &parsed.playlists {
                summary.keyframes_imported += apply_keyframes_for_existing_playlist_tx(&tx, sp)?;
            }
        }

        tx.commit()?;
        Ok(summary)
    }

    fn get_preset_refs(&self, preset_id: i64) -> Result<Vec<PresetTrackRef>, StorageError> {
        let mut stmt = self.conn.prepare(
            "SELECT preset_id, track_id, position, is_hidden
             FROM preset_tracks WHERE preset_id = ?1 ORDER BY position ASC",
        )?;
        let rows = stmt.query_map(params![preset_id], |r| {
            let hidden: i32 = r.get(3)?;
            Ok(PresetTrackRef {
                preset_id: r.get(0)?,
                track_id: r.get(1)?,
                position: r.get(2)?,
                is_hidden: hidden != 0,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(Into::into)
    }
}

// ── Internal SQL helpers ───────────────────────────────────────────────────────

fn map_track_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<Track> {
    let blur: i32 = r.get(7)?;
    Ok(Track {
        id: r.get(0)?,
        playlist_id: r.get(1)?,
        video_id: r.get(2)?,
        title: r.get(3)?,
        channel: r.get(4)?,
        duration_seconds: r.get(5)?,
        thumbnail_url: r.get(6)?,
        blur_thumb: blur != 0,
        local_uri: r.get(8)?,
        size_bytes: r.get(9)?,
    })
}

fn map_keyframe_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<TrackKeyframe> {
    let sf: i32 = r.get(2)?;
    let ef: i32 = r.get(6)?;
    Ok(TrackKeyframe {
        track_id: r.get(0)?,
        start_ms: r.get(1)?,
        start_fade_enabled: sf != 0,
        start_fade_ms: r.get(3)?,
        start_db: r.get(4)?,
        stop_ms: r.get(5)?,
        stop_fade_enabled: ef != 0,
        stop_fade_ms: r.get(7)?,
    })
}

fn escape_like_pattern(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        match ch {
            '\\' | '%' | '_' => {
                out.push('\\');
                out.push(ch);
            }
            _ => out.push(ch),
        }
    }
    out
}

fn upsert_track_conn(conn: &Connection, track: &Track) -> Result<i64, StorageError> {
    let thumbnail_url = track
        .thumbnail_url
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());
    let local_uri = track
        .local_uri
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());
    conn.execute(
        "INSERT INTO tracks (playlist_id, video_id, title, channel, duration_seconds, thumbnail_url, blur_thumb, local_uri, size_bytes)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
         ON CONFLICT(playlist_id, video_id) DO UPDATE SET
             title = excluded.title,
             channel = excluded.channel,
             duration_seconds = excluded.duration_seconds,
             thumbnail_url = COALESCE(excluded.thumbnail_url, tracks.thumbnail_url),
             blur_thumb = MAX(tracks.blur_thumb, excluded.blur_thumb),
             local_uri = COALESCE(excluded.local_uri, tracks.local_uri),
             size_bytes = CASE WHEN excluded.size_bytes > 0 THEN excluded.size_bytes ELSE tracks.size_bytes END",
        params![
            track.playlist_id,
            track.video_id,
            track.title,
            track.channel,
            track.duration_seconds,
            thumbnail_url,
            i32::from(track.blur_thumb),
            local_uri,
            track.size_bytes.max(0),
        ],
    )?;
    let id: i64 = conn.query_row(
        "SELECT id FROM tracks WHERE playlist_id = ?1 AND video_id = ?2",
        params![track.playlist_id, track.video_id],
        |r| r.get(0),
    )?;
    Ok(id)
}

fn upsert_keyframe_conn(conn: &Connection, kf: &TrackKeyframe) -> Result<(), StorageError> {
    conn.execute(
        "INSERT INTO track_keyframes (track_id, start_ms, start_fade_enabled, start_fade_ms, start_db, stop_ms, stop_fade_enabled, stop_fade_ms)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
         ON CONFLICT(track_id) DO UPDATE SET
             start_ms = excluded.start_ms,
             start_fade_enabled = excluded.start_fade_enabled,
             start_fade_ms = excluded.start_fade_ms,
             start_db = excluded.start_db,
             stop_ms = excluded.stop_ms,
             stop_fade_enabled = excluded.stop_fade_enabled,
             stop_fade_ms = excluded.stop_fade_ms",
        params![
            kf.track_id,
            kf.start_ms,
            i32::from(kf.start_fade_enabled),
            kf.start_fade_ms,
            kf.start_db,
            kf.stop_ms,
            i32::from(kf.stop_fade_enabled),
            kf.stop_fade_ms,
        ],
    )?;
    Ok(())
}

fn set_preset_tracks_tx(
    tx: &Transaction<'_>,
    preset_id: i64,
    entries: &[(i64, bool)],
) -> Result<(), StorageError> {
    tx.execute(
        "DELETE FROM preset_tracks WHERE preset_id = ?1",
        params![preset_id],
    )?;
    let mut seen = HashSet::with_capacity(entries.len());
    let mut pos: i32 = 0;
    for &(track_id, is_hidden) in entries {
        if !seen.insert(track_id) {
            continue;
        }
        tx.execute(
            "INSERT INTO preset_tracks (preset_id, track_id, position, is_hidden)
             VALUES (?1, ?2, ?3, ?4)",
            params![preset_id, track_id, pos, i32::from(is_hidden)],
        )?;
        pos += 1;
    }
    Ok(())
}

fn playlist_exists_tx(tx: &Transaction<'_>, playlist_id: &str) -> Result<bool, StorageError> {
    let found: Option<i64> = tx
        .query_row(
            "SELECT 1 FROM playlists WHERE playlist_id = ?1",
            params![playlist_id],
            |r| r.get(0),
        )
        .optional()?;
    Ok(found.is_some())
}

fn import_shared_playlist_tx(
    tx: &Transaction<'_>,
    sp: &SharedPlaylist,
    include_presets: bool,
    include_keyframes: bool,
    now_ms: i64,
) -> Result<(usize, usize, usize), StorageError> {
    let existing_order: Option<i32> = tx
        .query_row(
            "SELECT sort_order FROM playlists WHERE playlist_id = ?1",
            params![sp.playlist_id],
            |r| r.get(0),
        )
        .optional()?;
    let sort_order = match existing_order {
        Some(o) => o,
        None => {
            let max_order: Option<i32> = tx
                .query_row("SELECT MAX(sort_order) FROM playlists", [], |r| r.get(0))
                .optional()?
                .flatten();
            max_order.map(|m| m + 1).unwrap_or(0)
        }
    };

    tx.execute(
        "INSERT INTO playlists (playlist_id, title, source_url, last_synced_at, sort_order, custom_cover_uri)
         VALUES (?1, ?2, ?3, ?4, ?5, NULL)
         ON CONFLICT(playlist_id) DO UPDATE SET
             title = excluded.title,
             source_url = CASE WHEN excluded.source_url != '' THEN excluded.source_url ELSE playlists.source_url END,
             last_synced_at = excluded.last_synced_at",
        params![sp.playlist_id, sp.title, sp.source_url, now_ms, sort_order],
    )?;

    let mut video_to_id: HashMap<String, i64> = HashMap::new();
    let mut track_ids_in_order = Vec::with_capacity(sp.tracks.len());
    let mut tracks_imported = 0usize;
    let mut keyframes_imported = 0usize;

    for st in &sp.tracks {
        let track = Track {
            id: 0,
            playlist_id: sp.playlist_id.clone(),
            video_id: st.video_id.clone(),
            title: st.title.clone(),
            channel: st.channel.clone(),
            duration_seconds: st.duration_seconds,
            thumbnail_url: st.thumbnail_url.clone(),
            blur_thumb: include_keyframes && st.blur_thumb,
            local_uri: None,
            size_bytes: 0,
        };
        let tid = upsert_track_conn(tx, &track)?;
        tracks_imported += 1;
        video_to_id.insert(st.video_id.clone(), tid);
        track_ids_in_order.push(tid);

        if include_keyframes {
            if st.blur_thumb {
                keyframes_imported += 1;
            }
            if let Some(kf) = &st.keyframe {
                let mut bound = kf.clone();
                bound.track_id = tid;
                upsert_keyframe_conn(tx, &bound)?;
                if !st.blur_thumb {
                    keyframes_imported += 1;
                }
            }
        }
    }

    let mut presets_imported = 0usize;
    if include_presets && !sp.presets.is_empty() {
        presets_imported =
            import_presets_for_existing_playlist_tx(tx, &sp.playlist_id, &sp.presets, now_ms)?;
    } else if !track_ids_in_order.is_empty() {
        // Ensure a default "Original" preset exists if none exist yet.
        let existing_preset: Option<i64> = tx
            .query_row(
                "SELECT preset_id FROM presets WHERE playlist_id = ?1 LIMIT 1",
                params![sp.playlist_id],
                |r| r.get(0),
            )
            .optional()?;
        if existing_preset.is_none() {
            tx.execute(
                "INSERT INTO presets (playlist_id, name, created_at) VALUES (?1, ?2, ?3)",
                params![sp.playlist_id, DEFAULT_PRESET_NAME, now_ms],
            )?;
            let pid = tx.last_insert_rowid();
            let entries: Vec<(i64, bool)> = track_ids_in_order.into_iter().map(|id| (id, false)).collect();
            set_preset_tracks_tx(tx, pid, &entries)?;
        }
    }

    Ok((tracks_imported, presets_imported, keyframes_imported))
}

fn import_presets_for_existing_playlist_tx(
    tx: &Transaction<'_>,
    playlist_id: &str,
    presets: &[plait_core::backup::SharedPreset],
    now_ms: i64,
) -> Result<usize, StorageError> {
    let mut video_to_id: HashMap<String, i64> = HashMap::new();
    let mut all_track_ids = Vec::new();
    {
        let mut stmt =
            tx.prepare("SELECT id, video_id FROM tracks WHERE playlist_id = ?1 ORDER BY id ASC")?;
        let mut rows = stmt.query(params![playlist_id])?;
        while let Some(r) = rows.next()? {
            let id: i64 = r.get(0)?;
            let vid: String = r.get(1)?;
            video_to_id.insert(vid, id);
            all_track_ids.push(id);
        }
    }

    let mut imported = 0usize;
    for sp in presets {
        let existing_pid: Option<i64> = tx
            .query_row(
                "SELECT preset_id FROM presets WHERE playlist_id = ?1 AND name = ?2",
                params![playlist_id, sp.name],
                |r| r.get(0),
            )
            .optional()?;

        let preset_id = match existing_pid {
            Some(pid) => pid,
            None => {
                tx.execute(
                    "INSERT INTO presets (playlist_id, name, created_at) VALUES (?1, ?2, ?3)",
                    params![playlist_id, sp.name, now_ms],
                )?;
                tx.last_insert_rowid()
            }
        };

        let mut seen = HashSet::new();
        let mut entries = Vec::new();
        for (vid, hidden) in &sp.entries {
            if let Some(&tid) = video_to_id.get(vid) {
                if seen.insert(tid) {
                    entries.push((tid, *hidden));
                }
            }
        }
        // Append any tracks present in the playlist that weren't in the preset snapshot.
        for tid in &all_track_ids {
            if seen.insert(*tid) {
                entries.push((*tid, false));
            }
        }
        set_preset_tracks_tx(tx, preset_id, &entries)?;
        imported += 1;
    }

    Ok(imported)
}

fn apply_keyframes_for_existing_playlist_tx(
    tx: &Transaction<'_>,
    sp: &SharedPlaylist,
) -> Result<usize, StorageError> {
    let mut applied = 0usize;
    for st in &sp.tracks {
        let tid: Option<i64> = tx
            .query_row(
                "SELECT id FROM tracks WHERE playlist_id = ?1 AND video_id = ?2",
                params![sp.playlist_id, st.video_id],
                |r| r.get(0),
            )
            .optional()?;
        if let Some(tid) = tid {
            if st.blur_thumb {
                tx.execute(
                    "UPDATE tracks SET blur_thumb = 1 WHERE id = ?1",
                    params![tid],
                )?;
                applied += 1;
            }
            if let Some(kf) = &st.keyframe {
                let mut bound = kf.clone();
                bound.track_id = tid;
                upsert_keyframe_conn(tx, &bound)?;
                if !st.blur_thumb {
                    applied += 1;
                }
            }
        }
    }
    Ok(applied)
}

#[cfg(test)]
mod tests {
    use super::*;
    use plait_core::backup::parse_backup;

    fn make_playlist(id: &str, title: &str, sort_order: i32) -> Playlist {
        Playlist {
            playlist_id: id.to_string(),
            title: title.to_string(),
            source_url: format!("https://youtube.com/playlist?list={id}"),
            last_synced_at: 1000,
            sort_order,
            custom_cover_uri: None,
        }
    }

    fn make_track(playlist_id: &str, video_id: &str, title: &str, blur: bool) -> Track {
        Track {
            id: 0,
            playlist_id: playlist_id.to_string(),
            video_id: video_id.to_string(),
            title: title.to_string(),
            channel: "Kurei".to_string(),
            duration_seconds: 210,
            thumbnail_url: Some(format!("https://img.example/{video_id}.jpg")),
            blur_thumb: blur,
            local_uri: None,
            size_bytes: 0,
        }
    }

    #[test]
    fn sqlite_crud_cascade_search_and_presets() {
        let mut db = Database::open_in_memory().unwrap();
        db.upsert_playlist(&make_playlist("pl_1", "Synthwave", 0))
            .unwrap();
        let t1 = db
            .upsert_track(&make_track("pl_1", "yt_1", "Midnight Drive", false))
            .unwrap();
        let t2 = db
            .upsert_track(&make_track("pl_1", "yt_2", "Neon Rain", true))
            .unwrap();

        let summaries = db.list_playlist_summaries().unwrap();
        assert_eq!(summaries.len(), 1);
        assert_eq!(summaries[0].track_count, 2);

        let pid = db.create_preset("pl_1", "Workout", 500).unwrap();
        db.set_preset_tracks(pid, &[(t2, false), (t1, true)])
            .unwrap();
        let rows = db.get_preset_rows(pid).unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].track.video_id, "yt_2");
        assert!(!rows[0].is_hidden);
        assert_eq!(rows[1].track.video_id, "yt_1");
        assert!(rows[1].is_hidden);

        let hits = db.search_tracks("Neon").unwrap();
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].playlist_title, "Synthwave");

        // Cascade delete clears tracks & presets
        db.delete_playlist("pl_1").unwrap();
        assert!(db.get_tracks("pl_1").unwrap().is_empty());
        assert!(db.list_presets("pl_1").unwrap().is_empty());
    }

    #[test]
    fn end_to_end_backup_export_and_import_between_databases() {
        let mut db1 = Database::open_in_memory().unwrap();
        db1.upsert_playlist(&make_playlist("pl_main", "Main Mix", 0))
            .unwrap();
        let t1 = db1
            .upsert_track(&make_track("pl_main", "yt_a", "Track A", true))
            .unwrap();
        let t2 = db1
            .upsert_track(&make_track("pl_main", "sc_b", "Track B", false))
            .unwrap();

        let preset_id = db1.create_preset("pl_main", "Focus", 200).unwrap();
        db1.set_preset_tracks(preset_id, &[(t2, false), (t1, true)])
            .unwrap();
        db1.upsert_keyframe(&TrackKeyframe {
            track_id: t1,
            start_ms: Some(1200),
            start_fade_enabled: true,
            start_fade_ms: 2500,
            start_db: -40,
            stop_ms: Some(180_000),
            stop_fade_enabled: true,
            stop_fade_ms: 3000,
        })
        .unwrap();

        db1.upsert_playlist(&make_playlist(FAVOURITES_PLAYLIST_ID, "Favourites", 1))
            .unwrap();
        db1.upsert_track(&make_track(FAVOURITES_PLAYLIST_ID, "yt_fav", "Fav Song", false))
            .unwrap();

        db1.upsert_followed_creator(&FollowedCreator {
            id: "youtube_kurei".into(),
            name: "Kurei".into(),
            channel_url: "https://youtube.com/@kurei".into(),
            avatar_url: "https://img.example/a.jpg".into(),
            source: SourceKind::YouTube,
        })
        .unwrap();

        let selection = BackupSelection::default();
        let exported_json = db1.export_backup(&selection, 1_700_000_000_000).unwrap();
        let parsed = parse_backup(&exported_json).unwrap();

        let mut db2 = Database::open_in_memory().unwrap();
        let summary = db2.import_backup(&parsed, &selection, 1_700_000_001_000).unwrap();
        assert_eq!(summary.playlists_imported, 1);
        assert_eq!(summary.tracks_imported, 2);
        assert_eq!(summary.presets_imported, 1);
        assert_eq!(summary.favourites_imported, 1);
        assert_eq!(summary.following_imported, 1);
        assert_eq!(summary.keyframes_imported, 1);

        let db2_tracks = db2.get_tracks("pl_main").unwrap();
        assert_eq!(db2_tracks.len(), 2);
        assert!(db2_tracks[0].blur_thumb);
        let kf = db2.get_keyframe(db2_tracks[0].id).unwrap().unwrap();
        assert_eq!(kf.start_ms, Some(1200));
        assert_eq!(kf.start_db, -40);

        let db2_presets = db2.list_presets("pl_main").unwrap();
        assert_eq!(db2_presets.len(), 1);
        assert_eq!(db2_presets[0].name, "Focus");
        let rows = db2.get_preset_rows(db2_presets[0].preset_id).unwrap();
        assert_eq!(rows[0].track.video_id, "sc_b");
        assert!(rows[1].is_hidden);

        assert_eq!(db2.get_tracks(FAVOURITES_PLAYLIST_ID).unwrap().len(), 1);
        assert_eq!(db2.list_followed_creators().unwrap().len(), 1);
    }

    #[test]
    fn schema_user_version_and_pragmas_configured() {
        let dir = std::env::temp_dir().join("plait_db_pragma_version_test");
        let _ = fs::remove_dir_all(&dir);
        let db_path = dir.join("library.db");

        {
            let db = Database::open(&db_path).unwrap();
            let ver: i32 = db
                .conn
                .query_row("PRAGMA user_version", [], |r| r.get(0))
                .unwrap();
            assert_eq!(ver, CURRENT_SCHEMA_VERSION);
            let sync_mode: i32 = db
                .conn
                .query_row("PRAGMA synchronous", [], |r| r.get(0))
                .unwrap();
            assert_eq!(sync_mode, 1); // NORMAL
            let journal_mode: String = db
                .conn
                .query_row("PRAGMA journal_mode", [], |r| r.get(0))
                .unwrap();
            assert_eq!(journal_mode.to_ascii_lowercase(), "wal");
            db.upsert_playlist(&make_playlist("pl_1", "Saved", 0)).unwrap();
        }

        // Re-opening an already-migrated DB preserves user_version and existing data.
        {
            let db = Database::open(&db_path).unwrap();
            let ver: i32 = db
                .conn
                .query_row("PRAGMA user_version", [], |r| r.get(0))
                .unwrap();
            assert_eq!(ver, CURRENT_SCHEMA_VERSION);
            assert!(db.get_playlist("pl_1").unwrap().is_some());
        }

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn upsert_track_preserves_local_uri_size_and_blur() {
        let db = Database::open_in_memory().unwrap();
        db.upsert_playlist(&make_playlist("pl_1", "Mix", 0)).unwrap();

        let mut initial = make_track("pl_1", "yt_1", "Old Title", true);
        initial.local_uri = Some("/offline/yt_1.m4a".to_string());
        initial.size_bytes = 4_200_000;
        let id1 = db.upsert_track(&initial).unwrap();

        // Simulate remote playlist refresh where blur_thumb=false, local_uri=None, size_bytes=0.
        let mut refresh = make_track("pl_1", "yt_1", "Updated Title", false);
        refresh.thumbnail_url = Some("".to_string());
        refresh.local_uri = None;
        refresh.size_bytes = 0;
        let id2 = db.upsert_track(&refresh).unwrap();
        assert_eq!(id1, id2);

        let tracks = db.get_tracks("pl_1").unwrap();
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].title, "Updated Title");
        assert!(tracks[0].blur_thumb);
        assert_eq!(tracks[0].local_uri.as_deref(), Some("/offline/yt_1.m4a"));
        assert_eq!(tracks[0].size_bytes, 4_200_000);
        assert_eq!(
            tracks[0].thumbnail_url.as_deref(),
            Some("https://img.example/yt_1.jpg")
        );

        // Explicit helpers still allow clearing or updating blur / local_uri.
        db.set_blur_by_video_id("yt_1", false).unwrap();
        db.clear_local_uri_by_video_id("yt_1").unwrap();
        let after_clear = db.get_tracks("pl_1").unwrap();
        assert!(!after_clear[0].blur_thumb);
        assert_eq!(after_clear[0].local_uri, None);
        assert_eq!(after_clear[0].size_bytes, 0);
    }

    #[test]
    fn set_preset_tracks_deduplicates_track_ids() {
        let mut db = Database::open_in_memory().unwrap();
        db.upsert_playlist(&make_playlist("pl_1", "Mix", 0)).unwrap();
        let t1 = db.upsert_track(&make_track("pl_1", "yt_1", "One", false)).unwrap();
        let t2 = db.upsert_track(&make_track("pl_1", "yt_2", "Two", false)).unwrap();
        let pid = db.create_preset("pl_1", "Custom", 100).unwrap();

        db.set_preset_tracks(pid, &[(t1, false), (t2, true), (t1, true), (t2, false)])
            .unwrap();
        let rows = db.get_preset_rows(pid).unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].track.id, t1);
        assert_eq!(rows[0].position, 0);
        assert!(!rows[0].is_hidden);
        assert_eq!(rows[1].track.id, t2);
        assert_eq!(rows[1].position, 1);
        assert!(rows[1].is_hidden);
    }

    #[test]
    fn search_tracks_escapes_like_wildcards() {
        let db = Database::open_in_memory().unwrap();
        db.upsert_playlist(&make_playlist("pl_1", "Mix", 0)).unwrap();
        db.upsert_track(&make_track("pl_1", "v1", "100% Pure", false))
            .unwrap();
        db.upsert_track(&make_track("pl_1", "v2", "1000 Pure", false))
            .unwrap();
        db.upsert_track(&make_track("pl_1", "v3", "track_one", false))
            .unwrap();
        db.upsert_track(&make_track("pl_1", "v4", "trackXone", false))
            .unwrap();
        db.upsert_track(&make_track("pl_1", "v5", r"path\mix", false))
            .unwrap();

        let pct_hits = db.search_tracks("100%").unwrap();
        assert_eq!(pct_hits.len(), 1);
        assert_eq!(pct_hits[0].track.video_id, "v1");

        let under_hits = db.search_tracks("_one").unwrap();
        assert_eq!(under_hits.len(), 1);
        assert_eq!(under_hits[0].track.video_id, "v3");

        let slash_hits = db.search_tracks(r"path\").unwrap();
        assert_eq!(slash_hits.len(), 1);
        assert_eq!(slash_hits[0].track.video_id, "v5");
    }

    #[test]
    fn list_playlist_summaries_skips_empty_thumbnails() {
        let db = Database::open_in_memory().unwrap();
        let mut pl = make_playlist("pl_1", "Mix", 0);
        pl.custom_cover_uri = Some("   ".to_string());
        db.upsert_playlist(&pl).unwrap();

        let mut t1 = make_track("pl_1", "v1", "No Thumb", false);
        t1.thumbnail_url = Some("".to_string());
        db.upsert_track(&t1).unwrap();

        let mut t2 = make_track("pl_1", "v2", "Has Thumb", false);
        t2.thumbnail_url = Some("https://img.example/valid.jpg".to_string());
        db.upsert_track(&t2).unwrap();

        let summaries = db.list_playlist_summaries().unwrap();
        assert_eq!(summaries.len(), 1);
        assert_eq!(
            summaries[0].cover_url.as_deref(),
            Some("https://img.example/valid.jpg")
        );

        let mut pl_empty = make_playlist("pl_2", "Empty Thumbs", 1);
        pl_empty.custom_cover_uri = Some("".to_string());
        db.upsert_playlist(&pl_empty).unwrap();
        let mut t3 = make_track("pl_2", "v3", "Blank", false);
        t3.thumbnail_url = Some("".to_string());
        db.upsert_track(&t3).unwrap();

        let summaries2 = db.list_playlist_summaries().unwrap();
        assert_eq!(summaries2[1].cover_url, None);
    }

    #[test]
    fn upsert_playlist_ignores_blank_custom_cover_uri() {
        let db = Database::open_in_memory().unwrap();

        let mut initial = make_playlist("pl_1", "Initial", 0);
        initial.custom_cover_uri = Some("  https://img.example/cover.jpg  ".to_string());
        db.upsert_playlist(&initial).unwrap();
        assert_eq!(
            db.get_playlist("pl_1")
                .unwrap()
                .unwrap()
                .custom_cover_uri
                .as_deref(),
            Some("https://img.example/cover.jpg")
        );

        let mut empty_cover = make_playlist("pl_1", "Updated", 0);
        empty_cover.custom_cover_uri = Some("".to_string());
        db.upsert_playlist(&empty_cover).unwrap();
        assert_eq!(
            db.get_playlist("pl_1")
                .unwrap()
                .unwrap()
                .custom_cover_uri
                .as_deref(),
            Some("https://img.example/cover.jpg")
        );

        let mut whitespace_cover = make_playlist("pl_1", "Updated Again", 0);
        whitespace_cover.custom_cover_uri = Some("   \t\n  ".to_string());
        db.upsert_playlist(&whitespace_cover).unwrap();
        let saved = db.get_playlist("pl_1").unwrap().unwrap();
        assert_eq!(saved.title, "Updated Again");
        assert_eq!(
            saved.custom_cover_uri.as_deref(),
            Some("https://img.example/cover.jpg")
        );

        let mut brand_new_blank = make_playlist("pl_2", "Fresh", 1);
        brand_new_blank.custom_cover_uri = Some("   ".to_string());
        db.upsert_playlist(&brand_new_blank).unwrap();
        assert_eq!(
            db.get_playlist("pl_2").unwrap().unwrap().custom_cover_uri,
            None
        );
    }
}
