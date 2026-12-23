// Diorama (镜台): lyric lines staged along a winding 3D corridor, lit by point-cloud formations.
//
// Derived from `folia-android/src/components/visualizer/diorama` (whycfawa) and the default scene
// constants/formations in `folia-major` (chthollyphile). The original is a React Three Fiber scene;
// this port keeps its path, camera shots, per-shot point-cloud formations, depth window, fog, and
// per-unit sung colouring on an iced canvas.
//
// Performance notes for low-end tablets (e.g. MatePad SE): the scene avoids per-point render items.
// All points of one formation layer share a single `Path`/draw call, neighbor text is drawn as one
// run per line, and the active line is grouped into sung / singing / waiting runs instead of one
// shaped paragraph per glyph. Camera/projection math stays allocation-free per frame.

use std::cell::RefCell;
use std::f32::consts::{PI, TAU};

use folia_core::{Line, Rgb};
use iced_core::{Point, Rectangle, Size, Vector};
use iced_widget::canvas::{Fill, Frame, Path, Text};
use iced_widget::text::Alignment;

use crate::styles::monet::{Raster, rainbow, raster_line, raster_rainbow_line, shape};
use crate::{Scene, color};

const STEP_DISTANCE: f32 = 8.0;
const MAX_YAW: f32 = 0.5;
const MAX_PITCH: f32 = 0.32;
const HERO_DISTANCE: f32 = 5.2;
const CAMERA_LIFT: f32 = 0.5;
const SAFE_FRAME: f32 = 0.92;
const SWAY_AMP: f32 = 0.4;
const LIFT_AMP: f32 = 0.4;
const DIST_AMP: f32 = 0.5;
const TEXT_OFFSET_R: f32 = 1.8;
const TEXT_OFFSET_U: f32 = 1.2;
const TEXT_ROLL: f32 = 0.2;
const TEXT_LOOK: f32 = 1.1;
const LINE_FONT_SIZE: f32 = 0.62;
const MIN_FIT_SCALE: f32 = 0.10;
const TARGET_FRAME_WIDTH_FRACTION: f32 = 0.68;
const FOG_NEAR: f32 = 12.0;
const FOG_FAR: f32 = 30.0;
const LINES_BEHIND: usize = 2;
const LINES_AHEAD: usize = 3;
const FOV_Y: f32 = 55.0 * PI / 180.0;

#[derive(Clone, Copy, Default)]
struct V3 {
    x: f32,
    y: f32,
    z: f32,
}

impl V3 {
    const fn new(x: f32, y: f32, z: f32) -> Self {
        Self { x, y, z }
    }
    fn add(self, other: Self) -> Self {
        Self::new(self.x + other.x, self.y + other.y, self.z + other.z)
    }
    fn sub(self, other: Self) -> Self {
        Self::new(self.x - other.x, self.y - other.y, self.z - other.z)
    }
    fn mul(self, value: f32) -> Self {
        Self::new(self.x * value, self.y * value, self.z * value)
    }
    fn dot(self, other: Self) -> f32 {
        self.x * other.x + self.y * other.y + self.z * other.z
    }
    fn cross(self, other: Self) -> Self {
        Self::new(
            self.y * other.z - self.z * other.y,
            self.z * other.x - self.x * other.z,
            self.x * other.y - self.y * other.x,
        )
    }
    fn norm(self) -> Self {
        let length = self.dot(self).sqrt();
        if length > 1e-6 { self.mul(1.0 / length) } else { Self::new(0.0, 0.0, -1.0) }
    }
}

const WORLD_UP: V3 = V3::new(0.0, 1.0, 0.0);

#[derive(Clone, Copy)]
struct Station {
    pos: V3,
    forward: V3,
    right: V3,
    up: V3,
}

impl Station {
    fn local(self, right: f32, up: f32, ahead: f32) -> V3 {
        self.pos
            .add(self.right.mul(right))
            .add(self.up.mul(up))
            .add(self.forward.mul(ahead))
    }
}

#[derive(Clone, Copy)]
struct Placement {
    offset_r: f32,
    offset_u: f32,
    scale: f32,
    roll: f32,
    look_r: f32,
}

#[derive(Clone, Copy)]
struct Shot {
    right: f32,
    up: f32,
    back: f32,
}

#[derive(Clone, Copy)]
struct CloudPoint {
    r: f32,
    u: f32,
    d: f32,
    slot: u8,
    size: f32,
    phase: f32,
}

#[derive(Default)]
pub struct Cache {
    path_key: Option<(usize, u64)>,
    frames: Vec<Station>,
    cloud_key: Option<(usize, u64)>,
    clouds: Vec<Option<Vec<CloudPoint>>>,
    timing_key: Option<(u64, u64, usize)>,
    timings: Vec<(f64, f64)>,
    metric_cache: RefCell<MetricCache>,
    translation_key: Option<(u64, u32, u32)>,
    translation: String,
    raster_key: Option<(usize, u64)>,
    rasters: Vec<RasterEntry>,
    /// One-entry cache for the plain-colour unsung suffix raster of the active line.
    suffix_raster: Option<(u64, u32, u32, Raster)>,
}

#[derive(Clone)]
struct LineMetrics {
    starts: Vec<f32>,
    ends: Vec<f32>,
    total: f32,
}

#[derive(Default)]
struct MetricCache {
    key: Option<(usize, u64)>,
    lines: Vec<Option<(u64, LineMetrics)>>,
}

impl MetricCache {
    fn metrics(&mut self, index: usize, line: &Line, px: f32) -> LineMetrics {
        let mut hash = 0xcbf2_9ce4_8422_2325u64;
        for byte in line.text.bytes() {
            hash ^= u64::from(byte);
            hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
        }
        if let Some(Some((key, metrics))) = self.lines.get(index) {
            if *key == hash {
                return metrics.clone();
            }
        }
        let shaped = shape(&line.text, px, crate::BOLD);
        let mut starts = Vec::new();
        let mut ends = Vec::new();
        for (byte, ch) in line.text.char_indices() {
            let end = byte + ch.len_utf8();
            let x0 = shaped.glyphs.iter()
                .filter(|glyph| glyph.start < end && glyph.end > byte)
                .map(|glyph| glyph.x)
                .fold(f32::INFINITY, f32::min);
            let x1 = shaped.glyphs.iter()
                .filter(|glyph| glyph.start < end && glyph.end > byte)
                .map(|glyph| glyph.x + glyph.width)
                .fold(f32::NEG_INFINITY, f32::max);
            let (start, stop) = if x0.is_finite() && x1.is_finite() && x1 >= x0 {
                (x0 / px, x1 / px)
            } else {
                let fallback = shaped.x_at(byte) / px;
                (fallback, fallback + 0.1)
            };
            starts.push(start);
            ends.push(stop);
        }
        let metrics = LineMetrics {
            starts,
            ends,
            total: (shaped.width / px).max(0.1),
        };
        if self.lines.len() <= index {
            self.lines.resize(index + 1, None);
        }
        self.lines[index] = Some((hash, metrics.clone()));
        metrics
    }
}

struct RasterEntry {
    line_start: u64,
    px: u32,
    tint: u32,
    raster: Raster,
}

