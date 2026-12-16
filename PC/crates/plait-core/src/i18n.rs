//! Localization primitives for PlaiT PC (English, French, Arabic RTL).

use serde::{Deserialize, Serialize};

/// Supported UI languages matching PlaiT Android.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Language {
    #[default]
    System,
    En,
    Fr,
    Ar,
}

impl Language {
    /// Short language code (`system`, `en`, `fr`, `ar`).
    pub fn code(&self) -> &'static str {
        match self {
            Self::System => "system",
            Self::En => "en",
            Self::Fr => "fr",
            Self::Ar => "ar",
        }
    }

    /// Human-readable native language label.
    pub fn native_name(&self) -> &'static str {
        match self {
            Self::System => "Follow system",
            Self::En => "English",
            Self::Fr => "Français",
            Self::Ar => "العربية",
        }
    }

    /// Returns true if the language uses right-to-left layout.
    pub fn is_rtl(&self) -> bool {
        matches!(self, Self::Ar)
    }

    /// Resolves `System` to `En` as a deterministic fallback.
    pub fn resolve(self) -> Self {
        match self {
            Self::System => Self::En,
            other => other,
        }
    }
}

/// Core localized string set for UI labels and summaries.
#[derive(Debug, Clone, Copy)]
pub struct Strings {
    pub library: &'static str,
    pub search: &'static str,
    pub settings: &'static str,
    pub favourites: &'static str,
    pub original_preset: &'static str,
    pub playlists: &'static str,
    pub tracks: &'static str,
    pub following: &'static str,
    pub play: &'static str,
    pub pause: &'static str,
    pub feedback: &'static str,
}

impl Strings {
    /// Returns localized strings for the given language.
    pub fn for_language(lang: Language) -> &'static Self {
        match lang.resolve() {
            Language::Fr => &FR_STRINGS,
            Language::Ar => &AR_STRINGS,
            Language::En | Language::System => &EN_STRINGS,
        }
    }
}

const EN_STRINGS: Strings = Strings {
    library: "Library",
    search: "Search",
    settings: "Settings",
    favourites: "Favourites",
    original_preset: "Original",
    playlists: "Playlists",
    tracks: "Tracks",
    following: "Following",
    play: "Play",
    pause: "Pause",
    feedback: "Feedback",
};

const FR_STRINGS: Strings = Strings {
    library: "Bibliothèque",
    search: "Rechercher",
    settings: "Paramètres",
    favourites: "Favoris",
    original_preset: "Original",
    playlists: "Playlists",
    tracks: "Titres",
    following: "Abonnements",
    play: "Lire",
    pause: "Pause",
    feedback: "Retours",
};

const AR_STRINGS: Strings = Strings {
    library: "المكتبة",
    search: "بحث",
    settings: "الإعدادات",
    favourites: "المفضلة",
    original_preset: "الأصلي",
    playlists: "قوائم التشغيل",
    tracks: "المقاطع",
    following: "المتابَعون",
    play: "تشغيل",
    pause: "إيقاف مؤقت",
    feedback: "التواصل والدعم",
};
