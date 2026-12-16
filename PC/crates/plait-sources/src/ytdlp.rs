//! yt-dlp sidecar adapter for YouTube & SoundCloud playlist/track resolution, search, and downloads.

use crate::{MediaSource, SourceError};
use plait_core::model::SourceKind;
use serde::{Deserialize, Serialize};
use std::future::poll_fn;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::process::Stdio;
use std::task::Poll;
use std::time::Duration;
use tokio::io::{AsyncRead, ReadBuf};
use tokio::process::Command;

const TIMEOUT_RESOLVE_STREAM_SECS: u64 = 25;
const TIMEOUT_SEARCH_SECS: u64 = 35;
const TIMEOUT_CHANNEL_VIDEOS_SECS: u64 = 35;
const TIMEOUT_PLAYLIST_SECS: u64 = 45;
const TIMEOUT_DOWNLOAD_SECS: u64 = 120;

/// Result item returned from a remote playlist, link, or search query.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RemoteTrackInfo {
    pub video_id: String,
    pub title: String,
    pub channel: String,
    #[serde(default)]
    pub channel_url: Option<String>,
    pub duration_seconds: i64,
    pub thumbnail_url: Option<String>,
    pub webpage_url: String,
    pub source: SourceKind,
}

/// Fetched playlist or single-link resolution payload.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FetchedPlaylist {
    pub playlist_id: String,
    pub title: String,
    pub source_url: String,
    pub tracks: Vec<RemoteTrackInfo>,
}

/// yt-dlp sidecar source supporting YouTube & SoundCloud URLs.
#[derive(Debug, Default, Clone)]
pub struct YtDlpSource {
    pub custom_binary: Option<PathBuf>,
}

impl MediaSource for YtDlpSource {
    fn id(&self) -> &'static str {
        "yt_dlp"
    }

    fn kind(&self) -> SourceKind {
        SourceKind::YouTube
    }

    fn supports(&self, input: &str) -> bool {
        let lower = input.trim().to_ascii_lowercase();
        lower.contains("youtube.com")
            || lower.contains("youtu.be")
            || lower.contains("soundcloud.com")
            || lower.contains("snd.sc")
    }
}

impl YtDlpSource {
    /// Checks `custom` path, then next to the running executable, then searches `PATH`.
    pub fn detect_binary(custom: Option<&Path>) -> Option<PathBuf> {
        if let Some(p) = custom {
            if p.is_file() {
                return Some(p.to_path_buf());
            }
        }
        let exe_names: &[&str] = if cfg!(windows) {
            &["yt-dlp.exe", "yt-dlp"]
        } else {
            &["yt-dlp"]
        };
        if let Ok(cur_exe) = std::env::current_exe() {
            if let Some(exe_dir) = cur_exe.parent() {
                for dir in [exe_dir.to_path_buf(), exe_dir.join("bin")] {
                    for name in exe_names {
                        let candidate = dir.join(name);
                        if candidate.is_file() {
                            return Some(candidate);
                        }
                    }
                }
            }
        }
        if let Some(path_var) = std::env::var_os("PATH") {
            for dir in std::env::split_paths(&path_var) {
                for name in exe_names {
                    let candidate = dir.join(name);
                    if candidate.is_file() {
                        return Some(candidate);
                    }
                }
            }
        }
        None
    }

    fn resolve_bin(&self) -> Result<PathBuf, SourceError> {
        Self::detect_binary(self.custom_binary.as_deref()).ok_or(SourceError::YtDlpNotFound)
    }

