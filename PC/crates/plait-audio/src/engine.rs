//! Background audio engine using Symphonia decoding, lock-free ringbuf, and cpal output.

use crate::keyframes::{should_stop_at_ms, KeyframeController};
use crate::queue::PlaybackQueue;
use crate::AudioEffect;
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use plait_core::model::{Track, TrackKeyframe};
use plait_core::settings::RepeatMode;
use ringbuf::traits::{Consumer, Observer, Producer, Split};
use ringbuf::HeapRb;
use std::collections::{HashMap, VecDeque};
use std::fmt;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender, TryRecvError};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;
use std::time::Duration;
use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::DecoderOptions;
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::{Time, TimeBase};

const RANGE_CHUNK_SIZE: u64 = 524_288;
const MAX_CACHED_CHUNKS: usize = 32;
const MAX_HTTP_RETRIES: u32 = 2;
const HTTP_RETRY_BACKOFF_BASE_MS: u64 = 400;
const HTTP_USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

static HTTP_CLIENT: OnceLock<reqwest::blocking::Client> = OnceLock::new();
static FULL_STREAM_HTTP_CLIENT: OnceLock<reqwest::blocking::Client> = OnceLock::new();

fn shared_http_client() -> &'static reqwest::blocking::Client {
    HTTP_CLIENT.get_or_init(|| {
        reqwest::blocking::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(15))
            .user_agent(HTTP_USER_AGENT)
            .build()
            .unwrap_or_else(|_| reqwest::blocking::Client::new())
    })
}

fn full_stream_http_client() -> &'static reqwest::blocking::Client {
    FULL_STREAM_HTTP_CLIENT.get_or_init(|| {
        reqwest::blocking::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(60))
            .user_agent(HTTP_USER_AGENT)
            .build()
            .unwrap_or_else(|_| reqwest::blocking::Client::new())
    })
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum StreamErrorKind {
    Cancelled,
    ExpiredOrForbidden(String),
    NotFound(String),
    Network(String),
    Decode(String),
}

impl StreamErrorKind {
    fn into_message(self) -> String {
        match self {
            Self::Cancelled => "Stream cancelled".to_string(),
            Self::ExpiredOrForbidden(msg)
            | Self::NotFound(msg)
            | Self::Network(msg)
            | Self::Decode(msg) => msg,
        }
    }

    fn io_kind(&self) -> std::io::ErrorKind {
        match self {
            Self::Cancelled => std::io::ErrorKind::Interrupted,
            Self::ExpiredOrForbidden(_) => std::io::ErrorKind::PermissionDenied,
            Self::NotFound(_) => std::io::ErrorKind::NotFound,
            Self::Network(_) | Self::Decode(_) => std::io::ErrorKind::Other,
        }
    }
}

impl fmt::Display for StreamErrorKind {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Cancelled => write!(f, "Stream cancelled"),
            Self::ExpiredOrForbidden(msg)
            | Self::NotFound(msg)
            | Self::Network(msg)
            | Self::Decode(msg) => write!(f, "{msg}"),
        }
    }
}

impl std::error::Error for StreamErrorKind {}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum HttpStatusAction {
    Success,
    RangeNotSatisfiable,
    ExpiredOrForbidden,
    NotFound,
    Retryable,
    FatalClientError,
}

fn classify_http_status(status: reqwest::StatusCode) -> HttpStatusAction {
    if status.is_success() {
        HttpStatusAction::Success
    } else if status == reqwest::StatusCode::RANGE_NOT_SATISFIABLE {
        HttpStatusAction::RangeNotSatisfiable
    } else if status == reqwest::StatusCode::FORBIDDEN || status == reqwest::StatusCode::GONE {
        HttpStatusAction::ExpiredOrForbidden
    } else if status == reqwest::StatusCode::NOT_FOUND {
        HttpStatusAction::NotFound
    } else if status == reqwest::StatusCode::TOO_MANY_REQUESTS
        || status == reqwest::StatusCode::REQUEST_TIMEOUT
        || status.is_server_error()
    {
        HttpStatusAction::Retryable
    } else {
        HttpStatusAction::FatalClientError
    }
}

fn compute_byte_range(
    chunk_idx: u64,
    chunk_size: u64,
    total_len: Option<u64>,
) -> Result<Option<(u64, u64)>, String> {
    if chunk_size == 0 {
        return Err("Invalid chunk size 0".to_string());
    }
    let start_u128 = u128::from(chunk_idx) * u128::from(chunk_size);
    let Ok(start) = u64::try_from(start_u128) else {
        return Err("Stream byte range offset overflow".to_string());
    };
    if let Some(total) = total_len {
        if start >= total {
            return Ok(None);
        }
    }
    let mut end_u128 = start_u128 + u128::from(chunk_size) - 1;
    if let Some(total) = total_len {
        end_u128 = end_u128.min(u128::from(total.saturating_sub(1)));
    }
    let end = u64::try_from(end_u128).unwrap_or(u64::MAX);
    Ok(Some((start, end)))
}

fn parse_content_range_total(header_val: &str) -> Option<u64> {
    header_val
        .rsplit('/')
        .next()
        .and_then(|n| n.trim().parse::<u64>().ok())
}

fn compute_expected_chunk_len(start: u64, end: u64, total_len: Option<u64>) -> usize {
    if total_len.is_some_and(|t| start >= t) {
        return 0;
    }
    let clamped_end = total_len.map_or(end, |t| end.min(t.saturating_sub(1)));
    let range_len = clamped_end.saturating_sub(start).saturating_add(1);
    usize::try_from(range_len).unwrap_or(RANGE_CHUNK_SIZE as usize)
}

fn is_range_chunk_truncated(
    total_len: Option<u64>,
    expected_len: usize,
    resp_content_len: Option<u64>,
    received_len: usize,
    hit_eof: bool,
) -> bool {
    if !hit_eof {
        return false;
    }
    let truncated_known_total = total_len.is_some() && received_len < expected_len;
    let truncated_content_len = resp_content_len.is_some_and(|cl| (received_len as u64) < cl);
    truncated_known_total || truncated_content_len
}

fn validate_200_skip(
    start: u64,
    skipped: u64,
    eof_during_skip: bool,
) -> Result<(), StreamErrorKind> {
    if eof_during_skip {
        return Err(StreamErrorKind::Network(format!(
            "Truncated HTTP 200 stream before offset {start} (skipped {skipped} bytes)"
        )));
    }
    Ok(())
}

fn skip_reader_bytes<R: Read>(
    reader: &mut R,
    mut remaining: u64,
    cancelled: &AtomicBool,
) -> Result<(u64, bool), StreamErrorKind> {
    let mut buf = [0u8; 32 * 1024];
    let mut skipped = 0_u64;
    while remaining > 0 {
        if cancelled.load(Ordering::Acquire) {
            return Err(StreamErrorKind::Cancelled);
        }
        let want = (buf.len() as u64).min(remaining) as usize;
        match reader.read(&mut buf[..want]) {
            Ok(0) => return Ok((skipped, true)),
            Ok(n) => {
                let n_u64 = n as u64;
                remaining -= n_u64;
                skipped = skipped.saturating_add(n_u64);
            }
            Err(e) => {
                if cancelled.load(Ordering::Acquire) {
                    return Err(StreamErrorKind::Cancelled);
                }
                return Err(StreamErrorKind::Network(format!("Stream body skip error: {e}")));
            }
        }
    }
    Ok((skipped, false))
}

/// Bounded LRU chunk cache that always pins chunk `0` (container header/seek tables).
struct ChunkCache {
    max_chunks: usize,
    chunks: HashMap<u64, Vec<u8>>,
    lru: VecDeque<u64>,
}

impl ChunkCache {
    fn new(max_chunks: usize) -> Self {
        Self {
            max_chunks: max_chunks.max(2),
            chunks: HashMap::new(),
            lru: VecDeque::new(),
        }
    }

    fn contains(&self, idx: u64) -> bool {
        self.chunks.contains_key(&idx)
    }

    fn get_and_touch(&mut self, idx: u64) -> Option<&[u8]> {
        if self.chunks.contains_key(&idx) {
            self.touch(idx);
            self.chunks.get(&idx).map(Vec::as_slice)
        } else {
            None
        }
    }

    fn touch(&mut self, idx: u64) {
        if idx == 0 {
            return;
        }
        self.lru.retain(|&x| x != idx);
        self.lru.push_back(idx);
    }

    fn insert(&mut self, idx: u64, data: Vec<u8>) {
        if self.chunks.contains_key(&idx) {
            self.chunks.insert(idx, data);
            self.touch(idx);
            return;
        }
        while self.chunks.len() >= self.max_chunks {
            if let Some(old) = self.lru.pop_front() {
                if old != 0 {
                    self.chunks.remove(&old);
                }
            } else {
                break;
            }
        }
        self.chunks.insert(idx, data);
        self.touch(idx);
    }
}

struct UnseekableFile(File);

impl Read for UnseekableFile {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        self.0.read(buf)
    }
}

impl Seek for UnseekableFile {
    fn seek(&mut self, _pos: SeekFrom) -> std::io::Result<u64> {
        Err(std::io::Error::new(
            std::io::ErrorKind::Unsupported,
            "unseekable stream fallback",
        ))
    }
}

impl MediaSource for UnseekableFile {
    fn is_seekable(&self) -> bool {
        false
    }

    fn byte_len(&self) -> Option<u64> {
        None
    }
}

fn is_googlevideo_url(url: &str) -> bool {
    let lower = url.to_ascii_lowercase();
    lower.contains("googlevideo.com/")
}

fn build_query_range_url(url: &str, start: u64, end: u64) -> String {
    let (base, query_opt) = match url.split_once('?') {
        Some((b, q)) => (b, Some(q)),
        None => (url, None),
    };
    let mut kept_params: Vec<&str> = Vec::new();
    if let Some(q) = query_opt {
        for part in q.split('&') {
            if part.is_empty() {
                continue;
            }
            let key = part.split_once('=').map(|(k, _)| k).unwrap_or(part);
            if !key.eq_ignore_ascii_case("range") {
                kept_params.push(part);
            }
        }
    }
    let range_param = format!("range={start}-{end}");
    if kept_params.is_empty() {
        format!("{base}?{range_param}")
    } else {
        format!("{base}?{}&{range_param}", kept_params.join("&"))
    }
}