impl Cache {
    fn path(&mut self, count: usize, seed: u64) -> &[Station] {
        let key = (count, seed);
        if self.path_key != Some(key) || self.frames.len() != count {
            self.frames = build_path(count, seed);
            self.path_key = Some(key);
        }
        &self.frames
    }

    fn prepare_clouds(&mut self, count: usize, seed: u64) {
        let key = (count, seed);
        if self.cloud_key != Some(key) || self.clouds.len() != count {
            self.clouds = vec![None; count];
            self.cloud_key = Some(key);
        }
    }

    fn cloud(&mut self, index: usize, seed: u64) -> &[CloudPoint] {
        if self.clouds[index].is_none() {
            let place = placement(index, seed);
            self.clouds[index] = Some(build_cloud(index, seed, place));
        }
        self.clouds[index].as_deref().unwrap_or(&[])
    }

    fn prepare_metrics(&self, count: usize, seed: u64) {
        let mut cache = self.metric_cache.borrow_mut();
        let key = (count, seed);
        if cache.key != Some(key) || cache.lines.len() != count {
            cache.lines = vec![None; count];
            cache.key = Some(key);
        }
    }

    fn metrics(&self, index: usize, line: &Line) -> LineMetrics {
        self.metric_cache.borrow_mut().metrics(index, line, 64.0)
    }

    fn translation(&mut self, text: &str, px: f32, width: f32) -> String {
        let mut hash = 0xcbf2_9ce4_8422_2325u64;
        for byte in text.bytes() {
            hash ^= u64::from(byte);
            hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
        }
        let key = (hash, (px * 10.0).round().to_bits(), (width * 2.0).round().to_bits());
        if self.translation_key != Some(key) {
            self.translation = crate::clamp_lines(text, px, crate::BOLD, width, 2);
            self.translation_key = Some(key);
        }
        self.translation.clone()
    }

    fn prepare_rasters(&mut self, count: usize, seed: u64) {
        let key = (count, seed);
        if self.raster_key != Some(key) {
            self.rasters.clear();
            self.suffix_raster = None;
            self.raster_key = Some(key);
        }
    }

    fn neighbor_raster(
        &mut self,
        line: &Line,
        px: f32,
        tint: Rgb,
        rainbow_offset: Option<usize>,
        scene: &Scene<'_>,
    ) -> Option<&Raster> {
        // Quantise to 4 px buckets and let the GPU image scale cover the camera's continuous
        // perspective change. Neighbor planes in the original are rasterised textures too.
        let bucket = ((px / 4.0).round() * 4.0).clamp(6.0, 120.0);
        let tint_key = match rainbow_offset {
            Some(offset) => rainbow_key(scene, offset),
            None => (u32::from(tint.r) << 16) | (u32::from(tint.g) << 8) | u32::from(tint.b),
        };
        let start = line.start.to_bits();
        let px_key = bucket.to_bits();
        if !self.rasters.iter().any(|entry| entry.line_start == start && entry.px == px_key && entry.tint == tint_key) {
            let raster = match rainbow_offset {
                Some(offset) => {
                    let colors: Vec<iced_core::Color> = rainbow::cycle(scene, offset)
                        .into_iter()
                        .map(|c| iced_core::Color::from_rgb8(c.r, c.g, c.b))
                        .collect();
                    raster_rainbow_line(&line.text, bucket, &colors)
                }
                None => {
                    let c = iced_core::Color::from_rgb8(tint.r, tint.g, tint.b);
                    raster_line(&line.text, bucket, c)
                }
            };
            if let Some(raster) = raster {
                if self.rasters.len() >= 36 {
                    self.rasters.remove(0);
                }
                self.rasters.push(RasterEntry { line_start: start, px: px_key, tint: tint_key, raster });
            }
        }
        self.rasters
            .iter()
            .find(|entry| entry.line_start == start && entry.px == px_key && entry.tint == tint_key)
            .map(|entry| &entry.raster)
    }

    /// High-res rainbow raster for the active line; the caller scales the bucket image by the
    /// exact font ratio and clips it to the sung prefix, so each frame costs one or two images
    /// instead of one shaped text call per glyph.
    fn rainbow_raster(
        &mut self,
        line: &Line,
        px: f32,
        offset: usize,
        scene: &Scene<'_>,
    ) -> Option<&Raster> {
        let bucket = rainbow_bucket(px);
        let px_key = bucket.to_bits();
        let tint_key = rainbow_key(scene, offset);
        let start = line.start.to_bits();
        if !self.rasters.iter().any(|entry| entry.line_start == start && entry.px == px_key && entry.tint == tint_key) {
            let colors: Vec<iced_core::Color> = rainbow::cycle(scene, offset)
                .into_iter()
                .map(|c| iced_core::Color::from_rgb8(c.r, c.g, c.b))
                .collect();
            if let Some(raster) = raster_rainbow_line(&line.text, bucket, &colors) {
                if self.rasters.len() >= 36 {
                    self.rasters.remove(0);
                }
                self.rasters.push(RasterEntry { line_start: start, px: px_key, tint: tint_key, raster });
            }
        }
        self.rasters
            .iter()
            .find(|entry| entry.line_start == start && entry.px == px_key && entry.tint == tint_key)
            .map(|entry| &entry.raster)
    }

    /// Plain theme-ink raster of the unsung suffix (from `from_byte` to end), cached for the
    /// current suffix length so per-character progress never re-shapes on every frame.
    fn suffix_raster(
        &mut self,
        line: &Line,
        from_byte: usize,
        px: f32,
        scene: &Scene<'_>,
    ) -> Option<&Raster> {
        let bucket = rainbow_bucket(px);
        let px_key = bucket.to_bits();
        let tint = scene.theme.primary;
        let key = 0x4000_0000u32
            | ((tint.r > 150) as u32) << 30
            | (from_byte as u32 & 0x3FFF_FFFF);
        let start = line.start.to_bits();
        let hit = matches!(
            &self.suffix_raster,
            Some((held_start, held_px, held_key, _))
                if *held_start == start && *held_px == px_key && *held_key == key
        );
        if !hit {
            let suffix = line.text.get(from_byte..)?;
            let color = iced_core::Color::from_rgb8(tint.r, tint.g, tint.b);
            let raster = raster_line(suffix, bucket, color)?;
            self.suffix_raster = Some((start, px_key, key, raster));
        }
        self.suffix_raster.as_ref().map(|entry| &entry.3)
    }

    fn timings(&mut self, line: &Line) -> &[(f64, f64)] {
        let mut hash = 0xcbf2_9ce4_8422_2325u64;
        for byte in line.text.bytes() {
            hash ^= u64::from(byte);
            hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
        }
        let key = (line.start.to_bits(), hash, line.text.len());
        if self.timing_key != Some(key) {
            self.timings = char_timings(line);
            self.timing_key = Some(key);
        }
        &self.timings
    }
}

fn rainbow_bucket(px: f32) -> f32 {
    ((px / 2.0).round() * 2.0).clamp(12.0, 140.0)
}

fn rainbow_key(scene: &Scene<'_>, offset: usize) -> u32 {
    let bg = scene.theme.background;
    let luminance = 0.2126 * f32::from(bg.r) + 0.7152 * f32::from(bg.g) + 0.0722 * f32::from(bg.b);
    0x8000_0000 | ((luminance > 150.0) as u32) << 30 | (offset as u32 % rainbow::PALETTE.len() as u32)
}

