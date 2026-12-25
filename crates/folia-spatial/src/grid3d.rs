//! Folia-grid style cover-flow: pure layout, focus and spring physics for the Rust-owned grid.
//! Ported from the web grid's `Grid3DSlider` rules (centered card at 1.25x, neighbours fade and
//! shrink by pixel distance, 48 dp card gap) into one small state machine the JNI layer steps.
//! Zero allocations per frame; the output is a flat f32 window the Compose canvas draws as-is.

pub const SLOTS: usize = 24;
pub const HEADER: usize = 8;
pub const STRIDE: usize = 6;
pub const FLOATS: usize = HEADER + SLOTS * STRIDE;

const PEAK_SCALE: f32 = 1.25;
const MIN_SCALE: f32 = 0.5;
const MIN_ALPHA: f32 = 0.15;
const LIFT_DP: f32 = 6.0;
const MAX_DISTANCE: f32 = 600.0;
const OMEGA: f32 = 11.8;
const DAMPING: f32 = 21.5; // slightly under critical so a flick lands softly without wobble

pub struct Grid3d {
    count: usize,
    cover: f32,
    gap: f32,
    max_distance: f32,
    pos: f32,
    target: f32,
    velocity: f32,
    focused: usize,
    dragging: bool,
    window: Vec<(usize, f32, f32, f32, f32, f32)>, // reused scratch, never reallocated after warmup
}

impl Default for Grid3d {
    fn default() -> Self {
        Self::new()
    }
}

impl Grid3d {
    pub fn new() -> Self {
        Self {
            count: 0,
            cover: 192.0,
            gap: 48.0,
            max_distance: MAX_DISTANCE,
            pos: 0.0,
            target: 0.0,
            velocity: 0.0,
            focused: 0,
            dragging: false,
            window: Vec::with_capacity(64),
        }
    }

    pub fn configure(&mut self, count: i32, cover: f32, gap: f32, max_distance: f32) {
        self.count = count.max(0) as usize;
        if cover.is_finite() && cover > 8.0 {
            self.cover = cover;
        }
        if gap.is_finite() && gap >= 0.0 {
            self.gap = gap;
        }
        if max_distance.is_finite() && max_distance > 40.0 {
            self.max_distance = max_distance;
        }
        if self.count == 0 {
            self.pos = 0.0;
            self.target = 0.0;
            self.velocity = 0.0;
            self.focused = 0;
            self.dragging = false;
        } else {
            let max = (self.count - 1) as f32;
            self.pos = self.pos.clamp(0.0, max);
            self.target = self.target.clamp(0.0, max);
            self.focused = self.focused.min(self.count - 1);
        }
    }

    fn pitch(&self) -> f32 {
        self.cover + self.gap
    }

    fn clamp_index(&self, index: i32) -> usize {
        if self.count == 0 {
            0
        } else {
            index.clamp(0, self.count as i32 - 1) as usize
        }
    }

    fn update_focused(&mut self) {
        if self.count > 0 {
            self.focused = self.clamp_index(self.pos.round() as i32);
        }
    }

    pub fn focused(&self) -> i32 {
        self.focused as i32
    }

    /// Finger moved right by `delta_dp`: the strip moves with the finger, so `pos` decreases.
    pub fn drag(&mut self, delta_dp: f32) {
        if self.count == 0 || !delta_dp.is_finite() {
            return;
        }
        self.dragging = true;
        let pitch = self.pitch().max(1.0);
        self.pos -= delta_dp / pitch;
        let max = (self.count - 1) as f32;
        // Rubber-band overscroll instead of hard walls; it springs back on release.
        if self.pos < 0.0 {
            self.pos *= 0.35;
        } else if self.pos > max {
            self.pos = max + (self.pos - max) * 0.35;
        }
        self.velocity = 0.0;
        self.target = self.clamp_index(self.pos.round() as i32) as f32;
        self.update_focused();
    }

    /// Finger released with `velocity_dp` (dp/s, positive = rightward). Project the glide,
    /// settle on the nearest card, and let the spring carry the remaining distance.
    pub fn fling(&mut self, velocity_dp: f32) {
        if self.count == 0 {
            return;
        }
        self.dragging = false;
        let pitch = self.pitch().max(1.0);
        let v = if velocity_dp.is_finite() { -velocity_dp / pitch } else { 0.0 };
        let projected = self.pos + v * 0.16;
        self.target = self.clamp_index(projected.round() as i32) as f32;
        self.velocity = v.clamp(-26.0, 26.0);
    }