struct HttpRangeMediaSource {
    url: String,
    pos: u64,
    total_len: Option<u64>,
    cache: ChunkCache,
    cancelled: Arc<AtomicBool>,
    last_error: Arc<Mutex<Option<StreamErrorKind>>>,
    range_ignored: bool,
    use_query_range: bool,
}

impl HttpRangeMediaSource {
    fn open(url: &str, cancelled: Arc<AtomicBool>) -> Result<Self, StreamErrorKind> {
        if cancelled.load(Ordering::Acquire) {
            return Err(StreamErrorKind::Cancelled);
        }
        let mut src = Self {
            url: url.to_string(),
            pos: 0,
            total_len: None,
            cache: ChunkCache::new(MAX_CACHED_CHUNKS),
            cancelled,
            last_error: Arc::new(Mutex::new(None)),
            range_ignored: false,
            use_query_range: false,
        };
        src.fetch_chunk(0)?;
        Ok(src)
    }

    fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }

    fn record_error(&self, err: &StreamErrorKind) {
        if let Ok(mut guard) = self.last_error.lock() {
            *guard = Some(err.clone());
        }
    }

    fn record_and_make_io_err(&self, err: StreamErrorKind) -> std::io::Error {
        self.record_error(&err);
        let kind = err.io_kind();
        std::io::Error::new(kind, err)
    }

    fn sleep_with_cancel(&self, total: Duration) -> bool {
        let step = Duration::from_millis(25);
        let mut elapsed = Duration::ZERO;
        while elapsed < total {
            if self.is_cancelled() {
                return true;
            }
            let wait = step.min(total - elapsed);
            thread::sleep(wait);
            elapsed += wait;
        }
        self.is_cancelled()
    }

    fn read_response_chunked(
        &self,
        resp: &mut reqwest::blocking::Response,
        max_bytes: usize,
    ) -> Result<(Vec<u8>, bool), StreamErrorKind> {
        let mut out = Vec::with_capacity(max_bytes.min(RANGE_CHUNK_SIZE as usize));
        let mut buf = [0u8; 32 * 1024];
        let mut hit_eof = false;
        while out.len() < max_bytes {
            if self.is_cancelled() {
                return Err(StreamErrorKind::Cancelled);
            }
            let want = buf.len().min(max_bytes - out.len());
            match resp.read(&mut buf[..want]) {
                Ok(0) => {
                    hit_eof = true;
                    break;
                }
                Ok(n) => {
                    out.extend_from_slice(&buf[..n]);
                }
                Err(e) => {
                    if self.is_cancelled() {
                        return Err(StreamErrorKind::Cancelled);
                    }
                    return Err(StreamErrorKind::Network(format!("Stream body read error: {e}")));
                }
            }
        }
        Ok((out, hit_eof))
    }

    fn wait_retry_or_err(
        &self,
        attempt: u32,
        err: &StreamErrorKind,
    ) -> Result<(), StreamErrorKind> {
        if attempt < MAX_HTTP_RETRIES {
            let backoff =
                Duration::from_millis(HTTP_RETRY_BACKOFF_BASE_MS * u64::from(attempt + 1));
            if self.sleep_with_cancel(backoff) {
                return Err(StreamErrorKind::Cancelled);
            }
            Ok(())
        } else {
            Err(err.clone())
        }
    }

    fn skip_response_bytes(
        &self,
        resp: &mut reqwest::blocking::Response,
        remaining: u64,
    ) -> Result<(u64, bool), StreamErrorKind> {
        skip_reader_bytes(resp, remaining, &self.cancelled)
    }

    fn fetch_chunk(&mut self, chunk_idx: u64) -> Result<(), StreamErrorKind> {
        if self.is_cancelled() {
            return Err(StreamErrorKind::Cancelled);
        }
        if self.cache.contains(chunk_idx) {
            self.cache.touch(chunk_idx);
            return Ok(());
        }
        let Some((start, end)) =
            compute_byte_range(chunk_idx, RANGE_CHUNK_SIZE, self.total_len)
                .map_err(StreamErrorKind::Network)?
        else {
            return Ok(());
        };

        let mut last_err = StreamErrorKind::Network("Stream request failed".to_string());

        for attempt in 0..=MAX_HTTP_RETRIES {
            if self.is_cancelled() {
                return Err(StreamErrorKind::Cancelled);
            }

            let client = if self.range_ignored && !self.use_query_range {
                full_stream_http_client()
            } else {
                shared_http_client()
            };

            let req_by_query = self.use_query_range;
            let req = if req_by_query {
                let ranged_url = build_query_range_url(&self.url, start, end);
                client.get(&ranged_url)
            } else {
                client
                    .get(&self.url)
                    .header("Range", format!("bytes={start}-{end}"))
            };

            let mut resp = match req.send() {
                Ok(r) => r,
                Err(e) => {
                    if self.is_cancelled() {
                        return Err(StreamErrorKind::Cancelled);
                    }
                    last_err = StreamErrorKind::Network(format!("Stream read failed: {e}"));
                    self.wait_retry_or_err(attempt, &last_err)?;
                    continue;
                }
            };

            let status = resp.status();
            match classify_http_status(status) {
                HttpStatusAction::Success => {}
                HttpStatusAction::ExpiredOrForbidden => {
                    if !req_by_query && is_googlevideo_url(&self.url) {
                        self.use_query_range = true;
                        continue;
                    }
                    return Err(StreamErrorKind::ExpiredOrForbidden(format!(
                        "Stream URL expired or forbidden (HTTP {status})"
                    )));
                }
                HttpStatusAction::NotFound => {
                    return Err(StreamErrorKind::NotFound(format!(
                        "Stream not found (HTTP {status})"
                    )));
                }
                HttpStatusAction::FatalClientError => {
                    return Err(StreamErrorKind::Network(format!(
                        "Stream server returned HTTP {status}"
                    )));
                }
                HttpStatusAction::RangeNotSatisfiable => {
                    if let Some(total) = resp
                        .headers()
                        .get(reqwest::header::CONTENT_RANGE)
                        .and_then(|v| v.to_str().ok())
                        .and_then(parse_content_range_total)
                    {
                        self.total_len = Some(total);
                        if chunk_idx > 0 && start >= total {
                            return Ok(());
                        }
                    }
                    return Err(StreamErrorKind::Network(format!(
                        "Stream server returned HTTP {status}"
                    )));
                }
                HttpStatusAction::Retryable => {
                    last_err = StreamErrorKind::Network(format!(
                        "Stream server returned HTTP {status}"
                    ));
                    self.wait_retry_or_err(attempt, &last_err)?;
                    continue;
                }
            }

            let resp_content_len = resp.content_length();
            if self.total_len.is_none() {
                if let Some(total) = resp
                    .headers()
                    .get(reqwest::header::CONTENT_RANGE)
                    .and_then(|v| v.to_str().ok())
                    .and_then(parse_content_range_total)
                {
                    self.total_len = Some(total);
                } else if status == reqwest::StatusCode::OK && !req_by_query {
                    if let Some(len) = resp_content_len {
                        self.total_len = Some(len);
                    }
                }
            }

            if status == reqwest::StatusCode::OK && !req_by_query {
                self.range_ignored = true;

                if chunk_idx > 0 {
                    let (skipped, eof_during_skip) =
                        match self.skip_response_bytes(&mut resp, start) {
                            Ok(v) => v,
                            Err(StreamErrorKind::Cancelled) => {
                                return Err(StreamErrorKind::Cancelled);
                            }
                            Err(err) => {
                                last_err = err;
                                self.wait_retry_or_err(attempt, &last_err)?;
                                continue;
                            }
                        };
                    if let Err(err) = validate_200_skip(start, skipped, eof_during_skip) {
                        last_err = err;
                        self.wait_retry_or_err(attempt, &last_err)?;
                        continue;
                    }
                }

                // Server ignored Range and sent full body from offset 0.
                // Never evict chunk 0, and stop filling once our bounded window is populated.
                let max_chunks = if chunk_idx == 0 {
                    MAX_CACHED_CHUNKS
                } else {
                    MAX_CACHED_CHUNKS.saturating_sub(1).max(1)
                };
                let mut cur_idx = chunk_idx;
                let mut received_from_chunk_idx = 0_u64;
                let mut hit_eof_cleanly = false;
                let mut body_err: Option<StreamErrorKind> = None;

                for _ in 0..max_chunks {
                    match self.read_response_chunked(&mut resp, RANGE_CHUNK_SIZE as usize) {
                        Ok((part, hit_eof)) => {
                            if !part.is_empty() {
                                received_from_chunk_idx =
                                    received_from_chunk_idx.saturating_add(part.len() as u64);
                                self.cache.insert(cur_idx, part);
                                cur_idx = cur_idx.saturating_add(1);
                            }
                            if hit_eof {
                                hit_eof_cleanly = true;
                                break;
                            }
                        }
                        Err(e) => {
                            body_err = Some(e);
                            break;
                        }
                    }
                }

                if let Some(err) = body_err {
                    if err == StreamErrorKind::Cancelled {
                        return Err(err);
                    }
                    last_err = err;
                    self.wait_retry_or_err(attempt, &last_err)?;
                    continue;
                }

                if hit_eof_cleanly {
                    let observed_total = start.saturating_add(received_from_chunk_idx);
                    if let Some(expected_total) = resp_content_len {
                        if observed_total < expected_total {
                            last_err = StreamErrorKind::Network(
                                "Truncated HTTP stream body".to_string(),
                            );
                            self.wait_retry_or_err(attempt, &last_err)?;
                            continue;
                        }
                    }
                    if self.total_len.is_none() {
                        self.total_len = Some(observed_total);
                    }
                }
                return Ok(());
            }

            // 206 Partial Content (or other 2xx range response)
            if self.total_len.is_some_and(|t| start >= t) {
                return Ok(());
            }
            let expected_len = compute_expected_chunk_len(start, end, self.total_len);
            match self.read_response_chunked(&mut resp, expected_len) {
                Ok((data, hit_eof)) => {
                    if is_range_chunk_truncated(
                        self.total_len,
                        expected_len,
                        resp_content_len,
                        data.len(),
                        hit_eof,
                    ) {
                        last_err = StreamErrorKind::Network(
                            "Truncated HTTP range chunk".to_string(),
                        );
                        self.wait_retry_or_err(attempt, &last_err)?;
                        continue;
                    }
                    if !data.is_empty() {
                        self.cache.insert(chunk_idx, data);
                    }
                    return Ok(());
                }
                Err(StreamErrorKind::Cancelled) => return Err(StreamErrorKind::Cancelled),
                Err(err) => {
                    last_err = err;
                    self.wait_retry_or_err(attempt, &last_err)?;
                    continue;
                }
            }
        }

        Err(last_err)
    }
}