pub fn manifest() -> crate::tuning::Manifest {
    let mut manifest = crate::tuning::Manifest::plain("diorama_tuning", &[], &[]);
    manifest.reset_key = Some("notifications.dioramaReset");
    manifest
}

fn hash_seed(seed: &str) -> u64 {
    let mut hash = 0xcbf2_9ce4_8422_2325u64;
    for byte in seed.bytes() {
        hash ^= u64::from(byte);
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
    }
    hash
}

fn seeded_unit(mut value: u64) -> f32 {
    value = value.wrapping_add(0x9e37_79b9_7f4a_7c15);
    value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    value ^= value >> 31;
    (value >> 40) as f32 / 16_777_215.0
}

fn build_path(count: usize, seed: u64) -> Vec<Station> {
    let n = count.max(1);
    let base = seed as f32;
    let mut positions = Vec::with_capacity(n + 1);
    let mut pos = V3::new(0.0, 0.0, 0.0);
    for i in 0..=n {
        positions.push(pos);
        let j = i as f32;
        let yaw = MAX_YAW
            * ((j * 0.23 + base * 0.017).sin() * 0.62 + (j * 0.11 + base * 0.041 + 1.3).sin() * 0.38);
        let pitch = MAX_PITCH * (j * 0.17 + base * 0.029 + 0.7).sin();
        let cp = pitch.cos();
        let dir = V3::new(yaw.sin() * cp, pitch.sin(), -yaw.cos() * cp);
        pos = pos.add(dir.mul(STEP_DISTANCE));
    }
    let mut frames = Vec::with_capacity(n);
    for i in 0..n {
        let forward = positions[i + 1].sub(positions[i]).norm();
        let right = forward.cross(WORLD_UP).norm();
        let up = right.cross(forward).norm();
        frames.push(Station { pos: positions[i], forward, right, up });
    }
    frames
}

fn placement(index: usize, base: u64) -> Placement {
    let i = index as u64;
    let jitter_r = (seeded_unit(base.wrapping_add(i * 11 + 2)) - 0.5) * 0.6;
    let jitter_u = (seeded_unit(base.wrapping_add(i * 11 + 4)) - 0.5) * 0.6;
    let jf = index as f32;
    let bf = base as f32;
    let wander_r = (jf * 0.47 + bf * 0.019).sin() * 0.7 + jitter_r;
    let wander_u = (jf * 0.29 + bf * 0.027 + 0.9).sin() * 0.7 + jitter_u;
    Placement {
        offset_r: wander_r * TEXT_OFFSET_R,
        offset_u: wander_u * TEXT_OFFSET_U,
        scale: 0.82 + seeded_unit(base.wrapping_add(i * 11 + 5)) * 0.46,
        roll: (seeded_unit(base.wrapping_add(i * 11 + 6)) - 0.5) * 2.0 * TEXT_ROLL,
        look_r: (seeded_unit(base.wrapping_add(i * 11 + 8)) - 0.5) * 2.0 * TEXT_LOOK,
    }
}

#[derive(Clone, Copy)]
enum ShotKind {
    PushIn,
    PullBack,
    Orbit,
    Track,
    Crane,
    Swell,
}

fn shot_kind(index: usize, base: u64) -> ShotKind {
    match (base.wrapping_add(index as u64 * 7 + 3)) % 6 {
        0 => ShotKind::PushIn,
        1 => ShotKind::PullBack,
        2 => ShotKind::Orbit,
        3 => ShotKind::Track,
        4 => ShotKind::Crane,
        _ => ShotKind::Swell,
    }
}

fn ease_in_out(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    if t < 0.5 { 2.0 * t * t } else { 1.0 - (-2.0 * t + 2.0).powi(2) / 2.0 }
}