    /// Resolves a YouTube or SoundCloud playlist or single track URL via `yt-dlp --flat-playlist --dump-single-json`.
    pub async fn fetch_playlist_or_track(&self, url: &str) -> Result<FetchedPlaylist, SourceError> {
        let bin = self.resolve_bin()?;
        let mut cmd = build_hidden_command(&bin);
        apply_network_flags(&mut cmd);
        cmd.args([
            "--flat-playlist",
            "--dump-single-json",
            "--no-warnings",
            "--ignore-errors",
            url.trim(),
        ]);
        let output = run_ytdlp_with_timeout(cmd, TIMEOUT_PLAYLIST_SECS, "playlist fetch").await?;

        if !output.status.success() {
            let stderr = String::from_utf8_lossy(&output.stderr);
            return Err(format_ytdlp_failure(
                &stderr,
                output.status,
                "playlist fetch",
            ));
        }

        let json: serde_json::Value = serde_json::from_slice(&output.stdout)
            .map_err(|e| SourceError::ParseFailed(e.to_string()))?;

        let source = if url.to_ascii_lowercase().contains("soundcloud") {
            SourceKind::SoundCloud
        } else {
            SourceKind::YouTube
        };

        if let Some(entries) = json.get("entries").and_then(|v| v.as_array()) {
            let pid = json
                .get("id")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(|id| format!("{}_{}", source.as_str(), id))
                .unwrap_or_else(|| format!("{}_pl", source.as_str()));
            let title = json
                .get("title")
                .and_then(|v| v.as_str())
                .unwrap_or("Imported Playlist")
                .to_string();

            let mut tracks = Vec::with_capacity(entries.len());
            for entry in entries {
                if let Some(t) = parse_entry(entry, source) {
                    tracks.push(t);
                }
            }
            Ok(FetchedPlaylist {
                playlist_id: pid,
                title,
                source_url: url.trim().to_string(),
                tracks,
            })
        } else {
            let single = parse_entry(&json, source)
                .ok_or_else(|| SourceError::ParseFailed("No playable track found".into()))?;
            Ok(FetchedPlaylist {
                playlist_id: format!("single_{}", single.video_id),
                title: single.title.clone(),
                source_url: url.trim().to_string(),
                tracks: vec![single],
            })
        }
    }

    /// Searches YouTube or SoundCloud via `yt-dlp` (`ytsearchN:` / `scsearchN:`).
    pub async fn search(
        &self,
        query: &str,
        source: Option<SourceKind>,
        limit: usize,
    ) -> Result<Vec<RemoteTrackInfo>, SourceError> {
        let bin = self.resolve_bin()?;
        let clean = query.trim();
        if clean.is_empty() {
            return Ok(Vec::new());
        }
        let n = limit.clamp(1, 20);
        match source {
            Some(SourceKind::YouTube) => {
                let spec = format!("ytsearch{n}:{clean}");
                run_single_search(&bin, SourceKind::YouTube, &spec).await
            }
            Some(SourceKind::SoundCloud) => {
                let spec = format!("scsearch{n}:{clean}");
                run_single_search(&bin, SourceKind::SoundCloud, &spec).await
            }
            _ => {
                let yt_spec = format!("ytsearch{n}:{clean}");
                let sc_spec = format!("scsearch{n}:{clean}");
                let (yt_res, sc_res) = tokio::join!(
                    run_single_search(&bin, SourceKind::YouTube, &yt_spec),
                    run_single_search(&bin, SourceKind::SoundCloud, &sc_spec),
                );
                combine_search_results(vec![yt_res, sc_res])
            }
        }
    }

    /// Fetches the latest uploaded tracks/videos from a channel or creator URL.
    pub async fn fetch_channel_videos(
        &self,
        channel_url: &str,
        limit: usize,
    ) -> Result<Vec<RemoteTrackInfo>, SourceError> {
        let bin = self.resolve_bin()?;
        let trimmed = channel_url.trim().trim_end_matches('/');
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }
        let lower = trimmed.to_ascii_lowercase();
        let target_url = if (lower.contains("youtube.com") || lower.contains("youtu.be"))
            && !lower.ends_with("/videos")
            && !lower.ends_with("/streams")
            && !lower.ends_with("/shorts")
            && !lower.ends_with("/playlists")
        {
            format!("{trimmed}/videos")
        } else {
            trimmed.to_string()
        };