impl Read for HttpRangeMediaSource {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        if self.is_cancelled() {
            return Err(self.record_and_make_io_err(StreamErrorKind::Cancelled));
        }
        if buf.is_empty() {
            return Ok(0);
        }
        if let Some(total) = self.total_len {
            if self.pos >= total {
                return Ok(0);
            }
        }
        let chunk_idx = self.pos / RANGE_CHUNK_SIZE;
        let in_chunk = (self.pos % RANGE_CHUNK_SIZE) as usize;
        if let Err(err) = self.fetch_chunk(chunk_idx) {
            return Err(self.record_and_make_io_err(err));
        }
        let Some(chunk) = self.cache.get_and_touch(chunk_idx) else {
            return Ok(0);
        };
        if in_chunk >= chunk.len() {
            return Ok(0);
        }
        let avail = chunk.len() - in_chunk;
        let n = avail.min(buf.len());
        buf[..n].copy_from_slice(&chunk[in_chunk..in_chunk + n]);
        self.pos = self.pos.saturating_add(n as u64);
        Ok(n)
    }
}

impl Seek for HttpRangeMediaSource {
    fn seek(&mut self, style: SeekFrom) -> std::io::Result<u64> {
        let base: i128 = match style {
            SeekFrom::Start(offset) => i128::from(offset),
            SeekFrom::Current(delta) => i128::from(self.pos) + i128::from(delta),
            SeekFrom::End(delta) => {
                let total = self.total_len.ok_or_else(|| {
                    std::io::Error::new(
                        std::io::ErrorKind::InvalidInput,
                        "Cannot seek from end without total length",
                    )
                })?;
                i128::from(total) + i128::from(delta)
            }
        };
        if base < 0 || base > i128::from(u64::MAX) {
            return Err(std::io::Error::new(
                std::io::ErrorKind::InvalidInput,
                "Seek position out of range",
            ));
        }
        self.pos = base as u64;
        Ok(self.pos)
    }
}

impl MediaSource for HttpRangeMediaSource {
    fn is_seekable(&self) -> bool {
        // Returning false prevents Symphonia's isomp4 demuxer from scanning all fragments to EOF on open.
        false
    }

    fn byte_len(&self) -> Option<u64> {
        self.total_len
    }
}

/// Number of vertical bars exposed for the live Aurora waveform visualizer.
pub const WAVEFORM_BARS: usize = 48;

/// Immutable UI-facing snapshot of current playback state.
#[derive(Debug, Clone)]
pub struct PlaybackSnapshot {
    pub is_playing: bool,
    pub is_seeking: bool,
    pub current_track: Option<Track>,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub volume: f32,
    pub speed: f32,
    pub shuffle: bool,
    pub repeat_mode: RepeatMode,
    pub waveform: [f32; WAVEFORM_BARS],
    pub last_error: Option<String>,
    pub needs_resolve: Option<Track>,
}

impl Default for PlaybackSnapshot {
    fn default() -> Self {
        Self {
            is_playing: false,
            is_seeking: false,
            current_track: None,
            position_ms: 0,
            duration_ms: 0,
            volume: 1.0,
            speed: 1.0,
            shuffle: false,
            repeat_mode: RepeatMode::Off,
            waveform: [0.0; WAVEFORM_BARS],
            last_error: None,
            needs_resolve: None,
        }
    }
}

/// Commands dispatched from the UI or extensions to the audio thread.
#[derive(Debug, Clone)]
pub enum AudioCommand {
    PlayQueue {
        tracks: Vec<Track>,
        start_index: usize,
        keyframes: HashMap<i64, TrackKeyframe>,
    },
    TrackResolved {
        track_id: i64,
        local_uri: String,
    },
    ResolveFailed {
        track_id: i64,
        error: String,
    },
    ClearNeedsResolve,
    TogglePlayPause,
    Pause,
    Resume,
    Stop,
    SeekMs(u64),
    SeekRelativeMs(i64),
    Next,
    Previous,
    SetVolume(f32),
    SetSpeed(f32),
    SetShuffle(bool),
    SetRepeat(RepeatMode),
    SetKeyframe(i64, Option<TrackKeyframe>),
    ClearError,
}

#[derive(Debug)]
struct CancelSlot {
    current: Mutex<Arc<AtomicBool>>,
}

impl CancelSlot {
    fn new() -> Self {
        Self {
            current: Mutex::new(Arc::new(AtomicBool::new(false))),
        }
    }

    fn cancel_current(&self) {
        if let Ok(guard) = self.current.lock() {
            guard.store(true, Ordering::Release);
        }
    }

    fn new_flag(&self) -> Arc<AtomicBool> {
        let fresh = Arc::new(AtomicBool::new(false));
        if let Ok(mut guard) = self.current.lock() {
            guard.store(true, Ordering::Release);
            *guard = Arc::clone(&fresh);
        }
        fresh
    }
}

struct ShutdownCancelGuard(Arc<CancelSlot>);

impl Drop for ShutdownCancelGuard {
    fn drop(&mut self) {
        self.0.cancel_current();
    }
}

/// Thread-safe handle to control the background audio engine.
#[derive(Clone)]
pub struct AudioEngineHandle {
    tx: Sender<AudioCommand>,
    snapshot: Arc<Mutex<PlaybackSnapshot>>,
    cancel_slot: Arc<CancelSlot>,
    pending_seek_gen: Arc<AtomicU64>,
    completed_seek_gen: Arc<AtomicU64>,
    _shutdown_guard: Arc<ShutdownCancelGuard>,
}

impl std::fmt::Debug for AudioEngineHandle {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AudioEngineHandle").finish_non_exhaustive()
    }
}

impl AudioEngineHandle {
    /// Spawns the background audio engine thread and initializes OS audio output if available.
    pub fn start(initial_volume: f32, initial_speed: f32) -> Self {
        let (tx, rx) = mpsc::channel();
        let initial = PlaybackSnapshot {
            volume: initial_volume.clamp(0.0, 1.0),
            speed: initial_speed.clamp(0.5, 2.0),
            ..PlaybackSnapshot::default()
        };
        let snapshot = Arc::new(Mutex::new(initial));
        let snap_clone = Arc::clone(&snapshot);
        let cancel_slot = Arc::new(CancelSlot::new());
        let cancel_clone = Arc::clone(&cancel_slot);
        let pending_seek_gen = Arc::new(AtomicU64::new(0));
        let completed_seek_gen = Arc::new(AtomicU64::new(0));
        let pending_clone = Arc::clone(&pending_seek_gen);
        let completed_clone = Arc::clone(&completed_seek_gen);
        let shutdown_guard = Arc::new(ShutdownCancelGuard(Arc::clone(&cancel_slot)));

        thread::Builder::new()
            .name("plait-audio-engine".into())
            .spawn(move || {
                run_engine_loop(
                    rx,
                    snap_clone,
                    cancel_clone,
                    pending_clone,
                    completed_clone,
                    initial_volume,
                    initial_speed,
                )
            })
            .expect("failed to spawn audio thread");

        Self {
            tx,
            snapshot,
            cancel_slot,
            pending_seek_gen,
            completed_seek_gen,
            _shutdown_guard: shutdown_guard,
        }
    }

    /// Creates a lightweight non-audio placeholder handle for tests or headless checks.
    pub fn placeholder() -> Self {
        let (tx, _rx) = mpsc::channel();
        let cancel_slot = Arc::new(CancelSlot::new());
        let shutdown_guard = Arc::new(ShutdownCancelGuard(Arc::clone(&cancel_slot)));
        Self {
            tx,
            snapshot: Arc::new(Mutex::new(PlaybackSnapshot::default())),
            cancel_slot,
            pending_seek_gen: Arc::new(AtomicU64::new(0)),
            completed_seek_gen: Arc::new(AtomicU64::new(0)),
            _shutdown_guard: shutdown_guard,
        }
    }

    /// Sends a command to the audio thread.
    pub fn send(&self, cmd: AudioCommand) {
        match &cmd {
            AudioCommand::PlayQueue { .. }
            | AudioCommand::Stop
            | AudioCommand::Next
            | AudioCommand::Previous
            | AudioCommand::ResolveFailed { .. } => {
                self.cancel_slot.cancel_current();
            }
            AudioCommand::SeekMs(_) | AudioCommand::SeekRelativeMs(_) => {
                self.pending_seek_gen.fetch_add(1, Ordering::AcqRel);
            }
            AudioCommand::ClearNeedsResolve => {
                let should_cancel = self
                    .snapshot
                    .lock()
                    .map(|s| s.needs_resolve.is_some() || !s.is_playing)
                    .unwrap_or(true);
                if should_cancel {
                    self.cancel_slot.cancel_current();
                }
            }
            _ => {}
        }
        let _ = self.tx.send(cmd);
    }

    /// Reads the latest playback snapshot without blocking the audio callback.
    pub fn snapshot(&self) -> PlaybackSnapshot {
        let mut snap = self
            .snapshot
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();
        let pending = self.pending_seek_gen.load(Ordering::Acquire);
        let completed = self.completed_seek_gen.load(Ordering::Acquire);
        if pending > completed {
            snap.is_seeking = true;
        }
        snap
    }
}

enum RenderOutcome {
    Playing,
    Eof,
    Error(StreamErrorKind),
}

fn frames_to_ms(frames: u64, sample_rate: u32) -> u64 {
    if sample_rate == 0 {
        return 0;
    }
    frames.saturating_mul(1000) / u64::from(sample_rate)
}

fn compute_duration_ms(
    n_frames: Option<u64>,
    sample_rate: u32,
    fallback_duration_sec: i64,
) -> u64 {
    match n_frames {
        Some(n) if sample_rate > 0 => frames_to_ms(n, sample_rate),
        _ => (fallback_duration_sec.max(0) as u64).saturating_mul(1000),
    }
}

struct ActiveDecoder {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn symphonia::core::codecs::Decoder>,
    track_id: u32,
    src_sample_rate: u32,
    src_channels: usize,
    time_base: Option<TimeBase>,
    duration_ms: u64,
    pcm_stereo: VecDeque<f32>,
    eof: bool,
    resample_phase: f64,
    cur_l: f32,
    cur_r: f32,
    next_l: f32,
    next_r: f32,
    primed: bool,
    decoded_frames: u64,
    cancel_flag: Arc<AtomicBool>,
    stream_error: Option<Arc<Mutex<Option<StreamErrorKind>>>>,
}

