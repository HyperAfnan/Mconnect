use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use image::codecs::jpeg::JpegEncoder;
use image::imageops::FilterType;
use image::{DynamicImage, ImageFormat, Rgb, RgbImage};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use uuid::Uuid;

pub const FRAME_CLIPBOARD_IMAGE: u8 = 0x04;
pub const IMAGE_CHUNK_HEADER_BYTES: usize = 1 + 16 + 4; // prefix + 16B UUID + u32 BE seq
pub const IMAGE_CHUNK_BYTES: usize = 32 * 1024; // 32 KiB payload per frame
pub const MAX_IMAGE_BINARY_FRAME_BYTES: usize = IMAGE_CHUNK_HEADER_BYTES + IMAGE_CHUNK_BYTES;

pub const DEFAULT_MAX_IMAGE_BYTES: usize = 10 * 1024 * 1024; // 10 MiB
pub const DEFAULT_MAX_RAW_IMAGE_BYTES: usize = 50 * 1024 * 1024; // 50 MiB
pub const HARD_MAX_IMAGE_BYTES: usize = 25 * 1024 * 1024; // 25 MiB config ceiling
pub const TRANSFER_INACTIVITY_TIMEOUT: Duration = Duration::from_secs(15);

pub const UDS_KIND_TEXT: u8 = 0x01;
pub const UDS_KIND_IMAGE: u8 = 0x02;
const MAX_UDS_MIME_BYTES: usize = 128;

pub const ALLOWED_IMAGE_MIMES: &[&str] = &[
    "image/png",
    "image/jpeg",
    "image/webp",
    "image/gif",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SelectedMime {
    Sensitive,
    Text(String),
    Image(String),
    None,
}

/// Returns true if the MIME type is in the strict clipboard image allowlist.
/// Explicitly excludes `image/svg+xml` and all other active/scriptable formats.
pub fn is_allowed_image_mime(mime: &str) -> bool {
    let base = normalize_mime(mime);
    ALLOWED_IMAGE_MIMES.contains(&base.as_str())
}

pub fn normalize_mime(mime: &str) -> String {
    mime.split(';')
        .next()
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase()
}

fn is_plain_text_mime(mime: &str) -> bool {
    let base = normalize_mime(mime);
    base == "text/plain" || base == "utf8_string" || base == "text"
}

/// Scans `wl-paste --list-types` output in strict FIFO order (no cross-type priority).
/// Security check runs across ALL offered lines first so a sensitive hint anywhere
/// suppresses the entire selection regardless of ordering.
pub fn select_first_supported_mime(types_output: &str, sync_images: bool) -> SelectedMime {
    for line in types_output.lines() {
        let trimmed = line.trim();
        if trimmed.contains("passwordManagerHint")
            || trimmed == "text/x-moz-password"
            || trimmed == "application/x-secret"
        {
            return SelectedMime::Sensitive;
        }
    }

    for line in types_output.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if is_plain_text_mime(trimmed) {
            return SelectedMime::Text(trimmed.to_string());
        }
        if sync_images && is_allowed_image_mime(trimmed) {
            return SelectedMime::Image(normalize_mime(trimmed));
        }
    }

    SelectedMime::None
}

/// Validates leading magic bytes against the claimed allowlisted image MIME type.
pub fn validate_image_magic(mime: &str, bytes: &[u8]) -> bool {
    match normalize_mime(mime).as_str() {
        "image/png" => bytes.len() >= 8 && bytes.starts_with(b"\x89PNG\r\n\x1a\n"),
        "image/jpeg" => bytes.len() >= 3 && bytes.starts_with(b"\xFF\xD8\xFF"),
        "image/gif" => bytes.len() >= 6 && (bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a")),
        "image/webp" => {
            bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP"
        }
        _ => false,
    }
}

pub fn compute_sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    hex_encode(&digest)
}

