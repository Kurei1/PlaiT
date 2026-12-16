//! Native audio decoding, playback, DSP effects, and waveform analysis for PlaiT PC.

pub mod engine;
pub mod keyframes;
pub mod queue;

use thiserror::Error;

pub use engine::{AudioCommand, AudioEngineHandle, PlaybackSnapshot, WAVEFORM_BARS};
pub use keyframes::{gain_at_ms, should_stop_at_ms, KeyframeController};
pub use queue::PlaybackQueue;

/// Audio engine error definitions.
#[derive(Debug, Error)]
pub enum AudioError {
    #[error("audio device unavailable: {0}")]
    DeviceUnavailable(String),
}

/// Composable DSP stage applied to decoded PCM frames (keyframes, speed, future EQ).
pub trait AudioEffect: Send + Sync {
    /// Human-readable identifier of the DSP stage.
    fn name(&self) -> &'static str;

    /// Process interleaved stereo f32 PCM samples in-place.
    fn process(&mut self, samples: &mut [f32], sample_rate: u32, channels: u16);
}
