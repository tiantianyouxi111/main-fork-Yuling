// Monet's bottom spectrum (`AudioOverlay.tsx`): the band profiles and the active bar height.

const BARS: usize = 72;
const MIN_RAW_BIN: usize = 6;

/// `clamp(power / 255, 0.08, 1)`.
pub fn energy(power: f64) -> f64 {
    (power / 255.0).clamp(0.08, 1.0)
}

fn clamp01(value: f64) -> f64 {
    value.clamp(0.0, 1.0)
}

/// `buildSpectrumAnchors` then `sampleSpectrumProfile`.
pub fn sample_spectrum_profile(bands: [f64; 5], normalized_index: f64) -> f64 {
    let [bass, low_mid, mid, vocal, treble] = bands;
    let anchors = [
        bass * 1.08,
        bass * 0.96,
        bass * 0.74 + low_mid * 0.26,
        low_mid,
        low_mid * 0.58 + mid * 0.42,
        mid,
        mid * 0.42 + vocal * 0.58,
        vocal,
        vocal * 0.48 + treble * 0.52,
        treble,
        treble * 0.82,
    ]
    .map(clamp01);
    let clamped = clamp01(normalized_index);
    let scaled = (1.0 + clamped * 9.0).log10() * (anchors.len() - 1) as f64;
    let lower = scaled.floor() as usize;
    let upper = (lower + 1).min(anchors.len() - 1);
    let interpolation = scaled - lower as f64;
    let lower_value = anchors[lower];
    let upper_value = anchors[upper];
    let interpolated = lower_value + (upper_value - lower_value) * interpolation;
    let contour = 0.92
        + (clamped * std::f64::consts::PI * 3.4 - std::f64::consts::PI * 0.3).sin() * 0.08
        + (clamped * std::f64::consts::PI * 9.2 + std::f64::consts::PI * 0.2).sin() * 0.035;
    clamp01(interpolated * contour)
}

/// `sampleRawSpectrumProfile`. An array no longer than the skipped bins is 0.
pub fn sample_raw_spectrum_profile(raw: &[u8], normalized_index: f64) -> f64 {
    if raw.len() <= MIN_RAW_BIN {
        return 0.0;
    }
    let clamped = clamp01(normalized_index);
    let usable = (raw.len() - MIN_RAW_BIN).max(1) as f64;
    let mapped = (clamped * (usable + 1.0).ln()).exp_m1();
    let center = MIN_RAW_BIN as f64 + mapped;
    let edge = 1.0 - (clamped - 0.5).abs() * 2.0;
    let radius = (5.0 - edge * 3.0).round().max(1.0);
    let start = MIN_RAW_BIN.max((center - radius).floor() as usize);
    let end = (raw.len() - 1).min((center + radius).ceil() as usize);
    let mut weighted = 0.0;
    let mut weight_total = 0.0;
    for index in start..=end {
        let Some(sample) = raw.get(index) else { continue };
        let distance = (index as f64 - center).abs();
        let weight = (1.0 - distance / (radius + 1.0)).max(0.1);
        weighted += f64::from(*sample) * weight;
        weight_total += weight;
    }
    let averaged = if weight_total > 0.0 { weighted / weight_total } else { 0.0 };
    let noise = 16.0 + (1.0 - clamped) * 12.0;
    let normalized = clamp01((averaged - noise) / (255.0 - noise));
    let power = 1.8 + (1.0 - clamped) * 0.4;
    let processed = normalized.powf(power);
    let compensation = 0.52 + clamped * 0.62;
    let presence = 0.92 + clamped.sqrt() * 0.14;
    clamp01(processed * compensation * presence)
}

/// Active bar height: `h * (0.02 + (energy * 0.04 + band * 0.82 + pulse * 0.02) * envelope)`.
pub fn active_bar_height(height: f64, energy: f64, band: f64, pulse: f64, envelope: f64) -> f64 {
    height * (0.02 + (energy * 0.04 + band * 0.82 + pulse * 0.02) * envelope)
}

/// `pulse` of bar `index` at `millis` (`performance.now()` in the original).
pub fn pulse(index: usize, millis: f64) -> f64 {
    (index as f64 * 0.45 + millis * 0.006).sin() * 0.5 + 0.5
}

/// `envelope` of bar `index`, `sin(π * i / 71)`.
pub fn envelope(index: usize) -> f64 {
    (std::f64::consts::PI * index as f64 / (BARS - 1) as f64).sin()
}

/// 主题底色够不够深：彩虹色要按这个分深浅两套亮度。
pub fn dark_background(background: folia_core::Rgb) -> bool {
    let luma = 0.299 * f32::from(background.r) + 0.587 * f32::from(background.g) + 0.114 * f32::from(background.b);
    luma < 110.0
}

/// 色相 hsv → rgb。
pub fn hsv(hue: f32, sat: f32, val: f32) -> folia_core::Rgb {
    let h = hue.rem_euclid(360.0) / 60.0;
    let c = val * sat;
    let x = c * (1.0 - (h % 2.0 - 1.0).abs());
    let (r, g, b) = match h as u32 {
        0 => (c, x, 0.0),
        1 => (x, c, 0.0),
        2 => (0.0, c, x),
        3 => (0.0, x, c),
        4 => (x, 0.0, c),
        _ => (c, 0.0, x),
    };
    let m = val - c;
    let to = |value: f32| ((value + m).clamp(0.0, 1.0) * 255.0).round() as u8;
    folia_core::Rgb { r: to(r), g: to(g), b: to(b) }
}

/// 把颜色整体缩放到目标亮度：同一套彩虹里黄绿不会先过曝，蓝紫也不会发黑。
pub fn tone(rgb: folia_core::Rgb, target: f32) -> folia_core::Rgb {
    let luma = 0.299 * f32::from(rgb.r) + 0.587 * f32::from(rgb.g) + 0.114 * f32::from(rgb.b);
    let k = if luma > 1.0 { (target / luma).clamp(0.45, 1.7) } else { 1.0 };
    let to = |value: u8| (f32::from(value) * k).clamp(0.0, 255.0).round() as u8;
    folia_core::Rgb { r: to(rgb.r), g: to(rgb.g), b: to(rgb.b) }
}

/// 彩虹柱：72 根柱铺满一圈色相（红→紫），亮度按深浅主题压平。
pub fn rainbow_bar(index: usize, count: usize, dark: bool) -> folia_core::Rgb {
    let hue = if count <= 1 { 0.0 } else { index as f32 / (count - 1) as f32 * 300.0 };
    let (sat, val, target) = if dark { (0.70, 0.98, 200.0) } else { (0.88, 0.98, 118.0) };
    tone(hsv(hue, sat, val), target)
}

/// The two sines added into a line point.
pub fn wave(index: usize, millis: f64) -> f64 {
    (index as f64 * 0.24 + millis * 0.004).sin() * 0.08 + (index as f64 * 0.68 + millis * 0.0028).sin() * 0.05
}
