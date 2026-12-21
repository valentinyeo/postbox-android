use crate::PostboxFfiError;
use futures_util::StreamExt;
use opus_pure::{Application, MAX_PACKET_BYTES, OpusEncoder, RateControl, Signal};
use postbox_core::mime::mime_type_for_filename;
use postbox_core::{ChatKey, MediaKind, extra_media_id};
use postbox_hub::{
    Endpoint, HUB_MEDIA_TIMEOUT, MAX_DOWNLOAD_BYTES, encode_uri_component, generate_boundary,
    valid_id,
};
use reqwest::header::{ACCEPT, AUTHORIZATION, CONTENT_TYPE, HeaderValue};
use reqwest::redirect::Policy;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

pub const ANDROID_USER_AGENT: &str = "postbox-android";
pub const TRANSCRIBE_MODEL: &str = "cohere-transcribe-2.0";
pub const TRANSCRIBE_MODE: &str = "clean";
pub const TRANSCRIBE_FILENAME: &str = "audio.ogg";
pub const MAX_TRANSCRIBE_BYTES: usize = 25 * 1024 * 1024;
pub const OPUS_SAMPLE_RATE: u32 = 48_000;
pub const OPUS_FRAME_SAMPLES: usize = 960;

const VOICE_BITRATE_BPS: i32 = 24_000;
const VOICE_COMPLEXITY: i32 = 5;
const DEFAULT_VENDOR: &str = "postbox-android";
const OGG_FLAG_CONTINUED: u8 = 0x01;
const OGG_FLAG_BOS: u8 = 0x02;
const OGG_FLAG_EOS: u8 = 0x04;
const MAX_PACKETS_PER_PAGE: usize = 50;
const MAX_SEGMENTS_PER_PAGE: usize = 255;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const TRANSCRIBE_TIMEOUT: Duration = Duration::from_secs(120);
const MAX_TRANSCRIBE_RESPONSE_BYTES: usize = 2 * 1024 * 1024;

static TMP_FILE_SEQ: AtomicU64 = AtomicU64::new(1);

#[derive(Debug, Clone)]
pub struct HubHttpConfig {
    pub endpoint: Endpoint,
    pub token: String,
}

#[derive(Debug, Deserialize)]
struct TranscribeResponse {
    text: String,
}

pub enum HttpMediaOutcome {
    Ready { bytes: Vec<u8>, mime: String },
    Pending,
    Gone,
    Unavailable { status: u16, message: String },
}

pub fn build_http_client(secure: bool) -> Result<reqwest::Client, PostboxFfiError> {
    let mut builder = reqwest::Client::builder()
        .user_agent(ANDROID_USER_AGENT)
        .redirect(Policy::none())
        .connect_timeout(CONNECT_TIMEOUT)
        .pool_max_idle_per_host(2);
    if !secure {
        builder = builder.no_proxy();
    }
    builder.build().map_err(|err| hub_err(err.to_string()))
}

pub fn build_media_path(
    chat_id: &str,
    msg_id: &str,
    file_index: Option<u32>,
) -> Result<String, PostboxFfiError> {
    valid_id(chat_id)?;
    valid_id(msg_id)?;
    let encoded_chat = encode_uri_component(chat_id);
    let encoded_msg = encode_uri_component(msg_id);
    let path = match file_index {
        Some(idx) => format!("/v1/wazig/media/{encoded_chat}/{encoded_msg}?file={idx}"),
        None => format!("/v1/wazig/media/{encoded_chat}/{encoded_msg}"),
    };
    Ok(path)
}

pub fn effective_media_id(msg_id: &str, file_index: Option<u32>) -> String {
    match file_index {
        Some(idx) => extra_media_id(msg_id, idx as usize),
        None => msg_id.to_owned(),
    }
}

pub fn media_cache_key(chat: &ChatKey, effective_msg_id: &str) -> String {
    let mut hasher = Sha256::new();
    for part in [
        chat.provider.as_str().as_bytes(),
        b"\0".as_slice(),
        chat.account.as_bytes(),
        b"\0".as_slice(),
        chat.id.as_bytes(),
        b"\0".as_slice(),
        effective_msg_id.as_bytes(),
    ] {
        hasher.update(part);
    }
    let hex = hex_encode(&hasher.finalize());
    format!("{}-{}", &hex[..16], &hex[16..32])
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex_encode(&hasher.finalize())
}

