//! One-time cached thumbnail fetching, smart square crop, and Gaussian blur.

use image::imageops::FilterType;
use image::{DynamicImage, ImageFormat, ImageReader};
use plait_storage::ThumbCache;
use reqwest::StatusCode;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::Duration;
use tokio::sync::Semaphore;

fn http_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(10))
            .user_agent(concat!("PlaiT/", env!("CARGO_PKG_VERSION")))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn download_semaphore() -> &'static Semaphore {
    static SEM: OnceLock<Semaphore> = OnceLock::new();
    SEM.get_or_init(|| Semaphore::new(6))
}

fn looks_like_youtube_id(id: &str) -> bool {
    id.len() == 11
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

#[derive(Debug, PartialEq, Eq)]
enum FetchOutcome {
    Ok(Vec<u8>),
    NotFound,
    NetworkError(String),
}

fn classify_http_status(status: StatusCode) -> Option<FetchOutcome> {
    if status.is_success() {
        return None;
    }
    if matches!(
        status,
        StatusCode::NOT_FOUND | StatusCode::GONE | StatusCode::BAD_REQUEST
    ) {
        Some(FetchOutcome::NotFound)
    } else {
        Some(FetchOutcome::NetworkError(format!(
            "HTTP {}",
            status.as_u16()
        )))
    }
}

fn classify_downloaded_bytes(bytes: Vec<u8>) -> FetchOutcome {
    if bytes.is_empty() {
        FetchOutcome::NotFound
    } else {
        FetchOutcome::Ok(bytes)
    }
}

async fn fetch_bytes(client: &reqwest::Client, url: &str) -> FetchOutcome {
    let resp = match client.get(url).send().await {
        Ok(r) => r,
        Err(e) => return FetchOutcome::NetworkError(e.to_string()),
    };
    if let Some(outcome) = classify_http_status(resp.status()) {
        return outcome;
    }
    match resp.bytes().await {
        Ok(bytes) => classify_downloaded_bytes(bytes.to_vec()),
        Err(e) => FetchOutcome::NetworkError(e.to_string()),
    }
}

fn non_empty_file(path: &Path) -> bool {
    fs::metadata(path)
        .map(|m| m.is_file() && m.len() > 0)
        .unwrap_or(false)
}

fn temp_path_for(dest: &Path) -> PathBuf {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let n = COUNTER.fetch_add(1, Ordering::Relaxed);
    let pid = std::process::id();
    let name = dest
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("thumb");
    dest.with_file_name(format!("{name}.{pid}.{n}.tmp"))
}

fn atomic_write_bytes(dest: &Path, bytes: &[u8]) -> bool {
    if bytes.is_empty() {
        return false;
    }
    if let Some(parent) = dest.parent() {
        if fs::create_dir_all(parent).is_err() {
            return false;
        }
    }
    let tmp = temp_path_for(dest);
    let write_res = (|| -> std::io::Result<()> {
        let mut file = fs::File::create(&tmp)?;
        file.write_all(bytes)?;
        file.flush()?;
        Ok(())
    })();
    if write_res.is_err() {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    if fs::rename(&tmp, dest).is_err() {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    true
}

fn atomic_save_png(img: &DynamicImage, dest: &Path) -> bool {
    if img.width() == 0 || img.height() == 0 {
        return false;
    }
    if let Some(parent) = dest.parent() {
        if fs::create_dir_all(parent).is_err() {
            return false;
        }
    }
    let tmp = temp_path_for(dest);
    let write_res = (|| -> std::io::Result<()> {
        let file = fs::File::create(&tmp)?;
        let mut writer = std::io::BufWriter::new(file);
        img.write_to(&mut writer, ImageFormat::Png)
            .map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, e))?;
        writer.flush()?;
        Ok(())
    })();
    if write_res.is_err() {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    if !non_empty_file(&tmp) {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    if fs::rename(&tmp, dest).is_err() {
        let _ = fs::remove_file(&tmp);
        return false;
    }
    true
}

async fn spawn_prepare_cover(
    cache: ThumbCache,
    orig: PathBuf,
    key: String,
    blur: bool,
    blur_percent: u8,
) -> Option<PathBuf> {
    tokio::task::spawn_blocking(move || {
        prepare_cover_image(&cache, &orig, &key, blur, blur_percent)
    })
    .await
    .ok()
    .flatten()
}

async fn spawn_save_and_prepare(
    cache: ThumbCache,
    orig: PathBuf,
    key: String,
    blur: bool,
    blur_percent: u8,
    bytes: Vec<u8>,
) -> Option<PathBuf> {
    tokio::task::spawn_blocking(move || {
        if !atomic_write_bytes(&orig, &bytes) {
            return None;
        }
        if let Some(out) = prepare_cover_image(&cache, &orig, &key, blur, blur_percent) {
            return Some(out);
        }
        let _ = fs::remove_file(&orig);
        None
    })
    .await
    .ok()
    .flatten()
}

/// Downloads a remote cover image (if needed), crops to square, and optionally blurs it.
pub async fn download_and_prepare_thumb(
    cache: ThumbCache,
    url: String,
    key: String,
    blur: bool,
    blur_percent: u8,
) -> Option<PathBuf> {
    let target = if blur && blur_percent > 0 {
        cache.blurred_path(&key, blur_percent)
    } else {
        cache.cropped_path(&key)
    };
    if non_empty_file(&target) {
        return Some(target);
    }

    let _permit = download_semaphore().acquire().await.ok()?;

    let orig = cache.original_path(&key);
    if non_empty_file(&orig) {
        if let Some(out) =
            spawn_prepare_cover(cache.clone(), orig.clone(), key.clone(), blur, blur_percent)
                .await
        {
            return Some(out);
        }
        let _ = fs::remove_file(&orig);
    }

    let client = http_client();
    match fetch_bytes(client, &url).await {
        FetchOutcome::Ok(bytes) => {
            if let Some(out) = spawn_save_and_prepare(
                cache.clone(),
                orig.clone(),
                key.clone(),
                blur,
                blur_percent,
                bytes,
            )
            .await
            {
                return Some(out);
            }
        }
        FetchOutcome::NotFound => {}
        FetchOutcome::NetworkError(err) => {
            tracing::debug!(url = %url, error = %err, "Thumbnail download failed");
            return None;
        }
    }

    if looks_like_youtube_id(&key) {
        let fallback = format!("https://i.ytimg.com/vi/{key}/hqdefault.jpg");
        if fallback != url {
            match fetch_bytes(client, &fallback).await {
                FetchOutcome::Ok(bytes) => {
                    if let Some(out) = spawn_save_and_prepare(
                        cache,
                        orig,
                        key,
                        blur,
                        blur_percent,
                        bytes,
                    )
                    .await
                    {
                        return Some(out);
                    }
                }
                FetchOutcome::NotFound => {}
                FetchOutcome::NetworkError(err) => {
                    tracing::debug!(url = %fallback, error = %err, "YouTube fallback thumbnail download failed");
                }
            }
        }
    }

    None
}

fn decode_valid_image(source_path: &Path) -> Option<DynamicImage> {
    if !non_empty_file(source_path) {
        return None;
    }
    // Guess format from magic bytes because cached original files use a `.img` extension.
    let img = ImageReader::open(source_path)
        .ok()?
        .with_guessed_format()
        .ok()?
        .decode()
        .ok()?;
    if img.width() == 0 || img.height() == 0 {
        return None;
    }
    Some(img)
}

/// Crops to square and optionally blurs an existing image file, caching the result on disk.
pub fn prepare_cover_image(
    cache: &ThumbCache,
    source_path: &Path,
    key: &str,
    blur: bool,
    blur_percent: u8,
) -> Option<PathBuf> {
    if !non_empty_file(source_path) {
        return None;
    }

    let out_path = if blur && blur_percent > 0 {
        cache.blurred_path(key, blur_percent)
    } else {
        cache.cropped_path(key)
    };
    if non_empty_file(&out_path) {
        return Some(out_path);
    }

    let img = decode_valid_image(source_path)?;
    let cropped = smart_square_crop(&img)?;
    let blurred = if blur && blur_percent > 0 {
        let sigma = (f32::from(blur_percent) / 100.0) * 18.0;
        cropped.blur(sigma.max(0.5))
    } else {
        cropped
    };
    let final_img = apply_rounded_corners(blurred, 34.0);

    if atomic_save_png(&final_img, &out_path) {
        if blur && blur_percent > 0 {
            cache.prune_old_blur_variants_for_key(key, blur_percent);
        }
        Some(out_path)
    } else {
        None
    }
}

/// Copies, square-crops, rounds, and saves a user-chosen image as a playlist's persistent cover.
/// Always overwrites the playlist's previous uploaded cover so no orphaned files remain and deleting
/// the original file does not affect the playlist.
pub fn prepare_custom_playlist_cover(
    cache: &ThumbCache,
    source_path: &Path,
    playlist_id: &str,
) -> Option<PathBuf> {
    let img = decode_valid_image(source_path)?;
    let cropped = smart_square_crop(&img)?;
    let rounded = apply_rounded_corners(cropped, 34.0);
    let out_path = cache.playlist_cover_path(playlist_id);
    if atomic_save_png(&rounded, &out_path) {
        Some(out_path)
    } else {
        None
    }
}

fn smart_square_crop(img: &DynamicImage) -> Option<DynamicImage> {
    let w = img.width();
    let h = img.height();
    if w == 0 || h == 0 {
        return None;
    }
    let side = w.min(h);
    let x = (w - side) / 2;
    let y = (h - side) / 2;
    Some(
        img.crop_imm(x, y, side, side)
            .resize_exact(240, 240, FilterType::Triangle),
    )
}

/// Bakes anti-aliased rounded corners into the cover alpha channel so `iced::widget::image` renders smoothly.
fn apply_rounded_corners(img: DynamicImage, radius: f32) -> DynamicImage {
    let mut rgba = img.to_rgba8();
    let (w, h) = rgba.dimensions();
    let half_w = w as f32 * 0.5;
    let half_h = h as f32 * 0.5;
    let r = radius.min(half_w).min(half_h);
    let inner_x = half_w - r;
    let inner_y = half_h - r;

    for (x, y, px) in rgba.enumerate_pixels_mut() {
        let px_x = (x as f32 + 0.5 - half_w).abs() - inner_x;
        let px_y = (y as f32 + 0.5 - half_h).abs() - inner_y;
        let outside = px_x.max(0.0).hypot(px_y.max(0.0));
        let inside = px_x.max(px_y).min(0.0);
        let dist = outside + inside - r;
        let coverage = (0.75 - dist).clamp(0.0, 1.5) / 1.5;
        if coverage <= 0.0 {
            px[3] = 0;
        } else if coverage < 1.0 {
            px[3] = (f32::from(px[3]) * coverage).round() as u8;
        }
    }
    DynamicImage::ImageRgba8(rgba)
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{Rgba, RgbaImage};

    #[test]
    fn looks_like_youtube_id_requires_exact_11_valid_chars() {
        assert!(looks_like_youtube_id("dQw4w9WgXcQ"));
        assert!(looks_like_youtube_id("jQnk370NXcI"));
        assert!(looks_like_youtube_id("abc_123-XYZ"));
        assert!(looks_like_youtube_id("___________"));
        assert!(looks_like_youtube_id("-----------"));

        // Rejects wrong lengths (10, 12, empty)
        assert!(!looks_like_youtube_id(""));
        assert!(!looks_like_youtube_id("dQw4w9WgXc"));
        assert!(!looks_like_youtube_id("dQw4w9WgXcQa"));

        // Rejects invalid characters even at length 11
        assert!(!looks_like_youtube_id("dQw4w9WgXc!"));
        assert!(!looks_like_youtube_id("dQw4w9WgXc "));
        assert!(!looks_like_youtube_id("dQw4w9WgXc/"));
        assert!(!looks_like_youtube_id("local:12345"));
        assert!(!looks_like_youtube_id("éQw4w9WgXc"));
    }

    #[test]
    fn fetch_outcome_classifies_http_status_and_bytes() {
        assert_eq!(classify_http_status(StatusCode::OK), None);
        assert_eq!(
            classify_http_status(StatusCode::NOT_FOUND),
            Some(FetchOutcome::NotFound)
        );
        assert_eq!(
            classify_http_status(StatusCode::GONE),
            Some(FetchOutcome::NotFound)
        );
        assert_eq!(
            classify_http_status(StatusCode::BAD_REQUEST),
            Some(FetchOutcome::NotFound)
        );
        assert!(matches!(
            classify_http_status(StatusCode::INTERNAL_SERVER_ERROR),
            Some(FetchOutcome::NetworkError(_))
        ));
        assert!(matches!(
            classify_http_status(StatusCode::BAD_GATEWAY),
            Some(FetchOutcome::NetworkError(_))
        ));
        assert!(matches!(
            classify_http_status(StatusCode::SERVICE_UNAVAILABLE),
            Some(FetchOutcome::NetworkError(_))
        ));
        assert!(matches!(
            classify_http_status(StatusCode::TOO_MANY_REQUESTS),
            Some(FetchOutcome::NetworkError(_))
        ));

        assert_eq!(classify_downloaded_bytes(Vec::new()), FetchOutcome::NotFound);
        assert_eq!(
            classify_downloaded_bytes(vec![0x89, 0x50, 0x4E, 0x47]),
            FetchOutcome::Ok(vec![0x89, 0x50, 0x4E, 0x47])
        );
    }

    #[test]
    fn zero_byte_and_zero_dimension_guards_reject_invalid_images() {
        let dir = std::env::temp_dir().join("plait_thumb_zero_guard_test");
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cache = ThumbCache::new(dir.clone());
        let empty_src = dir.join("empty.img");
        fs::write(&empty_src, &[]).unwrap();

        assert!(prepare_cover_image(&cache, &empty_src, "dQw4w9WgXcQ", false, 0).is_none());
        assert!(!cache.cropped_path("dQw4w9WgXcQ").exists());
        assert!(prepare_custom_playlist_cover(&cache, &empty_src, "pl_empty").is_none());
        assert!(!cache.playlist_cover_path("pl_empty").exists());
        assert!(!atomic_write_bytes(&dir.join("never.img"), &[]));
        assert!(!dir.join("never.img").exists());

        let zero_w = DynamicImage::ImageRgba8(RgbaImage::new(0, 64));
        let zero_h = DynamicImage::ImageRgba8(RgbaImage::new(64, 0));
        let zero_both = DynamicImage::ImageRgba8(RgbaImage::new(0, 0));
        assert!(smart_square_crop(&zero_w).is_none());
        assert!(smart_square_crop(&zero_h).is_none());
        assert!(smart_square_crop(&zero_both).is_none());
        assert!(!atomic_save_png(&zero_w, &dir.join("zero_w.png")));
        assert!(!dir.join("zero_w.png").exists());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn decodes_img_extension_by_magic_bytes_and_crops() {
        let dir = std::env::temp_dir().join("plait_thumb_magic_test");
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cache = ThumbCache::new(dir.clone());
        let orig = cache.original_path("test_vid");
        fs::create_dir_all(orig.parent().unwrap()).unwrap();

        // Write valid PNG bytes under a `.img` filename (no `.png` extension).
        let mut raw = RgbaImage::new(320, 180);
        for px in raw.pixels_mut() {
            *px = Rgba([120, 80, 240, 255]);
        }
        let mut buf = std::io::Cursor::new(Vec::new());
        DynamicImage::ImageRgba8(raw)
            .write_to(&mut buf, ImageFormat::Png)
            .unwrap();
        fs::write(&orig, buf.into_inner()).unwrap();

        let out = prepare_cover_image(&cache, &orig, "test_vid", false, 80)
            .expect("should decode .img via magic bytes");
        assert!(out.is_file());
        let decoded = image::open(&out).unwrap();
        assert_eq!(decoded.width(), 240);
        assert_eq!(decoded.height(), 240);
        let rgba = decoded.to_rgba8();
        assert_eq!(rgba.get_pixel(0, 0)[3], 0);
        assert_eq!(rgba.get_pixel(120, 120)[3], 255);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn custom_playlist_cover_persists_and_overwrites_previous() {
        let dir = std::env::temp_dir().join("plait_custom_playlist_cover_test");
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cache = ThumbCache::new(dir.clone());
        let src1 = dir.join("user_pic_1.png");
        let src2 = dir.join("user_pic_2.png");

        let make_png = |path: &Path, rgb: [u8; 3]| {
            let mut raw = RgbaImage::new(300, 200);
            for px in raw.pixels_mut() {
                *px = Rgba([rgb[0], rgb[1], rgb[2], 255]);
            }
            DynamicImage::ImageRgba8(raw).save(path).unwrap();
        };

        make_png(&src1, [20, 200, 100]);
        let out1 = prepare_custom_playlist_cover(&cache, &src1, "pl_test")
            .expect("first custom cover should save");
        assert!(out1.is_file());
        // Deleting original user file leaves saved cover intact.
        fs::remove_file(&src1).unwrap();
        assert!(out1.is_file());
        let first_center = image::open(&out1).unwrap().to_rgba8().get_pixel(120, 120)[0];
        assert!(first_center < 40);

        // Uploading a second image overwrites the exact same path cleanly.
        make_png(&src2, [230, 50, 40]);
        let out2 = prepare_custom_playlist_cover(&cache, &src2, "pl_test")
            .expect("second custom cover should overwrite");
        assert_eq!(out1, out2);
        let second_px = image::open(&out2).unwrap().to_rgba8();
        assert!(second_px.get_pixel(120, 120)[0] > 200);
        assert_eq!(second_px.get_pixel(0, 0)[3], 0);

        let _ = fs::remove_dir_all(&dir);
    }
}
