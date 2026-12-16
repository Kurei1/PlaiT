//! Persistence layer for PlaiT PC (SQLite, settings, thumbnail/blur cache).

pub mod cache;
pub mod db;
pub mod error;
pub mod settings_store;

use std::path::PathBuf;

pub use cache::ThumbCache;
pub use db::Database;
pub use error::StorageError;
pub use settings_store::SettingsStore;

/// Configuration paths for local persistence and caches.
#[derive(Debug, Clone)]
pub struct StorageConfig {
    pub data_dir: PathBuf,
    pub cache_dir: PathBuf,
}

impl Default for StorageConfig {
    fn default() -> Self {
        Self {
            data_dir: PathBuf::from("data"),
            cache_dir: PathBuf::from("cache"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use plait_core::i18n::Language;
    use plait_core::settings::{AppSettings, ThemeMode};

    #[test]
    fn settings_toml_round_trip() {
        let dir = std::env::temp_dir().join("plait_storage_test_settings");
        let path = dir.join("settings.toml");
        let _ = std::fs::remove_file(&path);

        // Missing file yields defaults
        let defaults = SettingsStore::load(&path).unwrap();
        assert_eq!(defaults, AppSettings::default());

        let custom = AppSettings {
            theme: ThemeMode::Light,
            language: Language::Ar,
            blur_percent: 65,
            ambient_mode: false,
            playback_speed: 1.25,
            ..AppSettings::default()
        };
        SettingsStore::save(&path, &custom).unwrap();
        let loaded = SettingsStore::load(&path).unwrap();
        assert_eq!(loaded, custom);

        let _ = std::fs::remove_dir_all(&dir);
    }
}
