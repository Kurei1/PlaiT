//! PlaiT Glass Black, Light, and Aurora Borealis color tokens and iced styling helpers.

use iced::border::Radius;
use iced::gradient::Linear;
use iced::widget::{button, container, text_input};
use iced::{Background, Border, Color, Gradient, Radians, Shadow, Theme, Vector};
use plait_core::settings::ThemeMode;
use std::f32::consts::FRAC_PI_2;

/// Semantic color tokens tuned for smooth, borderless Glass Black & Light themes.
#[derive(Debug, Clone, Copy)]
pub struct PlaitColors {
    pub is_dark: bool,
    pub background: Color,
    pub sidebar: Color,
    pub surface: Color,
    pub surface_high: Color,
    pub surface_hover: Color,
    pub primary: Color,
    pub on_primary: Color,
    pub primary_container: Color,
    pub secondary: Color,
    pub text: Color,
    pub text_muted: Color,
    pub border_subtle: Color,
}

pub const KEYFRAME_START: Color = Color::from_rgb(0.290, 0.871, 0.502); // #4ADE80
pub const KEYFRAME_STOP: Color = Color::from_rgb(1.0, 0.420, 0.420); // #FF6B6B
pub const YT_RED: Color = Color::from_rgb(1.0, 0.176, 0.275); // #FF2D46
pub const SC_ORANGE: Color = Color::from_rgb(1.0, 0.416, 0.0); // #FF6A00
pub const HEART_PINK: Color = Color::from_rgb(0.957, 0.447, 0.714); // #F472B6

pub const DARK_COLORS: PlaitColors = PlaitColors {
    is_dark: true,
    background: Color::from_rgb(0.016, 0.016, 0.024),        // #040406
    sidebar: Color::from_rgb(0.027, 0.027, 0.039),           // #07070A
    surface: Color::from_rgb(0.047, 0.047, 0.067),           // #0C0C11
    surface_high: Color::from_rgb(0.075, 0.075, 0.102),      // #13131A
    surface_hover: Color::from_rgb(0.094, 0.094, 0.133),     // #181822
    primary: Color::from_rgb(0.655, 0.545, 0.980),           // #A78BFA
    on_primary: Color::from_rgb(0.043, 0.020, 0.102),        // #0B051A
    primary_container: Color::from_rgb(0.086, 0.067, 0.149), // #161126
    secondary: Color::from_rgb(0.369, 0.918, 0.831),         // #5EEAD4
    text: Color::from_rgb(0.945, 0.937, 0.973),              // #F1EFF8
    text_muted: Color::from_rgb(0.522, 0.510, 0.600),        // #858299
    border_subtle: Color::TRANSPARENT,
};

pub const LIGHT_COLORS: PlaitColors = PlaitColors {
    is_dark: false,
    background: Color::from_rgb(0.961, 0.957, 0.980),        // #F5F4FA
    sidebar: Color::from_rgb(0.925, 0.918, 0.953),           // #ECEAF3
    surface: Color::WHITE,
    surface_high: Color::from_rgb(0.902, 0.890, 0.941),      // #E6E3F0
    surface_hover: Color::from_rgba(0.404, 0.271, 0.839, 0.07),
    primary: Color::from_rgb(0.404, 0.271, 0.839),           // #6745D6
    on_primary: Color::WHITE,
    primary_container: Color::from_rgba(0.404, 0.271, 0.839, 0.13),
    secondary: Color::from_rgb(0.0, 0.475, 0.420),           // #00796B
    text: Color::from_rgb(0.094, 0.078, 0.157),              // #181428
    text_muted: Color::from_rgb(0.373, 0.353, 0.459),        // #5F5A75
    border_subtle: Color::from_rgba(0.0, 0.0, 0.0, 0.06),
};

pub fn colors_for(mode: ThemeMode) -> PlaitColors {
    match mode {
        ThemeMode::Light => LIGHT_COLORS,
        ThemeMode::Dark | ThemeMode::System => DARK_COLORS,
    }
}

