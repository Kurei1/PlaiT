//! Core domain models, events, errors, localization, settings, and backup schema for PlaiT PC.

pub mod backup;
pub mod error;
pub mod event;
pub mod i18n;
pub mod model;
pub mod settings;

/// Application display name.
pub const APP_NAME: &str = "PlaiT";

pub use backup::{BACKUP_FORMAT, BACKUP_VERSION};

#[cfg(test)]
mod tests {
    use crate::i18n::Language;
    use crate::model::TitleNormalizer;

    #[test]
    fn title_normalizer_strips_noise() {
        let a = TitleNormalizer::key("Aimer - Brave Shine (Official Music Video) [4K]");
        let b = TitleNormalizer::key("Aimer - Brave Shine (Lyrics HD)");
        assert_eq!(a, b);
        assert_eq!(a, "aimer brave shine");
    }

    #[test]
    fn arabic_is_rtl() {
        assert!(Language::Ar.is_rtl());
        assert!(!Language::En.is_rtl());
        assert!(!Language::Fr.is_rtl());
    }
}
