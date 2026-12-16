//! Animated Aurora Borealis live waveform canvas with keyframe markers.

use crate::theme::{with_alpha, AuroraPalette, KEYFRAME_START, KEYFRAME_STOP};
use iced::mouse;
use iced::widget::canvas::event::{self, Event};
use iced::widget::canvas::path::Arc;
use iced::widget::canvas::{self, Frame, Geometry, LineCap, Path, Program, Stroke};
use iced::{Color, Length, Point, Radians, Rectangle, Renderer, Size, Theme};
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
        .width(Length::Fixed(size))
        .height(Length::Fixed(size))
        .into()
}

const SLIDER_THUMB_PAD: f32 = 7.0;

#[derive(Debug, Default)]
pub struct SmoothSliderState {
    is_dragging: bool,
    drag_value: Option<f32>,
    hover_frac: Option<f32>,
}

/// Custom vector slider using `Pointer` cursor (never Windows `Grab` `+` cross)
/// and clean press/drag/release events so seeking stays buttery-smooth.
pub struct SmoothSlider<Message> {
    pub min: f32,
    pub max: f32,
    pub value: f32,
    pub fill_color: Color,
    pub track_color: Color,
    pub thumb_color: Color,
    pub on_change: Box<dyn Fn(f32) -> Message>,
    pub on_release: Option<Box<dyn Fn(f32) -> Message>>,
}

/// Computes normalized fraction `0.0..=1.0` and clamped slider value from a cursor X position.
pub fn slider_value_from_cursor_x(
    min: f32,
    max: f32,
    bounds_x: f32,
    bounds_width: f32,
    cursor_x: f32,
    pad_x: f32,
) -> (f32, f32) {
    let lo = min.min(max);
    let hi = max.max(min);
    let usable_w = (bounds_width - pad_x * 2.0).max(1.0);
    let rel = (cursor_x - (bounds_x + pad_x)) / usable_w;
    let frac = if rel.is_finite() {
        rel.clamp(0.0, 1.0)
    } else {
        0.0
    };
    let val = if (hi - lo).abs() <= f32::EPSILON {
        lo
    } else {
        (lo + (hi - lo) * frac).clamp(lo, hi)
    };
    (frac, val)
}

impl<Message: Clone> Program<Message> for SmoothSlider<Message> {
    type State = SmoothSliderState;