pub fn iced_theme(mode: ThemeMode) -> Theme {
    let c = colors_for(mode);
    Theme::custom(
        if c.is_dark {
            "PlaiT Glass Black".to_string()
        } else {
            "PlaiT Light".to_string()
        },
        iced::theme::Palette {
            background: c.background,
            text: c.text,
            primary: c.primary,
            success: KEYFRAME_START,
            danger: KEYFRAME_STOP,
        },
    )
}

/// Aurora Borealis palette tuned for deep obsidian Glass Black surfaces.
#[derive(Debug, Clone, Copy)]
pub struct AuroraPalette {
    pub c1: Color,
    pub c2: Color,
    pub c3: Color,
    pub bg_top: Color,
    pub bg_mid: Color,
    pub bg_bot: Color,
}

pub const NEBULA_VIOLET: AuroraPalette = AuroraPalette {
    c1: Color::from_rgb(0.486, 0.227, 0.929),     // #7C3AED
    c2: Color::from_rgb(0.714, 0.573, 1.0),       // #B692FF
    c3: Color::from_rgb(0.894, 0.831, 1.0),       // #E4D4FF
    bg_top: Color::from_rgb(0.055, 0.039, 0.106), // #0E0A1B
    bg_mid: Color::from_rgb(0.031, 0.024, 0.063), // #080610
    bg_bot: Color::from_rgb(0.020, 0.016, 0.039), // #05040A
};

/// Generates an ambient Aurora palette from an HSV hue in `[0, 360)`.
pub fn palette_from_hue(hue: f32) -> AuroraPalette {
    let h = ((hue % 360.0) + 360.0) % 360.0;
    AuroraPalette {
        c1: hsv(h, 0.80, 0.82),
        c2: hsv(h, 0.64, 0.96),
        c3: hsv(h, 0.24, 1.00),
        bg_top: hsv(h, 0.62, 0.10),
        bg_mid: hsv(h, 0.56, 0.06),
        bg_bot: hsv(h, 0.50, 0.04),
    }
}

/// Deterministically derives an ambient hue from a track's key.
pub fn palette_for_track(key: &str, ambient_mode: bool) -> AuroraPalette {
    if !ambient_mode || key.is_empty() {
        return NEBULA_VIOLET;
    }
    let mut hash: u32 = 2166136261;
    for b in key.as_bytes() {
        hash ^= u32::from(*b);
        hash = hash.wrapping_mul(16777619);
    }
    palette_from_hue((hash % 360) as f32)
}

fn hsv(h: f32, s: f32, v: f32) -> Color {
    let c = v * s;
    let x = c * (1.0 - ((h / 60.0) % 2.0 - 1.0).abs());
    let m = v - c;
    let (r1, g1, b1) = if h < 60.0 {
        (c, x, 0.0)
    } else if h < 120.0 {
        (x, c, 0.0)
    } else if h < 180.0 {
        (0.0, c, x)
    } else if h < 240.0 {
        (0.0, x, c)
    } else if h < 300.0 {
        (x, 0.0, c)
    } else {
        (c, 0.0, x)
    };
    Color::from_rgb(r1 + m, g1 + m, b1 + m)
}

pub fn with_alpha(c: Color, a: f32) -> Color {
    Color { a, ..c }
}

// ── Borderless Glass Black container, input & button style helpers ─────────────

fn light_border(c: PlaitColors, radius: f32) -> Border {
    Border {
        color: c.border_subtle,
        width: if c.is_dark { 0.0 } else { 1.0 },
        radius: Radius::from(radius),
    }
}

pub fn rail_style(c: PlaitColors) -> impl Fn(&Theme) -> container::Style {
    move |_| container::Style {
        background: Some(Background::Color(c.sidebar)),
        border: Border::default(),
        shadow: if c.is_dark {
            Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.5),
                offset: Vector::new(4.0, 0.0),
                blur_radius: 16.0,
            }
        } else {
            Shadow::default()
        },
        ..Default::default()
    }
}

