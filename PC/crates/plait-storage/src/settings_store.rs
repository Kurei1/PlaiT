//! TOML persistence for `AppSettings`.

use crate::error::StorageError;
use plait_core::settings::AppSettings;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

/// Reads and writes `AppSettings` as human-editable TOML.
pub struct SettingsStore;

impl SettingsStore {
    /// Returns the sibling `.bak` path used as an automatic fallback copy for `path`.
    pub fn backup_path(path: &Path) -> PathBuf {
        sibling_path(path, ".bak")
    }

    /// Loads settings from `path`, falling back to `.bak` when primary is missing,
    /// empty/whitespace-only, or corrupt, and returning sanitized defaults only when
    /// neither primary nor `.bak` yields valid settings.
    pub fn load(path: &Path) -> Result<AppSettings, StorageError> {
        let primary_err = match load_and_parse(path) {
            Ok(settings) => return Ok(settings.sanitized()),
            Err(err) => err,
        };

        let bak = Self::backup_path(path);
        if let Ok(settings) = load_and_parse(&bak) {
            return Ok(settings.sanitized());
        }

        if matches!(
            primary_err,
            StorageError::Io(ref e) if e.kind() == std::io::ErrorKind::NotFound
        ) {
            Ok(AppSettings::default())
        } else {
            Err(primary_err)
        }
    }

    /// Atomically saves sanitized settings to `path` via a `.tmp` file, keeping a `.bak` copy.
    pub fn save(path: &Path, settings: &AppSettings) -> Result<(), StorageError> {
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let sanitized = settings.clone().sanitized();
        let encoded = toml::to_string_pretty(&sanitized)?;

        let tmp = sibling_path(path, ".tmp");
        {
            let mut file = fs::File::create(&tmp)?;
            if let Err(err) = file
                .write_all(encoded.as_bytes())
                .and_then(|_| file.sync_all())
            {
                drop(file);
                let _ = fs::remove_file(&tmp);
                return Err(err.into());
            }
        }

        if path.exists() && load_and_parse(path).is_ok() {
            let bak = Self::backup_path(path);
            let _ = fs::copy(path, &bak);
        }

        if let Err(err) = fs::rename(&tmp, path) {
            if path.exists() {
                let _ = fs::remove_file(path);
                if let Err(err2) = fs::rename(&tmp, path) {
                    let _ = fs::remove_file(&tmp);
                    return Err(err2.into());
                }
            } else {
                let _ = fs::remove_file(&tmp);
                return Err(err.into());
            }
        }

        Ok(())
    }
}

fn load_and_parse(path: &Path) -> Result<AppSettings, StorageError> {
    let raw = fs::read_to_string(path)?;
    if raw.trim().is_empty() {
        return Err(StorageError::Io(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            "settings file is empty",
        )));
    }
    Ok(toml::from_str(&raw)?)
}

fn sibling_path(path: &Path, suffix: &str) -> PathBuf {
    let mut os = path.as_os_str().to_os_string();
    os.push(suffix);
    PathBuf::from(os)
}

#[cfg(test)]
mod tests {
    use super::*;
    use plait_core::settings::ThemeMode;

