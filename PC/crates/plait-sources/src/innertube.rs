//! Native YouTube InnerTube API client for fast channel/video search and full channel browsing.

use crate::ytdlp::RemoteTrackInfo;
use crate::SourceError;
use plait_core::model::SourceKind;
use serde_json::{json, Value};
use std::collections::HashSet;
use std::sync::OnceLock;
use std::time::Duration;

const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

/// Metadata and preview videos for a YouTube or SoundCloud creator/channel.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RemoteChannelInfo {
    pub channel_id: String,
    pub name: String,
    pub handle: Option<String>,
    pub subscriber_text: Option<String>,
    pub video_count_text: Option<String>,
    pub description: Option<String>,
    pub avatar_url: Option<String>,
    pub channel_url: String,
    pub source: SourceKind,
    pub preview_videos: Vec<RemoteTrackInfo>,
}

/// Combined channel + track results returned from a remote search.
#[derive(Debug, Clone, Default)]
pub struct RemoteSearchResponse {
    pub channels: Vec<RemoteChannelInfo>,
    pub tracks: Vec<RemoteTrackInfo>,
}

/// Paginated response for opening a creator's Channel Page.
#[derive(Debug, Clone, Default)]
pub struct ChannelPageResponse {
    pub channel: Option<RemoteChannelInfo>,
    pub videos: Vec<RemoteTrackInfo>,
    pub continuation: Option<String>,
}

fn http_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(12))
            .user_agent(USER_AGENT)
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn classify_network_error_detail(is_timeout: bool, is_connect: bool, detail: &str) -> SourceError {
    if is_timeout {
        return SourceError::ProcessFailed(
            "YouTube request timed out. Check your internet connection and try again.".into(),
        );
    }
    if is_connect {
        return SourceError::ProcessFailed(
            "Unable to connect to YouTube (you appear to be offline or DNS/connection failed)."
                .into(),
        );
    }
    let lower = detail.to_ascii_lowercase();
    if lower.contains("dns")
        || lower.contains("resolve")
        || lower.contains("getaddrinfo")
        || lower.contains("name or service not known")
        || lower.contains("no such host")
    {
        SourceError::ProcessFailed(
            "Unable to resolve YouTube host (offline or DNS error).".into(),
        )
    } else if lower.contains("timed out") || lower.contains("timeout") {
        SourceError::ProcessFailed(
            "YouTube request timed out. Check your internet connection and try again.".into(),
        )
    } else {
        SourceError::ProcessFailed(format!("YouTube network error: {detail}"))
    }
}

fn map_reqwest_error(err: reqwest::Error) -> SourceError {
    classify_network_error_detail(err.is_timeout(), err.is_connect(), &err.to_string())
}

fn web_context() -> Value {
    json!({
        "client": {
            "clientName": "WEB",
            "clientVersion": "2.20241126.01.00",
            "hl": "en",
            "gl": "US"
        }
    })
}

async fn post_innertube(endpoint: &str, body: Value) -> Result<Value, SourceError> {
    let url = format!("https://www.youtube.com/youtubei/v1/{endpoint}?prettyPrint=false");
    let payload = serde_json::to_vec(&body)
        .map_err(|e| SourceError::ParseFailed(format!("YouTube serialize error: {e}")))?;
    let resp = http_client()
        .post(&url)
        .header("Content-Type", "application/json")
        .header("Origin", "https://www.youtube.com")
        .body(payload)
        .send()
        .await
        .map_err(map_reqwest_error)?;

    if !resp.status().is_success() {
        return Err(SourceError::ProcessFailed(format!(
            "YouTube API returned HTTP {}",
            resp.status()
        )));
    }

    let bytes = resp.bytes().await.map_err(map_reqwest_error)?;
    serde_json::from_slice::<Value>(&bytes)
        .map_err(|e| SourceError::ParseFailed(format!("YouTube JSON parse error: {e}")))
}