impl ActiveDecoder {
    fn open(
        uri_or_path: &str,
        fallback_duration_sec: i64,
        cancel_flag: Arc<AtomicBool>,
    ) -> Result<Self, StreamErrorKind> {
        let mut hint = Hint::new();
        let mut stream_error: Option<Arc<Mutex<Option<StreamErrorKind>>>> = None;
        let probed = if is_http_uri(uri_or_path) {
            let lower = uri_or_path.to_ascii_lowercase();
            if lower.contains("mime=audio%2fmp4")
                || lower.contains("mime=audio/mp4")
                || lower.contains(".m4a")
            {
                hint.with_extension("m4a");
            } else if lower.contains("webm") {
                hint.with_extension("webm");
            } else if lower.contains("ogg") || lower.contains("opus") {
                hint.with_extension("ogg");
            } else if lower.contains("mp3") {
                hint.with_extension("mp3");
            }
            let net_src = HttpRangeMediaSource::open(uri_or_path, Arc::clone(&cancel_flag))?;
            let err_slot = Arc::clone(&net_src.last_error);
            stream_error = Some(Arc::clone(&err_slot));
            let mss = MediaSourceStream::new(Box::new(net_src), Default::default());
            symphonia::default::get_probe()
                .format(
                    &hint,
                    mss,
                    &FormatOptions::default(),
                    &MetadataOptions::default(),
                )
                .map_err(|e| {
                    if cancel_flag.load(Ordering::Acquire) {
                        return StreamErrorKind::Cancelled;
                    }
                    if let Ok(mut guard) = err_slot.lock() {
                        if let Some(err) = guard.take() {
                            return err;
                        }
                    }
                    StreamErrorKind::Decode(format!("Unsupported or corrupt audio: {e}"))
                })?
        } else {
            let path = Path::new(uri_or_path);
            let file = File::open(path).map_err(|e| {
                let msg = format!("Cannot open {}: {e}", path.display());
                if e.kind() == std::io::ErrorKind::NotFound {
                    StreamErrorKind::NotFound(msg)
                } else {
                    StreamErrorKind::Decode(msg)
                }
            })?;
            if let Some(ext) = path.extension().and_then(|s| s.to_str()) {
                hint.with_extension(ext);
            }
            let mss = MediaSourceStream::new(Box::new(file), Default::default());
            match symphonia::default::get_probe().format(
                &hint,
                mss,
                &FormatOptions::default(),
                &MetadataOptions::default(),
            ) {
                Ok(p) => p,
                Err(SymphoniaError::IoError(ref io_err))
                    if io_err.kind() == std::io::ErrorKind::UnexpectedEof =>
                {
                    let retry_file = File::open(path).map_err(|e| {
                        StreamErrorKind::Decode(format!("Cannot open {}: {e}", path.display()))
                    })?;
                    let mss_unseekable = MediaSourceStream::new(
                        Box::new(UnseekableFile(retry_file)),
                        Default::default(),
                    );
                    symphonia::default::get_probe()
                        .format(
                            &hint,
                            mss_unseekable,
                            &FormatOptions::default(),
                            &MetadataOptions::default(),
                        )
                        .map_err(|e| {
                            StreamErrorKind::Decode(format!("Unsupported or corrupt audio: {e}"))
                        })?
                }
                Err(e) => {
                    return Err(StreamErrorKind::Decode(format!(
                        "Unsupported or corrupt audio: {e}"
                    )));
                }
            }
        };

        let format = probed.format;
        let track = format
            .default_track()
            .ok_or_else(|| StreamErrorKind::Decode("No playable audio stream found".to_string()))?;
        let track_id = track.id;
        let time_base = track.codec_params.time_base;
        let src_sample_rate = track.codec_params.sample_rate.unwrap_or(44_100);
        let src_channels = track
            .codec_params
            .channels
            .map(|c| c.count())
            .unwrap_or(2)
            .max(1);

        let duration_ms = compute_duration_ms(
            track.codec_params.n_frames,
            src_sample_rate,
            fallback_duration_sec,
        );

        let decoder = symphonia::default::get_codecs()
            .make(&track.codec_params, &DecoderOptions::default())
            .map_err(|e| {
                StreamErrorKind::Decode(format!("Failed to initialize audio decoder: {e}"))
            })?;

        Ok(Self {
            format,
            decoder,
            track_id,
            src_sample_rate,
            src_channels,
            time_base,
            duration_ms,
            pcm_stereo: VecDeque::with_capacity(16_384),
            eof: false,
            resample_phase: 0.0,
            cur_l: 0.0,
            cur_r: 0.0,
            next_l: 0.0,
            next_r: 0.0,
            primed: false,
            decoded_frames: 0,
            cancel_flag,
            stream_error,
        })
    }

    fn was_cancelled(&self) -> bool {
        self.cancel_flag.load(Ordering::Acquire)
    }

    fn clear_cancelled(&self) {
        self.cancel_flag.store(false, Ordering::Release);
    }

    fn take_stream_error(&self) -> Option<StreamErrorKind> {
        self.stream_error
            .as_ref()
            .and_then(|slot| slot.lock().ok().and_then(|mut g| g.take()))
    }

    fn seek_ms(&mut self, target_ms: u64) -> Result<(), StreamErrorKind> {
        let clamped_ms = if self.duration_ms > 0 {
            target_ms.min(self.duration_ms)
        } else {
            target_ms
        };
        let time = Time::from(clamped_ms as f64 / 1000.0);
        let seek_res = self
            .format
            .seek(
                SeekMode::Coarse,
                SeekTo::Time {
                    time,
                    track_id: Some(self.track_id),
                },
            )
            .or_else(|_| {
                self.format.seek(
                    SeekMode::Accurate,
                    SeekTo::Time {
                        time,
                        track_id: Some(self.track_id),
                    },
                )
            });
        match seek_res {
            Ok(seeked) => {
                self.decoder.reset();
                self.pcm_stereo.clear();
                self.eof = false;
                self.primed = false;
                self.resample_phase = 0.0;
                let actual_ms = self
                    .time_base
                    .filter(|tb| tb.numer > 0 && tb.denom > 0)
                    .map(|tb| {
                        let t = tb.calc_time(seeked.actual_ts);
                        t.seconds
                            .saturating_mul(1000)
                            .saturating_add((t.frac * 1000.0).round() as u64)
                    })
                    .unwrap_or(clamped_ms);
                self.decoded_frames =
                    actual_ms.saturating_mul(u64::from(self.src_sample_rate)) / 1000;
                Ok(())
            }
            Err(err) => {
                if self.was_cancelled() {
                    return Err(StreamErrorKind::Cancelled);
                }
                if let Some(stream_err) = self.take_stream_error() {
                    return Err(stream_err);
                }
                Err(StreamErrorKind::Decode(format!("Seek failed: {err}")))
            }
        }
    }

    fn position_ms(&self) -> u64 {
        frames_to_ms(self.decoded_frames, self.src_sample_rate)
    }

    fn fill_pcm_buffer(&mut self) -> Result<(), StreamErrorKind> {
        while self.pcm_stereo.len() < 8192 && !self.eof {
            if self.was_cancelled() {
                return Err(StreamErrorKind::Cancelled);
            }
            let packet = match self.format.next_packet() {
                Ok(p) => p,
                Err(SymphoniaError::IoError(err))
                    if err.kind() == std::io::ErrorKind::UnexpectedEof =>
                {
                    if self.was_cancelled() {
                        return Err(StreamErrorKind::Cancelled);
                    }
                    if let Some(stream_err) = self.take_stream_error() {
                        return Err(stream_err);
                    }
                    self.eof = true;
                    break;
                }
                Err(SymphoniaError::IoError(err)) => {
                    if self.was_cancelled() {
                        return Err(StreamErrorKind::Cancelled);
                    }
                    if let Some(stream_err) = self.take_stream_error() {
                        return Err(stream_err);
                    }
                    return Err(StreamErrorKind::Network(format!(
                        "Audio stream I/O error: {err}"
                    )));
                }
                Err(SymphoniaError::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(err) => {
                    if self.was_cancelled() {
                        return Err(StreamErrorKind::Cancelled);
                    }
                    if let Some(stream_err) = self.take_stream_error() {
                        return Err(stream_err);
                    }
                    return Err(StreamErrorKind::Decode(format!(
                        "Audio stream demux error: {err}"
                    )));
                }
            };
            if packet.track_id() != self.track_id {
                continue;
            }
            match self.decoder.decode(&packet) {
                Ok(decoded) => {
                    let frames = decoded.frames();
                    if frames == 0 {
                        continue;
                    }
                    let spec = *decoded.spec();
                    let channels = spec.channels.count().max(1);
                    let mut sample_buf = SampleBuffer::<f32>::new(decoded.capacity() as u64, spec);
                    sample_buf.copy_interleaved_ref(decoded);
                    let raw = sample_buf.samples();
                    for f in 0..frames {
                        let base = f * channels;
                        let l = raw.get(base).copied().unwrap_or(0.0);
                        let r = if channels >= 2 {
                            raw.get(base + 1).copied().unwrap_or(l)
                        } else {
                            l
                        };
                        self.pcm_stereo.push_back(l);
                        self.pcm_stereo.push_back(r);
                    }
                    let _ = self.src_channels;
                }
                Err(SymphoniaError::DecodeError(_)) => continue,
                Err(err) => {
                    if self.was_cancelled() {
                        return Err(StreamErrorKind::Cancelled);
                    }
                    if let Some(stream_err) = self.take_stream_error() {
                        return Err(stream_err);
                    }
                    return Err(StreamErrorKind::Decode(format!(
                        "Audio decode error: {err}"
                    )));
                }
            }
        }
        Ok(())
    }

    fn pop_stereo_frame(&mut self) -> Result<Option<(f32, f32)>, StreamErrorKind> {
        if self.pcm_stereo.len() < 2 {
            self.fill_pcm_buffer()?;
        }
        let Some(l) = self.pcm_stereo.pop_front() else {
            return Ok(None);
        };
        let r = self.pcm_stereo.pop_front().unwrap_or(l);
        self.decoded_frames = self.decoded_frames.saturating_add(1);
        Ok(Some((l, r)))
    }

    /// Produces `out_frames` stereo frames at `out_sample_rate` and `speed` via linear interpolation.
    fn render_resampled_stereo(
        &mut self,
        out: &mut Vec<f32>,
        out_frames: usize,
        out_sample_rate: u32,
        speed: f32,
    ) -> RenderOutcome {
        out.clear();
        if !self.primed {
            let (l0, r0) = match self.pop_stereo_frame() {
                Ok(Some(frame)) => frame,
                Ok(None) => return RenderOutcome::Eof,
                Err(err) => return RenderOutcome::Error(err),
            };
            self.cur_l = l0;
            self.cur_r = r0;
            match self.pop_stereo_frame() {
                Ok(Some((l1, r1))) => {
                    self.next_l = l1;
                    self.next_r = r1;
                }
                Ok(None) => {
                    self.next_l = l0;
                    self.next_r = r0;
                }
                Err(err) => return RenderOutcome::Error(err),
            }
            self.primed = true;
        }

        let step = (f64::from(self.src_sample_rate) / f64::from(out_sample_rate.max(1)))
            * f64::from(speed.clamp(0.5, 2.0));

        for _ in 0..out_frames {
            while self.resample_phase >= 1.0 {
                self.resample_phase -= 1.0;
                self.cur_l = self.next_l;
                self.cur_r = self.next_r;
                match self.pop_stereo_frame() {
                    Ok(Some((nl, nr))) => {
                        self.next_l = nl;
                        self.next_r = nr;
                    }
                    Ok(None) => return RenderOutcome::Eof,
                    Err(err) => return RenderOutcome::Error(err),
                }
            }
            let t = self.resample_phase as f32;
            let l = self.cur_l + (self.next_l - self.cur_l) * t;
            let r = self.cur_r + (self.next_r - self.cur_r) * t;
            out.push(l);
            out.push(r);
            self.resample_phase += step;
        }
        RenderOutcome::Playing
    }
}

struct AudioOutputStream {
    _stream: cpal::Stream,
    sample_rate: u32,
    producer: ringbuf::HeapProd<f32>,
    stream_broken: Arc<AtomicBool>,
    stream_error: Arc<Mutex<Option<String>>>,
}

impl AudioOutputStream {
    fn is_broken(&self) -> bool {
        self.stream_broken.load(Ordering::Acquire)
    }