        let n = limit.clamp(1, 20).to_string();
        let mut cmd = build_hidden_command(&bin);
        apply_network_flags(&mut cmd);
        cmd.args([
            "--flat-playlist",
            "--playlist-end",
            &n,
            "--dump-single-json",
            "--no-warnings",
            "--ignore-errors",
            &target_url,
        ]);
        let output = run_ytdlp_with_timeout(cmd, TIMEOUT_CHANNEL_VIDEOS_SECS, "channel fetch").await?;
        if !output.status.success() {
            let stderr = String::from_utf8_lossy(&output.stderr);
            return Err(format_ytdlp_failure(
                &stderr,
                output.status,
                "channel fetch",
            ));
        }
        let json: serde_json::Value = serde_json::from_slice(&output.stdout)
            .map_err(|e| SourceError::ParseFailed(e.to_string()))?;
        let source = if lower.contains("soundcloud") {
            SourceKind::SoundCloud
        } else {
            SourceKind::YouTube
        };
        let fallback_channel = json
            .get("channel")
            .or_else(|| json.get("uploader"))
            .or_else(|| json.get("title"))
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("")
            .to_string();

        let mut results = Vec::new();
        if let Some(entries) = json.get("entries").and_then(|v| v.as_array()) {
            for entry in entries {
                if let Some(mut item) = parse_entry(entry, source) {
                    if item.channel.is_empty() && !fallback_channel.is_empty() {
                        item.channel = fallback_channel.clone();
                    }
                    if item.channel_url.is_none() {
                        item.channel_url = Some(trimmed.to_string());
                    }
                    results.push(item);
                }
            }
        }
        Ok(results)
    }

    /// Resolves a direct streamable audio URL via `yt-dlp -g` without downloading the whole file.
    pub async fn resolve_stream_url(&self, url: &str) -> Result<String, SourceError> {
        let bin = self.resolve_bin()?;
        let mut cmd = build_hidden_command(&bin);
        apply_network_flags(&mut cmd);
        cmd.args([
            "-f",
            "bestaudio[ext=m4a][protocol=https]/bestaudio[protocol=https][acodec^=mp4a]/bestaudio[ext=mp3][protocol=https]/bestaudio[ext=ogg][protocol=https]/bestaudio[protocol=https]",
            "--no-playlist",
            "--no-warnings",
            "-g",
            url.trim(),
        ]);
        let output = run_ytdlp_with_timeout(cmd, TIMEOUT_RESOLVE_STREAM_SECS, "stream resolve").await?;

        if !output.status.success() {
            let stderr = String::from_utf8_lossy(&output.stderr);
            return Err(format_ytdlp_failure(
                &stderr,
                output.status,
                "stream resolve",
            ));
        }

        let stream_url = String::from_utf8_lossy(&output.stdout)
            .lines()
            .map(str::trim)
            .find(|line| {
                (line.starts_with("http://") || line.starts_with("https://"))
                    && !line.contains(".m3u8")
                    && !line.contains("manifest.googlevideo.com")
            })
            .map(str::to_string)
            .ok_or_else(|| SourceError::ParseFailed("No playable stream URL returned".into()))?;
        Ok(stream_url)
    }

    /// Ensures a Symphonia-playable local audio file exists in `cache_dir` for a cloud track.
    pub async fn ensure_playable_audio(
        &self,
        video_id: &str,
        url: &str,
        cache_dir: &Path,
    ) -> Result<PathBuf, SourceError> {
        if let Some(existing) = find_cached_audio(cache_dir, video_id) {
            return Ok(existing);
        }
        self.download_audio(url, cache_dir, video_id).await
    }

    /// Downloads an audio track in a Symphonia-native format (m4a/mp3/ogg/flac/wav) to `output_dir`.
    pub async fn download_audio(
        &self,
        url: &str,
        output_dir: &Path,
        video_id: &str,
    ) -> Result<PathBuf, SourceError> {
        let bin = self.resolve_bin()?;
        let safe_id = sanitize_video_id(video_id)?;
        std::fs::create_dir_all(output_dir)
            .map_err(|e| SourceError::ProcessFailed(e.to_string()))?;

        let mut partial_guard = PartialDownloadGuard::new(output_dir, &safe_id);

        let template = output_dir.join(format!("{safe_id}.%(ext)s"));
        let mut cmd = build_hidden_command(&bin);
        apply_network_flags(&mut cmd);
        cmd.args([
            "-f",
            "bestaudio[ext=m4a]/bestaudio[ext=mp3]/bestaudio[ext=ogg]/bestaudio[acodec^=mp4a]/bestaudio",
            "--no-playlist",
            "--no-warnings",
            "-o",
            &template.to_string_lossy(),
            "--print",
            "after_move:filepath",
            url,
        ]);

        let output = run_ytdlp_with_timeout(cmd, TIMEOUT_DOWNLOAD_SECS, "download").await?;

        if !output.status.success() {
            let stderr = String::from_utf8_lossy(&output.stderr);
            return Err(format_ytdlp_failure(&stderr, output.status, "download"));
        }

        cleanup_partial_downloads(output_dir, &safe_id);

        let printed = String::from_utf8_lossy(&output.stdout)
            .lines()
            .last()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(PathBuf::from);

        if let Some(p) = printed {
            if p.is_file() {
                partial_guard.disarm();
                return Ok(p);
            }
        }
        if let Some(existing) = find_cached_audio(output_dir, &safe_id) {
            partial_guard.disarm();
            return Ok(existing);
        }
        Err(SourceError::ProcessFailed(
            "Download completed but output audio file was not found.".into(),
        ))
    }
}

