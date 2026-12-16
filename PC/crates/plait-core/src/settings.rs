//! Typed application settings matching PlaiT Android's `AppSettings`.

use crate::i18n::Language;
use serde::{Deserialize, Serialize};
use std::path::PathBuf;

/// UI color theme preference.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ThemeMode {
    #[default]
    Dark,
    Light,
    System,
}

/// Queue repeat behavior.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum RepeatMode {
    #[default]
    Off,
    All,
    One,
}

/// Data limit units.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum DataUnit {
    #[default]
    Mb,
    Gb,
    Tb,
}

/// Action taken when data limit is reached.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum DataLimitAction {
    #[default]
    Pause,
    Close,
}

/// Where newly downloaded tracks are saved in playlists.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DownloadSaveMode {
    #[default]
    DownloadsPlaylist,
    ChannelPlaylist,
    ExistingPlaylist,
}

/// Persistent desktop application settings.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct AppSettings {
    pub theme: ThemeMode,
    pub language: Language,
    pub blur_percent: u8,
    pub ambient_mode: bool,
    pub volume: f32,
    pub playback_speed: f32,
    pub shuffle: bool,
    pub repeat_mode: RepeatMode,
    pub download_dir: Option<PathBuf>,
    pub yt_dlp_path: Option<PathBuf>,
    pub data_saver_enabled: bool,
    pub data_limit_enabled: bool,
    pub data_limit_value: u64,
    pub data_limit_unit: DataUnit,
    pub data_limit_action: DataLimitAction,
    pub download_save_mode: DownloadSaveMode,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            theme: ThemeMode::Dark,
            language: Language::System,
            blur_percent: 80,
            ambient_mode: true,
            volume: 1.0,
            playback_speed: 1.0,
            shuffle: false,
            repeat_mode: RepeatMode::Off,
            download_dir: None,
            yt_dlp_path: None,
            data_saver_enabled: false,
            data_limit_enabled: false,
            data_limit_value: 100,
            data_limit_unit: DataUnit::Mb,
            data_limit_action: DataLimitAction::Pause,
            download_save_mode: DownloadSaveMode::DownloadsPlaylist,
        }
    }
}

impl AppSettings {
    /// Clamps and normalizes persisted settings into valid application bounds.
    pub fn sanitize(&mut self) {
        self.blur_percent = self.blur_percent.min(100);
        self.volume = if self.volume.is_finite() {
            self.volume.clamp(0.0, 1.0)
        } else {
            1.0
        };
        self.playback_speed = if self.playback_speed.is_finite() {
            self.playback_speed.clamp(0.5, 2.0)
        } else {
            1.0
        };
        if self.data_limit_value == 0 {
            self.data_limit_value = 1;
        }
        if self
            .download_dir
            .as_ref()
            .is_some_and(|p| p.as_os_str().is_empty())
        {
            self.download_dir = None;
        }
        if self
            .yt_dlp_path
            .as_ref()
            .is_some_and(|p| p.as_os_str().is_empty())
        {
            self.yt_dlp_path = None;
        }
    }

    /// Returns a sanitized copy of these settings with out-of-range fields normalized.
    pub fn sanitized(mut self) -> Self {
        self.sanitize();
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitized_clamps_out_of_range_values_and_non_finite_floats() {
        let dirty = AppSettings {
            blur_percent: 240,
            volume: -0.5,
            playback_speed: 4.5,
            data_limit_value: 0,
            download_dir: Some(PathBuf::from("")),
            yt_dlp_path: Some(PathBuf::from("")),
            ..AppSettings::default()
        }
        .sanitized();

        assert_eq!(dirty.blur_percent, 100);
        assert_eq!(dirty.volume, 0.0);
        assert_eq!(dirty.playback_speed, 2.0);
        assert_eq!(dirty.data_limit_value, 1);
        assert_eq!(dirty.download_dir, None);
        assert_eq!(dirty.yt_dlp_path, None);

        let nan_settings = AppSettings {
            volume: f32::NAN,
            playback_speed: f32::INFINITY,
            ..AppSettings::default()
        }
        .sanitized();

        assert_eq!(nan_settings.volume, 1.0);
        assert_eq!(nan_settings.playback_speed, 1.0);
    }

    #[test]
    fn sanitized_preserves_valid_values() {
        let valid = AppSettings {
            blur_percent: 65,
            volume: 0.42,
            playback_speed: 1.25,
            data_limit_value: 250,
            download_dir: Some(PathBuf::from("downloads")),
            ..AppSettings::default()
        };
        assert_eq!(valid.clone().sanitized(), valid);
    }
}