    fn take_error(&self) -> Option<String> {
        self.stream_error
            .lock()
            .ok()
            .and_then(|mut g| g.take())
    }
}

fn init_cpal_output() -> Result<AudioOutputStream, String> {
    let host = cpal::default_host();
    let device = host
        .default_output_device()
        .ok_or_else(|| "No default audio output device found".to_string())?;
    let config = device
        .default_output_config()
        .map_err(|e| format!("Failed to query default output config: {e}"))?;

    let sample_rate = config.sample_rate().0;
    let channels = config.channels().max(1) as usize;
    let sample_format = config.sample_format();

    // ~120ms stereo ring buffer
    let rb_len = (sample_rate as usize / 8).max(4096) * 2;
    let rb = HeapRb::<f32>::new(rb_len);
    let (producer, mut consumer) = rb.split();

    let stream_broken = Arc::new(AtomicBool::new(false));
    let stream_error = Arc::new(Mutex::new(None::<String>));
    let broken_flag = Arc::clone(&stream_broken);
    let err_slot = Arc::clone(&stream_error);

    let stream_config: cpal::StreamConfig = config.into();
    let err_fn = move |err: cpal::StreamError| {
        eprintln!("PlaiT audio stream error: {err}");
        if let Ok(mut g) = err_slot.lock() {
            if g.is_none() {
                *g = Some(format!("Audio output error: {err}"));
            }
        }
        broken_flag.store(true, Ordering::Release);
    };

    let stream = match sample_format {
        cpal::SampleFormat::F32 => device.build_output_stream(
            &stream_config,
            move |data: &mut [f32], _| write_from_stereo_rb(data, channels, &mut consumer, |v| v),
            err_fn,
            None,
        ),
        cpal::SampleFormat::I16 => device.build_output_stream(
            &stream_config,
            move |data: &mut [i16], _| {
                write_from_stereo_rb(data, channels, &mut consumer, |v| {
                    (v.clamp(-1.0, 1.0) * i16::MAX as f32) as i16
                })
            },
            err_fn,
            None,
        ),
        cpal::SampleFormat::U16 => device.build_output_stream(
            &stream_config,
            move |data: &mut [u16], _| {
                write_from_stereo_rb(data, channels, &mut consumer, |v| {
                    ((v.clamp(-1.0, 1.0) * 0.5 + 0.5) * u16::MAX as f32) as u16
                })
            },
            err_fn,
            None,
        ),
        other => return Err(format!("Unsupported cpal sample format: {other:?}")),
    }
    .map_err(|e| format!("Failed to build cpal output stream: {e}"))?;

    stream
        .play()
        .map_err(|e| format!("Failed to start cpal output stream: {e}"))?;

    Ok(AudioOutputStream {
        _stream: stream,
        sample_rate,
        producer,
        stream_broken,
        stream_error,
    })
}

fn write_from_stereo_rb<T: Copy>(
    out: &mut [T],
    channels: usize,
    consumer: &mut ringbuf::HeapCons<f32>,
    convert: fn(f32) -> T,
) {
    let ch = channels.max(1);
    for frame in out.chunks_mut(ch) {
        let l = consumer.try_pop().unwrap_or(0.0);
        let r = consumer.try_pop().unwrap_or(l);
        if ch == 1 {
            frame[0] = convert((l + r) * 0.5);
        } else {
            for (idx, sample) in frame.iter_mut().enumerate() {
                *sample = convert(if idx % 2 == 0 { l } else { r });
            }
        }
    }
}

struct EngineState {
    output: Option<AudioOutputStream>,
    audio_output_enabled: bool,
    snapshot: Arc<Mutex<PlaybackSnapshot>>,
    queue: PlaybackQueue,
    keyframes: HashMap<i64, TrackKeyframe>,
    kf_ctrl: KeyframeController,
    decoder: Option<ActiveDecoder>,
    is_playing: bool,
    is_seeking: bool,
    seeking_target_ms: Option<u64>,
    volume: f32,
    speed: f32,
    waveform: [f32; WAVEFORM_BARS],
    last_error: Option<String>,
    needs_resolve: Option<Track>,
    retried_expired_track_id: Option<i64>,
    pending_resume_seek_ms: Option<u64>,
    cancel_slot: Arc<CancelSlot>,
    pending_seek_gen: Arc<AtomicU64>,
    completed_seek_gen: Arc<AtomicU64>,
}

impl EngineState {
    #[allow(clippy::too_many_arguments)]
    fn new(
        output: Option<AudioOutputStream>,
        audio_output_enabled: bool,
        snapshot: Arc<Mutex<PlaybackSnapshot>>,
        cancel_slot: Arc<CancelSlot>,
        pending_seek_gen: Arc<AtomicU64>,
        completed_seek_gen: Arc<AtomicU64>,
        initial_volume: f32,
        initial_speed: f32,
        last_error: Option<String>,
    ) -> Self {
        Self {
            output,
            audio_output_enabled,
            snapshot,
            queue: PlaybackQueue::default(),
            keyframes: HashMap::new(),
            kf_ctrl: KeyframeController::default(),
            decoder: None,
            is_playing: false,
            is_seeking: false,
            seeking_target_ms: None,
            volume: initial_volume.clamp(0.0, 1.0),
            speed: initial_speed.clamp(0.5, 2.0),
            waveform: [0.0_f32; WAVEFORM_BARS],
            last_error,
            needs_resolve: None,
            retried_expired_track_id: None,
            pending_resume_seek_ms: None,
            cancel_slot,
            pending_seek_gen,
            completed_seek_gen,
        }
    }

    fn publish_snapshot(&self) {
        if let Ok(mut guard) = self.snapshot.lock() {
            guard.is_playing = self.is_playing;
            guard.is_seeking = self.is_seeking || self.pending_resume_seek_ms.is_some();
            guard.current_track = self.queue.current().cloned();
            guard.position_ms = self
                .seeking_target_ms
                .or(self.pending_resume_seek_ms)
                .unwrap_or_else(|| self.decoder.as_ref().map(|d| d.position_ms()).unwrap_or(0));
            guard.duration_ms = self
                .decoder
                .as_ref()
                .map(|d| d.duration_ms)
                .or_else(|| {
                    self.queue
                        .current()
                        .map(|t| (t.duration_seconds.max(0) as u64).saturating_mul(1000))
                })
                .unwrap_or(0);
            guard.volume = self.volume;
            guard.speed = self.speed;
            guard.shuffle = self.queue.shuffle();
            guard.repeat_mode = self.queue.repeat_mode();
            guard.waveform = self.waveform;
            guard.last_error = self.last_error.clone();
            guard.needs_resolve = self.needs_resolve.clone();
        }
    }

    fn ensure_output_ready(&mut self) {
        if !self.audio_output_enabled || self.check_broken_output() {
            return;
        }
        if self.output.is_none() {
            match init_cpal_output() {
                Ok(new_out) => self.output = Some(new_out),
                Err(init_err) => {
                    if self.last_error.is_none() {
                        self.last_error = Some(init_err);
                    }
                }
            }
        }
    }

    fn check_broken_output(&mut self) -> bool {
        if !self.audio_output_enabled {
            return false;
        }
        if self.output.as_ref().is_some_and(AudioOutputStream::is_broken) {
            let broken_err = self.output.as_ref().and_then(AudioOutputStream::take_error);
            self.output = None;
            match init_cpal_output() {
                Ok(new_out) => self.output = Some(new_out),
                Err(init_err) => {
                    self.is_playing = false;
                    self.last_error = Some(broken_err.unwrap_or(init_err));
                }
            }
            return true;
        }
        false
    }

    fn handle_expired_remote(&mut self, track_id: i64, msg: String) {
        self.decoder = None;
        self.is_playing = false;
        self.waveform = [0.0; WAVEFORM_BARS];
        let is_remote = self.queue.current().is_some_and(|t| {
            t.id == track_id && t.local_uri.as_deref().is_some_and(is_http_uri)
        });
        if is_remote && self.retried_expired_track_id != Some(track_id) {
            self.retried_expired_track_id = Some(track_id);
            self.queue.clear_remote_uri(track_id);
            self.last_error = None;
            self.needs_resolve = self.queue.current().cloned();
        } else {
            self.needs_resolve = None;
            self.last_error = Some(msg);
        }
    }