fn smoothstep(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn shot_offset(index: usize, base: u64, progress: f32, hero: f32, lift: f32, move_scale: f32) -> Shot {
    let e = ease_in_out(progress);
    let dir = if seeded_unit(base.wrapping_add(index as u64 * 31 + 5)) > 0.5 { 1.0 } else { -1.0 };
    let (right, up, back) = match shot_kind(index, base) {
        ShotKind::PushIn => (0.0, lift * (1.2 - 0.5 * e) + 0.15, hero * (1.28 - 0.43 * e)),
        ShotKind::PullBack => (0.0, lift + 1.7 * e, hero * (0.85 + 1.15 * e)),
        ShotKind::Orbit => {
            let theta = dir * 0.55 * (2.0 * e - 1.0);
            (hero * theta.sin(), lift + 0.4, hero * theta.cos())
        }
        ShotKind::Track => (dir * hero * 0.34 * (PI * progress.clamp(0.0, 1.0)).sin(), lift + 0.12, hero * 1.06),
        ShotKind::Crane => {
            let (from, to) = if dir > 0.0 { (-1.5, 2.4) } else { (2.4, -1.4) };
            (0.0, from + (to - from) * e, hero * 1.05)
        }
        ShotKind::Swell => {
            let arc = (PI * e).sin();
            (0.0, lift + 0.55 * arc, hero * (1.15 - 0.25 * arc))
        }
    };
    Shot {
        right: right * move_scale,
        up: lift + (up - lift) * move_scale,
        back: hero + (back - hero) * move_scale,
    }
}

#[derive(Clone, Copy)]
enum CloudShape {
    Box,
    Sphere,
    Cone,
    Torus,
}

#[derive(Clone, Copy)]
struct CloudSpec {
    shape: CloudShape,
    r: f32,
    u: f32,
    d: f32,
    scale: f32,
    stretch: f32,
    slot: u8,
}

fn cloud_spec(shape: CloudShape, r: f32, u: f32, d: f32, scale: f32, stretch: f32, slot: u8) -> CloudSpec {
    CloudSpec { shape, r, u, d, scale, stretch, slot }
}

/// Mirror of the original `buildFormation` shot families: gate pillars for a push-in, a balanced
/// reveal for a pull-back, an orbit of beads, a receding colonnade, overhead arch, and totems.
fn cloud_specs(index: usize, base: u64) -> Vec<CloudSpec> {
    let salt = base.wrapping_add(index as u64 * 97);
    let rnd = |k: u64| seeded_unit(salt.wrapping_add(k));
    let mut specs = Vec::with_capacity(8);
    match shot_kind(index, base) {
        ShotKind::PushIn => {
            let gate = 4.3 + rnd(1) * 0.5;
            for (idx, side) in [-1.0f32, 1.0].into_iter().enumerate() {
                let k = idx as u64;
                specs.push(cloud_spec(
                    CloudShape::Box,
                    side * gate,
                    -0.6,
                    0.5 + rnd(k) * 0.5,
                    0.55 + rnd(2 + k) * 0.2,
                    2.8 + rnd(6 + k) * 0.8,
                    k as u8,
                ));
                specs.push(cloud_spec(
                    CloudShape::Box,
                    side * (gate + 1.6),
                    0.6,
                    4.5 + rnd(3 + k) * 2.0,
                    0.7 + rnd(4 + k) * 0.3,
                    3.4,
                    1 - k as u8,
                ));
            }
        }
        ShotKind::PullBack => {
            for side in [-1.0f32, 1.0] {
                specs.push(cloud_spec(
                    CloudShape::Sphere,
                    side * (5.8 + rnd(9) * 0.5),
                    1.25,
                    6.8 + rnd(11),
                    1.25 + rnd(12) * 0.25,
                    1.0,
                    if side < 0.0 { 0 } else { 1 },
                ));
            }
            for j in 0..2u64 {
                let shape = if j == 0 { CloudShape::Box } else { CloudShape::Cone };
                let jf = j as f32;
                for side in [-1.0f32, 1.0] {
                    specs.push(cloud_spec(
                        shape,
                        side * (4.4 + jf * 1.15),
                        -1.4 + jf * 2.2,
                        2.2 + jf * 2.1,
                        0.58 + rnd(j * 4) * 0.18,
                        if j == 0 { 1.5 } else { 1.0 },
                        if j == 0 { 1 } else { 0 },
                    ));
                }
            }
        }
        ShotKind::Orbit => {
            let count = 6u64;
            let radius = 4.4 + rnd(1) * 0.6;
            for j in 0..count {
                let a = j as f32 / count as f32 * TAU + rnd(2) * 0.6;
                let shape = if j == 0 { CloudShape::Torus } else { CloudShape::Sphere };
                specs.push(cloud_spec(
                    shape,
                    a.cos() * radius,
                    a.sin() * radius,
                    0.6 + rnd(10 + j) * 1.4,
                    0.42 + rnd(20 + j) * 0.32,
                    1.0,
                    (j % 2) as u8,
                ));
            }
        }
        ShotKind::Track => {
            for si in 0..2u64 {
                let side = if si == 0 { -1.0f32 } else { 1.0 };
                for j in 0..3u64 {
                    specs.push(cloud_spec(
                        CloudShape::Box,
                        side * (4.2 + rnd(si * 5 + j) * 0.4),
                        -0.4 + (rnd(si * 7 + j) - 0.5) * 0.6,
                        0.5 + j as f32 * 2.4,
                        0.5 + rnd(si * 3 + j) * 0.15,
                        2.6 + rnd(si + j) * 0.6,
                        ((si + j) % 2) as u8,
                    ));
                }
            }
        }
        ShotKind::Crane => {
            let count = 5u64;
            let radius = 3.6 + rnd(1) * 0.5;
            for j in 0..count {
                let a = PI * (0.15 + 0.7 * j as f32 / (count - 1) as f32);
                specs.push(cloud_spec(
                    CloudShape::Box,
                    a.cos() * radius,
                    a.sin().abs() * radius + 1.2,
                    0.6 + rnd(30 + j) * 0.8,
                    0.45 + rnd(40 + j) * 0.25,
                    1.4,
                    (j % 2) as u8,
                ));
            }
        }
        ShotKind::Swell => {
            let lat = 4.2 + rnd(2) * 0.5;
            for j in 0..2u64 {
                let jf = j as f32;
                for side in [-1.0f32, 1.0] {
                    specs.push(cloud_spec(
                        CloudShape::Box,
                        side * lat,
                        -1.5 + jf * 2.1,
                        1.0 + jf * 1.2,
                        0.48 - jf * 0.06,
                        1.45,
                        (j % 2) as u8,
                    ));
                }
            }
            for side in [-1.0f32, 1.0] {
                specs.push(cloud_spec(CloudShape::Sphere, side * lat, 2.65, 3.4, 0.5, 1.0, 0));
            }
        }
    }
    // A clear belt around the lyric row, same intent as the original `enforceTextClearance`.
    for (i, spec) in specs.iter_mut().enumerate() {
        let radius = spec.scale * spec.stretch.max(0.55) * 1.1;
        if spec.r.abs() - radius < 5.2 && spec.u.abs() - radius < 1.4 {
            let side = if spec.r == 0.0 { if i % 2 == 0 { 1.0 } else { -1.0 } } else { spec.r.signum() };
            spec.r = side * (5.2 + radius + 0.35);
        }
        let distance = spec.r.hypot(spec.u);
        let minimum = 2.8 + radius;
        if distance < minimum {
            let angle = if distance > 0.001 { spec.u.atan2(spec.r) } else { if i % 2 == 0 { 0.5 } else { -0.5 } };
            spec.r = angle.cos() * minimum;
            spec.u = angle.sin() * minimum;
        }
    }
    specs
}

fn build_cloud(index: usize, base: u64, place: Placement) -> Vec<CloudPoint> {
    let specs = cloud_specs(index, base);
    let mut points = Vec::with_capacity(specs.len() * 12);
    let salt = base.wrapping_add(index as u64 * 131);
    let mut counter = 0u64;
    let mut push = |points: &mut Vec<CloudPoint>, lr: f32, lu: f32, ld: f32, slot: u8, scale: f32| {
        let k = salt.wrapping_add(counter * 17 + 3);
        counter += 1;
        let size = (0.72 + seeded_unit(k) * 0.55) * scale;
        points.push(CloudPoint {
            r: place.offset_r + lr,
            u: place.offset_u + lu,
            d: (ld + 0.6).max(0.25),
            slot: slot % 3,
            size,
            phase: seeded_unit(k.wrapping_add(7)) * TAU,
        });
    };
    for spec in specs {
        let s = spec.scale;
        match spec.shape {
            CloudShape::Sphere => {
                let n = 40;
                for i in 0..n {
                    let k = i as f32;
                    let y = 1.0 - 2.0 * (k + 0.5) / n as f32;
                    let radial = (1.0 - y * y).max(0.0).sqrt();
                    let a = k * 2.399_963 + s;
                    push(&mut points, spec.r + radial * a.cos() * s, spec.u + y * s * spec.stretch, spec.d + radial * a.sin() * s, spec.slot, 1.0);
                }
            }
            CloudShape::Torus => {
                let n = 36;
                let tube = s * 0.20;
                for i in 0..n {
                    let a = i as f32 / n as f32 * TAU;
                    let b = a * 2.0;
                    let ring = s + tube * b.cos();
                    push(&mut points, spec.r + ring * a.cos(), spec.u + tube * b.sin(), spec.d + ring * a.sin(), spec.slot, 1.2);
                }
            }
            CloudShape::Box => {
                let hx = s * 0.5;
                let hy = s * 0.5 * spec.stretch;
                let hz = s * 0.5;
                let corners = [
                    (-1.0, -1.0, -1.0), (1.0, -1.0, -1.0), (1.0, 1.0, -1.0), (-1.0, 1.0, -1.0),
                    (-1.0, -1.0, 1.0), (1.0, -1.0, 1.0), (1.0, 1.0, 1.0), (-1.0, 1.0, 1.0),
                ];
                for c in corners {
                    push(&mut points, spec.r + c.0 * hx, spec.u + c.1 * hy, spec.d + c.2 * hz, spec.slot, 0.9);
                }
                // Intermediate points along every box edge make a pillar read as a point lattice
                // instead of eight isolated corners.
                for (a, b) in [
                    (0, 1), (1, 2), (2, 3), (3, 0),
                    (4, 5), (5, 6), (6, 7), (7, 4),
                    (0, 4), (1, 5), (2, 6), (3, 7),
                ] {
                    let ca = corners[a];
                    let cb = corners[b];
                    for t in [0.25f32, 0.5, 0.75] {
                        let mix = |p: f32, q: f32| p + (q - p) * t;
                        push(
                            &mut points,
                            spec.r + mix(ca.0, cb.0) * hx,
                            spec.u + mix(ca.1, cb.1) * hy,
                            spec.d + mix(ca.2, cb.2) * hz,
                            spec.slot,
                            0.82,
                        );
                    }
                }
            }
            CloudShape::Cone => {
                let n = 36;
                for i in 0..n {
                    let frac = i as f32 / (n - 1) as f32;
                    let a = i as f32 * 2.2 + s;
                    let radius = s * 0.55 * (1.0 - frac * 0.76);
                    push(
                        &mut points,
                        spec.r + a.cos() * radius,
                        spec.u + (frac - 0.5) * s * 1.45 * spec.stretch,
                        spec.d + a.sin() * radius,
                        spec.slot,
                        0.9,
                    );
                }
            }
        }
    }
    points
}



fn resolve_truck(word_progress: f32, track_width: f32, visible_half: f32) -> f32 {
    if track_width <= 0.0 {
        return 0.0;
    }
    let word_offset = (word_progress.clamp(0.0, 1.0) - 0.5) * track_width;
    let allowed = (visible_half - track_width / 2.0).abs().max(0.001);
    allowed * (word_offset / allowed).tanh()
}

fn char_timings(line: &Line) -> Vec<(f64, f64)> {
    let count = line.text.chars().count();
    if count == 0 {
        return Vec::new();
    }
    let mut out = vec![(f64::NAN, f64::NAN); count];
    if line.words.is_empty() {
        let span = (line.end - line.start).max(0.001);
        for (i, slot) in out.iter_mut().enumerate() {
            *slot = (
                line.start + span * i as f64 / count as f64,
                line.start + span * (i + 1) as f64 / count as f64,
            );
        }
        return out;
    }
    let mut byte_cursor = 0usize;
    for word in &line.words {
        if byte_cursor >= line.text.len() {
            break;
        }
        let Some(rel) = line.text[byte_cursor..].find(&word.text) else { continue };
        let abs = byte_cursor + rel;
        let words_chars = word.text.chars().count();
        if words_chars == 0 {
            byte_cursor = abs + word.text.len();
            continue;
        }
        let start_char = line.text[..abs].chars().count();
        let dur = ((word.end - word.start).max(0.001)) / words_chars as f64;
        for k in 0..words_chars {
            if let Some(slot) = out.get_mut(start_char + k) {
                let start = word.start + dur * k as f64;
                *slot = (start, start + dur);
            }
        }
        byte_cursor = abs + word.text.len();
    }
    // Unmatched characters (spaces, punctuation, a tail the word list skipped) must not keep
    // the whole-line default: that made the untouched tail look "singing" from the line start
    // and lit a huge glow run ahead of the karaoke cursor. Distribute each gap evenly between
    // its matched neighbours instead.
    let mut i = 0;
    while i < count {
        if !out[i].0.is_nan() {
            i += 1;
            continue;
        }
        let gap_start = i;
        while i < count && out[i].0.is_nan() {
            i += 1;
        }
        let gap_end = i;
        let left = if gap_start > 0 { out[gap_start - 1].1 } else { line.start };
        let right = if gap_end < count { out[gap_end].0 } else { line.end };
        let (from, to) = if right > left { (left, right) } else { (line.start, line.end.max(line.start + 0.001)) };
        let n = (gap_end - gap_start) as f64;
        for (slot_index, slot) in out[gap_start..gap_end].iter_mut().enumerate() {
            *slot = (
                from + (to - from) * slot_index as f64 / n,
                from + (to - from) * (slot_index + 1) as f64 / n,
            );
        }
    }
    out
}

struct Camera {
    pos: V3,
    right: V3,
    up: V3,
    forward: V3,
    focal: f32,
    width: f32,
    height: f32,
}

impl Camera {
    fn project(&self, point: V3) -> Option<(Point, f32, f32)> {
        let rel = point.sub(self.pos);
        let depth = rel.dot(self.forward);
        if depth <= 0.15 {
            return None;
        }
        let x = self.width / 2.0 + rel.dot(self.right) / depth * self.focal;
        let y = self.height / 2.0 - rel.dot(self.up) / depth * self.focal;
        Some((Point::new(x, y), depth, self.focal / depth))
    }
}

struct View<'a> {
    line: &'a Line,
    index: usize,
    offset: i32,
    station: Station,
    roll: f32,
    depth: f32,
    screen: Point,
    font_px: f32,
    opacity: f32,
    active: bool,
    metrics: LineMetrics,
}

