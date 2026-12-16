# PlaiT PC — Rust Desktop Architecture & Implementation Plan

> **PlaiT** (`PLAY + IT`) for Desktop — a fast, low-resource, pure-Rust port of the PlaiT Android audio player & playlist organizer, keeping the signature **Aurora Borealis** UI design, full Android `.json` backup interoperability, and a modular workspace built to grow with future features.

---

## 1. Goals & Constraints

- **Performance & Low Resource Usage First**
  - Target **~25–45 MB idle RAM** and **~0% CPU when paused** (zero Chromium/WebView2 process overhead).
  - Fast native startup and single-binary distribution.
  - Background tasks (networking, extraction, downloads, image decoding/blur) run asynchronously off the UI thread.
- **Faithful UI Design (Android → PC)**
  - Preserve PlaiT's Dark/Light themes, **Aurora Borealis** ambient full player, floating rounded playback bar, live audio waveform, preset chips, keyframe fade editor, thumbnail blur + smart square crop, and EN/FR/AR (RTL) localization, adapted cleanly for keyboard/mouse desktop layouts.
- **Full Android Interoperability**
  - Read and write the exact `plait.backup` **v2** `.json` format (`playlists`, `presets`, `favourites`, `following`, `keyframes`, `blurThumb`) so libraries move seamlessly between phone and PC.
- **Flexible & Extensible Architecture**
  - Clean Cargo workspace boundaries with trait-based extension points so new features (EQ, Discord RPC, lyrics, new media sources, plugins, CLI/TUI) can be plugged in without rewriting core logic.

---

## 2. Technology Stack (Performance-First)

| Layer | Crate / Tool | Why This Choice |
| :--- | :--- | :--- |
| **UI Framework** | `iced` | 100% Rust, GPU-accelerated (`wgpu` / `tiny-skia` fallback), event-driven redraws (0% CPU when idle), native `cosmic-text` shaping for EN/FR/AR (RTL), zero WebView memory tax. |
| **Async Runtime** | `tokio` | Multi-threaded runtime for background extraction, HTTP, and downloads, isolated from UI rendering. |
| **Audio Engine** | `symphonia` + `cpal` + `ringbuf` | Pure-Rust decoding (MP3, M4A/AAC, Opus, Ogg, FLAC, WAV), native low-latency OS audio output, lock-free ring buffer, and real-time amplitude tap for the waveform. |
| **Storage** | `rusqlite` (bundled SQLite, WAL mode) | Mirrors Android's Room schema (`playlists`, `tracks`, `downloaded_tracks`, `presets`, `preset_tracks`, `track_keyframes`, `followed_creators`) with ACID safety and fast queries. |
| **Settings & Cache** | `serde` / `serde_json` / `toml` + disk cache | Typed settings + Android `plait.backup` v2 JSON compatibility + cached processed thumbnails. |
| **Media Sources** | Pluggable `MediaSource` trait + `yt-dlp` sidecar + `lofty` | `yt-dlp` sidecar gives reliable YouTube & SoundCloud extraction first; `lofty` reads local audio tags; trait allows native Rust extractors or new platforms later. |
| **Image Processing** | `image` | One-time disk-cached smart square crop and Gaussian blur (computed once per track/setting, never per frame). |
| **Desktop Integrations** | `souvlaki`, `global-hotkey`, `tray-icon` | Native OS media controls (Windows SMTC / Linux MPRIS / macOS Now Playing), global keyboard shortcuts (desktop counterpart to pocket volume shortcuts), and optional tray minimization. |

---

## 3. Cargo Workspace Layout (`PC/`)

```text
PC/
├── Cargo.toml                  # Workspace root & shared dependency versions
├── PLAN.md                     # This architecture & implementation plan
├── .gitignore
└── crates/
    ├── plait-core/             # Domain models, EventBus, Commands, i18n (EN/FR/AR), Android v2 JSON backup/restore
    ├── plait-storage/          # SQLite (rusqlite), migrations, settings store, thumbnail & blur disk cache
    ├── plait-audio/            # Symphonia + cpal engine, AudioEffect DSP chain (KeyframeController, speed, future EQ), waveform tap
    ├── plait-sources/          # Pluggable MediaSource trait, SourceRegistry, YtDlpSource, LocalFileSource, Downloader
    ├── plait-ext/              # PlaitExtension trait & registry (Discord RPC, Lyrics, Stats, Sleep Timer, etc.)
    └── plait-app/              # Iced desktop GUI, Aurora theme/canvas, navigation, system tray, global hotkeys, SMTC
```