    #[test]
    fn atomic_save_creates_bak_and_loads_fallback_when_primary_corrupt() {
        let dir = std::env::temp_dir().join("plait_settings_store_bak_test");
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("settings.toml");

        let first = AppSettings {
            theme: ThemeMode::Light,
            blur_percent: 45,
            volume: 0.75,
            playback_speed: 1.5,
            ..AppSettings::default()
        };
        SettingsStore::save(&path, &first).unwrap();
        assert!(!sibling_path(&path, ".tmp").exists());

        let second = AppSettings {
            theme: ThemeMode::Dark,
            blur_percent: 90,
            volume: 0.5,
            playback_speed: 1.25,
            ..AppSettings::default()
        };
        SettingsStore::save(&path, &second).unwrap();
        assert!(SettingsStore::backup_path(&path).is_file());
        assert!(!sibling_path(&path, ".tmp").exists());

        // Corrupt the primary file; load should recover `first` from `.bak`.
        fs::write(&path, "this is not valid toml [[[[").unwrap();
        let recovered = SettingsStore::load(&path).unwrap();
        assert_eq!(recovered, first);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn load_sanitizes_out_of_range_fields() {
        let dir = std::env::temp_dir().join("plait_settings_store_sanitize_test");
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("settings.toml");

        fs::write(
            &path,
            "blur_percent = 250\nvolume = 9.0\nplayback_speed = 0.1\ndata_limit_value = 0\n",
        )
        .unwrap();

        let loaded = SettingsStore::load(&path).unwrap();
        assert_eq!(loaded.blur_percent, 100);
        assert_eq!(loaded.volume, 1.0);
        assert_eq!(loaded.playback_speed, 0.5);
        assert_eq!(loaded.data_limit_value, 1);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn load_falls_back_to_bak_when_primary_missing_or_empty() {
        let dir = std::env::temp_dir().join(format!(
            "plait_settings_store_missing_empty_bak_test_{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("settings.toml");

        let first = AppSettings {
            theme: ThemeMode::Light,
            blur_percent: 42,
            volume: 0.65,
            playback_speed: 1.5,
            ..AppSettings::default()
        };
        let second = AppSettings {
            theme: ThemeMode::Dark,
            blur_percent: 80,
            volume: 0.9,
            playback_speed: 1.25,
            ..AppSettings::default()
        };
        SettingsStore::save(&path, &first).unwrap();
        SettingsStore::save(&path, &second).unwrap();

        // Empty primary falls back to `.bak`.
        fs::write(&path, "").unwrap();
        assert_eq!(SettingsStore::load(&path).unwrap(), first);

        // Whitespace-only primary falls back to `.bak`.
        fs::write(&path, "   \n\t  ").unwrap();
        assert_eq!(SettingsStore::load(&path).unwrap(), first);

        // Missing primary falls back to `.bak`.
        fs::remove_file(&path).unwrap();
        assert_eq!(SettingsStore::load(&path).unwrap(), first);

        // Missing primary with invalid `.bak` returns defaults.
        fs::write(SettingsStore::backup_path(&path), "   ").unwrap();
        assert_eq!(SettingsStore::load(&path).unwrap(), AppSettings::default());

        // Missing primary with missing `.bak` returns defaults.
        fs::remove_file(SettingsStore::backup_path(&path)).unwrap();
        assert_eq!(SettingsStore::load(&path).unwrap(), AppSettings::default());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn save_does_not_overwrite_valid_bak_with_corrupt_or_empty_primary() {
        let dir = std::env::temp_dir().join(format!(
            "plait_settings_store_preserve_bak_test_{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("settings.toml");
        let bak = SettingsStore::backup_path(&path);

        let first = AppSettings {
            theme: ThemeMode::Light,
            blur_percent: 33,
            ..AppSettings::default()
        };
        let second = AppSettings {
            theme: ThemeMode::Dark,
            blur_percent: 77,
            ..AppSettings::default()
        };
        let third = AppSettings {
            theme: ThemeMode::Light,
            blur_percent: 55,
            ..AppSettings::default()
        };

        SettingsStore::save(&path, &first).unwrap();
        SettingsStore::save(&path, &second).unwrap();

        // Primary is corrupt; saving `third` must not overwrite valid `.bak` (`first`).
        fs::write(&path, "not valid [[[").unwrap();
        SettingsStore::save(&path, &third).unwrap();
        assert_eq!(load_and_parse(&bak).unwrap().sanitized(), first);
        assert_eq!(SettingsStore::load(&path).unwrap(), third);

        // Primary is empty; saving `second` must still not overwrite `.bak` (`first`).
        fs::write(&path, "   ").unwrap();
        SettingsStore::save(&path, &second).unwrap();
        assert_eq!(load_and_parse(&bak).unwrap().sanitized(), first);
        assert_eq!(SettingsStore::load(&path).unwrap(), second);

        let _ = fs::remove_dir_all(&dir);
    }
}
