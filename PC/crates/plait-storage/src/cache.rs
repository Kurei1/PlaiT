//! Disk cache path resolution for original, smart-cropped, and blurred thumbnails.

use std::fs;
use std::path::PathBuf;

/// Cache layout helper for cover art variants.
#[derive(Debug, Clone)]
pub struct ThumbCache {
    cache_dir: PathBuf,
}

impl ThumbCache {
    /// Creates a new thumbnail cache rooted at `cache_dir`.
    pub fn new(cache_dir: PathBuf) -> Self {
        Self { cache_dir }
    }

    /// Returns the root cache directory.
    pub fn root(&self) -> &PathBuf {
        &self.cache_dir
    }

    /// Computes a deterministic filename key from a URL or media ID using FNV-1a 64-bit hash.
    pub fn key_for(key: &str) -> String {
        let mut hash: u64 = 0xcbf29ce484222325;
        for byte in key.as_bytes() {
            hash ^= u64::from(*byte);
            hash = hash.wrapping_mul(0x100000001b3);
        }
        format!("{hash:016x}")
    }

    /// Path for the raw downloaded cover image.
    pub fn original_path(&self, key: &str) -> PathBuf {
        self.cache_dir
            .join("thumbs")
            .join(format!("{}.img", Self::key_for(key)))
    }

    /// Path for the one-time smart square-cropped cover image.
    pub fn cropped_path(&self, key: &str) -> PathBuf {
        self.cache_dir
            .join("thumbs_cropped")
            .join(format!("{}_r1.png", Self::key_for(key)))
    }

    /// Path for the blurred thumbnail at a specific `blur_percent`.
    pub fn blurred_path(&self, key: &str, blur_percent: u8) -> PathBuf {
        self.cache_dir
            .join("thumbs_blurred")
            .join(format!("{}_b{}_r1.png", Self::key_for(key), blur_percent))
    }

    /// Persistent path for a user-uploaded custom playlist cover (always overwrites prior uploads).
    pub fn playlist_cover_path(&self, playlist_id: &str) -> PathBuf {
        self.cache_dir
            .join("playlist_covers")
            .join(format!("{}_r1.png", Self::key_for(playlist_id)))
    }

    /// Removes stale blurred thumbnail variants across `thumbs_blurred` whose blur percent
    /// differs from `active_blur_percent` (leaving originals, cropped covers, and playlist covers intact).
    /// Returns the number of deleted files.
    pub fn prune_old_blur_variants(&self, active_blur_percent: u8) -> usize {
        self.prune_blur_dir(None, active_blur_percent)
    }

    /// Removes stale blurred thumbnail variants for a single `key` whose blur percent
    /// differs from `keep_blur_percent`. Returns the number of deleted files.
    pub fn prune_old_blur_variants_for_key(&self, key: &str, keep_blur_percent: u8) -> usize {
        let target_hash = Self::key_for(key);
        self.prune_blur_dir(Some(target_hash.as_str()), keep_blur_percent)
    }

    /// Deletes the cached custom cover image for `playlist_id` if present.
    /// Returns `true` if a file existed and was removed.
    pub fn remove_playlist_cover(&self, playlist_id: &str) -> bool {
        let path = self.playlist_cover_path(playlist_id);
        if path.is_file() {
            fs::remove_file(path).is_ok()
        } else {
            false
        }
    }

    fn prune_blur_dir(&self, target_hash: Option<&str>, keep_blur_percent: u8) -> usize {
        let dir = self.cache_dir.join("thumbs_blurred");
        let Ok(entries) = fs::read_dir(&dir) else {
            return 0;
        };
        let mut removed = 0usize;
        for entry in entries.flatten() {
            let path = entry.path();
            if !path.is_file() {
                continue;
            }
            let Some(name) = path.file_name().and_then(|s| s.to_str()) else {
                continue;
            };
            let Some((hash, pct)) = parse_blurred_filename(name) else {
                continue;
            };
            if let Some(expected_hash) = target_hash {
                if hash != expected_hash {
                    continue;
                }
            }
            if pct != keep_blur_percent && fs::remove_file(&path).is_ok() {
                removed += 1;
            }
        }
        removed
    }
}

fn parse_blurred_filename(name: &str) -> Option<(&str, u8)> {
    let stem = name.strip_suffix("_r1.png")?;
    let (hash, pct_str) = stem.rsplit_once("_b")?;
    if hash.len() != 16 || !hash.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let pct: u8 = pct_str.parse().ok()?;
    Some((hash, pct))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prune_old_blur_variants_removes_stale_and_keeps_active_and_cropped() {
        let dir = std::env::temp_dir().join("plait_cache_prune_blur_test");
        let _ = fs::remove_dir_all(&dir);
        let cache = ThumbCache::new(dir.clone());

        let orig = cache.original_path("vid_1");
        let cropped = cache.cropped_path("vid_1");
        let b40 = cache.blurred_path("vid_1", 40);
        let b80 = cache.blurred_path("vid_1", 80);
        let b40_other = cache.blurred_path("vid_2", 40);
        let b80_other = cache.blurred_path("vid_2", 80);

        for p in [&orig, &cropped, &b40, &b80, &b40_other, &b80_other] {
            fs::create_dir_all(p.parent().unwrap()).unwrap();
            fs::write(p, b"png").unwrap();
        }

        // Key-scoped prune keeps vid_2 intact and removes vid_1's b40.
        let key_removed = cache.prune_old_blur_variants_for_key("vid_1", 80);
        assert_eq!(key_removed, 1);
        assert!(!b40.exists());
        assert!(b80.exists());
        assert!(b40_other.exists());

        // Global prune to 80% removes remaining 40% variants and leaves active/cropped/original intact.
        let global_removed = cache.prune_old_blur_variants(80);
        assert_eq!(global_removed, 1);
        assert!(!b40_other.exists());
        assert!(b80.is_file());
        assert!(b80_other.is_file());
        assert!(orig.is_file());
        assert!(cropped.is_file());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn remove_playlist_cover_deletes_existing_cover_only() {
        let dir = std::env::temp_dir().join("plait_cache_remove_cover_test");
        let _ = fs::remove_dir_all(&dir);
        let cache = ThumbCache::new(dir.clone());

        assert!(!cache.remove_playlist_cover("pl_missing"));

        let cover = cache.playlist_cover_path("pl_1");
        fs::create_dir_all(cover.parent().unwrap()).unwrap();
        fs::write(&cover, b"cover").unwrap();
        assert!(cover.is_file());

        assert!(cache.remove_playlist_cover("pl_1"));
        assert!(!cover.exists());
        assert!(!cache.remove_playlist_cover("pl_1"));

        let _ = fs::remove_dir_all(&dir);
    }
}