/// Resolves a playable webpage URL for a track's `video_id`.
pub fn webpage_url_for_track(video_id: &str, fallback_url: &str) -> Option<String> {
    if video_id.starts_with("local_") {
        return None;
    }
    if fallback_url.starts_with("http")
        && (fallback_url.contains("watch?v=")
            || fallback_url.contains("youtu.be/")
            || (fallback_url.contains("soundcloud.com/") && !fallback_url.ends_with("/sets")))
    {
        return Some(fallback_url.to_string());
    }
    if video_id.starts_with("sc_") {
        return None;
    }
    Some(format!("https://www.youtube.com/watch?v={video_id}"))
}

pub fn find_cached_audio(dir: &Path, video_id: &str) -> Option<PathBuf> {
    let safe_id = sanitize_video_id(video_id).ok()?;
    for ext in ["m4a", "mp3", "ogg", "flac", "wav", "aac", "opus"] {
        let p = dir.join(format!("{safe_id}.{ext}"));
        if p.is_file() {
            return Some(p);
        }
    }
    None
}

/// Strictly sanitizes a `video_id` for safe filename construction, rejecting empty/traversal-only inputs.
fn sanitize_video_id(video_id: &str) -> Result<String, SourceError> {
    let cleaned: String = video_id
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .collect();
    if cleaned.is_empty() {
        return Err(SourceError::UnsupportedUrl(
            "Invalid video_id for local cache filename".into(),
        ));
    }
    Ok(cleaned)
}

/// RAII guard that removes leftover partial files for `safe_id` if `download_audio`
/// fails, times out, or is cancelled/dropped externally before succeeding.
struct PartialDownloadGuard<'a> {
    output_dir: &'a Path,
    safe_id: &'a str,
    disarmed: bool,
}

impl<'a> PartialDownloadGuard<'a> {
    fn new(output_dir: &'a Path, safe_id: &'a str) -> Self {
        Self {
            output_dir,
            safe_id,
            disarmed: false,
        }
    }

    fn disarm(&mut self) {
        self.disarmed = true;
    }
}

impl Drop for PartialDownloadGuard<'_> {
    fn drop(&mut self) {
        if !self.disarmed {
            cleanup_partial_downloads(self.output_dir, self.safe_id);
        }
    }
}

/// Removes leftover `.part`, `.ytdl`, and `.tmp`/`.temp.` files for `safe_id` in `output_dir`.
fn cleanup_partial_downloads(output_dir: &Path, safe_id: &str) {
    let Ok(entries) = std::fs::read_dir(output_dir) else {
        return;
    };
    let prefix = format!("{safe_id}.");
    for entry in entries.flatten() {
        let path = entry.path();
        if !path.is_file() {
            continue;
        }
        let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
            continue;
        };
        if name.starts_with(&prefix)
            && (name.ends_with(".part")
                || name.ends_with(".ytdl")
                || name.ends_with(".tmp")
                || name.contains(".part-")
                || name.contains(".temp."))
        {
            remove_file_with_retry(&path);
        }
    }
}