    /// Move focus to a card (tap on a neighbour, search jump, page change).
    pub fn focus(&mut self, index: i32) {
        if self.count == 0 {
            return;
        }
        let target = self.clamp_index(index) as f32;
        if (target - self.target).abs() < f32::EPSILON && !self.dragging && self.velocity == 0.0 {
            return;
        }
        self.dragging = false;
        self.target = target;
        // A small initial velocity gives a long leap a little life; nearby cards mostly glide.
        let distance = target - self.pos;
        self.velocity = (distance * 3.0).clamp(-18.0, 18.0) * 0.35;
    }

    fn transform(&self, index: usize, center_x: f32, center_y: f32) -> (f32, f32, f32, f32, f32) {
        let dx = (index as f32 - self.pos) * self.pitch();
        let t = (dx.abs() / self.max_distance.max(1.0)).min(1.0);
        let scale = PEAK_SCALE - (PEAK_SCALE - MIN_SCALE) * t;
        let alpha = (1.0 - 0.85 * t).max(MIN_ALPHA);
        let lift = -LIFT_DP * (1.0 - t);
        (center_x + dx, center_y + lift, self.cover * scale, self.cover * scale, alpha)
    }

    /// Advance the spring and write the visible-card window. Returns true while motion remains.
    pub fn step(&mut self, dt: f32, viewport_w: f32, viewport_h: f32, out: &mut [f32]) -> bool {
        if out.len() < FLOATS || !viewport_w.is_finite() || !viewport_h.is_finite() || viewport_w <= 0.0 || viewport_h <= 0.0 {
            return false;
        }
        let dt = if dt.is_finite() { dt.clamp(0.0, 0.05) } else { 0.0 };
        if self.count > 0 && !self.dragging && dt > 0.0 {
            let mut remaining = dt;
            while remaining > 0.0 {
                let h = remaining.min(1.0 / 120.0);
                let acc = OMEGA * OMEGA * (self.target - self.pos) - DAMPING * self.velocity;
                self.velocity += acc * h;
                self.pos += self.velocity * h;
                remaining -= h;
            }
            let max = (self.count - 1) as f32;
            if self.pos < -0.6 {
                self.pos = -0.6;
                self.velocity = 0.0;
            } else if self.pos > max + 0.6 {
                self.pos = max + 0.6;
                self.velocity = 0.0;
            }
            if (self.target - self.pos).abs() < 0.0006 && self.velocity.abs() < 0.008 {
                self.pos = self.target;
                self.velocity = 0.0;
            }
        }
        self.update_focused();
        let moving = self.count > 0 && !self.dragging && ((self.target - self.pos).abs() > 0.0005 || self.velocity.abs() > 0.008);
        out[..FLOATS].fill(0.0);
        out[0] = if moving { 1.0 } else { 0.0 };
        out[1] = self.focused as f32;
        out[2] = self.pos;
        out[4] = self.pitch();
        out[5] = self.cover;
        out[6] = viewport_w;
        out[7] = viewport_h;
        if self.count == 0 {
            return moving;
        }
        let (cx, cy) = (viewport_w * 0.5, viewport_h * 0.5);
        self.window.clear();
        let reach = (viewport_w * 0.5 / self.pitch().max(1.0)).ceil() as i32 + 2;
        let focus = self.focused as i32;
        let start = (focus - reach).max(0);
        let end = (focus + reach).min(self.count as i32 - 1);
        for index in start..=end {
            let (x, y, w, h, alpha) = self.transform(index as usize, cx, cy);
            if alpha > 0.02 && x + w * 0.5 >= -8.0 && x - w * 0.5 <= viewport_w + 8.0 {
                self.window.push((index as usize, x, y, w, h, alpha));
            }
        }
        // Far cards first, focused last: the centre card owns the overlap.
        self.window.sort_unstable_by(|a, b| {
            (b.1 - cx).abs().total_cmp(&(a.1 - cx).abs())
        });
        let n = self.window.len().min(SLOTS);
        out[3] = n as f32;
        for (slot, &(index, x, y, w, h, alpha)) in self.window.iter().take(n).enumerate() {
            let o = HEADER + slot * STRIDE;
            out[o] = index as f32;
            out[o + 1] = x;
            out[o + 2] = y;
            out[o + 3] = w;
            out[o + 4] = h;
            out[o + 5] = alpha;
        }
        moving
    }

