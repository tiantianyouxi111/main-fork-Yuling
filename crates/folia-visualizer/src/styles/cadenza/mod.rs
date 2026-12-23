// Cadenza: one active line broken into words and scattered around a larger hero word.

mod envelopes;
mod place;
mod tuning;

use std::cell::RefCell;
use std::rc::Rc;

use folia_core::{AnimationIntensity, Line};
use iced_core::{Point, Rectangle, Size, Vector};
use iced_widget::canvas::{Fill, Frame, Image, Path, Stroke, Text};

use crate::styles::glow::scale_around;
use crate::styles::monet::{Raster, rainbow, raster_line, raster_rainbow_line};
use crate::{Scene, color};

pub use envelopes::{
    GLOW, MOTION, Motion, Status, Timing, WIDTH_RATIO, WordMotion, glow_envelope, line_fade, motion, status, timing_of,
};
pub use place::{Placement, font_px, layout};
pub use tuning::manifest;

pub struct LineLayout {
    placements: Vec<Placement>,
    font_scale: f64,
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct Key {
    start: u64,
    width: u32,
    height: u32,
    font: u32,
    intensity: u8,
    salt: u64,
}

#[derive(Default)]
pub struct Cache {
    entries: Vec<(Key, Rc<LineLayout>)>,
    order: [Vec<usize>; 3],
    rasters: RefCell<Vec<(String, u32, u32, Raster)>>,
    translation_key: Option<(u64, u32, u32)>,
    translation: String,
}

impl Cache {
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

    /// A rasterised resting word: passed words have settled to the primary colour and only rotate,
    /// scale and fade afterwards, so an image avoids rebuilding every glyph outline each frame.
    fn word_raster(&self, text: &str, px: f32, tint: folia_core::Rgb) -> Option<Raster> {
        let key = (u32::from(tint.r) << 16) | (u32::from(tint.g) << 8) | u32::from(tint.b);
        let px_bits = px.to_bits();
        {
            let cache = self.rasters.borrow();
            if let Some((_, _, _, raster)) = cache
                .iter()
                .find(|(held, held_px, held_tint, _)| held == text && *held_px == px_bits && *held_tint == key)
            {
                return Some(raster.clone());
            }
        }
        let color = iced_core::Color::from_rgb8(tint.r, tint.g, tint.b);
        let raster = raster_line(text, px, color)?;
        let mut cache = self.rasters.borrow_mut();
        if cache.len() >= 72 {
            cache.remove(0);
        }
        cache.push((text.to_owned(), px_bits, key, raster.clone()));
        Some(raster)
    }

