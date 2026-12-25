//! Low-cost liquid-glass interior optics for the corner windows and transport bubbles.
//!
//! This module deliberately renders only soft moving light pools — never a rim or a shadow.
//! The crisp rim, mirror reflections and edge dispersion are drawn by the Compose vector
//! liquidGlassFinish, and the backdrop refraction is done by the GPU frost layer. Keeping this texture tiny (<= 72 px, ~11 fps on API 31 hardware such as
//! HarmonyOS 3 / MatePad SE) avoids the muddy shadow ring low-resolution edge masks used to
//! produce, while still giving the glass a visible, slow liquid shimmer.

#[inline]
fn clamp01(v: f32) -> f32 {
    v.clamp(0.0, 1.0)
}

#[inline]
fn smooth(e0: f32, e1: f32, x: f32) -> f32 {
    let t = clamp01((x - e0) / (e1 - e0));
    t * t * (3.0 - 2.0 * t)
}

#[inline]
fn mix(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

#[inline]
fn mix_rgb(a: [f32; 3], b: [f32; 3], t: f32) -> [f32; 3] {
    [mix(a[0], b[0], t), mix(a[1], b[1], t), mix(a[2], b[2], t)]
}

#[inline]
fn over(rgb: &mut [f32; 3], alpha: &mut f32, color: [f32; 3], layer: f32) {
    let la = clamp01(layer);
    if la <= 0.0005 {
        return;
    }
    let out = *alpha + la * (1.0 - *alpha);
    if out > 0.0005 {
        let keep = *alpha * (1.0 - la);
        for i in 0..3 {
            rgb[i] = (rgb[i] * keep + color[i] * la) / out;
        }
    }
    *alpha = out;
}

/// Render one straight-ARGB frame. `out` must hold `width * height` pixels.
///
/// `radius` is accepted for API stability with the JNI caller; the Compose clip owns the exact
/// shape, so the texture intentionally fills its whole rectangle with light only.
pub fn render(width: usize, height: usize, _radius: f32, time: f32, dark: bool, accent: u32, out: &mut [u32]) -> bool {
    if width == 0 || height == 0 || out.len() < width * height {
        return false;
    }
    let w = width as f32;
    let h = height as f32;
    let scale = w.max(h);
    let tau = time * 0.62 + 0.7;
    let accent_rgb =
        [((accent >> 16) & 0xff) as f32 / 255.0, ((accent >> 8) & 0xff) as f32 / 255.0, (accent & 0xff) as f32 / 255.0];
    let accent_rgb = [mix(accent_rgb[0], 0.66, 0.35), mix(accent_rgb[1], 0.80, 0.35), mix(accent_rgb[2], 0.96, 0.35)];
    let warm_white = [1.0, 0.985, 0.965];
    let cool_white = [0.94, 0.975, 1.0];
    // Stronger than the first "no-shadow" pass so the moving liquid light is actually visible
    // on the pale app surfaces, while staying strictly additive light (max alpha < 64).
    let body_alpha = if dark { 0.020 } else { 0.030 };
    let pool_alpha = if dark { 0.120 } else { 0.100 };
    let accent_alpha = if dark { 0.055 } else { 0.045 };
    let sweep_alpha = if dark { 0.045 } else { 0.040 };

    let ax = w / scale * 0.5;
    let ay = h / scale * 0.5;
    let cx1 = ax * 0.42 * (tau * 0.37).sin();
    let cy1 = ay * 0.38 * (tau * 0.29 + 1.1).cos();
    let cx2 = ax * 0.55 * (tau * 0.23 + 2.3).sin();
    let cy2 = ay * 0.46 * (tau * 0.31 + 0.4).cos();
    let cx3 = ax * 0.36 * (tau * 0.41 + 4.2).cos();
    let cy3 = ay * 0.34 * (tau * 0.27 + 2.0).sin();

    for y in 0..height {
        let v = ((y as f32 + 0.5) / h - 0.5) * 2.0;
        for x in 0..width {
            let u = ((x as f32 + 0.5) / w - 0.5) * 2.0;
            let px = u * ax;
            let py = v * ay;

            // Slow domain warp gives the pools a liquid shoreline without a shader or readback.
            let w1 = (py * 4.6 + tau * 0.50 + (px * 4.0 + 0.3).sin() * 0.85).sin();
            let w2 = (px * 4.1 - tau * 0.42 + (py * 4.4 + 0.6).cos() * 0.85).cos();
            let fx = px + 0.11 * w1;
            let fy = py + 0.11 * w2;

            let blob = |bx: f32, by: f32, inv: f32| -> f32 {
                let dx = fx - bx;
                let dy = fy - by;
                (-(dx * dx + dy * dy) * inv).exp()
            };
            let glow = (blob(cx1, cy1, 9.5) + blob(cx2, cy2, 7.4) * 0.78 + blob(cx3, cy3, 10.5) * 0.55).min(1.55);
            let pool = smooth(0.10, 1.10, glow) * (0.35 + 0.65 * glow.min(1.0));

            let sweep_phase = px * 2.0 + py * 1.0 - tau * 0.34 + w1 * 0.55;
            let sweep = (0.5 + 0.5 * sweep_phase.sin()).powi(3);

            // Light pools drift from warm top-left to the accent-tinted lower-right;
            // there is no darkening term at all, so the old heavy shoulder shadow cannot return.
            let lower_right = smooth(-0.45, 0.95, 0.55 * v + 0.45 * u);
            let pool_color = mix_rgb(warm_white, accent_rgb, 0.12 + 0.36 * lower_right);
            let sweep_color = mix_rgb(cool_white, accent_rgb, 0.16);

            let mut rgb = [0.0f32; 3];
            let mut alpha = 0.0f32;
            over(&mut rgb, &mut alpha, cool_white, body_alpha);
            over(&mut rgb, &mut alpha, pool_color, pool * pool_alpha);
            over(&mut rgb, &mut alpha, accent_rgb, pool * lower_right * accent_alpha);
            over(&mut rgb, &mut alpha, sweep_color, sweep * sweep_alpha * (0.55 + 0.45 * (0.5 - 0.5 * v)));

            let a = clamp01(alpha) * 255.0;
            let r = clamp01(rgb[0]) * 255.0;
            let g = clamp01(rgb[1]) * 255.0;
            let b = clamp01(rgb[2]) * 255.0;
            out[y * width + x] = ((a as u32) << 24) | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn render_is_light_and_animated() {
        let (w, h) = (48usize, 96usize);
        let mut a = vec![0u32; w * h];
        let mut b = vec![0u32; w * h];
        assert!(render(w, h, 24.0, 0.0, true, 0x8f7ae8, &mut a));
        assert!(render(w, h, 24.0, 2.5, true, 0x8f7ae8, &mut b));
        let max_a = a.iter().map(|p| p >> 24).max().unwrap_or(0);
        assert!(max_a > 0);
        assert!(max_a < 64, "glass overlay must stay translucent, got {max_a}");
        assert_ne!(a[48 * w + 24], b[48 * w + 24]);
        for &p in &a {
            let r = (p >> 16) & 255;
            let g = (p >> 8) & 255;
            let bl = p & 255;
            assert!(r > 150 && g > 150 && bl > 150, "no dark shadow pixels allowed: {p:#x}");
        }
    }

    #[test]
    fn light_and_dark_share_same_soft_layout() {
        let (w, h) = (64usize, 64usize);
        let mut dark = vec![0u32; w * h];
        let mut light = vec![0u32; w * h];
        assert!(render(w, h, 32.0, 1.25, true, 0x4f7cff, &mut dark));
        assert!(render(w, h, 32.0, 1.25, false, 0x4f7cff, &mut light));
        assert!(dark.iter().all(|p| p >> 24 < 64));
        assert!(light.iter().all(|p| p >> 24 < 64));
        assert!(light[32 * w + 32] >> 24 > 0);
    }
}
