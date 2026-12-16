//! Local filesystem audio scanner & metadata extractor.

use crate::MediaSource;
use plait_core::model::{SourceKind, Track};
use std::collections::HashSet;
use std::fs::{self, File};
use std::path::{Path, PathBuf};
use symphonia::core::formats::FormatOptions;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::TimeBase;

/// Supported local audio file extensions.
pub const AUDIO_EXTENSIONS: &[&str] = &["mp3", "flac", "wav", "ogg", "m4a", "aac", "opus"];

const MAX_SCAN_DEPTH: usize = 16;

/// Local audio file provider.
#[derive(Debug, Default)]
pub struct LocalFileSource;

impl MediaSource for LocalFileSource {
    fn id(&self) -> &'static str {
        "local_files"
    }

    fn kind(&self) -> SourceKind {
        SourceKind::Local
    }

    fn supports(&self, input: &str) -> bool {
        if is_http_url(input) {
            return false;
        }
        let p = Path::new(input);
        is_supported_audio_file(p)
    }
}

fn is_http_url(raw: &str) -> bool {
    let lower = raw.trim().to_ascii_lowercase();
    lower.starts_with("http://") || lower.starts_with("https://")
}

fn is_http_url_path(path: &Path) -> bool {
    match path.to_str() {
        Some(s) => is_http_url(s),
        None => {
            let lossy = path.to_string_lossy();
            is_http_url(&lossy)
        }
    }
}

/// Returns true if `path` has a supported audio extension and is not an HTTP(S) URL.
pub fn is_supported_audio_file(path: &Path) -> bool {
    if is_http_url_path(path) {
        return false;
    }
    path.extension()
        .and_then(|e| e.to_str())
        .map(|ext| AUDIO_EXTENSIONS.contains(&ext.to_ascii_lowercase().as_str()))
        .unwrap_or(false)
}

/// Parses `"Artist - Title"` from a filename stem when present, falling back to `"Untitled"`.
pub fn parse_artist_and_title(stem: &str) -> (String, String) {
    let trimmed = stem.trim();
    if trimmed.is_empty() {
        return ("Local Audio".to_string(), "Untitled".to_string());
    }
    if let Some((artist, title)) = trimmed.split_once(" - ") {
        let a = artist.trim();
        let t = title.trim();
        if !a.is_empty() && !t.is_empty() {
            return (a.to_string(), t.to_string());
        }
    }
    ("Local Audio".to_string(), trimmed.to_string())
}