    fn apply_open_current(&mut self) {
        match open_current_track(
            &self.queue,
            &self.keyframes,
            &mut self.kf_ctrl,
            &self.cancel_slot,
        ) {
            TrackOpenOutcome::Empty => {
                self.decoder = None;
                self.is_playing = false;
                self.needs_resolve = None;
            }
            TrackOpenOutcome::Opened(mut dec) => {
                if let Some(resume_ms) = self.pending_resume_seek_ms.take() {
                    if let Err(StreamErrorKind::ExpiredOrForbidden(msg)) = dec.seek_ms(resume_ms) {
                        if let Some(track_id) = self.queue.current().map(|t| t.id) {
                            self.handle_expired_remote(track_id, msg);
                            return;
                        }
                    }
                }
                self.decoder = Some(dec);
                self.is_playing = true;
                self.needs_resolve = None;
            }
            TrackOpenOutcome::NeedsResolve(track) => {
                self.decoder = None;
                self.is_playing = false;
                self.needs_resolve = Some(track);
            }
            TrackOpenOutcome::ExpiredRemote(track, msg) => {
                self.handle_expired_remote(track.id, msg);
            }
            TrackOpenOutcome::Cancelled => {
                self.decoder = None;
                self.is_playing = false;
            }
            TrackOpenOutcome::Failed(err) => {
                self.decoder = None;
                self.is_playing = false;
                self.needs_resolve = None;
                self.last_error = Some(err);
            }
        }
    }

    fn handle_command(&mut self, cmd: AudioCommand) {
        match cmd {
            AudioCommand::PlayQueue {
                tracks,
                start_index,
                keyframes: kfs,
            } => {
                self.cancel_slot.cancel_current();
                self.is_seeking = false;
                self.seeking_target_ms = None;
                self.sync_seek_gen_completed();
                self.keyframes = kfs;
                self.queue.set_tracks(tracks, start_index);
                self.last_error = None;
                self.retried_expired_track_id = None;
                self.pending_resume_seek_ms = None;
                self.ensure_output_ready();
                self.apply_open_current();
            }
            AudioCommand::TrackResolved {
                track_id,
                local_uri,
            } => {
                self.queue.set_track_local_uri(track_id, local_uri);
                if self.needs_resolve.as_ref().is_some_and(|t| t.id == track_id) {
                    self.needs_resolve = None;
                }
                if self.queue.current().map(|t| t.id) == Some(track_id) {
                    self.needs_resolve = None;
                    self.last_error = None;
                    // Publish cleared needs_resolve immediately before blocking in decoder open.
                    self.publish_snapshot();
                    self.ensure_output_ready();
                    self.apply_open_current();
                } else {
                    self.publish_snapshot();
                }
            }
            AudioCommand::ResolveFailed { track_id, error } => {
                let matches_needs_resolve = self
                    .needs_resolve
                    .as_ref()
                    .is_some_and(|t| t.id == track_id);
                let matches_current_unloaded = self
                    .queue
                    .current()
                    .is_some_and(|t| t.id == track_id)
                    && self.decoder.is_none();
                if matches_needs_resolve || matches_current_unloaded {
                    self.cancel_slot.cancel_current();
                    self.needs_resolve = None;
                    self.is_playing = false;
                    self.decoder = None;
                    self.waveform = [0.0; WAVEFORM_BARS];
                    self.last_error = Some(error);
                }
            }
            AudioCommand::ClearNeedsResolve => {
                self.needs_resolve = None;
                if self.decoder.is_none() {
                    self.cancel_slot.cancel_current();
                }
            }
            AudioCommand::TogglePlayPause => {
                if self.decoder.is_some() {
                    if !self.is_playing {
                        self.ensure_output_ready();
                        if !self.audio_output_enabled || self.output.is_some() {
                            self.is_playing = true;
                        }
                    } else {
                        self.is_playing = false;
                    }
                } else if self.needs_resolve.is_some() {
                    self.cancel_slot.cancel_current();
                    self.needs_resolve = None;
                    self.is_playing = false;
                } else if self.queue.current().is_some() {
                    self.last_error = None;
                    self.retried_expired_track_id = None;
                    self.ensure_output_ready();
                    self.apply_open_current();
                }
            }
            AudioCommand::Pause => {
                let was_playing = self.is_playing;
                self.is_playing = false;
                if self.needs_resolve.is_some() && (self.decoder.is_none() || !was_playing) {
                    self.needs_resolve = None;
                    if self.decoder.is_none() {
                        self.cancel_slot.cancel_current();
                    }
                }
            }
            AudioCommand::Resume => {
                if self.decoder.is_some() {
                    self.ensure_output_ready();
                    if !self.audio_output_enabled || self.output.is_some() {
                        self.last_error = None;
                        self.is_playing = true;
                    }
                } else if self.queue.current().is_some() {
                    self.last_error = None;
                    self.retried_expired_track_id = None;
                    self.ensure_output_ready();
                    self.apply_open_current();
                }
            }
            AudioCommand::Stop => {
                self.cancel_slot.cancel_current();
                self.is_playing = false;
                self.is_seeking = false;
                self.seeking_target_ms = None;
                self.sync_seek_gen_completed();
                self.decoder = None;
                self.needs_resolve = None;
                self.pending_resume_seek_ms = None;
                self.waveform = [0.0; WAVEFORM_BARS];
            }
            AudioCommand::SeekMs(ms) => {
                self.execute_seek(ms);
            }
            AudioCommand::SeekRelativeMs(delta) => {
                let target = self.decoder.as_ref().map(|dec| {
                    let cur = dec.position_ms() as i64;
                    (cur + delta).max(0) as u64
                });
                if let Some(target_ms) = target {
                    self.execute_seek(target_ms);
                } else {
                    self.sync_seek_gen_completed();
                }
            }
            AudioCommand::Next => {
                self.cancel_slot.cancel_current();
                self.is_seeking = false;
                self.seeking_target_ms = None;
                self.sync_seek_gen_completed();
                if self.queue.next(false).is_some() {
                    self.last_error = None;
                    self.retried_expired_track_id = None;
                    self.pending_resume_seek_ms = None;
                    self.ensure_output_ready();
                    self.apply_open_current();
                }
            }
            AudioCommand::Previous => {
                let restart = self
                    .decoder
                    .as_ref()
                    .map(|d| d.position_ms() > 3500)
                    .unwrap_or(false);
                if restart {
                    if self.decoder.as_ref().is_some_and(ActiveDecoder::was_cancelled) {
                        self.last_error = None;
                        self.apply_open_current();
                    } else {
                        let start_ms = self
                            .kf_ctrl
                            .keyframe
                            .as_ref()
                            .and_then(|k| k.start_ms)
                            .unwrap_or(0)
                            .max(0) as u64;
                        if let Some(dec) = &mut self.decoder {
                            dec.clear_cancelled();
                            let _ = dec.seek_ms(start_ms);
                        }
                    }
                } else {
                    self.cancel_slot.cancel_current();
                    self.is_seeking = false;
                    self.seeking_target_ms = None;
                    self.sync_seek_gen_completed();
                    if self.queue.previous().is_some() {
                        self.last_error = None;
                        self.retried_expired_track_id = None;
                        self.pending_resume_seek_ms = None;
                        self.ensure_output_ready();
                        self.apply_open_current();
                    }
                }
            }
            AudioCommand::SetVolume(v) => self.volume = v.clamp(0.0, 1.0),
            AudioCommand::SetSpeed(s) => self.speed = s.clamp(0.5, 2.0),
            AudioCommand::SetShuffle(s) => self.queue.set_shuffle(s),
            AudioCommand::SetRepeat(r) => self.queue.set_repeat(r),
            AudioCommand::SetKeyframe(track_id, kf) => {
                if let Some(k) = kf.clone() {
                    self.keyframes.insert(track_id, k);
                } else {
                    self.keyframes.remove(&track_id);
                }
                if self.queue.current().map(|t| t.id) == Some(track_id) {
                    self.kf_ctrl.set_keyframe(kf);
                }
            }
            AudioCommand::ClearError => self.last_error = None,
        }
    }

    fn sync_seek_gen_completed(&self) {
        let pending = self.pending_seek_gen.load(Ordering::Acquire);
        self.completed_seek_gen.store(pending, Ordering::Release);
    }