fn hex_encode(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

pub fn is_valid_sha256_hex(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit())
}

pub fn format_image_snippet(mime: &str, size_bytes: u64) -> String {
    let label = match normalize_mime(mime).as_str() {
        "image/png" => "PNG",
        "image/jpeg" => "JPEG",
        "image/webp" => "WebP",
        "image/gif" => "GIF",
        _ => "IMG",
    };
    let size_str = if size_bytes >= 1024 * 1024 {
        format!("{:.1} MB", size_bytes as f64 / (1024.0 * 1024.0))
    } else if size_bytes >= 1024 {
        format!("{:.0} KB", (size_bytes as f64 / 1024.0).max(1.0))
    } else {
        format!("{size_bytes} B")
    };
    format!("[Image · {label} · {size_str}]")
}

pub fn encode_image_chunk(transfer_id: Uuid, seq: u32, payload: &[u8]) -> Vec<u8> {
    let mut frame = Vec::with_capacity(IMAGE_CHUNK_HEADER_BYTES + payload.len());
    frame.push(FRAME_CLIPBOARD_IMAGE);
    frame.extend_from_slice(transfer_id.as_bytes());
    frame.extend_from_slice(&seq.to_be_bytes());
    frame.extend_from_slice(payload);
    frame
}

pub fn decode_image_chunk(frame: &[u8]) -> Option<(Uuid, u32, &[u8])> {
    if frame.len() <= IMAGE_CHUNK_HEADER_BYTES || frame.len() > MAX_IMAGE_BINARY_FRAME_BYTES {
        return None;
    }
    if frame[0] != FRAME_CLIPBOARD_IMAGE {
        return None;
    }
    let id_bytes: [u8; 16] = frame[1..17].try_into().ok()?;
    let seq_bytes: [u8; 4] = frame[17..21].try_into().ok()?;
    Some((
        Uuid::from_bytes(id_bytes),
        u32::from_be_bytes(seq_bytes),
        &frame[IMAGE_CHUNK_HEADER_BYTES..],
    ))
}

fn image_format_for_mime(mime: &str) -> Option<ImageFormat> {
    match normalize_mime(mime).as_str() {
        "image/png" => Some(ImageFormat::Png),
        "image/jpeg" => Some(ImageFormat::Jpeg),
        "image/webp" => Some(ImageFormat::WebP),
        "image/gif" => Some(ImageFormat::Gif),
        _ => None,
    }
}

fn flatten_to_rgb_white(img: &DynamicImage) -> RgbImage {
    let rgba = img.to_rgba8();
    let (w, h) = rgba.dimensions();
    let mut rgb = RgbImage::new(w, h);
    for (x, y, px) in rgba.enumerate_pixels() {
        let a = px[3] as u32;
        let inv = 255 - a;
        let r = ((px[0] as u32 * a + 255 * inv) / 255) as u8;
        let g = ((px[1] as u32 * a + 255 * inv) / 255) as u8;
        let b = ((px[2] as u32 * a + 255 * inv) / 255) as u8;
        rgb.put_pixel(x, y, Rgb([r, g, b]));
    }
    rgb
}

fn encode_jpeg_bytes(rgb: &RgbImage, quality: u8) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    let mut encoder = JpegEncoder::new_with_quality(&mut out, quality);
    encoder
        .encode(
            rgb.as_raw(),
            rgb.width(),
            rgb.height(),
            image::ExtendedColorType::Rgb8,
        )
        .map_err(|e| format!("JPEG encode failed: {e}"))?;
    Ok(out)
}