pub fn media_cache_dir(db_path: Option<&str>) -> PathBuf {
    match db_path {
        Some(path) => PathBuf::from(format!("{path}.media")),
        None => {
            let seq = TMP_FILE_SEQ.fetch_add(1, Ordering::Relaxed);
            let pid = std::process::id();
            std::env::temp_dir().join(format!("postbox-ffi-media-{pid}-{seq}"))
        }
    }
}

pub fn write_cached_media(
    cache_dir: &Path,
    cache_key: &str,
    ext: &str,
    bytes: &[u8],
) -> Result<(String, String), PostboxFfiError> {
    fs::create_dir_all(cache_dir).map_err(storage_io)?;
    let filename = format!("{cache_key}{ext}");
    let target = cache_dir.join(&filename);
    let seq = TMP_FILE_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp = cache_dir.join(format!("{filename}.{seq}.part"));
    fs::write(&tmp, bytes).map_err(storage_io)?;
    if fs::rename(&tmp, &target).is_err() {
        let _ = fs::remove_file(&target);
        fs::rename(&tmp, &target).map_err(storage_io)?;
    }
    Ok((target.to_string_lossy().into_owned(), filename))
}

pub fn resolve_media_extension(
    filename: Option<&str>,
    mime: Option<&str>,
    media_kind: Option<MediaKind>,
) -> String {
    if let Some(m) = mime {
        let base = m.split(';').next().unwrap_or(m).trim().to_ascii_lowercase();
        let mapped = match base.as_str() {
            "image/png" => Some(".png"),
            "image/jpeg" => Some(".jpg"),
            "image/webp" => Some(".webp"),
            "image/gif" => Some(".gif"),
            "video/mp4" => Some(".mp4"),
            "video/quicktime" => Some(".mov"),
            "audio/ogg" | "audio/opus" => Some(".ogg"),
            "audio/mpeg" => Some(".mp3"),
            "application/pdf" => Some(".pdf"),
            _ => None,
        };
        if let Some(ext) = mapped {
            return ext.to_owned();
        }
    }
    if let Some(name) = filename
        && let Some(ext) = Path::new(name).extension().and_then(|e| e.to_str())
        && !ext.is_empty()
        && ext.len() <= 11
        && ext.bytes().all(|b| b.is_ascii_alphanumeric())
    {
        return format!(".{}", ext.to_ascii_lowercase());
    }
    match media_kind {
        Some(MediaKind::Voice) => ".ogg".to_owned(),
        Some(MediaKind::Video) => ".mp4".to_owned(),
        Some(MediaKind::Image) => ".jpg".to_owned(),
        _ => ".bin".to_owned(),
    }
}

pub fn infer_media_kind(filename: &str, ptt: bool) -> (MediaKind, String) {
    if ptt {
        return (MediaKind::Voice, "audio/ogg".to_owned());
    }
    let mime = mime_type_for_filename(filename).to_owned();
    let kind = if mime == "image/gif" {
        MediaKind::Gif
    } else if mime.starts_with("image/") {
        MediaKind::Image
    } else if mime.starts_with("video/") {
        MediaKind::Video
    } else if mime.starts_with("audio/") {
        MediaKind::Audio
    } else {
        MediaKind::Document
    };
    (kind, mime)
}