### Crate Responsibilities
- **`plait-core`**: Zero UI or OS-audio dependencies. Defines `Playlist`, `Track`, `Preset`, `TrackKeyframe`, `FollowedCreator`, `AppSettings`, `AppEvent`, `BackupSelection`, `FullBackup` (`plait.backup` v2), and localization tables (`EN`, `FR`, `AR`). Can later power a CLI, TUI, or headless daemon directly.
- **`plait-storage`**: Owns SQLite connection & migrations, repositories for playlists/tracks/presets/keyframes/downloads/following, settings persistence, and cached cover art (original, smart-cropped, blurred).
- **`plait-audio`**: Runs a dedicated audio decoding/output pipeline. Exposes lock-free state snapshots (position, duration, buffering, playback speed, live waveform peaks) and accepts commands (`Play`, `Pause`, `Seek`, `SetSpeed`, `ApplyKeyframes`, `SetVolume`).
- **`plait-sources`**: Defines `MediaSource` (`search`, `resolve_playlist`, `resolve_track`, `stream_url`, `creator_feed`) and `SourceRegistry`. Ships with `YtDlpSource` (YouTube + SoundCloud) and `LocalFileSource`, plus `TrackDownloader` with progress streaming and bandwidth tracking.
- **`plait-ext`**: Defines the `PlaitExtension` lifecycle trait and `ExtensionRegistry` subscribing to `plait-core` events and contributing optional UI panels, quick actions, or settings sections.
- **`plait-app`**: Thin, responsive `iced` presentation shell connecting user interactions, the `Aurora` canvas renderer, hotkeys, SMTC, and system tray to the lower crates.

---

## 4. UI Design Fidelity (Android → PC)

### Color Tokens (Matched to `Common.kt`, `PlayerSheet.kt`, `SearchScreen.kt`)

| Token | Dark Theme | Light Theme |
| :--- | :--- | :--- |
| `Background` / `Surface` | `#0E0E12` | `#F6F5FA` |
| `SurfaceContainer` | `#1A1A22` | `#ECEAEF` |
| `SurfaceContainerHigh` | `#22222C` | `#E3E0EA` |
| `SurfaceContainerHighest` | `#2A2A36` | `#DAD6E5` |
| `Primary` | `#B69CFF` | `#6745D6` |
| `OnPrimary` | `#1B0B45` | `#FFFFFF` |
| `PrimaryContainer` | `#3B2A78` | `#E7DEFF` |
| `OnPrimaryContainer` | `#E7DEFF` | `#1B0B45` |
| `Secondary` | `#7FDBCA` | `#00796B` |

- **Aurora Nebula Violet (Default Palette)**
  - `c1 = #7C3AED`, `c2 = #B692FF`, `c3 = #E4D4FF`
  - `bgTop = #120E24`, `bgMid = #0C0A19`, `bgBot = #0A0816`
  - When **Ambient Mode** is enabled, `c1/c2/c3` and `bgTop/bgMid/bgBot` derive dynamically from the active track's cover art hue in HSV, cached by artwork key.
- **Semantic Accents**
  - Keyframe Start: `#4ADE80` | Keyframe Stop: `#FF6B6B`
  - YouTube badge: `#FF2D46` | SoundCloud badge: `#FF6A00`

### Desktop Shell Layout
1. **Collapsible Left Navigation Rail**
   - **Library (Playlists)** — playlist grid/list, paste-a-link quick bar, Favourites, local folder import.
   - **Search & Following** — unified search across **All / YouTube / SoundCloud** × **Audio / Playlists / Profiles**, plus collapsible **Latest from Following** feed.
   - **Settings** — Theme (`Dark` / `Light` / `System`), Language (`EN` / `FR` / `AR`), Blur %, Ambient Mode, Data Saver / Bandwidth tracker, Hotkeys, Selective Import/Export (`plait.backup` v2), About & Updates.
   - **Extensions Slot** — dynamically renders sidebar entries registered by active `PlaitExtension`s.
2. **Main Content Area**
   - **Playlist Detail View**: Header with cover/blur preview, **Preset chips** (multiple non-destructive track orders & hidden-track sets per playlist), track reordering, search/filter, duplicate detection, and offline download triggers.
   - **Selective Backup & Restore Modal**: Toggleable checkboxes for Playlists, Presets, Favourites, Following, and Keyframes & Blurs.