/// Lossless pass-through when `bytes.len() <= max_bytes`.
/// When `bytes.len() > max_bytes`, decodes with `image` crate and applies a
/// dimension + JPEG quality ladder until the output fits within `max_bytes`.
pub fn compress_image_to_limit(
    bytes: Vec<u8>,
    mime: &str,
    max_bytes: usize,
) -> Result<(Vec<u8>, String, bool), String> {
    let norm_mime = normalize_mime(mime);
    if !is_allowed_image_mime(&norm_mime) {
        return Err(format!("Unsupported clipboard image MIME type: {norm_mime}"));
    }
    if !validate_image_magic(&norm_mime, &bytes) {
        return Err(format!(
            "Clipboard image bytes do not match claimed MIME type {norm_mime}"
        ));
    }
    if bytes.len() <= max_bytes {
        return Ok((bytes, norm_mime, false));
    }

    let format = image_format_for_mime(&norm_mime)
        .ok_or_else(|| format!("Unsupported image decoder MIME: {norm_mime}"))?;
    let decoded = image::load_from_memory_with_format(&bytes, format)
        .map_err(|e| format!("Failed to decode {norm_mime} for compression: {e}"))?;
    drop(bytes);

    let max_dims: [Option<u32>; 4] = [None, Some(2560), Some(1920), Some(1280)];
    let qualities: [u8; 4] = [85, 72, 58, 45];
    let (orig_w, orig_h) = (decoded.width(), decoded.height());

    for dim_opt in max_dims {
        let candidate = match dim_opt {
            Some(max_dim) if orig_w > max_dim || orig_h > max_dim => {
                decoded.resize(max_dim, max_dim, FilterType::Triangle)
            }
            Some(_) => continue,
            None => decoded.clone(),
        };
        let rgb = flatten_to_rgb_white(&candidate);
        for q in qualities {
            let encoded = encode_jpeg_bytes(&rgb, q)?;
            if encoded.len() <= max_bytes {
                return Ok((encoded, "image/jpeg".to_string(), true));
            }
        }
    }

    Err(format!(
        "Unable to compress clipboard image below {} bytes",
        max_bytes
    ))
}

pub fn clipboard_image_temp_dir() -> PathBuf {
    let dir = crate::runtime_state::resolve_secure_runtime_dir().join("mconnect-clipboard");
    ensure_private_dir(&dir);
    dir
}

pub fn ensure_private_dir(dir: &Path) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
        let mut builder = fs::DirBuilder::new();
        builder.recursive(true);
        builder.mode(0o700);
        let _ = builder.create(dir);
        let _ = fs::set_permissions(dir, fs::Permissions::from_mode(0o700));
    }
    #[cfg(not(unix))]
    {
        let _ = fs::create_dir_all(dir);
    }
}

pub fn clear_temp_dir(dir: &Path) {
    if let Ok(entries) = fs::read_dir(dir) {
        for entry in entries.flatten() {
            let _ = fs::remove_file(entry.path());
        }
    }
}

fn open_private_temp_file(path: &Path) -> Result<File, String> {
    let mut opts = OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    opts.open(path)
        .map_err(|e| format!("Failed to create clipboard temp file: {e}"))
}

/// Completed verified image backed by a `0600` temp file. Automatically deleted on drop.
#[derive(Debug)]
pub struct CompletedImageTransfer {
    pub transfer_id: Uuid,
    pub mime: String,
    pub size_bytes: usize,
    pub sha256: String,
    pub path: PathBuf,
}

impl Drop for CompletedImageTransfer {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.path);
    }
}

/// Bounded streaming state machine for one inbound clipboard image transfer.
pub struct InboundImageTransfer {
    pub transfer_id: Uuid,
    pub mime: String,
    pub expected_size: usize,
    pub expected_sha256: String,
    pub chunk_size: usize,
    pub total_chunks: u32,
    pub next_seq: u32,
    pub received_bytes: usize,
    hasher: Sha256,
    file: Option<File>,
    temp_path: PathBuf,
    last_activity: Instant,
    finalized: bool,
}

