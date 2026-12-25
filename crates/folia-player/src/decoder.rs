// The decoder thread: opens tracks, decodes and converts them, and keeps the ring buffer filled.

use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::sync::mpsc::{Receiver, RecvTimeoutError, TryRecvError};
use std::time::{Duration, Instant};

use rtrb::Producer;

use crate::PlayerError;
use crate::convert::Converter;
use crate::shared::{PlayerState, Shared};
use crate::source::Source;

const FULL_WAIT: Duration = Duration::from_millis(10);
// A stopped stream never acknowledges; its next start drains the buffer instead.
const FLUSH_TIMEOUT: Duration = Duration::from_millis(300);
// Underruns are summed over this long so a struggling machine logs one line per window, not one per callback.
const UNDERRUN_REPORT: Duration = Duration::from_secs(1);
// 一次交给音频回调的一批样本数（2 声道约 21ms），用来把解码唤醒次数压下来。
const DECODE_BATCH: usize = 4096;

pub enum Command {
    Load(Load),
    Stop(u64),
}

pub struct Load {
    pub audio: folia_core::AudioInput,
    pub cancelled: Arc<std::sync::atomic::AtomicBool>,
    pub waiting: Arc<std::sync::atomic::AtomicBool>,
    pub preparing: Arc<std::sync::atomic::AtomicBool>,
    pub position: f64,
    pub epoch: u64,
}

pub struct Decoder {
    shared: Arc<Shared>,
    producer: Producer<f32>,
    converter: Converter,
    commands: Receiver<Command>,
    source: Option<Source>,
    pending: Vec<f32>,
    pending_from: usize,
    rate: u32,
    channels: usize,
    last_report: Instant,
    cancelled: Arc<std::sync::atomic::AtomicBool>,
    preparing: Arc<std::sync::atomic::AtomicBool>,
    epoch: u64,
}

impl Decoder {
    pub fn new(
        shared: Arc<Shared>,
        producer: Producer<f32>,
        channels: usize,
        rate: u32,
        commands: Receiver<Command>,
    ) -> Self {
        let converter = Converter::new(channels, rate);
        Self {
            shared,
            producer,
            converter,
            commands,
            source: None,
            pending: Vec::new(),
            pending_from: 0,
            rate,
            channels: channels.max(1),
            last_report: Instant::now(),
            cancelled: Default::default(),
            preparing: Default::default(),
            epoch: 0,
        }
    }

    /// Runs until the control side drops its sender.
    pub fn run(mut self) {
        raise_thread_priority();
        loop {
            let idle = self.pending_from >= self.pending.len()
                && (self.source.is_none() || self.shared.decoder_done.load(Ordering::Acquire));
            if idle || self.last_report.elapsed() >= UNDERRUN_REPORT {
                self.report_underruns();
            }
            let command = if idle {
                match self.commands.recv() {
                    Ok(command) => Some(command),
                    Err(_) => return,
                }
            } else {
                match self.commands.try_recv() {
                    Ok(command) => Some(command),
                    Err(TryRecvError::Empty) => None,
                    Err(TryRecvError::Disconnected) => return,
                }
            };
            if let Some(command) = command {
                self.handle(command);
                continue;
            }

            if self.flush_pending() {
                continue;
            }
            match self.commands.recv_timeout(FULL_WAIT) {
                Ok(command) => self.handle(command),
                Err(RecvTimeoutError::Timeout) => {}
                Err(RecvTimeoutError::Disconnected) => return,
            }
        }
    }

    fn handle(&mut self, command: Command) {
        let epoch = match &command {
            Command::Load(load) => load.epoch,
            Command::Stop(epoch) => *epoch,
        };
        if epoch != self.shared.command_epoch.load(Ordering::Acquire) {
            return;
        }
        match command {
            Command::Load(Load { audio: input, cancelled, waiting, preparing, position, .. }) => {
                if cancelled.load(Ordering::Acquire) {
                    return;
                }
                self.cancelled = cancelled.clone();
                self.preparing = preparing;
                self.epoch = epoch;
                self.source = None;
                self.reset(position);
                if !self.current() {
                    return;
                }
                let opened = Source::with_status(&input, cancelled, waiting);
                // Opening/seeking may block on IO. Never publish an old result (including
                // an error) after the control thread has requested another track.
                if !self.current() {
                    return;
                }
                match opened {
                    Ok(mut source) => {
                        if position > 0.0 {
                            let sought = source.seek(position);
                            if !self.current() {
                                return;
                            }
                            match sought {
                                Ok(reached) => self.reset(reached),
                                Err(err) => {
                                    self.fail(&err);
                                    return;
                                }
                            }
                        }
                        if !self.current() {
                            return;
                        }
                        self.shared.duration.store(source.duration);
                        self.source = Some(source);
                        tracing::info!(path = %input.path.display(), "track loaded");
                    }
                    Err(err) => self.fail(&err),
                }
            }
            Command::Stop(_) => {
                self.clear(0.0);
                self.source = None;
                // The control thread already published Idle. Repeating that write here
                // could overwrite a newer load's Playing/Paused state.
            }
        }
    }

