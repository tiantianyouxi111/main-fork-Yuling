// Diorama (镜台): lyric lines staged as luminous blocks along a winding 3D corridor. The camera
// trails the current line with per-line cinematic moves, while formation cubes, guide rails and
// dust motes sit on different depth planes and fade into the fog.
//
// Derived from `folia-android/src/components/visualizer/diorama` (whycfawa) and the tuning defaults
// in `folia-major` (chthollyphile). The original is a React Three Fiber scene; this port keeps its
// path geometry, placement rules, depth window, shot language and colour layering on an iced canvas
// with a small software perspective projection.

use std::f32::consts::{PI, TAU};

use folia_core::{Line, Rgb};
use iced_core::{Point, Size, Vector, border::Radius};
use iced_widget::canvas::{Fill, Frame, Path, Stroke, Text, gradient};
use iced_widget::text::Alignment;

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
const TEXT_YAW: f32 = 0.16;
const TEXT_LOOK: f32 = 1.1;
const LINE_FONT_SIZE: f32 = 0.62;
const MIN_FIT_SCALE: f32 = 0.28;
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
    yaw: f32,
    look_r: f32,
}

#[derive(Clone, Copy)]
struct Shot {
    right: f32,
    up: f32,
    back: f32,
}

#[derive(Default)]
pub struct Cache {
    key: Option<(usize, u64)>,
    frames: Vec<Station>,
}