pub fn draw(scene: &Scene<'_>, cache: &mut Cache, frame: &mut Frame, size: Size) {
    if size.width < 2.0 || size.height < 2.0 {
        return;
    }
    let face = scene.theme.background;
    let glowc = scene.theme.accent;
    let edge = scene.theme.primary;
    let dim = scene.theme.secondary;
    let time = scene.time as f32;
    let energy = (scene.audio.power / 255.0).clamp(0.0, 1.0);
    let bass = (scene.audio.bass / 255.0).clamp(0.0, 1.0);
    let _ = bass;

    frame.fill_rectangle(Point::ORIGIN, size, Fill::from(color(face, 1.0)));
    let min_side = size.width.min(size.height);

    let lines = &scene.lyrics.lines;
    if lines.is_empty() {
        draw_empty(frame, size, time, dim, edge, glowc);
        return;
    }

    let seed = hash_seed(scene.seed);
    let rainbow_enabled = rainbow::enabled(scene);
    let rainbow_base = if rainbow_enabled { Some(rainbow::base(scene)) } else { None };
    let line_rainbow_offsets: Vec<usize> = match rainbow_base {
        Some(base) => {
            let mut offsets = Vec::with_capacity(lines.len());
            let mut visible_before = 0usize;
            for line in lines {
                offsets.push((base + visible_before) % rainbow::PALETTE.len());
                visible_before += line.text.chars().filter(|ch| !ch.is_whitespace()).count();
            }
            offsets
        }
        None => Vec::new(),
    };
    cache.prepare_clouds(lines.len(), seed);
    cache.prepare_metrics(lines.len(), seed);
    cache.prepare_rasters(lines.len(), seed);
    // Clone the small station table so the immutable metrics cache can be read alongside it.
    let path = cache.path(lines.len(), seed).to_vec();
    let active_idx = lines.partition_point(|line| line.start <= scene.time).checked_sub(1);
    let focus = active_idx.unwrap_or(0).min(lines.len() - 1);
    let focus_line = &lines[focus];
    let render_end = focus_line.words.last().map_or(focus_line.end, |word| word.end);
    let span = (render_end - focus_line.start).max(0.001);
    let progress = if active_idx.is_some() { ((scene.time - focus_line.start) / span).clamp(0.0, 1.0) as f32 } else { 0.0 };
    let hold = if active_idx.is_some() && scene.time > render_end {
        (1.0 - ((scene.time - render_end) / 0.9).clamp(0.0, 1.0)) as f32
    } else {
        1.0
    };

    let focal = min_side * 1.22;
    let hero = HERO_DISTANCE;
    let base_frame = path[focus];
    let focus_place = placement(focus, seed);
    let units = cache.metrics(focus, focus_line).total.max(0.1);
    let font_world_base = LINE_FONT_SIZE * scene.font_scale.clamp(0.55, 1.7);
    let font_at_hero = font_world_base * focal / hero;
    let fit = ((TARGET_FRAME_WIDTH_FRACTION * size.width) / (units * font_at_hero).max(1.0)).clamp(MIN_FIT_SCALE, 1.28);
    let focus_font_world = font_world_base * fit * focus_place.scale.sqrt();
    let focus_width_world = units * focus_font_world;
    let aspect = size.width / size.height;
    let visible_half = hero * (FOV_Y * 0.5).tan() * aspect * SAFE_FRAME;
    let truck = resolve_truck(progress, focus_width_world, visible_half) * hold * 0.55;
    let mut base = base_frame.local(focus_place.offset_r + truck, focus_place.offset_u, 0.0);

    if active_idx.is_some() && focus > 0 && scene.time - focus_line.start < 0.55 {
        let prev = path[focus - 1];
        let prev_place = placement(focus - 1, seed);
        let prev_base = prev.local(prev_place.offset_r, prev_place.offset_u, 0.0);
        let blend = smoothstep(((scene.time - focus_line.start) / 0.55) as f32);
        base = prev_base.mul(1.0 - blend).add(base.mul(blend));
    }

    let (move_scale, drift_scale) = match scene.theme.intensity {
        folia_core::AnimationIntensity::Calm => (0.6, 0.4),
        folia_core::AnimationIntensity::Normal => (1.0, 0.62),
        folia_core::AnimationIntensity::Chaotic => (1.35, 0.85),
    };
    let settle = if active_idx.is_some() && scene.time > render_end { hold } else { 1.0 };
    let shot = shot_offset(focus, seed, progress, hero, CAMERA_LIFT, move_scale * settle);
    let phase = seeded_unit(seed.wrapping_add(focus as u64 * 13 + 1)) * TAU;
    let drift_x = (time * 0.23 + phase).sin() * SWAY_AMP * drift_scale;
    let drift_y = (time * 0.19 + phase * 1.7).cos() * LIFT_AMP * 0.5 * drift_scale;
    let drift_back = (time * 0.14 + phase * 0.6).sin() * DIST_AMP * 0.5 * drift_scale;
    let target = base.add(base_frame.right.mul(focus_place.look_r * 0.42)).add(base_frame.up.mul(0.04));
    let cam_pos = base
        .add(base_frame.right.mul(shot.right + drift_x))
        .add(base_frame.up.mul(shot.up + drift_y))
        .sub(base_frame.forward.mul(shot.back + drift_back));
    let cam_forward = target.sub(cam_pos).norm();
    let cam_right = cam_forward.cross(WORLD_UP).norm();
    let cam_up = cam_right.cross(cam_forward).norm();
    let camera = Camera { pos: cam_pos, right: cam_right, up: cam_up, forward: cam_forward, focal, width: size.width, height: size.height };

    draw_motes(frame, &camera, &path[focus], focus, seed, time, energy, dim);

    let mut views: Vec<View<'_>> = Vec::with_capacity(LINES_BEHIND + LINES_AHEAD + 1);
    let start = focus.saturating_sub(LINES_BEHIND);
    let end = (focus + LINES_AHEAD).min(lines.len() - 1);
    for index in start..=end {
        let line = &lines[index];
        let station = path[index];
        let place = placement(index, seed);
        let line_metrics = cache.metrics(index, line);
        let line_units = line_metrics.total.max(0.1);
        let font_hero = font_world_base * focal / hero;
        let line_fit = ((TARGET_FRAME_WIDTH_FRACTION * size.width) / (line_units * font_hero).max(1.0)).clamp(MIN_FIT_SCALE, 1.28);
        let font_world = font_world_base * line_fit * place.scale.sqrt();
        let center = station.local(place.offset_r, place.offset_u, 0.0);
        let Some((screen, depth, scale)) = camera.project(center) else { continue };
        let offset = index as i32 - focus as i32;
        let base_opacity = match offset {
            0 => 1.0,
            -1 => 0.24,
            -2 => 0.08,
            1 => 0.18,
            2 => 0.09,
            3 => 0.035,
            _ => 0.0,
        };
        let fog = ((FOG_FAR - depth) / (FOG_FAR - FOG_NEAR)).clamp(0.0, 1.0);
        let near = if depth < 2.0 { ((depth - 0.7) / 1.3).clamp(0.0, 1.0) } else { 1.0 };
        let waiting_dim = if active_idx.is_none() && index == focus { 0.62 } else { 1.0 };
        let opacity = base_opacity * fog * near * waiting_dim;
        let font_px = font_world * scale;
        if opacity <= 0.02 || font_px < 1.2 {
            continue;
        }
        views.push(View {
            line,
            index,
            offset,
            station,
            roll: place.roll,
            depth,
            screen,
            font_px,
            opacity,
            active: active_idx == Some(index) && offset == 0,
            metrics: line_metrics,
        });
    }
    views.sort_by(|a, b| b.depth.partial_cmp(&a.depth).unwrap_or(std::cmp::Ordering::Equal));

    // Point-cloud formations sit behind the lyric planes. One path per colour layer and view keeps
    // draw calls bounded even though each cloud contains dozens of points.
    for view in &views {
        let fog = ((FOG_FAR - view.depth) / (FOG_FAR - FOG_NEAR)).clamp(0.0, 1.0);
        let base = if view.active { 0.86 } else { (0.66 * view.opacity.sqrt()).clamp(0.0, 0.54) };
        let clouds = cache.cloud(view.index, seed);
        let stride = if view.active { 1 } else { 2 };
        draw_cloud_layer(frame, &camera, view.station, clouds, 0, time, energy, edge, base * fog, stride);
        draw_cloud_layer(frame, &camera, view.station, clouds, 1, time, energy, glowc, base * fog * 0.92, stride);
    }
    for view in &views {
        let rainbow_offset = line_rainbow_offsets.get(view.index).copied();
        if view.active {
            let active_raster = rainbow_offset.and_then(|offset| {
                cache.rainbow_raster(view.line, view.font_px, offset, scene).cloned()
            });
            let timings = cache.timings(view.line).to_vec();
            let mut first_unsung: Option<(usize, usize)> = None;
            if rainbow_offset.is_some() {
                for (idx, (byte, ch)) in view.line.text.char_indices().enumerate() {
                    if ch.is_whitespace() {
                        continue;
                    }
                    let (_, end) = timings
                        .get(idx)
                        .copied()
                        .unwrap_or((view.line.start, view.line.end));
                    if scene.time >= end {
                        continue;
                    }
                    first_unsung = Some((idx, byte));
                    break;
                }
            }
            let suffix_raster = first_unsung.and_then(|(_, byte)| {
                cache.suffix_raster(view.line, byte, view.font_px, scene).cloned()
            });
            draw_active_text(
                frame,
                view,
                scene,
                scene.time,
                &timings,
                glowc,
                rainbow_offset,
                active_raster.as_ref(),
                first_unsung,
                suffix_raster.as_ref(),
            );
        } else {
            // Rainbow mode keeps non-active rows plain theme ink (white on dark) with no
            // rainbow or waiting tint, only the active row carries rainbow colours.
            let tint = if rainbow_enabled {
                scene.theme.primary
            } else if view.offset < 0 {
                edge
            } else {
                dim
            };
            let alpha = view.opacity.clamp(0.0, 1.0) * if view.offset < 0 { 0.76 } else { 0.72 };
            if let Some(raster) = cache.neighbor_raster(view.line, view.font_px, tint, None, scene) {
                let handle = raster.handle.clone();
                let width = raster.width;
                let height = raster.height;
                frame.with_save(|frame| {
                    frame.translate(Vector::new(view.screen.x, view.screen.y));
                    frame.rotate(-view.roll);
                    frame.draw_image(
                        Rectangle::new(Point::new(-width * 0.5, -height * 0.5), Size::new(width, height)),
                        iced_widget::canvas::Image::new(handle).opacity(alpha),
                    );
                });
            }
        }
    }
    if let Some(view) = views.iter().find(|view| view.active) {
        draw_translation(frame, view.line, size, scene, view.opacity, cache);
    } else if active_idx.is_none() {
        // Paused before the first line: no lyric block yet, keep the background quiet.
    }
}