    fn execute_seek(&mut self, target_ms: u64) {
        if self.decoder.is_none() {
            self.sync_seek_gen_completed();
            return;
        }
        self.is_seeking = true;
        self.seeking_target_ms = Some(target_ms);
        self.publish_snapshot();

        let seek_res = self.decoder.as_mut().map(|dec| dec.seek_ms(target_ms));

        self.is_seeking = false;
        self.seeking_target_ms = None;
        self.sync_seek_gen_completed();

        if let Some(Err(err)) = seek_res {
            match err {
                StreamErrorKind::Cancelled => {}
                StreamErrorKind::ExpiredOrForbidden(msg) => {
                    if let Some(track_id) = self.queue.current().map(|t| t.id) {
                        self.pending_resume_seek_ms = Some(target_ms);
                        self.handle_expired_remote(track_id, msg);
                    }
                }
                other => {
                    self.last_error = Some(other.into_message());
                }
            }
        }
        self.publish_snapshot();
    }
}

fn run_engine_loop(
    rx: Receiver<AudioCommand>,
    snapshot: Arc<Mutex<PlaybackSnapshot>>,
    cancel_slot: Arc<CancelSlot>,
    pending_seek_gen: Arc<AtomicU64>,
    completed_seek_gen: Arc<AtomicU64>,
    initial_volume: f32,
    initial_speed: f32,
) {
    let output = match init_cpal_output() {
        Ok(o) => Some(o),
        Err(err) => {
            if let Ok(mut g) = snapshot.lock() {
                g.last_error = Some(err);
            }
            None
        }
    };

    let init_err = snapshot.lock().ok().and_then(|g| g.last_error.clone());
    let mut state = EngineState::new(
        output,
        true,
        Arc::clone(&snapshot),
        cancel_slot,
        pending_seek_gen,
        completed_seek_gen,
        initial_volume,
        initial_speed,
        init_err,
    );
    let mut render_buf = Vec::<f32>::with_capacity(2048);
    let mut pending_cmd: Option<AudioCommand> = None;

    loop {
        // Drain any command that woke us up plus all queued commands
        loop {
            let next_cmd = if let Some(c) = pending_cmd.take() {
                Ok(c)
            } else {
                rx.try_recv()
            };
            match next_cmd {
                Ok(cmd) => state.handle_command(cmd),
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => return,
            }
        }

        let _ = state.check_broken_output();

        let mut track_finished = false;
        let mut stream_err_to_handle: Option<StreamErrorKind> = None;
        if state.is_playing {
            if let (Some(dec), Some(out)) = (&mut state.decoder, &mut state.output) {
                let pos_ms = dec.position_ms();
                if let Some(kf) = &state.kf_ctrl.keyframe {
                    if should_stop_at_ms(kf, pos_ms) {
                        track_finished = true;
                    }
                }

                if !track_finished {
                    let free_stereo_frames = out.producer.vacant_len() / 2;
                    let target_frames = free_stereo_frames.min(1024);
                    if target_frames >= 128 {
                        let outcome = dec.render_resampled_stereo(
                            &mut render_buf,
                            target_frames,
                            out.sample_rate,
                            state.speed,
                        );
                        match outcome {
                            RenderOutcome::Playing | RenderOutcome::Eof => {
                                if !render_buf.is_empty() {
                                    state
                                        .kf_ctrl
                                        .set_position(dec.position_ms(), dec.duration_ms);
                                    state.kf_ctrl.process(&mut render_buf, out.sample_rate, 2);
                                    for s in &mut render_buf {
                                        *s *= state.volume;
                                    }
                                    update_waveform(&mut state.waveform, &render_buf);
                                    let _ = out.producer.push_slice(&render_buf);
                                }
                                if matches!(outcome, RenderOutcome::Eof) {
                                    track_finished = true;
                                }
                            }
                            RenderOutcome::Error(err) => {
                                stream_err_to_handle = Some(err);
                            }
                        }
                    }
                }
            } else if state.decoder.is_some() && state.output.is_none() {
                state.is_playing = false;
            }
        } else {
            // Decay waveform smoothly while paused
            for bar in &mut state.waveform {
                *bar *= 0.80;
            }
        }

        if let Some(err) = stream_err_to_handle {
            match err {
                StreamErrorKind::Cancelled => {
                    state.is_playing = false;
                }
                StreamErrorKind::ExpiredOrForbidden(msg) => {
                    if let Some(track_id) = state.queue.current().map(|t| t.id) {
                        state.handle_expired_remote(track_id, msg);
                    } else {
                        state.decoder = None;
                        state.is_playing = false;
                        state.needs_resolve = None;
                        state.last_error = Some(msg);
                    }
                }
                other => {
                    state.decoder = None;
                    state.is_playing = false;
                    state.needs_resolve = None;
                    state.waveform = [0.0; WAVEFORM_BARS];
                    state.last_error = Some(other.into_message());
                }
            }
        } else if track_finished {
            if state.queue.next(true).is_some() {
                state.retried_expired_track_id = None;
                state.pending_resume_seek_ms = None;
                state.apply_open_current();
            } else {
                state.is_playing = false;
                if let Some(dec) = &mut state.decoder {
                    let _ = dec.seek_ms(0);
                }
            }
        }

        // Publish snapshot
        state.publish_snapshot();

        // Wait on command channel so Play/Pause/Seek/Next/Prev respond instantaneously (< 1ms)
        let sleep_ms = if state.is_playing { 8 } else { 40 };
        match rx.recv_timeout(Duration::from_millis(sleep_ms)) {
            Ok(cmd) => pending_cmd = Some(cmd),
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => return,
        }
    }
}

enum TrackOpenOutcome {
    Empty,
    Opened(ActiveDecoder),
    NeedsResolve(Track),
    ExpiredRemote(Track, String),
    Cancelled,
    Failed(String),
}

fn is_http_uri(uri: &str) -> bool {
    uri.starts_with("http://") || uri.starts_with("https://")
}

fn is_local_only_track(track: &Track) -> bool {
    track.video_id.starts_with("local:")
        || track.video_id.starts_with("local_")
        || track.playlist_id.eq_ignore_ascii_case("local")
        || track.video_id.trim().is_empty()
}

fn open_current_track(
    queue: &PlaybackQueue,
    keyframes: &HashMap<i64, TrackKeyframe>,
    kf_ctrl: &mut KeyframeController,
    cancel_slot: &CancelSlot,
) -> TrackOpenOutcome {
    let Some(track) = queue.current() else {
        kf_ctrl.set_keyframe(None);
        return TrackOpenOutcome::Empty;
    };
    let trimmed_uri = track
        .local_uri
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());

    let Some(uri_or_path) = trimmed_uri else {
        cancel_slot.cancel_current();
        if is_local_only_track(track) {
            kf_ctrl.set_keyframe(None);
            return TrackOpenOutcome::Failed("Local track has no file path".to_string());
        }
        kf_ctrl.set_keyframe(keyframes.get(&track.id).cloned());
        return TrackOpenOutcome::NeedsResolve(track.clone());
    };

    let is_remote = is_http_uri(uri_or_path);
    if !is_remote && !Path::new(uri_or_path).is_file() {
        cancel_slot.cancel_current();
        kf_ctrl.set_keyframe(None);
        return TrackOpenOutcome::Failed(format!("Local audio file not found: {uri_or_path}"));
    }

    let cancel_flag = cancel_slot.new_flag();
    match ActiveDecoder::open(uri_or_path, track.duration_seconds, cancel_flag) {
        Ok(mut dec) => {
            let kf = keyframes.get(&track.id).cloned();
            if let Some(start_ms) = kf.as_ref().and_then(|k| k.start_ms) {
                if start_ms > 0 {
                    let _ = dec.seek_ms(start_ms as u64);
                }
            }
            kf_ctrl.set_keyframe(kf);
            TrackOpenOutcome::Opened(dec)
        }
        Err(StreamErrorKind::Cancelled) => TrackOpenOutcome::Cancelled,
        Err(StreamErrorKind::ExpiredOrForbidden(msg)) if is_remote => {
            TrackOpenOutcome::ExpiredRemote(track.clone(), msg)
        }
        Err(err) => TrackOpenOutcome::Failed(err.into_message()),
    }
}