    /// Topmost card under a viewport point (dp); -1 when the tap misses. Focused/nearest
    /// cards are hit first, mirroring their draw order.
    pub fn tap(&self, x: f32, y: f32, viewport_w: f32, viewport_h: f32) -> i32 {
        if self.count == 0 || !x.is_finite() || !y.is_finite() {
            return -1;
        }
        let (cx, cy) = (viewport_w * 0.5, viewport_h * 0.5);
        let focus = self.focused as i32;
        let reach = (viewport_w * 0.5 / self.pitch().max(1.0)).ceil() as i32 + 2;
        let mut order = Vec::with_capacity((reach * 2 + 1) as usize);
        order.push(focus);
        for d in 1..=reach {
            if focus - d >= 0 {
                order.push(focus - d);
            }
            if focus + d < self.count as i32 {
                order.push(focus + d);
            }
        }
        for index in order {
            let (px, py, w, h, alpha) = self.transform(index as usize, cx, cy);
            if alpha > 0.05 && (x - px).abs() <= w * 0.5 && (y - py).abs() <= h * 0.5 {
                return index;
            }
        }
        -1
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frames(g: &mut Grid3d, dt: f32, w: f32, h: f32) -> (Vec<f32>, bool) {
        let mut out = vec![0.0; FLOATS];
        let moving = g.step(dt, w, h, &mut out);
        (out, moving)
    }

    #[test]
    fn focused_card_is_centered_and_peaks_at_one_and_a_quarter() {
        let mut g = Grid3d::new();
        g.configure(5, 200.0, 48.0, 600.0);
        let (out, moving) = frames(&mut g, 0.0, 800.0, 500.0);
        assert!(!moving);
        assert_eq!(out[0], 0.0);
        assert_eq!(out[1], 0.0);
        assert_eq!(out[3], 2.0); // card 0 centered, card +1 peeking; card +2 is off-screen
        let center = (0..2).map(|s| HEADER + s * STRIDE).find(|o| out[*o] == 0.0).unwrap();
        assert!((out[center + 1] - 400.0).abs() < 0.01);
        assert!((out[center + 3] - 250.0).abs() < 0.01);
        assert_eq!(out[center + 5], 1.0);
        let right = (0..2).map(|s| HEADER + s * STRIDE).find(|o| out[*o] == 1.0).unwrap();
        assert!(out[right + 3] < 250.0 && out[right + 5] < 1.0);
    }

    #[test]
    fn drag_and_fling_land_on_the_nearest_card_and_settle() {
        let mut g = Grid3d::new();
        g.configure(6, 200.0, 48.0, 600.0);
        g.drag(-320.0); // drag left by 1.29 cards
        assert_eq!(g.focused(), 1);
        g.fling(-900.0);
        assert_eq!(g.target, 2.0);
        let mut settled = false;
        for _ in 0..240 {
            let (_, moving) = frames(&mut g, 1.0 / 60.0, 800.0, 500.0);
            if !moving {
                settled = true;
                break;
            }
        }
        assert!(settled);
        assert_eq!(g.focused(), 2);
        assert_eq!(g.pos, 2.0);
    }

    #[test]
    fn first_and_last_cards_rubber_band_and_recover() {
        let mut g = Grid3d::new();
        g.configure(3, 200.0, 48.0, 600.0);
        g.drag(900.0); // drag right past the first card
        assert!(g.pos < 0.0);
        assert_eq!(g.focused(), 0);
        g.fling(0.0);
        for _ in 0..240 {
            if !frames(&mut g, 1.0 / 60.0, 800.0, 500.0).1 {
                break;
            }
        }
        assert_eq!(g.pos, 0.0);
    }

    #[test]
    fn tap_hits_the_focused_card_and_misses_the_margin() {
        let mut g = Grid3d::new();
        g.configure(5, 200.0, 48.0, 600.0);
        frames(&mut g, 0.0, 800.0, 500.0);
        assert_eq!(g.tap(400.0, 250.0, 800.0, 500.0), 0);
        assert_eq!(g.tap(660.0, 250.0, 800.0, 500.0), 1); // right neighbour at 648
        assert_eq!(g.tap(4.0, 4.0, 800.0, 500.0), -1);
    }

    #[test]
    fn configure_shrinks_and_clamps_after_playlist_changes() {
        let mut g = Grid3d::new();
        g.configure(10, 200.0, 48.0, 600.0);
        g.focus(8);
        for _ in 0..240 {
            if !frames(&mut g, 1.0 / 60.0, 800.0, 500.0).1 {
                break;
            }
        }
        assert_eq!(g.focused(), 8);
        g.configure(4, 200.0, 48.0, 600.0);
        assert_eq!(g.focused(), 3);
        let (out, _) = frames(&mut g, 0.0, 800.0, 500.0);
        assert_eq!(out[1], 3.0);
    }
}
