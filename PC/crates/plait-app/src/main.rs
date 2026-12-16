//! PlaiT PC — Performance-first Rust desktop audio player & playlist organizer.

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod feedback;
mod icons;
mod theme;
mod thumbs;
mod waveform;

use feedback::{
    create_ticket, fetch_messages, load_cache, refresh_tickets, send_reply, FeedbackCache,
    FeedbackMessage, TicketCategory, TicketStatus,
};
use iced::alignment::Vertical;
use iced::time::every;
use iced::widget::{
    button, checkbox, column, container, image as img_widget, mouse_area, row, scrollable, stack,
    text, text_input, toggler, Space,
};
use iced::{Color, ContentFit, Element, Length, Padding, Subscription, Task, Theme};
use plait_audio::{AudioCommand, AudioEngineHandle, PlaybackSnapshot};
use plait_core::backup::{parse_backup, BackupSelection};
use plait_core::event::AppEvent;
use plait_core::i18n::{Language, Strings};
use plait_core::model::{
    FollowedCreator, Playlist, PlaylistSummary, Preset, PresetTrackRow, SourceKind, Track,
    TrackKeyframe, DEFAULT_PRESET_NAME, FAVOURITES_PLAYLIST_ID,
};
use plait_core::settings::{AppSettings, RepeatMode, ThemeMode};
use plait_core::APP_NAME;
use plait_ext::ExtensionRegistry;
use plait_sources::{
    find_cached_audio, innertube, scan_files, scan_folder, webpage_url_for_track,
    ChannelPageResponse, RemoteChannelInfo, RemoteSearchResponse, RemoteTrackInfo, SourceRegistry,
    YtDlpSource,
};
use plait_storage::{Database, SettingsStore, ThumbCache};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use theme::{
    borderless_input_style, card_button_style, card_style, chip_button_style, circle_play_style,
    colors_for, cover_box_style, full_player_style, ghost_button_style, hero_card_style,
    high_card_style, iced_theme, nav_button_style, omnibar_style, palette_for_track,
    pill_button_style, playback_bar_style, primary_button_style, rail_style,
    tile_card_button_style, toggle_pill_style, track_row_style, with_alpha, AuroraPalette,
    PlaitColors, HEART_PINK, KEYFRAME_START, KEYFRAME_STOP, SC_ORANGE, YT_RED,
};
use thumbs::{download_and_prepare_thumb, prepare_custom_playlist_cover};
use waveform::{smooth_slider_view, spinner_icon, waveform_view, WaveformCanvas};

const SPEEDS: &[f32] = &[0.5, 0.75, 1.0, 1.25, 1.5, 2.0];
const THUMB_RETRY_COOLDOWN: Duration = Duration::from_secs(30);
const DEBOUNCE_VOLUME_MS: u64 = 300;
const DEBOUNCE_BLUR_SLIDER_MS: u64 = 280;
const DEBOUNCE_BLUR_TOGGLE_MS: u64 = 200;
const SEEK_COMMIT_HOLD_MS: u64 = 650;
const SEEK_SETTLE_TOLERANCE_MS: u64 = 2500;
const NAV_GUARD_MS: u64 = 120;
const RESOLVE_HANDOFF_GUARD_MS: u64 = 1500;

fn load_window_icon() -> Option<iced::window::Icon> {
    let bytes = include_bytes!("../../../installer/plait.ico");
    let img = image::load_from_memory(bytes).ok()?.to_rgba8();
    let (w, h) = img.dimensions();
    iced::window::icon::from_rgba(img.into_raw(), w, h).ok()
}

