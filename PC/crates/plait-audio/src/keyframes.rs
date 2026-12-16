//! Keyframe fade-in / fade-out and start/stop boundary logic matching PlaiT Android.

use crate::AudioEffect;
use plait_core::model::TrackKeyframe;

/// Converts decibels (<= 0 dB) to a linear amplitude multiplier in `[0.0, 1.0]`.
#[inline]
pub fn db_to_linear(db: i32) -> f32 {
    if db >= 0 {
        1.0
    } else if db <= -60 {
        0.0
    } else {
        10.0_f32.powf(db as f32 / 20.0)
    }
}

/// Computes the linear fade multiplier in `[0.0, 1.0]` for `pos_ms` given `kf`.
pub fn gain_at_ms(kf: &TrackKeyframe, pos_ms: u64, duration_ms: u64) -> f32 {
    let mut gain = 1.0_f32;

    // Fade-in from `start_db` to `0 dB` over `start_fade_ms` starting at `start_ms` (or 0).
    if kf.start_fade_enabled && kf.start_fade_ms > 0 {
        let start = kf.start_ms.unwrap_or(0).max(0) as u64;
        let fade_len = kf.start_fade_ms as u64;
        let min_gain = db_to_linear(kf.start_db);
        if pos_ms <= start {
            gain = gain.min(min_gain);
        } else {
            let elapsed = pos_ms - start;
            if elapsed < fade_len {
                let t = elapsed as f32 / fade_len as f32;
                let fade_gain = min_gain + (1.0 - min_gain) * t;
                gain = gain.min(fade_gain);
            }
        }
    }

    // Fade-out over `stop_fade_ms` finishing cleanly at `stop_ms` (or `duration_ms`).
    if kf.stop_fade_enabled && kf.stop_fade_ms > 0 {
        let stop = kf
            .stop_ms
            .map(|v| v.max(0) as u64)
            .unwrap_or(duration_ms);
        if stop > 0 {
            let fade_len = kf.stop_fade_ms as u64;
            let fade_start = stop.saturating_sub(fade_len);
            if pos_ms >= stop {
                gain = 0.0;
            } else if pos_ms > fade_start {
                let remaining = stop - pos_ms;
                let denom = stop - fade_start;
                let t = remaining as f32 / denom as f32;
                gain = gain.min(t.clamp(0.0, 1.0));
            }
        }
    }

    gain.clamp(0.0, 1.0)
}

/// Returns true when playback has reached or passed the track's `stop_ms` keyframe.
pub fn should_stop_at_ms(kf: &TrackKeyframe, pos_ms: u64) -> bool {
    match kf.stop_ms {
        Some(stop) if stop > 0 => pos_ms >= stop as u64,
        _ => false,
    }
}

/// Composable `AudioEffect` applying keyframe gain ramping across PCM buffers.
#[derive(Debug, Default, Clone)]
pub struct KeyframeController {
    pub keyframe: Option<TrackKeyframe>,
    pub current_pos_ms: u64,
    pub duration_ms: u64,
}

impl KeyframeController {
    /// Updates playback position metadata before processing the next PCM buffer.
    pub fn set_position(&mut self, pos_ms: u64, duration_ms: u64) {
        self.current_pos_ms = pos_ms;
        self.duration_ms = duration_ms;
    }

    /// Replaces the active keyframe configuration.
    pub fn set_keyframe(&mut self, keyframe: Option<TrackKeyframe>) {
        self.keyframe = keyframe;
    }
}

impl AudioEffect for KeyframeController {
    fn name(&self) -> &'static str {
        "keyframe_fader"
    }

    fn process(&mut self, samples: &mut [f32], _sample_rate: u32, _channels: u16) {
        let Some(kf) = &self.keyframe else {
            return;
        };
        let gain = gain_at_ms(kf, self.current_pos_ms, self.duration_ms);
        if (gain - 1.0).abs() < 1e-5 {
            return;
        }
        for s in samples.iter_mut() {
            *s *= gain;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fade_in_and_fade_out_math() {
        let kf = TrackKeyframe {
            track_id: 1,
            start_ms: Some(1_000),
            start_fade_enabled: true,
            start_fade_ms: 2_000,
            start_db: -60,
            stop_ms: Some(10_000),
            stop_fade_enabled: true,
            stop_fade_ms: 2_000,
        };

        assert!((gain_at_ms(&kf, 1_000, 20_000) - 0.0).abs() < 1e-4);
        assert!((gain_at_ms(&kf, 2_000, 20_000) - 0.5).abs() < 1e-4);
        assert!((gain_at_ms(&kf, 5_000, 20_000) - 1.0).abs() < 1e-4);
        assert!((gain_at_ms(&kf, 9_000, 20_000) - 0.5).abs() < 1e-4);
        assert!((gain_at_ms(&kf, 10_000, 20_000) - 0.0).abs() < 1e-4);
        assert!(!should_stop_at_ms(&kf, 9_999));
        assert!(should_stop_at_ms(&kf, 10_000));
    }
}