pub fn card_style(c: PlaitColors) -> impl Fn(&Theme) -> container::Style {
    move |_| container::Style {
        background: Some(Background::Color(c.surface)),
        border: light_border(c, 18.0),
        shadow: Shadow {
            color: Color::from_rgba(0.0, 0.0, 0.0, if c.is_dark { 0.45 } else { 0.06 }),
            offset: Vector::new(0.0, 4.0),
            blur_radius: 18.0,
        },
        text_color: Some(c.text),
    }
}

pub fn high_card_style(c: PlaitColors) -> impl Fn(&Theme) -> container::Style {
    move |_| container::Style {
        background: Some(Background::Color(c.surface_high)),
        border: light_border(c, 14.0),
        shadow: Shadow {
            color: Color::from_rgba(0.0, 0.0, 0.0, if c.is_dark { 0.35 } else { 0.05 }),
            offset: Vector::new(0.0, 2.0),
            blur_radius: 12.0,
        },
        text_color: Some(c.text),
    }
}

pub fn hero_card_style(
    c: PlaitColors,
    palette: AuroraPalette,
) -> impl Fn(&Theme) -> container::Style {
    move |_| {
        let tint = if c.is_dark { 0.14 } else { 0.12 };
        let start = Color::from_rgb(
            c.surface.r * (1.0 - tint) + palette.c1.r * tint,
            c.surface.g * (1.0 - tint) + palette.c1.g * tint,
            c.surface.b * (1.0 - tint) + palette.c1.b * tint,
        );
        let grad = Linear::new(Radians(0.75))
            .add_stop(0.0, start)
            .add_stop(1.0, c.surface);
        container::Style {
            background: Some(Background::Gradient(Gradient::Linear(grad))),
            border: light_border(c, 22.0),
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, if c.is_dark { 0.55 } else { 0.08 }),
                offset: Vector::new(0.0, 6.0),
                blur_radius: 24.0,
            },
            ..Default::default()
        }
    }
}

pub fn omnibar_style(c: PlaitColors) -> impl Fn(&Theme) -> container::Style {
    move |_| container::Style {
        background: Some(Background::Color(c.surface)),
        border: light_border(c, 99.0),
        shadow: Shadow {
            color: Color::from_rgba(0.0, 0.0, 0.0, if c.is_dark { 0.38 } else { 0.05 }),
            offset: Vector::new(0.0, 2.0),
            blur_radius: 12.0,
        },
        ..Default::default()
    }
}

pub fn track_row_style(c: PlaitColors, playing: bool) -> impl Fn(&Theme) -> container::Style {
    move |_| container::Style {
        background: Some(Background::Color(if playing {
            c.primary_container
        } else if c.is_dark {
            Color::from_rgb(0.035, 0.035, 0.051)
        } else {
            c.surface
        })),
        border: light_border(c, 12.0),
        ..Default::default()
    }
}

pub fn cover_box_style(palette: AuroraPalette, radius: f32) -> impl Fn(&Theme) -> container::Style {
    move |_| {
        let grad = Linear::new(Radians(0.78))
            .add_stop(0.0, palette.c1)
            .add_stop(1.0, palette.bg_top);
        container::Style {
            background: Some(Background::Gradient(Gradient::Linear(grad))),
            border: Border {
                color: Color::TRANSPARENT,
                width: 0.0,
                radius: Radius::from(radius),
            },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.4),
                offset: Vector::new(0.0, 3.0),
                blur_radius: 10.0,
            },
            ..Default::default()
        }
    }
}

pub fn playback_bar_style(p: AuroraPalette) -> impl Fn(&Theme) -> container::Style {
    move |_| {
        let grad = Linear::new(FRAC_PI_2)
            .add_stop(0.0, with_alpha(p.bg_top, 0.96))
            .add_stop(0.5, with_alpha(p.bg_mid, 0.96))
            .add_stop(1.0, with_alpha(p.bg_bot, 0.98));
        container::Style {
            background: Some(Background::Gradient(Gradient::Linear(grad))),
            border: Border {
                color: Color::from_rgb(0.14, 0.11, 0.22),
                width: 1.0,
                radius: Radius::from(24.0),
            },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.65),
                offset: Vector::new(0.0, 10.0),
                blur_radius: 28.0,
            },
            text_color: Some(Color::WHITE),
        }
    }
}