fn main() -> iced::Result {
    iced::application(PlaitApp::title, PlaitApp::update, PlaitApp::view)
        .subscription(PlaitApp::subscription)
        .theme(PlaitApp::theme)
        .antialiasing(true)
        .window(iced::window::Settings {
            size: iced::Size::new(1220.0, 780.0),
            icon: load_window_icon(),
            ..Default::default()
        })
        .run_with(PlaitApp::boot)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum NavTab {
    Library,
    Search,
    Settings,
    Extensions,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SearchFilterToggle {
    All,
    YouTube,
    SoundCloud,
    Channels,
    Tracks,
}

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
struct SearchFilters {
    youtube: bool,
    soundcloud: bool,
    channels: bool,
    tracks: bool,
}

impl SearchFilters {
    fn is_all(self) -> bool {
        !self.youtube && !self.soundcloud && !self.channels && !self.tracks
    }

    fn toggle(&mut self, t: SearchFilterToggle) {
        match t {
            SearchFilterToggle::All => *self = Self::default(),
            SearchFilterToggle::YouTube => self.youtube = !self.youtube,
            SearchFilterToggle::SoundCloud => self.soundcloud = !self.soundcloud,
            SearchFilterToggle::Channels => self.channels = !self.channels,
            SearchFilterToggle::Tracks => self.tracks = !self.tracks,
        }
    }

    fn show_channels(self) -> bool {
        self.channels || !self.tracks
    }

    fn show_tracks(self) -> bool {
        self.tracks || !self.channels
    }

    fn matches_source(self, source: SourceKind) -> bool {
        if !self.youtube && !self.soundcloud {
            return true;
        }
        (self.youtube && source == SourceKind::YouTube)
            || (self.soundcloud && source == SourceKind::SoundCloud)
    }
}

#[derive(Debug, Clone)]
enum Message {
    Tick,
    SelectTab(NavTab),
    SelectPlaylist(String),
    SelectPreset(i64),
    ToggleNewPlaylistBox,
    NewPlaylistInput(String),
    CreatePlaylist,
    DeletePlaylist(String),
    ToggleNewPresetBox,
    NewPresetInput(String),
    CreatePreset,
    DeletePreset(i64),
    ToggleShowHidden,
    AddLocalFiles,
    LocalFilesScanned(Result<Option<Vec<Track>>, String>),
    ImportLocalFolder,
    LocalFolderScanned(Result<Option<(PathBuf, Vec<Track>)>, String>),
    OmniInputChanged(String),
    SubmitOmniImport,
    UrlImportFinished(Result<(String, usize), String>),
    SyncCurrentPlaylist,
    PlayFirstInPlaylist,
    ShufflePlayPlaylist,
    PlayTrackAt(usize),
    CloudAudioReady {
        seq: u64,
        track_id: i64,
        resume_in_queue: bool,
        res: Result<(String, String), String>,
    },
    ThumbReady(String, PathBuf),
    ThumbFailed(String),
    // Playlist cover editing
    HeroCoverHovered(bool),
    ToggleCoverPicker,
    UploadPlaylistCover,
    PlaylistCoverPicked(String, Option<PathBuf>),
    SetPlaylistCoverFromTrack(String),
    ResetPlaylistCover,
    TogglePlayPause,
    NextTrack,
    PrevTrack,
    SeekPreview(f32),
    SeekCommit(f32),
    SeekRelative(i64),
    CycleSpeed,
    ToggleShuffle,
    CycleRepeat,
    SetVolume(f32),
    ToggleFullPlayer(bool),
    ToggleTrackMenu(i64),
    ToggleTrackFavourite(Track),
    ToggleTrackHidden(i64, bool),
    MoveTrackInPreset(usize, isize),
    ToggleTrackBlur(String, bool),
    DownloadTrackOffline(Track),
    RemoveTrackFromPlaylist(String),
    // Search & Following
    RemoteSearchInput(String),
    ToggleSearchFilter(SearchFilterToggle),
    RunRemoteSearch,
    RemoteSearchFinished(u64, Result<RemoteSearchResponse, String>),
    PlayRemoteTrack(RemoteTrackInfo),
    AddRemoteTrackToPlaylist(RemoteTrackInfo),
    DownloadRemoteTrack(RemoteTrackInfo),
    RemoteDownloadFinished(String, Result<String, String>),
    ToggleFollowChannel(RemoteChannelInfo),
    OpenChannelPage(RemoteChannelInfo),
    LoadMoreChannelVideos,
    ChannelPageLoaded {
        seq: u64,
        append: bool,
        res: Result<ChannelPageResponse, String>,
    },
    ClearActiveChannel,
    UnfollowCreator(String),
    // Keyframe editor
    KfSetStartToCurrent,
    KfClearStart,
    KfToggleStartFade(bool),
    KfSetStopToCurrent,
    KfClearStop,
    KfToggleStopFade(bool),
    KfSave,
    KfClearAll,
    // Settings & Backup
    SetTheme(ThemeMode),
    ToggleThemeQuick,
    SetLanguage(Language),
    SetBlurPercent(f32),
    ToggleAmbientMode(bool),
    BrowseYtDlp,
    YtDlpPicked(Option<PathBuf>),
    ToggleBackupField(&'static str, bool),
    ExportBackup,
    BackupExportPathPicked(Option<PathBuf>),
    ImportBackup,
    BackupImportFileRead(Result<Option<String>, String>),
    DismissBanner,
    // Feedback & Support Tickets
    FeedbackSelectCategory(TicketCategory),
    FeedbackSubjectChanged(String),
    FeedbackBodyChanged(String),
    FeedbackRatingChanged(f32),
    FeedbackSubmit,
    FeedbackSubmitted(Result<(FeedbackCache, feedback::FeedbackTicket), String>),
    FeedbackRefreshTickets,
    FeedbackTicketsRefreshed(Result<FeedbackCache, String>),
    FeedbackOpenTicket(String),
    FeedbackMessagesLoaded(String, Result<(FeedbackCache, Vec<FeedbackMessage>), String>),
    FeedbackReplyChanged(String),
    FeedbackSendReply,
    FeedbackReplySent(String, Result<(FeedbackCache, Vec<FeedbackMessage>), String>),
}

struct PlaitApp {
    db: Option<Database>,
    startup_error: Option<String>,
    settings: AppSettings,
    settings_path: PathBuf,
    downloads_dir: PathBuf,
    audio_cache_dir: PathBuf,
    thumb_cache: ThumbCache,
    audio: AudioEngineHandle,
    snap: PlaybackSnapshot,
    sources: SourceRegistry,
    extensions: ExtensionRegistry,

    tab: NavTab,
    full_player_open: bool,
    status_banner: Option<String>,
    last_track_id: Option<String>,
    last_is_playing: bool,

    // Library state
    playlists: Vec<PlaylistSummary>,
    selected_playlist_id: Option<String>,
    presets: Vec<Preset>,
    selected_preset_id: Option<i64>,
    rows: Vec<PresetTrackRow>,
    favourites_ids: HashSet<String>,
    blurred_video_ids: HashSet<String>,
    show_hidden: bool,
    open_track_menu_id: Option<i64>,
    omni_query: String,
    show_new_playlist_input: bool,
    new_playlist_title: String,
    show_new_preset_input: bool,
    new_preset_name: String,

    // Fine-grained async / network / tool availability state
    searching: bool,
    channel_loading: bool,
    channel_seq: u64,
    importing_url: bool,
    downloading_ids: HashSet<String>,
    ytdlp_available: bool,

    buffering_title: Option<String>,
    resolving_track_id: Option<i64>,
    resolve_seq: u64,
    buffering_cancelled: bool,
    pending_nav_guard: Option<(i64, Instant)>,
    handed_off_resolve: Option<(i64, Instant)>,
    spinner_phase: f32,

    // Debounced control persistence / execution
    volume_save_due: Option<Instant>,
    blur_commit_due: Option<Instant>,
    pending_blur_writes: HashMap<String, (bool, Instant)>,
    seek_preview_ms: Option<u64>,
    seek_target_ms: Option<u64>,
    seek_snap_hold_until: Option<Instant>,

    // Cached cover paths keyed by thumb_key(video_id, blur, blur_percent)
    thumb_paths: HashMap<String, PathBuf>,
    thumb_inflight: HashSet<String>,
    thumb_failed_at: HashMap<String, Instant>,
    hero_cover_hovered: bool,
    cover_picker_open: bool,
    custom_cover_handles: HashMap<String, img_widget::Handle>,

    // Keyframe draft for currently playing track
    kf_draft: TrackKeyframe,

    // Search & Following state
    remote_query: String,
    search_filters: SearchFilters,
    last_searched_query: String,
    last_searched_filters: SearchFilters,
    search_seq: u64,
    remote_channels: Vec<RemoteChannelInfo>,
    remote_results: Vec<RemoteTrackInfo>,
    active_channel: Option<RemoteChannelInfo>,
    channel_videos: Vec<RemoteTrackInfo>,
    channel_continuation: Option<String>,
    followed: Vec<FollowedCreator>,

    // Backup toggles
    backup_sel: BackupSelection,

    // Feedback & Support Tickets state
    feedback_cache_path: PathBuf,
    feedback_cache: FeedbackCache,
    feedback_category: TicketCategory,
    feedback_subject: String,
    feedback_body: String,
    feedback_rating: f32,
    feedback_selected_ticket_id: Option<String>,
    feedback_reply_input: String,
    feedback_busy: bool,
    feedback_sending: bool,
}

impl PlaitApp {
    fn boot() -> (Self, Task<Message>) {
        let base_dir = dirs::data_local_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join("PlaiT");
        let db_path = base_dir.join("plait.db");
        let settings_path = base_dir.join("settings.toml");
        let cache_dir = base_dir.join("cache");
        let audio_cache_dir = cache_dir.join("audio");
        let downloads_dir = base_dir.join("downloads");
        let feedback_cache_path = base_dir.join("feedback_cache.json");
        let feedback_cache = load_cache(&feedback_cache_path);
        let initial_ticket_id = feedback_cache.tickets.first().map(|t| t.id.clone());
        let _ = std::fs::create_dir_all(&audio_cache_dir);

        let (db, startup_error) = match Database::open(&db_path) {
            Ok(db) => (Some(db), None),
            Err(primary_err) => {
                let msg = format!(
                    "Failed to open library database at {}: {primary_err}. Running in temporary in-memory mode (changes will not persist).",
                    db_path.display()
                );
                match Database::open_in_memory() {
                    Ok(mem_db) => (Some(mem_db), Some(msg)),
                    Err(mem_err) => (
                        None,
                        Some(format!(
                            "Failed to open library database at {}: {primary_err} (in-memory fallback also failed: {mem_err}).",
                            db_path.display()
                        )),
                    ),
                }
            }
        };
        let mut settings = SettingsStore::load(&settings_path).unwrap_or_default();
        if let Some(dir) = &settings.download_dir {
            let _ = std::fs::create_dir_all(dir);
        } else {
            let _ = std::fs::create_dir_all(&downloads_dir);
            settings.download_dir = Some(downloads_dir.clone());
        }

        let ytdlp_available =
            YtDlpSource::detect_binary(settings.yt_dlp_path.as_deref()).is_some();

        let audio = AudioEngineHandle::start(settings.volume, settings.playback_speed);
        audio.send(AudioCommand::SetShuffle(settings.shuffle));
        audio.send(AudioCommand::SetRepeat(settings.repeat_mode));
        let snap = audio.snapshot();

        let sources = SourceRegistry::with_defaults();
        let mut extensions = ExtensionRegistry::with_defaults();
        extensions.dispatch(&AppEvent::Initialized);

        let mut app = Self {
            db,
            startup_error: startup_error.clone(),
            settings,
            settings_path,
            downloads_dir,
            audio_cache_dir,
            thumb_cache: ThumbCache::new(cache_dir),
            audio,
            snap,
            sources,
            extensions,
            tab: NavTab::Library,
            full_player_open: false,
            status_banner: startup_error,
            last_track_id: None,
            last_is_playing: false,
            playlists: Vec::new(),
            selected_playlist_id: None,
            presets: Vec::new(),
            selected_preset_id: None,
            rows: Vec::new(),
            favourites_ids: HashSet::new(),
            blurred_video_ids: HashSet::new(),
            show_hidden: false,
            open_track_menu_id: None,
            omni_query: String::new(),
            show_new_playlist_input: false,
            new_playlist_title: String::new(),
            show_new_preset_input: false,
            new_preset_name: String::new(),
            searching: false,
            channel_loading: false,
            channel_seq: 0,
            importing_url: false,
            downloading_ids: HashSet::new(),
            ytdlp_available,
            buffering_title: None,
            resolving_track_id: None,
            resolve_seq: 0,
            buffering_cancelled: false,
            pending_nav_guard: None,
            handed_off_resolve: None,
            spinner_phase: 0.0,
            volume_save_due: None,
            blur_commit_due: None,
            pending_blur_writes: HashMap::new(),
            seek_preview_ms: None,
            seek_target_ms: None,
            seek_snap_hold_until: None,
            thumb_paths: HashMap::new(),
            thumb_inflight: HashSet::new(),
            thumb_failed_at: HashMap::new(),
            hero_cover_hovered: false,
            cover_picker_open: false,
            custom_cover_handles: HashMap::new(),
            kf_draft: TrackKeyframe::default(),
            remote_query: String::new(),
            search_filters: SearchFilters::default(),
            last_searched_query: String::new(),
            last_searched_filters: SearchFilters::default(),
            search_seq: 0,
            remote_channels: Vec::new(),
            remote_results: Vec::new(),
            active_channel: None,
            channel_videos: Vec::new(),
            channel_continuation: None,
            followed: Vec::new(),
            backup_sel: BackupSelection::default(),
            feedback_cache_path,
            feedback_cache,
            feedback_category: TicketCategory::Bug,
            feedback_subject: String::new(),
            feedback_body: String::new(),
            feedback_rating: 5.0,
            feedback_selected_ticket_id: initial_ticket_id,
            feedback_reply_input: String::new(),
            feedback_busy: false,
            feedback_sending: false,
        };

        app.ensure_favourites_playlist();
        app.reload_library();
        app.reload_following();
        let thumb_task = app.queue_visible_thumbs();

        (app, thumb_task)
    }

    fn title(&self) -> String {
        if let Some(t) = &self.snap.current_track {
            if self.snap.is_playing {
                return format!("{} · {} — {}", APP_NAME, t.title, t.channel);
            }
        }
        format!("{APP_NAME} PC")
    }

    fn theme(&self) -> Theme {
        iced_theme(self.settings.theme)
    }

    fn subscription(&self) -> Subscription<Message> {
        if self.resolving_track_id.is_some()
            || self.pending_nav_guard.is_some()
            || self.snap.is_seeking
            || self.seek_target_ms.is_some()
        {
            every(Duration::from_millis(50)).map(|_| Message::Tick)
        } else if self.snap.is_playing
            || self.searching
            || self.channel_loading
            || self.importing_url
            || !self.downloading_ids.is_empty()
            || self.feedback_busy
            || self.feedback_sending
            || self.has_pending_debounces()
        {
            every(Duration::from_millis(90)).map(|_| Message::Tick)
        } else {
            every(Duration::from_millis(450)).map(|_| Message::Tick)
        }
    }

    fn update(&mut self, msg: Message) -> Task<Message> {
        match msg {
            Message::Tick => {
                if self.resolving_track_id.is_some()
                    || self.snap.is_seeking
                    || !self.downloading_ids.is_empty()
                {
                    self.spinner_phase =
                        (self.spinner_phase + 0.35) % std::f32::consts::TAU;
                }
                let debounce_task = self.flush_due_debounces();
                let sync_task = self.sync_snapshot();
                return Task::batch([debounce_task, sync_task]);
            }
            Message::SelectTab(tab) => {
                self.tab = tab;
                self.full_player_open = false;
                self.open_track_menu_id = None;
                if tab == NavTab::Settings {
                    self.refresh_ytdlp_available();
                    if !self.feedback_busy {
                        return self.update(Message::FeedbackRefreshTickets);
                    }
                }
            }
            Message::SelectPlaylist(pid) => {
                self.selected_playlist_id = Some(pid);
                self.selected_preset_id = None;
                self.open_track_menu_id = None;
                self.cover_picker_open = false;
                self.hero_cover_hovered = false;
                self.tab = NavTab::Library;
                self.reload_selected_playlist();
                return self.queue_visible_thumbs();
            }
            Message::SelectPreset(preset_id) => {
                self.selected_preset_id = Some(preset_id);
                self.open_track_menu_id = None;
                self.reload_preset_rows();
                return self.queue_visible_thumbs();
            }
            Message::ToggleNewPlaylistBox => {
                self.show_new_playlist_input = !self.show_new_playlist_input;
            }
            Message::NewPlaylistInput(v) => self.new_playlist_title = v,
            Message::CreatePlaylist => {
                let title = self.new_playlist_title.trim().to_string();
                if !title.is_empty() {
                    let now = now_ms();
                    let pid = format!("local_pl_{now}");
                    let order = self.playlists.len() as i32 + 1;
                    let pl = Playlist {
                        playlist_id: pid.clone(),
                        title,
                        source_url: String::new(),
                        last_synced_at: now,
                        sort_order: order,
                        custom_cover_uri: None,
                    };
                    if let Some(db) = &self.db {
                        if let Err(e) = db.upsert_playlist(&pl) {
                            self.status_banner = Some(format!("Failed to create playlist: {e}"));
                        } else {
                            let _ = db.create_preset(&pid, DEFAULT_PRESET_NAME, now);
                            self.new_playlist_title.clear();
                            self.show_new_playlist_input = false;
                            self.selected_playlist_id = Some(pid.clone());
                            self.selected_preset_id = None;
                            self.reload_library();
                            self.extensions
                                .dispatch(&AppEvent::PlaylistUpdated { playlist_id: pid });
                        }
                    } else {
                        self.status_banner = Some("Database unavailable.".into());
                    }
                }
            }
            Message::DeletePlaylist(pid) => {
                if pid != FAVOURITES_PLAYLIST_ID {
                    if let Some(db) = &self.db {
                        let _ = db.delete_playlist(&pid);
                    }
                    self.thumb_cache.remove_playlist_cover(&pid);
                    self.custom_cover_handles.remove(&pid);
                    if self.selected_playlist_id.as_deref() == Some(&pid) {
                        self.selected_playlist_id = None;
                        self.selected_preset_id = None;
                    }
                    self.reload_library();
                    self.extensions.dispatch(&AppEvent::LibraryChanged);
                }
            }
            Message::ToggleNewPresetBox => {
                self.show_new_preset_input = !self.show_new_preset_input;
            }
            Message::NewPresetInput(v) => self.new_preset_name = v,
            Message::CreatePreset => {
                let name = self.new_preset_name.trim().to_string();
                if let (Some(pid), Some(db)) = (self.selected_playlist_id.clone(), &mut self.db) {
                    if !name.is_empty() {
                        if let Ok(new_id) = db.create_preset(&pid, &name, now_ms()) {
                            let entries: Vec<(i64, bool)> =
                                self.rows.iter().map(|r| (r.track.id, r.is_hidden)).collect();
                            let _ = db.set_preset_tracks(new_id, &entries);
                            self.new_preset_name.clear();
                            self.show_new_preset_input = false;
                            self.selected_preset_id = Some(new_id);
                            self.reload_selected_playlist();
                        }
                    }
                }
            }
            Message::DeletePreset(preset_id) => {
                if self.presets.len() > 1 {
                    if let Some(db) = &self.db {
                        let _ = db.delete_preset(preset_id);
                    }
                    self.selected_preset_id = None;
                    self.reload_selected_playlist();
                }
            }
            Message::ToggleShowHidden => {
                self.show_hidden = !self.show_hidden;
            }
            Message::AddLocalFiles => {
                return Task::perform(
                    async move {
                        let Some(handles) = rfd::AsyncFileDialog::new()
                            .add_filter("Audio", plait_sources::AUDIO_EXTENSIONS)
                            .pick_files()
                            .await
                        else {
                            return Ok(None);
                        };
                        let paths: Vec<PathBuf> =
                            handles.into_iter().map(|h| h.path().to_path_buf()).collect();
                        let tracks = tokio::task::spawn_blocking(move || scan_files("", &paths))
                            .await
                            .map_err(|e| format!("Failed to scan audio files: {e}"))?;
                        Ok(Some(tracks))
                    },
                    Message::LocalFilesScanned,
                );
            }
            Message::LocalFilesScanned(res) => match res {
                Ok(Some(mut tracks)) => {
                    let pid = self.ensure_writable_playlist();
                    for t in &mut tracks {
                        t.playlist_id = pid.clone();
                    }
                    let count = self.insert_tracks_into_playlist(&pid, tracks);
                    self.status_banner = Some(format!("Added {count} local track(s)."));
                    self.reload_library();
                }
                Ok(None) => {}
                Err(e) => self.status_banner = Some(e),
            },
            Message::ImportLocalFolder => {
                return Task::perform(
                    async move {
                        let Some(handle) = rfd::AsyncFileDialog::new().pick_folder().await else {
                            return Ok(None);
                        };
                        let folder = handle.path().to_path_buf();
                        let folder_for_scan = folder.clone();
                        let tracks =
                            tokio::task::spawn_blocking(move || scan_folder("", &folder_for_scan))
                                .await
                                .map_err(|e| format!("Failed to scan folder: {e}"))?;
                        Ok(Some((folder, tracks)))
                    },
                    Message::LocalFolderScanned,
                );
            }
            Message::LocalFolderScanned(res) => match res {
                Ok(Some((folder, mut tracks))) => {
                    let folder_name = folder
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or("Local Folder")
                        .to_string();
                    let now = now_ms();
                    let pid = format!("folder_{now}");
                    let pl = Playlist {
                        playlist_id: pid.clone(),
                        title: folder_name,
                        source_url: folder.to_string_lossy().into_owned(),
                        last_synced_at: now,
                        sort_order: self.playlists.len() as i32 + 1,
                        custom_cover_uri: None,
                    };
                    for t in &mut tracks {
                        t.playlist_id = pid.clone();
                    }
                    if let Some(db) = &self.db {
                        let _ = db.upsert_playlist(&pl);
                        let _ = db.create_preset(&pid, DEFAULT_PRESET_NAME, now);
                    }
                    let count = self.insert_tracks_into_playlist(&pid, tracks);
                    self.selected_playlist_id = Some(pid);
                    self.selected_preset_id = None;
                    self.status_banner = Some(format!("Imported {count} track(s) from folder."));
                    self.reload_library();
                }
                Ok(None) => {}
                Err(e) => self.status_banner = Some(e),
            },
            Message::OmniInputChanged(v) => {
                self.omni_query = v;
            }
            Message::SubmitOmniImport => {
                let url = self.omni_query.trim().to_string();
                if looks_like_url(&url) && !self.importing_url {
                    return self.start_url_import(url);
                }
            }
            Message::SyncCurrentPlaylist => {
                if let Some(summary) = self
                    .playlists
                    .iter()
                    .find(|p| Some(&p.playlist.playlist_id) == self.selected_playlist_id.as_ref())
                {
                    let url = summary.playlist.source_url.trim().to_string();
                    if looks_like_url(&url) && !self.importing_url {
                        self.thumb_failed_at.clear();
                        return self.start_url_import(url);
                    }
                }
            }
            Message::UrlImportFinished(res) => {
                self.importing_url = false;
                match res {
                    Ok((pid, count)) => {
                        self.omni_query.clear();
                        let same_playlist =
                            self.selected_playlist_id.as_deref() == Some(pid.as_str());
                        self.selected_playlist_id = Some(pid);
                        if !same_playlist {
                            self.selected_preset_id = None;
                        }
                        self.reload_library();
                        self.status_banner = Some(format!("Synced/imported {count} track(s)."));
                        return self.queue_visible_thumbs();
                    }
                    Err(err) => self.status_banner = Some(err),
                }
            }
            Message::PlayFirstInPlaylist => {
                if let Some(idx) = self.rows.iter().position(|r| !r.is_hidden) {
                    return self.play_row(idx);
                }
            }
            Message::ShufflePlayPlaylist => {
                let next = !self.snap.shuffle;
                self.settings.shuffle = next;
                self.snap.shuffle = next;
                self.audio.send(AudioCommand::SetShuffle(next));
                self.save_settings();

                // Only start a random track if nothing is currently playing;
                // when already playing, keep the current song uninterrupted and shuffle upcoming tracks.
                if next && self.snap.current_track.is_none() && self.resolving_track_id.is_none() {
                    let visible_indices: Vec<usize> = self
                        .rows
                        .iter()
                        .enumerate()
                        .filter(|(_, r)| !r.is_hidden)
                        .map(|(i, _)| i)
                        .collect();
                    if !visible_indices.is_empty() {
                        let pick = (now_ms().unsigned_abs() as usize) % visible_indices.len();
                        return self.play_row(visible_indices[pick]);
                    }
                }
                return self.sync_snapshot();
            }
            Message::PlayTrackAt(row_idx) => {
                return self.play_row(row_idx);
            }
            Message::CloudAudioReady {
                seq,
                track_id,
                resume_in_queue,
                res,
            } => {
                if seq != self.resolve_seq
                    || self.buffering_cancelled
                    || self.resolving_track_id != Some(track_id)
                {
                    return Task::none();
                }
                self.buffering_title = None;
                self.resolving_track_id = None;

                match res {
                    Ok((pid, uri)) => {
                        self.status_banner = None;
                        self.snap.needs_resolve = None;
                        self.handed_off_resolve = Some((track_id, Instant::now()));
                        let is_remote_stream =
                            uri.starts_with("http://") || uri.starts_with("https://");
                        if !is_remote_stream && pid != "search_preview" {
                            if let Some(db) = &self.db {
                                if let Ok(tracks) = db.get_tracks(&pid) {
                                    if let Some(mut t) = tracks.into_iter().find(|x| x.id == track_id)
                                    {
                                        t.local_uri = Some(uri.clone());
                                        let _ = db.upsert_track(&t);
                                    }
                                }
                            }
                            self.reload_library();
                        }
                        if resume_in_queue {
                            self.audio.send(AudioCommand::TrackResolved {
                                track_id,
                                local_uri: uri,
                            });
                            return self.sync_snapshot();
                        } else if let Some(idx) =
                            self.rows.iter().position(|r| r.track.id == track_id)
                        {
                            return self.play_row(idx);
                        }
                    }
                    Err(err) => {
                        self.buffering_cancelled = true;
                        self.audio.send(AudioCommand::ResolveFailed {
                            track_id,
                            error: err.clone(),
                        });
                        self.status_banner = Some(err);
                        return self.sync_snapshot();
                    }
                }
            }
            Message::ThumbReady(key, path) => {
                self.thumb_inflight.remove(&key);
                self.thumb_failed_at.remove(&key);
                self.thumb_paths.insert(key, path);
            }
            Message::ThumbFailed(key) => {
                self.thumb_inflight.remove(&key);
                self.thumb_failed_at.insert(key, Instant::now());
            }
            Message::HeroCoverHovered(hovered) => {
                self.hero_cover_hovered = hovered;
            }
            Message::ToggleCoverPicker => {
                self.cover_picker_open = !self.cover_picker_open;
            }
            Message::UploadPlaylistCover => {
                let Some(pid) = self.selected_playlist_id.clone() else {
                    return Task::none();
                };
                return Task::perform(
                    async move {
                        let picked = rfd::AsyncFileDialog::new()
                            .set_title("Select Playlist Cover")
                            .add_filter(
                                "Images",
                                &["png", "jpg", "jpeg", "webp", "bmp", "gif"],
                            )
                            .add_filter("All Files", &["*"])
                            .pick_file()
                            .await
                            .map(|h| h.path().to_path_buf());
                        (pid, picked)
                    },
                    |(pid, path)| Message::PlaylistCoverPicked(pid, path),
                );
            }
            Message::PlaylistCoverPicked(pid, Some(src)) => {
                if let Some(dest) = prepare_custom_playlist_cover(&self.thumb_cache, &src, &pid) {
                    if let Ok(bytes) = std::fs::read(&dest) {
                        self.custom_cover_handles
                            .insert(pid.clone(), img_widget::Handle::from_bytes(bytes));
                    }
                    if let (Some(summary), Some(db)) = (
                        self.playlists
                            .iter()
                            .find(|p| p.playlist.playlist_id == pid),
                        &self.db,
                    ) {
                        let title = summary.playlist.title.clone();
                        let _ = db.update_playlist_meta(
                            &pid,
                            &title,
                            Some(&dest.to_string_lossy()),
                        );
                    }
                    self.cover_picker_open = false;
                    self.reload_library();
                } else {
                    self.status_banner = Some("Could not load selected image file.".into());
                }
            }
            Message::PlaylistCoverPicked(_, None) => {}
            Message::SetPlaylistCoverFromTrack(video_id) => {
                let Some(pid) = self.selected_playlist_id.clone() else {
                    return Task::none();
                };
                self.thumb_cache.remove_playlist_cover(&pid);
                self.custom_cover_handles.remove(&pid);
                if let (Some(summary), Some(db)) = (
                    self.playlists
                        .iter()
                        .find(|p| p.playlist.playlist_id == pid),
                    &self.db,
                ) {
                    let title = summary.playlist.title.clone();
                    let cover_ref = format!("track:{video_id}");
                    let _ = db.update_playlist_meta(&pid, &title, Some(&cover_ref));
                }
                self.cover_picker_open = false;
                self.reload_library();
                return self.queue_visible_thumbs();
            }
            Message::ResetPlaylistCover => {
                let Some(pid) = self.selected_playlist_id.clone() else {
                    return Task::none();
                };
                self.thumb_cache.remove_playlist_cover(&pid);
                self.custom_cover_handles.remove(&pid);
                if let (Some(summary), Some(db)) = (
                    self.playlists
                        .iter()
                        .find(|p| p.playlist.playlist_id == pid),
                    &self.db,
                ) {
                    let title = summary.playlist.title.clone();
                    let _ = db.update_playlist_meta(&pid, &title, None);
                }
                self.cover_picker_open = false;
                self.reload_library();
                return self.queue_visible_thumbs();
            }
            Message::TogglePlayPause => {
                if self.resolving_track_id.is_some() {
                    self.resolve_seq = self.resolve_seq.wrapping_add(1);
                    self.resolving_track_id = None;
                    self.buffering_title = None;
                    self.buffering_cancelled = true;
                    self.audio.send(AudioCommand::ClearNeedsResolve);
                    self.audio.send(AudioCommand::Pause);
                    return self.sync_snapshot();
                }
                if is_nav_guard_active(self.pending_nav_guard, Instant::now()) {
                    self.audio.send(AudioCommand::TogglePlayPause);
                    return Task::none();
                }
                if let Some(track) = self.snap.current_track.clone() {
                    let is_ready = self.snap.is_playing
                        || track
                            .local_uri
                            .as_deref()
                            .map(|p| {
                                p.starts_with("http://")
                                    || p.starts_with("https://")
                                    || Path::new(p).is_file()
                            })
                            .unwrap_or(false);
                    if !is_ready {
                        self.buffering_cancelled = false;
                        return self.resolve_cloud_track(track, true);
                    }
                    self.audio.send(AudioCommand::TogglePlayPause);
                    self.snap.is_playing = !self.snap.is_playing;
                    return self.sync_snapshot();
                } else if let Some(idx) = self.rows.iter().position(|r| !r.is_hidden) {
                    return self.play_row(idx);
                }
            }
            Message::NextTrack => {
                self.navigate_queue(AudioCommand::Next);
            }
            Message::PrevTrack => {
                self.navigate_queue(AudioCommand::Previous);
            }
            Message::SeekPreview(ms) => {
                if self.snap.duration_ms == 0 {
                    return Task::none();
                }
                let target_ms = (ms.max(0.0) as u64).min(self.snap.duration_ms);
                self.seek_preview_ms = Some(target_ms);
                self.snap.position_ms = target_ms;
            }
            Message::SeekCommit(ms) => {
                if self.snap.duration_ms == 0 {
                    self.seek_preview_ms = None;
                    return Task::none();
                }
                let target_ms = (ms.max(0.0) as u64).min(self.snap.duration_ms);
                self.seek_preview_ms = None;
                self.snap.position_ms = target_ms;
                self.snap.is_seeking = true;
                self.seek_target_ms = Some(target_ms);
                self.seek_snap_hold_until =
                    Some(Instant::now() + Duration::from_millis(SEEK_COMMIT_HOLD_MS));
                self.audio.send(AudioCommand::SeekMs(target_ms));
            }
            Message::SeekRelative(delta) => {
                self.seek_preview_ms = None;
                self.seek_target_ms = None;
                self.seek_snap_hold_until = None;
                self.audio.send(AudioCommand::SeekRelativeMs(delta));
                return self.sync_snapshot();
            }
            Message::CycleSpeed => {
                let cur = self.snap.speed;
                let idx = SPEEDS
                    .iter()
                    .position(|s| (*s - cur).abs() < 0.03)
                    .unwrap_or(2);
                let next = SPEEDS[(idx + 1) % SPEEDS.len()];
                self.settings.playback_speed = next;
                self.audio.send(AudioCommand::SetSpeed(next));
                self.save_settings();
                return self.sync_snapshot();
            }
            Message::ToggleShuffle => {
                let next = !self.snap.shuffle;
                self.settings.shuffle = next;
                self.audio.send(AudioCommand::SetShuffle(next));
                self.save_settings();
                return self.sync_snapshot();
            }
            Message::CycleRepeat => {
                let next = match self.snap.repeat_mode {
                    RepeatMode::Off => RepeatMode::All,
                    RepeatMode::All => RepeatMode::One,
                    RepeatMode::One => RepeatMode::Off,
                };
                self.settings.repeat_mode = next;
                self.audio.send(AudioCommand::SetRepeat(next));
                self.save_settings();
                return self.sync_snapshot();
            }
            Message::SetVolume(v) => {
                let clamped = v.clamp(0.0, 1.0);
                self.settings.volume = clamped;
                self.snap.volume = clamped;
                self.audio.send(AudioCommand::SetVolume(clamped));
                self.volume_save_due =
                    Some(Instant::now() + Duration::from_millis(DEBOUNCE_VOLUME_MS));
            }
            Message::ToggleFullPlayer(open) => {
                self.full_player_open = open;
                if open {
                    self.load_keyframe_draft_for_current();
                }
            }
            Message::ToggleTrackMenu(track_id) => {
                self.open_track_menu_id = if self.open_track_menu_id == Some(track_id) {
                    None
                } else {
                    Some(track_id)
                };
            }
            Message::ToggleTrackFavourite(track) => {
                self.ensure_favourites_playlist();
                if self.favourites_ids.contains(&track.video_id) {
                    if let Some(db) = &self.db {
                        let _ = db.delete_track_from_playlist(FAVOURITES_PLAYLIST_ID, &track.video_id);
                    }
                } else {
                    let mut fav = track.clone();
                    fav.id = 0;
                    fav.playlist_id = FAVOURITES_PLAYLIST_ID.to_string();
                    let _ = self.insert_tracks_into_playlist(FAVOURITES_PLAYLIST_ID, vec![fav]);
                }
                self.reload_library();
            }
            Message::ToggleTrackHidden(track_id, hidden) => {
                self.open_track_menu_id = None;
                if let (Some(preset_id), Some(db)) = (self.selected_preset_id, &mut self.db) {
                    let entries: Vec<(i64, bool)> = self
                        .rows
                        .iter()
                        .map(|r| {
                            if r.track.id == track_id {
                                (r.track.id, hidden)
                            } else {
                                (r.track.id, r.is_hidden)
                            }
                        })
                        .collect();
                    let _ = db.set_preset_tracks(preset_id, &entries);
                    self.reload_preset_rows();
                }
            }
            Message::MoveTrackInPreset(idx, delta) => {
                if let Some(target_idx) = compute_preset_move_target(
                    &self.rows,
                    idx,
                    delta,
                    self.show_hidden,
                    &self.omni_query,
                ) {
                    if let (Some(preset_id), Some(db)) = (self.selected_preset_id, &mut self.db) {
                        let mut entries: Vec<(i64, bool)> =
                            self.rows.iter().map(|r| (r.track.id, r.is_hidden)).collect();
                        entries.swap(idx, target_idx);
                        let _ = db.set_preset_tracks(preset_id, &entries);
                        self.reload_preset_rows();
                    }
                }
            }
            Message::ToggleTrackBlur(video_id, blur) => {
                self.open_track_menu_id = None;
                if blur {
                    self.blurred_video_ids.insert(video_id.clone());
                } else {
                    self.blurred_video_ids.remove(&video_id);
                }
                for r in &mut self.rows {
                    if r.track.video_id == video_id {
                        r.track.blur_thumb = blur;
                    }
                }
                if let Some(cur) = &mut self.snap.current_track {
                    if cur.video_id == video_id {
                        cur.blur_thumb = blur;
                    }
                }
                self.pending_blur_writes.insert(
                    video_id,
                    (blur, Instant::now() + Duration::from_millis(DEBOUNCE_BLUR_TOGGLE_MS)),
                );
                return self.queue_visible_thumbs();
            }
            Message::DownloadTrackOffline(track) => {
                self.open_track_menu_id = None;
                if let Some(url) = webpage_url_for_track(&track.video_id, "") {
                    if !self.downloading_ids.contains(&track.video_id) {
                        let vid = track.video_id.clone();
                        self.downloading_ids.insert(vid.clone());
                        self.status_banner = Some(format!("Downloading \"{}\"...", track.title));
                        let ytdlp = YtDlpSource {
                            custom_binary: self.settings.yt_dlp_path.clone(),
                        };
                        let out_dir = self
                            .settings
                            .download_dir
                            .clone()
                            .unwrap_or_else(|| self.downloads_dir.clone());
                        let db_path = self.db_path_for_async();
                        return Task::perform(
                            async move {
                                let res = async {
                                    let file_path = ytdlp
                                        .download_audio(&url, &out_dir, &track.video_id)
                                        .await
                                        .map_err(|e| e.to_string())?;
                                    let size_bytes = std::fs::metadata(&file_path)
                                        .map(|m| m.len() as i64)
                                        .unwrap_or(0);
                                    let local_str = file_path.to_string_lossy().into_owned();
                                    let db = Database::open(&db_path).map_err(|e| e.to_string())?;
                                    let _ = db.set_local_uri_by_video_id(
                                        &track.video_id,
                                        Some(&local_str),
                                        size_bytes,
                                    );
                                    Ok(format!("Saved \"{}\" for offline playback", track.title))
                                }
                                .await;
                                (vid, res)
                            },
                            |(vid, res)| Message::RemoteDownloadFinished(vid, res),
                        );
                    }
                }
            }
            Message::RemoveTrackFromPlaylist(video_id) => {
                self.open_track_menu_id = None;
                if let (Some(pid), Some(db)) = (&self.selected_playlist_id, &self.db) {
                    let _ = db.delete_track_from_playlist(pid, &video_id);
                    self.reload_library();
                }
            }
            Message::RemoteSearchInput(q) => self.remote_query = q,
            Message::ToggleSearchFilter(f) => {
                self.search_filters.toggle(f);
                self.clear_active_channel();
                let has_results =
                    !self.remote_results.is_empty() || !self.remote_channels.is_empty();
                if should_requery_on_filter_change(
                    &self.last_searched_query,
                    &self.remote_query,
                    self.last_searched_filters,
                    self.search_filters,
                    has_results,
                ) {
                    self.thumb_failed_at.clear();
                    return self.trigger_remote_search();
                }
                return self.queue_visible_thumbs();
            }
            Message::RunRemoteSearch => {
                self.thumb_failed_at.clear();
                return self.trigger_remote_search();
            }
            Message::RemoteSearchFinished(seq, res) => {
                if seq != self.search_seq {
                    return Task::none();
                }
                self.searching = false;
                match res {
                    Ok(resp) => {
                        self.remote_channels = resp.channels;
                        self.remote_results = resp.tracks;
                        self.clear_active_channel();
                        return self.queue_visible_thumbs();
                    }
                    Err(e) => self.status_banner = Some(e),
                }
            }
            Message::PlayRemoteTrack(item) => {
                self.buffering_cancelled = false;
                let prev_track_id = self
                    .snap
                    .needs_resolve
                    .as_ref()
                    .map(|t| t.id)
                    .or(self.resolving_track_id)
                    .or_else(|| self.snap.current_track.as_ref().map(|t| t.id));
                self.pending_nav_guard = prev_track_id.map(|id| (id, Instant::now()));
                self.handed_off_resolve = None;
                self.seek_preview_ms = None;
                self.seek_target_ms = None;
                self.seek_snap_hold_until = None;
                self.status_banner = None;
                self.resolve_seq = self.resolve_seq.wrapping_add(1);
                self.resolving_track_id = None;
                self.buffering_title = None;
                self.snap.needs_resolve = None;

                let preview_id = -((now_ms().abs() % 1_000_000_000) + 1);
                let blur_thumb = self.blurred_video_ids.contains(&item.video_id);
                let track = Track {
                    id: preview_id,
                    playlist_id: "search_preview".to_string(),
                    video_id: item.video_id.clone(),
                    title: item.title.clone(),
                    channel: item.channel.clone(),
                    duration_seconds: item.duration_seconds,
                    thumbnail_url: item.thumbnail_url.clone(),
                    blur_thumb,
                    local_uri: find_cached_audio(&self.audio_cache_dir, &item.video_id)
                        .map(|p| p.to_string_lossy().into_owned()),
                    size_bytes: 0,
                };
                let is_local = track.local_uri.is_some();
                self.audio.send(AudioCommand::PlayQueue {
                    tracks: vec![track.clone()],
                    start_index: 0,
                    keyframes: HashMap::new(),
                });
                if !is_local {
                    return self.resolve_cloud_track(track, true);
                }
                return self.sync_snapshot();
            }
            Message::AddRemoteTrackToPlaylist(item) => {
                let pid = self.ensure_writable_playlist();
                let track = Track {
                    id: 0,
                    playlist_id: pid.clone(),
                    video_id: item.video_id.clone(),
                    title: item.title.clone(),
                    channel: item.channel.clone(),
                    duration_seconds: item.duration_seconds,
                    thumbnail_url: item.thumbnail_url.clone(),
                    blur_thumb: self.blurred_video_ids.contains(&item.video_id),
                    local_uri: find_cached_audio(&self.audio_cache_dir, &item.video_id)
                        .map(|p| p.to_string_lossy().into_owned()),
                    size_bytes: 0,
                };
                self.insert_tracks_into_playlist(&pid, vec![track]);
                self.status_banner = Some(format!("Added \"{}\" to playlist.", item.title));
                self.reload_library();
                return self.queue_visible_thumbs();
            }
            Message::DownloadRemoteTrack(item) => {
                if !self.downloading_ids.contains(&item.video_id) {
                    let vid = item.video_id.clone();
                    self.downloading_ids.insert(vid.clone());
                    self.status_banner = Some(format!("Downloading \"{}\"...", item.title));
                    let ytdlp = YtDlpSource {
                        custom_binary: self.settings.yt_dlp_path.clone(),
                    };
                    let out_dir = self
                        .settings
                        .download_dir
                        .clone()
                        .unwrap_or_else(|| self.downloads_dir.clone());
                    let db_path = self.db_path_for_async();
                    let target_pid = self
                        .selected_playlist_id
                        .clone()
                        .unwrap_or_else(|| FAVOURITES_PLAYLIST_ID.to_string());
                    let blur_thumb = self.blurred_video_ids.contains(&item.video_id);
                    return Task::perform(
                        async move {
                            let res = async {
                                let file_path = ytdlp
                                    .download_audio(&item.webpage_url, &out_dir, &item.video_id)
                                    .await
                                    .map_err(|e| e.to_string())?;
                                let size_bytes = std::fs::metadata(&file_path)
                                    .map(|m| m.len() as i64)
                                    .unwrap_or(0);
                                let local_str = file_path.to_string_lossy().into_owned();
                                let mut db = Database::open(&db_path).map_err(|e| e.to_string())?;
                                let tid = db
                                    .upsert_track(&Track {
                                        id: 0,
                                        playlist_id: target_pid.clone(),
                                        video_id: item.video_id.clone(),
                                        title: item.title.clone(),
                                        channel: item.channel,
                                        duration_seconds: item.duration_seconds,
                                        thumbnail_url: item.thumbnail_url,
                                        blur_thumb,
                                        local_uri: Some(local_str.clone()),
                                        size_bytes,
                                    })
                                    .map_err(|e| e.to_string())?;
                                let _ = db.set_local_uri_by_video_id(
                                    &item.video_id,
                                    Some(&local_str),
                                    size_bytes,
                                );
                                let presets =
                                    db.list_presets(&target_pid).map_err(|e| e.to_string())?;
                                if let Some(first) = presets.first() {
                                    let mut entries: Vec<(i64, bool)> = db
                                        .get_preset_rows(first.preset_id)
                                        .map_err(|e| e.to_string())?
                                        .into_iter()
                                        .map(|r| (r.track.id, r.is_hidden))
                                        .collect();
                                    if !entries.iter().any(|(id, _)| *id == tid) {
                                        entries.push((tid, false));
                                        db.set_preset_tracks(first.preset_id, &entries)
                                            .map_err(|e| e.to_string())?;
                                    }
                                }
                                Ok(format!("Downloaded \"{}\"", item.title))
                            }
                            .await;
                            (vid, res)
                        },
                        |(vid, res)| Message::RemoteDownloadFinished(vid, res),
                    );
                }
            }
            Message::RemoteDownloadFinished(vid, res) => {
                self.downloading_ids.remove(&vid);
                match res {
                    Ok(msg) => {
                        self.status_banner = Some(msg);
                        self.reload_library();
                        return self.queue_visible_thumbs();
                    }
                    Err(e) => self.status_banner = Some(e),
                }
            }
            Message::ToggleFollowChannel(ch) => {
                let clean_name = ch.name.trim().to_string();
                if !clean_name.is_empty() {
                    let existing_id = self
                        .followed
                        .iter()
                        .find(|f| followed_matches_channel(f, &ch))
                        .map(|f| f.id.clone());
                    if let Some(id) = existing_id {
                        if let Some(db) = &self.db {
                            let _ = db.unfollow_creator(&id);
                        }
                    } else {
                        let id = if !ch.channel_id.is_empty() && !ch.channel_id.starts_with("sc_") {
                            format!("{}_{}", ch.source.as_str(), ch.channel_id)
                        } else if let Some(h) = ch
                            .handle
                            .as_deref()
                            .map(str::trim)
                            .filter(|h| !h.is_empty())
                        {
                            format!("{}_{}", ch.source.as_str(), h.to_lowercase())
                        } else {
                            format!("{}_{}", ch.source.as_str(), clean_name.to_lowercase())
                        };
                        let stored_url = if let Some(h) = ch
                            .handle
                            .as_deref()
                            .map(str::trim)
                            .filter(|h| h.starts_with('@'))
                        {
                            if ch.channel_url.contains('@') {
                                ch.channel_url.clone()
                            } else {
                                format!("https://www.youtube.com/{h}")
                            }
                        } else {
                            ch.channel_url.clone()
                        };
                        let creator = FollowedCreator {
                            id,
                            name: clean_name,
                            channel_url: stored_url,
                            avatar_url: ch.avatar_url.unwrap_or_default(),
                            source: ch.source,
                        };
                        if let Some(db) = &self.db {
                            let _ = db.upsert_followed_creator(&creator);
                        }
                    }
                    self.reload_following();
                    return self.queue_visible_thumbs();
                }
            }
            Message::OpenChannelPage(ch) => {
                let target = if !ch.channel_id.is_empty() && ch.source == SourceKind::YouTube {
                    ch.channel_id.clone()
                } else {
                    ch.channel_url.trim().to_string()
                };
                if target.is_empty() {
                    self.remote_query = ch.name;
                    return self.trigger_remote_search();
                }
                self.thumb_failed_at.clear();
                self.channel_seq = self.channel_seq.wrapping_add(1);
                let seq = self.channel_seq;
                self.active_channel = Some(ch.clone());
                self.channel_videos.clear();
                self.channel_continuation = None;
                self.channel_loading = true;
                let ytdlp = YtDlpSource {
                    custom_binary: self.settings.yt_dlp_path.clone(),
                };
                return Task::perform(
                    async move {
                        let res = if ch.source == SourceKind::YouTube {
                            match innertube::fetch_youtube_channel_videos(&target, None, 30).await {
                                Ok(page) => Ok(page),
                                Err(_) => ytdlp
                                    .fetch_channel_videos(&ch.channel_url, 30)
                                    .await
                                    .map(|videos| ChannelPageResponse {
                                        channel: None,
                                        videos,
                                        continuation: None,
                                    }),
                            }
                        } else {
                            ytdlp
                                .fetch_channel_videos(&target, 30)
                                .await
                                .map(|videos| ChannelPageResponse {
                                    channel: None,
                                    videos,
                                    continuation: None,
                                })
                        };
                        (seq, res.map_err(|e| e.to_string()))
                    },
                    |(seq, res)| Message::ChannelPageLoaded {
                        seq,
                        append: false,
                        res,
                    },
                );
            }
            Message::LoadMoreChannelVideos => {
                let Some(token) = self.channel_continuation.clone() else {
                    return Task::none();
                };
                let target = self
                    .active_channel
                    .as_ref()
                    .map(|c| c.channel_id.clone())
                    .unwrap_or_default();
                if self.channel_loading {
                    return Task::none();
                }
                let seq = self.channel_seq;
                self.channel_loading = true;
                return Task::perform(
                    async move {
                        let res =
                            innertube::fetch_youtube_channel_videos(&target, Some(&token), 30)
                                .await
                                .map_err(|e| e.to_string());
                        (seq, res)
                    },
                    |(seq, res)| Message::ChannelPageLoaded {
                        seq,
                        append: true,
                        res,
                    },
                );
            }
            Message::ChannelPageLoaded { seq, append, res } => {
                if seq != self.channel_seq {
                    return Task::none();
                }
                self.channel_loading = false;
                match res {
                    Ok(page) => {
                        if !append {
                            if let Some(meta) = page.channel {
                                if let Some(cur) = &mut self.active_channel {
                                    if cur.avatar_url.is_none() {
                                        cur.avatar_url = meta.avatar_url;
                                    }
                                    if cur.handle.is_none() {
                                        cur.handle = meta.handle;
                                    }
                                    if cur.subscriber_text.is_none() {
                                        cur.subscriber_text = meta.subscriber_text;
                                    }
                                    if meta.video_count_text.is_some() {
                                        cur.video_count_text = meta.video_count_text;
                                    }
                                    if cur.description.is_none() {
                                        cur.description = meta.description;
                                    }
                                    if cur.channel_id.is_empty() {
                                        cur.channel_id = meta.channel_id;
                                    }
                                }
                            }
                            self.channel_videos = page.videos;
                        } else {
                            let existing: HashSet<String> = self
                                .channel_videos
                                .iter()
                                .map(|v| v.video_id.clone())
                                .collect();
                            for v in page.videos {
                                if !existing.contains(&v.video_id) {
                                    self.channel_videos.push(v);
                                }
                            }
                        }
                        self.channel_continuation = page.continuation;
                        return self.queue_visible_thumbs();
                    }
                    Err(e) => self.status_banner = Some(e),
                }
            }
            Message::ClearActiveChannel => {
                self.clear_active_channel();
            }
            Message::UnfollowCreator(id) => {
                if let Some(db) = &self.db {
                    let _ = db.unfollow_creator(&id);
                }
                self.reload_following();
            }
            Message::KfSetStartToCurrent => {
                self.kf_draft.start_ms = Some(self.snap.position_ms as i64);
            }
            Message::KfClearStart => self.kf_draft.start_ms = None,
            Message::KfToggleStartFade(v) => self.kf_draft.start_fade_enabled = v,
            Message::KfSetStopToCurrent => {
                self.kf_draft.stop_ms = Some(self.snap.position_ms as i64);
            }
            Message::KfClearStop => self.kf_draft.stop_ms = None,
            Message::KfToggleStopFade(v) => self.kf_draft.stop_fade_enabled = v,
            Message::KfSave => {
                if let Some(track) = &self.snap.current_track {
                    if self.kf_draft.start_ms.is_none() && self.kf_draft.stop_ms.is_none() {
                        if track.id > 0 {
                            if let Some(db) = &self.db {
                                let _ = db.delete_keyframe(track.id);
                            }
                        }
                        self.audio.send(AudioCommand::SetKeyframe(track.id, None));
                    } else {
                        let mut kf = self.kf_draft.clone();
                        kf.track_id = track.id;
                        if track.id > 0 {
                            if let Some(db) = &self.db {
                                let _ = db.upsert_keyframe(&kf);
                            }
                        }
                        self.audio
                            .send(AudioCommand::SetKeyframe(track.id, Some(kf)));
                    }
                    self.status_banner = Some("Keyframes saved for current track.".into());
                }
            }
            Message::KfClearAll => {
                if let Some(track) = &self.snap.current_track {
                    self.kf_draft = TrackKeyframe {
                        track_id: track.id,
                        ..TrackKeyframe::default()
                    };
                    if track.id > 0 {
                        if let Some(db) = &self.db {
                            let _ = db.delete_keyframe(track.id);
                        }
                    }
                    self.audio.send(AudioCommand::SetKeyframe(track.id, None));
                }
            }
            Message::SetTheme(mode) => {
                self.settings.theme = mode;
                self.save_settings();
            }
            Message::ToggleThemeQuick => {
                self.settings.theme = match self.settings.theme {
                    ThemeMode::Light => ThemeMode::Dark,
                    ThemeMode::Dark | ThemeMode::System => ThemeMode::Light,
                };
                self.save_settings();
            }
            Message::SetLanguage(lang) => {
                self.settings.language = lang;
                self.save_settings();
            }
            Message::SetBlurPercent(v) => {
                self.settings.blur_percent = v.round().clamp(0.0, 100.0) as u8;
                self.blur_commit_due =
                    Some(Instant::now() + Duration::from_millis(DEBOUNCE_BLUR_SLIDER_MS));
            }
            Message::ToggleAmbientMode(v) => {
                self.settings.ambient_mode = v;
                self.save_settings();
            }
            Message::BrowseYtDlp => {
                return Task::perform(
                    async move {
                        rfd::AsyncFileDialog::new()
                            .add_filter("Executable", &["exe", "bin", ""])
                            .pick_file()
                            .await
                            .map(|h| h.path().to_path_buf())
                    },
                    Message::YtDlpPicked,
                );
            }
            Message::YtDlpPicked(Some(path)) => {
                self.settings.yt_dlp_path = Some(path);
                self.refresh_ytdlp_available();
                self.save_settings();
            }
            Message::YtDlpPicked(None) => {}
            Message::ToggleBackupField(field, val) => match field {
                "playlists" => self.backup_sel.playlists = val,
                "presets" => self.backup_sel.presets = val,
                "favourites" => self.backup_sel.favourites = val,
                "following" => self.backup_sel.following = val,
                "keyframes" => self.backup_sel.keyframes_and_blurs = val,
                _ => {}
            },
            Message::ExportBackup => {
                if !self.backup_sel.any_selected() {
                    self.status_banner = Some("Select at least one category to export.".into());
                } else {
                    return Task::perform(
                        async move {
                            rfd::AsyncFileDialog::new()
                                .set_file_name("plait_backup.json")
                                .add_filter("PlaiT Backup", &["json"])
                                .save_file()
                                .await
                                .map(|h| h.path().to_path_buf())
                        },
                        Message::BackupExportPathPicked,
                    );
                }
            }
            Message::BackupExportPathPicked(Some(path)) => {
                self.flush_all_pending_blur_writes();
                if let Some(db) = &self.db {
                    match db.export_backup(&self.backup_sel, now_ms()) {
                        Ok(json) => match std::fs::write(&path, json) {
                            Ok(()) => {
                                self.status_banner =
                                    Some(format!("Exported backup to {}", path.display()))
                            }
                            Err(e) => self.status_banner = Some(format!("Write failed: {e}")),
                        },
                        Err(e) => self.status_banner = Some(format!("Export failed: {e}")),
                    }
                } else {
                    self.status_banner = Some("Database unavailable.".into());
                }
            }
            Message::BackupExportPathPicked(None) => {}
            Message::ImportBackup => {
                if !self.backup_sel.any_selected() {
                    self.status_banner = Some("Select at least one category to import.".into());
                } else {
                    return Task::perform(
                        async move {
                            let Some(handle) = rfd::AsyncFileDialog::new()
                                .add_filter("PlaiT Backup", &["json"])
                                .pick_file()
                                .await
                            else {
                                return Ok(None);
                            };
                            let path = handle.path().to_path_buf();
                            let raw = tokio::task::spawn_blocking(move || {
                                std::fs::read_to_string(&path).map_err(|e| e.to_string())
                            })
                            .await
                            .map_err(|e| format!("Backup read task failed: {e}"))??;
                            Ok(Some(raw))
                        },
                        Message::BackupImportFileRead,
                    );
                }
            }
            Message::BackupImportFileRead(res) => match res {
                Ok(Some(raw)) => {
                    if let Some(db) = &mut self.db {
                        match parse_backup(&raw)
                            .map_err(|e| e.to_string())
                            .and_then(|parsed| {
                                db.import_backup(&parsed, &self.backup_sel, now_ms())
                                    .map_err(|e| e.to_string())
                            }) {
                            Ok(summary) => {
                                let msg = summary.format_summary();
                                self.extensions
                                    .dispatch(&AppEvent::BackupImported { summary: msg.clone() });
                                self.status_banner = Some(msg);
                                self.reload_library();
                                self.reload_following();
                                return self.queue_visible_thumbs();
                            }
                            Err(e) => self.status_banner = Some(format!("Import failed: {e}")),
                        }
                    } else {
                        self.status_banner = Some("Database unavailable.".into());
                    }
                }
                Ok(None) => {}
                Err(e) => self.status_banner = Some(format!("Import failed: {e}")),
            },
            Message::DismissBanner => {
                self.status_banner = None;
                self.startup_error = None;
                self.snap.last_error = None;
                if self.resolving_track_id.is_some()
                    || self.buffering_title.is_some()
                    || self.snap.needs_resolve.is_some()
                {
                    self.resolve_seq = self.resolve_seq.wrapping_add(1);
                    self.resolving_track_id = None;
                    self.buffering_title = None;
                    self.buffering_cancelled = true;
                    self.snap.needs_resolve = None;
                    self.handed_off_resolve = None;
                    self.audio.send(AudioCommand::ClearNeedsResolve);
                }
                self.audio.send(AudioCommand::ClearError);
            }
            Message::FeedbackSelectCategory(cat) => {
                self.feedback_category = cat;
            }
            Message::FeedbackSubjectChanged(s) => {
                self.feedback_subject = s;
            }
            Message::FeedbackBodyChanged(s) => {
                self.feedback_body = s;
            }
            Message::FeedbackRatingChanged(r) => {
                self.feedback_rating = ((r * 2.0).round() / 2.0).clamp(0.5, 5.0);
            }
            Message::FeedbackSubmit => {
                if self.feedback_sending {
                    return Task::none();
                }
                if self.feedback_body.trim().is_empty() {
                    self.status_banner =
                        Some("Please enter a message before sending feedback.".into());
                    return Task::none();
                }
                self.feedback_sending = true;
                let cache_path = self.feedback_cache_path.clone();
                let category = self.feedback_category;
                let subject = self.feedback_subject.clone();
                let body = self.feedback_body.clone();
                let rating = if category == TicketCategory::Review {
                    Some(self.feedback_rating)
                } else {
                    None
                };
                return Task::perform(
                    create_ticket(cache_path, category, subject, body, rating),
                    Message::FeedbackSubmitted,
                );
            }
            Message::FeedbackSubmitted(res) => {
                self.feedback_sending = false;
                match res {
                    Ok((cache, ticket)) => {
                        self.feedback_selected_ticket_id = Some(ticket.id.clone());
                        self.feedback_cache = cache;
                        self.feedback_subject.clear();
                        self.feedback_body.clear();
                        self.status_banner =
                            Some("Feedback sent! Thank you for helping improve PlaiT.".into());
                    }
                    Err(err) => {
                        self.status_banner = Some(err);
                    }
                }
            }
            Message::FeedbackRefreshTickets => {
                if self.feedback_busy {
                    return Task::none();
                }
                self.feedback_busy = true;
                let cache_path = self.feedback_cache_path.clone();
                return Task::perform(refresh_tickets(cache_path), Message::FeedbackTicketsRefreshed);
            }
            Message::FeedbackTicketsRefreshed(res) => {
                self.feedback_busy = false;
                match res {
                    Ok(cache) => {
                        let first_id = cache.tickets.first().map(|t| t.id.clone());
                        self.feedback_cache = cache;
                        if let Some(sel) = self.feedback_selected_ticket_id.clone() {
                            if self.feedback_cache.tickets.iter().any(|t| t.id == sel) {
                                return self.update(Message::FeedbackOpenTicket(sel));
                            }
                        }
                        self.feedback_selected_ticket_id = first_id.clone();
                        if let Some(id) = first_id {
                            return self.update(Message::FeedbackOpenTicket(id));
                        }
                    }
                    Err(err) => {
                        self.status_banner = Some(err);
                    }
                }
            }
            Message::FeedbackOpenTicket(ticket_id) => {
                self.feedback_selected_ticket_id = Some(ticket_id.clone());
                self.feedback_busy = true;
                let cache_path = self.feedback_cache_path.clone();
                return Task::perform(
                    async move {
                        let res = fetch_messages(cache_path, ticket_id.clone()).await;
                        (ticket_id, res)
                    },
                    |(id, res)| Message::FeedbackMessagesLoaded(id, res),
                );
            }
            Message::FeedbackMessagesLoaded(_ticket_id, res) => {
                self.feedback_busy = false;
                match res {
                    Ok((cache, _msgs)) => {
                        self.feedback_cache = cache;
                    }
                    Err(err) => {
                        self.status_banner = Some(err);
                    }
                }
            }
            Message::FeedbackReplyChanged(s) => {
                self.feedback_reply_input = s;
            }
            Message::FeedbackSendReply => {
                if self.feedback_sending {
                    return Task::none();
                }
                let Some(ticket_id) = self.feedback_selected_ticket_id.clone() else {
                    return Task::none();
                };
                if self.feedback_reply_input.trim().is_empty() {
                    return Task::none();
                }
                self.feedback_sending = true;
                let cache_path = self.feedback_cache_path.clone();
                let body = self.feedback_reply_input.clone();
                return Task::perform(
                    async move {
                        let res = send_reply(cache_path, ticket_id.clone(), body).await;
                        (ticket_id, res)
                    },
                    |(id, res)| Message::FeedbackReplySent(id, res),
                );
            }
            Message::FeedbackReplySent(ticket_id, res) => {
                self.feedback_sending = false;
                match res {
                    Ok((cache, _msgs)) => {
                        self.feedback_cache = cache;
                        self.feedback_reply_input.clear();
                        if self.feedback_selected_ticket_id.is_none() {
                            self.feedback_selected_ticket_id = Some(ticket_id);
                        }
                    }
                    Err(err) => {
                        self.status_banner = Some(err);
                    }
                }
            }
        }
        Task::none()
    }

    fn start_url_import(&mut self, url: String) -> Task<Message> {
        self.importing_url = true;
        self.status_banner = Some("Importing link with yt-dlp...".into());
        let ytdlp = YtDlpSource {
            custom_binary: self.settings.yt_dlp_path.clone(),
        };
        let db_path = self.db_path_for_async();
        let audio_cache_dir = self.audio_cache_dir.clone();
        Task::perform(
            async move {
                let fetched = ytdlp
                    .fetch_playlist_or_track(&url)
                    .await
                    .map_err(|e| e.to_string())?;
                let count = fetched.tracks.len();
                let mut db = Database::open(&db_path).map_err(|e| e.to_string())?;
                let now = now_ms();
                let existing = db.get_playlist(&fetched.playlist_id).ok().flatten();
                let next_order = db
                    .list_playlist_summaries()
                    .map(|s| s.len() as i32 + 1)
                    .unwrap_or(99);
                let pl = Playlist {
                    playlist_id: fetched.playlist_id.clone(),
                    title: existing
                        .as_ref()
                        .map(|e| e.title.clone())
                        .unwrap_or(fetched.title),
                    source_url: fetched.source_url,
                    last_synced_at: now,
                    sort_order: existing.as_ref().map(|e| e.sort_order).unwrap_or(next_order),
                    custom_cover_uri: existing.and_then(|e| e.custom_cover_uri),
                };
                db.upsert_playlist(&pl).map_err(|e| e.to_string())?;
                let mut fetched_track_ids = Vec::with_capacity(count);
                for rt in fetched.tracks {
                    let cached_path = find_cached_audio(&audio_cache_dir, &rt.video_id);
                    let size_bytes = cached_path
                        .as_deref()
                        .and_then(|p| std::fs::metadata(p).ok())
                        .map(|m| m.len() as i64)
                        .unwrap_or(0);
                    let tid = db
                        .upsert_track(&Track {
                            id: 0,
                            playlist_id: fetched.playlist_id.clone(),
                            video_id: rt.video_id,
                            title: rt.title,
                            channel: rt.channel,
                            duration_seconds: rt.duration_seconds,
                            thumbnail_url: rt.thumbnail_url,
                            blur_thumb: false,
                            local_uri: cached_path.map(|p| p.to_string_lossy().into_owned()),
                            size_bytes,
                        })
                        .map_err(|e| e.to_string())?;
                    fetched_track_ids.push(tid);
                }
                let presets = db
                    .list_presets(&fetched.playlist_id)
                    .map_err(|e| e.to_string())?;
                if presets.is_empty() {
                    let preset_id = db
                        .create_preset(&fetched.playlist_id, DEFAULT_PRESET_NAME, now)
                        .map_err(|e| e.to_string())?;
                    let entries: Vec<(i64, bool)> =
                        fetched_track_ids.iter().map(|&id| (id, false)).collect();
                    db.set_preset_tracks(preset_id, &entries)
                        .map_err(|e| e.to_string())?;
                } else {
                    for preset in presets {
                        let existing_rows = db
                            .get_preset_rows(preset.preset_id)
                            .map_err(|e| e.to_string())?;
                        let merged =
                            merge_preset_entries_preserving_order(&existing_rows, &fetched_track_ids);
                        db.set_preset_tracks(preset.preset_id, &merged)
                            .map_err(|e| e.to_string())?;
                    }
                }
                Ok((fetched.playlist_id, count))
            },
            Message::UrlImportFinished,
        )
    }

    fn build_visible_queue(
        &self,
        target_track_id: i64,
    ) -> (Vec<Track>, usize, HashMap<i64, TrackKeyframe>) {
        let (visible, start_idx) =
            build_visible_queue_from_rows(&self.rows, target_track_id, &self.audio_cache_dir);
        let mut kfs = HashMap::new();
        if let (Some(pid), Some(db)) = (&self.selected_playlist_id, &self.db) {
            if let Ok(list) = db.get_keyframes_for_playlist(pid) {
                for k in list {
                    kfs.insert(k.track_id, k);
                }
            }
        }
        (visible, start_idx, kfs)
    }

    fn play_row(&mut self, row_idx: usize) -> Task<Message> {
        let Some(row_item) = self.rows.get(row_idx).cloned() else {
            return Task::none();
        };
        let prev_track_id = self
            .snap
            .needs_resolve
            .as_ref()
            .map(|t| t.id)
            .or(self.resolving_track_id)
            .or_else(|| self.snap.current_track.as_ref().map(|t| t.id));
        self.pending_nav_guard = prev_track_id.map(|id| (id, Instant::now()));
        self.handed_off_resolve = None;
        self.seek_preview_ms = None;
        self.seek_target_ms = None;
        self.seek_snap_hold_until = None;
        self.status_banner = None;
        self.buffering_cancelled = false;
        let mut track = row_item.track;

        // Check existing local file or pre-cached audio file synchronously
        let existing_local = track
            .local_uri
            .as_deref()
            .filter(|p| Path::new(p).is_file())
            .map(PathBuf::from)
            .or_else(|| find_cached_audio(&self.audio_cache_dir, &track.video_id));

        if let Some(local_path) = existing_local {
            let local_str = local_path.to_string_lossy().into_owned();
            if track.local_uri.as_deref() != Some(local_str.as_str()) {
                track.local_uri = Some(local_str);
                if let Some(db) = &self.db {
                    let _ = db.upsert_track(&track);
                }
                if let Some(r) = self.rows.get_mut(row_idx) {
                    r.track.local_uri = track.local_uri.clone();
                }
            }

            // Cancel any in-flight cloud resolve since user chose a ready track
            self.resolve_seq = self.resolve_seq.wrapping_add(1);
            self.buffering_title = None;
            self.resolving_track_id = None;
            self.snap.needs_resolve = None;

            let (visible, start_idx, kfs) = self.build_visible_queue(track.id);
            self.audio.send(AudioCommand::PlayQueue {
                tracks: visible,
                start_index: start_idx,
                keyframes: kfs,
            });
            return Task::none();
        }

        // Otherwise resolve cloud track on demand and start queue from it
        self.resolve_seq = self.resolve_seq.wrapping_add(1);
        self.buffering_title = None;
        self.resolving_track_id = None;
        self.snap.needs_resolve = None;
        let (visible, start_idx, kfs) = self.build_visible_queue(track.id);
        if !visible.is_empty() {
            self.audio.send(AudioCommand::PlayQueue {
                tracks: visible,
                start_index: start_idx,
                keyframes: kfs,
            });
        }
        self.resolve_cloud_track(track, true)
    }

    fn resolve_cloud_track(&mut self, track: Track, resume_in_queue: bool) -> Task<Message> {
        if let Some(cached) = find_cached_audio(&self.audio_cache_dir, &track.video_id) {
            let local_str = cached.to_string_lossy().into_owned();
            if track.playlist_id != "search_preview" {
                let mut updated = track.clone();
                updated.local_uri = Some(local_str.clone());
                if let Some(db) = &self.db {
                    let _ = db.upsert_track(&updated);
                }
                self.reload_library();
            }
            self.status_banner = None;
            self.snap.needs_resolve = None;
            self.handed_off_resolve = Some((track.id, Instant::now()));
            self.audio.send(AudioCommand::TrackResolved {
                track_id: track.id,
                local_uri: local_str,
            });
            return Task::none();
        }

        let fallback_url = self
            .playlists
            .iter()
            .find(|p| p.playlist.playlist_id == track.playlist_id)
            .map(|p| p.playlist.source_url.as_str())
            .or_else(|| {
                self.remote_results
                    .iter()
                    .chain(self.channel_videos.iter())
                    .find(|r| r.video_id == track.video_id)
                    .map(|r| r.webpage_url.as_str())
            })
            .unwrap_or("");
        let Some(url) = webpage_url_for_track(&track.video_id, fallback_url) else {
            let msg = format!(
                "Cannot stream \"{}\" directly — try re-importing or downloading from Search.",
                track.title
            );
            self.buffering_cancelled = true;
            self.resolving_track_id = None;
            self.buffering_title = None;
            self.audio.send(AudioCommand::ResolveFailed {
                track_id: track.id,
                error: msg.clone(),
            });
            self.status_banner = Some(msg);
            return self.sync_snapshot();
        };

        self.resolve_seq = self.resolve_seq.wrapping_add(1);
        let seq = self.resolve_seq;
        self.resolving_track_id = Some(track.id);
        self.buffering_title = Some(track.title.clone());
        let ytdlp = YtDlpSource {
            custom_binary: self.settings.yt_dlp_path.clone(),
        };
        let cache_dir = self.audio_cache_dir.clone();
        let pid = track.playlist_id.clone();
        let tid = track.id;
        let vid = track.video_id.clone();

        Task::perform(
            async move {
                let res = match ytdlp.resolve_stream_url(&url).await {
                    Ok(stream_url) => Ok((pid, stream_url)),
                    Err(err) => {
                        let err_msg = err.to_string();
                        if is_network_or_fatal_resolve_error(&err_msg) {
                            Err(err_msg)
                        } else {
                            ytdlp
                                .ensure_playable_audio(&vid, &url, &cache_dir)
                                .await
                                .map(|p| (pid, p.to_string_lossy().into_owned()))
                                .map_err(|e| e.to_string())
                        }
                    }
                };
                (seq, tid, resume_in_queue, res)
            },
            |(seq, track_id, resume_in_queue, res)| Message::CloudAudioReady {
                seq,
                track_id,
                resume_in_queue,
                res,
            },
        )
    }

    fn view_banner(&self, c: PlaitColors) -> Option<Element<'_, Message>> {
        let msg = self
            .buffering_title
            .as_ref()
            .map(|t| format!("Buffering \"{t}\" for playback..."))
            .or_else(|| self.status_banner.clone())
            .or_else(|| self.snap.last_error.clone())
            .or_else(|| self.startup_error.clone())?;
        Some(
            container(
                row![
                    rtext(msg).size(13).color(c.text).width(Length::Fill),
                    button(icons::icon(icons::CLOSE, 14.0, c.text_muted))
                        .style(ghost_button_style(c.text_muted, false, c.primary))
                        .padding(6)
                        .on_press(Message::DismissBanner),
                ]
                .align_y(Vertical::Center)
                .spacing(10),
            )
            .padding([7, 16])
            .style(high_card_style(c))
            .width(Length::Fill)
            .into(),
        )
    }

    fn view(&self) -> Element<'_, Message> {
        let c = colors_for(self.settings.theme);
        let s = Strings::for_language(self.settings.language);

        if self.full_player_open {
            return self.view_full_player(c);
        }

        let main_area = match self.tab {
            NavTab::Library => self.view_library(c, s),
            NavTab::Search => self.view_search(c, s),
            NavTab::Settings => self.view_settings(c, s),
            NavTab::Extensions => self.view_extensions(c),
        };

        let right_col = column![
            self.view_topbar(c),
            container(main_area)
                .width(Length::Fill)
                .height(Length::Fill)
                .padding(Padding::from([4, 22])),
        ]
        .width(Length::Fill)
        .height(Length::Fill);

        let workspace = row![self.view_sidebar(c, s), right_col].height(Length::Fill);
        let mut root_col = column![workspace];

        if let Some(banner) = self.view_banner(c) {
            root_col = root_col.push(banner);
        }

        if self.snap.current_track.is_some() || self.buffering_title.is_some() {
            root_col = root_col.push(self.view_playback_dock());
        }

        container(root_col)
            .width(Length::Fill)
            .height(Length::Fill)
            .into()
    }

    fn view_sidebar(&self, c: PlaitColors, s: &'static Strings) -> Element<'_, Message> {
        let nav_item = |label: &'static str, icon_bytes: &'static [u8], tab: NavTab| {
            let active = self.tab == tab;
            button(
                row![
                    icons::icon(icon_bytes, 17.0, if active { c.primary } else { c.text_muted }),
                    rtext(label).size(13.5),
                ]
                .spacing(10)
                .align_y(Vertical::Center),
            )
            .width(Length::Fill)
            .padding([9, 11])
            .style(nav_button_style(c, active))
            .on_press(Message::SelectTab(tab))
        };

        let mut pl_col = column![].spacing(4);
        for summary in &self.playlists {
            let pid = &summary.playlist.playlist_id;
            let active = self.selected_playlist_id.as_deref() == Some(pid.as_str())
                && self.tab == NavTab::Library;
            let raw_title = if pid == FAVOURITES_PLAYLIST_ID {
                format!("♥ {}", s.favourites)
            } else {
                summary.playlist.title.clone()
            };
            let title = truncate_text(&raw_title, 21);
            let cover = self.playlist_cover_box(
                Some(summary),
                None,
                34.0,
                8.0,
                palette_for_track(pid, self.settings.ambient_mode),
            );

            let btn = button(
                row![
                    cover,
                    column![
                        rtext(title).size(13).color(if active { c.primary } else { c.text }),
                        text(format!("{} tracks", summary.track_count))
                            .size(11.5)
                            .color(c.text_muted),
                    ]
                    .width(Length::Fill),
                ]
                .spacing(9)
                .align_y(Vertical::Center),
            )
            .width(Length::Fill)
            .padding([6, 8])
            .style(nav_button_style(c, active))
            .on_press(Message::SelectPlaylist(pid.clone()));

            let mut item_row = row![btn].spacing(4).align_y(Vertical::Center);
            if pid != FAVOURITES_PLAYLIST_ID {
                item_row = item_row.push(
                    button(icons::icon(icons::CLOSE, 13.0, c.text_muted))
                        .style(ghost_button_style(c.text_muted, false, c.primary))
                        .padding(6)
                        .on_press(Message::DeletePlaylist(pid.clone())),
                );
            }
            pl_col = pl_col.push(item_row);
        }

        let mut sidebar_col = column![
            row![
                icons::plait_logo(30.0),
                column![
                    row![
                        text("PlaiT").size(18).color(c.text),
                        Space::with_width(6),
                        text("PC").size(11.5).color(c.secondary),
                    ]
                    .align_y(Vertical::Center),
                    text("Aurora Audio Player").size(11.5).color(c.text_muted),
                ],
            ]
            .spacing(10)
            .align_y(Vertical::Center)
            .padding(Padding::from([4, 6])),
            Space::with_height(10),
            nav_item(s.library, icons::LIBRARY, NavTab::Library),
            nav_item(s.search, icons::SEARCH, NavTab::Search),
            nav_item(s.settings, icons::SETTINGS, NavTab::Settings),
            nav_item("Extensions", icons::EXTENSIONS, NavTab::Extensions),
            Space::with_height(10),
            row![
                text("PLAYLISTS").size(11.5).color(c.text_muted),
                Space::with_width(Length::Fill),
                button(icons::icon(icons::PLUS, 15.0, c.text_muted))
                    .style(ghost_button_style(c.text_muted, false, c.primary))
                    .padding(5)
                    .on_press(Message::ToggleNewPlaylistBox),
            ]
            .align_y(Vertical::Center)
            .padding(Padding::from([4, 6])),
        ]
        .spacing(4);

        if self.show_new_playlist_input {
            sidebar_col = sidebar_col.push(
                row![
                    text_input("Playlist name...", &self.new_playlist_title)
                        .on_input(Message::NewPlaylistInput)
                        .on_submit(Message::CreatePlaylist)
                        .size(12.5)
                        .padding(7)
                        .width(Length::Fill),
                    button(text("Add").size(12))
                        .style(primary_button_style(c))
                        .padding([6, 11])
                        .on_press(Message::CreatePlaylist),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            );
        }

        sidebar_col = sidebar_col
            .push(scrollable(pl_col).height(Length::Fill))
            .push(Space::with_height(6))
            .push(
                row![
                    text(format!("v{} · Native Rust", env!("CARGO_PKG_VERSION")))
                        .size(11.5)
                        .color(c.text_muted),
                    Space::with_width(Length::Fill),
                    button(icons::icon(
                        if c.is_dark { icons::SUN } else { icons::MOON },
                        15.0,
                        c.text_muted,
                    ))
                        .style(ghost_button_style(c.text_muted, false, c.primary))
                        .padding(6)
                        .on_press(Message::ToggleThemeQuick),
                ]
                .align_y(Vertical::Center)
                .padding(Padding::from([4, 4])),
            );

        container(sidebar_col)
            .width(Length::Fixed(248.0))
            .height(Length::Fill)
            .padding([14, 12])
            .style(rail_style(c))
            .into()
    }

    fn view_topbar(&self, c: PlaitColors) -> Element<'_, Message> {
        let is_url = looks_like_url(&self.omni_query);
        let ytdlp_ready = self.ytdlp_available;

        let mut omni_row = row![
            icons::icon(icons::SEARCH, 16.0, c.text_muted),
            text_input(
                "Filter library or paste YouTube / SoundCloud URL...",
                &self.omni_query
            )
            .style(borderless_input_style(c))
            .on_input(Message::OmniInputChanged)
            .on_submit(Message::SubmitOmniImport)
            .size(13.5)
            .padding(6)
            .width(Length::Fill),
        ]
        .spacing(8)
        .align_y(Vertical::Center);

        if is_url {
            let mut import_btn =
                button(text(if self.importing_url { "..." } else { "Import Link" }).size(12))
                    .style(pill_button_style(c, true))
                    .padding([5, 12]);
            if !self.importing_url {
                import_btn = import_btn.on_press(Message::SubmitOmniImport);
            }
            omni_row = omni_row.push(import_btn);
        }

        let omnibar = container(omni_row)
            .padding([3, 14])
            .style(omnibar_style(c))
            .width(Length::Fill);

        row![
            omnibar,
            button(
                row![
                    icons::icon(icons::PLUS, 14.0, c.text),
                    text("Local Files").size(12.5),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .style(pill_button_style(c, false))
            .padding([8, 13])
            .on_press(Message::AddLocalFiles),
            button(
                row![
                    icons::icon(icons::FOLDER, 14.0, c.text),
                    text("Folder").size(12.5),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .style(pill_button_style(c, false))
            .padding([8, 13])
            .on_press(Message::ImportLocalFolder),
            container(
                row![
                    icons::icon(
                        icons::DOWNLOAD,
                        14.0,
                        if ytdlp_ready { c.secondary } else { c.text_muted }
                    ),
                    text(if ytdlp_ready { "yt-dlp Ready" } else { "No yt-dlp" })
                        .size(12)
                        .color(if ytdlp_ready { c.secondary } else { c.text_muted }),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .padding([7, 12])
            .style(high_card_style(c)),
        ]
        .spacing(10)
        .align_y(Vertical::Center)
        .padding([12, 22])
        .into()
    }

    fn view_library(&self, c: PlaitColors, s: &'static Strings) -> Element<'_, Message> {
        let selected_summary = self
            .playlists
            .iter()
            .find(|p| Some(&p.playlist.playlist_id) == self.selected_playlist_id.as_ref());

        let pl_title = selected_summary
            .map(|p| {
                if p.playlist.playlist_id == FAVOURITES_PLAYLIST_ID {
                    s.favourites.to_string()
                } else {
                    p.playlist.title.clone()
                }
            })
            .unwrap_or_else(|| "Library".to_string());

        let total_secs: i64 = self.rows.iter().map(|r| r.track.duration_seconds).sum();
        let active_preset_name = self
            .presets
            .iter()
            .find(|p| Some(p.preset_id) == self.selected_preset_id)
            .map(|p| p.name.as_str())
            .unwrap_or(DEFAULT_PRESET_NAME);

        let hero_key = selected_summary
            .map(|p| p.playlist.playlist_id.as_str())
            .unwrap_or("pl");
        let hero_palette = palette_for_track(hero_key, self.settings.ambient_mode);
        let first_row = self.rows.first();
        let base_cover = self.playlist_cover_box(
            selected_summary,
            first_row.map(|r| &r.track),
            116.0,
            16.0,
            hero_palette,
        );

        let hero_cover_interactive: Element<'_, Message> = if self.hero_cover_hovered
            || self.cover_picker_open
        {
            let overlay = container(
                column![
                    icons::icon(icons::PENCIL, 22.0, Color::WHITE),
                    text("Edit").size(12).color(Color::WHITE),
                ]
                .spacing(4)
                .align_x(iced::alignment::Horizontal::Center),
            )
            .width(Length::Fixed(116.0))
            .height(Length::Fixed(116.0))
            .center_x(Length::Fixed(116.0))
            .center_y(Length::Fixed(116.0))
            .style(|_| container::Style {
                background: Some(iced::Background::Color(Color::from_rgba(0.0, 0.0, 0.0, 0.58))),
                border: iced::Border {
                    color: Color::from_rgba(1.0, 1.0, 1.0, 0.22),
                    width: 1.0,
                    radius: iced::border::Radius::from(16.0),
                },
                ..Default::default()
            });
            mouse_area(stack(vec![base_cover, overlay.into()]))
                .on_enter(Message::HeroCoverHovered(true))
                .on_exit(Message::HeroCoverHovered(false))
                .on_press(Message::ToggleCoverPicker)
                .into()
        } else {
            mouse_area(base_cover)
                .on_enter(Message::HeroCoverHovered(true))
                .on_exit(Message::HeroCoverHovered(false))
                .on_press(Message::ToggleCoverPicker)
                .into()
        };

        let mut hero_actions = row![
            button(
                row![
                    icons::icon(icons::PLAY, 14.0, c.on_primary),
                    text("Play").size(13),
                ]
                .spacing(7)
                .align_y(Vertical::Center),
            )
            .style(pill_button_style(c, true))
            .padding([8, 18])
            .on_press(Message::PlayFirstInPlaylist),
            button(
                row![
                    icons::icon(
                        icons::SHUFFLE,
                        14.0,
                        if self.snap.shuffle { c.primary } else { c.text }
                    ),
                    text(if self.snap.shuffle { "Shuffle · ON" } else { "Shuffle" }).size(13),
                ]
                .spacing(7)
                .align_y(Vertical::Center),
            )
            .style(toggle_pill_style(c, self.snap.shuffle))
            .padding([8, 15])
            .on_press(Message::ShufflePlayPlaylist),
        ]
        .spacing(8)
        .align_y(Vertical::Center);

        if selected_summary
            .map(|p| looks_like_url(&p.playlist.source_url))
            .unwrap_or(false)
        {
            let mut sync_btn = button(
                row![
                    icons::icon(icons::SYNC, 14.0, c.text),
                    text(if self.importing_url { "Syncing..." } else { "Sync" }).size(13),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .style(pill_button_style(c, false))
            .padding([8, 14]);
            if !self.importing_url {
                sync_btn = sync_btn.on_press(Message::SyncCurrentPlaylist);
            }
            hero_actions = hero_actions.push(sync_btn);
        }

        let hero = container(
            row![
                hero_cover_interactive,
                column![
                    rtext(format!("PLAYLIST · PRESET: {}", active_preset_name.to_uppercase()))
                        .size(11.5)
                        .color(c.primary),
                    rtext(pl_title).size(26).color(c.text),
                    text(format_playlist_summary(self.rows.len(), total_secs))
                        .size(13)
                        .color(c.text_muted),
                    Space::with_height(6),
                    hero_actions,
                ]
                .spacing(4)
                .width(Length::Fill),
            ]
            .spacing(18)
            .align_y(Vertical::Center),
        )
        .padding(18)
        .style(hero_card_style(c, hero_palette))
        .width(Length::Fill);

        // Preset strip
        let mut preset_row = row![].spacing(6).align_y(Vertical::Center);
        for p in &self.presets {
            let active = self.selected_preset_id == Some(p.preset_id);
            preset_row = preset_row.push(
                button(rtext(&p.name).size(12.5))
                    .style(chip_button_style(c, active))
                    .padding([5, 13])
                    .on_press(Message::SelectPreset(p.preset_id)),
            );
        }
        preset_row = preset_row.push(
            button(text("+ Preset").size(12.5))
                .style(chip_button_style(c, self.show_new_preset_input))
                .padding([5, 12])
                .on_press(Message::ToggleNewPresetBox),
        );
        if let Some(sel_pid) = self.selected_preset_id {
            if self.presets.len() > 1 {
                preset_row = preset_row.push(
                    button(text("Delete Preset").size(12))
                        .style(chip_button_style(c, false))
                        .padding([5, 10])
                        .on_press(Message::DeletePreset(sel_pid)),
                );
            }
        }
        preset_row = preset_row.push(Space::with_width(Length::Fill)).push(
            button(text(if self.show_hidden { "Showing Hidden" } else { "Show Hidden" }).size(12))
                .style(chip_button_style(c, self.show_hidden))
                .padding([5, 12])
                .on_press(Message::ToggleShowHidden),
        );

        let mut content = column![hero].spacing(12);
        if self.cover_picker_open {
            let mut picker_tracks = row![].spacing(8).align_y(Vertical::Center);
            for r in self.rows.iter().take(30) {
                let pal = palette_for_track(&r.track.video_id, self.settings.ambient_mode);
                let thumb = self.cover_box(
                    r.track.thumbnail_url.as_deref(),
                    &r.track.video_id,
                    false,
                    54.0,
                    10.0,
                    pal,
                );
                picker_tracks = picker_tracks.push(
                    button(
                        column![
                            thumb,
                            rtext(truncate_text(&r.track.title, 12))
                                .size(11)
                                .color(c.text_muted),
                        ]
                        .spacing(5)
                        .align_x(iced::alignment::Horizontal::Center),
                    )
                    .style(card_button_style(c, 10.0))
                    .padding(6)
                    .on_press(Message::SetPlaylistCoverFromTrack(r.track.video_id.clone())),
                );
            }

            let picker_body: Element<'_, Message> = if self.rows.is_empty() {
                text("Upload an image from your PC, or add tracks first to pick a track cover.")
                    .size(12.5)
                    .color(c.text_muted)
                    .into()
            } else {
                scrollable(picker_tracks)
                    .direction(scrollable::Direction::Horizontal(
                        scrollable::Scrollbar::default().width(4).scroller_width(4),
                    ))
                    .width(Length::Fill)
                    .into()
            };

            let picker_card = container(
                column![
                    row![
                        text("Choose Playlist Cover").size(14).color(c.text),
                        Space::with_width(Length::Fill),
                        button(
                            row![
                                icons::icon(icons::UPLOAD, 13.0, c.on_primary),
                                text("Upload Image").size(12.5),
                            ]
                            .spacing(6)
                            .align_y(Vertical::Center),
                        )
                        .style(pill_button_style(c, true))
                        .padding([6, 13])
                        .on_press(Message::UploadPlaylistCover),
                        button(text("Reset Default").size(12))
                            .style(pill_button_style(c, false))
                            .padding([6, 12])
                            .on_press(Message::ResetPlaylistCover),
                        button(icons::icon(icons::CLOSE, 14.0, c.text_muted))
                            .style(ghost_button_style(c.text_muted, false, c.primary))
                            .padding(6)
                            .on_press(Message::ToggleCoverPicker),
                    ]
                    .spacing(8)
                    .align_y(Vertical::Center),
                    picker_body,
                ]
                .spacing(10),
            )
            .padding(14)
            .style(card_style(c))
            .width(Length::Fill);
            content = content.push(picker_card);
        }
        content = content.push(preset_row);
        if self.show_new_preset_input {
            content = content.push(
                row![
                    text_input("New preset name...", &self.new_preset_name)
                        .on_input(Message::NewPresetInput)
                        .on_submit(Message::CreatePreset)
                        .size(13)
                        .padding(8)
                        .width(Length::Fixed(220.0)),
                    button(text("Create Preset").size(12.5))
                        .style(pill_button_style(c, true))
                        .padding([7, 14])
                        .on_press(Message::CreatePreset),
                ]
                .spacing(8)
                .align_y(Vertical::Center),
            );
        }

        let q = if looks_like_url(&self.omni_query) {
            String::new()
        } else {
            self.omni_query.trim().to_ascii_lowercase()
        };

        let mut tracks_col = column![].spacing(5);
        if self.rows.is_empty() {
            tracks_col = tracks_col.push(
                container(
                    column![
                        text("No tracks in this playlist yet.").size(15).color(c.text),
                        text("Click '+ Local Files' or '+ Folder' above, or paste any YouTube / SoundCloud URL in the top search bar and hit Enter.").size(13).color(c.text_muted),
                    ]
                    .spacing(6),
                )
                .padding(22)
                .style(card_style(c))
                .width(Length::Fill),
            );
        } else {
            let mut visible_num = 0usize;
            for (idx, r) in self.rows.iter().enumerate() {
                if r.is_hidden && !self.show_hidden {
                    continue;
                }
                if !q.is_empty()
                    && !r.track.title.to_ascii_lowercase().contains(&q)
                    && !r.track.channel.to_ascii_lowercase().contains(&q)
                {
                    continue;
                }
                visible_num += 1;

                let is_playing_this = self
                    .snap
                    .current_track
                    .as_ref()
                    .map(|t| t.id == r.track.id)
                    .unwrap_or(false);
                let is_fav = self.favourites_ids.contains(&r.track.video_id);
                let src_label = if r.track.local_uri.is_some() {
                    "Local"
                } else if r.track.video_id.starts_with("sc_") {
                    "SoundCloud"
                } else {
                    "YouTube"
                };
                let src_color = if r.track.local_uri.is_some() {
                    c.secondary
                } else if r.track.video_id.starts_with("sc_") {
                    SC_ORANGE
                } else {
                    YT_RED
                };
                let row_pal = palette_for_track(&r.track.video_id, self.settings.ambient_mode);
                let cover = self.cover_box(
                    r.track.thumbnail_url.as_deref(),
                    &r.track.video_id,
                    r.track.blur_thumb,
                    42.0,
                    9.0,
                    row_pal,
                );

                let play_btn = button(if is_playing_this && self.snap.is_playing {
                    icons::icon(icons::PAUSE, 14.0, c.primary)
                } else if is_playing_this {
                    icons::icon(icons::PLAY, 14.0, c.primary)
                } else {
                    icons::icon(icons::PLAY, 13.0, c.text_muted)
                })
                .style(ghost_button_style(c.text_muted, is_playing_this, c.primary))
                .padding(7)
                .on_press(if is_playing_this {
                    Message::TogglePlayPause
                } else {
                    Message::PlayTrackAt(idx)
                });

                let title_btn = button(
                    column![
                        rtext(&r.track.title)
                            .size(14)
                            .color(if r.is_hidden {
                                c.text_muted
                            } else if is_playing_this {
                                c.primary
                            } else {
                                c.text
                            }),
                        row![
                            text("●").size(10).color(src_color),
                            rtext(format!("{} · {}", r.track.channel, src_label))
                                .size(12)
                                .color(c.text_muted),
                        ]
                        .spacing(5)
                        .align_y(Vertical::Center),
                    ]
                    .width(Length::Fill),
                )
                .style(card_button_style(c, 8.0))
                .padding([2, 6])
                .width(Length::Fill)
                .on_press(if is_playing_this {
                    Message::TogglePlayPause
                } else {
                    Message::PlayTrackAt(idx)
                });

                let mut row_line = row![
                    text(format!("{visible_num}")).size(12.5).color(c.text_muted).width(Length::Fixed(24.0)),
                    play_btn,
                    cover,
                    title_btn,
                ]
                .spacing(10)
                .align_y(Vertical::Center);

                if r.track.blur_thumb {
                    row_line = row_line.push(
                        container(text("Blur").size(11.5).color(c.primary))
                            .padding([3, 8])
                            .style(high_card_style(c)),
                    );
                }

                row_line = row_line
                    .push(
                        button(icons::icon(
                            if is_fav { icons::HEART_FILLED } else { icons::HEART_OUTLINE },
                            15.0,
                            if is_fav { HEART_PINK } else { c.text_muted },
                        ))
                        .style(ghost_button_style(c.text_muted, is_fav, HEART_PINK))
                        .padding(6)
                        .on_press(Message::ToggleTrackFavourite(r.track.clone())),
                    )
                    .push(
                        text(format_secs(r.track.duration_seconds))
                            .size(12.5)
                            .color(c.text_muted)
                            .width(Length::Fixed(42.0)),
                    )
                    .push(
                        button(icons::icon(icons::MORE_VERT, 15.0, c.text_muted))
                            .style(ghost_button_style(
                                c.text_muted,
                                self.open_track_menu_id == Some(r.track.id),
                                c.primary,
                            ))
                            .padding(6)
                            .on_press(Message::ToggleTrackMenu(r.track.id)),
                    );

                let mut card_col = column![row_line].spacing(8);

                if self.open_track_menu_id == Some(r.track.id) {
                    let mut menu_row = row![
                        button(text(if r.track.blur_thumb { "Unblur Cover" } else { "Blur Cover" }).size(12))
                            .style(chip_button_style(c, r.track.blur_thumb))
                            .padding([4, 10])
                            .on_press(Message::ToggleTrackBlur(r.track.video_id.clone(), !r.track.blur_thumb)),
                        button(text(if r.is_hidden { "Unhide" } else { "Hide in Preset" }).size(12))
                            .style(chip_button_style(c, r.is_hidden))
                            .padding([4, 10])
                            .on_press(Message::ToggleTrackHidden(r.track.id, !r.is_hidden)),
                        button(text("Move Up").size(12))
                            .style(chip_button_style(c, false))
                            .padding([4, 10])
                            .on_press(Message::MoveTrackInPreset(idx, -1)),
                        button(text("Move Down").size(12))
                            .style(chip_button_style(c, false))
                            .padding([4, 10])
                            .on_press(Message::MoveTrackInPreset(idx, 1)),
                    ]
                    .spacing(6);

                    if r.track.local_uri.is_none() {
                        let is_dl = self.downloading_ids.contains(&r.track.video_id);
                        let mut dl_btn = button(
                            text(if is_dl {
                                "Downloading..."
                            } else {
                                "Download Offline"
                            })
                            .size(12),
                        )
                        .style(chip_button_style(c, is_dl))
                        .padding([4, 10]);
                        if !is_dl {
                            dl_btn = dl_btn.on_press(Message::DownloadTrackOffline(r.track.clone()));
                        }
                        menu_row = menu_row.push(dl_btn);
                    }

                    menu_row = menu_row.push(Space::with_width(Length::Fill)).push(
                        button(text("Remove").size(12).color(KEYFRAME_STOP))
                            .style(chip_button_style(c, false))
                            .padding([4, 10])
                            .on_press(Message::RemoveTrackFromPlaylist(r.track.video_id.clone())),
                    );

                    card_col = card_col.push(Space::with_height(4)).push(menu_row);
                }

                tracks_col = tracks_col.push(
                    container(card_col)
                        .padding([9, 12])
                        .style(track_row_style(c, is_playing_this))
                        .width(Length::Fill),
                );
            }
        }

        content = content.push(scrollable(tracks_col).height(Length::Fill));
        content.height(Length::Fill).into()
    }

    fn render_remote_track_row<'a>(
        &'a self,
        item: &'a RemoteTrackInfo,
        c: PlaitColors,
    ) -> Element<'a, Message> {
        let is_sc = item.source == SourceKind::SoundCloud;
        let dot_color = if is_sc { SC_ORANGE } else { YT_RED };
        let source_label = if is_sc { "SoundCloud" } else { "YouTube" };
        let palette = palette_for_track(&item.video_id, self.settings.ambient_mode);
        let thumb = self.cover_box(
            item.thumbnail_url.as_deref(),
            &item.video_id,
            false,
            52.0,
            10.0,
            palette,
        );

        let is_playing_this = self
            .snap
            .current_track
            .as_ref()
            .map(|t| t.video_id == item.video_id)
            .unwrap_or(false);

        let sub_row = row![
            container(Space::new(6.0, 6.0)).style(move |_| container::Style {
                background: Some(iced::Background::Color(dot_color)),
                border: iced::Border {
                    radius: iced::border::Radius::from(99.0),
                    ..Default::default()
                },
                ..Default::default()
            }),
            rtext(format!(
                "{} · {} · {}",
                if item.channel.is_empty() {
                    source_label
                } else {
                    item.channel.as_str()
                },
                format_secs(item.duration_seconds),
                source_label
            ))
            .size(12)
            .color(c.text_muted),
        ]
        .spacing(6)
        .align_y(Vertical::Center);

        let is_dl = self.downloading_ids.contains(&item.video_id);
        let mut dl_btn = button(if is_dl {
            spinner_icon(self.spinner_phase, 15.0, c.primary)
        } else {
            icons::icon(icons::DOWNLOAD, 15.0, c.text_muted).into()
        })
        .style(ghost_button_style(c.text_muted, is_dl, c.primary))
        .padding(7);
        if !is_dl {
            dl_btn = dl_btn.on_press(Message::DownloadRemoteTrack(item.clone()));
        }

        container(
            row![
                button(
                    row![
                        thumb,
                        column![
                            rtext(&item.title)
                                .size(14)
                                .color(if is_playing_this { c.primary } else { c.text }),
                            sub_row,
                        ]
                        .spacing(4)
                        .width(Length::Fill),
                    ]
                    .spacing(12)
                    .align_y(Vertical::Center),
                )
                .style(card_button_style(c, 10.0))
                .padding([4, 6])
                .width(Length::Fill)
                .on_press(Message::PlayRemoteTrack(item.clone())),
                button(
                    row![
                        icons::icon(icons::PLUS, 13.0, c.text),
                        text("Add").size(12),
                    ]
                    .spacing(5)
                    .align_y(Vertical::Center),
                )
                .style(pill_button_style(c, false))
                .padding([6, 12])
                .on_press(Message::AddRemoteTrackToPlaylist(item.clone())),
                dl_btn,
            ]
            .spacing(8)
            .align_y(Vertical::Center),
        )
        .padding([8, 12])
        .style(track_row_style(c, is_playing_this))
        .width(Length::Fill)
        .into()
    }

    fn channel_subtitle(&self, ch: &RemoteChannelInfo, match_count: Option<usize>) -> String {
        let mut parts: Vec<String> = Vec::new();
        if let Some(h) = ch.handle.as_deref().filter(|s| !s.is_empty()) {
            parts.push(h.to_string());
        }
        if let Some(sub) = ch.subscriber_text.as_deref().filter(|s| !s.is_empty()) {
            parts.push(sub.to_string());
        }
        if let Some(n) = match_count {
            parts.push(format!("{n} match(es)"));
        }
        parts.push(if ch.source == SourceKind::SoundCloud {
            "SoundCloud".to_string()
        } else {
            "YouTube".to_string()
        });
        parts.join(" · ")
    }

    fn render_big_channel_card<'a>(
        &'a self,
        ch: &'a RemoteChannelInfo,
        match_count: Option<usize>,
        featured: bool,
        c: PlaitColors,
    ) -> Element<'a, Message> {
        let is_followed = self
            .followed
            .iter()
            .any(|f| followed_matches_channel(f, ch));
        let ch_palette = palette_for_track(&ch.name, self.settings.ambient_mode);
        let first_vid = ch.preview_videos.first();
        let (avatar_url, avatar_key) = if let Some(av) = ch.avatar_url.as_deref() {
            (Some(av), format!("ch_{}", ch.channel_id))
        } else if let Some(fv) = first_vid {
            (fv.thumbnail_url.as_deref(), fv.video_id.clone())
        } else {
            (None, format!("ch_{}", ch.channel_id))
        };
        let avatar = self.cover_box(avatar_url, &avatar_key, false, 68.0, 16.0, ch_palette);

        let mut info_col = column![
            rtext(&ch.name).size(if featured { 19 } else { 17 }).color(c.text),
            rtext(self.channel_subtitle(ch, match_count))
                .size(12.5)
                .color(c.text_muted),
        ]
        .spacing(3)
        .width(Length::Fill);

        if let Some(desc) = ch.description.as_deref().filter(|d| !d.is_empty()) {
            info_col = info_col.push(
                rtext(truncate_text(desc, 115))
                    .size(12)
                    .color(c.text_muted),
            );
        }

        let header_row = row![
            button(
                row![avatar, info_col]
                    .spacing(14)
                    .align_y(Vertical::Center),
            )
            .style(card_button_style(c, 14.0))
            .padding([6, 8])
            .width(Length::Fill)
            .on_press(Message::OpenChannelPage(ch.clone())),
            button(
                row![
                    icons::icon(
                        if is_followed { icons::CHECK } else { icons::USER_PLUS },
                        14.0,
                        if is_followed { c.primary } else { c.text },
                    ),
                    text(if is_followed { "Following" } else { "Follow" }).size(12.5),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .style(toggle_pill_style(c, is_followed))
            .padding([7, 15])
            .on_press(Message::ToggleFollowChannel(ch.clone())),
        ]
        .spacing(12)
        .align_y(Vertical::Center);

        let mut card_col = column![header_row].spacing(12);

        if !ch.preview_videos.is_empty() {
            let mut vid_row = row![].spacing(10).align_y(Vertical::Center);
            for vid in ch.preview_videos.iter().take(4) {
                let pal = palette_for_track(&vid.video_id, self.settings.ambient_mode);
                let thumb = self.cover_box(
                    vid.thumbnail_url.as_deref(),
                    &vid.video_id,
                    false,
                    92.0,
                    12.0,
                    pal,
                );
                let title_box = container(
                    rtext(truncate_text(&vid.title, 26))
                        .size(12)
                        .color(c.text)
                        .wrapping(iced::widget::text::Wrapping::WordOrGlyph)
                        .align_x(iced::alignment::Horizontal::Center)
                        .width(Length::Fill),
                )
                .width(Length::Fill)
                .height(Length::Fixed(34.0))
                .clip(true);

                let tile = button(
                    column![
                        thumb,
                        title_box,
                        row![
                            text(format_secs(vid.duration_seconds))
                                .size(11)
                                .color(c.text_muted),
                            Space::with_width(Length::Fill),
                            button(icons::icon(icons::PLUS, 12.0, c.text_muted))
                                .style(ghost_button_style(c.text_muted, false, c.primary))
                                .padding(4)
                                .on_press(Message::AddRemoteTrackToPlaylist(vid.clone())),
                        ]
                        .width(Length::Fill)
                        .align_y(Vertical::Center),
                    ]
                    .spacing(6)
                    .width(Length::Fill)
                    .align_x(iced::alignment::Horizontal::Center),
                )
                .style(tile_card_button_style(c, 12.0))
                .padding(8)
                .width(Length::FillPortion(1))
                .on_press(Message::PlayRemoteTrack(vid.clone()));
                vid_row = vid_row.push(tile);
            }
            vid_row = vid_row.push(
                button(
                    column![
                        icons::icon(icons::EXPAND, 16.0, c.primary),
                        text("Show more").size(11.5).color(c.text),
                    ]
                    .spacing(5)
                    .align_x(iced::alignment::Horizontal::Center),
                )
                .style(pill_button_style(c, false))
                .padding([12, 10])
                .on_press(Message::OpenChannelPage(ch.clone())),
            );
            card_col = card_col.push(vid_row);
        } else {
            card_col = card_col.push(
                row![
                    Space::with_width(Length::Fill),
                    button(text("Open Channel").size(12.5))
                        .style(pill_button_style(c, false))
                        .padding([6, 14])
                        .on_press(Message::OpenChannelPage(ch.clone())),
                ],
            );
        }

        let card = container(card_col).padding(16).width(Length::Fill);
        if featured {
            card.style(hero_card_style(c, ch_palette)).into()
        } else {
            card.style(high_card_style(c)).into()
        }
    }

    fn view_search(&self, c: PlaitColors, s: &'static Strings) -> Element<'_, Message> {
        let ytdlp_found = self.ytdlp_available;

        let mut search_btn = button(
            text(if self.searching { "Searching..." } else { "Search" }).size(12.5),
        )
        .style(pill_button_style(c, true))
        .padding([6, 16]);
        if !self.searching {
            search_btn = search_btn.on_press(Message::RunRemoteSearch);
        }

        let search_pill = container(
            row![
                icons::icon(icons::SEARCH, 16.0, c.text_muted),
                text_input("Search songs, artists, or YouTube channels...", &self.remote_query)
                    .style(borderless_input_style(c))
                    .on_input(Message::RemoteSearchInput)
                    .on_submit(Message::RunRemoteSearch)
                    .size(13.5)
                    .padding(6)
                    .width(Length::Fill),
                search_btn,
            ]
            .spacing(8)
            .align_y(Vertical::Center),
        )
        .padding([4, 14])
        .style(omnibar_style(c))
        .width(Length::Fill);

        let filter_pills = row![
            button(text("All").size(12.5))
                .style(toggle_pill_style(c, self.search_filters.is_all()))
                .padding([6, 14])
                .on_press(Message::ToggleSearchFilter(SearchFilterToggle::All)),
            button(
                row![
                    container(Space::new(6.0, 6.0)).style(move |_| container::Style {
                        background: Some(iced::Background::Color(YT_RED)),
                        border: iced::Border {
                            radius: iced::border::Radius::from(99.0),
                            ..Default::default()
                        },
                        ..Default::default()
                    }),
                    text("YouTube").size(12.5),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .style(toggle_pill_style(c, self.search_filters.youtube))
            .padding([6, 14])
            .on_press(Message::ToggleSearchFilter(SearchFilterToggle::YouTube)),
            button(
                row![
                    container(Space::new(6.0, 6.0)).style(move |_| container::Style {
                        background: Some(iced::Background::Color(SC_ORANGE)),
                        border: iced::Border {
                            radius: iced::border::Radius::from(99.0),
                            ..Default::default()
                        },
                        ..Default::default()
                    }),
                    text("SoundCloud").size(12.5),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .style(toggle_pill_style(c, self.search_filters.soundcloud))
            .padding([6, 14])
            .on_press(Message::ToggleSearchFilter(SearchFilterToggle::SoundCloud)),
            Space::with_width(6.0),
            button(text("Channels").size(12.5))
                .style(toggle_pill_style(c, self.search_filters.channels))
                .padding([6, 14])
                .on_press(Message::ToggleSearchFilter(SearchFilterToggle::Channels)),
            button(text("Tracks").size(12.5))
                .style(toggle_pill_style(c, self.search_filters.tracks))
                .padding([6, 14])
                .on_press(Message::ToggleSearchFilter(SearchFilterToggle::Tracks)),
        ]
        .spacing(8)
        .align_y(Vertical::Center);

        let mut top = column![search_pill, filter_pills].spacing(10);

        if !ytdlp_found {
            top = top.push(
                container(
                    row![
                        text("yt-dlp was not detected. Select yt-dlp.exe in Settings to enable YouTube & SoundCloud search and streaming.")
                            .size(12.5)
                            .width(Length::Fill),
                        button(text("Browse yt-dlp.exe").size(12))
                            .style(pill_button_style(c, false))
                            .padding([6, 12])
                            .on_press(Message::BrowseYtDlp),
                    ]
                    .align_y(Vertical::Center)
                    .spacing(10),
                )
                .padding(12)
                .style(high_card_style(c)),
            );
        }

        let mut feed_col = column![].spacing(10);

        if let Some(ch) = &self.active_channel {
            let is_followed = self
                .followed
                .iter()
                .any(|f| followed_matches_channel(f, ch));
            let first_vid = self.channel_videos.first();
            let ch_palette = palette_for_track(&ch.name, self.settings.ambient_mode);
            let (avatar_url, avatar_key) = if let Some(av) = ch.avatar_url.as_deref() {
                (Some(av), format!("ch_{}", ch.channel_id))
            } else if let Some(fv) = first_vid {
                (fv.thumbnail_url.as_deref(), fv.video_id.clone())
            } else {
                (None, format!("ch_{}", ch.channel_id))
            };
            let avatar = self.cover_box(avatar_url, &avatar_key, false, 72.0, 16.0, ch_palette);

            let mut banner_info = column![
                rtext(&ch.name).size(20).color(c.text),
                rtext(self.channel_subtitle(ch, None))
                    .size(12.5)
                    .color(c.text_muted),
            ]
            .spacing(3)
            .width(Length::Fill);
            if let Some(desc) = ch.description.as_deref().filter(|d| !d.is_empty()) {
                banner_info = banner_info.push(
                    rtext(truncate_text(desc, 140))
                        .size(12)
                        .color(c.text_muted),
                );
            }

            let banner = container(
                row![
                    button(icons::icon(icons::ARROW_LEFT, 16.0, c.text))
                        .style(ghost_button_style(c.text, false, c.primary))
                        .padding(8)
                        .on_press(Message::ClearActiveChannel),
                    avatar,
                    banner_info,
                    button(
                        row![
                            icons::icon(
                                if is_followed { icons::CHECK } else { icons::USER_PLUS },
                                14.0,
                                if is_followed { c.primary } else { c.text },
                            ),
                            text(if is_followed { "Following" } else { "Follow" }).size(12.5),
                        ]
                        .spacing(6)
                        .align_y(Vertical::Center),
                    )
                    .style(toggle_pill_style(c, is_followed))
                    .padding([7, 15])
                    .on_press(Message::ToggleFollowChannel(ch.clone())),
                ]
                .spacing(12)
                .align_y(Vertical::Center),
            )
            .padding(16)
            .style(hero_card_style(c, ch_palette))
            .width(Length::Fill);

            feed_col = feed_col.push(banner);

            if self.channel_loading && self.channel_videos.is_empty() {
                feed_col = feed_col.push(
                    container(text("Loading channel videos...").size(13).color(c.text_muted))
                        .padding(18)
                        .style(card_style(c))
                        .width(Length::Fill),
                );
            } else {
                let count_label = if let Some(total) = ch.video_count_text.as_deref() {
                    let clean = total
                        .trim_end_matches(" videos")
                        .trim_end_matches(" video")
                        .trim();
                    format!("Videos ({clean} total · {} loaded)", self.channel_videos.len())
                } else {
                    format!("Videos ({})", self.channel_videos.len())
                };
                feed_col = feed_col.push(rtext(count_label).size(13).color(c.text_muted));
                for item in &self.channel_videos {
                    feed_col = feed_col.push(self.render_remote_track_row(item, c));
                }
                if self.channel_continuation.is_some() {
                    let mut more_btn = button(
                        text(if self.channel_loading {
                            "Loading more..."
                        } else {
                            "Load More Videos"
                        })
                        .size(13),
                    )
                    .style(pill_button_style(c, false))
                    .padding([8, 18]);
                    if !self.channel_loading {
                        more_btn = more_btn.on_press(Message::LoadMoreChannelVideos);
                    }
                    feed_col = feed_col.push(
                        row![
                            Space::with_width(Length::Fill),
                            more_btn,
                            Space::with_width(Length::Fill),
                        ]
                        .padding([8, 0]),
                    );
                }
            }
        } else if self.remote_results.is_empty() && self.remote_channels.is_empty() {
            feed_col = feed_col.push(
                container(
                    column![
                        icons::icon(icons::SEARCH, 32.0, c.text_muted),
                        text("Search YouTube & SoundCloud").size(16).color(c.text),
                        text("Find channels with their avatar and recent videos, click to browse all uploads, follow creators, stream previews, or add tracks straight to your playlist.")
                            .size(12.5)
                            .color(c.text_muted),
                    ]
                    .spacing(8)
                    .align_x(iced::alignment::Horizontal::Center),
                )
                .padding(36)
                .center_x(Length::Fill)
                .style(card_style(c))
                .width(Length::Fill),
            );
        } else {
            let filtered_results: Vec<&RemoteTrackInfo> = self
                .remote_results
                .iter()
                .filter(|r| self.search_filters.matches_source(r.source))
                .collect();
            let filtered_channels: Vec<&RemoteChannelInfo> = self
                .remote_channels
                .iter()
                .filter(|ch| self.search_filters.matches_source(ch.source))
                .collect();

            let show_ch = self.search_filters.show_channels();
            let show_tr = self.search_filters.show_tracks();

            // Build synthesized channel fallback when results come from SoundCloud/yt-dlp without native channel objects.
            let synth_channels: Vec<RemoteChannelInfo> = if show_ch && filtered_channels.is_empty() {
                let q_lower = self.remote_query.trim().to_ascii_lowercase();
                let mut grouped: HashMap<String, Vec<&RemoteTrackInfo>> = HashMap::new();
                for &item in &filtered_results {
                    let name = item.channel.trim();
                    if !name.is_empty() {
                        grouped.entry(name.to_string()).or_default().push(item);
                    }
                }
                let mut out: Vec<(usize, RemoteChannelInfo)> = grouped
                    .into_iter()
                    .map(|(name, vids)| {
                        let score = vids.len()
                            + if !q_lower.is_empty()
                                && name.to_ascii_lowercase().contains(&q_lower)
                            {
                                100
                            } else {
                                0
                            };
                        let src = vids[0].source;
                        let url = vids
                            .iter()
                            .find_map(|v| v.channel_url.clone())
                            .unwrap_or_default();
                        let ch = RemoteChannelInfo {
                            channel_id: name.to_lowercase(),
                            name,
                            handle: None,
                            subscriber_text: None,
                            video_count_text: None,
                            description: None,
                            avatar_url: vids[0].thumbnail_url.clone(),
                            channel_url: url,
                            source: src,
                            preview_videos: vids.into_iter().take(4).cloned().collect(),
                        };
                        (score, ch)
                    })
                    .collect();
                out.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.name.cmp(&b.1.name)));
                out.into_iter().map(|(_, ch)| ch).collect()
            } else {
                Vec::new()
            };

            let has_visible_results = (show_ch
                && (!filtered_channels.is_empty() || !synth_channels.is_empty()))
                || (show_tr && !filtered_results.is_empty());

            if !has_visible_results {
                feed_col = feed_col.push(
                    container(
                        text("No results match the selected filters.")
                            .size(13)
                            .color(c.text_muted),
                    )
                    .padding(24)
                    .style(card_style(c))
                    .width(Length::Fill),
                );
            } else {
                let mut shown_ids: HashSet<String> = HashSet::new();

                if show_ch {
                    if !filtered_channels.is_empty() {
                        feed_col = feed_col.push(text("Channels").size(13).color(c.text_muted));
                        let max_cards = if show_tr { 2 } else { filtered_channels.len() };
                        for (idx, ch) in filtered_channels.iter().take(max_cards).enumerate() {
                            for pv in ch.preview_videos.iter().take(4) {
                                shown_ids.insert(pv.video_id.clone());
                            }
                            feed_col = feed_col.push(self.render_big_channel_card(
                                ch,
                                None,
                                idx == 0,
                                c,
                            ));
                        }
                    } else if !synth_channels.is_empty() {
                        feed_col = feed_col.push(text("Channels").size(13).color(c.text_muted));
                        let max_cards = if show_tr { 1 } else { synth_channels.len() };
                        for (idx, ch) in synth_channels.iter().take(max_cards).enumerate() {
                            for pv in ch.preview_videos.iter().take(4) {
                                shown_ids.insert(pv.video_id.clone());
                            }
                            feed_col = feed_col.push(container(
                                row![
                                    self.cover_box(
                                        ch.avatar_url.as_deref(),
                                        ch.preview_videos
                                            .first()
                                            .map(|v| v.video_id.as_str())
                                            .unwrap_or(&ch.name),
                                        false,
                                        56.0,
                                        14.0,
                                        palette_for_track(&ch.name, self.settings.ambient_mode),
                                    ),
                                    column![
                                        rtext(ch.name.clone()).size(16).color(c.text),
                                        text(if ch.source == SourceKind::SoundCloud {
                                            "SoundCloud Creator"
                                        } else {
                                            "YouTube Channel"
                                        })
                                        .size(12)
                                        .color(c.text_muted),
                                    ]
                                    .spacing(2)
                                    .width(Length::Fill),
                                    button(text("Open Channel").size(12.5))
                                        .style(pill_button_style(c, idx == 0))
                                        .padding([7, 14])
                                        .on_press(Message::OpenChannelPage(ch.clone())),
                                ]
                                .spacing(12)
                                .align_y(Vertical::Center),
                            )
                            .padding(14)
                            .style(hero_card_style(
                                c,
                                palette_for_track(&ch.name, self.settings.ambient_mode),
                            ))
                            .width(Length::Fill));
                        }
                    }
                }

                if show_tr {
                    let tracks_to_show: Vec<&RemoteTrackInfo> = if show_ch {
                        filtered_results
                            .into_iter()
                            .filter(|r| !shown_ids.contains(&r.video_id))
                            .collect()
                    } else {
                        filtered_results
                    };
                    if !tracks_to_show.is_empty() {
                        feed_col = feed_col.push(
                            text(if show_ch { "More Results" } else { "Tracks" })
                                .size(13)
                                .color(c.text_muted),
                        );
                        for item in tracks_to_show {
                            feed_col = feed_col.push(self.render_remote_track_row(item, c));
                        }
                    }
                }
            }
        }

        let mut following_col = column![
            row![
                rtext(s.following).size(15).color(c.text),
                Space::with_width(Length::Fill),
                text(format!("{}", self.followed.len()))
                    .size(12)
                    .color(c.text_muted),
            ]
            .align_y(Vertical::Center),
        ]
        .spacing(8);

        if self.followed.is_empty() {
            following_col = following_col.push(
                container(
                    text("Follow any channel from search results to jump to their latest uploads here.")
                        .size(12)
                        .color(c.text_muted),
                )
                .padding(12)
                .style(track_row_style(c, false))
                .width(Length::Fill),
            );
        } else {
            for f in &self.followed {
                let dot_color = if f.source == SourceKind::SoundCloud {
                    SC_ORANGE
                } else {
                    YT_RED
                };
                let ch_id = f
                    .id
                    .strip_prefix(&format!("{}_", f.source.as_str()))
                    .filter(|id| id.starts_with("UC"))
                    .unwrap_or("")
                    .to_string();
                let ch_info = RemoteChannelInfo {
                    channel_id: ch_id,
                    name: f.name.clone(),
                    handle: extract_handle_from_url(&f.channel_url).map(str::to_string),
                    subscriber_text: None,
                    video_count_text: None,
                    description: None,
                    avatar_url: if f.avatar_url.starts_with("http") {
                        Some(f.avatar_url.clone())
                    } else {
                        None
                    },
                    channel_url: f.channel_url.clone(),
                    source: f.source,
                    preview_videos: Vec::new(),
                };
                let is_active = self
                    .active_channel
                    .as_ref()
                    .map(|ch| followed_matches_channel(f, ch))
                    .unwrap_or(false);
                let avatar_widget: Element<'_, Message> = if f.avatar_url.starts_with("http") {
                    self.cover_box(
                        Some(&f.avatar_url),
                        &format!("favatar_{}", f.id),
                        false,
                        28.0,
                        99.0,
                        palette_for_track(&f.name, self.settings.ambient_mode),
                    )
                } else {
                    container(Space::new(8.0, 8.0))
                        .style(move |_| container::Style {
                            background: Some(iced::Background::Color(dot_color)),
                            border: iced::Border {
                                radius: iced::border::Radius::from(99.0),
                                ..Default::default()
                            },
                            ..Default::default()
                        })
                        .into()
                };
                following_col = following_col.push(
                    container(
                        row![
                            button(
                                row![
                                    avatar_widget,
                                    column![
                                        rtext(&f.name)
                                            .size(13)
                                            .color(if is_active { c.primary } else { c.text }),
                                        text(if f.channel_url.is_empty() {
                                            "Click to search"
                                        } else {
                                            "View all videos"
                                        })
                                        .size(11.5)
                                        .color(c.text_muted),
                                    ]
                                    .spacing(2)
                                    .width(Length::Fill),
                                ]
                                .spacing(9)
                                .align_y(Vertical::Center),
                            )
                            .style(card_button_style(c, 10.0))
                            .padding([4, 6])
                            .width(Length::Fill)
                            .on_press(Message::OpenChannelPage(ch_info)),
                            button(icons::icon(icons::CLOSE, 13.0, c.text_muted))
                                .style(ghost_button_style(c.text_muted, false, c.primary))
                                .padding(5)
                                .on_press(Message::UnfollowCreator(f.id.clone())),
                        ]
                        .spacing(4)
                        .align_y(Vertical::Center),
                    )
                    .padding([6, 8])
                    .style(track_row_style(c, is_active))
                    .width(Length::Fill),
                );
            }
        }

        column![
            top,
            row![
                scrollable(feed_col).width(Length::Fill).height(Length::Fill),
                container(scrollable(following_col).height(Length::Fill))
                    .width(Length::Fixed(220.0))
                    .height(Length::Fill)
                    .padding(14)
                    .style(card_style(c)),
            ]
            .spacing(14)
            .height(Length::Fill),
        ]
        .spacing(12)
        .into()
    }

    fn view_settings(&self, c: PlaitColors, s: &'static Strings) -> Element<'_, Message> {
        let ytdlp_label = YtDlpSource::detect_binary(self.settings.yt_dlp_path.as_deref())
            .map(|p| p.display().to_string())
            .unwrap_or_else(|| "Not found (optional, needed for YouTube/SoundCloud)".to_string());

        let appearance = container(
            column![
                text("Appearance & Comfort").size(16).color(c.text),
                row![
                    text("Theme").size(13.5).width(Length::Fixed(140.0)),
                    button(text("Glass Black").size(12.5))
                        .style(chip_button_style(c, self.settings.theme != ThemeMode::Light))
                        .padding([6, 16])
                        .on_press(Message::SetTheme(ThemeMode::Dark)),
                    button(text("Light").size(12.5))
                        .style(chip_button_style(c, self.settings.theme == ThemeMode::Light))
                        .padding([6, 16])
                        .on_press(Message::SetTheme(ThemeMode::Light)),
                ]
                .spacing(8)
                .align_y(Vertical::Center),
                row![
                    text("Language").size(13.5).width(Length::Fixed(140.0)),
                    button(text("English").size(12.5))
                        .style(chip_button_style(
                            c,
                            matches!(self.settings.language, Language::En | Language::System)
                        ))
                        .padding([6, 14])
                        .on_press(Message::SetLanguage(Language::En)),
                    button(text("Français").size(12.5))
                        .style(chip_button_style(c, self.settings.language == Language::Fr))
                        .padding([6, 14])
                        .on_press(Message::SetLanguage(Language::Fr)),
                    button(rtext("العربية").size(12.5))
                        .style(chip_button_style(c, self.settings.language == Language::Ar))
                        .padding([6, 14])
                        .on_press(Message::SetLanguage(Language::Ar)),
                ]
                .spacing(8)
                .align_y(Vertical::Center),
                row![
                    text(format!("Thumbnail Blur: {}%", self.settings.blur_percent))
                        .size(13.5)
                        .width(Length::Fixed(180.0)),
                    smooth_slider_view(
                        0.0,
                        100.0,
                        f32::from(self.settings.blur_percent),
                        Length::Fixed(220.0),
                        c.primary,
                        c.surface_high,
                        c.primary,
                        Message::SetBlurPercent,
                        None,
                    ),
                ]
                .spacing(8)
                .align_y(Vertical::Center),
                toggler(self.settings.ambient_mode)
                    .label("Aurora Ambient Mode (dynamic cover palette)")
                    .on_toggle(Message::ToggleAmbientMode),
                row![
                    text("yt-dlp binary").size(13.5).width(Length::Fixed(140.0)),
                    rtext(ytdlp_label).size(12).color(c.text_muted).width(Length::Fill),
                    button(text("Browse...").size(12.5))
                        .style(pill_button_style(c, false))
                        .padding([6, 14])
                        .on_press(Message::BrowseYtDlp),
                ]
                .spacing(8)
                .align_y(Vertical::Center),
            ]
            .spacing(12),
        )
        .padding(18)
        .style(card_style(c))
        .width(Length::Fill);

        let backup = container(
            column![
                text("Selective Backup & Android Sync (plait.backup v2 .json)").size(16).color(c.text),
                text("Import backups exported from PlaiT Android or export your PC library.")
                    .size(12.5)
                    .color(c.text_muted),
                row![
                    checkbox("Playlists", self.backup_sel.playlists)
                        .on_toggle(|v| Message::ToggleBackupField("playlists", v)),
                    checkbox("Presets", self.backup_sel.presets)
                        .on_toggle(|v| Message::ToggleBackupField("presets", v)),
                    checkbox("Favourites", self.backup_sel.favourites)
                        .on_toggle(|v| Message::ToggleBackupField("favourites", v)),
                    checkbox("Following", self.backup_sel.following)
                        .on_toggle(|v| Message::ToggleBackupField("following", v)),
                    checkbox("Keyframes & Blurs", self.backup_sel.keyframes_and_blurs)
                        .on_toggle(|v| Message::ToggleBackupField("keyframes", v)),
                ]
                .spacing(14),
                row![
                    button(text("Export .json Backup").size(13))
                        .style(pill_button_style(c, true))
                        .padding([9, 18])
                        .on_press(Message::ExportBackup),
                    button(text("Import .json Backup").size(13))
                        .style(pill_button_style(c, false))
                        .padding([9, 18])
                        .on_press(Message::ImportBackup),
                ]
                .spacing(10),
            ]
            .spacing(12),
        )
        .padding(18)
        .style(card_style(c))
        .width(Length::Fill);

        scrollable(
            column![
                rtext(s.settings).size(22),
                appearance,
                backup,
                self.view_feedback_section(c, s),
            ]
            .spacing(14),
        )
        .height(Length::Fill)
        .into()
    }

    fn view_extensions(&self, c: PlaitColors) -> Element<'_, Message> {
        let mut col = column![
            text("Modular Sources & Extensions").size(22).color(c.text),
            text("Built around Rust trait registries and an EventBus so new audio effects, extractors, and plugins plug in cleanly.")
                .size(13)
                .color(c.text_muted),
        ]
        .spacing(10);

        let mut ext_cards = column![text("Active Extensions").size(16)].spacing(8);
        for (id, name, desc, status) in self.extensions.summaries() {
            ext_cards = ext_cards.push(
                container(
                    column![
                        row![
                            rtext(name).size(14).color(c.primary),
                            Space::with_width(Length::Fill),
                            text(id).size(12).color(c.text_muted),
                        ],
                        rtext(desc).size(12.5).color(c.text_muted),
                        rtext(status).size(12.5).color(c.secondary),
                    ]
                    .spacing(4),
                )
                .padding(12)
                .style(high_card_style(c))
                .width(Length::Fill),
            );
        }

        let mut src_cards = column![text("Registered Media Sources").size(16)].spacing(8);
        for (id, kind) in self.sources.list_meta() {
            src_cards = src_cards.push(
                container(
                    row![
                        text(id).size(13.5),
                        Space::with_width(Length::Fill),
                        text(kind.as_str()).size(12.5).color(c.secondary),
                    ],
                )
                .padding(11)
                .style(high_card_style(c))
                .width(Length::Fill),
            );
        }

        col = col
            .push(container(ext_cards).padding(16).style(card_style(c)).width(Length::Fill))
            .push(container(src_cards).padding(16).style(card_style(c)).width(Length::Fill));

        scrollable(col).height(Length::Fill).into()
    }

    fn view_feedback_section(&self, c: PlaitColors, s: &'static Strings) -> Element<'_, Message> {
        let header = row![
            row![
                icons::icon(icons::MESSAGE_SQUARE, 18.0, c.primary),
                column![
                    rtext(s.feedback).size(16).color(c.text),
                    text("Send bug reports, feature ideas, questions, or reviews directly to the developer.")
                        .size(12.5)
                        .color(c.text_muted),
                ]
                .spacing(2),
            ]
            .spacing(10)
            .align_y(Vertical::Center),
            Space::with_width(Length::Fill),
            button(
                row![
                    icons::icon(icons::SYNC, 14.0, c.text),
                    text(if self.feedback_busy { "Refreshing..." } else { "Refresh" }).size(12.5),
                ]
                .spacing(6)
                .align_y(Vertical::Center),
            )
            .style(pill_button_style(c, false))
            .padding([7, 13])
            .on_press(Message::FeedbackRefreshTickets),
        ]
        .align_y(Vertical::Center);

        let mut cat_row = row![].spacing(8).align_y(Vertical::Center);
        for cat in TicketCategory::ALL {
            let active = self.feedback_category == cat;
            cat_row = cat_row.push(
                button(rtext(cat.label()).size(12.5))
                    .style(toggle_pill_style(c, active))
                    .padding([7, 14])
                    .on_press(Message::FeedbackSelectCategory(cat)),
            );
        }

        let mut composer_col = column![
            row![
                text("New Ticket").size(14.5).color(c.text),
                Space::with_width(Length::Fill),
            ]
            .align_y(Vertical::Center),
            cat_row,
        ]
        .spacing(11);

        if self.feedback_category == TicketCategory::Review {
            let star_gold = Color::from_rgb8(0xF5, 0xB8, 0x38);
            let mut stars_row = row![text("Rating:").size(13).color(c.text_muted)]
                .spacing(4)
                .align_y(Vertical::Center);
            for step in 1..=5 {
                let r = step as f32;
                let filled = r <= self.feedback_rating + 0.01;
                let star_bytes = if filled {
                    icons::STAR_FILLED
                } else {
                    icons::STAR_OUTLINE
                };
                let star_color = if filled { star_gold } else { c.text_muted };
                stars_row = stars_row.push(
                    button(icons::icon(star_bytes, 19.0, star_color))
                        .style(ghost_button_style(star_color, false, star_gold))
                        .padding([4, 5])
                        .on_press(Message::FeedbackRatingChanged(r)),
                );
            }
            stars_row = stars_row.push(Space::with_width(6)).push(
                text(format!("{:.1} / 5.0", self.feedback_rating))
                    .size(12.5)
                    .color(c.secondary),
            );
            composer_col = composer_col.push(stars_row);
        }

        let submit_label = if self.feedback_sending {
            "Sending..."
        } else {
            "Send Feedback"
        };
        composer_col = composer_col
            .push(
                text_input("Subject (optional)", &self.feedback_subject)
                    .on_input(Message::FeedbackSubjectChanged)
                    .size(13)
                    .padding(10)
                    .width(Length::Fill),
            )
            .push(
                text_input(
                    "Describe your issue, idea, or review...",
                    &self.feedback_body,
                )
                .on_input(Message::FeedbackBodyChanged)
                .on_submit(Message::FeedbackSubmit)
                .size(13)
                .padding(10)
                .width(Length::Fill),
            )
            .push(
                row![
                    Space::with_width(Length::Fill),
                    button(
                        row![
                            icons::icon(icons::SEND, 14.0, Color::WHITE),
                            text(submit_label).size(13),
                        ]
                        .spacing(7)
                        .align_y(Vertical::Center),
                    )
                    .style(primary_button_style(c))
                    .padding([8, 16])
                    .on_press(Message::FeedbackSubmit),
                ]
                .align_y(Vertical::Center),
            );

        let composer_box = container(composer_col)
            .padding(14)
            .style(high_card_style(c))
            .width(Length::Fill);

        let mut section_col = column![header, composer_box].spacing(12);

        if self.feedback_cache.tickets.is_empty() {
            section_col = section_col.push(
                container(
                    text("No tickets yet. Submit feedback above to start a conversation.")
                        .size(12.5)
                        .color(c.text_muted),
                )
                .padding(12)
                .style(high_card_style(c))
                .width(Length::Fill),
            );
        } else {
            let mut tickets_list = column![].spacing(6);
            for t in &self.feedback_cache.tickets {
                let selected =
                    self.feedback_selected_ticket_id.as_deref() == Some(t.id.as_str());
                let status_color = match t.status {
                    TicketStatus::Replied => c.secondary,
                    TicketStatus::Closed => c.text_muted,
                    TicketStatus::Open => c.primary,
                };
                let title_text = if !t.subject.trim().is_empty() {
                    t.subject.clone()
                } else {
                    format!("{} · {}", t.category.label(), truncate_text(&t.last_message, 34))
                };
                tickets_list = tickets_list.push(
                    button(
                        column![
                            row![
                                rtext(title_text)
                                    .size(13.5)
                                    .color(if selected { c.primary } else { c.text }),
                                Space::with_width(Length::Fill),
                                text(t.status.label()).size(11.5).color(status_color),
                            ]
                            .align_y(Vertical::Center),
                            rtext(truncate_text(&t.last_message, 64))
                                .size(12)
                                .color(c.text_muted),
                        ]
                        .spacing(3),
                    )
                    .width(Length::Fill)
                    .padding([9, 11])
                    .style(nav_button_style(c, selected))
                    .on_press(Message::FeedbackOpenTicket(t.id.clone())),
                );
            }

            let tickets_box = container(
                column![
                    text(format!("My Tickets ({})", self.feedback_cache.tickets.len()))
                        .size(14.5)
                        .color(c.text),
                    scrollable(tickets_list).height(Length::Fixed(210.0)),
                ]
                .spacing(8),
            )
            .padding(14)
            .style(high_card_style(c))
            .width(Length::FillPortion(4));

            let mut thread_col = column![].spacing(8);
            if let Some(sel_id) = &self.feedback_selected_ticket_id {
                if let Some(ticket) = self
                    .feedback_cache
                    .tickets
                    .iter()
                    .find(|t| t.id == *sel_id)
                {
                    let mut msgs_col = column![].spacing(6);
                    let msgs = self
                        .feedback_cache
                        .messages
                        .get(sel_id)
                        .map(|v| v.as_slice())
                        .unwrap_or(&[]);
                    if msgs.is_empty() {
                        msgs_col = msgs_col.push(
                            text("Loading messages...")
                                .size(12)
                                .color(c.text_muted),
                        );
                    } else {
                        for m in msgs {
                            let is_admin = m.sender.eq_ignore_ascii_case("admin");
                            let sender_label = if is_admin { "Developer" } else { "You" };
                            let sender_color = if is_admin { c.secondary } else { c.primary };
                            msgs_col = msgs_col.push(
                                container(
                                    column![
                                        text(sender_label).size(11.5).color(sender_color),
                                        rtext(&m.body).size(13).color(c.text),
                                    ]
                                    .spacing(3),
                                )
                                .padding([8, 11])
                                .style(card_style(c))
                                .width(Length::Fill),
                            );
                        }
                    }

                    thread_col = thread_col.push(
                        row![
                            rtext(if ticket.subject.is_empty() {
                                ticket.category.label().to_string()
                            } else {
                                ticket.subject.clone()
                            })
                            .size(14.5)
                            .color(c.text),
                            Space::with_width(Length::Fill),
                            text(ticket.device_info.clone())
                                .size(11.5)
                                .color(c.text_muted),
                        ]
                        .align_y(Vertical::Center),
                    );
                    thread_col = thread_col.push(
                        scrollable(msgs_col).height(Length::Fixed(165.0)),
                    );

                    if ticket.status != TicketStatus::Closed {
                        thread_col = thread_col.push(
                            row![
                                text_input("Write a follow-up reply...", &self.feedback_reply_input)
                                    .on_input(Message::FeedbackReplyChanged)
                                    .on_submit(Message::FeedbackSendReply)
                                    .size(13)
                                    .padding(9)
                                    .width(Length::Fill),
                                button(
                                    row![
                                        icons::icon(icons::SEND, 13.5, Color::WHITE),
                                        text(if self.feedback_sending { "..." } else { "Reply" })
                                            .size(12.5),
                                    ]
                                    .spacing(5)
                                    .align_y(Vertical::Center),
                                )
                                .style(primary_button_style(c))
                                .padding([8, 13])
                                .on_press(Message::FeedbackSendReply),
                            ]
                            .spacing(8)
                            .align_y(Vertical::Center),
                        );
                    } else {
                        thread_col = thread_col.push(
                            text("This ticket is closed.")
                                .size(12)
                                .color(c.text_muted),
                        );
                    }
                }
            } else {
                thread_col = thread_col.push(
                    text("Select a ticket on the left to view replies.")
                        .size(12.5)
                        .color(c.text_muted),
                );
            }

            let thread_box = container(thread_col)
                .padding(14)
                .style(high_card_style(c))
                .width(Length::FillPortion(6));

            section_col = section_col.push(row![tickets_box, thread_box].spacing(12));
        }

        container(section_col)
            .padding(18)
            .style(card_style(c))
            .width(Length::Fill)
            .into()
    }

    fn view_playback_dock(&self) -> Element<'_, Message> {
        let c = colors_for(self.settings.theme);
        let track = self.snap.current_track.as_ref();
        let key = track.map(|t| t.video_id.as_str()).unwrap_or("");
        let palette = palette_for_track(key, self.settings.ambient_mode);

        let title = self
            .buffering_title
            .as_deref()
            .or_else(|| track.map(|t| t.title.as_str()))
            .unwrap_or("Nothing playing");
        let channel = if self.buffering_title.is_some() {
            "Preparing audio stream..."
        } else {
            track.map(|t| t.channel.as_str()).unwrap_or("")
        };
        let dur = self.snap.duration_ms.max(1) as f32;
        let pos = (self.snap.position_ms as f32).min(dur);
        let is_fav = track
            .map(|t| self.favourites_ids.contains(&t.video_id))
            .unwrap_or(false);

        let dock_cover = self.cover_box(
            track.and_then(|t| t.thumbnail_url.as_deref()),
            key,
            track.map(|t| t.blur_thumb).unwrap_or(false),
            48.0,
            12.0,
            palette,
        );

        let mut left_info = row![
            button(dock_cover)
                .style(card_button_style(c, 12.0))
                .padding(0)
                .on_press(Message::ToggleFullPlayer(true)),
            button(
                column![
                    rtext(title).size(13.5).color(Color::WHITE),
                    rtext(channel)
                        .size(12)
                        .color(Color::from_rgba(0.92, 0.89, 1.0, 0.72)),
                ]
                .spacing(2),
            )
            .style(card_button_style(c, 10.0))
            .padding([3, 6])
            .width(Length::Fill)
            .on_press(Message::ToggleFullPlayer(true)),
        ]
        .spacing(10)
        .align_y(Vertical::Center)
        .width(Length::FillPortion(2));

        if let Some(t) = track {
            left_info = left_info.push(
                button(icons::icon(
                    if is_fav { icons::HEART_FILLED } else { icons::HEART_OUTLINE },
                    15.0,
                    if is_fav { HEART_PINK } else { Color::from_rgba(1.0, 1.0, 1.0, 0.7) },
                ))
                .style(ghost_button_style(Color::WHITE, is_fav, HEART_PINK))
                .padding(6)
                .on_press(Message::ToggleTrackFavourite(t.clone())),
            );
        }

        let center_controls = column![
            row![
                button(icons::icon(
                    icons::SHUFFLE,
                    16.0,
                    if self.snap.shuffle { palette.c2 } else { Color::from_rgba(1.0, 1.0, 1.0, 0.78) }
                ))
                .style(ghost_button_style(Color::WHITE, self.snap.shuffle, palette.c2))
                .padding(6)
                .on_press(Message::ToggleShuffle),
                button(text("-5s").size(12))
                    .style(ghost_button_style(Color::from_rgba(1.0, 1.0, 1.0, 0.8), false, palette.c2))
                    .padding([4, 7])
                    .on_press(Message::SeekRelative(-5000)),
                button(icons::icon(icons::PREV, 16.0, Color::WHITE))
                    .style(ghost_button_style(Color::WHITE, false, palette.c2))
                    .padding(6)
                    .on_press(Message::PrevTrack),
                button(if self.resolving_track_id.is_some() || self.snap.is_seeking {
                    spinner_icon(
                        self.spinner_phase,
                        18.0,
                        Color::from_rgb(0.086, 0.039, 0.212),
                    )
                } else {
                    icons::icon(
                        if self.snap.is_playing { icons::PAUSE } else { icons::PLAY },
                        18.0,
                        Color::from_rgb(0.086, 0.039, 0.212),
                    )
                    .into()
                })
                .style(circle_play_style(palette))
                .padding(10)
                .on_press(Message::TogglePlayPause),
                button(icons::icon(icons::NEXT, 16.0, Color::WHITE))
                    .style(ghost_button_style(Color::WHITE, false, palette.c2))
                    .padding(6)
                    .on_press(Message::NextTrack),
                button(text("+5s").size(12))
                    .style(ghost_button_style(Color::from_rgba(1.0, 1.0, 1.0, 0.8), false, palette.c2))
                    .padding([4, 7])
                    .on_press(Message::SeekRelative(5000)),
                self.repeat_button(palette),
            ]
            .spacing(6)
            .align_y(Vertical::Center),
            row![
                text(format_ms(self.snap.position_ms))
                    .size(11.5)
                    .color(Color::from_rgba(0.92, 0.89, 1.0, 0.72)),
                smooth_slider_view(
                    0.0,
                    dur,
                    pos,
                    Length::Fill,
                    palette.c1,
                    with_alpha(palette.c3, 0.24),
                    Color::WHITE,
                    Message::SeekPreview,
                    Some(Box::new(Message::SeekCommit)),
                ),
                text(format_ms(self.snap.duration_ms))
                    .size(11.5)
                    .color(Color::from_rgba(0.92, 0.89, 1.0, 0.72)),
            ]
            .spacing(10)
            .align_y(Vertical::Center),
        ]
        .spacing(4)
        .align_x(iced::Alignment::Center)
        .width(Length::FillPortion(3));

        let right_controls = row![
            button(text(format_speed(self.snap.speed)).size(12))
                .style(ghost_button_style(Color::WHITE, false, palette.c2))
                .padding([5, 8])
                .on_press(Message::CycleSpeed),
            icons::icon(icons::VOLUME, 15.0, Color::from_rgba(1.0, 1.0, 1.0, 0.75)),
            smooth_slider_view(
                0.0,
                1.0,
                self.snap.volume,
                Length::Fixed(78.0),
                palette.c2,
                with_alpha(palette.c3, 0.24),
                Color::WHITE,
                Message::SetVolume,
                None,
            ),
            button(icons::icon(icons::EXPAND, 15.0, palette.c2))
                .style(ghost_button_style(palette.c2, false, palette.c3))
                .padding(7)
                .on_press(Message::ToggleFullPlayer(true)),
        ]
        .spacing(6)
        .align_y(Vertical::Center)
        .width(Length::FillPortion(2));

        let bar = container(
            row![left_info, center_controls, right_controls]
                .spacing(16)
                .align_y(Vertical::Center),
        )
        .padding([10, 18])
        .style(playback_bar_style(palette))
        .width(Length::Fill);

        container(bar).padding(Padding::from([6, 16])).into()
    }

    fn view_full_player(&self, c: PlaitColors) -> Element<'_, Message> {
        let track = self.snap.current_track.as_ref();
        let key = track.map(|t| t.video_id.as_str()).unwrap_or("");
        let palette = palette_for_track(key, self.settings.ambient_mode);

        let title = self
            .buffering_title
            .as_deref()
            .or_else(|| track.map(|t| t.title.as_str()))
            .unwrap_or("Nothing playing");
        let channel = if self.buffering_title.is_some() {
            "Preparing audio stream..."
        } else {
            track.map(|t| t.channel.as_str()).unwrap_or("")
        };
        let dur = self.snap.duration_ms.max(1) as f32;
        let pos = (self.snap.position_ms as f32).min(dur);
        let progress = (pos / dur).clamp(0.0, 1.0);
        let is_blurred = track.map(|t| t.blur_thumb).unwrap_or(false);

        let cover_art = self.cover_box(
            track.and_then(|t| t.thumbnail_url.as_deref()),
            key,
            is_blurred,
            210.0,
            24.0,
            palette,
        );

        let cover_header: Element<'_, Message> = if let Some(t) = track {
            column![
                container(
                    button(
                        row![
                            icons::icon(
                                icons::BLUR_EYE,
                                14.0,
                                if is_blurred { c.primary } else { c.text },
                            ),
                            text(if is_blurred {
                                "Cover Blurred · Click to Unblur"
                            } else {
                                "Blur Cover"
                            })
                            .size(12.5),
                        ]
                        .spacing(6)
                        .align_y(Vertical::Center),
                    )
                    .style(toggle_pill_style(c, is_blurred))
                    .padding([6, 15])
                    .on_press(Message::ToggleTrackBlur(t.video_id.clone(), !is_blurred)),
                )
                .center_x(Length::Fill),
                cover_art,
            ]
            .spacing(10)
            .align_x(iced::Alignment::Center)
            .into()
        } else {
            cover_art
        };

        let waveform = waveform_view(
            WaveformCanvas {
                bars: self.snap.waveform,
                progress,
                duration_ms: self.snap.duration_ms,
                keyframe: Some(self.kf_draft.clone()),
                palette,
                is_playing: self.snap.is_playing,
            },
            106.0,
        );

        let start_label = self
            .kf_draft
            .start_ms
            .map(|ms| format_ms(ms.max(0) as u64))
            .unwrap_or_else(|| "Unset".to_string());
        let stop_label = self
            .kf_draft
            .stop_ms
            .map(|ms| format_ms(ms.max(0) as u64))
            .unwrap_or_else(|| "Unset".to_string());

        let left_stage = column![
            cover_header,
            rtext(title).size(22).color(Color::WHITE),
            rtext(channel).size(14).color(palette.c3),
            container(waveform).width(Length::Fill),
            row![
                text(format_ms(self.snap.position_ms)).size(12),
                smooth_slider_view(
                    0.0,
                    dur,
                    pos,
                    Length::Fill,
                    palette.c1,
                    with_alpha(palette.c3, 0.24),
                    Color::WHITE,
                    Message::SeekPreview,
                    Some(Box::new(Message::SeekCommit)),
                ),
                text(format_ms(self.snap.duration_ms)).size(12),
            ]
            .spacing(12)
            .align_y(Vertical::Center),
            row![
                button(text("-5s").size(12.5))
                    .style(ghost_button_style(Color::WHITE, false, palette.c2))
                    .padding([6, 10])
                    .on_press(Message::SeekRelative(-5000)),
                button(icons::icon(icons::PREV, 18.0, Color::WHITE))
                    .style(ghost_button_style(Color::WHITE, false, palette.c2))
                    .padding(8)
                    .on_press(Message::PrevTrack),
                button(if self.resolving_track_id.is_some() || self.snap.is_seeking {
                    spinner_icon(
                        self.spinner_phase,
                        22.0,
                        Color::from_rgb(0.086, 0.039, 0.212),
                    )
                } else {
                    icons::icon(
                        if self.snap.is_playing { icons::PAUSE } else { icons::PLAY },
                        22.0,
                        Color::from_rgb(0.086, 0.039, 0.212),
                    )
                    .into()
                })
                .style(circle_play_style(palette))
                .padding(14)
                .on_press(Message::TogglePlayPause),
                button(icons::icon(icons::NEXT, 18.0, Color::WHITE))
                    .style(ghost_button_style(Color::WHITE, false, palette.c2))
                    .padding(8)
                    .on_press(Message::NextTrack),
                button(text("+5s").size(12.5))
                    .style(ghost_button_style(Color::WHITE, false, palette.c2))
                    .padding([6, 10])
                    .on_press(Message::SeekRelative(5000)),
                self.repeat_button(palette),
                button(text(format_speed(self.snap.speed)).size(12.5))
                    .style(ghost_button_style(Color::WHITE, false, palette.c2))
                    .padding([6, 10])
                    .on_press(Message::CycleSpeed),
            ]
            .spacing(10)
            .align_y(Vertical::Center),
        ]
        .spacing(12)
        .align_x(iced::Alignment::Center);

        let kf_panel = container(
            column![
                text("Track Keyframes & Fades")
                    .size(15)
                    .color(if c.is_dark { palette.c3 } else { c.text }),
                row![
                    text(format!("Start: {start_label}"))
                        .size(13)
                        .color(KEYFRAME_START)
                        .width(Length::Fixed(110.0)),
                    button(text("Set @ Now").size(12))
                        .style(pill_button_style(c, false))
                        .padding([5, 11])
                        .on_press(Message::KfSetStartToCurrent),
                    button(text("Clear").size(12))
                        .style(pill_button_style(c, false))
                        .padding([5, 11])
                        .on_press(Message::KfClearStart),
                    toggler(self.kf_draft.start_fade_enabled)
                        .label("Fade In")
                        .on_toggle(Message::KfToggleStartFade),
                ]
                .spacing(8)
                .align_y(Vertical::Center),
                row![
                    text(format!("Stop: {stop_label}"))
                        .size(13)
                        .color(KEYFRAME_STOP)
                        .width(Length::Fixed(110.0)),
                    button(text("Set @ Now").size(12))
                        .style(pill_button_style(c, false))
                        .padding([5, 11])
                        .on_press(Message::KfSetStopToCurrent),
                    button(text("Clear").size(12))
                        .style(pill_button_style(c, false))
                        .padding([5, 11])
                        .on_press(Message::KfClearStop),
                    toggler(self.kf_draft.stop_fade_enabled)
                        .label("Fade Out")
                        .on_toggle(Message::KfToggleStopFade),
                ]
                .spacing(8)
                .align_y(Vertical::Center),
                row![
                    button(text("Save Keyframes").size(12.5))
                        .style(pill_button_style(c, true))
                        .padding([7, 15])
                        .on_press(Message::KfSave),
                    button(text("Reset").size(12.5))
                        .style(pill_button_style(c, false))
                        .padding([7, 15])
                        .on_press(Message::KfClearAll),
                ]
                .spacing(8),
            ]
            .spacing(10),
        )
        .padding(16)
        .style(high_card_style(c))
        .width(Length::Fill);

        let mut queue_col = column![text("Up Next")
            .size(14)
            .color(if c.is_dark { palette.c3 } else { c.text })]
        .spacing(6);
        for (idx, r) in self.rows.iter().enumerate().filter(|(_, r)| !r.is_hidden).take(12) {
            let active = track.map(|t| t.id == r.track.id).unwrap_or(false);
            queue_col = queue_col.push(
                button(
                    row![
                        rtext(&r.track.title)
                            .size(13)
                            .color(if active {
                                if c.is_dark { palette.c2 } else { c.primary }
                            } else {
                                c.text
                            })
                            .width(Length::Fill),
                        text(format_secs(r.track.duration_seconds))
                            .size(12)
                            .color(if c.is_dark { palette.c3 } else { c.text_muted }),
                    ]
                    .align_y(Vertical::Center),
                )
                .style(nav_button_style(c, active))
                .padding([6, 10])
                .width(Length::Fill)
                .on_press(Message::PlayTrackAt(idx)),
            );
        }

        let right_side = column![
            kf_panel,
            container(scrollable(queue_col).height(Length::Fill))
                .padding(16)
                .style(high_card_style(c))
                .width(Length::Fill)
                .height(Length::Fill),
        ]
        .spacing(14)
        .height(Length::Fill);

        let mut full_col = column![
            row![
                button(
                    row![
                        icons::icon(icons::CHEVRON_DOWN, 16.0, c.text),
                        text("Back").size(13),
                    ]
                    .spacing(6)
                    .align_y(Vertical::Center),
                )
                .style(pill_button_style(c, false))
                .padding([6, 14])
                .on_press(Message::ToggleFullPlayer(false)),
                Space::with_width(Length::Fill),
                text("AURORA BOREALIS PLAYER").size(12).color(palette.c2),
            ]
            .align_y(Vertical::Center),
            Space::with_height(10),
            row![
                container(left_stage)
                    .width(Length::FillPortion(6))
                    .padding(Padding::from([0, 20])),
                container(right_side).width(Length::FillPortion(4)),
            ]
            .spacing(22)
            .height(Length::Fill),
        ]
        .spacing(8);

        if let Some(banner) = self.view_banner(c) {
            full_col = full_col.push(banner);
        }

        container(full_col)
            .padding(24)
            .style(full_player_style(palette))
            .width(Length::Fill)
            .height(Length::Fill)
            .into()
    }

    // ── Thumbnail & DB helpers ─────────────────────────────────────────────────

    fn repeat_button(&self, palette: AuroraPalette) -> Element<'_, Message> {
        let active = self.snap.repeat_mode != RepeatMode::Off;
        let color = if active {
            palette.c2
        } else {
            Color::from_rgba(1.0, 1.0, 1.0, 0.75)
        };
        let mut content = row![icons::icon(icons::REPEAT, 15.0, color)]
            .spacing(3)
            .align_y(Vertical::Center);
        if self.snap.repeat_mode == RepeatMode::One {
            content = content.push(text("1").size(11).color(palette.c2));
        }
        button(content)
            .style(ghost_button_style(Color::WHITE, active, palette.c2))
            .padding([5, 7])
            .on_press(Message::CycleRepeat)
            .into()
    }

    fn thumb_key(&self, key: &str, blur: bool) -> String {
        if blur && self.settings.blur_percent > 0 {
            format!("{key}_b{}", self.settings.blur_percent)
        } else {
            key.to_string()
        }
    }

    fn playlist_cover_box(
        &self,
        summary: Option<&PlaylistSummary>,
        fallback_track: Option<&Track>,
        size: f32,
        radius: f32,
        palette: AuroraPalette,
    ) -> Element<'_, Message> {
        if let Some(sum) = summary {
            if let Some(uri) = sum.playlist.custom_cover_uri.as_deref() {
                if let Some(vid) = uri.strip_prefix("track:") {
                    return self.cover_box(None, vid, false, size, radius, palette);
                }
                if let Some(handle) = self.custom_cover_handles.get(&sum.playlist.playlist_id) {
                    return container(
                        img_widget(handle.clone())
                            .width(Length::Fixed(size))
                            .height(Length::Fixed(size))
                            .content_fit(ContentFit::Cover),
                    )
                    .width(Length::Fixed(size))
                    .height(Length::Fixed(size))
                    .into();
                }
            }
        }
        if let Some(track) = fallback_track {
            return self.cover_box(
                track.thumbnail_url.as_deref(),
                &track.video_id,
                track.blur_thumb,
                size,
                radius,
                palette,
            );
        }
        if let Some(sum) = summary {
            return self.cover_box(
                sum.cover_url.as_deref(),
                &sum.playlist.playlist_id,
                false,
                size,
                radius,
                palette,
            );
        }
        self.cover_box(None, "pl", false, size, radius, palette)
    }

    fn cover_box(
        &self,
        _thumb_url: Option<&str>,
        key: &str,
        blur: bool,
        size: f32,
        radius: f32,
        palette: AuroraPalette,
    ) -> Element<'_, Message> {
        let tkey = self.thumb_key(key, blur);
        if let Some(path) = self.thumb_paths.get(&tkey) {
            if path.is_file() {
                return container(
                    img_widget(img_widget::Handle::from_path(path))
                        .width(Length::Fixed(size))
                        .height(Length::Fixed(size))
                        .content_fit(ContentFit::Cover),
                )
                .width(Length::Fixed(size))
                .height(Length::Fixed(size))
                .into();
            }
        }
        container(icons::icon(icons::MUSIC_NOTE, size * 0.45, Color::WHITE))
            .width(Length::Fixed(size))
            .height(Length::Fixed(size))
            .center_x(Length::Fixed(size))
            .center_y(Length::Fixed(size))
            .style(cover_box_style(palette, radius))
            .into()
    }

    fn trigger_remote_search(&mut self) -> Task<Message> {
        let query = self.remote_query.trim().to_string();
        if query.is_empty() {
            return Task::none();
        }
        self.search_seq = self.search_seq.wrapping_add(1);
        let seq = self.search_seq;
        self.searching = true;
        self.last_searched_query = query.clone();
        self.last_searched_filters = self.search_filters;
        let ytdlp = YtDlpSource {
            custom_binary: self.settings.yt_dlp_path.clone(),
        };
        let want_yt = self.search_filters.matches_source(SourceKind::YouTube);
        let want_sc = self.search_filters.matches_source(SourceKind::SoundCloud);
        let channels_only =
            self.search_filters.show_channels() && !self.search_filters.show_tracks();
        let tracks_only =
            self.search_filters.show_tracks() && !self.search_filters.show_channels();

        Task::perform(
            async move {
                let mut combined = RemoteSearchResponse::default();
                let mut last_err: Option<String> = None;

                let yt_fut = async {
                    if !want_yt {
                        return Ok(RemoteSearchResponse::default());
                    }
                    match innertube::search_youtube(&query, channels_only, tracks_only).await {
                        Ok(resp) => Ok(resp),
                        Err(e) => {
                            if let Ok(tracks) =
                                ytdlp.search(&query, Some(SourceKind::YouTube), 12).await
                            {
                                Ok(RemoteSearchResponse {
                                    channels: Vec::new(),
                                    tracks,
                                })
                            } else {
                                Err(e.to_string())
                            }
                        }
                    }
                };

                let sc_fut = async {
                    if !want_sc {
                        return Ok(Vec::new());
                    }
                    ytdlp
                        .search(&query, Some(SourceKind::SoundCloud), 10)
                        .await
                        .map_err(|e| e.to_string())
                };

                let (yt_res, sc_res) = tokio::join!(yt_fut, sc_fut);
                match yt_res {
                    Ok(yt) => {
                        combined.channels.extend(yt.channels);
                        combined.tracks.extend(yt.tracks);
                    }
                    Err(e) => last_err = Some(e),
                }
                match sc_res {
                    Ok(sc) => combined.tracks.extend(sc),
                    Err(e) => {
                        if last_err.is_none() {
                            last_err = Some(e);
                        }
                    }
                }

                let res = if combined.channels.is_empty() && combined.tracks.is_empty() {
                    if let Some(err) = last_err {
                        Err(err)
                    } else {
                        Ok(combined)
                    }
                } else {
                    Ok(combined)
                };
                (seq, res)
            },
            |(seq, res)| Message::RemoteSearchFinished(seq, res),
        )
    }

    fn queue_visible_thumbs(&mut self) -> Task<Message> {
        let mut tasks = Vec::new();
        let blur_pct = self.settings.blur_percent;
        let mut candidates: Vec<(String, String, bool)> = Vec::new();

        // Sidebar playlist covers & custom track cover references
        for summary in &self.playlists {
            if let Some(uri) = summary.playlist.custom_cover_uri.as_deref() {
                if let Some(vid) = uri.strip_prefix("track:") {
                    let row_url = self
                        .rows
                        .iter()
                        .find(|r| r.track.video_id == vid)
                        .and_then(|r| r.track.thumbnail_url.as_deref());
                    if let Some(url) = resolve_thumb_url(vid, row_url) {
                        candidates.push((vid.to_string(), url, false));
                    }
                    continue;
                }
            }
            if let Some(url) = &summary.cover_url {
                if url.starts_with("http") {
                    candidates.push((summary.playlist.playlist_id.clone(), url.clone(), false));
                }
            }
        }

        // Active playing track cover
        if let Some(cur) = &self.snap.current_track {
            if let Some(url) = resolve_thumb_url(&cur.video_id, cur.thumbnail_url.as_deref()) {
                candidates.push((cur.video_id.clone(), url, cur.blur_thumb));
            }
        }

        // All playlist track rows
        for r in &self.rows {
            if let Some(url) = resolve_thumb_url(&r.track.video_id, r.track.thumbnail_url.as_deref())
            {
                candidates.push((r.track.video_id.clone(), url, r.track.blur_thumb));
            }
        }

        // Search results, channel avatars, preview videos, & followed creator avatars
        for ch in self
            .remote_channels
            .iter()
            .chain(self.active_channel.iter())
        {
            if let Some(av) = ch.avatar_url.as_deref().filter(|u| u.starts_with("http")) {
                candidates.push((format!("ch_{}", ch.channel_id), av.to_string(), false));
            }
            for pv in &ch.preview_videos {
                if let Some(url) = resolve_thumb_url(&pv.video_id, pv.thumbnail_url.as_deref()) {
                    candidates.push((pv.video_id.clone(), url, false));
                }
            }
        }
        for f in &self.followed {
            if f.avatar_url.starts_with("http") {
                candidates.push((format!("favatar_{}", f.id), f.avatar_url.clone(), false));
            }
        }
        for item in self.remote_results.iter().chain(self.channel_videos.iter()) {
            if let Some(url) = resolve_thumb_url(&item.video_id, item.thumbnail_url.as_deref()) {
                candidates.push((item.video_id.clone(), url, false));
            }
        }

        let now = Instant::now();
        for (vid, url, blur) in candidates {
            let tkey = self.thumb_key(&vid, blur);
            if self.thumb_paths.contains_key(&tkey)
                || self.thumb_inflight.contains(&tkey)
                || is_thumb_in_cooldown(&self.thumb_failed_at, &tkey, now, THUMB_RETRY_COOLDOWN)
            {
                continue;
            }
            let cached_file = if blur && blur_pct > 0 {
                self.thumb_cache.blurred_path(&vid, blur_pct)
            } else {
                self.thumb_cache.cropped_path(&vid)
            };
            if cached_file.is_file() {
                self.thumb_paths.insert(tkey, cached_file);
                continue;
            }
            self.thumb_inflight.insert(tkey.clone());
            let cache = self.thumb_cache.clone();
            tasks.push(Task::perform(
                async move {
                    let res = download_and_prepare_thumb(cache, url, vid, blur, blur_pct).await;
                    (tkey, res)
                },
                |(k, opt)| match opt {
                    Some(p) => Message::ThumbReady(k, p),
                    None => Message::ThumbFailed(k),
                },
            ));
        }

        if tasks.is_empty() {
            Task::none()
        } else {
            Task::batch(tasks)
        }
    }

    fn sync_snapshot(&mut self) -> Task<Message> {
        let now = Instant::now();
        self.snap = self.audio.snapshot();
        self.snap.position_ms = resolve_seek_position_ms(
            self.snap.position_ms,
            self.snap.is_seeking,
            self.seek_preview_ms,
            &mut self.seek_target_ms,
            &mut self.seek_snap_hold_until,
            now,
        );
        if let Some(cur) = &mut self.snap.current_track {
            cur.blur_thumb = self.blurred_video_ids.contains(&cur.video_id);
        }

        let cur_id = self.snap.current_track.as_ref().map(|t| t.video_id.clone());
        if cur_id != self.last_track_id {
            self.last_track_id = cur_id.clone();
            self.extensions
                .dispatch(&AppEvent::TrackChanged { video_id: cur_id });
            self.load_keyframe_draft_for_current();
        }
        if self.snap.is_playing != self.last_is_playing {
            self.last_is_playing = self.snap.is_playing;
            self.extensions.dispatch(&AppEvent::PlaybackStateChanged {
                is_playing: self.snap.is_playing,
            });
        }

        let now = Instant::now();
        let skip_handed_off = should_skip_handed_off_resolve(
            &mut self.handed_off_resolve,
            self.snap.needs_resolve.as_ref().map(|t| t.id),
            now,
        );

        if let Some((stale_id, started)) = self.pending_nav_guard {
            let cleared = self
                .snap
                .needs_resolve
                .as_ref()
                .is_none_or(|t| t.id != stale_id)
                && self
                    .snap
                    .current_track
                    .as_ref()
                    .is_none_or(|t| t.id != stale_id);
            if cleared || !is_nav_guard_active(Some((stale_id, started)), now) {
                self.pending_nav_guard = None;
            } else {
                return Task::none();
            }
        }

        if !self.buffering_cancelled && !skip_handed_off {
            if let Some(track) = self.snap.needs_resolve.clone() {
                if self.resolving_track_id != Some(track.id) {
                    return self.resolve_cloud_track(track, true);
                }
            }
        }
        Task::none()
    }

    fn load_keyframe_draft_for_current(&mut self) {
        if let Some(track) = &self.snap.current_track {
            if track.id <= 0 {
                self.kf_draft = TrackKeyframe {
                    track_id: track.id,
                    ..TrackKeyframe::default()
                };
                return;
            }
            self.kf_draft = self
                .db
                .as_ref()
                .and_then(|db| db.get_keyframe(track.id).ok().flatten())
                .unwrap_or(TrackKeyframe {
                    track_id: track.id,
                    ..TrackKeyframe::default()
                });
        }
    }

    fn ensure_favourites_playlist(&self) {
        let Some(db) = &self.db else {
            return;
        };
        if db.get_playlist(FAVOURITES_PLAYLIST_ID).ok().flatten().is_none() {
            let now = now_ms();
            let _ = db.upsert_playlist(&Playlist {
                playlist_id: FAVOURITES_PLAYLIST_ID.to_string(),
                title: "Favourites".to_string(),
                source_url: String::new(),
                last_synced_at: now,
                sort_order: 0,
                custom_cover_uri: None,
            });
            let _ = db.create_preset(FAVOURITES_PLAYLIST_ID, DEFAULT_PRESET_NAME, now);
        }
    }

    fn ensure_writable_playlist(&mut self) -> String {
        if let Some(pid) = &self.selected_playlist_id {
            return pid.clone();
        }
        self.ensure_favourites_playlist();
        FAVOURITES_PLAYLIST_ID.to_string()
    }

    fn insert_tracks_into_playlist(&mut self, pid: &str, tracks: Vec<Track>) -> usize {
        let Some(db) = &mut self.db else {
            return 0;
        };
        let mut added = 0;
        let presets = db.list_presets(pid).unwrap_or_default();
        let preset_id = if let Some(first) = presets.first() {
            first.preset_id
        } else {
            db.create_preset(pid, DEFAULT_PRESET_NAME, now_ms())
                .unwrap_or(0)
        };
        let mut entries: Vec<(i64, bool)> = db
            .get_preset_rows(preset_id)
            .unwrap_or_default()
            .into_iter()
            .map(|r| (r.track.id, r.is_hidden))
            .collect();

        for t in tracks {
            if let Ok(tid) = db.upsert_track(&t) {
                added += 1;
                if !entries.iter().any(|(id, _)| *id == tid) {
                    entries.push((tid, false));
                }
            }
        }
        if preset_id > 0 {
            let _ = db.set_preset_tracks(preset_id, &entries);
        }
        added
    }

    fn reload_library(&mut self) {
        let Some(db) = &self.db else {
            self.playlists.clear();
            self.presets.clear();
            self.rows.clear();
            self.favourites_ids.clear();
            return;
        };
        self.playlists = db.list_playlist_summaries().unwrap_or_default();
        let mut blurred = HashSet::new();
        for summary in &self.playlists {
            let pid = &summary.playlist.playlist_id;
            if let Ok(tracks) = db.get_tracks(pid) {
                for t in tracks {
                    if t.blur_thumb {
                        blurred.insert(t.video_id);
                    }
                }
            }
            if let Some(uri) = summary.playlist.custom_cover_uri.as_deref() {
                if !uri.starts_with("track:")
                    && !uri.starts_with("http")
                    && !self.custom_cover_handles.contains_key(pid)
                {
                    let p = Path::new(uri);
                    if p.is_file() {
                        if let Ok(bytes) = std::fs::read(p) {
                            self.custom_cover_handles
                                .insert(pid.clone(), img_widget::Handle::from_bytes(bytes));
                        }
                    }
                }
            }
        }
        for (vid, (blur, _)) in &self.pending_blur_writes {
            if *blur {
                blurred.insert(vid.clone());
            } else {
                blurred.remove(vid);
            }
        }
        if let Some(cur) = &self.snap.current_track {
            if cur.playlist_id == "search_preview" && self.blurred_video_ids.contains(&cur.video_id)
            {
                blurred.insert(cur.video_id.clone());
            }
        }
        self.blurred_video_ids = blurred;
        if let Some(cur) = &mut self.snap.current_track {
            cur.blur_thumb = self.blurred_video_ids.contains(&cur.video_id);
        }

        self.favourites_ids = db
            .get_tracks(FAVOURITES_PLAYLIST_ID)
            .unwrap_or_default()
            .into_iter()
            .map(|t| t.video_id)
            .collect();
        if self.selected_playlist_id.is_none() {
            self.selected_playlist_id = self
                .playlists
                .first()
                .map(|p| p.playlist.playlist_id.clone());
        }
        self.reload_selected_playlist();
    }

    fn reload_selected_playlist(&mut self) {
        let Some(pid) = &self.selected_playlist_id else {
            self.presets.clear();
            self.rows.clear();
            return;
        };
        let Some(db) = &self.db else {
            self.presets.clear();
            self.rows.clear();
            return;
        };
        self.presets = db.list_presets(pid).unwrap_or_default();
        if self.selected_preset_id.is_none()
            || !self
                .presets
                .iter()
                .any(|p| Some(p.preset_id) == self.selected_preset_id)
        {
            self.selected_preset_id = self.presets.first().map(|p| p.preset_id);
        }
        self.reload_preset_rows();
    }

    fn reload_preset_rows(&mut self) {
        if let (Some(preset_id), Some(db)) = (self.selected_preset_id, &self.db) {
            self.rows = db.get_preset_rows(preset_id).unwrap_or_default();
            for r in &mut self.rows {
                if let Some((blur, _)) = self.pending_blur_writes.get(&r.track.video_id) {
                    r.track.blur_thumb = *blur;
                }
            }
        } else {
            self.rows.clear();
        }
    }

    fn reload_following(&mut self) {
        self.followed = self
            .db
            .as_ref()
            .and_then(|db| db.list_followed_creators().ok())
            .unwrap_or_default();
    }

    fn refresh_ytdlp_available(&mut self) {
        self.ytdlp_available =
            YtDlpSource::detect_binary(self.settings.yt_dlp_path.as_deref()).is_some();
    }

    fn has_pending_debounces(&self) -> bool {
        self.volume_save_due.is_some()
            || self.blur_commit_due.is_some()
            || !self.pending_blur_writes.is_empty()
    }

    fn flush_all_pending_blur_writes(&mut self) {
        if self.pending_blur_writes.is_empty() {
            return;
        }
        let entries: Vec<(String, bool)> = self
            .pending_blur_writes
            .drain()
            .map(|(vid, (blur, _))| (vid, blur))
            .collect();
        if let Some(db) = &self.db {
            for (vid, blur) in entries {
                let _ = db.set_blur_by_video_id(&vid, blur);
            }
        }
    }

    fn flush_due_debounces(&mut self) -> Task<Message> {
        let now = Instant::now();

        if self.volume_save_due.is_some_and(|due| now >= due) {
            self.volume_save_due = None;
            self.save_settings();
        }

        if !self.pending_blur_writes.is_empty() {
            let due_keys: Vec<String> = self
                .pending_blur_writes
                .iter()
                .filter_map(|(k, (_, due))| if now >= *due { Some(k.clone()) } else { None })
                .collect();
            for k in due_keys {
                if let Some((blur, _)) = self.pending_blur_writes.remove(&k) {
                    if let Some(db) = &self.db {
                        let _ = db.set_blur_by_video_id(&k, blur);
                    }
                }
            }
        }

        if self.blur_commit_due.is_some_and(|due| now >= due) {
            self.blur_commit_due = None;
            self.save_settings();
            self.thumb_cache
                .prune_old_blur_variants(self.settings.blur_percent);
            return self.queue_visible_thumbs();
        }

        Task::none()
    }

    fn clear_active_channel(&mut self) {
        clear_channel_state(
            &mut self.channel_seq,
            &mut self.channel_loading,
            &mut self.active_channel,
            &mut self.channel_videos,
            &mut self.channel_continuation,
        );
    }

    fn navigate_queue(&mut self, cmd: AudioCommand) {
        let prev_track_id = self
            .snap
            .needs_resolve
            .as_ref()
            .map(|t| t.id)
            .or(self.resolving_track_id)
            .or_else(|| self.snap.current_track.as_ref().map(|t| t.id));
        self.pending_nav_guard = prev_track_id.map(|id| (id, Instant::now()));
        self.handed_off_resolve = None;
        self.seek_preview_ms = None;
        self.seek_target_ms = None;
        self.seek_snap_hold_until = None;
        self.status_banner = None;
        self.buffering_cancelled = false;
        self.resolve_seq = self.resolve_seq.wrapping_add(1);
        self.resolving_track_id = None;
        self.buffering_title = None;
        self.snap.needs_resolve = None;
        self.audio.send(AudioCommand::ClearNeedsResolve);
        self.audio.send(cmd);
    }

    fn save_settings(&self) {
        let _ = SettingsStore::save(&self.settings_path, &self.settings);
    }

    fn db_path_for_async(&self) -> PathBuf {
        self.settings_path
            .parent()
            .unwrap_or_else(|| Path::new("."))
            .join("plait.db")
    }
}

impl Drop for PlaitApp {
    fn drop(&mut self) {
        self.flush_all_pending_blur_writes();
        let has_pending_settings =
            self.volume_save_due.is_some() || self.blur_commit_due.is_some();
        self.volume_save_due = None;
        self.blur_commit_due = None;
        if has_pending_settings {
            self.save_settings();
        }
    }
}

fn should_skip_handed_off_resolve(
    handed_off: &mut Option<(i64, Instant)>,
    needs_resolve_id: Option<i64>,
    now: Instant,
) -> bool {
    let Some((handed_id, handed_at)) = *handed_off else {
        return false;
    };
    if needs_resolve_id != Some(handed_id)
        || now.saturating_duration_since(handed_at)
            >= Duration::from_millis(RESOLVE_HANDOFF_GUARD_MS)
    {
        *handed_off = None;
        return false;
    }
    true
}

fn is_nav_guard_active(guard: Option<(i64, Instant)>, now: Instant) -> bool {
    guard.is_some_and(|(_, started)| {
        now.saturating_duration_since(started) < Duration::from_millis(NAV_GUARD_MS)
    })
}

fn clear_channel_state(
    channel_seq: &mut u64,
    channel_loading: &mut bool,
    active_channel: &mut Option<RemoteChannelInfo>,
    channel_videos: &mut Vec<RemoteTrackInfo>,
    channel_continuation: &mut Option<String>,
) {
    *channel_seq = channel_seq.wrapping_add(1);
    *channel_loading = false;
    *active_channel = None;
    channel_videos.clear();
    *channel_continuation = None;
}

fn is_network_or_fatal_resolve_error(err: &str) -> bool {
    let lower = err.to_ascii_lowercase();
    lower.contains("network/offline")
        || lower.contains("getaddrinfo")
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
        || lower.contains("dns")
        || lower.contains("yt-dlp was not found")
        || lower.contains("unsupported source url")
}

fn is_thumb_in_cooldown(
    failed_at: &HashMap<String, Instant>,
    key: &str,
    now: Instant,
    cooldown: Duration,
) -> bool {
    failed_at
        .get(key)
        .is_some_and(|at| now.saturating_duration_since(*at) < cooldown)
}

fn should_requery_on_filter_change(
    last_query: &str,
    cur_query: &str,
    last_filters: SearchFilters,
    new_filters: SearchFilters,
    has_results: bool,
) -> bool {
    if cur_query.trim().is_empty() {
        return false;
    }
    if !has_results || cur_query.trim() != last_query.trim() {
        return true;
    }
    let needs_yt = new_filters.matches_source(SourceKind::YouTube)
        && !last_filters.matches_source(SourceKind::YouTube);
    let needs_sc = new_filters.matches_source(SourceKind::SoundCloud)
        && !last_filters.matches_source(SourceKind::SoundCloud);
    let needs_ch = new_filters.show_channels() && !last_filters.show_channels();
    let needs_tr = new_filters.show_tracks() && !last_filters.show_tracks();
    needs_yt || needs_sc || needs_ch || needs_tr
}

fn row_matches_library_view(
    row: &PresetTrackRow,
    show_hidden: bool,
    omni_query: &str,
) -> bool {
    if row.is_hidden && !show_hidden {
        return false;
    }
    let q = if looks_like_url(omni_query) {
        String::new()
    } else {
        omni_query.trim().to_ascii_lowercase()
    };
    if !q.is_empty()
        && !row.track.title.to_ascii_lowercase().contains(&q)
        && !row.track.channel.to_ascii_lowercase().contains(&q)
    {
        return false;
    }
    true
}

fn compute_preset_move_target(
    rows: &[PresetTrackRow],
    idx: usize,
    delta: isize,
    show_hidden: bool,
    omni_query: &str,
) -> Option<usize> {
    if delta == 0 || idx >= rows.len() {
        return None;
    }
    let steps = delta.unsigned_abs();
    if delta < 0 {
        (0..idx)
            .rev()
            .filter(|&i| row_matches_library_view(&rows[i], show_hidden, omni_query))
            .nth(steps - 1)
    } else {
        ((idx + 1)..rows.len())
            .filter(|&i| row_matches_library_view(&rows[i], show_hidden, omni_query))
            .nth(steps - 1)
    }
}

fn merge_preset_entries_preserving_order(
    existing_rows: &[PresetTrackRow],
    fetched_track_ids: &[i64],
) -> Vec<(i64, bool)> {
    let mut entries: Vec<(i64, bool)> = existing_rows
        .iter()
        .map(|r| (r.track.id, r.is_hidden))
        .collect();
    let mut seen: HashSet<i64> = entries.iter().map(|(id, _)| *id).collect();
    for &tid in fetched_track_ids {
        if seen.insert(tid) {
            entries.push((tid, false));
        }
    }
    entries
}

fn build_visible_queue_from_rows(
    rows: &[PresetTrackRow],
    target_track_id: i64,
    audio_cache_dir: &Path,
) -> (Vec<Track>, usize) {
    let visible: Vec<Track> = rows
        .iter()
        .filter(|r| !r.is_hidden)
        .map(|r| {
            let mut t = r.track.clone();
            if t.local_uri.is_none() {
                if let Some(cached) = find_cached_audio(audio_cache_dir, &t.video_id) {
                    t.local_uri = Some(cached.to_string_lossy().into_owned());
                }
            }
            t
        })
        .collect();
    let start_idx = visible
        .iter()
        .position(|t| t.id == target_track_id)
        .unwrap_or(0);
    (visible, start_idx)
}

fn format_playlist_summary(track_count: usize, total_secs: i64) -> String {
    let unit = if track_count == 1 { "track" } else { "tracks" };
    if track_count == 0 || total_secs <= 0 {
        return format!("{track_count} {unit} · 0 min");
    }
    let mins = total_secs / 60;
    if mins >= 60 {
        let hrs = mins / 60;
        let rem_mins = mins % 60;
        format!("{track_count} {unit} · {hrs} hr {rem_mins} min")
    } else if mins > 0 {
        format!("{track_count} {unit} · {mins} min")
    } else {
        format!("{track_count} {unit} · {total_secs} sec")
    }
}

fn looks_like_url(text: &str) -> bool {
    let lower = text.trim().to_ascii_lowercase();
    lower.contains("http://")
        || lower.contains("https://")
        || lower.contains("youtube.com")
        || lower.contains("youtu.be")
        || lower.contains("soundcloud.com")
        || lower.contains("snd.sc")
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn rtext<'a>(content: impl iced::widget::text::IntoFragment<'a>) -> iced::widget::Text<'a> {
    text(content).shaping(iced::widget::text::Shaping::Advanced)
}

fn format_secs(secs: i64) -> String {
    let s = secs.max(0);
    let h = s / 3600;
    let m = (s % 3600) / 60;
    let rem = s % 60;
    if h > 0 {
        format!("{h}:{m:02}:{rem:02}")
    } else {
        format!("{m}:{rem:02}")
    }
}

fn format_ms(ms: u64) -> String {
    format_secs((ms / 1000) as i64)
}

fn format_speed(speed: f32) -> String {
    let s = format!("{speed:.2}");
    let trimmed = s.trim_end_matches('0').trim_end_matches('.');
    format!("{trimmed}×")
}

fn truncate_text(s: &str, max_chars: usize) -> String {
    let mut chars = s.chars();
    let head: String = chars.by_ref().take(max_chars).collect();
    if chars.next().is_some() {
        format!("{head}…")
    } else {
        head
    }
}

fn resolve_thumb_url(video_id: &str, explicit_url: Option<&str>) -> Option<String> {
    if let Some(u) = explicit_url.map(str::trim).filter(|u| u.starts_with("http")) {
        return Some(u.to_string());
    }
    if !video_id.is_empty() && !video_id.starts_with("local_") && !video_id.starts_with("sc_") {
        return Some(format!("https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"));
    }
    None
}

fn extract_handle_from_url(url: &str) -> Option<&str> {
    url.split('/')
        .find(|seg| seg.starts_with('@'))
        .map(|seg| seg.split(['?', '#']).next().unwrap_or(seg))
        .filter(|s| s.len() > 1)
}

fn followed_matches_channel(f: &FollowedCreator, ch: &RemoteChannelInfo) -> bool {
    if !ch.channel_id.is_empty()
        && f.id
            .eq_ignore_ascii_case(&format!("{}_{}", ch.source.as_str(), ch.channel_id))
    {
        return true;
    }
    let ch_handle = ch
        .handle
        .as_deref()
        .map(str::trim)
        .filter(|h| h.starts_with('@'))
        .or_else(|| extract_handle_from_url(&ch.channel_url));
    let f_handle = extract_handle_from_url(&f.channel_url);
    if let (Some(ch_h), Some(f_h)) = (ch_handle, f_handle) {
        return ch_h.eq_ignore_ascii_case(f_h);
    }
    let ch_url = ch.channel_url.trim().trim_end_matches('/');
    let f_url = f.channel_url.trim().trim_end_matches('/');
    if !ch_url.is_empty() && !f_url.is_empty() {
        return ch_url.eq_ignore_ascii_case(f_url);
    }
    if !ch.channel_id.is_empty() && f.id.starts_with(&format!("{}_UC", ch.source.as_str())) {
        return false;
    }
    f.source == ch.source && f.name.eq_ignore_ascii_case(ch.name.trim())
}

#[cfg(test)]
mod search_filter_tests {
    use super::*;

    #[test]
    fn multi_select_or_filter_behavior() {
        let mut f = SearchFilters::default();
        assert!(f.is_all());
        assert!(f.show_channels() && f.show_tracks());
        assert!(f.matches_source(SourceKind::YouTube));
        assert!(f.matches_source(SourceKind::SoundCloud));

        f.toggle(SearchFilterToggle::YouTube);
        assert!(!f.is_all());
        assert!(f.matches_source(SourceKind::YouTube));
        assert!(!f.matches_source(SourceKind::SoundCloud));

        // Selecting SoundCloud alongside YouTube -> OR across both sources
        f.toggle(SearchFilterToggle::SoundCloud);
        assert!(f.matches_source(SourceKind::YouTube));
        assert!(f.matches_source(SourceKind::SoundCloud));

        // Channels only
        f.toggle(SearchFilterToggle::Channels);
        assert!(f.show_channels());
        assert!(!f.show_tracks());

        // Selecting Tracks alongside Channels -> OR across both types
        f.toggle(SearchFilterToggle::Tracks);
        assert!(f.show_channels());
        assert!(f.show_tracks());

        // All resets everything
        f.toggle(SearchFilterToggle::All);
        assert!(f.is_all());
    }

    #[test]
    fn followed_creator_matches_uniquely_by_id_or_handle() {
        let followed = FollowedCreator {
            id: "youtube_UCnkoaVeyWihpKXv4VPcPLVA".into(),
            name: "SalGaming".into(),
            channel_url: "https://www.youtube.com/@FahadSalGaming".into(),
            avatar_url: String::new(),
            source: SourceKind::YouTube,
        };
        let real = RemoteChannelInfo {
            channel_id: "UCnkoaVeyWihpKXv4VPcPLVA".into(),
            name: "SalGaming".into(),
            handle: Some("@FahadSalGaming".into()),
            subscriber_text: None,
            video_count_text: None,
            description: None,
            avatar_url: None,
            channel_url: "https://www.youtube.com/@FahadSalGaming".into(),
            source: SourceKind::YouTube,
            preview_videos: Vec::new(),
        };
        let doppelganger_1 = RemoteChannelInfo {
            channel_id: "UCother111111111111111".into(),
            name: "SaLGaminG".into(),
            handle: Some("@salgaming1545".into()),
            subscriber_text: None,
            video_count_text: None,
            description: None,
            avatar_url: None,
            channel_url: "https://www.youtube.com/@salgaming1545".into(),
            source: SourceKind::YouTube,
            preview_videos: Vec::new(),
        };
        let doppelganger_2 = RemoteChannelInfo {
            channel_id: "UCother222222222222222".into(),
            name: "SalGaming".into(),
            handle: Some("@SalGamingTTV".into()),
            subscriber_text: None,
            video_count_text: None,
            description: None,
            avatar_url: None,
            channel_url: "https://www.youtube.com/@SalGamingTTV".into(),
            source: SourceKind::YouTube,
            preview_videos: Vec::new(),
        };

        assert_eq!(followed.name, "SalGaming");
        assert!(followed_matches_channel(&followed, &real));
        assert!(!followed_matches_channel(&followed, &doppelganger_1));
        assert!(!followed_matches_channel(&followed, &doppelganger_2));
    }

    fn dummy_track(id: i64, vid: &str) -> Track {
        Track {
            id,
            playlist_id: "pl_test".into(),
            video_id: vid.into(),
            title: format!("Title {vid}"),
            channel: "Artist".into(),
            duration_seconds: 120,
            thumbnail_url: None,
            blur_thumb: false,
            local_uri: None,
            size_bytes: 0,
        }
    }

    #[test]
    fn thumb_cooldown_respects_30s_window() {
        let start = Instant::now();
        let mut failed = HashMap::new();
        failed.insert("vid_1".into(), start);

        assert!(is_thumb_in_cooldown(
            &failed,
            "vid_1",
            start + Duration::from_secs(10),
            THUMB_RETRY_COOLDOWN
        ));
        assert!(!is_thumb_in_cooldown(
            &failed,
            "vid_1",
            start + Duration::from_secs(30),
            THUMB_RETRY_COOLDOWN
        ));
        assert!(!is_thumb_in_cooldown(
            &failed,
            "vid_other",
            start + Duration::from_secs(5),
            THUMB_RETRY_COOLDOWN
        ));
    }

    #[test]
    fn search_filter_narrows_locally_and_requeries_on_broaden() {
        let all = SearchFilters::default();
        let mut yt_only = SearchFilters::default();
        yt_only.toggle(SearchFilterToggle::YouTube);
        let mut tracks_only = SearchFilters::default();
        tracks_only.toggle(SearchFilterToggle::Tracks);

        // Narrowing from All -> YouTube or Tracks with existing results needs no network requery
        assert!(!should_requery_on_filter_change(
            "lofi", "lofi", all, yt_only, true
        ));
        assert!(!should_requery_on_filter_change(
            "lofi", "lofi", all, tracks_only, true
        ));

        // Broadening from YouTube-only -> All or adding Channels requires requery
        assert!(should_requery_on_filter_change(
            "lofi", "lofi", yt_only, all, true
        ));
        let mut ch_only = SearchFilters::default();
        ch_only.toggle(SearchFilterToggle::Channels);
        assert!(should_requery_on_filter_change(
            "lofi",
            "lofi",
            tracks_only,
            ch_only,
            true
        ));

        // Empty query or edited query or empty results
        assert!(!should_requery_on_filter_change(
            "lofi", "   ", all, yt_only, true
        ));
        assert!(should_requery_on_filter_change(
            "lofi", "synth", all, yt_only, true
        ));
        assert!(should_requery_on_filter_change(
            "lofi", "lofi", all, yt_only, false
        ));
    }

    #[test]
    fn build_visible_queue_filters_hidden_and_finds_start_index() {
        let rows = vec![
            PresetTrackRow {
                track: dummy_track(10, "v1"),
                position: 0,
                is_hidden: false,
            },
            PresetTrackRow {
                track: dummy_track(11, "v2"),
                position: 1,
                is_hidden: true,
            },
            PresetTrackRow {
                track: dummy_track(12, "v3"),
                position: 2,
                is_hidden: false,
            },
        ];
        let temp = std::env::temp_dir().join("plait_nonexistent_audio_cache_test");
        let (queue, start_idx) = build_visible_queue_from_rows(&rows, 12, &temp);
        assert_eq!(queue.len(), 2);
        assert_eq!(queue[0].id, 10);
        assert_eq!(queue[1].id, 12);
        assert_eq!(start_idx, 1);
    }

    #[test]
    fn move_track_in_preset_skips_hidden_when_hidden_not_shown() {
        let rows = vec![
            PresetTrackRow {
                track: dummy_track(1, "a"),
                position: 0,
                is_hidden: false,
            },
            PresetTrackRow {
                track: dummy_track(2, "b"),
                position: 1,
                is_hidden: true,
            },
            PresetTrackRow {
                track: dummy_track(3, "c"),
                position: 2,
                is_hidden: false,
            },
        ];

        // When hidden tracks are not shown, moving row 0 down skips hidden row 1 and targets row 2
        assert_eq!(compute_preset_move_target(&rows, 0, 1, false, ""), Some(2));
        // Moving row 2 up skips hidden row 1 and targets row 0
        assert_eq!(compute_preset_move_target(&rows, 2, -1, false, ""), Some(0));
        // Row 0 is already at the top
        assert_eq!(compute_preset_move_target(&rows, 0, -1, false, ""), None);
        // When hidden tracks ARE shown, moving row 0 down targets row 1
        assert_eq!(compute_preset_move_target(&rows, 0, 1, true, ""), Some(1));
    }

    #[test]
    fn sync_preset_merge_preserves_existing_order_and_hidden_flags() {
        let existing = vec![
            PresetTrackRow {
                track: dummy_track(30, "v3"),
                position: 0,
                is_hidden: true,
            },
            PresetTrackRow {
                track: dummy_track(10, "v1"),
                position: 1,
                is_hidden: false,
            },
        ];
        let merged = merge_preset_entries_preserving_order(&existing, &[10, 20, 30, 40]);
        assert_eq!(
            merged,
            vec![(30, true), (10, false), (20, false), (40, false)]
        );
    }

    #[test]
    fn playlist_summary_formats_empty_and_durations_accurately() {
        assert_eq!(format_playlist_summary(0, 0), "0 tracks · 0 min");
        assert_eq!(format_playlist_summary(1, 45), "1 track · 45 sec");
        assert_eq!(format_playlist_summary(3, 600), "3 tracks · 10 min");
        assert_eq!(format_playlist_summary(20, 3900), "20 tracks · 1 hr 5 min");
    }

    #[test]
    fn classifies_network_and_fatal_resolve_errors() {
        assert!(is_network_or_fatal_resolve_error(
            "Network/offline error during yt-dlp stream resolve: getaddrinfo failed"
        ));
        assert!(is_network_or_fatal_resolve_error(
            "yt-dlp stream resolve timed out after 25s"
        ));
        assert!(is_network_or_fatal_resolve_error(
            "yt-dlp was not found on PATH"
        ));
        assert!(!is_network_or_fatal_resolve_error(
            "No playable stream URL returned"
        ));
    }

    #[test]
    fn handed_off_resolve_prevents_stale_retrigger_until_cleared_or_expired() {
        let t0 = Instant::now();
        let mut handed_off = Some((42, t0));

        // Same track within 1500ms guard -> skip re-resolve and keep guard active
        assert!(should_skip_handed_off_resolve(
            &mut handed_off,
            Some(42),
            t0 + Duration::from_millis(400),
        ));
        assert!(handed_off.is_some());

        // Snapshot clears needs_resolve -> guard resets immediately
        assert!(!should_skip_handed_off_resolve(
            &mut handed_off,
            None,
            t0 + Duration::from_millis(450),
        ));
        assert!(handed_off.is_none());

        // Snapshot switches to a different track -> guard resets and allows resolving new track
        let mut handed_off = Some((42, t0));
        assert!(!should_skip_handed_off_resolve(
            &mut handed_off,
            Some(99),
            t0 + Duration::from_millis(200),
        ));
        assert!(handed_off.is_none());

        // Guard expires after 1500ms even if same track remains
        let mut handed_off = Some((42, t0));
        assert!(!should_skip_handed_off_resolve(
            &mut handed_off,
            Some(42),
            t0 + Duration::from_millis(RESOLVE_HANDOFF_GUARD_MS),
        ));
        assert!(handed_off.is_none());
    }

    #[test]
    fn toggle_search_filter_invalidates_active_channel_loading() {
        let mut filters = SearchFilters::default();
        let mut channel_seq = 5_u64;
        let mut channel_loading = true;
        let mut active_channel = Some(RemoteChannelInfo {
            channel_id: "UC123".into(),
            name: "Demo Channel".into(),
            handle: Some("@demo".into()),
            subscriber_text: None,
            video_count_text: None,
            description: None,
            avatar_url: None,
            channel_url: "https://www.youtube.com/@demo".into(),
            source: SourceKind::YouTube,
            preview_videos: Vec::new(),
        });
        let mut channel_videos = vec![RemoteTrackInfo {
            video_id: "vid_1".into(),
            title: "Track 1".into(),
            channel: "Demo Channel".into(),
            channel_url: None,
            duration_seconds: 180,
            thumbnail_url: None,
            webpage_url: "https://www.youtube.com/watch?v=vid_1".into(),
            source: SourceKind::YouTube,
        }];
        let mut channel_continuation = Some("cont_token".to_string());

        let inflight_seq = channel_seq;
        filters.toggle(SearchFilterToggle::YouTube);
        clear_channel_state(
            &mut channel_seq,
            &mut channel_loading,
            &mut active_channel,
            &mut channel_videos,
            &mut channel_continuation,
        );

        assert_ne!(channel_seq, inflight_seq);
        assert!(!channel_loading);
        assert!(active_channel.is_none());
        assert!(channel_videos.is_empty());
        assert!(channel_continuation.is_none());
        assert!(filters.matches_source(SourceKind::YouTube));
        assert!(!filters.matches_source(SourceKind::SoundCloud));
    }

    #[test]
    fn nav_guard_blocks_only_within_window() {
        let t0 = Instant::now();
        let guard = Some((10, t0));
        assert!(is_nav_guard_active(
            guard,
            t0 + Duration::from_millis(NAV_GUARD_MS - 1)
        ));
        assert!(!is_nav_guard_active(
            guard,
            t0 + Duration::from_millis(NAV_GUARD_MS)
        ));
        assert!(!is_nav_guard_active(None, t0));
    }

    #[test]
    fn seek_hold_prevents_snapback_and_releases_on_settle_or_expiry() {
        let t0 = Instant::now();
        let mut target = Some(120_000_u64);
        let mut hold = Some(t0 + Duration::from_millis(SEEK_COMMIT_HOLD_MS));

        assert_eq!(
            resolve_seek_position_ms(5_000, false, Some(90_000), &mut target, &mut hold, t0),
            90_000
        );
        // Even well past SEEK_COMMIT_HOLD_MS, engine_is_seeking=true keeps target pinned!
        assert_eq!(
            resolve_seek_position_ms(
                5_000,
                true,
                None,
                &mut target,
                &mut hold,
                t0 + Duration::from_secs(5),
            ),
            120_000
        );
        assert_eq!(target, Some(120_000));

        assert_eq!(
            resolve_seek_position_ms(
                119_200,
                false,
                None,
                &mut target,
                &mut hold,
                t0 + Duration::from_millis(150),
            ),
            119_200
        );
        assert!(target.is_none());
        assert!(hold.is_none());

        let mut target2 = Some(120_000_u64);
        let mut hold2 = Some(t0 + Duration::from_millis(SEEK_COMMIT_HOLD_MS));
        assert_eq!(
            resolve_seek_position_ms(
                5_000,
                false,
                None,
                &mut target2,
                &mut hold2,
                t0 + Duration::from_millis(SEEK_COMMIT_HOLD_MS),
            ),
            5_000
        );
        assert!(target2.is_none());
    }
}

fn resolve_seek_position_ms(
    engine_pos_ms: u64,
    engine_is_seeking: bool,
    seek_preview_ms: Option<u64>,
    seek_target_ms: &mut Option<u64>,
    seek_snap_hold_until: &mut Option<Instant>,
    now: Instant,
) -> u64 {
    if let Some(preview) = seek_preview_ms {
        return preview;
    }
    if let Some(target) = *seek_target_ms {
        if engine_is_seeking {
            return target;
        }
        let settled = engine_pos_ms.abs_diff(target) <= SEEK_SETTLE_TOLERANCE_MS;
        let expired = seek_snap_hold_until.is_none_or(|until| now >= until);
        if settled || expired {
            *seek_target_ms = None;
            *seek_snap_hold_until = None;
            return engine_pos_ms;
        }
        return target;
    }
    engine_pos_ms
}