fn remove_file_with_retry(path: &Path) {
    for attempt in 0..5 {
        match std::fs::remove_file(path) {
            Ok(()) => return,
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => return,
            Err(err)
                if attempt < 4
                    && (err.kind() == std::io::ErrorKind::PermissionDenied
                        || err.raw_os_error() == Some(32)) =>
            {
                std::thread::sleep(Duration::from_millis(25));
            }
            Err(_) => return,
        }
    }
}

fn apply_network_flags(cmd: &mut Command) {
    cmd.args([
        "--socket-timeout",
        "10",
        "--retries",
        "2",
        "--fragment-retries",
        "2",
    ]);
}

async fn read_pipe_to_end<R: AsyncRead + Unpin>(pipe: Option<R>) -> std::io::Result<Vec<u8>> {
    let Some(mut reader) = pipe else {
        return Ok(Vec::new());
    };
    let mut out = Vec::new();
    let mut buf = [0u8; 8192];
    loop {
        let n = poll_fn(|cx| {
            let mut read_buf = ReadBuf::new(&mut buf);
            match Pin::new(&mut reader).poll_read(cx, &mut read_buf) {
                Poll::Ready(Ok(())) => Poll::Ready(Ok(read_buf.filled().len())),
                Poll::Ready(Err(e)) => Poll::Ready(Err(e)),
                Poll::Pending => Poll::Pending,
            }
        })
        .await?;
        if n == 0 {
            return Ok(out);
        }
        out.extend_from_slice(&buf[..n]);
    }
}

async fn run_ytdlp_with_timeout(
    mut cmd: Command,
    timeout_secs: u64,
    action: &str,
) -> Result<std::process::Output, SourceError> {
    cmd.stdout(Stdio::piped());
    cmd.stderr(Stdio::piped());

    let mut child = cmd
        .spawn()
        .map_err(|e| SourceError::ProcessFailed(e.to_string()))?;
    let stdout_pipe = child.stdout.take();
    let stderr_pipe = child.stderr.take();

    let run_future = async {
        let (stdout_res, stderr_res, status_res) = tokio::join!(
            read_pipe_to_end(stdout_pipe),
            read_pipe_to_end(stderr_pipe),
            child.wait(),
        );
        let status = status_res?;
        let stdout = stdout_res?;
        let stderr = stderr_res?;
        Ok::<std::process::Output, std::io::Error>(std::process::Output {
            status,
            stdout,
            stderr,
        })
    };

    match tokio::time::timeout(Duration::from_secs(timeout_secs), run_future).await {
        Ok(res) => res.map_err(|e| SourceError::ProcessFailed(e.to_string())),
        Err(_) => {
            let _ = child.start_kill();
            let _ = tokio::time::timeout(Duration::from_secs(3), child.wait()).await;
            Err(SourceError::ProcessFailed(format!(
                "yt-dlp {action} timed out after {timeout_secs}s (check your network connection)"
            )))
        }
    }
}

fn is_network_error_text(msg: &str) -> bool {
    let lower = msg.to_ascii_lowercase();
    lower.contains("getaddrinfo")
        || lower.contains("failed to resolve")
        || lower.contains("name resolution")
        || lower.contains("network is unreachable")
        || lower.contains("connection refused")
        || lower.contains("connection reset")
        || lower.contains("timed out")
        || lower.contains("timeout")
        || lower.contains("unable to download webpage")
        || lower.contains("unable to connect")
        || lower.contains("no address associated")
        || lower.contains("offline")
}

fn format_ytdlp_failure(
    stderr: &str,
    status: std::process::ExitStatus,
    action: &str,
) -> SourceError {
    let trimmed = stderr.trim();
    if trimmed.is_empty() {
        return SourceError::ProcessFailed(format!("yt-dlp {action} exited with {status}"));
    }
    if is_network_error_text(trimmed) {
        return SourceError::ProcessFailed(format!(
            "Network/offline error during yt-dlp {action}: {trimmed}"
        ));
    }
    SourceError::ProcessFailed(trimmed.to_string())
}