    /// Rasterised word with one hue per visible grapheme, cached by palette offset. Every scatter
    /// animation only translates/rotates/scales this image, avoiding per-frame glyph shaping.
    fn rainbow_raster(&self, text: &str, px: f32, scene: &Scene<'_>, offset: usize) -> Option<Raster> {
        let bg = scene.theme.background;
        let luminance = 0.2126 * f32::from(bg.r) + 0.7152 * f32::from(bg.g) + 0.0722 * f32::from(bg.b);
        let key = 0x8000_0000u32
            | ((luminance > 150.0) as u32) << 30
            | (offset as u32 % rainbow::PALETTE.len() as u32);
        let px_bits = px.to_bits();
        {
            let cache = self.rasters.borrow();
            if let Some((_, _, _, raster)) = cache
                .iter()
                .find(|(held, held_px, held_key, _)| held == text && *held_px == px_bits && *held_key == key)
            {
                return Some(raster.clone());
            }
        }
        let colors: Vec<iced_core::Color> = rainbow::cycle(scene, offset)
            .into_iter()
            .map(|c| iced_core::Color::from_rgb8(c.r, c.g, c.b))
            .collect();
        let raster = raster_rainbow_line(text, px, &colors)?;
        let mut cache = self.rasters.borrow_mut();
        if cache.len() >= 96 {
            cache.remove(0);
        }
        cache.push((text.to_owned(), px_bits, key, raster.clone()));
        Some(raster)
    }
}

impl Cache {
    pub fn layout(
        &mut self,
        line: &Line,
        size: Size,
        font_scale: f32,
        intensity: AnimationIntensity,
        salt: u64,
        width_ratio: f64,
    ) -> Rc<LineLayout> {
        let key = Key {
            start: line.start.to_bits(),
            width: size.width.to_bits(),
            height: size.height.to_bits(),
            font: font_scale.to_bits(),
            intensity: match intensity {
                AnimationIntensity::Calm => 0,
                AnimationIntensity::Normal => 1,
                AnimationIntensity::Chaotic => 2,
            },
            salt,
        };
        if let Some((_, hit)) = self.entries.iter().find(|(held, _)| *held == key) {
            return Rc::clone(hit);
        }
        let (placements, font_scale) = layout(line, size.width, size.height, font_scale, intensity, width_ratio);
        let layout = Rc::new(LineLayout { placements, font_scale });
        if self.entries.len() == 4 {
            self.entries.remove(0);
        }
        self.entries.push((key, Rc::clone(&layout)));
        layout
    }
}

/// Draws the active line. `audio.power` lifts the cloud and floats each word, as `audioPower / 255`.
pub fn draw(scene: &Scene<'_>, cache: &mut Cache, frame: &mut Frame, size: Size) {
    let Some(index) = folia_lyrics::active_line(&scene.lyrics.lines, scene.time) else {
        return;
    };
    if scene.transparent {
        // A custom photo/video sits underneath: tint it lightly instead of covering it with
        // the opaque theme ground, keeping the scattered glyphs readable over busy footage.
        let bg = scene.theme.background;
        let luma = 0.2126 * f32::from(bg.r) + 0.7152 * f32::from(bg.g) + 0.0722 * f32::from(bg.b);
        let dark = luma < 128.0;
        let scrim = if dark { folia_core::Rgb::hex(0x04050c) } else { bg };
        frame.fill_rectangle(Point::ORIGIN, size, Fill::from(color(scrim, if dark { 0.30 } else { 0.18 })));
    }
    let line = &scene.lyrics.lines[index];
    let rainbow_offset = if rainbow::enabled(scene) {
        let visible_before: usize = scene.lyrics.lines[..index]
            .iter()
            .map(|line| line.text.chars().filter(|ch| !ch.is_whitespace()).count())
            .sum();
        Some((rainbow::base(scene) + visible_before) % rainbow::PALETTE.len())
    } else {
        None
    };
    let scale = scene.font_scale;
    let layout = cache.layout(line, size, scale, scene.theme.intensity, 0, envelopes::WIDTH_RATIO);
    let timing = timing_of(line);
    let (opacity, line_scale) = line_fade(scene.time, line, &timing);
    if opacity <= 0.01 {
        return;
    }
    let origin = Point::new(size.width / 2.0, size.height * 0.42);
    let energy = (f64::from(scene.audio.power) / 255.0).clamp(0.0, 1.0);
    let motion_energy = energy * envelopes::MOTION;
    let lift = (scene.time * 2.3).sin() * (3.0 + motion_energy * 8.0);
    frame.with_save(|frame| {
        scale_around(frame, origin, line_scale, 0.0);
        let px = (font_px(size.width, line.text.chars().count(), line.words.len().max(1), scale) as f64
            * layout.font_scale) as f32;
        for bucket in &mut cache.order {
            bucket.clear();
        }
        for (index, placement) in layout.placements.iter().enumerate() {
            let bucket = match status(scene.time, &timing, placement.start, placement.end) {
                Status::Waiting => 0,
                Status::Passed => 1,
                Status::Active => 2,
            };
            cache.order[bucket].push(index);
        }
        let mut placement_index = 0usize;
        for bucket in &cache.order {
            for &index in bucket {
                let ctx = Paint {
                    scene,
                    timing: &timing,
                    size,
                    lift,
                    opacity,
                    line_start: line.start,
                    font_px: px,
                    motion_amount: envelopes::MOTION,
                    glow: envelopes::GLOW,
                    energy,
                    motion_energy,
                    index: placement_index,
                    chorus: line.is_chorus,
                    rainbow_offset,
                    cache: &*cache,
                };
                placement_index += 1;
                paint(frame, &layout.placements[index], &ctx);
            }
        }
    });
    draw_translation(frame, line, size, scene, opacity, cache);
}

fn draw_translation(frame: &mut Frame, line: &Line, size: Size, scene: &Scene<'_>, opacity: f64, cache: &mut Cache) {
    let Some(translation) = line.translation.as_deref().filter(|text| !text.trim().is_empty()) else { return };
    let font_px = (size.width * 0.022).clamp(13.0, 22.0);
    let content = cache.translation(translation, font_px, size.width * 0.84);
    frame.fill_text(Text {
        content,
        position: Point::new(size.width * 0.5, size.height - font_px * 2.0),
        color: color(scene.theme.secondary.mix(scene.theme.primary, 0.35), (0.86 * opacity) as f32),
        size: font_px.into(),
        font: crate::BOLD,
        align_x: iced_widget::text::Alignment::Center,
        align_y: iced_core::alignment::Vertical::Center,
        shaping: iced_widget::text::Shaping::Advanced,
        ..Text::default()
    });
}

struct Paint<'a> {
    scene: &'a Scene<'a>,
    timing: &'a Timing,
    size: Size,
    lift: f64,
    opacity: f64,
    line_start: f64,
    font_px: f32,
    motion_amount: f64,
    glow: f64,
    energy: f64,
    motion_energy: f64,
    index: usize,
    chorus: bool,
    rainbow_offset: Option<usize>,
    cache: &'a Cache,
}