fn push_dot(builder: &mut iced_widget::canvas::path::Builder, center: Point, radius: f32) {
    let r = radius.max(0.4);
    let d = r * 0.92;
    builder.move_to(Point::new(center.x, center.y - r));
    builder.line_to(Point::new(center.x + d, center.y));
    builder.line_to(Point::new(center.x, center.y + r));
    builder.line_to(Point::new(center.x - d, center.y));
    builder.close();
}

fn draw_empty(frame: &mut Frame, size: Size, time: f32, dim: Rgb, edge: Rgb, glowc: Rgb) {
    let center = Point::new(size.width * 0.5, size.height * 0.47);
    let side = size.width.min(size.height);
    let path = Path::new(|builder| {
        for i in 0..9u64 {
            let angle = i as f32 * 0.7 + time * 0.12;
            let radius = side * (0.12 + seeded_unit(i + 2) * 0.28);
            let x = center.x + angle.cos() * radius;
            let y = center.y + angle.sin() * radius * 0.55;
            let block = side * (0.008 + seeded_unit(i + 9) * 0.012);
            builder.circle(Point::new(x, y), block);
        }
    });
    frame.fill(&path, color(edge.mix(dim, 0.4), 0.32));
    frame.fill(&Path::circle(center, side * 0.06), color(glowc, 0.05));
}