    /// Pushes converted samples; decodes more when none are waiting. Returns false when the buffer is full.
    fn flush_pending(&mut self) -> bool {
        if !self.current() {
            return false;
        }
        if self.pending_from >= self.pending.len() {
            self.pending.clear();
            self.pending_from = 0;
            // 一次解一批：vorbis 的短块包只有 128 帧，一包解一次等于每 2.7ms 唤醒一遍
            // 解码线程，老机型上调度跟不上就周期性断流（听感是一卡一卡）。
            while self.pending.len() < DECODE_BATCH {
                if !self.decode_next() {
                    return true;
                }
            }
        }
        let rest = &self.pending[self.pending_from..];
        // 必须整帧写入：环形缓冲里若落进半个帧，之后左右声道会永久错位，听起来就是爆音。
        let count = rest.len().min(self.producer.slots()) / self.channels * self.channels;
        if count == 0 {
            return false;
        }
        if let Ok(chunk) = self.producer.write_chunk_uninit(count) {
            self.pending_from += chunk.fill_from_iter(rest.iter().copied());
            if !self.cancelled.load(Ordering::Acquire)
                && self.epoch == self.shared.command_epoch.load(Ordering::Acquire)
            {
                self.preparing.store(false, Ordering::Release);
            }
        }
        true
    }

    /// Decodes one packet into `pending`; false once the track has ended or failed.
    /// An ended source stays open so a seek can still rewind it.
    fn decode_next(&mut self) -> bool {
        if self.shared.decoder_done.load(Ordering::Acquire) {
            return false;
        }
        let Some(source) = &mut self.source else { return false };
        let packet = source.next_packet();
        if self.cancelled.load(Ordering::Acquire) || self.epoch != self.shared.command_epoch.load(Ordering::Acquire) {
            // 批里中途换了曲/seek：这一批已经属于旧位置，留着会被当成新曲开头写出去。
            self.pending.clear();
            self.pending_from = 0;
            return false;
        }
        let result = match packet {
            Ok(Some(block)) => self.converter.push(&block, &mut self.pending),
            Ok(None) => {
                self.preparing.store(false, Ordering::Release);
                self.shared.decoder_done.store(true, Ordering::Release);
                return false;
            }
            Err(err) => Err(err),
        };
        if let Err(err) = result {
            self.fail(&err);
            return false;
        }
        true
    }

    /// Drops everything buffered and waits until the callback has done the same.
    fn reset(&mut self, position: f64) {
        let epoch = self.clear(position);
        let deadline = Instant::now() + FLUSH_TIMEOUT;
        while !self.shared.flush_done(epoch) && Instant::now() < deadline && self.current() {
            std::thread::sleep(Duration::from_millis(1));
        }
    }

    /// Drops the decoder's buffers and asks the callback to drop its own; returns the flush epoch.
    fn clear(&mut self, position: f64) -> u64 {
        self.pending.clear();
        self.pending_from = 0;
        self.converter.reset();
        self.shared.decoder_done.store(false, Ordering::Release);
        self.shared.request_flush(position)
    }

    fn report_underruns(&mut self) {
        self.last_report = Instant::now();
        let (count, frames) = self.shared.take_underruns();
        if count > 0 {
            let silent_ms = frames * 1000 / u64::from(self.rate.max(1));
            tracing::warn!(count, silent_ms, "audio underrun");
        }
    }

    fn fail(&mut self, err: &PlayerError) {
        if !self.current() {
            return;
        }
        self.preparing.store(false, Ordering::Release);
        tracing::error!(error = err as &dyn std::error::Error, "playback failed");
        self.source = None;
        // 文件尾部的坏包（尾部 tag、截断块、头部声明的总帧数比实际多）会让解码器在最后几秒
        // 报错。那不该算「这首放不了」：位置已经贴到结尾，直接按播完处理，让上层正常推下一首。
        // 否则只会从同一位置重试一次、再失败、然后整首停死——现象就是卡在最后几秒不动。
        let position = self.shared.position(self.rate);
        let duration = self.shared.duration.load();
        if duration > 0.0 && position + 5.0 >= duration {
            tracing::warn!(position, duration, "decode failed at the tail; counting the track as finished");
            self.shared.decoder_done.store(true, Ordering::Release);
            self.shared.set_state(PlayerState::Ended);
            return;
        }
        self.shared.set_state(PlayerState::Failed);
    }

    fn current(&self) -> bool {
        !self.cancelled.load(Ordering::Acquire) && self.epoch == self.shared.command_epoch.load(Ordering::Acquire)
    }
}

/// 解码线程按音频优先级调度：老机型（尤其省电/后台）默认 nice 下常追不上实时，一追不上就
/// 掉 frames，听感是卡顿接爆音。失败就退出，不影响播放。
fn raise_thread_priority() {
    #[cfg(target_os = "android")]
    {
        unsafe extern "C" {
            fn setpriority(which: i32, who: u32, prio: i32) -> i32;
        }
        const PRIO_PROCESS: i32 = 0;
        // SAFETY: who = 0 指当前线程；普通应用只能拿到有限范围，越界会失败并保持原优先级。
        // 普通应用常常只能拿到有限范围，逐级退让，拿到哪级算哪级。
        unsafe {
            for priority in [-16, -12, -10, -8] {
                if setpriority(PRIO_PROCESS, 0, priority) == 0 {
                    break;
                }
            }
        }
    }
}