/// Searches YouTube natively via InnerTube (`search`), extracting both rich channel cards
/// (real avatar, `@handle`, subscribers, description) and video results, plus fetching up to 4
/// latest preview videos for the top channels when needed.
pub async fn search_youtube(
    query: &str,
    channels_only: bool,
    tracks_only: bool,
) -> Result<RemoteSearchResponse, SourceError> {
    let clean = query.trim();
    if clean.is_empty() {
        return Ok(RemoteSearchResponse::default());
    }

    let mut body = json!({
        "context": web_context(),
        "query": clean,
    });
    if channels_only {
        body["params"] = json!("EgIQAg==");
    } else if tracks_only {
        body["params"] = json!("EgIQAQ==");
    }

    let root = post_innertube("search", body).await?;
    let mut response = parse_search_json(&root);

    if !tracks_only && !response.channels.is_empty() {
        let mut need_indices: Vec<usize> = Vec::new();
        for (idx, ch) in response.channels.iter_mut().enumerate() {
            for tr in &response.tracks {
                if tr.channel.eq_ignore_ascii_case(&ch.name) && ch.preview_videos.len() < 4 {
                    ch.preview_videos.push(tr.clone());
                }
            }
            if idx < 3 && ch.preview_videos.len() < 4 && !ch.channel_id.is_empty() {
                need_indices.push(idx);
            }
        }

        if !need_indices.is_empty() {
            const MAX_CONCURRENT_ENRICHMENTS: usize = 3;
            const ENRICHMENT_TIMEOUT: Duration = Duration::from_secs(4);

            let pending: Vec<(usize, String)> = need_indices
                .into_iter()
                .map(|idx| (idx, response.channels[idx].channel_id.clone()))
                .collect();
            let mut iter = pending.into_iter();
            let mut join_set = tokio::task::JoinSet::new();

            let spawn_one =
                |set: &mut tokio::task::JoinSet<(usize, Result<ChannelPageResponse, SourceError>)>,
                 idx: usize,
                 cid: String| {
                    set.spawn(async move {
                        let res = tokio::time::timeout(
                            ENRICHMENT_TIMEOUT,
                            fetch_youtube_channel_videos(&cid, None, 4),
                        )
                        .await
                        .unwrap_or_else(|_| {
                            Err(SourceError::ProcessFailed(
                                "Channel preview enrichment timed out".into(),
                            ))
                        });
                        (idx, res)
                    });
                };

            for (idx, cid) in iter.by_ref().take(MAX_CONCURRENT_ENRICHMENTS) {
                spawn_one(&mut join_set, idx, cid);
            }

            let _ = tokio::time::timeout(ENRICHMENT_TIMEOUT, async {
                while let Some(joined) = join_set.join_next().await {
                    if let Ok((idx, Ok(page))) = joined {
                        if let Some(ch) = response.channels.get_mut(idx) {
                            if let Some(meta) = page.channel {
                                if ch.avatar_url.is_none() {
                                    ch.avatar_url = meta.avatar_url;
                                }
                                if ch.subscriber_text.is_none() {
                                    ch.subscriber_text = meta.subscriber_text;
                                }
                                if ch.description.is_none() {
                                    ch.description = meta.description;
                                }
                            }
                            if !page.videos.is_empty() {
                                ch.preview_videos = page.videos.into_iter().take(4).collect();
                            }
                        }
                    }
                    if let Some((next_idx, next_cid)) = iter.next() {
                        spawn_one(&mut join_set, next_idx, next_cid);
                    }
                }
            })
            .await;
            join_set.abort_all();
        }
    }

    Ok(response)
}

/// Resolves a channel ID/URL/@handle and fetches paginated videos from that channel's Videos tab.
pub async fn fetch_youtube_channel_videos(
    channel_id_or_url: &str,
    continuation: Option<&str>,
    limit: usize,
) -> Result<ChannelPageResponse, SourceError> {
    let body = if let Some(token) = continuation.map(str::trim).filter(|s| !s.is_empty()) {
        json!({
            "context": web_context(),
            "continuation": token,
        })
    } else {
        let browse_id = resolve_browse_id(channel_id_or_url).await?;
        json!({
            "context": web_context(),
            "browseId": browse_id,
            "params": "EgZ2aWRlb3PyBgQKAjoA",
        })
    };

    let root = post_innertube("browse", body).await?;
    Ok(parse_channel_page_json(&root, limit.max(1)))
}