pub async fn fetch_media_http(
    cfg: &HubHttpConfig,
    path: &str,
) -> Result<HttpMediaOutcome, PostboxFfiError> {
    let client = build_http_client(cfg.endpoint.secure)?;
    let auth = bearer_header(&cfg.token)?;
    let url = cfg.endpoint.url_for(path);
    let req = client
        .get(&url)
        .header(AUTHORIZATION, auth)
        .header(ACCEPT, "*/*")
        .timeout(HUB_MEDIA_TIMEOUT);
    let resp = match req.send().await {
        Ok(resp) => resp,
        Err(err) => {
            return Ok(HttpMediaOutcome::Unavailable {
                status: 0,
                message: err.to_string(),
            });
        }
    };
    let status = resp.status().as_u16();
    let content_type = resp
        .headers()
        .get(CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.split(';').next().unwrap_or(s).trim().to_owned())
        .filter(|s| !s.is_empty());
    let bytes = match read_capped_bytes(resp, MAX_DOWNLOAD_BYTES).await {
        Ok(bytes) => bytes,
        Err(message) => return Ok(HttpMediaOutcome::Unavailable { status, message }),
    };
    let outcome = match status {
        200 => HttpMediaOutcome::Ready {
            bytes,
            mime: content_type.unwrap_or_else(|| "application/octet-stream".to_owned()),
        },
        202 => HttpMediaOutcome::Pending,
        410 => HttpMediaOutcome::Gone,
        206 => HttpMediaOutcome::Unavailable {
            status: 206,
            message: "Partial media response rejected".to_owned(),
        },
        404 | 502 => HttpMediaOutcome::Unavailable {
            status,
            message: "Media unavailable on Hub".to_owned(),
        },
        other => {
            let detail = String::from_utf8_lossy(&bytes).trim().to_owned();
            let message = if detail.is_empty() {
                format!("Media unavailable (HTTP {other})")
            } else {
                detail
            };
            HttpMediaOutcome::Unavailable {
                status: other,
                message,
            }
        }
    };
    Ok(outcome)
}

pub fn ogg_crc32(data: &[u8]) -> u32 {
    let mut crc: u32 = 0;
    for &byte in data {
        crc ^= u32::from(byte) << 24;
        for _ in 0..8 {
            if (crc & 0x8000_0000) != 0 {
                crc = (crc << 1) ^ 0x04c1_1db7;
            } else {
                crc <<= 1;
            }
        }
    }
    crc
}

pub fn build_opus_head(channels: u8, pre_skip: u16, input_sample_rate: u32) -> [u8; 19] {
    let mut head = [0u8; 19];
    head[0..8].copy_from_slice(b"OpusHead");
    head[8] = 1;
    head[9] = channels;
    head[10..12].copy_from_slice(&pre_skip.to_le_bytes());
    head[12..16].copy_from_slice(&input_sample_rate.to_le_bytes());
    head[16..18].copy_from_slice(&0i16.to_le_bytes());
    head[18] = 0;
    head
}

pub fn build_opus_tags(vendor: &str) -> Vec<u8> {
    let vendor_bytes = vendor.as_bytes();
    let mut out = Vec::with_capacity(16 + vendor_bytes.len());
    out.extend_from_slice(b"OpusTags");
    out.extend_from_slice(&(vendor_bytes.len() as u32).to_le_bytes());
    out.extend_from_slice(vendor_bytes);
    out.extend_from_slice(&0u32.to_le_bytes());
    out
}

struct OggOpusMuxer {
    serial: u32,
    sequence: u32,
    out: Vec<u8>,
    page_lacing: Vec<u8>,
    page_body: Vec<u8>,
    packets_in_page: usize,
    page_granule: u64,
}

impl OggOpusMuxer {
    fn new(serial: u32, channels: u8, pre_skip: u16, vendor: &str) -> Self {
        let mut muxer = Self {
            serial,
            sequence: 0,
            out: Vec::new(),
            page_lacing: Vec::with_capacity(MAX_SEGMENTS_PER_PAGE),
            page_body: Vec::new(),
            packets_in_page: 0,
            page_granule: 0,
        };
        let head = build_opus_head(channels, pre_skip, OPUS_SAMPLE_RATE);
        muxer.write_single_packet_page(&head, OGG_FLAG_BOS, 0);
        let tags = build_opus_tags(vendor);
        muxer.write_single_packet_page(&tags, 0x00, 0);
        muxer
    }

    fn write_single_packet_page(&mut self, packet: &[u8], flags: u8, granule: u64) {
        let mut lacing = Vec::new();
        encode_lacing(packet.len(), &mut lacing);
        self.write_raw_page(flags, granule, &lacing, packet);
    }

