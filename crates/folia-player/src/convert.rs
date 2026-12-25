// Converts decoded blocks to the device's channel count and sample rate.

use rubato::audioadapter_buffers::direct::InterleavedSlice;
use rubato::{Fft, FixedSync, Resampler};

use crate::PlayerError;
use crate::source::Block;

const CHUNK_FRAMES: usize = 1024;

pub struct Converter {
    channels: usize,
    rate: u32,
    resampler: Option<(u32, Fft<f32>)>,
    mapped: Vec<f32>,
    resampled: Vec<f32>,
    /// 重采样器开头那段延迟填充：44.1k 文件开头会因此多出十几毫秒空白，丢掉。
    skip: usize,
}

impl Converter {
    pub fn new(channels: usize, rate: u32) -> Self {
        Self { channels, rate, resampler: None, mapped: Vec::new(), resampled: Vec::new(), skip: 0 }
    }

    /// Drops buffered input, for a new track or after a seek.
    pub fn reset(&mut self) {
        self.mapped.clear();
        if let Some((_, resampler)) = &mut self.resampler {
            resampler.reset();
            self.skip = resampler.output_delay();
        }
    }

    /// Appends the block, converted to the device format, to `out`.
    pub fn push(&mut self, block: &Block<'_>, out: &mut Vec<f32>) -> Result<(), PlayerError> {
        map_channels(block.samples, block.channels, self.channels, &mut self.mapped);
        if block.rate == self.rate {
            out.append(&mut self.mapped);
            return Ok(());
        }

        let resampler = match &mut self.resampler {
            Some((rate, resampler)) if *rate == block.rate => resampler,
            slot => {
                // 采样率变了的残料还在 mapped 里，按新倍率解释就是错位爆音（链式 ogg 会这样）。
                self.mapped.clear();
                let resampler =
                    Fft::new(block.rate as usize, self.rate as usize, CHUNK_FRAMES, self.channels, FixedSync::Input)
                        .map_err(|err| PlayerError::Resample(err.to_string()))?;
                self.skip = resampler.output_delay();
                &mut slot.insert((block.rate, resampler)).1
            }
        };

        let channels = self.channels;
        let mut consumed = 0;
        while (self.mapped.len() - consumed) / channels >= resampler.input_frames_next() {
            let frames_in = resampler.input_frames_next();
            let frames_out = resampler.output_frames_max();
            self.resampled.resize(frames_out * channels, 0.0);
            let input = &self.mapped[consumed..consumed + frames_in * channels];
            let input = InterleavedSlice::new(input, channels, frames_in).map_err(resample_error)?;
            let mut output =
                InterleavedSlice::new_mut(&mut self.resampled, channels, frames_out).map_err(resample_error)?;
            let (used, written) = resampler.process_into_buffer(&input, &mut output, None).map_err(resample_error)?;
            let mut start = 0;
            let mut produced = written;
            if self.skip > 0 {
                let drop = self.skip.min(produced);
                self.skip -= drop;
                produced -= drop;
                start = drop * channels;
            }
            out.extend_from_slice(&self.resampled[start..start + produced * channels]);
            consumed += used * channels;
        }
        self.mapped.drain(..consumed);
        Ok(())
    }
}

fn resample_error(err: impl std::fmt::Display) -> PlayerError {
    PlayerError::Resample(err.to_string())
}

/// Appends `src` with `from` channels to `out` as `to` channels: mono is copied to every channel,
/// extra source channels are dropped and missing ones repeat the last source channel.
pub fn map_channels(src: &[f32], from: usize, to: usize, out: &mut Vec<f32>) {
    if from == to {
        out.extend_from_slice(src);
        return;
    }
    out.reserve(src.len() / from.max(1) * to);
    for frame in src.chunks_exact(from.max(1)) {
        out.extend((0..to).map(|channel| frame[channel.min(frame.len() - 1)]));
    }
}