impl InboundImageTransfer {
    #[allow(clippy::too_many_arguments)]
    pub fn begin(
        temp_dir: &Path,
        transfer_id: Uuid,
        mime: &str,
        expected_size: usize,
        expected_sha256: &str,
        chunk_size: usize,
        total_chunks: u32,
        _timestamp: u64,
        max_image_bytes: usize,
    ) -> Result<Self, String> {
        let norm_mime = normalize_mime(mime);
        if !is_allowed_image_mime(&norm_mime) {
            return Err(format!("Disallowed image MIME type '{norm_mime}'"));
        }
        if expected_size == 0 || expected_size > max_image_bytes {
            return Err(format!(
                "Image size {expected_size} exceeds limit {max_image_bytes}"
            ));
        }
        if !is_valid_sha256_hex(expected_sha256) {
            return Err("Invalid SHA-256 digest in clipboard_image_offer".to_string());
        }
        if chunk_size == 0 || chunk_size > IMAGE_CHUNK_BYTES {
            return Err(format!(
                "Invalid chunk_size {chunk_size} (must be 1..={IMAGE_CHUNK_BYTES})"
            ));
        }
        let expected_chunks = expected_size.div_ceil(chunk_size);
        if total_chunks as usize != expected_chunks {
            return Err(format!(
                "total_chunks mismatch: got {total_chunks}, expected {expected_chunks}"
            ));
        }

        ensure_private_dir(temp_dir);
        let temp_path = temp_dir.join(format!("{}.part", transfer_id.simple()));
        if temp_path.exists() {
            let _ = fs::remove_file(&temp_path);
        }
        let file = open_private_temp_file(&temp_path)?;

        Ok(Self {
            transfer_id,
            mime: norm_mime,
            expected_size,
            expected_sha256: expected_sha256.to_ascii_lowercase(),
            chunk_size,
            total_chunks,
            next_seq: 0,
            received_bytes: 0,
            hasher: Sha256::new(),
            file: Some(file),
            temp_path,
            last_activity: Instant::now(),
            finalized: false,
        })
    }

    pub fn is_expired(&self, now: Instant, timeout: Duration) -> bool {
        now.saturating_duration_since(self.last_activity) > timeout
    }

    pub fn append_chunk(&mut self, seq: u32, payload: &[u8]) -> Result<(), String> {
        if seq != self.next_seq {
            return Err(format!(
                "Out-of-order chunk seq: got {seq}, expected {}",
                self.next_seq
            ));
        }
        if seq >= self.total_chunks {
            return Err(format!(
                "Unexpected extra chunk seq {seq} >= total_chunks {}",
                self.total_chunks
            ));
        }
        if payload.is_empty() || payload.len() > self.chunk_size {
            return Err(format!(
                "Invalid chunk length {} (chunk_size={})",
                payload.len(),
                self.chunk_size
            ));
        }
        let new_total = self
            .received_bytes
            .checked_add(payload.len())
            .ok_or_else(|| "Received byte counter overflow".to_string())?;
        if new_total > self.expected_size {
            return Err(format!(
                "Received bytes {new_total} exceed offered size {}",
                self.expected_size
            ));
        }
        if seq == 0 && !validate_image_magic(&self.mime, payload) {
            return Err(format!(
                "Image magic bytes do not match claimed MIME '{}'",
                self.mime
            ));
        }

        let file = self
            .file
            .as_mut()
            .ok_or_else(|| "Transfer file handle missing".to_string())?;
        file.write_all(payload)
            .map_err(|e| format!("Failed writing clipboard image chunk: {e}"))?;
        self.hasher.update(payload);
        self.received_bytes = new_total;
        self.next_seq += 1;
        self.last_activity = Instant::now();
        Ok(())
    }

    pub fn is_complete(&self) -> bool {
        self.received_bytes == self.expected_size && self.next_seq == self.total_chunks
    }