async fn run_single_search(
    bin: &Path,
    kind: SourceKind,
    spec: &str,
) -> Result<Vec<RemoteTrackInfo>, SourceError> {
    let mut cmd = build_hidden_command(bin);
    apply_network_flags(&mut cmd);
    cmd.args([
        "--flat-playlist",
        "--dump-single-json",
        "--no-warnings",
        spec,
    ]);
    let output = run_ytdlp_with_timeout(cmd, TIMEOUT_SEARCH_SECS, "search").await?;
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        return Err(format_ytdlp_failure(&stderr, output.status, "search"));
    }
    let json: serde_json::Value = serde_json::from_slice(&output.stdout)
        .map_err(|e| SourceError::ParseFailed(e.to_string()))?;
    let mut results = Vec::new();
    if let Some(entries) = json.get("entries").and_then(|v| v.as_array()) {
        for entry in entries {
            if let Some(item) = parse_entry(entry, kind) {
                results.push(item);
            }
        }
    }
    Ok(results)
}

fn combine_search_results(
    outcomes: Vec<Result<Vec<RemoteTrackInfo>, SourceError>>,
) -> Result<Vec<RemoteTrackInfo>, SourceError> {
    let mut results = Vec::new();
    let mut any_ok = false;
    let mut errors = Vec::new();

    for outcome in outcomes {
        match outcome {
            Ok(items) => {
                any_ok = true;
                results.extend(items);
            }
            Err(err) => {
                errors.push(err);
            }
        }
    }

    if any_ok {
        return Ok(results);
    }

    if errors.len() == 1 {
        return Err(errors.into_iter().next().unwrap());
    }

    let summary = errors
        .into_iter()
        .map(|e| e.to_string())
        .collect::<Vec<_>>()
        .join(" | ");
    Err(SourceError::ProcessFailed(format!(
        "All search providers failed: {summary}"
    )))
}

fn build_hidden_command(bin: &Path) -> Command {
    let mut cmd = Command::new(bin);
    cmd.kill_on_drop(true);
    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    cmd
}

