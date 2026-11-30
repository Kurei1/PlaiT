<div align="center">

<p dir="rtl">
  <strong>بسم الله الرحمان الرحيم</strong><br />
  اللهم علمنا ما ينفعنا، وانفعنا بما علمتنا، وزدنا علما
</p>

# PlaiT

**Local YouTube & SoundCloud Playlist Organizer & Audio Player for Android**

[![Platform](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/Kurei1/PlaiT/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue?style=for-the-badge)](LICENSE)
<br />
[![GitHub Downloads](https://img.shields.io/github/downloads/Kurei1/PlaiT/total?style=for-the-badge&logo=github&color=10B981&label=Downloads&cacheSeconds=3600)](https://github.com/Kurei1/PlaiT/releases)
[![GitHub Stars](https://img.shields.io/github/stars/Kurei1/PlaiT?style=for-the-badge&logo=github&color=F59E0B&label=Stars&cacheSeconds=3600)](https://github.com/Kurei1/PlaiT/stargazers)
[![Ko-fi](https://img.shields.io/badge/Support-Ko--fi-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white)](https://ko-fi.com/kurei1)

[Project Page & Reviews](https://kurei.kureiuser.workers.dev/) · [Download Latest Release](https://github.com/Kurei1/PlaiT/releases/latest) · [Report a Bug](https://github.com/Kurei1/PlaiT/issues)

</div>

---

## Overview

**PlaiT** (`PLAY + IT`) is a free, ad-free, open-source Android audio player built for people who want full control over their YouTube, SoundCloud, and local audio playlists — without accounts, trackers, or bloat. Everything lives locally on your device.

---

## Features

### Audio Player
- **Aurora Borealis Full Player** with dynamic **Ambient Mode** colors sampled from cover art and animated live waveform controls.
- **Background Playback & Media3 Session** with persistent **Shuffle** and **Repeat** state across restarts.
- **Track Keyframes** — set custom start/stop timestamps and fade-in/fade-out transitions per track.
- **Playback Speed Control** (`0.5×` – `2.0×`) and quick `-5s` / `+5s` seek controls.
- **Thumbnail Blur** — adjustable blur strength with per-track blur toggles and smart square cropping.

### Playlists, Presets & Library
- **Import YouTube & SoundCloud Playlists** or paste any single link, plus add local audio files from your device.
- **Custom Presets per Playlist** — maintain multiple track orders and hidden-track states for the same playlist without duplicating it, with drag-and-drop reordering.
- **Built-in Favourites** and duplicate track detection across playlists.
- **Offline Downloads** to App Storage or a custom folder of your choice, with a live download progress pill.

### Search & Creator Following
- **Unified YouTube & SoundCloud Search** — search across **Profiles**, **Playlists**, and **Audio** all at once (or filter to any single type).
- **Follow Creators** to get a **Latest from Following** feed right on the Search tab, with collapsible sections and offline status indicator.

### Screen-Off Volume Button Shortcuts
- Control playback from your pocket **with the screen off** using custom hardware Volume Up (`↑`) / Volume Down (`↓`) patterns.
- Built-in **live pattern recorder** with a 10-second countdown, real-time arrow preview, and duplicate conflict detection.
- **Automatic volume reset** — whenever a shortcut triggers, your device volume snaps right back to its initial level.
- Supports **Next**, **Previous**, **Play/Pause**, **Skip Forward / Go Back** (custom seconds), **Change Speed**, **Toggle Shuffle**, **Toggle Loop**, and unlimited **Play Specific Playlist** shortcuts.
- Configurable **max delay between clicks** + **hold-to-volume rejection** so normal volume adjustments never trigger shortcuts accidentally.

### Data Saver & Selective Backup
- **Mobile Data Limiter & Data Saver** — track exact app data usage, set custom MB/GB limits, enable leaner buffering, lighter thumbnails, or low-bitrate audio on mobile data.
- **Selective Import / Export** — back up or restore any combination of **Playlists**, **Presets**, **Favorites**, **Following**, and **Keyframes & Blurs** into a single `.json` file.

### Built-in Updater & Feedback
- **In-App Update Checker** powered by GitHub Releases (`Settings → About → Check for Updates`).
- **Multi-language UI** supporting **English**, **French**, and **Arabic (RTL)**.
- **Privacy First** — no ads, no trackers, no login required.

---

## Tech Stack

| Layer | Technology |
| :--- | :--- |
| Language & UI | Kotlin, Jetpack Compose, Material 3 |
| Audio Engine | AndroidX Media3 (ExoPlayer, HLS, MediaSession) |
| Extraction | [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) |
| Local Storage | Room Database, SharedPreferences |
| Networking & Images | OkHttp 4, Coil 3 |
| Reordering | [Reorderable](https://github.com/Calvin-LL/Reorderable) |

---

## Building from Source

### Prerequisites
- **Android Studio** (Ladybug or newer) or **JDK 17**
- **Android SDK 36** (minimum supported device: API 24 / Android 7.0)

### Steps
```bash
git clone https://github.com/Kurei1/PlaiT.git
cd PlaiT
./gradlew assembleRelease
```

> **Note:** `app/google-services.json` is excluded from version control. To build with Firebase Auth enabled for the optional Firestore feedback fallback, place your own `google-services.json` inside `app/`.

---

## Support

PlaiT is built and maintained independently. If you enjoy using it:
- Visit the [Project Page & Reviews](https://kurei.kureiuser.workers.dev/)
- Support development on [Ko-fi](https://ko-fi.com/kurei1)
- Star this repository or share feedback inside the app

---

## License & Credits

PlaiT is free software licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) and [NOTICE](NOTICE) for details.

- **[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)** — GNU GPLv3
- **AndroidX, Jetpack Compose, Media3, Room, OkHttp, Coil 3, Reorderable, Kotlin Coroutines** — Apache License 2.0