3. **Floating Aurora Playback Bar (Bottom)**
   - `22px` rounded floating pill with ambient gradient background and subtle `c2` border.
   - Smooth progress bar, `-5s` / `+5s` quick seek, Play/Pause, Next/Previous, speed pill (`0.5×`–`2.0×`), Shuffle, Repeat, Volume slider.
   - Clicking expands into the **Aurora Borealis Full Player** overlay.
4. **Aurora Borealis Full Player Overlay**
   - Full-height ambient gradient background + animated live waveform canvas (`iced::widget::canvas`).
   - Square-cropped cover art with per-track blur toggle.
   - **Keyframe Editor**: visual start (`#4ADE80`) and stop (`#FF6B6B`) markers, fade-in dB (`startDb` → `0 dB` over `startFadeMs`) and fade-out (`stopFadeMs`) controls.
5. **Floating Download Progress Pill**
   - Appears cleanly above the playback bar when background downloads are active, expandable into the full download queue view.

---

## 5. Extensibility Design ("Flexible for Later")

- **New Platforms (`MediaSource` + `SourceRegistry`)**: Add Bandcamp, PeerTube, podcasts, or a pure-Rust YouTube/SoundCloud extractor by implementing one trait in `plait-sources` without touching UI or database code.
- **Audio DSP Chain (`AudioEffect` trait in `plait-audio`)**: Playback already processes samples through composable stages (`Speed` → `KeyframeFade` → future `Equalizer` / `LoudnessNormalizer` / `Crossfade`).
- **Event-Driven Plugins (`EventBus` + `PlaitExtension` in `plait-ext`)**: Extensions subscribe to track changes, queue updates, and download events, and can register UI tabs or settings panels (ideal for Discord Rich Presence, synced lyrics, sleep timer, listening statistics, or cloud backup sync).
- **Headless / Multi-Frontend Ready**: Keeping `plait-core`, `plait-storage`, `plait-audio`, and `plait-sources` decoupled from `iced` makes it trivial to add a companion CLI, TUI, or tray-only remote control later.

---

## 6. Phased Implementation Roadmap

### Milestone 0 — Workspace Skeleton
- Create `PC/Cargo.toml` and crate stubs (`plait-core`, `plait-storage`, `plait-audio`, `plait-sources`, `plait-ext`, `plait-app`).
- Verify `cargo check` passes cleanly across the workspace.

### Milestone 1 — Core, Storage & Android Backup Compatibility
- Implement domain models, settings model, and EN/FR/AR i18n dictionary in `plait-core`.
- Implement SQLite schema & migrations in `plait-storage` matching Android's Room entities.
- Implement `FullBackup` (`plait.backup` v2) JSON parser & serializer with unit tests verifying round-trips against Android exports.

### Milestone 2 — Native Audio Engine (`plait-audio`)
- Decode local files via `symphonia` and output via `cpal` + `ringbuf`.
- Support Play/Pause/Seek, Queue, Shuffle, Repeat, and Playback Speed (`0.5×`–`2.0×`).
- Port Android's `KeyframeController` (`startMs`/`stopMs` + dB fade-in/fade-out) and real-time waveform amplitude tap.

### Milestone 3 — PlaiT Desktop UI (`plait-app`)
- Build the `iced` theme system using PlaiT's exact Dark/Light and Aurora color tokens.
- Implement Navigation Rail, Library/Playlist/Preset views, Floating Aurora Playback Bar, and Aurora Borealis Full Player with waveform canvas and Keyframe Editor.
- Implement one-time cached smart square crop and thumbnail blur.

### Milestone 4 — Sources, Search & Downloads (`plait-sources`)
- Implement `MediaSource` trait, `LocalFileSource`, and `YtDlpSource` (with automatic `yt-dlp` detection and guided setup).
- Add YouTube & SoundCloud playlist/single-link import, Unified Search (`Audio` / `Playlists` / `Profiles`), and Creator Following feed.
- Build background `TrackDownloader` with live download progress pill and custom download folder support.

### Milestone 5 — Desktop Polish
- Wire `global-hotkey` (desktop equivalent of screen-off volume shortcuts), `souvlaki` (OS media keys & Now Playing), and `tray-icon` (minimize to tray).
- Complete EN/FR/AR (RTL) translations, data usage tracker, and GitHub Releases update checker.

### Milestone 6 — Extension System Ready
- Wire `ExtensionRegistry` into `plait-app` and `plait-core`'s `EventBus`.
- Ship a clean extension template / first optional extension so future additions drop right in.
