//! Native shared AAudio session at normal level: no attenuation, no DynamicsProcessing make-up.
use crate::{
    PlayerError,
    analyser::push_samples,
    bass::{self, Bass},
    shared::{PlayerState, Shared},
};
use rtrb::{Consumer, Producer, RingBuffer};
use std::{
    ffi::c_void,
    sync::{Arc, atomic::Ordering},
};
unsafe extern "C" {
    fn folia_output_open(
        owner: *mut c_void,
        render: unsafe extern "C" fn(*mut c_void, *mut f32, i32, i32, i64),
        error: unsafe extern "C" fn(*mut c_void, i32),
        session: *mut i32,
    ) -> *mut c_void;
    fn folia_output_start(p: *mut c_void) -> i32;
    fn folia_output_pause(p: *mut c_void) -> i32;
    fn folia_output_maintain(p: *mut c_void);
    fn folia_output_set_power_save(p: *mut c_void, enable: i32);
    fn folia_output_close(p: *mut c_void);
}
/// 软限幅拐点：以下完全不动，越过后渐近 1.0。
const SOFT_KNEE: f32 = 0.94;

struct Callback {
    consumer: Consumer<f32>,
    tap: Producer<f32>,
    shared: Arc<Shared>,
    bass: Bass,
    token: u64,
    session: i32,
    ramp: f32,
    /// 断流恢复后的淡入帧数，消掉硬切进来的咔哒。
    fade: usize,
}
pub struct Stream {
    raw: *mut c_void,
    callback: Box<Callback>,
}
unsafe impl Send for Stream {} // close() joins native callbacks before dropping their context.
impl Stream {
    pub fn maintain(&self) {
        unsafe { folia_output_maintain(self.raw) }
    }
    pub fn set_power_save(&self, enable: bool) {
        // SAFETY: self.raw is a live FoliaOutput owned by Stream until Drop; only called on the control thread.
        unsafe { folia_output_set_power_save(self.raw, i32::from(enable)) }
    }
    pub fn play(&self) -> Result<(), PlayerError> {
        check(unsafe { folia_output_start(self.raw) })
    }
    pub fn pause(&self) -> Result<(), PlayerError> {
        check(unsafe { folia_output_pause(self.raw) })
    }
}
fn check(code: i32) -> Result<(), PlayerError> {
    if code >= 0 { Ok(()) } else { Err(PlayerError::Output(format!("AAudio {code}"))) }
}
impl Drop for Stream {
    fn drop(&mut self) {
        unsafe { folia_output_close(self.raw) };
        if bass::TOKEN.compare_exchange(self.callback.token, 0, Ordering::AcqRel, Ordering::Relaxed).is_ok() {
            bass::READY.store(0, Ordering::Release);
            bass::SESSION.store(0, Ordering::Release);
        }
    }
}
pub struct Output {
    pub stream: Stream,
    pub rate: u32,
    pub channels: usize,
}
pub fn open(shared: Arc<Shared>, tap: Producer<f32>) -> Result<(Output, Producer<f32>), PlayerError> {
    let (producer, consumer) = RingBuffer::new(48000 * 2 * 4);
    let token = bass::next_token();
    let dsp = Bass::new(48000, 2, bass::HEADROOM).ok_or_else(|| PlayerError::Output("bass initialization".into()))?;
    let mut callback = Box::new(Callback { consumer, tap, shared, bass: dsp, token, session: 0, ramp: 0., fade: 0 });
    let mut session = 0;
    let raw = unsafe { folia_output_open((&mut *callback as *mut Callback).cast(), render, on_error, &mut session) };
    if raw.is_null() {
        return Err(PlayerError::Output("shared float session initialization".into()));
    }
    callback.session = session;
    bass::SESSION.store(session, Ordering::Release);
    bass::DEVICE.store(0, Ordering::Relaxed);
    bass::ERROR.store(0, Ordering::Release);
    bass::TOKEN.store(token, Ordering::Release);
    // 流一开就算「就绪」：不再等任何效果器回补，ready 只表示输出通道活着。
    bass::READY.store(token, Ordering::Release);
    Ok((Output { stream: Stream { raw, callback }, rate: 48000, channels: 2 }, producer))
}
unsafe extern "C" fn on_error(owner: *mut c_void, code: i32) {
    bass::ERROR.store(code, Ordering::Release);
    bass::READY.store(0, Ordering::Release);
    // A disconnected AAudio stream may never invoke another data callback.
    let c = unsafe { &*owner.cast::<Callback>() };
    c.shared.set_state(PlayerState::Failed);
}
unsafe extern "C" fn render(owner: *mut c_void, data: *mut f32, frames: i32, device: i32, read_pos: i64) {
    let c = unsafe { &mut *owner.cast::<Callback>() };
    if frames <= 0 {
        return;
    }
    let out = unsafe { std::slice::from_raw_parts_mut(data, frames as usize * 2) };
    out.fill(0.);
    bass::DEVICE.store(device, Ordering::Relaxed);
    if read_pos >= 0 {
        c.shared.set_read_pos(read_pos as u64);
    }
    if c.shared.take_flush() {
        let n = c.consumer.slots();
        if let Ok(chunk) = c.consumer.read_chunk(n) {
            chunk.commit_all();
        }
        c.bass.reset();
        c.ramp = 0.;
        c.fade = 0;
        c.shared.mark_flush();
    }
    // API 26/27 retain dry playback; no unsupported -55 dB/DP contract is claimed there.
    if bass::ERROR.load(Ordering::Acquire) != 0 {
        c.shared.set_state(PlayerState::Failed);
        return;
    }
    // 加密余量契约已取消：这里直接按正常电平输出，不再依赖 DynamicsProcessing 补 +55 dB。
    // 好处是任何旁路（系统录屏、投屏、蓝牙/车机、DP 挂不上的机型）拿到的都是正常音量。
    if c.shared.state() != PlayerState::Playing {
        c.shared.starved.store(false, Ordering::Release);
        c.shared.set_signal_peak(0.0);
        c.ramp = 0.;
        return;
    }
    let available = c.consumer.slots().min(out.len()) / 2 * 2;
    let done = c.shared.decoder_done.load(Ordering::Acquire);
    let short = available < out.len() && !done;
    let was_starved = c.shared.starved.swap(short, Ordering::Release);
    if short && c.shared.started() {
        c.shared.add_underrun(((out.len() - available) / 2) as u64);
        // 只在「刚刚断流」那一下垫淡入。持续欠载时若每个回调都重设 fade，整首歌会被压成
        // 8ms 一档的起伏，听感就是发闷 + 嘶啦杂音（老机型解码跟不上时尤其明显）。
        if !was_starved {
            c.fade = 48000 / 1000 * 8;
        }
    }
    if let Ok(chunk) = c.consumer.read_chunk(available) {
        let (a, b) = chunk.as_slices();
        let gain = bass::output_gain();
        for (dst, src) in out[..available].iter_mut().zip(a.iter().chain(b)) {
            *dst = if src.is_finite() { *src * gain } else { 0. };
        }
        chunk.commit_all();
    }
    if available > 0 {
        c.bass.process(&mut out[..available], 2, true);
    }
    if c.fade > 0 {
        let total = 48000 / 1000 * 8;
        let step = 1. / total as f32;
        let mut remaining = c.fade.min(total);
        for frame in out[..available].as_chunks_mut::<2>().0 {
            if remaining == 0 {
                break;
            }
            let gain = 1. - remaining as f32 * step;
            frame[0] *= gain;
            frame[1] *= gain;
            remaining -= 1;
        }
        c.fade = c.fade.saturating_sub(available / 2);
    }
    let peak = out[..available].iter().fold(0.0f32, |peak, value| peak.max(value.abs()));
    c.shared.set_signal_peak(peak);
    // 虚拟低音抬低频后峰值常越过 0dBFS，硬削波听起来就是破音；这里做一次软拐点收口。
    // 膝形用 tanh：拐点处一阶导数正好是 1，不会在 0.94 那里留一个三阶失真点（听感是发毛的沙音）；
    // 高电平平滑收敛到 1.0，而不是被压成一条死平线再硬转回线性。
    for sample in out[..available].iter_mut() {
        let magnitude = sample.abs();
        if magnitude > SOFT_KNEE {
            let over = (magnitude - SOFT_KNEE) / (1. - SOFT_KNEE);
            let limited = SOFT_KNEE + (1. - SOFT_KNEE) * over.tanh();
            *sample = limited.copysign(*sample);
        }
    }
    let volume = c.shared.volume();
    let muted = bass::SYSTEM_MUTED.load(Ordering::Acquire);
    let mut mono = [0.; 256];
    let mut len = 0;
    for frame in out[..available].as_chunks_mut::<2>().0 {
        // Ramp strictly to 0.0 when system STREAM_MUSIC is muted so vendor +55 dB DP cannot leak audio.
        c.ramp = if muted { (c.ramp - 1. / 480.).max(0.) } else { (c.ramp + 1. / 480.).min(1.) };
        let v = volume * c.ramp;
        frame[0] *= v;
        frame[1] *= v;
        // 送分析器的信号要回到「未加 make-up gain」的尺度，频谱/电平才和以前一致。
        mono[len] = (frame[0] + frame[1]) * 0.5 / (bass::HEADROOM * bass::output_gain());
        len += 1;
        if len == 256 {
            push_samples(&mut c.tap, &mono);
            len = 0;
        }
    }
    if len > 0 {
        push_samples(&mut c.tap, &mono[..len]);
    }
    c.shared.add_played((available / 2) as u64);
    if available == 0 && done {
        c.shared.set_state(PlayerState::Ended);
    }
}