    pub fn finalize(mut self) -> Result<CompletedImageTransfer, String> {
        if !self.is_complete() {
            return Err(format!(
                "Cannot finalize incomplete transfer ({}/{} bytes)",
                self.received_bytes, self.expected_size
            ));
        }
        if let Some(mut file) = self.file.take() {
            file.flush()
                .map_err(|e| format!("Failed flushing clipboard image temp file: {e}"))?;
        }
        let actual_sha = hex_encode(&self.hasher.clone().finalize());
        if !crate::pairing::constant_time_eq(&self.expected_sha256, &actual_sha) {
            return Err("SHA-256 mismatch on received clipboard image".to_string());
        }

        self.finalized = true;
        let path = self.temp_path.clone();
        Ok(CompletedImageTransfer {
            transfer_id: self.transfer_id,
            mime: self.mime.clone(),
            size_bytes: self.received_bytes,
            sha256: actual_sha,
            path,
        })
    }
}

impl Drop for InboundImageTransfer {
    fn drop(&mut self) {
        let _ = self.file.take();
        if !self.finalized {
            let _ = fs::remove_file(&self.temp_path);
        }
    }
}

/// Writes a framed local UDS payload: `[kind: u8][mime_len: u16 BE][mime bytes][payload bytes]`.
pub async fn write_uds_frame<W: AsyncWriteExt + Unpin>(
    writer: &mut W,
    kind: u8,
    mime: &str,
    payload: &[u8],
) -> std::io::Result<()> {
    let mime_bytes = mime.as_bytes();
    if mime_bytes.len() > MAX_UDS_MIME_BYTES {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidInput,
            "MIME type exceeds UDS header limit",
        ));
    }
    let mut header = Vec::with_capacity(3 + mime_bytes.len());
    header.push(kind);
    header.extend_from_slice(&(mime_bytes.len() as u16).to_be_bytes());
    header.extend_from_slice(mime_bytes);
    writer.write_all(&header).await?;
    writer.write_all(payload).await?;
    writer.flush().await
}