    fn write_raw_page(&mut self, flags: u8, granule: u64, lacing: &[u8], body: &[u8]) {
        let page_start = self.out.len();
        self.out.extend_from_slice(b"OggS");
        self.out.push(0);
        self.out.push(flags);
        self.out.extend_from_slice(&granule.to_le_bytes());
        self.out.extend_from_slice(&self.serial.to_le_bytes());
        self.out.extend_from_slice(&self.sequence.to_le_bytes());
        self.out.extend_from_slice(&0u32.to_le_bytes());
        self.out.push(lacing.len() as u8);
        self.out.extend_from_slice(lacing);
        self.out.extend_from_slice(body);
        let crc = ogg_crc32(&self.out[page_start..]);
        self.out[page_start + 22..page_start + 26].copy_from_slice(&crc.to_le_bytes());
        self.sequence = self.sequence.wrapping_add(1);
    }

    fn flush_audio_page(&mut self, flags: u8) {
        if self.packets_in_page == 0 {
            return;
        }
        let lacing = std::mem::take(&mut self.page_lacing);
        let body = std::mem::take(&mut self.page_body);
        let granule = self.page_granule;
        self.packets_in_page = 0;
        self.write_raw_page(flags, granule, &lacing, &body);
    }

    fn push_packet(&mut self, packet: &[u8], granule: u64) {
        let segments_needed = packet.len() / 255 + 1;
        if self.packets_in_page > 0
            && (self.packets_in_page >= MAX_PACKETS_PER_PAGE
                || self.page_lacing.len() + segments_needed > MAX_SEGMENTS_PER_PAGE)
        {
            self.flush_audio_page(0x00);
        }
        if segments_needed <= MAX_SEGMENTS_PER_PAGE {
            encode_lacing(packet.len(), &mut self.page_lacing);
            self.page_body.extend_from_slice(packet);
            self.packets_in_page += 1;
            self.page_granule = granule;
        } else {
            self.write_spanned_packet(packet, granule);
        }
    }

    fn write_spanned_packet(&mut self, packet: &[u8], granule: u64) {
        let mut offset = 0usize;
        let mut continued = false;
        let max_bytes = MAX_SEGMENTS_PER_PAGE * 255;
        while offset < packet.len() {
            let remaining = packet.len() - offset;
            let flags = if continued { OGG_FLAG_CONTINUED } else { 0x00 };
            if remaining >= max_bytes {
                let lacing = [255u8; MAX_SEGMENTS_PER_PAGE];
                let slice = &packet[offset..offset + max_bytes];
                self.write_raw_page(flags, u64::MAX, &lacing, slice);
                offset += max_bytes;
                continued = true;
                if offset == packet.len() {
                    self.write_raw_page(OGG_FLAG_CONTINUED, granule, &[0], &[]);
                }
            } else {
                let mut lacing = Vec::new();
                encode_lacing(remaining, &mut lacing);
                self.write_raw_page(flags, granule, &lacing, &packet[offset..]);
                offset = packet.len();
            }
        }
    }

    fn finish(mut self, final_granule: u64) -> Vec<u8> {
        self.page_granule = final_granule;
        if self.packets_in_page > 0 {
            self.flush_audio_page(OGG_FLAG_EOS);
        } else {
            self.write_raw_page(OGG_FLAG_EOS, final_granule, &[], &[]);
        }
        self.out
    }
}

fn encode_lacing(len: usize, out: &mut Vec<u8>) {
    let mut remaining = len;
    while remaining >= 255 {
        out.push(255);
        remaining -= 255;
    }
    out.push(remaining as u8);
}