fn update_waveform(bars: &mut [f32; WAVEFORM_BARS], stereo_pcm: &[f32]) {
    if stereo_pcm.is_empty() {
        return;
    }
    let chunk = (stereo_pcm.len() / WAVEFORM_BARS).max(2);
    for (i, bar) in bars.iter_mut().enumerate() {
        let start = i * chunk;
        if start >= stereo_pcm.len() {
            *bar *= 0.82;
            continue;
        }
        let end = (start + chunk).min(stereo_pcm.len());
        let mut sum_sq = 0.0_f32;
        let slice = &stereo_pcm[start..end];
        for s in slice {
            sum_sq += s * s;
        }
        let rms = (sum_sq / slice.len() as f32).sqrt();
        let norm = (rms * 2.6).clamp(0.04, 1.0);
        *bar = *bar * 0.45 + norm * 0.55;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_remote_track(id: i64, local_uri: Option<&str>) -> Track {
        Track {
            id,
            playlist_id: "pl_yt".into(),
            video_id: format!("vid_{id}"),
            title: format!("Track {id}"),
            channel: "Channel".into(),
            duration_seconds: 180,
            thumbnail_url: None,
            blur_thumb: false,
            local_uri: local_uri.map(str::to_string),
            size_bytes: 0,
        }
    }

    fn make_test_engine() -> EngineState {
        EngineState::new(
            None,
            false,
            Arc::new(Mutex::new(PlaybackSnapshot::default())),
            Arc::new(CancelSlot::new()),
            Arc::new(AtomicU64::new(0)),
            Arc::new(AtomicU64::new(0)),
            1.0,
            1.0,
            None,
        )
    }

    #[test]
    fn seek_state_publishes_and_clears_cleanly_with_pending_resume_seek() {
        let mut engine = make_test_engine();
        engine.pending_resume_seek_ms = Some(45_000);
        engine.publish_snapshot();
        let snap = engine.snapshot.lock().unwrap().clone();
        assert!(snap.is_seeking);
        assert_eq!(snap.position_ms, 45_000);

        engine.handle_command(AudioCommand::Stop);
        engine.publish_snapshot();
        let snap2 = engine.snapshot.lock().unwrap().clone();
        assert!(!snap2.is_seeking);
        assert_eq!(snap2.position_ms, 0);
    }

    #[test]
    fn resolve_failed_clears_needs_resolve_and_sets_error() {
        let mut engine = make_test_engine();
        let track = make_remote_track(42, None);
        engine.handle_command(AudioCommand::PlayQueue {
            tracks: vec![track.clone()],
            start_index: 0,
            keyframes: HashMap::new(),
        });
        assert_eq!(engine.needs_resolve.as_ref().map(|t| t.id), Some(42));
        assert!(!engine.is_playing);

        engine.handle_command(AudioCommand::ResolveFailed {
            track_id: 42,
            error: "yt-dlp failed".into(),
        });
        assert!(engine.needs_resolve.is_none());
        assert!(!engine.is_playing);
        assert_eq!(engine.last_error.as_deref(), Some("yt-dlp failed"));
    }

    #[test]
    fn clear_needs_resolve_and_pause_during_resolve_clear_state() {
        let mut engine = make_test_engine();
        let track = make_remote_track(7, None);
        engine.handle_command(AudioCommand::PlayQueue {
            tracks: vec![track.clone()],
            start_index: 0,
            keyframes: HashMap::new(),
        });
        assert!(engine.needs_resolve.is_some());

        engine.handle_command(AudioCommand::Pause);
        assert!(engine.needs_resolve.is_none());
        assert!(!engine.is_playing);

        engine.handle_command(AudioCommand::PlayQueue {
            tracks: vec![track],
            start_index: 0,
            keyframes: HashMap::new(),
        });
        assert!(engine.needs_resolve.is_some());

        engine.handle_command(AudioCommand::ClearNeedsResolve);
        assert!(engine.needs_resolve.is_none());
    }

    #[test]
    fn missing_local_track_fails_without_needs_resolve() {
        let mut engine = make_test_engine();
        let missing_file_track = Track {
            id: 100,
            playlist_id: "local".into(),
            video_id: "local:missing".into(),
            title: "Missing Song".into(),
            channel: "Local".into(),
            duration_seconds: 120,
            thumbnail_url: None,
            blur_thumb: false,
            local_uri: Some("C:/definitely/missing/song_file_12345.mp3".into()),
            size_bytes: 0,
        };
        engine.handle_command(AudioCommand::PlayQueue {
            tracks: vec![missing_file_track],
            start_index: 0,
            keyframes: HashMap::new(),
        });
        assert!(engine.needs_resolve.is_none());
        assert!(!engine.is_playing);
        assert!(engine
            .last_error
            .as_deref()
            .is_some_and(|e| e.contains("Local audio file not found")));

        let local_without_path = Track {
            id: 101,
            playlist_id: "local".into(),
            video_id: "local:empty".into(),
            title: "No Path".into(),
            channel: "Local".into(),
            duration_seconds: 120,
            thumbnail_url: None,
            blur_thumb: false,
            local_uri: None,
            size_bytes: 0,
        };
        engine.handle_command(AudioCommand::PlayQueue {
            tracks: vec![local_without_path],
            start_index: 0,
            keyframes: HashMap::new(),
        });
        assert!(engine.needs_resolve.is_none());
        assert!(!engine.is_playing);
        assert_eq!(
            engine.last_error.as_deref(),
            Some("Local track has no file path")
        );
    }

    #[test]
    fn expired_remote_stream_triggers_single_resolve_retry_only() {
        let mut engine = make_test_engine();
        let track = make_remote_track(55, Some("https://cdn.example.com/expired.m4a"));
        engine.queue.set_tracks(vec![track], 0);

        engine.handle_expired_remote(55, "Stream URL expired or forbidden (HTTP 403)".into());
        assert!(engine.last_error.is_none());
        assert_eq!(engine.needs_resolve.as_ref().map(|t| t.id), Some(55));
        assert!(engine.queue.current().unwrap().local_uri.is_none());

        // Simulate re-resolution providing a second URL that also expires with 403/410.
        engine
            .queue
            .set_track_local_uri(55, "https://cdn.example.com/still_expired.m4a".into());
        engine.needs_resolve = None;

        engine.handle_expired_remote(55, "Stream URL expired or forbidden (HTTP 410)".into());
        assert!(engine.needs_resolve.is_none());
        assert!(!engine.is_playing);
        assert_eq!(
            engine.last_error.as_deref(),
            Some("Stream URL expired or forbidden (HTTP 410)")
        );
    }

    #[test]
    fn chunk_cache_pins_chunk_zero_and_deduplicates_lru() {
        let mut cache = ChunkCache::new(32);
        for i in 0..32_u64 {
            cache.insert(i, vec![i as u8; 8]);
        }
        assert!(cache.contains(0));
        assert_eq!(cache.lru.len(), 31);

        // Repeatedly accessing chunk 1 must not push duplicate entries into LRU.
        assert!(cache.get_and_touch(1).is_some());
        assert!(cache.get_and_touch(1).is_some());
        assert!(cache.get_and_touch(0).is_some());
        assert_eq!(cache.lru.iter().filter(|&&id| id == 1).count(), 1);
        assert_eq!(cache.lru.back().copied(), Some(1));

        // Inserting beyond capacity must evict oldest non-zero chunks while keeping chunk 0.
        for i in 32..40_u64 {
            cache.insert(i, vec![i as u8; 8]);
        }
        assert!(cache.contains(0));
        assert_eq!(cache.chunks.len(), 32);
        assert!(cache.contains(39));
        assert!(!cache.contains(2));
    }

    #[test]
    fn compute_byte_range_prevents_overflow_and_respects_total_len() {
        assert_eq!(
            compute_byte_range(0, RANGE_CHUNK_SIZE, None).unwrap(),
            Some((0, RANGE_CHUNK_SIZE - 1))
        );
        assert_eq!(
            compute_byte_range(1, RANGE_CHUNK_SIZE, Some(600_000)).unwrap(),
            Some((RANGE_CHUNK_SIZE, 599_999))
        );
        assert_eq!(
            compute_byte_range(2, RANGE_CHUNK_SIZE, Some(600_000)).unwrap(),
            None
        );
        assert!(compute_byte_range(u64::MAX, RANGE_CHUNK_SIZE, None).is_err());
    }

    #[test]
    fn http_status_classification_no_retry_on_403_404_410() {
        assert_eq!(
            classify_http_status(reqwest::StatusCode::OK),
            HttpStatusAction::Success
        );
        assert_eq!(
            classify_http_status(reqwest::StatusCode::PARTIAL_CONTENT),
            HttpStatusAction::Success
        );
        assert_eq!(
            classify_http_status(reqwest::StatusCode::FORBIDDEN),
            HttpStatusAction::ExpiredOrForbidden
        );
        assert_eq!(
            classify_http_status(reqwest::StatusCode::GONE),
            HttpStatusAction::ExpiredOrForbidden
        );
        assert_eq!(
            classify_http_status(reqwest::StatusCode::NOT_FOUND),
            HttpStatusAction::NotFound
        );
        assert_eq!(
            classify_http_status(reqwest::StatusCode::TOO_MANY_REQUESTS),
            HttpStatusAction::Retryable
        );
        assert_eq!(
            classify_http_status(reqwest::StatusCode::SERVICE_UNAVAILABLE),
            HttpStatusAction::Retryable
        );
        assert_eq!(
            classify_http_status(reqwest::StatusCode::RANGE_NOT_SATISFIABLE),
            HttpStatusAction::RangeNotSatisfiable
        );
    }

    #[test]
    fn range_206_short_final_chunk_after_content_range_update_is_not_truncated() {
        let mut total_len = None;
        let (start0, end0) = compute_byte_range(0, RANGE_CHUNK_SIZE, total_len)
            .unwrap()
            .unwrap();
        assert_eq!((start0, end0), (0, RANGE_CHUNK_SIZE - 1));

        // Server returns 206 with Content-Range for a 100_000-byte resource (short single/final chunk).
        total_len = parse_content_range_total("bytes 0-99999/100000");
        assert_eq!(total_len, Some(100_000));
        let expected_len0 = compute_expected_chunk_len(start0, end0, total_len);
        assert_eq!(expected_len0, 100_000);
        assert!(!is_range_chunk_truncated(
            total_len,
            expected_len0,
            Some(100_000),
            100_000,
            true
        ));

        // Short final chunk on chunk_idx > 0 when total_len was None before Content-Range parse.
        let mut total_len_2 = None;
        let (start1, end1) = compute_byte_range(1, RANGE_CHUNK_SIZE, total_len_2)
            .unwrap()
            .unwrap();
        total_len_2 = parse_content_range_total("bytes 524288-599999/600000");
        let expected_len1 = compute_expected_chunk_len(start1, end1, total_len_2);
        assert_eq!(expected_len1, 75_712);
        assert!(!is_range_chunk_truncated(
            total_len_2,
            expected_len1,
            Some(75_712),
            75_712,
            true
        ));

        // Genuinely truncated short final chunk must still be rejected.
        assert!(is_range_chunk_truncated(
            total_len_2,
            expected_len1,
            Some(75_712),
            50_000,
            true
        ));
    }

    #[test]
    fn skip_response_bytes_and_truncated_200_ok_returns_network_error() {
        let cancel = AtomicBool::new(false);

        let mut short_body = std::io::Cursor::new(vec![7u8; 100]);
        let (skipped, eof_during_skip) =
            skip_reader_bytes(&mut short_body, 512, &cancel).unwrap();
        assert_eq!(skipped, 100);
        assert!(eof_during_skip);
        assert!(matches!(
            validate_200_skip(512, skipped, eof_during_skip),
            Err(StreamErrorKind::Network(_))
        ));

        let mut full_body = std::io::Cursor::new(vec![7u8; 1024]);
        let (skipped_ok, eof_ok) = skip_reader_bytes(&mut full_body, 512, &cancel).unwrap();
        assert_eq!(skipped_ok, 512);
        assert!(!eof_ok);
        assert!(validate_200_skip(512, skipped_ok, eof_ok).is_ok());

        let cancelled = AtomicBool::new(true);
        let mut any_body = std::io::Cursor::new(vec![7u8; 1024]);
        assert_eq!(
            skip_reader_bytes(&mut any_body, 512, &cancelled),
            Err(StreamErrorKind::Cancelled)
        );
    }

    #[test]
    fn saturating_mul_on_u64_max_frames_does_not_overflow() {
        assert_eq!(
            compute_duration_ms(Some(u64::MAX), 44_100, 0),
            u64::MAX / 44_100
        );
        assert_eq!(frames_to_ms(u64::MAX, 48_000), u64::MAX / 48_000);
        assert_eq!(frames_to_ms(u64::MAX, 0), 0);
        assert_eq!(compute_duration_ms(None, 44_100, i64::MAX), u64::MAX);
    }

    #[test]
    fn track_resolved_clears_needs_resolve_and_publishes_snapshot() {
        let mut engine = make_test_engine();
        let track = make_remote_track(42, None);
        engine.handle_command(AudioCommand::PlayQueue {
            tracks: vec![track],
            start_index: 0,
            keyframes: HashMap::new(),
        });
        engine.publish_snapshot();
        assert_eq!(
            engine
                .snapshot
                .lock()
                .unwrap()
                .needs_resolve
                .as_ref()
                .map(|t| t.id),
            Some(42)
        );

        engine.handle_command(AudioCommand::TrackResolved {
            track_id: 42,
            local_uri: "C:/definitely/missing/resolved_12345.mp3".into(),
        });
        assert!(engine.needs_resolve.is_none());
        let snap = engine.snapshot.lock().unwrap().clone();
        assert!(snap.needs_resolve.is_none());
        assert_eq!(
            snap.current_track
                .as_ref()
                .and_then(|t| t.local_uri.as_deref()),
            Some("C:/definitely/missing/resolved_12345.mp3")
        );
    }

    #[test]
    fn googlevideo_query_range_builder_replaces_existing_range_param() {
        assert!(is_googlevideo_url(
            "https://rr3---sn-4g5e6nsz.googlevideo.com/videoplayback?expire=123&range=0-100"
        ));
        assert!(!is_googlevideo_url("https://example.com/audio.mp3"));

        assert_eq!(
            build_query_range_url(
                "https://rr3---sn.googlevideo.com/videoplayback?expire=1&range=0-10&mime=audio/mp4",
                524288,
                1048575
            ),
            "https://rr3---sn.googlevideo.com/videoplayback?expire=1&mime=audio/mp4&range=524288-1048575"
        );
        assert_eq!(
            build_query_range_url(
                "https://rr3---sn.googlevideo.com/videoplayback",
                0,
                524287
            ),
            "https://rr3---sn.googlevideo.com/videoplayback?range=0-524287"
        );
    }
}