pub fn full_player_style(p: AuroraPalette) -> impl Fn(&Theme) -> container::Style {
    move |_| {
        let grad = Linear::new(Radians(std::f32::consts::PI))
            .add_stop(0.0, p.bg_top)
            .add_stop(0.5, p.bg_mid)
            .add_stop(1.0, p.bg_bot);
        container::Style {
            background: Some(Background::Gradient(Gradient::Linear(grad))),
            text_color: Some(Color::WHITE),
            ..Default::default()
        }
    }
}

pub fn borderless_input_style(
    c: PlaitColors,
) -> impl Fn(&Theme, text_input::Status) -> text_input::Style {
    move |_, _| text_input::Style {
        background: Background::Color(Color::TRANSPARENT),
        border: Border::default(),
        icon: c.text_muted,
        placeholder: c.text_muted,
        value: c.text,
        selection: c.primary_container,
    }
}

pub fn nav_button_style(
    c: PlaitColors,
    active: bool,
) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let bg = if active {
            c.primary_container
        } else if matches!(status, button::Status::Hovered) {
            c.surface_hover
        } else {
            Color::TRANSPARENT
        };
        let fg = if active { c.primary } else { c.text_muted };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: fg,
            border: Border {
                color: Color::TRANSPARENT,
                width: 0.0,
                radius: Radius::from(11.0),
            },
            ..Default::default()
        }
    }
}

pub fn chip_button_style(
    c: PlaitColors,
    active: bool,
) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let bg = if active {
            c.primary_container
        } else if matches!(status, button::Status::Hovered) {
            c.surface_hover
        } else {
            c.surface_high
        };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: if active { c.primary } else { c.text_muted },
            border: light_border(c, 99.0),
            ..Default::default()
        }
    }
}

pub fn pill_button_style(
    c: PlaitColors,
    primary: bool,
) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let bg = if primary {
            if matches!(status, button::Status::Hovered) {
                with_alpha(c.primary, 0.88)
            } else {
                c.primary
            }
        } else if matches!(status, button::Status::Hovered) {
            c.surface_hover
        } else {
            c.surface_high
        };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: if primary { c.on_primary } else { c.text },
            border: light_border(c, 99.0),
            ..Default::default()
        }
    }
}

pub fn toggle_pill_style(
    c: PlaitColors,
    active: bool,
) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let hovered = matches!(status, button::Status::Hovered);
        let pressed = matches!(status, button::Status::Pressed);
        let bg = if active {
            if c.is_dark {
                if pressed {
                    Color::from_rgb(0.212, 0.157, 0.376)
                } else if hovered {
                    Color::from_rgb(0.180, 0.133, 0.322)
                } else {
                    Color::from_rgb(0.145, 0.106, 0.263) // rich violet-tinted obsidian when ON
                }
            } else if pressed {
                Color::from_rgb(0.839, 0.792, 0.969)
            } else if hovered {
                Color::from_rgb(0.878, 0.839, 0.980)
            } else {
                Color::from_rgb(0.918, 0.890, 0.988) // crisp soft lavender tint in Light mode
            }
        } else if c.is_dark {
            if pressed {
                Color::from_rgb(0.114, 0.114, 0.161)
            } else if hovered {
                c.surface_hover
            } else {
                c.surface_high
            }
        } else if pressed {
            Color::from_rgb(0.824, 0.804, 0.902)
        } else if hovered {
            Color::from_rgb(0.863, 0.847, 0.925)
        } else {
            c.surface_high
        };
        let border = if active {
            Border {
                color: with_alpha(c.primary, if c.is_dark { 0.72 } else { 0.55 }),
                width: 1.0,
                radius: Radius::from(99.0),
            }
        } else if c.is_dark {
            light_border(c, 99.0)
        } else {
            Border {
                color: Color::from_rgba(0.094, 0.078, 0.157, 0.12),
                width: 1.0,
                radius: Radius::from(99.0),
            }
        };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: if active { c.primary } else { c.text },
            border,
            shadow: if active {
                Shadow {
                    color: with_alpha(c.primary, if c.is_dark { 0.28 } else { 0.16 }),
                    offset: Vector::new(0.0, 2.0),
                    blur_radius: if c.is_dark { 12.0 } else { 10.0 },
                }
            } else {
                Shadow::default()
            },
        }
    }
}