async fn resolve_browse_id(channel_id_or_url: &str) -> Result<String, SourceError> {
    let trimmed = channel_id_or_url.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        return Err(SourceError::UnsupportedUrl("Empty channel identifier".into()));
    }
    if trimmed.starts_with("UC") && !trimmed.contains('/') {
        return Ok(trimmed.to_string());
    }
    if let Some(rest) = trimmed.split("/channel/").nth(1) {
        let cid = rest.split(['/', '?']).next().unwrap_or("").trim();
        if !cid.is_empty() {
            return Ok(cid.to_string());
        }
    }

    let url_to_resolve = if trimmed.starts_with("http") {
        trimmed.to_string()
    } else if trimmed.starts_with('@') {
        format!("https://www.youtube.com/{trimmed}")
    } else {
        format!("https://www.youtube.com/channel/{trimmed}")
    };

    let resolved = post_innertube(
        "navigation/resolve_url",
        json!({
            "context": web_context(),
            "url": url_to_resolve,
        }),
    )
    .await?;

    resolved
        .pointer("/endpoint/browseEndpoint/browseId")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .ok_or_else(|| {
            SourceError::ParseFailed(format!("Could not resolve channel ID for {trimmed}"))
        })
}

/// Normalizes InnerTube protocol-relative URLs (`//yt3.ggpht.com/...`) into `https://...`.
pub fn normalize_thumb_url(raw: &str) -> String {
    let s = raw.trim();
    if let Some(stripped) = s.strip_prefix("//") {
        format!("https://{stripped}")
    } else {
        s.to_string()
    }
}

/// Parses human YouTube duration strings (`"42:34"`, `"1:02:05"`) into seconds.
pub fn parse_duration_text(raw: &str) -> i64 {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return 0;
    }
    let mut total: i64 = 0;
    for part in trimmed.split(':') {
        let Ok(n) = part.trim().parse::<i64>() else {
            return 0;
        };
        total = total.saturating_mul(60).saturating_add(n.max(0));
    }
    total
}

fn extract_text(val: Option<&Value>) -> Option<String> {
    let v = val?;
    if let Some(s) = v.get("simpleText").and_then(|x| x.as_str()) {
        let t = s.trim();
        if !t.is_empty() {
            return Some(t.to_string());
        }
    }
    if let Some(runs) = v.get("runs").and_then(|x| x.as_array()) {
        let joined: String = runs
            .iter()
            .filter_map(|r| r.get("text").and_then(|t| t.as_str()))
            .collect();
        let t = joined.trim();
        if !t.is_empty() {
            return Some(t.to_string());
        }
    }
    None
}

fn best_thumbnail(val: Option<&Value>) -> Option<String> {
    val?.get("thumbnails")?
        .as_array()?
        .last()?
        .get("url")?
        .as_str()
        .map(normalize_thumb_url)
        .filter(|u| u.starts_with("http"))
}

fn parse_channel_renderer(obj: &Value) -> Option<RemoteChannelInfo> {
    let channel_id = obj.get("channelId")?.as_str()?.trim().to_string();
    if channel_id.is_empty() {
        return None;
    }
    let name = extract_text(obj.get("title"))?;
    let mut handle = obj
        .pointer("/navigationEndpoint/browseEndpoint/canonicalBaseUrl")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| s.starts_with("/@") || s.starts_with('@'))
        .map(|s| s.trim_start_matches('/').to_string());

    let t1 = extract_text(obj.get("subscriberCountText"));
    let t2 = extract_text(obj.get("videoCountText"));
    let mut subscriber_text = None;
    for candidate in [t1, t2].into_iter().flatten() {
        if candidate.starts_with('@') {
            if handle.is_none() {
                handle = Some(candidate);
            }
        } else if subscriber_text.is_none() {
            subscriber_text = Some(candidate);
        } else if let Some(prev) = &subscriber_text {
            subscriber_text = Some(format!("{prev} · {candidate}"));
        }
    }

    let description = extract_text(obj.get("descriptionSnippet"));
    let avatar_url = best_thumbnail(obj.get("thumbnail"));
    let channel_url = if let Some(canon) = obj
        .pointer("/navigationEndpoint/browseEndpoint/canonicalBaseUrl")
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
    {
        format!("https://www.youtube.com{canon}")
    } else {
        format!("https://www.youtube.com/channel/{channel_id}")
    };

    Some(RemoteChannelInfo {
        channel_id,
        name,
        handle,
        subscriber_text,
        video_count_text: None,
        description,
        avatar_url,
        channel_url,
        source: SourceKind::YouTube,
        preview_videos: Vec::new(),
    })
}

