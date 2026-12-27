//! Canonical Freefall / SkyDive Unified Light-Theme design tokens (DESIGN.md).
//! Shared across Windows and Linux clients so desktop launchers, status banners,
//! and overlays stay visually aligned with macOS and Android SkyDive.

/// Primary warm paper background (`#ECE7DC`).
pub const PAPER_BG: &str = "#ECE7DC";
/// Warm cream surface (`#EFEADF`).
pub const PAPER_SOFT: &str = "#EFEADF";
/// Elevated paper card / HUD surface (`#FAF8F0`).
pub const PAPER_ELEVATED: &str = "#FAF8F0";
/// Secondary panel / sidebar (`#E2DCCF`).
pub const PANEL_BG: &str = "#E2DCCF";
/// Primary dark ink (`#2A2825`).
pub const INK: &str = "#2A2825";
/// Muted secondary ink (`#6B6458`).
pub const INK_MUTED: &str = "#6B6458";
/// Accessible card secondary ink (`#5B5449`).
pub const INK_CARD_MUTED: &str = "#5B5449";
/// Hairline border CSS value (`rgba(42, 40, 37, 0.14)`).
pub const HAIRLINE: &str = "rgba(42, 40, 37, 0.14)";
/// Primary brand accent — Deep Forest Teal (`#034F46`).
pub const ACCENT_TEAL: &str = "#034F46";
/// Primary accent hover / active (`#0B6B5E`).
pub const ACCENT_TEAL_HOVER: &str = "#0B6B5E";
/// Secondary editorial plum accent (`#5E224A`).
pub const ACCENT_PLUM: &str = "#5E224A";
/// Processing / warning amber (`#F0AE39`).
pub const ACCENT_AMBER: &str = "#F0AE39";
/// Bright cream highlight (`#FFFFEB`).
pub const ACCENT_CREAM: &str = "#FFFFEB";
/// Soft blush highlight (`#F4DCE2`).
pub const ACCENT_BLUSH: &str = "#F4DCE2";
/// Stop / destructive crimson (`#9C241E`).
pub const ERROR_CRIMSON: &str = "#9C241E";
/// Recording / error dot coral (`#E26A65`).
pub const ERROR_CORAL: &str = "#E26A65";

/// Bundled font family names (DESIGN.md).
pub const FONT_WORDMARK: &str = "EB Garamond";
pub const FONT_HEADING: &str = "Special Elite";
pub const FONT_UI: &str = "Figtree";
pub const FONT_MONO: &str = "Courier Prime";

/// Shape radii in dp/pt.
pub const CARD_RADIUS_PT: u32 = 12;
pub const BUTTON_RADIUS_PILL: bool = true;
pub const BORDER_WIDTH_PT: f32 = 1.0;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tokens_match_design_md() {
        assert_eq!(PAPER_BG, "#ECE7DC");
        assert_eq!(PAPER_ELEVATED, "#FAF8F0");
        assert_eq!(INK, "#2A2825");
        assert_eq!(ACCENT_TEAL, "#034F46");
        assert_eq!(ERROR_CRIMSON, "#9C241E");
        assert_eq!(FONT_UI, "Figtree");
    }
}