fn paint(frame: &mut Frame, placement: &Placement, paint: &Paint<'_>) {
    let Paint {
        scene,
        timing,
        size,
        lift,
        opacity,
        line_start,
        font_px,
        motion_amount,
        glow,
        energy,
        motion_energy,
        index,
        chorus,
        rainbow_offset,
        cache,
    } = *paint;
    let posed = motion(
        &WordMotion {
            scale: placement.scale,
            passed_rotate: placement.passed_rotate,
            drift_x: placement.passed_drift_x,
            drift_y: placement.passed_drift_y,
            start: placement.start,
            end: placement.end,
            line_start,
            motion_amount,
        },
        scene.time,
        timing,
        scene.theme.intensity,
    );
    if posed.alpha * opacity < 0.015 && posed.glow * opacity < 0.015 {
        return;
    }
    let local_x = (scene.time * 1.2 + index as f64 * 0.6).sin() * motion_energy * 4.0;
    let local_y = (scene.time * 1.5 + index as f64 * 0.4).cos() * motion_energy * 2.5;
    let left = f64::from(size.width) / 2.0 + placement.x + posed.drift_x + local_x;
    let baseline = f64::from(size.height) * 0.42 + lift + placement.y + posed.drift_y + local_y;
    let anchor = Point::new((left + placement.width / 2.0) as f32, (baseline - placement.height * 0.42) as f32);
    frame.with_save(|frame| {
        frame.translate(Vector::new(anchor.x, anchor.y));
        frame.rotate((posed.rotation as f32).to_radians());
        frame.scale(posed.scale as f32);
        if chorus
            && !placement.interlude
            && status(scene.time, timing, placement.start, placement.end) == Status::Active
            && placement.end > placement.start
        {
            // Original chorus ripple: one expanding thin ring around the active word.
            let progress = ((scene.time - placement.start) / (placement.end - placement.start)).clamp(0.0, 1.0) as f32;
            let radius = placement.width.max(placement.height) as f32 * (0.55 + 0.45 * progress);
            frame.stroke(
                &Path::circle(Point::ORIGIN, radius),
                Stroke::default()
                    .with_width(1.2)
                    .with_color(color(scene.theme.accent, (0.45 * (1.0 - f64::from(progress)) * posed.alpha * opacity) as f32)),
            );
        }
        let placement_rainbow_offset = rainbow_offset
            .map(|offset| (offset + placement.visible_start) % rainbow::PALETTE.len());
        let glow_tint = placement_rainbow_offset.map(|offset| rainbow::color_at(scene, offset, 0));
        paint_glow(frame, scene, placement, posed.glow * opacity, font_px, (glow, 1.0 + energy * 0.22), glow_tint);
        let alpha = (posed.alpha * opacity) as f32;
        if let Some(offset) = placement_rainbow_offset {
            // Rainbow mode: each grapheme keeps its own hue; timing still controls fade, glow,
            // scale and the chorus ripple exactly as the original single-colour path.
            if let Some(raster) = cache.rainbow_raster(&placement.text, font_px, scene, offset) {
                let bounds = Rectangle::new(
                    Point::new(-raster.width * 0.5, -raster.height * 0.5),
                    Size::new(raster.width, raster.height),
                );
                frame.draw_image(bounds, Image::new(raster.handle).opacity(alpha));
            } else {
                let tint = rainbow::color_at(scene, offset, 0);
                fill(frame, &placement.text, 0.0, color(tint, alpha), font_px);
            }
        } else {
            let body = scene.theme.primary.mix(scene.theme.accent, posed.mix as f32);
            let resting = status(scene.time, timing, placement.start, placement.end) == Status::Passed
                && posed.mix < 0.035
                && posed.glow <= 0.02;
            let raster = if resting { cache.word_raster(&placement.text, font_px, body) } else { None };
            if let Some(raster) = raster {
                let bounds = Rectangle::new(
                    Point::new(-raster.width * 0.5, -raster.height * 0.5),
                    Size::new(raster.width, raster.height),
                );
                frame.draw_image(bounds, Image::new(raster.handle).opacity(alpha));
            } else {
                fill(frame, &placement.text, 0.0, color(body, alpha), font_px);
            }
        }
    });
}

fn paint_glow(
    frame: &mut Frame,
    scene: &Scene<'_>,
    placement: &Placement,
    glow: f64,
    font_px: f32,
    glow_scale: (f64, f64),
    tint_hint: Option<folia_core::Rgb>,
) {
    let (glow_scale, blur) = glow_scale;
    if glow <= 0.02 {
        return;
    }
    // One scaled halo per active word. The desktop version splits Latin glyphs into text-shadow
    // spans; a single canvas text pass gives the same soft halo without N paragraph layouts.
    let tint = color(tint_hint.unwrap_or(scene.theme.accent), 1.0);
    let spread = (1.08 * blur) as f32;
    frame.with_save(|frame| {
        frame.scale(spread);
        fill(frame, &placement.text, 0.0, fade(tint, glow * 0.55 * glow_scale), font_px);
    });
}

fn fade(mut tint: iced_core::Color, alpha: f64) -> iced_core::Color {
    tint.a = (alpha as f32).clamp(0.0, 1.0);
    tint
}

fn fill(frame: &mut Frame, text: &str, x: f32, color: iced_core::Color, font_px: f32) {
    frame.fill_text(Text {
        content: text.to_owned(),
        position: Point::new(x, 0.0),
        color,
        size: font_px.into(),
        font: crate::BOLD,
        align_x: iced_widget::text::Alignment::Center,
        align_y: iced_core::alignment::Vertical::Center,
        shaping: iced_widget::text::Shaping::Advanced,
        ..Text::default()
    });
}