fn draw_motes(
    frame: &mut Frame,
    camera: &Camera,
    station: &Station,
    focus: usize,
    seed: u64,
    time: f32,
    energy: f32,
    dim: Rgb,
) {
    let count = 48u64;
    let path = Path::new(|builder| {
        for i in 0..count {
            let hash = seed.wrapping_add(i * 97 + focus as u64 * 41);
            let r1 = seeded_unit(hash + 1);
            let r2 = seeded_unit(hash + 2);
            let r3 = seeded_unit(hash + 3);
            let r4 = seeded_unit(hash + 4);
            let ahead = -4.0 + r3 * 25.0;
            let sway = (time * (0.15 + r4 * 0.25) + r1 * TAU).sin() * 0.25 * (1.0 + energy * 0.5);
            let right = (r1 - 0.5) * 6.4 + sway;
            let up = (r2 - 0.5) * 4.2 + (time * 0.12 + r4 * TAU).cos() * 0.18;
            let point = station.local(right, up, ahead);
            let Some((screen, depth, scale)) = camera.project(point) else { continue };
            if depth < 1.0 || depth > FOG_FAR {
                continue;
            }
            let fog = ((FOG_FAR - depth) / (FOG_FAR - FOG_NEAR)).clamp(0.0, 1.0);
            let radius = (0.75 + r4 * 1.2) * fog * scale.clamp(0.5, 1.2);
            if radius > 0.35 {
                push_dot(builder, screen, radius);
            }
        }
    });
    frame.fill(&path, color(dim, 0.20 + energy * 0.08));
}

#[allow(clippy::too_many_arguments)]
fn draw_cloud_layer(
    frame: &mut Frame,
    camera: &Camera,
    station: Station,
    points: &[CloudPoint],
    slot: u8,
    time: f32,
    energy: f32,
    tint: Rgb,
    alpha: f32,
    stride: usize,
) {
    if alpha <= 0.012 || points.is_empty() {
        return;
    }
    let mut drew = false;
    let path = Path::new(|builder| {
        for (i, point) in points.iter().enumerate() {
            if point.slot != slot || (stride > 1 && !i.is_multiple_of(stride)) {
                continue;
            }
            let breath = 1.0 + energy * 0.045 + (time * 0.6 + point.phase).sin() * 0.02;
            let r = point.r * breath;
            let u = point.u * breath + (time * 0.32 + point.phase * 1.7).sin() * 0.045;
            let world = station.local(r, u, point.d);
            let Some((screen, depth, scale)) = camera.project(world) else { continue };
            if depth <= 0.6 || depth >= FOG_FAR {
                continue;
            }
            let fog = ((FOG_FAR - depth) / (FOG_FAR - FOG_NEAR)).clamp(0.0, 1.0);
            let radius = (point.size * 0.036 * scale).clamp(1.0, 3.6) * (0.65 + fog * 0.35);
            push_dot(builder, screen, radius);
            drew = true;
        }
    });
    if drew {
        frame.fill(&path, color(tint, alpha));
    }
}

fn draw_run(frame: &mut Frame, text: &str, left_x: f32, font_px: f32, tint: iced_core::Color) {
    if text.is_empty() {
        return;
    }
    frame.fill_text(Text {
        content: text.to_owned(),
        position: Point::new(left_x, 0.0),
        color: tint,
        size: font_px.into(),
        font: crate::BOLD,
        align_x: Alignment::Left,
        align_y: iced_core::alignment::Vertical::Center,
        shaping: iced_widget::text::Shaping::Advanced,
        ..Text::default()
    });
}

fn draw_glow_char(frame: &mut Frame, ch: char, center_x: f32, font_px: f32, tint: iced_core::Color, scale: f32) {
    let mut buffer = [0u8; 4];
    let text = ch.encode_utf8(&mut buffer);
    frame.with_save(|frame| {
        frame.translate(Vector::new(center_x, 0.0));
        frame.scale(scale);
        frame.fill_text(Text {
            content: text.to_owned(),
            position: Point::new(0.0, 0.0),
            color: tint,
            size: font_px.into(),
            font: crate::BOLD,
            align_x: Alignment::Center,
            align_y: iced_core::alignment::Vertical::Center,
            shaping: iced_widget::text::Shaping::Advanced,
            ..Text::default()
        });
    });
}

