//! SalamPlayer's native virtual bass.
//!
//! 这里原本还带一条「PCM 先压到 −55 dB，再由 DynamicsProcessing 补回 +55 dB」的余量契约。
//! 那条路线的问题是：任何旁路都只拿得到 −55 dB 的原始信号 —— 系统录屏、投屏、部分蓝牙/车机，
//! 以及 DP 挂不上的机型，录出来等于没声音；而那张 DP 配置里 EQ、多段压缩、限幅全是关的，
//! 只做一次线性 +55 dB，本身不产生任何音色。所以改成正常电平输出：
//! 净倍率与原来严格一致（10^(-55/20) × 10^(55/20) = 1.0），低音仍由这一层 DSP 合成。
use std::ffi::c_void;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
pub const HEADROOM: f32 = 1.0; // 正常电平；等价于原来的 −55 dB × DP +55 dB
static PARAMETERS: AtomicU64 = AtomicU64::new(20f32.to_bits() as u64);
static CUTOFFS: AtomicU64 = AtomicU64::new((110f32.to_bits() as u64) | ((150f32.to_bits() as u64) << 32));
pub static SESSION: AtomicI32 = AtomicI32::new(0);
pub static DEVICE: AtomicI32 = AtomicI32::new(0);
pub static TOKEN: AtomicU64 = AtomicU64::new(0);
/// 输出通道是否活着（等价于「AAudio 流已打开」）。历史语义是「+55 dB 回补已挂上」，现在不再有回补。
pub static READY: AtomicU64 = AtomicU64::new(0);
pub static ERROR: AtomicI32 = AtomicI32::new(0);
pub static SYSTEM_MUTED: AtomicBool = AtomicBool::new(false);
static NEXT: AtomicU64 = AtomicU64::new(1);
/// 用户的补量增益（dB），直接作用在送进 AAudio 的 PCM 上。
static OUTPUT_GAIN: AtomicU64 = AtomicU64::new(1f32.to_bits() as u64);
pub fn set_output_gain(db: f32) {
    let db = if db.is_finite() { db.clamp(-6., 9.) } else { 0. };
    OUTPUT_GAIN.store(10f32.powf(db / 20.).to_bits() as u64, Ordering::Relaxed);
}
pub fn output_gain() -> f32 {
    f32::from_bits(OUTPUT_GAIN.load(Ordering::Relaxed) as u32)
}
pub fn set_system_muted(muted: bool) {
    SYSTEM_MUTED.store(muted, Ordering::Release);
}
pub fn next_token() -> u64 {
    NEXT.fetch_add(1, Ordering::Relaxed)
}
pub fn status() -> (u64, i32, i32, bool, i32) {
    let t = TOKEN.load(Ordering::Acquire);
    (
        t,
        SESSION.load(Ordering::Acquire),
        DEVICE.load(Ordering::Relaxed),
        t != 0 && READY.load(Ordering::Acquire) == t,
        ERROR.load(Ordering::Acquire),
    )
}
pub fn ready(token: u64, value: bool) {
    if TOKEN.load(Ordering::Acquire) == token {
        if value {
            READY.store(token, Ordering::Release);
        } else {
            let _ = READY.compare_exchange(token, 0, Ordering::AcqRel, Ordering::Relaxed);
        }
    }
}
pub fn configure(enabled: bool, strength: f32, quiet: f32, noisy: f32) {
    let finite = |v: f32, min: f32, max: f32, default: f32| if v.is_finite() { v.clamp(min, max) } else { default };
    let quiet = finite(quiet, 50., 200., 110.);
    let noisy = finite(noisy, quiet, 300., 150.);
    CUTOFFS.store(quiet.to_bits() as u64 | ((noisy.to_bits() as u64) << 32), Ordering::Release);
    PARAMETERS.store(finite(strength, 0., 30., 20.).to_bits() as u64 | ((enabled as u64) << 32), Ordering::Release);
}
/// Exact VirtualBassDsp.Design ordering (5 bands, 68 floats), no arbitrary EQ substitute.
fn design(quiet: f32, noisy: f32) -> [f32; 68] {
    let mut out = [0.; 68];
    out[0] = 5.;
    let ratio = (quiet.max(48.) as f64 / 40.).powf(1. / 3.);
    for edge in 0..4 {
        out[1 + edge] = (40. * ratio.powi(edge as i32)) as f32;
    }
    out[5] = 125f32.max(out[4] * 1.15);
    out[6] = quiet * 0.8;
    out[7] = quiet * 2.6;
    out[8] = (20f32 * 40.).sqrt();
    out[9] = 5.;
    for i in 0..5 {
        out[10 + i * 2] = (2 + i) as f32;
    }
    for band in 1..4 {
        let center = (40. * ratio.powf(band as f64 - 0.5)) as f32;
        let at = 8 + band * 12;
        out[at] = center;
        let mut order = ((quiet * 0.92 / center).ceil() as i32).max(2);
        let mut count = 0;
        let mut above = 0;
        let mut sum = 0.;
        let weights = [1., 0.5, 0.25];
        while count < 3 {
            let partial = order as f32 * center;
            let ceiling = quiet * 2.4;
            if partial > ceiling && (above > 0 || (count > 0 && partial > ceiling * 1.25)) {
                break;
            }
            out[at + 2 + count * 2] = order as f32;
            out[at + 3 + count * 2] = weights[count];
            sum += weights[count];
            if partial >= noisy {
                above += 1;
            }
            count += 1;
            order += 1;
        }
        out[at + 1] = count as f32;
        for i in 0..count {
            out[at + 3 + i * 2] /= sum;
        }
    }
    out[56] = (out[4] * out[5]).sqrt();
    out
}
unsafe extern "C" {
    fn folia_bass_create(rate: i32, channels: i32, design: *const f32, gain: f32, reference: f32) -> *mut c_void;
    fn folia_bass_destroy(p: *mut c_void);
    fn folia_bass_reset(p: *mut c_void);
    fn folia_bass_parameters(p: *mut c_void, design: *const f32, gain: f32);
    fn folia_bass_process(p: *mut c_void, data: *mut f32, frames: i32, enabled: bool);
}
pub struct Bass {
    ptr: *mut c_void,
    parameters: u64,
    cutoffs: u64,
}
unsafe impl Send for Bass {} // Single audio callback owner; UI publishes only atomic parameters.
impl Bass {
    pub fn new(rate: u32, channels: usize, reference: f32) -> Option<Self> {
        let parameters = PARAMETERS.load(Ordering::Acquire);
        let cutoffs = CUTOFFS.load(Ordering::Acquire);
        let plan = design(f32::from_bits(cutoffs as u32), f32::from_bits((cutoffs >> 32) as u32));
        let ptr = unsafe {
            folia_bass_create(rate as i32, channels as i32, plan.as_ptr(), f32::from_bits(parameters as u32), reference)
        };
        if ptr.is_null() { None } else { Some(Self { ptr, parameters, cutoffs }) }
    }
    pub fn reset(&mut self) {
        unsafe { folia_bass_reset(self.ptr) }
    }
    pub fn process(&mut self, data: &mut [f32], channels: usize, allowed: bool) {
        let p = PARAMETERS.load(Ordering::Acquire);
        let c = CUTOFFS.load(Ordering::Acquire);
        if p != self.parameters || c != self.cutoffs {
            let plan = design(f32::from_bits(c as u32), f32::from_bits((c >> 32) as u32));
            unsafe { folia_bass_parameters(self.ptr, plan.as_ptr(), f32::from_bits(p as u32)) };
            self.parameters = p;
            self.cutoffs = c;
        }
        unsafe {
            folia_bass_process(self.ptr, data.as_mut_ptr(), (data.len() / channels) as i32, allowed && (p >> 32) != 0)
        };
    }
}
impl Drop for Bass {
    fn drop(&mut self) {
        unsafe { folia_bass_destroy(self.ptr) }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bass_layer_is_scale_invariant() {
        // 去掉 −55 dB / +55 dB 那一对之后，低音合成必须「听感一致」：
        // 把同一段信号按旧余量缩小 h 倍、reference 也传 h，再放大回来，结果应和按 1.0 处理几乎相同。
        configure(true, 20., 110., 150.);
        let h = 10f32.powf(-55. / 20.);
        let mut plain = Bass::new(48000, 2, 1.0).unwrap();
        let mut quiet = Bass::new(48000, 2, h).unwrap();
        let n = 48000;
        let mut dry: Vec<f32> =
            (0..n * 2).map(|i| ((i / 2) as f32 * std::f32::consts::TAU * 70. / 48000.).sin() * 0.05).collect();
        let mut a = dry.clone();
        let mut b: Vec<f32> = dry.iter().map(|v| v * h).collect();
        plain.process(&mut a, 2, true);
        quiet.process(&mut b, 2, true);
        let rms = |v: &[f32], s: f64| {
            let sum: f64 = v[24000..].iter().map(|q| (*q as f64 * s).powi(2)).sum();
            (sum / 24000.).sqrt()
        };
        let (ra, rb) = (rms(&a, 1.), rms(&b, 1. / h as f64));
        assert!(ra > 0.);
        assert!(((ra - rb) / ra).abs() < 0.01, "low band differs: {ra} vs {rb}");
        dry.clear();
        configure(false, 20., 110., 150.);
    }

    #[test]
    fn plan_matches_phone_and_pad_reference() {
        for (q, n) in [(110., 150.), (80., 105.)] {
            let p = design(q, n);
            assert_eq!(p[0], 5.);
            assert_eq!(p[1], 40.);
            assert!((p[4] - q).abs() < 0.00001);
            assert_eq!(p[6], q * 0.8);
            assert_eq!(p[7], q * 2.6);
            assert_eq!(p[9], 5.);
            for b in 1..4 {
                let at = 8 + b * 12;
                let sum: f32 = (0..p[at + 1] as usize).map(|i| p[at + 3 + 2 * i]).sum();
                assert!((sum - 1.).abs() < 0.000001);
            }
        }
    }
    #[test]
    fn native_bypass_preserves_attenuated_samples() {
        let mut b = Bass::new(48000, 2, HEADROOM).unwrap();
        let mut data = vec![0.1 * HEADROOM; 480];
        let before = data.clone();
        b.process(&mut data, 2, false);
        assert_eq!(data, before);
    }
}

#[cfg(test)]
mod signal_tests {
    use super::*;
    #[test]
    fn native_bass_adds_note_harmonics_at_normal_level() {
        configure(true, 20., 110., 150.);
        let mut dsp = Bass::new(48000, 2, HEADROOM).unwrap();
        let mut data = vec![0.; 48000 * 2];
        for n in 0..48000 {
            let v = (n as f32 * std::f32::consts::TAU * 70. / 48000.).sin() * 0.03 * HEADROOM;
            data[n * 2] = v;
            data[n * 2 + 1] = v;
        }
        dsp.process(&mut data, 2, true);
        // 正常电平下：输出必须有限且不炸（3% 输入经低音合成后仍远低于满刻度）。
        assert!(data.iter().all(|v| v.is_finite() && v.abs() < 0.5));
        let power = |hz: f64| {
            let (mut re, mut im) = (0., 0.);
            for n in 24000..48000 {
                let phase = n as f64 * std::f64::consts::TAU * hz / 48000.;
                let v = data[n * 2] as f64 / HEADROOM as f64;
                re += v * phase.cos();
                im += v * phase.sin();
            }
            2. * re.hypot(im) / 24000.
        };
        assert!(power(70.) > 0.06, "real low band was not lifted");
        assert!(power(140.) > 0.001, "phase-tracked second harmonic missing");
        assert!((power(141.) - power(140.)).abs() > 0.0001);
        configure(false, 20., 110., 150.);
    }
}