pub fn resample_mono_i16(samples: &[i16], in_rate: u32, out_rate: u32) -> Vec<i16> {
    if samples.is_empty() || in_rate == out_rate {
        return samples.to_vec();
    }
    let ratio = f64::from(in_rate) / f64::from(out_rate);
    let out_len = ((samples.len() as f64) / ratio).round().max(1.0) as usize;
    let mut out = Vec::with_capacity(out_len);
    for idx in 0..out_len {
        let src = (idx as f64) * ratio;
        let lo = (src.floor() as usize).min(samples.len() - 1);
        let hi = (lo + 1).min(samples.len() - 1);
        let frac = src - (lo as f64);
        let interpolated = f64::from(samples[lo]) * (1.0 - frac) + f64::from(samples[hi]) * frac;
        let min_s = f64::from(i16::MIN);
        let max_s = f64::from(i16::MAX);
        out.push(interpolated.round().clamp(min_s, max_s) as i16);
    }
    out
}

pub fn encode_pcm_to_ogg_opus(
    pcm_samples: &[i16],
    sample_rate: u32,
) -> Result<Vec<u8>, PostboxFfiError> {
    if pcm_samples.is_empty() {
        return Err(internal("pcm audio input cannot be empty"));
    }
    if sample_rate == 0 {
        return Err(internal("sample rate must be positive"));
    }
    let pcm_48k = resample_mono_i16(pcm_samples, sample_rate, OPUS_SAMPLE_RATE);
    let mut enc = OpusEncoder::new(OPUS_SAMPLE_RATE as i32, 1, Application::Voip)
        .map_err(|err| internal(&format!("opus encoder init: {err:?}")))?;
    enc.bitrate_bps = VOICE_BITRATE_BPS;
    enc.rate_control = RateControl::Vbr;
    enc.complexity = VOICE_COMPLEXITY;
    enc.signal_type = Some(Signal::Voice);

    let pre_skip = u16::try_from(enc.lookahead()).unwrap_or(312);
    let serial = 0x5741_5a49u32 ^ (pcm_48k.len() as u32);
    let mut muxer = OggOpusMuxer::new(serial, 1, pre_skip, DEFAULT_VENDOR);

    let total_samples = pcm_48k.len() + usize::from(pre_skip);
    let total_frames = total_samples.div_ceil(OPUS_FRAME_SAMPLES);
    let mut frame_buf = [0i16; OPUS_FRAME_SAMPLES];
    let mut pkt_buf = vec![0u8; MAX_PACKET_BYTES];

    for frame_idx in 0..total_frames {
        frame_buf.fill(0);
        let from = frame_idx * OPUS_FRAME_SAMPLES;
        if from < pcm_48k.len() {
            let copy_len = (pcm_48k.len() - from).min(OPUS_FRAME_SAMPLES);
            frame_buf[..copy_len].copy_from_slice(&pcm_48k[from..from + copy_len]);
        }
        let encoded_len = enc
            .encode_s16(&frame_buf, OPUS_FRAME_SAMPLES, &mut pkt_buf)
            .map_err(|err| internal(&format!("opus encode: {err:?}")))?;
        let granule = ((frame_idx + 1) * OPUS_FRAME_SAMPLES).min(total_samples) as u64;
        muxer.push_packet(&pkt_buf[..encoded_len], granule);
    }

    Ok(muxer.finish(total_samples as u64))
}

pub fn is_valid_ogg_header(bytes: &[u8]) -> bool {
    bytes.len() >= 27 && &bytes[0..4] == b"OggS"
}

pub fn is_m4a_container(bytes: &[u8]) -> bool {
    bytes.len() >= 8 && &bytes[4..8] == b"ftyp"
}

pub fn validate_transcribe_payload(
    ogg_bytes: &[u8],
    filename: &str,
) -> Result<(), PostboxFfiError> {
    if ogg_bytes.is_empty() {
        return Err(internal("audio payload cannot be empty"));
    }
    if ogg_bytes.len() > MAX_TRANSCRIBE_BYTES {
        return Err(internal("audio payload exceeds 25 MiB limit"));
    }
    let lower_name = filename.trim().to_ascii_lowercase();
    if lower_name.ends_with(".m4a") || is_m4a_container(ogg_bytes) {
        return Err(internal("m4a audio is rejected; use Ogg Opus (.ogg)"));
    }
    if !is_valid_ogg_header(ogg_bytes) {
        return Err(internal("audio payload must be a valid Ogg Opus stream"));
    }
    Ok(())
}

