//! Feedback & Support Tickets client for PlaiT PC (Supabase Postgres backend).

use serde::{Deserialize, Serialize};
use serde_json::json;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const APP_ID: &str = "plaitpc";
const SUPABASE_URL: &str = "https://wttvrihyhbopgzuilisu.supabase.co";
const SUPABASE_PUBLISHABLE_KEY: &str = "sb_publishable_F4-C9PPFnMMD1l5Mmq4G4g_BctSJXa-";

static HTTP_CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
static UNIQUE_COUNTER: AtomicU64 = AtomicU64::new(1);

fn http_client() -> &'static reqwest::Client {
    HTTP_CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(12))
            .user_agent(concat!("PlaiT-PC/", env!("CARGO_PKG_VERSION")))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum TicketCategory {
    Bug,
    Feature,
    #[default]
    Question,
    Review,
}

impl TicketCategory {
    pub const ALL: [Self; 4] = [Self::Bug, Self::Feature, Self::Question, Self::Review];

    pub fn code(self) -> &'static str {
        match self {
            Self::Bug => "bug",
            Self::Feature => "feature",
            Self::Question => "question",
            Self::Review => "review",
        }
    }

    pub fn from_code(code: &str) -> Self {
        match code.trim().to_ascii_lowercase().as_str() {
            "bug" => Self::Bug,
            "feature" => Self::Feature,
            "review" => Self::Review,
            _ => Self::Question,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Bug => "Bug Report",
            Self::Feature => "Feature Request",
            Self::Question => "Question",
            Self::Review => "Review",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum TicketStatus {
    #[default]
    Open,
    Replied,
    Closed,
}

impl TicketStatus {
    pub fn from_code(code: &str) -> Self {
        match code.trim().to_ascii_lowercase().as_str() {
            "replied" => Self::Replied,
            "closed" => Self::Closed,
            _ => Self::Open,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Open => "Open",
            Self::Replied => "Replied",
            Self::Closed => "Closed",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FeedbackTicket {
    pub id: String,
    pub owner_id: String,
    pub subject: String,
    pub category: TicketCategory,
    pub device_info: String,
    pub status: TicketStatus,
    pub created_at: i64,
    pub updated_at: i64,
    pub last_message: String,
    pub rating: Option<f32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FeedbackMessage {
    pub id: String,
    pub ticket_id: String,
    pub sender: String,
    pub body: String,
    pub created_at: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct FeedbackCache {
    pub access_token: Option<String>,
    pub refresh_token: Option<String>,
    pub user_id: Option<String>,
    pub tickets: Vec<FeedbackTicket>,
    pub messages: HashMap<String, Vec<FeedbackMessage>>,
}

pub fn load_cache(path: &Path) -> FeedbackCache {
    std::fs::read(path)
        .ok()
        .and_then(|bytes| serde_json::from_slice::<FeedbackCache>(&bytes).ok())
        .unwrap_or_default()
}

pub fn save_cache(path: &Path, cache: &FeedbackCache) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let data = serde_json::to_vec_pretty(cache).map_err(|e| e.to_string())?;
    let seq = UNIQUE_COUNTER.fetch_add(1, Ordering::Relaxed);
    let tmp = path.with_file_name(format!(
        "feedback_cache_{}_{}.tmp",
        std::process::id(),
        seq
    ));
    if let Err(e) = std::fs::write(&tmp, &data) {
        let _ = std::fs::remove_file(&tmp);
        return Err(e.to_string());
    }
    if let Err(e) = std::fs::rename(&tmp, path) {
        if path.exists() {
            let _ = std::fs::remove_file(path);
            if let Err(e2) = std::fs::rename(&tmp, path) {
                let _ = std::fs::remove_file(&tmp);
                return Err(e2.to_string());
            }
        } else {
            let _ = std::fs::remove_file(&tmp);
            return Err(e.to_string());
        }
    }
    Ok(())
}

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn generate_id(prefix: &str) -> String {
    let seq = UNIQUE_COUNTER.fetch_add(1, Ordering::Relaxed);
    format!("{prefix}_{}_{}_{}", now_millis(), std::process::id(), seq)
}

pub fn format_device_info(category: TicketCategory, rating: Option<f32>) -> String {
    if category == TicketCategory::Review {
        if let Some(r) = rating {
            let clamped = (r * 2.0).round() / 2.0;
            let clamped = clamped.clamp(0.5, 5.0);
            return format!("rating:{clamped:.1}");
        }
    }
    format!(
        "Windows {} • PlaiT PC v{}",
        std::env::consts::ARCH,
        env!("CARGO_PKG_VERSION")
    )
}

pub fn parse_rating_from_device_info(info: &str) -> Option<f32> {
    let trimmed = info.trim();
    let lower = trimmed.to_ascii_lowercase();
    if !lower.starts_with("rating:") {
        return None;
    }
    let rest = trimmed.split_once(':')?.1.trim();
    let v = rest.parse::<f32>().ok()?;
    if (0.5..=5.0).contains(&v) {
        Some(v)
    } else {
        None
    }
}

fn encode_query_component(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for byte in raw.as_bytes() {
        let ch = *byte as char;
        if ch.is_ascii_alphanumeric() || matches!(ch, '-' | '_' | '.' | '~') {
            out.push(ch);
        } else {
            out.push_str(&format!("%{:02X}", byte));
        }
    }
    out
}

fn map_reqwest_error(err: &reqwest::Error) -> String {
    if err.is_timeout() {
        "Request timed out. Check your internet connection and try again.".into()
    } else if err.is_connect() {
        "No internet connection or feedback server unreachable.".into()
    } else {
        format!("Network error: {err}")
    }
}

#[derive(Debug)]
struct HttpFailure {
    status: Option<u16>,
    message: String,
}

impl HttpFailure {
    fn is_auth_error(&self) -> bool {
        matches!(self.status, Some(401))
            || self.message.to_ascii_lowercase().contains("jwt")
            || self.message.to_ascii_lowercase().contains("expired")
    }
}

pub async fn ensure_session(
    cache: &mut FeedbackCache,
    force_refresh: bool,
) -> Result<(String, String), String> {
    if !force_refresh {
        if let (Some(uid), Some(tok)) = (
            cache.user_id.as_deref().filter(|s| !s.is_empty()),
            cache.access_token.as_deref().filter(|s| !s.is_empty()),
        ) {
            return Ok((uid.to_string(), tok.to_string()));
        }
    }

    let client = http_client();
    let base = SUPABASE_URL.trim_end_matches('/');

    if let Some(refresh_tok) = cache
        .refresh_token
        .as_deref()
        .filter(|s| !s.is_empty())
        .map(str::to_string)
    {
        let payload = serde_json::to_vec(&json!({ "refresh_token": refresh_tok }))
            .map_err(|e| e.to_string())?;
        if let Ok(resp) = client
            .post(format!("{base}/auth/v1/token?grant_type=refresh_token"))
            .header("apikey", SUPABASE_PUBLISHABLE_KEY)
            .header("Content-Type", "application/json; charset=utf-8")
            .body(payload)
            .send()
            .await
        {
            if resp.status().is_success() {
                if let Ok(bytes) = resp.bytes().await {
                    if let Ok(val) = serde_json::from_slice::<serde_json::Value>(&bytes) {
                        let tok = val
                            .get("access_token")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .to_string();
                        let ref_tok = val
                            .get("refresh_token")
                            .and_then(|v| v.as_str())
                            .map(str::to_string)
                            .unwrap_or(refresh_tok);
                        let uid = val
                            .get("user")
                            .and_then(|u| u.get("id"))
                            .and_then(|v| v.as_str())
                            .map(str::to_string)
                            .or_else(|| cache.user_id.clone())
                            .unwrap_or_default();
                        if !tok.is_empty() && !uid.is_empty() {
                            cache.access_token = Some(tok.clone());
                            cache.refresh_token = Some(ref_tok);
                            cache.user_id = Some(uid.clone());
                            return Ok((uid, tok));
                        }
                    }
                }
            }
        }
    }

    let resp = client
        .post(format!("{base}/auth/v1/signup"))
        .header("apikey", SUPABASE_PUBLISHABLE_KEY)
        .header("Content-Type", "application/json; charset=utf-8")
        .body(b"{}".to_vec())
        .send()
        .await
        .map_err(|e| map_reqwest_error(&e))?;

    let status = resp.status();
    let bytes = resp.bytes().await.map_err(|e| map_reqwest_error(&e))?;
    if !status.is_success() {
        let detail = String::from_utf8_lossy(&bytes);
        return Err(format!("Feedback authentication failed (HTTP {}): {detail}", status.as_u16()));
    }
    let val: serde_json::Value =
        serde_json::from_slice(&bytes).map_err(|e| format!("Invalid auth response: {e}"))?;
    let tok = val
        .get("access_token")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let ref_tok = val
        .get("refresh_token")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let uid = val
        .get("user")
        .and_then(|u| u.get("id"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    if tok.is_empty() || uid.is_empty() {
        return Err("Feedback session unavailable (anonymous sign-up returned empty credentials).".into());
    }

    cache.access_token = Some(tok.clone());
    if !ref_tok.is_empty() {
        cache.refresh_token = Some(ref_tok);
    }
    cache.user_id = Some(uid.clone());
    Ok((uid, tok))
}

async fn post_json(url: &str, bearer: &str, payload: &serde_json::Value) -> Result<(), HttpFailure> {
    let body = serde_json::to_vec(payload).map_err(|e| HttpFailure {
        status: None,
        message: e.to_string(),
    })?;
    let resp = http_client()
        .post(url)
        .header("apikey", SUPABASE_PUBLISHABLE_KEY)
        .header("Authorization", format!("Bearer {bearer}"))
        .header("Content-Type", "application/json; charset=utf-8")
        .header("Prefer", "return=minimal")
        .body(body)
        .send()
        .await
        .map_err(|e| HttpFailure {
            status: None,
            message: map_reqwest_error(&e),
        })?;
    let status = resp.status();
    if !status.is_success() {
        let bytes = resp.bytes().await.unwrap_or_default();
        return Err(HttpFailure {
            status: Some(status.as_u16()),
            message: format!(
                "Server HTTP {}: {}",
                status.as_u16(),
                String::from_utf8_lossy(&bytes)
            ),
        });
    }
    Ok(())
}

async fn patch_json(url: &str, bearer: &str, payload: &serde_json::Value) -> Result<(), HttpFailure> {
    let body = serde_json::to_vec(payload).map_err(|e| HttpFailure {
        status: None,
        message: e.to_string(),
    })?;
    let resp = http_client()
        .patch(url)
        .header("apikey", SUPABASE_PUBLISHABLE_KEY)
        .header("Authorization", format!("Bearer {bearer}"))
        .header("Content-Type", "application/json; charset=utf-8")
        .header("Prefer", "return=minimal")
        .body(body)
        .send()
        .await
        .map_err(|e| HttpFailure {
            status: None,
            message: map_reqwest_error(&e),
        })?;
    let status = resp.status();
    if !status.is_success() {
        let bytes = resp.bytes().await.unwrap_or_default();
        return Err(HttpFailure {
            status: Some(status.as_u16()),
            message: format!(
                "Server HTTP {}: {}",
                status.as_u16(),
                String::from_utf8_lossy(&bytes)
            ),
        });
    }
    Ok(())
}

async fn get_json(url: &str, bearer: &str) -> Result<serde_json::Value, HttpFailure> {
    let resp = http_client()
        .get(url)
        .header("apikey", SUPABASE_PUBLISHABLE_KEY)
        .header("Authorization", format!("Bearer {bearer}"))
        .send()
        .await
        .map_err(|e| HttpFailure {
            status: None,
            message: map_reqwest_error(&e),
        })?;
    let status = resp.status();
    let bytes = resp.bytes().await.map_err(|e| HttpFailure {
        status: None,
        message: map_reqwest_error(&e),
    })?;
    if !status.is_success() {
        return Err(HttpFailure {
            status: Some(status.as_u16()),
            message: format!(
                "Server HTTP {}: {}",
                status.as_u16(),
                String::from_utf8_lossy(&bytes)
            ),
        });
    }
    serde_json::from_slice(&bytes).map_err(|e| HttpFailure {
        status: Some(status.as_u16()),
        message: format!("Invalid JSON from server: {e}"),
    })
}

async fn insert_ticket_and_first_message(
    bearer: &str,
    ticket: &FeedbackTicket,
    first_msg: &FeedbackMessage,
) -> Result<(), HttpFailure> {
    let base = SUPABASE_URL.trim_end_matches('/');
    let mut ticket_json = json!({
        "id": ticket.id,
        "app_id": APP_ID,
        "owner_id": ticket.owner_id,
        "category": ticket.category.code(),
        "device_info": ticket.device_info,
        "status": "open",
        "last_message": ticket.last_message,
        "deleted_by_user": false,
        "created_at": ticket.created_at,
        "updated_at": ticket.updated_at,
    });
    if !ticket.subject.trim().is_empty() {
        ticket_json["subject"] = json!(ticket.subject.trim());
    }

    if let Err(err) = post_json(&format!("{base}/rest/v1/tickets"), bearer, &ticket_json).await {
        if !ticket.subject.trim().is_empty()
            && (err.message.contains("PGRST204") || err.message.contains("subject"))
        {
            if let Some(obj) = ticket_json.as_object_mut() {
                obj.remove("subject");
            }
            post_json(&format!("{base}/rest/v1/tickets"), bearer, &ticket_json).await?;
        } else {
            return Err(err);
        }
    }

    let msg_json = json!({
        "id": first_msg.id,
        "ticket_id": ticket.id,
        "sender": first_msg.sender,
        "body": first_msg.body,
        "created_at": first_msg.created_at,
    });
    post_json(&format!("{base}/rest/v1/ticket_messages"), bearer, &msg_json).await?;

    let patch = json!({
        "status": "open",
        "updated_at": first_msg.created_at,
        "last_message": first_msg.body.chars().take(120).collect::<String>(),
    });
    let encoded_id = encode_query_component(&ticket.id);
    patch_json(
        &format!("{base}/rest/v1/tickets?id=eq.{encoded_id}"),
        bearer,
        &patch,
    )
    .await
}

pub async fn create_ticket(
    cache_path: PathBuf,
    category: TicketCategory,
    subject: String,
    body: String,
    rating: Option<f32>,
) -> Result<(FeedbackCache, FeedbackTicket), String> {
    let trimmed_body = body.trim().to_string();
    if trimmed_body.is_empty() {
        return Err("Please write a message before submitting feedback.".into());
    }

    let mut cache = load_cache(&cache_path);
    let (uid, token) = ensure_session(&mut cache, false).await?;
    let _ = save_cache(&cache_path, &cache);

    let now = now_millis();
    let trimmed_subject = subject.trim().to_string();
    let device_info = format_device_info(category, rating);
    let parsed_rating = parse_rating_from_device_info(&device_info);
    let last_msg_preview: String = trimmed_body.chars().take(120).collect();

    let mut ticket = FeedbackTicket {
        id: generate_id("tk"),
        owner_id: uid.clone(),
        subject: trimmed_subject,
        category,
        device_info,
        status: TicketStatus::Open,
        created_at: now,
        updated_at: now,
        last_message: last_msg_preview,
        rating: parsed_rating,
    };
    let mut first_msg = FeedbackMessage {
        id: generate_id("msg"),
        ticket_id: ticket.id.clone(),
        sender: "user".into(),
        body: trimmed_body,
        created_at: now,
    };

    match insert_ticket_and_first_message(&token, &ticket, &first_msg).await {
        Ok(()) => {}
        Err(err) if err.is_auth_error() => {
            let (new_uid, new_token) = ensure_session(&mut cache, true).await?;
            if new_uid != ticket.owner_id {
                ticket.owner_id = new_uid;
                ticket.id = generate_id("tk");
                first_msg.ticket_id = ticket.id.clone();
            }
            insert_ticket_and_first_message(&new_token, &ticket, &first_msg)
                .await
                .map_err(|e| e.message)?;
        }
        Err(err) => return Err(err.message),
    }

    cache.tickets.retain(|t| t.id != ticket.id);
    cache.tickets.insert(0, ticket.clone());
    cache.messages.insert(ticket.id.clone(), vec![first_msg]);
    let _ = save_cache(&cache_path, &cache);

    Ok((cache, ticket))
}

async fn post_reply_with_bearer(
    bearer: &str,
    ticket_id: &str,
    msg: &FeedbackMessage,
) -> Result<(), HttpFailure> {
    let base = SUPABASE_URL.trim_end_matches('/');
    let msg_json = json!({
        "id": msg.id,
        "ticket_id": ticket_id,
        "sender": msg.sender,
        "body": msg.body,
        "created_at": msg.created_at,
    });
    post_json(&format!("{base}/rest/v1/ticket_messages"), bearer, &msg_json).await?;

    let patch = json!({
        "status": "open",
        "updated_at": msg.created_at,
        "last_message": msg.body.chars().take(120).collect::<String>(),
    });
    let encoded_id = encode_query_component(ticket_id);
    patch_json(
        &format!("{base}/rest/v1/tickets?id=eq.{encoded_id}"),
        bearer,
        &patch,
    )
    .await
}

pub async fn send_reply(
    cache_path: PathBuf,
    ticket_id: String,
    body: String,
) -> Result<(FeedbackCache, Vec<FeedbackMessage>), String> {
    let trimmed = body.trim().to_string();
    if trimmed.is_empty() {
        return Err("Reply cannot be empty.".into());
    }

    let mut cache = load_cache(&cache_path);
    let (_, token) = ensure_session(&mut cache, false).await?;
    let now = now_millis();
    let msg = FeedbackMessage {
        id: generate_id("msg"),
        ticket_id: ticket_id.clone(),
        sender: "user".into(),
        body: trimmed,
        created_at: now,
    };

    match post_reply_with_bearer(&token, &ticket_id, &msg).await {
        Ok(()) => {}
        Err(err) if err.is_auth_error() => {
            let (_, refreshed) = ensure_session(&mut cache, true).await?;
            post_reply_with_bearer(&refreshed, &ticket_id, &msg)
                .await
                .map_err(|e| e.message)?;
        }
        Err(err) => return Err(err.message),
    }

    let entry = cache.messages.entry(ticket_id.clone()).or_default();
    entry.push(msg.clone());
    if let Some(t) = cache.tickets.iter_mut().find(|t| t.id == ticket_id) {
        t.status = TicketStatus::Open;
        t.updated_at = now;
        t.last_message = msg.body.chars().take(120).collect();
    }
    let updated_msgs = cache.messages.get(&ticket_id).cloned().unwrap_or_default();
    let _ = save_cache(&cache_path, &cache);
    Ok((cache, updated_msgs))
}

fn parse_tickets_array(val: &serde_json::Value) -> Vec<FeedbackTicket> {
    let Some(arr) = val.as_array() else {
        return Vec::new();
    };
    arr.iter()
        .filter_map(|o| {
            let id = o.get("id")?.as_str()?.to_string();
            let device_info = o
                .get("device_info")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            let rating = parse_rating_from_device_info(&device_info);
            Some(FeedbackTicket {
                id,
                owner_id: o
                    .get("owner_id")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
                subject: o
                    .get("subject")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
                category: TicketCategory::from_code(
                    o.get("category").and_then(|v| v.as_str()).unwrap_or("question"),
                ),
                device_info,
                status: TicketStatus::from_code(
                    o.get("status").and_then(|v| v.as_str()).unwrap_or("open"),
                ),
                created_at: o.get("created_at").and_then(|v| v.as_i64()).unwrap_or(0),
                updated_at: o.get("updated_at").and_then(|v| v.as_i64()).unwrap_or(0),
                last_message: o
                    .get("last_message")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
                rating,
            })
        })
        .collect()
}

fn parse_messages_array(val: &serde_json::Value, ticket_id: &str) -> Vec<FeedbackMessage> {
    let Some(arr) = val.as_array() else {
        return Vec::new();
    };
    arr.iter()
        .filter_map(|o| {
            Some(FeedbackMessage {
                id: o.get("id")?.as_str()?.to_string(),
                ticket_id: ticket_id.to_string(),
                sender: o
                    .get("sender")
                    .and_then(|v| v.as_str())
                    .unwrap_or("user")
                    .to_string(),
                body: o
                    .get("body")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
                created_at: o.get("created_at").and_then(|v| v.as_i64()).unwrap_or(0),
            })
        })
        .collect()
}

pub async fn refresh_tickets(cache_path: PathBuf) -> Result<FeedbackCache, String> {
    let mut cache = load_cache(&cache_path);
    let (uid, token) = ensure_session(&mut cache, false).await?;
    let base = SUPABASE_URL.trim_end_matches('/');
    let encoded_uid = encode_query_component(&uid);
    let url = format!(
        "{base}/rest/v1/tickets?owner_id=eq.{encoded_uid}&app_id=eq.{APP_ID}&deleted_by_user=eq.false&order=updated_at.desc"
    );

    let val = match get_json(&url, &token).await {
        Ok(v) => v,
        Err(err) if err.is_auth_error() => {
            let (new_uid, new_token) = ensure_session(&mut cache, true).await?;
            let retry_url = format!(
                "{base}/rest/v1/tickets?owner_id=eq.{}&app_id=eq.{APP_ID}&deleted_by_user=eq.false&order=updated_at.desc",
                encode_query_component(&new_uid)
            );
            get_json(&retry_url, &new_token)
                .await
                .map_err(|e| e.message)?
        }
        Err(err) => return Err(err.message),
    };

    cache.tickets = parse_tickets_array(&val);
    let _ = save_cache(&cache_path, &cache);
    Ok(cache)
}

pub async fn fetch_messages(
    cache_path: PathBuf,
    ticket_id: String,
) -> Result<(FeedbackCache, Vec<FeedbackMessage>), String> {
    let mut cache = load_cache(&cache_path);
    let (_, token) = ensure_session(&mut cache, false).await?;
    let base = SUPABASE_URL.trim_end_matches('/');
    let encoded_id = encode_query_component(&ticket_id);
    let url = format!("{base}/rest/v1/ticket_messages?ticket_id=eq.{encoded_id}&order=created_at.asc");

    let val = match get_json(&url, &token).await {
        Ok(v) => v,
        Err(err) if err.is_auth_error() => {
            let (_, refreshed) = ensure_session(&mut cache, true).await?;
            get_json(&url, &refreshed).await.map_err(|e| e.message)?
        }
        Err(err) => return Err(err.message),
    };

    let msgs = parse_messages_array(&val, &ticket_id);
    cache.messages.insert(ticket_id, msgs.clone());
    let _ = save_cache(&cache_path, &cache);
    Ok((cache, msgs))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cache_save_and_load_round_trip() {
        let dir = std::env::temp_dir().join(format!("plait_feedback_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let path = dir.join("feedback_cache.json");

        let ticket = FeedbackTicket {
            id: "tk_1".into(),
            owner_id: "uid_1".into(),
            subject: "Theme toggle".into(),
            category: TicketCategory::Feature,
            device_info: "Windows x86_64 • PlaiT PC v0.1.0".into(),
            status: TicketStatus::Replied,
            created_at: 1000,
            updated_at: 2000,
            last_message: "Thanks!".into(),
            rating: None,
        };
        let mut cache = FeedbackCache {
            access_token: Some("tok_abc".into()),
            refresh_token: Some("ref_xyz".into()),
            user_id: Some("uid_1".into()),
            tickets: vec![ticket],
            messages: HashMap::new(),
        };
        cache.messages.insert(
            "tk_1".into(),
            vec![FeedbackMessage {
                id: "m_1".into(),
                ticket_id: "tk_1".into(),
                sender: "admin".into(),
                body: "Added in v0.1.0!".into(),
                created_at: 2000,
            }],
        );

        save_cache(&path, &cache).expect("save cache");
        let loaded = load_cache(&path);
        assert_eq!(loaded.user_id.as_deref(), Some("uid_1"));
        assert_eq!(loaded.tickets.len(), 1);
        assert_eq!(loaded.tickets[0].status, TicketStatus::Replied);
        assert_eq!(loaded.messages["tk_1"].len(), 1);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn category_and_status_codes_round_trip() {
        assert_eq!(TicketCategory::from_code("BUG"), TicketCategory::Bug);
        assert_eq!(TicketCategory::from_code("feature"), TicketCategory::Feature);
        assert_eq!(TicketCategory::from_code("review"), TicketCategory::Review);
        assert_eq!(TicketCategory::from_code("unknown"), TicketCategory::Question);

        assert_eq!(TicketStatus::from_code("replied"), TicketStatus::Replied);
        assert_eq!(TicketStatus::from_code("CLOSED"), TicketStatus::Closed);
        assert_eq!(TicketStatus::from_code("other"), TicketStatus::Open);
    }

    #[test]
    fn review_rating_formats_and_parses_device_info() {
        let info = format_device_info(TicketCategory::Review, Some(4.5));
        assert_eq!(info, "rating:4.5");
        assert_eq!(parse_rating_from_device_info(&info), Some(4.5));

        let bug_info = format_device_info(TicketCategory::Bug, Some(4.5));
        assert!(bug_info.contains("Windows"));
        assert_eq!(parse_rating_from_device_info(&bug_info), None);
    }
}
