//! Animated Aurora Borealis live waveform canvas with keyframe markers.

use crate::theme::{with_alpha, AuroraPalette, KEYFRAME_START, KEYFRAME_STOP};
use iced::mouse;
use iced::widget::canvas::path::Arc;
use iced::widget::canvas::{self, Frame, Geometry, LineCap, Path, Program, Stroke};
use iced::{Color, Point, Radians, Rectangle, Renderer, Size, Theme};
use plait_audio::WAVEFORM_BARS;
use plait_core::model::TrackKeyframe;

/// Canvas program rendering the 48-bar live audio waveform and keyframe indicators.
pub struct WaveformCanvas {
    pub bars: [f32; WAVEFORM_BARS],
    pub progress: f32,
    pub duration_ms: u64,
    pub keyframe: Option<TrackKeyframe>,
    pub palette: AuroraPalette,
    pub is_playing: bool,
}

impl<Message> Program<Message> for WaveformCanvas {
    type State = ();

    fn draw(
        &self,
        _state: &Self::State,
        renderer: &Renderer,
        _theme: &Theme,
        bounds: Rectangle,
        _cursor: mouse::Cursor,
    ) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let w = bounds.width.max(1.0);
        let h = bounds.height.max(1.0);
        let count = WAVEFORM_BARS;
        let slot_w = w / count as f32;
        let bar_w = (slot_w * 0.56).max(2.5);
        let mid_y = h * 0.5;

        for (i, &amp) in self.bars.iter().enumerate() {
            let frac = i as f32 / count as f32;
            let base = if self.is_playing {
                amp.clamp(0.08, 1.0)
            } else {
                let idle = 0.14 + 0.08 * ((i as f32 * 0.45).sin().abs());
                amp.max(idle)
            };
            let bar_h = (base * h * 0.86).max(4.0);
            let x = i as f32 * slot_w + (slot_w - bar_w) * 0.5;
            let y = mid_y - bar_h * 0.5;

            let color = if frac <= self.progress {
                let t = if self.progress > 0.01 {
                    (frac / self.progress).clamp(0.0, 1.0)
                } else {
                    0.5
                };
                Color::from_rgb(
                    self.palette.c1.r * (1.0 - t) + self.palette.c2.r * t,
                    self.palette.c1.g * (1.0 - t) + self.palette.c2.g * t,
                    self.palette.c1.b * (1.0 - t) + self.palette.c2.b * t,
                )
            } else {
                with_alpha(self.palette.c3, 0.24)
            };

            let rect = Path::rounded_rectangle(
                Point::new(x, y),
                Size::new(bar_w, bar_h),
                (bar_w * 0.5).into(),
            );
            frame.fill(&rect, color);
        }

        if self.duration_ms > 0 {
            if let Some(kf) = &self.keyframe {
                if let Some(start_ms) = kf.start_ms {
                    let x = ((start_ms.max(0) as f32 / self.duration_ms as f32) * w)
                        .clamp(2.0, w - 2.0);
                    let line = Path::line(Point::new(x, 4.0), Point::new(x, h - 4.0));
                    frame.stroke(
                        &line,
                        Stroke::default().with_color(KEYFRAME_START).with_width(2.5),
                    );
                }
                if let Some(stop_ms) = kf.stop_ms {
                    let x = ((stop_ms.max(0) as f32 / self.duration_ms as f32) * w)
                        .clamp(2.0, w - 2.0);
                    let line = Path::line(Point::new(x, 4.0), Point::new(x, h - 4.0));
                    frame.stroke(
                        &line,
                        Stroke::default().with_color(KEYFRAME_STOP).with_width(2.5),
                    );
                }
            }
        }

        vec![frame.into_geometry()]
    }
}

/// Helper to wrap `WaveformCanvas` into an `iced::Element`.
pub fn waveform_view<'a, Message: 'a>(
    program: WaveformCanvas,
    height: f32,
) -> iced::Element<'a, Message> {
    canvas::Canvas::new(program)
        .width(iced::Length::Fill)
        .height(iced::Length::Fixed(height))
        .into()
}

/// Rotating circular loading indicator drawn on a crisp vector canvas.
pub struct SpinnerCanvas {
    pub phase: f32,
    pub color: Color,
}

impl<Message> Program<Message> for SpinnerCanvas {
    type State = ();

    fn draw(
        &self,
        _state: &Self::State,
        renderer: &Renderer,
        _theme: &Theme,
        bounds: Rectangle,
        _cursor: mouse::Cursor,
    ) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let center = Point::new(bounds.width * 0.5, bounds.height * 0.5);
        let radius = (bounds.width.min(bounds.height) * 0.5 - 2.0).max(2.0);

        let track_ring = Path::circle(center, radius);
        frame.stroke(
            &track_ring,
            Stroke::default()
                .with_color(with_alpha(self.color, 0.22))
                .with_width(2.3),
        );

        let arc = Path::new(|b| {
            b.arc(Arc {
                center,
                radius,
                start_angle: Radians(self.phase),
                end_angle: Radians(self.phase + std::f32::consts::PI * 1.45),
            });
        });
        frame.stroke(
            &arc,
            Stroke::default()
                .with_color(self.color)
                .with_width(2.5)
                .with_line_cap(LineCap::Round),
        );

        vec![frame.into_geometry()]
    }
}

/// Wraps `SpinnerCanvas` as a fixed-size square `iced::Element`.
pub fn spinner_icon<'a, Message: 'a>(
    phase: f32,
    size: f32,
    color: Color,
) -> iced::Element<'a, Message> {
    canvas::Canvas::new(SpinnerCanvas { phase, color })
        .width(iced::Length::Fixed(size))
        .height(iced::Length::Fixed(size))
        .into()
}