pub fn normalize_transcribe_language(language: &str) -> Result<&'static str, PostboxFfiError> {
    match language.trim().to_ascii_lowercase().as_str() {
        "" | "auto" | "automatic" => Ok("auto"),
        "en" | "english" => Ok("en"),
        "de" | "german" => Ok("de"),
        other => Err(internal(&format!("unsupported language: {other}"))),
    }
}

pub fn encode_transcribe_multipart(
    ogg_bytes: &[u8],
    language: &str,
    boundary: &str,
) -> Result<(String, Vec<u8>), PostboxFfiError> {
    validate_transcribe_payload(ogg_bytes, TRANSCRIBE_FILENAME)?;
    let lang = normalize_transcribe_language(language)?;
    if !(16..=80).contains(&boundary.len())
        || !boundary.bytes().all(|b| b.is_ascii_alphanumeric())
    {
        return Err(internal("invalid multipart boundary"));
    }
    let b_bytes = boundary.as_bytes();
    if contains_subslice(ogg_bytes, b_bytes) {
        return Err(internal("multipart boundary collision"));
    }

    let mut body = Vec::with_capacity(ogg_bytes.len() + 512);
    for (name, val) in [
        ("model", TRANSCRIBE_MODEL),
        ("language", lang),
        ("transcript_mode", TRANSCRIBE_MODE),
    ] {
        body.extend_from_slice(b"--");
        body.extend_from_slice(b_bytes);
        body.extend_from_slice(b"\r\nContent-Disposition: form-data; name=\"");
        body.extend_from_slice(name.as_bytes());
        body.extend_from_slice(b"\"\r\n\r\n");
        body.extend_from_slice(val.as_bytes());
        body.extend_from_slice(b"\r\n");
    }

    body.extend_from_slice(b"--");
    body.extend_from_slice(b_bytes);
    body.extend_from_slice(
        b"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.ogg\"\r\n",
    );
    body.extend_from_slice(b"Content-Type: audio/ogg\r\n\r\n");
    body.extend_from_slice(ogg_bytes);
    body.extend_from_slice(b"\r\n--");
    body.extend_from_slice(b_bytes);
    body.extend_from_slice(b"--\r\n");

    let content_type = format!("multipart/form-data; boundary={boundary}");
    Ok((content_type, body))
}

pub fn parse_transcribe_response(bytes: &[u8]) -> Result<String, PostboxFfiError> {
    let parsed: TranscribeResponse = serde_json::from_slice(bytes)
        .map_err(|_| hub_err("invalid transcription response".to_owned()))?;
    Ok(parsed.text.trim().to_owned())
}

pub async fn post_transcribe_http(
    cfg: &HubHttpConfig,
    ogg_bytes: &[u8],
    language: &str,
) -> Result<String, PostboxFfiError> {
    let mut encoded = None;
    let mut last_err = internal("boundary generation failed");
    for _ in 0..4 {
        let boundary = generate_boundary()?;
        match encode_transcribe_multipart(ogg_bytes, language, &boundary) {
            Ok(pair) => {
                encoded = Some(pair);
                break;
            }
            Err(err) => {
                let retry = is_boundary_collision(&err);
                last_err = err;
                if !retry {
                    return Err(last_err);
                }
            }
        }
    }
    let (content_type, body) = encoded.ok_or(last_err)?;
    let client = build_http_client(cfg.endpoint.secure)?;
    let auth = bearer_header(&cfg.token)?;
    let url = cfg.endpoint.url_for("/v1/wazig/transcribe");
    let resp = client
        .post(&url)
        .header(AUTHORIZATION, auth)
        .header(ACCEPT, "application/json")
        .header(CONTENT_TYPE, content_type)
        .timeout(TRANSCRIBE_TIMEOUT)
        .body(body)
        .send()
        .await
        .map_err(|err| hub_err(err.to_string()))?;
    let status = resp.status().as_u16();
    let bytes = read_capped_bytes(resp, MAX_TRANSCRIBE_RESPONSE_BYTES)
        .await
        .map_err(hub_err)?;
    if status == 401 || status == 403 {
        let msg = format!("transcription unauthorized (HTTP {status})");
        return Err(PostboxFfiError::InvalidToken(msg));
    }
    if !(200..300).contains(&status) {
        let detail = String::from_utf8_lossy(&bytes).trim().to_owned();
        let msg = format!("transcription failed (HTTP {status}): {detail}");
        return Err(hub_err(msg));
    }
    parse_transcribe_response(&bytes)
}

