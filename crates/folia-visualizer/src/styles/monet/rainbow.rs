//! Rainbow lyric colouring for the Monet style.
//!
//! Lyric lines step through 红橙黄绿青蓝紫 one after another. The sequence belongs to
//! the play order, not to a single song: when the track changes, the next song's first
//! line picks up the colour right after the previous song's last line instead of
//! starting over from red. Each song keeps a stable starting hue once assigned, so a
//! re-layout, loop or another lyric view showing the same song always looks the same.

use std::collections::HashMap;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::sync::{Mutex, OnceLock};

use folia_core::Rgb;

use crate::Scene;

/// 红 橙 黄 绿 青 蓝 紫
pub(crate) const PALETTE: [Rgb; 7] = [
    Rgb::hex(0xe53935),
    Rgb::hex(0xf57c00),
    Rgb::hex(0xd9a400),
    Rgb::hex(0x2e9e5b),
    Rgb::hex(0x0097a7),
    Rgb::hex(0x1e7fe0),
    Rgb::hex(0x8e44ad),
];

#[derive(Default)]
struct Cursor {
    /// Starting palette index per song.
    songs: HashMap<u64, usize>,
    /// Line count per song, used to advance the cursor when the song ends.
    lines: HashMap<u64, usize>,
    last: Option<u64>,
    /// Palette index the next brand-new song starts from.
    next: usize,
}

static CURSOR: OnceLock<Mutex<Cursor>> = OnceLock::new();

fn song_key(scene: &Scene<'_>) -> u64 {
    let mut hasher = DefaultHasher::new();
    scene.seed.hash(&mut hasher);
    scene.title.hash(&mut hasher);
    scene.artist.hash(&mut hasher);
    scene.album.hash(&mut hasher);
    hasher.finish()
}

/// The palette index the song's first line uses under rainbow colouring.
pub(crate) fn base(scene: &Scene<'_>) -> usize {
    let count = scene.lyrics.lines.len();
    if scene.preview || count == 0 {
        return 0;
    }
    let key = song_key(scene);
    let mut cursor = CURSOR.get_or_init(|| Mutex::new(Cursor::default())).lock().unwrap_or_else(|e| e.into_inner());
    if let Some(&base) = cursor.songs.get(&key) {
        // Keeping the hue stable for a returning song; only track its latest line count.
        cursor.lines.insert(key, count);
        if cursor.last == Some(key) {
            cursor.next = (base + count) % PALETTE.len();
        }
        return base;
    }
    let base = cursor.next % PALETTE.len();
    if cursor.songs.len() >= 512 {
        cursor.songs.clear();
        cursor.lines.clear();
    }
    cursor.songs.insert(key, base);
    cursor.lines.insert(key, count);
    cursor.last = Some(key);
    cursor.next = (base + count) % PALETTE.len();
    base
}

/// Whether the current style should draw per-character rainbow lyrics.
pub(crate) fn enabled(scene: &Scene<'_>) -> bool {
    scene.tuning.flag(super::tuning::manifest(), "rainbowLyrics")
}

/// Palette colour `offset + ordinal` (both wrap around the seven hues), adapted to the theme.
/// Light themes blend the hues slightly towards the ink colour so yellow/green stay readable on
/// bright paper and custom backgrounds; dark themes keep the original vivid palette.
pub(crate) fn color_at(scene: &Scene<'_>, offset: usize, ordinal: usize) -> Rgb {
    let raw = PALETTE[(offset.saturating_add(ordinal)) % PALETTE.len()];
    let bg = scene.theme.background;
    let luminance = 0.2126 * f32::from(bg.r) + 0.7152 * f32::from(bg.g) + 0.0722 * f32::from(bg.b);
    if luminance > 150.0 {
        raw.mix(Rgb::hex(0x1c1917), 0.26)
    } else {
        raw
    }
}

/// One palette cycle starting at `offset`, already adapted to the theme.
pub(crate) fn cycle(scene: &Scene<'_>, offset: usize) -> [Rgb; 7] {
    let mut out = [Rgb::hex(0); 7];
    for (i, slot) in out.iter_mut().enumerate() {
        *slot = color_at(scene, offset, i);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn palette_has_seven_distinct_colours() {
        for i in 0..PALETTE.len() {
            for j in i + 1..PALETTE.len() {
                assert_ne!(PALETTE[i], PALETTE[j], "palette entries {i} and {j} must differ");
            }
        }
    }
}