fn parse_video_renderer(
    obj: &Value,
    default_channel: Option<(&str, &str)>,
) -> Option<RemoteTrackInfo> {
    let video_id = obj.get("videoId")?.as_str()?.trim().to_string();
    if video_id.is_empty() {
        return None;
    }
    let title = extract_text(obj.get("title")).unwrap_or_else(|| "Untitled".to_string());

    let owner = obj
        .get("ownerText")
        .or_else(|| obj.get("longBylineText"))
        .or_else(|| obj.get("shortBylineText"));
    let mut channel = extract_text(owner).unwrap_or_default();
    let mut channel_url = owner
        .and_then(|v| v.get("runs"))
        .and_then(|v| v.as_array())
        .and_then(|arr| arr.first())
        .and_then(|r| r.get("navigationEndpoint"))
        .and_then(|n| n.get("browseEndpoint"))
        .and_then(|b| {
            b.get("canonicalBaseUrl")
                .and_then(|u| u.as_str())
                .filter(|u| !u.is_empty())
                .map(|u| format!("https://www.youtube.com{u}"))
                .or_else(|| {
                    b.get("browseId")
                        .and_then(|id| id.as_str())
                        .filter(|id| !id.is_empty())
                        .map(|id| format!("https://www.youtube.com/channel/{id}"))
                })
        });

    if let Some((def_name, def_url)) = default_channel {
        if channel.is_empty() {
            channel = def_name.to_string();
        }
        if channel_url.is_none() && !def_url.is_empty() {
            channel_url = Some(def_url.to_string());
        }
    }

    let duration_seconds = extract_text(obj.get("lengthText"))
        .map(|s| parse_duration_text(&s))
        .unwrap_or(0);
    let thumbnail_url = best_thumbnail(obj.get("thumbnail"));

    Some(RemoteTrackInfo {
        video_id: video_id.clone(),
        title,
        channel,
        channel_url,
        duration_seconds,
        thumbnail_url,
        webpage_url: format!("https://www.youtube.com/watch?v={video_id}"),
        source: SourceKind::YouTube,
    })
}

fn parse_lockup_view_model(
    obj: &Value,
    default_channel: Option<(&str, &str)>,
) -> Option<RemoteTrackInfo> {
    if let Some(ctype) = obj.get("contentType").and_then(|v| v.as_str()) {
        if ctype != "LOCKUP_CONTENT_TYPE_VIDEO" {
            return None;
        }
    }
    let video_id = obj.get("contentId")?.as_str()?.trim().to_string();
    if video_id.is_empty() {
        return None;
    }

    let title = obj
        .pointer("/metadata/lockupMetadataViewModel/title/content")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Untitled")
        .to_string();

    let thumbnail_url = obj
        .pointer("/contentImage/thumbnailViewModel/image/sources")
        .and_then(|v| v.as_array())
        .and_then(|arr| arr.last())
        .and_then(|s| s.get("url"))
        .and_then(|u| u.as_str())
        .map(normalize_thumb_url)
        .filter(|u| u.starts_with("http"));

    let mut duration_seconds = 0;
    if let Some(overlays) = obj
        .pointer("/contentImage/thumbnailViewModel/overlays")
        .and_then(|v| v.as_array())
    {
        for ov in overlays {
            if let Some(badges) = ov
                .pointer("/thumbnailBottomOverlayViewModel/badges")
                .and_then(|v| v.as_array())
            {
                for badge in badges {
                    if let Some(txt) = badge
                        .pointer("/thumbnailBadgeViewModel/text")
                        .and_then(|v| v.as_str())
                    {
                        if txt.contains(':') {
                            let parsed = parse_duration_text(txt);
                            if parsed > 0 {
                                duration_seconds = parsed;
                                break;
                            }
                        }
                    }
                }
            }
            if duration_seconds > 0 {
                break;
            }
        }
    }

    let mut channel = obj
        .pointer("/metadata/lockupMetadataViewModel/metadata/contentMetadataViewModel/metadataRows/0/metadataParts/0/text/content")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty() && !s.ends_with("views") && !s.ends_with("ago"))
        .unwrap_or("")
        .to_string();
    let mut channel_url = None;

    if let Some((def_name, def_url)) = default_channel {
        channel = def_name.to_string();
        if !def_url.is_empty() {
            channel_url = Some(def_url.to_string());
        }
    }

    Some(RemoteTrackInfo {
        video_id: video_id.clone(),
        title,
        channel,
        channel_url,
        duration_seconds,
        thumbnail_url,
        webpage_url: format!("https://www.youtube.com/watch?v={video_id}"),
        source: SourceKind::YouTube,
    })
}

