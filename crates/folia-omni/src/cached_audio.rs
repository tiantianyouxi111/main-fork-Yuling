// Durable index of cached online audio so cached songs can be listed and played without a network.

use folia_core::{OnlineTrackInfo, Track};
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use crate::Omni;

const INDEX_FILE: &str = "index.json";

#[derive(Clone, Debug)]
pub struct CachedAudioTrack {
    pub id: i64,
    pub provider: String,
    pub online_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration: f64,
    pub cover_url: String,
    pub online_info: Option<OnlineTrackInfo>,
    pub path: PathBuf,
    pub bytes: u64,
    pub saved_at: u64,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
struct StoredCachedTrack {
    id: i64,
    provider: String,
    online_id: String,
    title: String,
    #[serde(default)]
    artist: String,
    #[serde(default)]
    album: String,
    #[serde(default)]
    duration: f64,
    #[serde(default)]
    cover_url: String,
    #[serde(default)]
    online_info: Option<OnlineTrackInfo>,
    file: String,
    #[serde(default)]
    saved_at: u64,
}

/// Serializes index updates across playback/download workers. Index IO is tiny and only happens
/// when a track starts or the cache browser opens, so a process-wide lock is enough.
static INDEX_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

impl Omni {
    pub fn audio_cache_enabled(&self) -> bool {
        self.audio_cache.enabled()
    }

    pub fn set_audio_cache_enabled(&self, enabled: bool) {
        self.audio_cache.set_enabled(enabled);
    }

    /// Remembers an online track whose audio file lives under the cache's `audio` folder.
    /// Called when playback starts; the final file may still be downloading and is filtered out
    /// by [`Self::cached_audio_tracks`] until the rename to its final name completes.
    pub(crate) fn remember_cached_track(&self, track: &Track, path: &Path) {
        if !self.audio_cache_enabled() {
            return;
        }
        let Some(song) = track.online.as_ref() else { return };
        let audio_dir = self.cache.path().join("audio");
        if path.parent() != Some(audio_dir.as_path()) {
            return;
        }
        let Some(file) = path.file_name().and_then(|name| name.to_str()) else { return };
        if file.starts_with('.') || file.ends_with(".part") || file.contains("-preview.") {
            return;
        }
        let _guard = INDEX_LOCK.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let index_path = audio_dir.join(INDEX_FILE);
        let mut entries = load_index(&index_path);
        entries.retain(|entry| !(entry.provider == song.provider && entry.online_id == song.id));
        entries.push(StoredCachedTrack {
            id: track.id,
            provider: song.provider.clone(),
            online_id: song.id.clone(),
            title: track.title.clone(),
            artist: track.artist.clone().unwrap_or_default(),
            album: track.album.clone().unwrap_or_default(),
            duration: track.duration,
            cover_url: track.cover_url.clone().unwrap_or_default(),
            online_info: track.online_info.clone(),
            file: file.to_owned(),
            saved_at: now_secs(),
        });
        entries.sort_by(|a, b| b.saved_at.cmp(&a.saved_at));
        if let Err(error) = save_index(&index_path, &entries) {
            tracing::warn!(error = %error, "cannot update cached audio index");
        }
    }

    pub fn cached_audio_tracks(&self) -> Vec<CachedAudioTrack> {
        let audio_dir = self.cache.path().join("audio");
        let index_path = audio_dir.join(INDEX_FILE);
        let _guard = INDEX_LOCK.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let entries = load_index(&index_path);
        let mut tracks = Vec::with_capacity(entries.len());
        for entry in entries {
            if entry.file.is_empty()
                || entry.file.starts_with('.')
                || entry.file.contains('/')
                || entry.file.contains('\\')
            {
                continue;
            }
            let path = audio_dir.join(&entry.file);
            let Ok(metadata) = std::fs::metadata(&path) else { continue };
            if !metadata.is_file() || metadata.len() == 0 {
                continue;
            }
            tracks.push(CachedAudioTrack {
                id: entry.id,
                provider: entry.provider,
                online_id: entry.online_id,
                title: entry.title,
                artist: entry.artist,
                album: entry.album,
                duration: entry.duration,
                cover_url: entry.cover_url,
                online_info: entry.online_info,
                path,
                bytes: metadata.len(),
                saved_at: entry.saved_at,
            });
        }
        tracks.sort_by(|a, b| b.saved_at.cmp(&a.saved_at));
        tracks
    }

    pub fn clear_audio_cache(&self) -> Result<(), crate::OmniError> {
        let audio_dir = self.cache.path().join("audio");
        let _guard = INDEX_LOCK.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let mut removed = 0usize;
        match std::fs::read_dir(&audio_dir) {
            Ok(read) => {
                for entry in read.flatten() {
                    let path = entry.path();
                    let Some(name) = path.file_name().and_then(|name| name.to_str()) else { continue };
                    // In-flight progressive downloads live in `.stream-*` / `.part` files; leave
                    // them alone so clearing the cache does not interrupt the current track.
                    if name.starts_with('.') || name.ends_with(".part") {
                        continue;
                    }
                    if path.is_file() {
                        match std::fs::remove_file(&path) {
                            Ok(()) => removed += 1,
                            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                            Err(error) => {
                                tracing::warn!(path = %path.display(), error = &error as &dyn std::error::Error,
                                    "cannot remove cached audio file");
                            }
                        }
                    }
                }
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => {
                return Err(crate::OmniError::Io { path: audio_dir, source: error });
            }
        }
        self.audio_cache.clear();
        tracing::info!(removed, "audio cache cleared");
        Ok(())
    }
}

pub(crate) fn cleanup_transient_audio(cache_dir: &Path) {
    let audio_dir = cache_dir.join("audio");
    let Ok(read) = std::fs::read_dir(&audio_dir) else { return };
    for entry in read.flatten() {
        let path = entry.path();
        if !path.is_file() {
            continue;
        }
        let Some(name) = path.file_name().and_then(|name| name.to_str()) else { continue };
        if name.starts_with(".stream-") || name.ends_with(".part") || name == "index.json.tmp" {
            if let Err(error) = std::fs::remove_file(&path) {
                tracing::debug!(path = %path.display(), error = &error as &dyn std::error::Error,
                    "cannot remove stale transient audio");
            }
        }
    }
}

fn load_index(path: &Path) -> Vec<StoredCachedTrack> {
    let Ok(bytes) = std::fs::read(path) else { return Vec::new() };
    match serde_json::from_slice::<Vec<StoredCachedTrack>>(&bytes) {
        Ok(entries) => entries,
        Err(error) => {
            tracing::warn!(error = %error, "cached audio index unreadable; starting a fresh index");
            Vec::new()
        }
    }
}

fn save_index(path: &Path, entries: &[StoredCachedTrack]) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let bytes = serde_json::to_vec(entries)?;
    let temporary = path.with_extension("json.tmp");
    std::fs::write(&temporary, bytes)?;
    std::fs::rename(&temporary, path)?;
    Ok(())
}

fn now_secs() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|time| time.as_secs()).unwrap_or(0)
}