fn extract_stem(path: &Path) -> &str {
    path.file_stem()
        .and_then(|s| s.to_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Untitled")
}

#[cfg(any(windows, test))]
fn normalize_windows_path_key(raw: &str) -> String {
    let trimmed = raw.trim();
    let stripped = if trimmed
        .get(..8)
        .map(|prefix| prefix.eq_ignore_ascii_case(r"\\?\UNC\"))
        .unwrap_or(false)
    {
        format!(r"\\{}", &trimmed[8..])
    } else if let Some(rest) = trimmed.strip_prefix(r"\\?\") {
        rest.to_string()
    } else {
        trimmed.to_string()
    };
    stripped.replace('/', r"\").to_ascii_lowercase()
}

fn normalize_path_key(path: &Path) -> String {
    let raw = path.to_string_lossy();
    #[cfg(windows)]
    {
        normalize_windows_path_key(&raw)
    }
    #[cfg(not(windows))]
    {
        raw.to_ascii_lowercase()
    }
}

fn deterministic_local_id(path: &Path) -> String {
    let effective = fs::canonicalize(path).unwrap_or_else(|_| path.to_path_buf());
    let normalized = normalize_path_key(&effective);
    let mut hash: u64 = 0xcbf29ce484222325;
    for b in normalized.as_bytes() {
        hash ^= u64::from(*b);
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("local_{hash:016x}")
}

fn compute_duration_seconds(
    n_frames: Option<u64>,
    time_base: Option<TimeBase>,
    sample_rate: Option<u32>,
) -> i64 {
    let Some(frames) = n_frames.filter(|&f| f > 0) else {
        return 0;
    };
    if let Some(tb) = time_base.filter(|tb| tb.numer > 0 && tb.denom > 0) {
        let time = tb.calc_time(frames);
        return (time.seconds as f64 + time.frac).round() as i64;
    }
    if let Some(sr) = sample_rate.filter(|&r| r > 0) {
        return (frames as f64 / sr as f64).round() as i64;
    }
    0
}

fn probe_duration_seconds(path: &Path) -> i64 {
    let Ok(file) = File::open(path) else {
        return 0;
    };
    let mss = MediaSourceStream::new(Box::new(file), Default::default());
    let mut hint = Hint::new();
    if let Some(ext) = path.extension().and_then(|e| e.to_str()) {
        hint.with_extension(ext);
    }
    let Ok(probed) = symphonia::default::get_probe().format(
        &hint,
        mss,
        &FormatOptions::default(),
        &MetadataOptions::default(),
    ) else {
        return 0;
    };
    let Some(track) = probed.format.default_track() else {
        return 0;
    };
    compute_duration_seconds(
        track.codec_params.n_frames,
        track.codec_params.time_base,
        track.codec_params.sample_rate,
    )
}

/// Converts explicit audio file paths into `Track` records.
pub fn scan_files(playlist_id: &str, paths: &[PathBuf]) -> Vec<Track> {
    let mut tracks = Vec::new();
    for path in paths {
        if is_http_url_path(path) || !path.is_file() || !is_supported_audio_file(path) {
            continue;
        }
        let stem = extract_stem(path);
        let (channel, title) = parse_artist_and_title(stem);
        let size_bytes = fs::metadata(path).map(|m| m.len() as i64).unwrap_or(0);
        let duration_seconds = probe_duration_seconds(path);
        tracks.push(Track {
            id: 0,
            playlist_id: playlist_id.to_string(),
            video_id: deterministic_local_id(path),
            title,
            channel,
            duration_seconds,
            thumbnail_url: None,
            blur_thumb: false,
            local_uri: Some(path.to_string_lossy().into_owned()),
            size_bytes,
        });
    }
    tracks
}

/// Recursively scans `dir` (up to depth 16, guarding against symlink/junction cycles) for supported audio files.
pub fn scan_folder(playlist_id: &str, dir: &Path) -> Vec<Track> {
    if is_http_url_path(dir) {
        return Vec::new();
    }
    let mut files = Vec::new();
    let mut visited = HashSet::new();
    collect_audio_files(dir, 0, &mut visited, &mut files);
    files.sort();
    scan_files(playlist_id, &files)
}

fn collect_audio_files(
    dir: &Path,
    depth: usize,
    visited: &mut HashSet<PathBuf>,
    out: &mut Vec<PathBuf>,
) {
    if depth > MAX_SCAN_DEPTH || is_http_url_path(dir) {
        return;
    }
    let Ok(canonical) = fs::canonicalize(dir) else {
        return;
    };
    let visit_key = PathBuf::from(normalize_path_key(&canonical));
    if !visited.insert(visit_key) {
        return;
    }
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_dir() {
            collect_audio_files(&p, depth + 1, visited, out);
        } else if p.is_file() && is_supported_audio_file(&p) {
            out.push(p);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognizes_audio_extensions() {
        assert!(is_supported_audio_file(Path::new("song.mp3")));
        assert!(is_supported_audio_file(Path::new("TRACK.FLAC")));
        assert!(is_supported_audio_file(Path::new("voice.opus")));
        assert!(!is_supported_audio_file(Path::new("notes.txt")));
    }

    #[test]
    fn parses_artist_and_title() {
        assert_eq!(
            parse_artist_and_title("Aimer - Brave Shine"),
            ("Aimer".to_string(), "Brave Shine".to_string())
        );
        assert_eq!(
            parse_artist_and_title("Instrumental Mix"),
            ("Local Audio".to_string(), "Instrumental Mix".to_string())
        );
    }

    #[test]
    fn rejects_http_and_https_urls() {
        let src = LocalFileSource;
        assert!(!src.supports("http://example.com/song.mp3"));
        assert!(!src.supports("HTTPS://cdn.example.com/audio.flac"));
        assert!(!is_supported_audio_file(Path::new(
            "https://example.com/track.wav"
        )));
        assert!(scan_folder("pl", Path::new("https://example.com/music")).is_empty());
        assert!(scan_files(
            "pl",
            &[PathBuf::from("http://example.com/song.mp3")]
        )
        .is_empty());
    }

    #[test]
    fn normalizes_windows_verbatim_paths_in_deterministic_id() {
        assert_eq!(
            normalize_windows_path_key(r"\\?\C:\Music\Song.mp3"),
            r"c:\music\song.mp3"
        );
        assert_eq!(
            normalize_windows_path_key(r"C:/Music/Song.mp3"),
            r"c:\music\song.mp3"
        );
        assert_eq!(
            normalize_windows_path_key(r"\\?\UNC\server\share\Song.mp3"),
            r"\\server\share\song.mp3"
        );

        if cfg!(windows) {
            let a = deterministic_local_id(Path::new(r"C:\NonExistentPlaitDir\Song.mp3"));
            let b = deterministic_local_id(Path::new(r"\\?\C:\NonExistentPlaitDir\Song.mp3"));
            let c = deterministic_local_id(Path::new(r"c:/NonExistentPlaitDir/Song.mp3"));
            assert_eq!(a, b);
            assert_eq!(b, c);
        }
    }

    #[test]
    fn falls_back_to_untitled_on_empty_or_non_utf8_stem() {
        assert_eq!(
            parse_artist_and_title(""),
            ("Local Audio".to_string(), "Untitled".to_string())
        );
        assert_eq!(
            parse_artist_and_title("   "),
            ("Local Audio".to_string(), "Untitled".to_string())
        );
        assert_eq!(extract_stem(Path::new("   .mp3")), "Untitled");

        #[cfg(windows)]
        {
            use std::ffi::OsString;
            use std::os::windows::ffi::OsStringExt;
            // Lone UTF-16 surrogate cannot convert to UTF-8.
            let bad = OsString::from_wide(&[0xD800, b'.' as u16, b'm' as u16, b'p' as u16, b'3' as u16]);
            assert_eq!(extract_stem(Path::new(&bad)), "Untitled");
        }
    }

    #[test]
    fn computes_duration_with_time_base() {
        assert_eq!(
            compute_duration_seconds(Some(90_500), Some(TimeBase::new(1, 1000)), None),
            91
        );
        assert_eq!(
            compute_duration_seconds(Some(44_100 * 12), Some(TimeBase::new(1, 44_100)), Some(44_100)),
            12
        );
        assert_eq!(
            compute_duration_seconds(Some(48_000 * 5), None, Some(48_000)),
            5
        );
        assert_eq!(compute_duration_seconds(None, None, Some(48_000)), 0);
    }

    #[test]
    fn falls_back_to_sample_rate_when_time_base_has_zero_numer_or_denom() {
        assert_eq!(
            compute_duration_seconds(
                Some(48_000 * 7),
                Some(TimeBase { numer: 0, denom: 48_000 }),
                Some(48_000),
            ),
            7
        );
        assert_eq!(
            compute_duration_seconds(
                Some(44_100 * 9),
                Some(TimeBase { numer: 1, denom: 0 }),
                Some(44_100),
            ),
            9
        );
        assert_eq!(
            compute_duration_seconds(
                Some(44_100 * 9),
                Some(TimeBase { numer: 0, denom: 0 }),
                None,
            ),
            0
        );
    }

    #[test]
    fn enforces_max_depth_16_and_cycle_guard() {
        let root = std::env::temp_dir().join(format!("plait_local_depth_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);

        let mut cur = root.clone();
        for i in 0..18 {
            cur = cur.join(format!("d{i}"));
        }
        fs::create_dir_all(&cur).unwrap();

        let shallow_file = root.join("d0").join("shallow.mp3");
        let deep_file = cur.join("too_deep.mp3");
        fs::write(&shallow_file, b"").unwrap();
        fs::write(&deep_file, b"").unwrap();

        let tracks = scan_folder("pl", &root);
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].title, "shallow");

        // Cycle guard: pre-populating visited with canonical root skips scanning it again.
        let mut visited = HashSet::new();
        let canon = fs::canonicalize(&root).unwrap();
        visited.insert(PathBuf::from(normalize_path_key(&canon)));
        let mut out = Vec::new();
        collect_audio_files(&root, 0, &mut visited, &mut out);
        assert!(out.is_empty());

        let _ = fs::remove_dir_all(&root);
    }
}