fn should_skip_walk_key(key: &str) -> bool {
    matches!(
        key,
        "responseContext"
            | "topbar"
            | "trackingParams"
            | "frameworkUpdates"
            | "microformat"
            | "header"
            | "metadata"
            | "thumbnail"
            | "navigationEndpoint"
            | "menu"
            | "badges"
            | "videoRenderer"
            | "gridVideoRenderer"
            | "lockupViewModel"
            | "channelRenderer"
            | "continuationItemRenderer"
            | "nextContinuationData"
    )
}

fn parse_search_json(root: &Value) -> RemoteSearchResponse {
    fn walk(
        v: &Value,
        channels: &mut Vec<RemoteChannelInfo>,
        tracks: &mut Vec<RemoteTrackInfo>,
        seen_ch: &mut HashSet<String>,
        seen_vid: &mut HashSet<String>,
    ) {
        match v {
            Value::Object(map) => {
                if let Some(ch_obj) = map.get("channelRenderer") {
                    if let Some(ch) = parse_channel_renderer(ch_obj) {
                        if seen_ch.insert(ch.channel_id.clone()) {
                            channels.push(ch);
                        }
                    }
                }
                if let Some(vid_obj) = map
                    .get("videoRenderer")
                    .or_else(|| map.get("gridVideoRenderer"))
                {
                    if let Some(tr) = parse_video_renderer(vid_obj, None) {
                        if seen_vid.insert(tr.video_id.clone()) {
                            tracks.push(tr);
                        }
                    }
                }
                if let Some(lvm_obj) = map.get("lockupViewModel") {
                    if let Some(tr) = parse_lockup_view_model(lvm_obj, None) {
                        if seen_vid.insert(tr.video_id.clone()) {
                            tracks.push(tr);
                        }
                    }
                }
                for (key, val) in map {
                    if should_skip_walk_key(key) {
                        continue;
                    }
                    walk(val, channels, tracks, seen_ch, seen_vid);
                }
            }
            Value::Array(arr) => {
                for item in arr {
                    walk(item, channels, tracks, seen_ch, seen_vid);
                }
            }
            _ => {}
        }
    }

    let mut channels = Vec::new();
    let mut tracks = Vec::new();
    let mut seen_ch = HashSet::new();
    let mut seen_vid = HashSet::new();
    walk(root, &mut channels, &mut tracks, &mut seen_ch, &mut seen_vid);
    RemoteSearchResponse { channels, tracks }
}

fn parse_channel_header(root: &Value) -> Option<RemoteChannelInfo> {
    let meta = root.pointer("/metadata/channelMetadataRenderer");
    let c4 = root.pointer("/header/c4TabbedHeaderRenderer");
    let page_hdr = root.pointer("/header/pageHeaderRenderer");

    let channel_id = meta
        .and_then(|m| m.get("externalId"))
        .or_else(|| c4.and_then(|h| h.get("channelId")))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)?;

    let name = meta
        .and_then(|m| m.get("title"))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| c4.and_then(|h| h.get("title").and_then(|v| v.as_str()).map(str::to_string)))
        .or_else(|| page_hdr.and_then(|h| h.pointer("/pageTitle").and_then(|v| v.as_str()).map(str::to_string)))?;

    let avatar_url = best_thumbnail(meta.and_then(|m| m.get("avatar")))
        .or_else(|| best_thumbnail(c4.and_then(|h| h.get("avatar"))));
    let description = meta
        .and_then(|m| m.get("description"))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let vanity = meta
        .and_then(|m| m.get("vanityChannelUrl"))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty());
    let mut handle = vanity
        .and_then(|u| u.rsplit('/').next())
        .filter(|s| s.starts_with('@'))
        .map(str::to_string)
        .or_else(|| extract_text(c4.and_then(|h| h.get("channelHandleText"))));
    let mut subscriber_text = extract_text(c4.and_then(|h| h.get("subscriberCountText")));
    let mut video_count_text = extract_text(c4.and_then(|h| h.get("videosCountText")));

    if let Some(rows) = root
        .pointer("/header/pageHeaderRenderer/content/pageHeaderViewModel/metadata/contentMetadataViewModel/metadataRows")
        .and_then(|v| v.as_array())
    {
        for row in rows {
            if let Some(parts) = row.get("metadataParts").and_then(|v| v.as_array()) {
                for part in parts {
                    let Some(txt) = part
                        .pointer("/text/content")
                        .and_then(|v| v.as_str())
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                    else {
                        continue;
                    };
                    let lower = txt.to_ascii_lowercase();
                    if txt.starts_with('@') {
                        if handle.is_none() {
                            handle = Some(txt.to_string());
                        }
                    } else if lower.contains("subscriber") {
                        if subscriber_text.is_none() {
                            subscriber_text = Some(txt.to_string());
                        }
                    } else if lower.contains("video") && video_count_text.is_none() {
                        video_count_text = Some(txt.to_string());
                    }
                }
            }
        }
    }

    let channel_url = meta
        .and_then(|m| m.get("channelUrl"))
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| format!("https://www.youtube.com/channel/{channel_id}"));

    Some(RemoteChannelInfo {
        channel_id,
        name,
        handle,
        subscriber_text,
        video_count_text,
        description,
        avatar_url,
        channel_url,
        source: SourceKind::YouTube,
        preview_videos: Vec::new(),
    })
}