fn is_boundary_collision(err: &PostboxFfiError) -> bool {
    match err {
        PostboxFfiError::InternalError(msg) => msg.contains("boundary collision"),
        _ => false,
    }
}

fn bearer_header(token: &str) -> Result<HeaderValue, PostboxFfiError> {
    HeaderValue::from_str(&format!("Bearer {token}"))
        .map_err(|_| PostboxFfiError::InvalidToken("invalid bearer token".to_owned()))
}

async fn read_capped_bytes(resp: reqwest::Response, max_bytes: usize) -> Result<Vec<u8>, String> {
    if let Some(len) = resp.content_length()
        && len > max_bytes as u64
    {
        return Err("response exceeded size cap".to_owned());
    }
    let mut out = Vec::new();
    let mut stream = resp.bytes_stream();
    while let Some(chunk) = stream.next().await {
        let chunk = chunk.map_err(|err| err.to_string())?;
        if out.len().saturating_add(chunk.len()) > max_bytes {
            return Err("response exceeded size cap".to_owned());
        }
        out.extend_from_slice(&chunk);
    }
    Ok(out)
}

fn contains_subslice(haystack: &[u8], needle: &[u8]) -> bool {
    !needle.is_empty()
        && needle.len() <= haystack.len()
        && haystack.windows(needle.len()).any(|w| w == needle)
}

fn hex_encode(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0F) as usize] as char);
    }
    out
}

fn internal(message: &str) -> PostboxFfiError {
    PostboxFfiError::InternalError(message.to_owned())
}

fn hub_err(message: String) -> PostboxFfiError {
    PostboxFfiError::HubError(message)
}