pub fn circle_play_style(p: AuroraPalette) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let bg = if matches!(status, button::Status::Hovered) {
            p.c3
        } else {
            p.c2
        };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: Color::from_rgb(0.055, 0.024, 0.141),
            border: Border {
                color: Color::TRANSPARENT,
                width: 0.0,
                radius: Radius::from(99.0),
            },
            shadow: Shadow {
                color: with_alpha(p.c1, 0.45),
                offset: Vector::new(0.0, 2.0),
                blur_radius: 16.0,
            },
        }
    }
}

pub fn ghost_button_style(
    text_color: Color,
    active: bool,
    active_color: Color,
) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let bg = if active {
            with_alpha(active_color, 0.22)
        } else if matches!(status, button::Status::Hovered) {
            Color::from_rgba(1.0, 1.0, 1.0, 0.07)
        } else {
            Color::TRANSPARENT
        };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: if active { active_color } else { text_color },
            border: Border {
                color: if active {
                    with_alpha(active_color, 0.45)
                } else {
                    Color::TRANSPARENT
                },
                width: if active { 1.0 } else { 0.0 },
                radius: Radius::from(99.0),
            },
            ..Default::default()
        }
    }
}

pub fn primary_button_style(c: PlaitColors) -> impl Fn(&Theme, button::Status) -> button::Style {
    pill_button_style(c, true)
}

/// Borderless rounded hover style for rectangular cards, track rows, and video tiles.
pub fn card_button_style(
    c: PlaitColors,
    radius: f32,
) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let bg = match status {
            button::Status::Pressed => {
                if c.is_dark {
                    Color::from_rgba(1.0, 1.0, 1.0, 0.09)
                } else {
                    Color::from_rgba(0.0, 0.0, 0.0, 0.07)
                }
            }
            button::Status::Hovered => {
                if c.is_dark {
                    Color::from_rgba(1.0, 1.0, 1.0, 0.055)
                } else {
                    Color::from_rgba(0.0, 0.0, 0.0, 0.04)
                }
            }
            _ => Color::TRANSPARENT,
        };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: c.text,
            border: Border {
                color: Color::TRANSPARENT,
                width: 0.0,
                radius: Radius::from(radius),
            },
            ..Default::default()
        }
    }
}

/// Interactive dark glass card button style where the entire card highlights on hover.
pub fn tile_card_button_style(
    c: PlaitColors,
    radius: f32,
) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_theme, status| {
        let rest_bg = if c.is_dark {
            Color::from_rgb(0.035, 0.035, 0.051)
        } else {
            c.surface
        };
        let (bg, border) = match status {
            button::Status::Pressed => (
                c.surface_high,
                Border {
                    color: with_alpha(c.primary, 0.55),
                    width: 1.0,
                    radius: Radius::from(radius),
                },
            ),
            button::Status::Hovered => (
                c.surface_hover,
                Border {
                    color: with_alpha(c.primary, 0.35),
                    width: 1.0,
                    radius: Radius::from(radius),
                },
            ),
            _ => (rest_bg, light_border(c, radius)),
        };
        button::Style {
            background: Some(Background::Color(bg)),
            text_color: c.text,
            border,
            ..Default::default()
        }
    }
}