fn parse_channel_page_json(root: &Value, limit: usize) -> ChannelPageResponse {
    fn walk(
        v: &Value,
        default_ch: Option<(&str, &str)>,
        videos: &mut Vec<RemoteTrackInfo>,
        seen: &mut HashSet<String>,
        continuation: &mut Option<String>,
        limit: usize,
    ) {
        if videos.len() >= limit && continuation.is_some() {
            return;
        }
        match v {
            Value::Object(map) => {
                if videos.len() < limit {
                    if let Some(vid_obj) = map
                        .get("videoRenderer")
                        .or_else(|| map.get("gridVideoRenderer"))
                    {
                        if let Some(tr) = parse_video_renderer(vid_obj, default_ch) {
                            if seen.insert(tr.video_id.clone()) {
                                videos.push(tr);
                            }
                        }
                    }
                    if videos.len() < limit {
                        if let Some(lvm_obj) = map.get("lockupViewModel") {
                            if let Some(tr) = parse_lockup_view_model(lvm_obj, default_ch) {
                                if seen.insert(tr.video_id.clone()) {
                                    videos.push(tr);
                                }
                            }
                        }
                    }
                }
                if continuation.is_none() {
                    if let Some(cont_item) = map.get("continuationItemRenderer") {
                        if let Some(token) = cont_item
                            .pointer("/continuationEndpoint/continuationCommand/token")
                            .or_else(|| cont_item.pointer("/continuationEndpoint/nextContinuationData/continuation"))
                            .and_then(|t| t.as_str())
                            .filter(|s| !s.is_empty())
                        {
                            *continuation = Some(token.to_string());
                        }
                    } else if let Some(token) = map
                        .get("nextContinuationData")
                        .and_then(|c| c.get("continuation"))
                        .and_then(|t| t.as_str())
                        .filter(|s| !s.is_empty())
                    {
                        *continuation = Some(token.to_string());
                    }
                }
                if videos.len() >= limit && continuation.is_some() {
                    return;
                }
                for (key, val) in map {
                    if should_skip_walk_key(key) {
                        continue;
                    }
                    walk(val, default_ch, videos, seen, continuation, limit);
                    if videos.len() >= limit && continuation.is_some() {
                        break;
                    }
                }
            }
            Value::Array(arr) => {
                for item in arr {
                    walk(item, default_ch, videos, seen, continuation, limit);
                    if videos.len() >= limit && continuation.is_some() {
                        break;
                    }
                }
            }
            _ => {}
        }
    }

    let channel = parse_channel_header(root);
    let default_pair = channel
        .as_ref()
        .map(|c| (c.name.as_str(), c.channel_url.as_str()));
    let mut videos = Vec::new();
    let mut seen = HashSet::new();
    let mut continuation = None;
    walk(
        root,
        default_pair,
        &mut videos,
        &mut seen,
        &mut continuation,
        limit,
    );
    ChannelPageResponse {
        channel,
        videos,
        continuation,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_durations_and_normalizes_urls() {
        assert_eq!(parse_duration_text("0:45"), 45);
        assert_eq!(parse_duration_text("42:34"), 42 * 60 + 34);
        assert_eq!(parse_duration_text("1:02:05"), 3600 + 120 + 5);
        assert_eq!(
            normalize_thumb_url("//yt3.ggpht.com/abc=s176"),
            "https://yt3.ggpht.com/abc=s176"
        );
    }

    #[test]
    fn parses_innertube_channel_and_video_renderers() {
        let sample = json!({
            "contents": {
                "twoColumnSearchResultsRenderer": {
                    "primaryContents": {
                        "sectionListRenderer": {
                            "contents": [{
                                "itemSectionRenderer": {
                                    "contents": [
                                        {
                                            "channelRenderer": {
                                                "channelId": "UCX6OQ3DkcsbYNE6H8uQQuVA",
                                                "title": { "simpleText": "MrBeast" },
                                                "navigationEndpoint": {
                                                    "browseEndpoint": {
                                                        "canonicalBaseUrl": "/@MrBeast"
                                                    }
                                                },
                                                "thumbnail": {
                                                    "thumbnails": [
                                                        { "url": "//yt3.ggpht.com/a=s88" },
                                                        { "url": "//yt3.ggpht.com/a=s176" }
                                                    ]
                                                },
                                                "subscriberCountText": { "simpleText": "@MrBeast" },
                                                "videoCountText": { "simpleText": "334M subscribers" },
                                                "descriptionSnippet": { "runs": [{ "text": "SUBSCRIBE FOR A COOKIE" }] }
                                            }
                                        },
                                        {
                                            "videoRenderer": {
                                                "videoId": "abc123XYZ00",
                                                "title": { "runs": [{ "text": "Test Challenge" }] },
                                                "ownerText": {
                                                    "runs": [{
                                                        "text": "MrBeast",
                                                        "navigationEndpoint": {
                                                            "browseEndpoint": {
                                                                "canonicalBaseUrl": "/@MrBeast"
                                                            }
                                                        }
                                                    }]
                                                },
                                                "lengthText": { "simpleText": "14:20" },
                                                "thumbnail": {
                                                    "thumbnails": [{ "url": "https://i.ytimg.com/vi/abc123XYZ00/hqdefault.jpg" }]
                                                }
                                            }
                                        }
                                    ]
                                }
                            }]
                        }
                    }
                }
            }
        });

        let parsed = parse_search_json(&sample);
        assert_eq!(parsed.channels.len(), 1);
        let ch = &parsed.channels[0];
        assert_eq!(ch.name, "MrBeast");
        assert_eq!(ch.handle.as_deref(), Some("@MrBeast"));
        assert_eq!(ch.subscriber_text.as_deref(), Some("334M subscribers"));
        assert_eq!(
            ch.avatar_url.as_deref(),
            Some("https://yt3.ggpht.com/a=s176")
        );
        assert_eq!(parsed.tracks.len(), 1);
        assert_eq!(parsed.tracks[0].duration_seconds, 14 * 60 + 20);
        assert_eq!(
            parsed.tracks[0].channel_url.as_deref(),
            Some("https://www.youtube.com/@MrBeast")
        );
    }

    #[test]
    fn parses_lockup_view_model_channel_page_and_continuation() {
        let browse = json!({
            "metadata": {
                "channelMetadataRenderer": {
                    "title": "SalGaming",
                    "externalId": "UCnkoaVeyWihpKXv4VPcPLVA",
                    "channelUrl": "https://www.youtube.com/channel/UCnkoaVeyWihpKXv4VPcPLVA",
                    "vanityChannelUrl": "https://www.youtube.com/@FahadSalGaming",
                    "avatar": { "thumbnails": [{ "url": "https://yt3.ggpht.com/sal=s176" }] }
                }
            },
            "header": {
                "pageHeaderRenderer": {
                    "content": {
                        "pageHeaderViewModel": {
                            "metadata": {
                                "contentMetadataViewModel": {
                                    "metadataRows": [
                                        {
                                            "metadataParts": [{ "text": { "content": "@FahadSalGaming" } }]
                                        },
                                        {
                                            "metadataParts": [
                                                { "text": { "content": "910K subscribers" } },
                                                { "text": { "content": "1K videos" } }
                                            ]
                                        }
                                    ]
                                }
                            }
                        }
                    }
                }
            },
            "contents": {
                "twoColumnBrowseResultsRenderer": {
                    "tabs": [{
                        "tabRenderer": {
                            "selected": true,
                            "content": {
                                "richGridRenderer": {
                                    "header": {
                                        "feedFilterChipBarRenderer": {
                                            "contents": [{
                                                "chipCloudChipRenderer": {
                                                    "navigationEndpoint": {
                                                        "continuationCommand": { "token": "SORT_CHIP_IGNORE" }
                                                    }
                                                }
                                            }]
                                        }
                                    },
                                    "contents": [
                                        {
                                            "richItemRenderer": {
                                                "content": {
                                                    "lockupViewModel": {
                                                        "contentId": "jQnk370NXcI",
                                                        "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                                        "metadata": {
                                                            "lockupMetadataViewModel": {
                                                                "title": { "content": "GTA 6 Ep 17" }
                                                            }
                                                        },
                                                        "contentImage": {
                                                            "thumbnailViewModel": {
                                                                "image": {
                                                                    "sources": [{ "url": "https://i.ytimg.com/vi/jQnk370NXcI/hq720.jpg" }]
                                                                },
                                                                "overlays": [{
                                                                    "thumbnailBottomOverlayViewModel": {
                                                                        "badges": [{
                                                                            "thumbnailBadgeViewModel": { "text": "1:03:36" }
                                                                        }]
                                                                    }
                                                                }]
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        {
                                            "continuationItemRenderer": {
                                                "continuationEndpoint": {
                                                    "continuationCommand": { "token": "REAL_NEXT_PAGE_TOKEN" }
                                                }
                                            }
                                        }
                                    ]
                                }
                            }
                        }
                    }]
                }
            }
        });

        let page = parse_channel_page_json(&browse, 30);
        assert_eq!(
            page.channel
                .as_ref()
                .and_then(|c| c.video_count_text.as_deref()),
            Some("1K videos")
        );
        assert_eq!(page.videos.len(), 1);
        assert_eq!(page.videos[0].video_id, "jQnk370NXcI");
        assert_eq!(page.videos[0].title, "GTA 6 Ep 17");
        assert_eq!(page.videos[0].channel, "SalGaming");
        assert_eq!(page.videos[0].duration_seconds, 3600 + 3 * 60 + 36);
        assert_eq!(page.continuation.as_deref(), Some("REAL_NEXT_PAGE_TOKEN"));
    }

    #[test]
    fn channel_page_walk_respects_limit_and_exits_early_once_continuation_found() {
        let browse = json!({
            "responseContext": {
                "nested": {
                    "videoRenderer": { "videoId": "SHOULD_SKIP_RESP_CTX", "title": { "simpleText": "Skip" } }
                }
            },
            "contents": {
                "richGridRenderer": {
                    "contents": [
                        { "videoRenderer": { "videoId": "vid1", "title": { "simpleText": "One" } } },
                        { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "TOK_1" } } } },
                        { "videoRenderer": { "videoId": "vid2", "title": { "simpleText": "Two" } } },
                        { "videoRenderer": { "videoId": "vid3", "title": { "simpleText": "Three" } } },
                        { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "TOK_2" } } } }
                    ]
                }
            }
        });

        let page = parse_channel_page_json(&browse, 2);
        assert_eq!(page.videos.len(), 2);
        assert_eq!(page.videos[0].video_id, "vid1");
        assert_eq!(page.videos[1].video_id, "vid2");
        assert_eq!(page.continuation.as_deref(), Some("TOK_1"));
    }

    #[test]
    fn classifies_offline_and_timeout_network_errors() {
        let timeout_err = classify_network_error_detail(true, false, "raw").to_string();
        assert!(timeout_err.to_ascii_lowercase().contains("timed out"));

        let connect_err = classify_network_error_detail(false, true, "raw").to_string();
        assert!(connect_err.to_ascii_lowercase().contains("offline"));

        let dns_err = classify_network_error_detail(
            false,
            false,
            "error sending request: dns error: failed to lookup address information",
        )
        .to_string();
        assert!(dns_err.to_ascii_lowercase().contains("dns"));
    }
}