/// Reads a framed local UDS payload, enforcing separate bounds for text vs image kinds.
pub async fn read_uds_frame<R: AsyncReadExt + Unpin>(
    reader: &mut R,
    max_text_bytes: usize,
    max_image_bytes: usize,
) -> std::io::Result<Option<(u8, String, Vec<u8>)>> {
    let mut prefix = [0u8; 3];
    match reader.read_exact(&mut prefix).await {
        Ok(_) => {}
        Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => return Ok(None),
        Err(e) => return Err(e),
    }

    let kind = prefix[0];
    let mime_len = u16::from_be_bytes([prefix[1], prefix[2]]) as usize;
    if mime_len > MAX_UDS_MIME_BYTES {
        return Ok(None);
    }
    let max_payload = match kind {
        UDS_KIND_TEXT => max_text_bytes,
        UDS_KIND_IMAGE => max_image_bytes,
        _ => return Ok(None),
    };

    let mut mime_buf = vec![0u8; mime_len];
    reader.read_exact(&mut mime_buf).await?;
    let Ok(mime) = String::from_utf8(mime_buf) else {
        return Ok(None);
    };

    let mut payload = Vec::new();
    let mut take = reader.take(max_payload.saturating_add(1) as u64);
    take.read_to_end(&mut payload).await?;
    if payload.is_empty() || payload.len() > max_payload {
        return Ok(None);
    }

    Ok(Some((kind, mime, payload)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::codecs::png::PngEncoder;
    use image::{ImageEncoder, RgbaImage};

    fn make_temp_dir(label: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("mconnect-clipimg-{label}-{}", Uuid::new_v4()));
        ensure_private_dir(&dir);
        dir
    }

    fn tiny_png() -> Vec<u8> {
        let img = RgbaImage::from_fn(4, 4, |x, y| image::Rgba([(x * 50) as u8, (y * 50) as u8, 128, 255]));
        let mut out = Vec::new();
        PngEncoder::new(&mut out)
            .write_image(img.as_raw(), 4, 4, image::ExtendedColorType::Rgba8)
            .unwrap();
        out
    }

    #[test]
    fn test_fifo_mime_selection_and_sensitive_check() {
        // Sensitive anywhere overrides FIFO
        assert_eq!(
            select_first_supported_mime("image/png\ntext/plain\nx-kde-passwordManagerHint\n", true),
            SelectedMime::Sensitive
        );
        // FIFO: image offered before text wins
        assert_eq!(
            select_first_supported_mime("text/html\nimage/png\ntext/plain\n", true),
            SelectedMime::Image("image/png".to_string())
        );
        // FIFO: text offered before image wins
        assert_eq!(
            select_first_supported_mime("text/plain;charset=utf-8\nimage/png\n", true),
            SelectedMime::Text("text/plain;charset=utf-8".to_string())
        );
        // Disallowed SVG is skipped in FIFO order
        assert_eq!(
            select_first_supported_mime("image/svg+xml\nimage/webp\n", true),
            SelectedMime::Image("image/webp".to_string())
        );
        // Images disabled skips image MIME
        assert_eq!(
            select_first_supported_mime("image/png\ntext/plain\n", false),
            SelectedMime::Text("text/plain".to_string())
        );
    }

    #[test]
    fn test_magic_bytes_validation() {
        let png = tiny_png();
        assert!(validate_image_magic("image/png", &png));
        assert!(!validate_image_magic("image/jpeg", &png));
        assert!(!validate_image_magic("image/svg+xml", b"<svg></svg>"));
        assert!(validate_image_magic("image/jpeg", b"\xFF\xD8\xFF\xE0\x00"));
        assert!(validate_image_magic("image/gif", b"GIF89a\x01\x00"));
        assert!(validate_image_magic("image/webp", b"RIFF\x12\x00\x00\x00WEBP"));
        assert!(!validate_image_magic("image/webp", b"RIFF\x12\x00\x00\x00WAVE"));
    }

    #[test]
    fn test_binary_chunk_encode_decode_roundtrip() {
        let id = Uuid::new_v4();
        let data = vec![0xAB; 128];
        let frame = encode_image_chunk(id, 42, &data);
        assert_eq!(frame.len(), IMAGE_CHUNK_HEADER_BYTES + 128);
        let (dec_id, dec_seq, dec_payload) = decode_image_chunk(&frame).expect("valid chunk");
        assert_eq!(dec_id, id);
        assert_eq!(dec_seq, 42);
        assert_eq!(dec_payload, data.as_slice());

        // Truncated header / wrong prefix rejected
        assert!(decode_image_chunk(&frame[..IMAGE_CHUNK_HEADER_BYTES]).is_none());
        let mut wrong = frame.clone();
        wrong[0] = 0x02;
        assert!(decode_image_chunk(&wrong).is_none());
    }

    #[test]
    fn test_compress_passthrough_and_jpeg_ladder() {
        let png = tiny_png();
        let len = png.len();
        let (out, mime, compressed) = compress_image_to_limit(png.clone(), "image/png", len + 1024).unwrap();
        assert!(!compressed);
        assert_eq!(mime, "image/png");
        assert_eq!(out, png);

        // Noisy high-res image forces dimension + JPEG ladder compression below budget
        let img = RgbaImage::from_fn(1400, 1000, |x, y| {
            let v = ((x.wrapping_mul(2654435761) ^ y.wrapping_mul(2246822519)) & 0xFF) as u8;
            image::Rgba([v, v.wrapping_mul(3), v.wrapping_add(77), 200])
        });
        let mut big_png = Vec::new();
        PngEncoder::new(&mut big_png)
            .write_image(img.as_raw(), 1400, 1000, image::ExtendedColorType::Rgba8)
            .unwrap();
        assert!(big_png.len() > 1_000_000);
        let (comp, comp_mime, did_compress) =
            compress_image_to_limit(big_png, "image/png", 800_000).unwrap();
        assert!(did_compress);
        assert_eq!(comp_mime, "image/jpeg");
        assert!(comp.len() <= 800_000);
        assert!(validate_image_magic("image/jpeg", &comp));
    }

    #[test]
    fn test_inbound_transfer_verify_and_cleanup() {
        let dir = make_temp_dir("ok");
        let png = tiny_png();
        let sha = compute_sha256_hex(&png);
        let id = Uuid::new_v4();
        let chunk_sz = 32;
        let total_chunks = png.len().div_ceil(chunk_sz) as u32;

        let mut tx = InboundImageTransfer::begin(
            &dir,
            id,
            "image/png",
            png.len(),
            &sha,
            chunk_sz,
            total_chunks,
            1234,
            DEFAULT_MAX_IMAGE_BYTES,
        )
        .unwrap();
        for (i, chunk) in png.chunks(chunk_sz).enumerate() {
            tx.append_chunk(i as u32, chunk).unwrap();
        }
        assert!(tx.is_complete());
        let completed = tx.finalize().unwrap();
        assert_eq!(completed.sha256, sha);
        assert_eq!(fs::read(&completed.path).unwrap(), png);
        let saved_path = completed.path.clone();
        drop(completed);
        assert!(!saved_path.exists(), "CompletedImageTransfer must remove temp file on drop");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_inbound_transfer_rejects_bad_sha_overshoot_and_drop_cleans_up() {
        let dir = make_temp_dir("bad");
        let png = tiny_png();
        let wrong_sha = "0".repeat(64);
        let id = Uuid::new_v4();
        let mut tx = InboundImageTransfer::begin(
            &dir,
            id,
            "image/png",
            png.len(),
            &wrong_sha,
            IMAGE_CHUNK_BYTES,
            1,
            1,
            DEFAULT_MAX_IMAGE_BYTES,
        )
        .unwrap();
        let temp_path = tx.temp_path.clone();
        tx.append_chunk(0, &png).unwrap();
        let err = tx.finalize().unwrap_err();
        assert!(err.contains("SHA-256"), "unexpected err: {err}");
        assert!(!temp_path.exists(), "temp file must be deleted on mismatch");

        // Overshoot rejected
        let id2 = Uuid::new_v4();
        let mut tx2 = InboundImageTransfer::begin(
            &dir,
            id2,
            "image/png",
            png.len(),
            &compute_sha256_hex(&png),
            IMAGE_CHUNK_BYTES,
            1,
            1,
            DEFAULT_MAX_IMAGE_BYTES,
        )
        .unwrap();
        let temp_path2 = tx2.temp_path.clone();
        let mut extra = png.clone();
        extra.push(0);
        assert!(tx2.append_chunk(0, &extra).is_err());
        drop(tx2);
        assert!(!temp_path2.exists(), "temp file must be deleted on drop");

        // Oversized offer rejected
        assert!(InboundImageTransfer::begin(
            &dir,
            Uuid::new_v4(),
            "image/png",
            100,
            &wrong_sha,
            IMAGE_CHUNK_BYTES,
            1,
            1,
            50,
        )
        .is_err());

        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn test_uds_frame_roundtrip_and_limits() {
        let mut buf = Vec::new();
        let png = tiny_png();
        write_uds_frame(&mut buf, UDS_KIND_IMAGE, "image/png", &png)
            .await
            .unwrap();
        let mut cursor = std::io::Cursor::new(buf.clone());
        let (kind, mime, payload) = read_uds_frame(&mut cursor, 1024, 10_000)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(kind, UDS_KIND_IMAGE);
        assert_eq!(mime, "image/png");
        assert_eq!(payload, png);

        // Over image limit returns None
        let mut cursor2 = std::io::Cursor::new(buf);
        assert!(read_uds_frame(&mut cursor2, 1024, 4).await.unwrap().is_none());
    }
}