fn draw_active_text(
    frame: &mut Frame,
    view: &View<'_>,
    scene: &Scene<'_>,
    time: f64,
    timings: &[(f64, f64)],
    glowc: Rgb,
    rainbow_offset: Option<usize>,
    rainbow_raster: Option<&Raster>,
    first_unsung: Option<(usize, usize)>,
    suffix_raster: Option<&Raster>,
) {
    let font_px = view.font_px;
    let metrics = &view.metrics;
    let total = metrics.total * font_px;
    let origin = -total * 0.5;
    let text = view.line.text.as_str();
    let center = view.screen;
    let roll = view.roll;
    let opacity = view.opacity.clamp(0.0, 1.0);
    let char_timing = |idx: usize| timings.get(idx).copied().unwrap_or((view.line.start, view.line.end));
    let hue_at = |ordinal: usize| {
        rainbow_offset.map(|offset| rainbow::color_at(scene, offset, ordinal)).unwrap_or(glowc)
    };
    frame.with_save(|frame| {
        frame.translate(Vector::new(center.x, center.y));
        frame.rotate(-roll);

        // Full-line warm underlay separates the active row from the corridor behind it.
        draw_run(frame, text, origin, font_px, color(glowc, 0.075 * opacity));

        // The singing glyph and its short decaying trail glow one character at a time at the
        // exact measured cell centre, tinted with that character's own rainbow hue.
        let mut visible_ord = 0usize;
        for (idx, (_byte, ch)) in text.char_indices().enumerate() {
            if ch.is_whitespace() {
                continue;
            }
            let hue = hue_at(visible_ord);
            visible_ord += 1;
            let (start, end) = char_timing(idx);
            let decay = if time >= start && time < end {
                1.0
            } else if time >= end && time - end < 0.65 {
                let k = 1.0 - ((time - end) / 0.65) as f32;
                k * k
            } else {
                0.0
            };
            if decay <= 0.02 {
                continue;
            }
            let left = origin + metrics.starts.get(idx).copied().unwrap_or(0.0) * font_px;
            let advance = metrics.ends.get(idx).copied().unwrap_or(0.0) * font_px - (left - origin);
            let mid = left + advance.max(1.0) * 0.5;
            let alpha = (0.22 + 0.16 * decay) * opacity;
            let scale = 1.04 + 0.02 * decay + (time as f32 * 2.0).sin() * 0.006;
            draw_glow_char(frame, ch, mid, font_px, color(hue, alpha), scale);
        }

        if let (Some(offset), Some(raster)) = (rainbow_offset, rainbow_raster) {
            // Rainbow mode: unsung text is plain white (theme ink on light) with no waiting
            // colour; only the already-sung prefix is drawn with per-character rainbow hues.
            let bucket = rainbow_bucket(font_px);
            let ratio = font_px / bucket;
            let image_width = raster.width * ratio;
            let image_height = raster.height * ratio;
            let left = origin - raster.left * ratio;
            let bounds = Rectangle::new(
                Point::new(left, -image_height * 0.5),
                Size::new(image_width, image_height),
            );

            // Full-line rainbow raster is one cached GPU image; the unsung suffix is then
            // overlaid as a cached plain-white/theme-ink raster image (image-on-image keeps the
            // layer order deterministic in iced; a text layer would sit under the image).
            frame.draw_image(
                bounds,
                iced_widget::canvas::Image::new(raster.handle.clone()).opacity(0.96 * opacity),
            );
            if let Some((idx, _byte)) = first_unsung {
                if let Some(suffix) = suffix_raster {
                    let suffix_width = suffix.width * ratio;
                    let suffix_height = suffix.height * ratio;
                    let suffix_left = origin
                        + metrics.starts.get(idx).copied().unwrap_or(0.0) * font_px
                        - suffix.left * ratio;
                    frame.draw_image(
                        Rectangle::new(
                            Point::new(suffix_left, -suffix_height * 0.5),
                            Size::new(suffix_width, suffix_height),
                        ),
                        iced_widget::canvas::Image::new(suffix.handle.clone()).opacity(opacity),
                    );
                } else {
                    let left = origin + metrics.starts.get(idx).copied().unwrap_or(0.0) * font_px;
                    draw_run(frame, &text[_byte..], left, font_px, color(scene.theme.primary, opacity));
                }
            }

            visible_ord = 0;
            for (idx, (_byte, ch)) in text.char_indices().enumerate() {
                if ch.is_whitespace() {
                    continue;
                }
                let hue = rainbow::color_at(scene, offset, visible_ord);
                visible_ord += 1;
                let (start, end) = char_timing(idx);
                if time >= start && time < end {
                    let left = origin + metrics.starts.get(idx).copied().unwrap_or(0.0) * font_px;
                    let mut buffer = [0u8; 4];
                    let single = ch.encode_utf8(&mut buffer);
                    draw_run(frame, single, left, font_px, color(hue, opacity));
                }
            }
        } else if let Some(offset) = rainbow_offset {
            // Fallback if the raster could not be allocated: sung characters keep their rainbow
            // hue, unsung characters stay plain white/theme ink with no waiting colour.
            let mut visible_ord = 0usize;
            for (idx, (_byte, ch)) in text.char_indices().enumerate() {
                if ch.is_whitespace() {
                    continue;
                }
                let hue = rainbow::color_at(scene, offset, visible_ord);
                visible_ord += 1;
                let (start, end) = char_timing(idx);
                let (tint, alpha) = if time >= start && time < end {
                    (hue, 1.0)
                } else if time >= end {
                    (hue, 0.94)
                } else {
                    (scene.theme.primary, 1.0)
                };
                let left = origin + metrics.starts.get(idx).copied().unwrap_or(0.0) * font_px;
                let mut buffer = [0u8; 4];
                let single = ch.encode_utf8(&mut buffer);
                draw_run(frame, single, left, font_px, color(tint, alpha * opacity));
            }
        } else {
            // Body runs: waiting (dim) / singing (accent) / sung (primary). Runs start at their
            // measured left edge instead of being re-centred from an estimated advance.
            let mut run_start_idx = 0usize;
            let mut run_byte_start = 0usize;
            let mut run_state: Option<u8> = None;
            let draw_slice = |frame: &mut Frame, slice: &str, state: u8, left_x: f32| {
                let (tint, alpha) = match state {
                    1 => (glowc, 1.0),
                    2 => (scene.theme.primary, 0.94),
                    _ => (scene.theme.secondary, 0.50),
                };
                draw_run(frame, slice, left_x, font_px, color(tint, alpha * opacity));
            };
            for (idx, (byte, _ch)) in text.char_indices().enumerate() {
                let (start, end) = char_timing(idx);
                let state = if time >= start && time < end { 1 } else if time >= end { 2 } else { 0 };
                if run_state != Some(state) {
                    if let Some(previous) = run_state {
                        let left = origin + metrics.starts.get(run_start_idx).copied().unwrap_or(0.0) * font_px;
                        draw_slice(frame, &text[run_byte_start..byte], previous, left);
                    }
                    run_state = Some(state);
                    run_start_idx = idx;
                    run_byte_start = byte;
                }
            }
            if let Some(state) = run_state {
                let left = origin + metrics.starts.get(run_start_idx).copied().unwrap_or(0.0) * font_px;
                draw_slice(frame, &text[run_byte_start..], state, left);
            }
        }
    });
}
fn draw_translation(frame: &mut Frame, line: &Line, size: Size, scene: &Scene<'_>, opacity: f32, cache: &mut Cache) {
    let Some(translation) = line.translation.as_deref().filter(|text| !text.trim().is_empty()) else { return };
    let font_px = (size.width * 0.022).clamp(13.0, 22.0);
    let content = cache.translation(translation, font_px, size.width * 0.84);
    frame.fill_text(Text {
        content,
        position: Point::new(size.width * 0.5, size.height - font_px * 2.0),
        color: color(scene.theme.secondary.mix(scene.theme.primary, 0.35), 0.86 * opacity),
        size: font_px.into(),
        font: crate::BOLD,
        align_x: Alignment::Center,
        align_y: iced_core::alignment::Vertical::Center,
        shaping: iced_widget::text::Shaping::Advanced,
        ..Text::default()
    });
}