    fn update(
        &self,
        state: &mut Self::State,
        event: Event,
        bounds: Rectangle,
        cursor: mouse::Cursor,
    ) -> (event::Status, Option<Message>) {
        match event {
            Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Left)) => {
                if let Some(pos) = cursor.position_in(bounds) {
                    let abs_x = bounds.x + pos.x;
                    let (frac, val) = slider_value_from_cursor_x(
                        self.min,
                        self.max,
                        bounds.x,
                        bounds.width,
                        abs_x,
                        SLIDER_THUMB_PAD,
                    );
                    state.is_dragging = true;
                    state.drag_value = Some(val);
                    state.hover_frac = Some(frac);
                    return (event::Status::Captured, Some((self.on_change)(val)));
                }
            }
            Event::Mouse(mouse::Event::CursorMoved { .. }) => {
                if state.is_dragging {
                    if let Some(pos) = cursor.position() {
                        let (frac, val) = slider_value_from_cursor_x(
                            self.min,
                            self.max,
                            bounds.x,
                            bounds.width,
                            pos.x,
                            SLIDER_THUMB_PAD,
                        );
                        state.hover_frac = Some(frac);
                        let changed = state
                            .drag_value
                            .is_none_or(|prev| (prev - val).abs() > f32::EPSILON);
                        state.drag_value = Some(val);
                        if changed {
                            return (event::Status::Captured, Some((self.on_change)(val)));
                        }
                        return (event::Status::Captured, None);
                    }
                } else if let Some(pos) = cursor.position_in(bounds) {
                    let (frac, _) = slider_value_from_cursor_x(
                        self.min,
                        self.max,
                        bounds.x,
                        bounds.width,
                        bounds.x + pos.x,
                        SLIDER_THUMB_PAD,
                    );
                    state.hover_frac = Some(frac);
                } else {
                    state.hover_frac = None;
                }
            }
            Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) => {
                if state.is_dragging {
                    state.is_dragging = false;
                    let val = cursor
                        .position()
                        .map(|pos| {
                            slider_value_from_cursor_x(
                                self.min,
                                self.max,
                                bounds.x,
                                bounds.width,
                                pos.x,
                                SLIDER_THUMB_PAD,
                            )
                            .1
                        })
                        .or_else(|| state.drag_value)
                        .unwrap_or(self.value);
                    state.drag_value = None;
                    let msg = self.on_release.as_ref().map(|cb| cb(val));
                    return (event::Status::Captured, msg);
                }
            }
            Event::Mouse(mouse::Event::CursorLeft) => {
                if !state.is_dragging {
                    state.hover_frac = None;
                }
            }
            _ => {}
        }
        (event::Status::Ignored, None)
    }

    fn mouse_interaction(
        &self,
        state: &Self::State,
        bounds: Rectangle,
        cursor: mouse::Cursor,
    ) -> mouse::Interaction {
        if state.is_dragging || cursor.is_over(bounds) {
            mouse::Interaction::Pointer
        } else {
            mouse::Interaction::None
        }
    }

    fn draw(
        &self,
        state: &Self::State,
        renderer: &Renderer,
        _theme: &Theme,
        bounds: Rectangle,
        _cursor: mouse::Cursor,
    ) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let lo = self.min.min(self.max);
        let hi = self.max.max(self.min);
        let span = hi - lo;

        let display_val = if state.is_dragging {
            state.drag_value.unwrap_or(self.value)
        } else {
            self.value
        };
        let frac = if span > f32::EPSILON && display_val.is_finite() {
            ((display_val - lo) / span).clamp(0.0, 1.0)
        } else {
            0.0
        };

        let active = state.is_dragging || state.hover_frac.is_some();
        let track_h = if active { 5.5 } else { 4.2 };
        let track_y = (bounds.height - track_h) * 0.5;
        let track_w = (bounds.width - SLIDER_THUMB_PAD * 2.0).max(1.0);
        let track_x = SLIDER_THUMB_PAD;

        let bg = Path::rounded_rectangle(
            Point::new(track_x, track_y),
            Size::new(track_w, track_h),
            (track_h * 0.5).into(),
        );
        frame.fill(&bg, self.track_color);

        if let Some(hf) = state.hover_frac {
            if !state.is_dragging && hf > frac {
                let hover_w = (track_w * hf).max(track_h);
                let hover_path = Path::rounded_rectangle(
                    Point::new(track_x, track_y),
                    Size::new(hover_w, track_h),
                    (track_h * 0.5).into(),
                );
                frame.fill(&hover_path, with_alpha(self.fill_color, 0.28));
            }
        }

        let fill_w = (track_w * frac).max(0.0);
        if fill_w > 0.5 {
            let fg = Path::rounded_rectangle(
                Point::new(track_x, track_y),
                Size::new(fill_w.max(track_h * 0.8), track_h),
                (track_h * 0.5).into(),
            );
            frame.fill(&fg, self.fill_color);
        }

        let thumb_cx = track_x + track_w * frac;
        let thumb_cy = bounds.height * 0.5;
        if active {
            let halo = Path::circle(Point::new(thumb_cx, thumb_cy), 9.5);
            frame.fill(&halo, with_alpha(self.thumb_color, 0.16));
        }
        let thumb_r = if state.is_dragging || state.hover_frac.is_some() {
            6.5
        } else {
            5.5
        };
        let thumb = Path::circle(Point::new(thumb_cx, thumb_cy), thumb_r);
        frame.fill(&thumb, self.thumb_color);
        frame.stroke(
            &thumb,
            Stroke::default()
                .with_color(Color::from_rgba(0.0, 0.0, 0.0, 0.25))
                .with_width(1.0),
        );

        vec![frame.into_geometry()]
    }
}

/// Wraps `SmoothSlider` into an `iced::Element` with configurable width.
#[allow(clippy::too_many_arguments)]
pub fn smooth_slider_view<'a, Message: Clone + 'a>(
    min: f32,
    max: f32,
    value: f32,
    width: Length,
    fill_color: Color,
    track_color: Color,
    thumb_color: Color,
    on_change: impl Fn(f32) -> Message + 'static,
    on_release: Option<Box<dyn Fn(f32) -> Message>>,
) -> iced::Element<'a, Message> {
    canvas::Canvas::new(SmoothSlider {
        min,
        max,
        value,
        fill_color,
        track_color,
        thumb_color,
        on_change: Box::new(on_change),
        on_release,
    })
    .width(width)
    .height(Length::Fixed(22.0))
    .into()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slider_cursor_mapping_clamps_bounds_and_zero_span() {
        assert_eq!(
            slider_value_from_cursor_x(0.0, 100.0, 10.0, 114.0, 0.0, 7.0),
            (0.0, 0.0)
        );
        assert_eq!(
            slider_value_from_cursor_x(0.0, 100.0, 10.0, 114.0, 500.0, 7.0),
            (1.0, 100.0)
        );
        let (frac, val) = slider_value_from_cursor_x(0.0, 200.0, 10.0, 114.0, 67.0, 7.0);
        assert!((frac - 0.5).abs() < 1e-4);
        assert!((val - 100.0).abs() < 1e-2);
        assert_eq!(
            slider_value_from_cursor_x(5.0, 5.0, 0.0, 100.0, 50.0, 7.0),
            (0.5, 5.0)
        );
    }
}