fn parse_entry(entry: &serde_json::Value, default_source: SourceKind) -> Option<RemoteTrackInfo> {
    let raw_id = entry.get("id").and_then(|v| v.as_str())?.trim();
    if raw_id.is_empty() {
        return None;
    }
    let webpage_url = entry
        .get("webpage_url")
        .or_else(|| entry.get("url"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let source = if webpage_url.to_ascii_lowercase().contains("soundcloud") {
        SourceKind::SoundCloud
    } else {
        default_source
    };
    let video_id = if source == SourceKind::SoundCloud && !raw_id.starts_with("sc_") {
        format!("sc_{raw_id}")
    } else {
        raw_id.to_string()
    };
    let title = entry
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or("Untitled")
        .to_string();
    let channel = entry
        .get("channel")
        .or_else(|| entry.get("uploader"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let channel_url = entry
        .get("channel_url")
        .or_else(|| entry.get("uploader_url"))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| {
            entry
                .get("channel_id")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|id| !id.is_empty())
                .map(|id| format!("https://www.youtube.com/channel/{id}"))
        });
    let duration_seconds = entry
        .get("duration")
        .and_then(|v| v.as_f64())
        .map(|d| d.round() as i64)
        .unwrap_or(0);
    let thumbnail_url = entry
        .get("thumbnail")
        .and_then(|v| v.as_str())
        .map(str::to_string)
        .or_else(|| {
            entry
                .get("thumbnails")
                .and_then(|v| v.as_array())
                .and_then(|arr| arr.last())
                .and_then(|t| t.get("url"))
                .and_then(|u| u.as_str())
                .map(str::to_string)
        });

    let resolved_url = if webpage_url.starts_with("http") {
        webpage_url
    } else if source == SourceKind::YouTube {
        format!("https://www.youtube.com/watch?v={raw_id}")
    } else {
        webpage_url
    };

    Some(RemoteTrackInfo {
        video_id,
        title,
        channel,
        channel_url,
        duration_seconds,
        thumbnail_url,
        webpage_url: resolved_url,
        source,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitizes_video_ids_strictly() {
        assert_eq!(sanitize_video_id("dQw4w9WgXcQ").unwrap(), "dQw4w9WgXcQ");
        assert_eq!(sanitize_video_id(" sc_123456 ").unwrap(), "sc_123456");
        assert_eq!(sanitize_video_id("../../etc/passwd").unwrap(), "etcpasswd");
        assert_eq!(sanitize_video_id(r"..\..\evil_id-1").unwrap(), "evil_id-1");
        assert_eq!(sanitize_video_id("a/b\\c:d*e?f").unwrap(), "abcdef");
        assert!(sanitize_video_id("").is_err());
        assert!(sanitize_video_id("../..").is_err());
        assert!(sanitize_video_id("///").is_err());
    }

    #[test]
    fn classifies_offline_and_dns_errors() {
        assert!(is_network_error_text(
            "ERROR: [youtube] Unable to download webpage: <urlopen error [Errno 11001] getaddrinfo failed>"
        ));
        assert!(is_network_error_text("Temporary failure in name resolution"));
        assert!(is_network_error_text("Connection timed out after 10 seconds"));
        assert!(!is_network_error_text("Video unavailable: Private video"));
    }

    #[test]
    fn combines_search_results_and_propagates_total_failure() {
        let sample_track = RemoteTrackInfo {
            video_id: "abc123".into(),
            title: "Song".into(),
            channel: "Artist".into(),
            channel_url: None,
            duration_seconds: 180,
            thumbnail_url: None,
            webpage_url: "https://www.youtube.com/watch?v=abc123".into(),
            source: SourceKind::YouTube,
        };

        // One provider succeeds, one fails -> returns Ok with successful tracks
        let mixed = combine_search_results(vec![
            Ok(vec![sample_track.clone()]),
            Err(SourceError::ProcessFailed("offline".into())),
        ])
        .unwrap();
        assert_eq!(mixed.len(), 1);
        assert_eq!(mixed[0].video_id, "abc123");

        // All providers fail -> returns descriptive Err instead of Ok(vec![])
        let total_fail = combine_search_results(vec![
            Err(SourceError::ProcessFailed("yt offline".into())),
            Err(SourceError::ProcessFailed("sc dns fail".into())),
        ]);
        assert!(total_fail.is_err());
        let msg = total_fail.unwrap_err().to_string();
        assert!(msg.contains("yt offline"));
        assert!(msg.contains("sc dns fail"));
    }

    #[test]
    fn cleans_up_partial_files_without_touching_complete_audio() {
        let dir = std::env::temp_dir().join(format!(
            "plait_ytdlp_cleanup_test_{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();

        let part1 = dir.join("vid123.m4a.part");
        let part2 = dir.join("vid123.f140.m4a.part");
        let ytdl = dir.join("vid123.m4a.ytdl");
        let temp = dir.join("vid123.temp.m4a");
        let complete = dir.join("vid123.m4a");
        let other_part = dir.join("other999.m4a.part");

        for p in [&part1, &part2, &ytdl, &temp, &complete, &other_part] {
            std::fs::write(p, b"data").unwrap();
        }

        cleanup_partial_downloads(&dir, "vid123");

        assert!(!part1.exists());
        assert!(!part2.exists());
        assert!(!ytdl.exists());
        assert!(!temp.exists());
        assert!(complete.exists());
        assert!(other_part.exists());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn partial_download_guard_cleans_up_on_drop_unless_disarmed() {
        let dir = std::env::temp_dir().join(format!(
            "plait_ytdlp_guard_test_{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();

        let part = dir.join("vid123.m4a.part");
        let complete = dir.join("vid123.m4a");
        std::fs::write(&part, b"partial").unwrap();
        std::fs::write(&complete, b"audio").unwrap();

        {
            let mut guard = PartialDownloadGuard::new(&dir, "vid123");
            guard.disarm();
        }
        assert!(part.exists());
        assert!(complete.exists());

        {
            let _guard = PartialDownloadGuard::new(&dir, "vid123");
        }
        assert!(!part.exists());
        assert!(complete.exists());

        let _ = std::fs::remove_dir_all(&dir);
    }
}