impl Cache {
    fn path(&mut self, count: usize, seed: u64) -> &[Station] {
        let key = (count, seed);
        if self.key != Some(key) {
            self.frames = build_path(count, seed);
            self.key = Some(key);
        }
        &self.frames
    }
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
        yaw: (seeded_unit(base.wrapping_add(i * 11 + 7)) - 0.5) * 2.0 * TEXT_YAW,
        look_r: (seeded_unit(base.wrapping_add(i * 11 + 8)) - 0.5) * 2.0 * TEXT_LOOK,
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
    let kind = ((base.wrapping_add(index as u64 * 7 + 3)) % 6) as u8;
    let e = ease_in_out(progress);
    let dir = if seeded_unit(base.wrapping_add(index as u64 * 31 + 5)) > 0.5 { 1.0 } else { -1.0 };
    let (right, up, back) = match kind {
        0 => (0.0, lift * (1.2 - 0.5 * e) + 0.15, hero * (1.5 - 0.8 * e)),
        1 => (0.0, lift + 1.7 * e, hero * (0.85 + 1.15 * e)),
        2 => {
            let theta = dir * 0.55 * (2.0 * e - 1.0);
            (hero * theta.sin(), lift + 0.4, hero * theta.cos())
        }
        3 => (dir * hero * 0.34 * (PI * progress.clamp(0.0, 1.0)).sin(), lift + 0.12, hero * 1.06),
        4 => {
            let (from, to) = if dir > 0.0 { (-1.5, 2.4) } else { (2.4, -1.4) };
            (0.0, from + (to - from) * e, hero * 1.05)
        }
        _ => {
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

fn char_advance(ch: char) -> f32 {
    if ch.is_whitespace() {
        0.30
    } else if matches!(ch, '\u{4e00}'..='\u{9fa5}' | '\u{3040}'..='\u{30ff}' | '\u{ac00}'..='\u{d7af}') {
        1.0
    } else if matches!(ch, 'i' | 'l' | 'I' | '!' | '.' | ',' | ':' | ';' | '\'' | '`' | '|') {
        0.28
    } else if matches!(ch, 'j' | 't' | 'f' | 'r' | '(' | ')' | '[' | ']' | '-') {
        0.38
    } else if matches!(ch, 'm' | 'w' | 'M' | 'W') {
        0.82
    } else if ch.is_ascii_punctuation() {
        0.42
    } else if ch.is_ascii_uppercase() || ch.is_ascii_digit() {
        0.62
    } else if ch.is_ascii() {
        0.53
    } else {
        0.82
    }
}

fn text_units(text: &str) -> f32 {
    text.chars().map(char_advance).sum()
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
    let mut out = vec![(line.start, line.end); count];
    if line.words.is_empty() {
        let span = (line.end - line.start).max(0.001);
        for (i, slot) in out.iter_mut().enumerate() {
            let start = line.start + span * i as f64 / count as f64;
            let end = line.start + span * (i + 1) as f64 / count as f64;
            *slot = (start, end);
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
    out
}

fn luminance(rgb: Rgb) -> f32 {
    (0.2126 * f32::from(rgb.r) + 0.7152 * f32::from(rgb.g) + 0.0722 * f32::from(rgb.b)) / 255.0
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
    center: V3,
    placement: Placement,
    font_world: f32,
    width_world: f32,
    roll: f32,
    depth: f32,
    screen: Point,
    font_px: f32,
    opacity: f32,
    active: bool,
}

pub fn draw(scene: &Scene<'_>, cache: &mut Cache, frame: &mut Frame, size: Size) {
    if size.width < 2.0 || size.height < 2.0 {
        return;
    }
    let dark = luminance(scene.theme.background) < 0.5;
    let edge = if dark { Rgb::hex(0x7dd3fc) } else { Rgb::hex(0x4338ca) };
    let glowc = if dark { Rgb::hex(0xc4b5fd) } else { Rgb::hex(0x7c3aed) };
    let face = if dark { Rgb::hex(0x121826) } else { Rgb::hex(0xffffff) };
    let time = scene.time as f32;
    let energy = (scene.audio.power / 255.0).clamp(0.0, 1.0);
    let bass = (scene.audio.bass / 255.0).clamp(0.0, 1.0);

    // A soft vertical wash gives the corridor a lit centre without hard concentric bands.
    let wash = gradient::Linear::new(Point::new(0.0, size.height * 0.10), Point::new(0.0, size.height * 0.90))
        .add_stop(0.0, color(scene.theme.background, 1.0))
        .add_stop(0.48, color(scene.theme.background.mix(glowc, if dark { 0.11 } else { 0.06 }), 1.0))
        .add_stop(1.0, color(scene.theme.background, 1.0));
    frame.fill_rectangle(Point::ORIGIN, size, Fill::from(wash));
    let min_side = size.width.min(size.height);
    let _ = (energy, min_side);

    let lines = &scene.lyrics.lines;
    if lines.is_empty() {
        draw_empty(frame, size, time, face, edge, glowc, bass);
        return;
    }

    let seed = hash_seed(scene.seed);
    let path = cache.path(lines.len(), seed);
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
    let units = text_units(&focus_line.text).max(0.3);
    let font_world_base = LINE_FONT_SIZE * scene.font_scale.clamp(0.55, 1.7);
    let font_at_hero = font_world_base * focal / hero;
    let target_fraction = if size.width < size.height { 0.52 } else { 0.64 };
    let fit = ((target_fraction * size.width) / (units * font_at_hero).max(1.0)).clamp(MIN_FIT_SCALE, 1.28);
    let focus_font_world = font_world_base * fit * focus_place.scale;
    let focus_width_world = units * focus_font_world;
    let aspect = size.width / size.height;
    let visible_half = hero * (FOV_Y * 0.5).tan() * aspect * SAFE_FRAME;
    let truck = resolve_truck(progress, focus_width_world, visible_half) * hold;
    let mut base = base_frame.local(focus_place.offset_r + truck, focus_place.offset_u, 0.0);

    // Ease the camera corridor crossing at a line change instead of snapping one full step.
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

    draw_motes(frame, &camera, &path[focus], focus, seed, time, energy, scene, glowc);
    draw_rails(frame, &camera, path, focus, seed, edge, glowc);

    let mut views: Vec<View<'_>> = Vec::new();
    let start = focus.saturating_sub(LINES_BEHIND);
    let end = (focus + LINES_AHEAD).min(lines.len() - 1);
    for index in start..=end {
        let line = &lines[index];
        let station = path[index];
        let place = placement(index, seed);
        let line_units = text_units(&line.text).max(0.3);
        let font_hero = font_world_base * focal / hero;
        let target_fraction = if size.width < size.height { 0.52 } else { 0.64 };
        let line_fit = ((target_fraction * size.width) / (line_units * font_hero).max(1.0)).clamp(MIN_FIT_SCALE, 1.28);
        let font_world = font_world_base * line_fit * place.scale;
        let width_world = line_units * font_world;
        let center = station.local(place.offset_r, place.offset_u, 0.0);
        let Some((screen, depth, scale)) = camera.project(center) else { continue };
        let offset = index as i32 - focus as i32;
        let base_opacity = match offset {
            0 => 1.0,
            -1 => 0.30,
            -2 => 0.10,
            1 => 0.34,
            2 => 0.16,
            3 => 0.06,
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
            center,
            placement: place,
            font_world,
            width_world,
            roll: place.roll,
            depth,
            screen,
            font_px,
            opacity,
            active: active_idx == Some(index) && offset == 0,
        });
    }
    views.sort_by(|a, b| b.depth.partial_cmp(&a.depth).unwrap_or(std::cmp::Ordering::Equal));

    // Formation cubes around each mounted station, on the same depth planes as their lyric blocks.
    for view in &views {
        draw_formations(frame, &camera, view, seed, time, energy, bass, face, edge, glowc);
    }
    // Slab faces first, then text, so the text never gets covered by a nearer neighbour's slab.
    for view in &views {
        draw_slab(frame, &camera, view, scene, face, edge, glowc, time, energy);
    }
    for view in &views {
        if view.active {
            draw_active_text(frame, view, scene, scene.time, glowc);
        } else {
            draw_neighbor_text(frame, view, scene);
        }
    }
    if let Some(view) = views.iter().find(|view| view.active) {
        if let Some(translation) = view.line.translation.as_deref().filter(|text| !text.trim().is_empty()) {
            draw_translation(frame, view, translation, size, scene);
        }
    }
}

fn draw_empty(frame: &mut Frame, size: Size, time: f32, face: Rgb, edge: Rgb, glowc: Rgb, bass: f32) {
    let center = Point::new(size.width * 0.5, size.height * 0.47);
    let side = size.width.min(size.height);
    for i in 0..9u64 {
        let angle = i as f32 * 0.7 + time * 0.12;
        let radius = side * (0.12 + seeded_unit(i + 2) * 0.28);
        let x = center.x + angle.cos() * radius;
        let y = center.y + angle.sin() * radius * 0.55;
        let block = side * (0.016 + seeded_unit(i + 9) * 0.022) * (1.0 + bass * 0.18);
        let rect = iced_core::Rectangle::new(Point::new(x - block, y - block), Size::new(block * 2.0, block * 2.0));
        frame.fill(&Path::rounded_rectangle(rect.position(), rect.size(), 2.5.into()), color(face, 0.55));
        frame.stroke(
            &Path::rounded_rectangle(rect.position(), rect.size(), 2.5.into()),
            Stroke::default().with_width(1.0).with_color(color(edge, 0.28)),
        );
    }
    frame.fill(&Path::circle(center, side * 0.06), color(glowc, 0.06));
}

fn draw_motes(
    frame: &mut Frame,
    camera: &Camera,
    station: &Station,
    focus: usize,
    seed: u64,
    time: f32,
    energy: f32,
    scene: &Scene<'_>,
    glowc: Rgb,
) {
    let count = 86u64;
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
        let twinkle = 0.55 + 0.45 * (time * (0.6 + r4) + r1 * TAU).sin();
        let radius = (0.8 + r4 * 1.6) * fog * scale.clamp(0.7, 1.5);
        let tint = scene.theme.secondary.mix(glowc, 0.55);
        frame.fill(&Path::circle(screen, radius), color(tint, 0.16 + 0.28 * twinkle * fog + energy * 0.08));
    }
}

fn draw_rails(frame: &mut Frame, camera: &Camera, path: &[Station], focus: usize, _seed: u64, edge: Rgb, glowc: Rgb) {
    let start = focus.saturating_sub(6);
    let end = (focus + 7).min(path.len() - 1);
    for rail in [-1.0f32, 0.0, 1.0] {
        let mut points: Vec<Point> = Vec::new();
        for station in &path[start..=end] {
            let lateral = rail * 1.85;
            let vertical = if rail == 0.0 { -1.15 } else { 1.05 + rail * 0.15 };
            let point = station.local(lateral, vertical, 0.0);
            if let Some((screen, depth, _)) = camera.project(point) {
                if depth > 0.6 && depth < FOG_FAR {
                    points.push(screen);
                }
            }
        }
        if points.len() < 2 {
            continue;
        }
        let path_shape = Path::new(|builder| {
            builder.move_to(points[0]);
            for point in &points[1..] {
                builder.line_to(*point);
            }
        });
        let tint = if rail == 0.0 { glowc } else { edge };
        frame.stroke(
            &path_shape,
            Stroke::default().with_width(if rail == 0.0 { 1.6 } else { 1.0 }).with_color(color(tint, if rail == 0.0 { 0.22 } else { 0.14 })),
        );
    }
}

fn draw_cube(
    frame: &mut Frame,
    camera: &Camera,
    center: V3,
    right: V3,
    up: V3,
    forward: V3,
    half: f32,
    face: Rgb,
    edge: Rgb,
    alpha: f32,
    time: f32,
    spin: f32,
) {
    let c = spin.cos();
    let s = spin.sin();
    let ax = right.mul(c).add(forward.mul(s)).norm();
    let az = forward.mul(c).sub(right.mul(s)).norm();
    let corners = [
        center.sub(ax.mul(half)).sub(up.mul(half)).sub(az.mul(half)),
        center.add(ax.mul(half)).sub(up.mul(half)).sub(az.mul(half)),
        center.add(ax.mul(half)).add(up.mul(half)).sub(az.mul(half)),
        center.sub(ax.mul(half)).add(up.mul(half)).sub(az.mul(half)),
        center.sub(ax.mul(half)).sub(up.mul(half)).add(az.mul(half)),
        center.add(ax.mul(half)).sub(up.mul(half)).add(az.mul(half)),
        center.add(ax.mul(half)).add(up.mul(half)).add(az.mul(half)),
        center.sub(ax.mul(half)).add(up.mul(half)).add(az.mul(half)),
    ];
    let faces: [([usize; 4], V3); 6] = [
        ([0, 1, 2, 3], az.mul(-1.0)),
        ([4, 5, 6, 7], az),
        ([0, 1, 5, 4], up.mul(-1.0)),
        ([3, 2, 6, 7], up),
        ([0, 3, 7, 4], ax.mul(-1.0)),
        ([1, 2, 6, 5], ax),
    ];
    let mut projected = [None; 8];
    for (i, corner) in corners.iter().enumerate() {
        projected[i] = camera.project(*corner);
    }
    for (face_indices, normal) in faces {
        let face_center = corners[face_indices[0]]
            .add(corners[face_indices[2]])
            .mul(0.5);
        if normal.dot(camera.pos.sub(face_center)) <= 0.0 {
            continue;
        }
        let points: Vec<Point> = face_indices.iter().filter_map(|index| projected[*index].map(|(p, _, _)| p)).collect();
        if points.len() < 4 {
            continue;
        }
        let depth = camera.project(face_center).map_or(0.0, |(_, d, _)| d);
        let fog = ((FOG_FAR - depth) / (FOG_FAR - FOG_NEAR)).clamp(0.0, 1.0);
        let shade = 0.72 + 0.28 * normal.dot(camera.forward).abs();
        let quad = Path::new(|builder| {
            builder.move_to(points[0]);
            for point in &points[1..] {
                builder.line_to(*point);
            }
            builder.close();
        });
        let _ = time;
        frame.fill(&quad, color(face.mix(edge, 0.16), alpha * fog * shade));
        frame.stroke(&quad, Stroke::default().with_width(1.0).with_color(color(edge, alpha * fog * 0.55)));
    }
}

fn draw_formations(
    frame: &mut Frame,
    camera: &Camera,
    view: &View<'_>,
    seed: u64,
    time: f32,
    energy: f32,
    bass: f32,
    face: Rgb,
    edge: Rgb,
    glowc: Rgb,
) {
    let station = view.station;
    let index = view.index;
    let strength = if view.active { 1.0 } else { 0.45 };
    let alpha = ((if view.active { 0.40 } else { 0.18 }) * view.opacity.sqrt() * strength).clamp(0.0, 0.42);
    if alpha <= 0.015 {
        return;
    }
    // Rings of small cubes around each lyric station: the core "blocks at different depths" motif.
    let count = if view.active { 8 } else { 4 };
    let phase = seeded_unit(seed.wrapping_add(index as u64 * 19 + 7)) * TAU;
    let radius = if view.active { 2.15 + bass * 0.25 } else { 2.45 };
    for k in 0..count {
        let theta = phase + k as f32 / count as f32 * TAU + time * (0.18 + energy * 0.12) * if k % 2 == 0 { 1.0 } else { -0.7 };
        let right = theta.cos() * radius;
        let up = theta.sin() * radius * 0.62;
        let ahead = (k as f32 / count as f32 - 0.5) * 2.2 + (time * 0.4 + k as f32).sin() * 0.12;
        let center = station.local(right, up, ahead);
        let size = (0.13 + seeded_unit(seed.wrapping_add(index as u64 * 23 + k as u64)) * 0.14) * (1.0 + energy * 0.16);
        let spin = time * 0.35 + k as f32 * 0.8;
        draw_cube(
            frame,
            camera,
            center,
            station.right,
            station.up,
            station.forward,
            size,
            face.mix(if view.active { glowc } else { edge }, 0.22),
            if view.active { edge } else { glowc },
            alpha,
            time,
            spin,
        );
    }
    // Two loose "diorama" slabs beside the line, staggered on depth so parallax is obvious.
    for k in 0..(if view.active { 2u64 } else { 0u64 }) {
        let right = -(view.placement.offset_r.signum()).max(0.2) * (2.6 + k as f32 * 1.5);
        let up = -1.1 + k as f32 * 1.6 + (time * 0.3 + k as f32).sin() * 0.15;
        let ahead = 0.8 + k as f32 * 1.4;
        let center = station.local(right + view.placement.offset_r, up + view.placement.offset_u, ahead);
        let size = 0.20 + seeded_unit(seed.wrapping_add(index as u64 * 29 + k)) * 0.16;
        draw_cube(
            frame,
            camera,
            center,
            station.right,
            station.up,
            station.forward,
            size,
            face,
            edge,
            alpha * 0.8,
            time,
            time * 0.2 + k as f32,
        );
    }
    // A small accent block right on the camera side of the active line, like a floating marker.
    if view.active {
        let center = station.local(view.placement.offset_r - view.width_world * 0.5 - 0.35, 0.55, -0.5);
        draw_cube(frame, camera, center, station.right, station.up, station.forward, 0.11 + bass * 0.025, glowc, edge, 0.38, time, time * 0.5);
    }
}

fn draw_slab(
    frame: &mut Frame,
    camera: &Camera,
    view: &View<'_>,
    scene: &Scene<'_>,
    face: Rgb,
    edge: Rgb,
    glowc: Rgb,
    time: f32,
    energy: f32,
) {
    let roll = view.placement.roll;
    let yaw = view.placement.yaw;
    let cr = view.station.right.mul(roll.cos()).add(view.station.up.mul(roll.sin())).add(view.station.forward.mul(yaw * 0.35));
    let cu = view.station.up.mul(roll.cos()).sub(view.station.right.mul(roll.sin()));
    let cf = view.station.forward;
    let half_w = view.width_world * 0.56 + view.font_world * 0.24;
    let half_h = view.font_world * 0.86;
    let thickness = view.font_world * 0.13;
    let corners = |center: V3| {
        [
            center.sub(cr.mul(half_w)).sub(cu.mul(half_h)),
            center.add(cr.mul(half_w)).sub(cu.mul(half_h)),
            center.add(cr.mul(half_w)).add(cu.mul(half_h)),
            center.sub(cr.mul(half_w)).add(cu.mul(half_h)),
        ]
    };
    let front = corners(view.center);
    let back = corners(view.center.add(cf.mul(thickness)));
    let projected = |arr: [V3; 4]| -> Option<Vec<Point>> {
        arr.iter().map(|p| camera.project(*p).map(|(s, _, _)| s)).collect()
    };
    let (Some(front), Some(back)) = (projected(front), projected(back)) else { return };
    let depth = view.depth;
    let fog = ((FOG_FAR - depth) / (FOG_FAR - FOG_NEAR)).clamp(0.0, 1.0);
    let alpha = view.opacity;
    if alpha <= 0.02 {
        return;
    }
    let polygon = |points: &[Point]| {
        Path::new(|builder| {
            builder.move_to(points[0]);
            for point in &points[1..] {
                builder.line_to(*point);
            }
            builder.close();
        })
    };
    // Back plate, slightly offset along the station normal, gives the slab visible thickness.
    frame.fill(&polygon(&back), color(face.mix(scene.theme.background, 0.45), alpha * fog * 0.24));
    let front_tint = face.mix(if view.active { glowc } else { edge }, if view.active { 0.07 } else { 0.04 });
    frame.fill(&polygon(&front), color(front_tint, alpha * fog * (if view.active { 0.44 } else { 0.26 })));
    frame.stroke(
        &polygon(&front),
        Stroke::default().with_width(if view.active { 1.4 } else { 0.9 }).with_color(color(if view.active { edge } else { edge.mix(glowc, 0.4) }, alpha * fog * if view.active { 0.72 } else { 0.28 })),
    );
    if view.active {
        // Bright underline along the bottom edge and a thin top-edge catchlight.
        let bottom = [front[0], front[1]];
        let bottom_path = Path::new(|builder| {
            builder.move_to(bottom[0]);
            builder.line_to(bottom[1]);
        });
        let pulse = 0.62 + 0.20 * (time * 1.8).sin() + energy * 0.16;
        frame.stroke(&bottom_path, Stroke::default().with_width(2.2).with_color(color(glowc, alpha * fog * pulse)));
        let top = [front[3], front[2]];
        let top_path = Path::new(|builder| {
            builder.move_to(top[0]);
            builder.line_to(top[1]);
        });
        frame.stroke(&top_path, Stroke::default().with_width(1.0).with_color(color(edge, alpha * fog * 0.35)));
    }
    // A soft ground shadow below the active block (screen-space ellipse approximation).
    if view.active {
        let shadow_y = view.screen.y + view.font_px * 1.05;
        let shadow_rx = (view.font_px * view.line.text.chars().count() as f32 * 0.30).clamp(18.0, 150.0);
        let shadow = Path::circle(Point::new(view.screen.x, shadow_y), shadow_rx * 0.5);
        frame.fill(&shadow, color(scene.theme.background.mix(glowc, 0.15), 0.18));
    }
}

fn draw_glow_glyph(frame: &mut Frame, text: &str, x: f32, y: f32, px: f32, tint: iced_core::Color, alpha: f32) {
    if text.trim().is_empty() {
        return;
    }
    for spread in [1.06f32, 0.98] {
        frame.fill_text(Text {
            content: text.to_owned(),
            position: Point::new(x, y),
            color: iced_core::Color { a: alpha, ..tint },
            size: (px * spread).into(),
            font: crate::BOLD,
            align_x: Alignment::Center,
            align_y: iced_core::alignment::Vertical::Center,
            shaping: iced_widget::text::Shaping::Advanced,
            ..Text::default()
        });
    }
}

fn draw_active_text(frame: &mut Frame, view: &View<'_>, scene: &Scene<'_>, time: f64, glowc: Rgb) {
    let timings = char_timings(view.line);
    let font_px = view.font_px;
    let total: f32 = view.line.text.chars().map(char_advance).sum::<f32>() * font_px;
    let center = view.screen;
    let roll = view.roll;
    let opacity = view.opacity.clamp(0.0, 1.0);
    let glow_tint = color(glowc, 1.0);
    frame.with_save(|frame| {
        frame.translate(Vector::new(center.x, center.y));
        frame.rotate(-roll);
        let mut x = -total / 2.0;
        for (idx, ch) in view.line.text.chars().enumerate() {
            let advance = char_advance(ch) * font_px;
            let (start, end) = timings.get(idx).copied().unwrap_or((view.line.start, view.line.end));
            let singing = time >= start && time < end;
            let sung = time >= end;
            if !ch.is_whitespace() {
                let mut piece = String::new();
                piece.push(ch);
                if singing {
                    let halo_center = Point::new(x + advance * 0.5, 0.0);
                    frame.fill(&Path::circle(halo_center, font_px * 0.58), color(glowc, 0.12 * opacity));
                    draw_glow_glyph(frame, &piece, x + advance * 0.5, 0.0, font_px, glow_tint, 0.24 * opacity);
                }
                let (tint, alpha) = if singing {
                    (glowc, 1.0)
                } else if sung {
                    (scene.theme.primary, 0.94)
                } else {
                    (scene.theme.secondary, 0.62)
                };
                frame.fill_text(Text {
                    content: piece,
                    position: Point::new(x + advance * 0.5, 0.0),
                    color: color(tint, alpha * opacity),
                    size: font_px.into(),
                    font: crate::BOLD,
                    align_x: Alignment::Center,
                    align_y: iced_core::alignment::Vertical::Center,
                    shaping: iced_widget::text::Shaping::Advanced,
                    ..Text::default()
                });
            }
            x += advance;
        }
    });
}

fn draw_neighbor_text(frame: &mut Frame, view: &View<'_>, scene: &Scene<'_>) {
    let center = view.screen;
    let tint = if view.offset < 0 { scene.theme.primary } else { scene.theme.secondary };
    let alpha = view.opacity.clamp(0.0, 1.0) * if view.offset < 0 { 0.76 } else { 0.72 };
    frame.with_save(|frame| {
        frame.translate(Vector::new(center.x, center.y));
        frame.rotate(-view.roll);
        frame.fill_text(Text {
            content: view.line.text.clone(),
            position: Point::new(0.0, 0.0),
            color: color(tint, alpha),
            size: view.font_px.into(),
            font: crate::BOLD,
            align_x: Alignment::Center,
            align_y: iced_core::alignment::Vertical::Center,
            shaping: iced_widget::text::Shaping::Advanced,
            ..Text::default()
        });
    });
}

fn draw_translation(frame: &mut Frame, view: &View<'_>, translation: &str, size: Size, scene: &Scene<'_>) {
    let font_px = (view.font_px * 0.42).clamp(11.0, 30.0);
    let content = crate::clamp_lines(translation, font_px, crate::BOLD, size.width * 0.76, 1);
    let pill_w = (text_units(&content) * font_px * 0.90 + font_px * 0.9).min(size.width * 0.86);
    let pill_h = font_px * 1.58;
    frame.with_save(|frame| {
        frame.translate(Vector::new(view.screen.x, view.screen.y + view.font_px * 1.40 + font_px * 0.35));
        frame.rotate(-view.roll * 0.6);
        let pill = Path::rounded_rectangle(
            Point::new(-pill_w / 2.0, -pill_h / 2.0),
            Size::new(pill_w, pill_h),
            Radius::from(font_px * 0.36),
        );
        frame.fill(&pill, color(scene.theme.background, 0.52 * view.opacity));
        frame.fill_text(Text {
            content,
            position: Point::new(0.0, 0.0),
            color: color(scene.theme.secondary.mix(scene.theme.primary, 0.35), 0.86 * view.opacity),
            size: font_px.into(),
            font: crate::BOLD,
            align_x: Alignment::Center,
            align_y: iced_core::alignment::Vertical::Center,
            shaping: iced_widget::text::Shaping::Advanced,
            ..Text::default()
        });
    });
}