fn storage_io(err: std::io::Error) -> PostboxFfiError {
    PostboxFfiError::StorageError(err.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn verify_ogg_page_crcs(data: &[u8]) -> bool {
        if data.len() < 27 || &data[0..4] != b"OggS" {
            return false;
        }
        let mut offset = 0usize;
        let mut saw_page = false;
        while offset + 27 <= data.len() {
            if &data[offset..offset + 4] != b"OggS" {
                return false;
            }
            let crc_bytes: [u8; 4] = data[offset + 22..offset + 26].try_into().unwrap_or([0; 4]);
            let expected_crc = u32::from_le_bytes(crc_bytes);
            let seg_count = usize::from(data[offset + 26]);
            let lacing_start = offset + 27;
            let payload_start = lacing_start + seg_count;
            if payload_start > data.len() {
                return false;
            }
            let lacing = &data[lacing_start..payload_start];
            let payload_len: usize = lacing.iter().map(|&b| usize::from(b)).sum();
            let page_end = payload_start + payload_len;
            if page_end > data.len() {
                return false;
            }
            let mut page = data[offset..page_end].to_vec();
            page[22..26].fill(0);
            if ogg_crc32(&page) != expected_crc {
                return false;
            }
            saw_page = true;
            offset = page_end;
        }
        saw_page && offset == data.len()
    }

    fn sine_wave(sample_rate: u32, duration_secs: f32) -> Vec<i16> {
        let count = (sample_rate as f32 * duration_secs) as usize;
        (0..count)
            .map(|i| {
                let phase = 2.0 * std::f32::consts::PI * 440.0 * (i as f32) / (sample_rate as f32);
                (phase.sin() * 14_000.0) as i16
            })
            .collect()
    }

    #[test]
    fn encode_pcm_produces_valid_ogg_opus_headers_and_crcs() {
        let pcm = sine_wave(OPUS_SAMPLE_RATE, 0.5);
        let ogg = encode_pcm_to_ogg_opus(&pcm, OPUS_SAMPLE_RATE).unwrap();
        assert!(ogg.starts_with(b"OggS"));
        assert!(ogg.windows(8).any(|w| w == b"OpusHead"));
        assert!(ogg.windows(8).any(|w| w == b"OpusTags"));
        assert!(verify_ogg_page_crcs(&ogg));
        let page_count = ogg.windows(4).filter(|w| w == b"OggS").count();
        assert!(page_count >= 3);

        let pcm_16k = sine_wave(16_000, 0.25);
        let ogg_16k = encode_pcm_to_ogg_opus(&pcm_16k, 16_000).unwrap();
        assert!(ogg_16k.starts_with(b"OggS"));
        assert!(verify_ogg_page_crcs(&ogg_16k));

        assert!(encode_pcm_to_ogg_opus(&[], OPUS_SAMPLE_RATE).is_err());
        assert!(encode_pcm_to_ogg_opus(&pcm, 0).is_err());
    }

    #[test]
    fn transcribe_payload_validation_rejects_empty_oversized_and_m4a() {
        let pcm = sine_wave(OPUS_SAMPLE_RATE, 0.1);
        let ogg = encode_pcm_to_ogg_opus(&pcm, OPUS_SAMPLE_RATE).unwrap();
        assert!(validate_transcribe_payload(&ogg, "audio.ogg").is_ok());

        assert!(validate_transcribe_payload(&[], "audio.ogg").is_err());
        let oversized = vec![0u8; MAX_TRANSCRIBE_BYTES + 1];
        assert!(validate_transcribe_payload(&oversized, "audio.ogg").is_err());
        assert!(validate_transcribe_payload(&ogg, "voice.m4a").is_err());

        let m4a_magic = b"\x00\x00\x00\x20ftypM4A \x00\x00\x00\x00M4A mp42isom1234567890";
        assert!(validate_transcribe_payload(m4a_magic, "audio.ogg").is_err());
        let not_ogg = b"not-ogg-stream-at-all-bytes-here";
        assert!(validate_transcribe_payload(not_ogg, "audio.ogg").is_err());
    }

    #[test]
    fn transcribe_multipart_encodes_cohere_model_language_and_ogg_file() {
        let pcm = sine_wave(OPUS_SAMPLE_RATE, 0.1);
        let ogg = encode_pcm_to_ogg_opus(&pcm, OPUS_SAMPLE_RATE).unwrap();
        let boundary = "0123456789abcdef0123456789abcdef";
        let (ct, body) = encode_transcribe_multipart(&ogg, "de", boundary).unwrap();
        assert_eq!(ct, format!("multipart/form-data; boundary={boundary}"));
        let text = String::from_utf8_lossy(&body);
        assert!(text.contains("name=\"model\"\r\n\r\ncohere-transcribe-2.0\r\n"));
        assert!(text.contains("name=\"language\"\r\n\r\nde\r\n"));
        assert!(text.contains("name=\"transcript_mode\"\r\n\r\nclean\r\n"));
        let file_part = "name=\"file\"; filename=\"audio.ogg\"\r\nContent-Type: audio/ogg\r\n\r\n";
        assert!(text.contains(file_part));
        assert_eq!(normalize_transcribe_language("auto").unwrap(), "auto");
        assert_eq!(normalize_transcribe_language("English").unwrap(), "en");
        assert!(normalize_transcribe_language("klingon").is_err());
    }

    #[test]
    fn media_path_builder_handles_single_and_multi_attachment_file_indices() {
        let single = build_media_path("slack:T001:C01", "1700.1", None).unwrap();
        assert_eq!(single, "/v1/wazig/media/slack%3AT001%3AC01/1700.1");

        let second = build_media_path("slack:T001:C01", "1700.1", Some(1)).unwrap();
        assert_eq!(second, "/v1/wazig/media/slack%3AT001%3AC01/1700.1?file=1");

        let third = build_media_path("telegram:881", "msg-9", Some(2)).unwrap();
        assert_eq!(third, "/v1/wazig/media/telegram%3A881/msg-9?file=2");

        assert!(build_media_path("", "m1", None).is_err());
        assert!(build_media_path("chat", "", None).is_err());
    }
}
