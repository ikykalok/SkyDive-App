package com.ikykalok.skydive.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Freefall / SkyDive Warm Stationery Light-Theme Tokens (DESIGN.md).
 * Light Theme ONLY across all Android screens, cards, buttons, and overlays.
 *
 * Optional custom font drop-in:
 * Place `eb_garamond.ttf`, `special_elite.ttf`, and `figtree.ttf` into
 * `app/src/main/res/font/` to swap the system fallbacks seamlessly.
 */
object SkyDiveColors {
    val PaperBg = Color(0xFFECE7DC)          // Primary Canvas
    val PaperSoft = Color(0xFFEFEADF)        // Warm Cream Card
    val PaperElevated = Color(0xFFFAF8F0)    // Elevated Card / Top HUD
    val PanelBg = Color(0xFFE2DCCF)          // Sidebar / Secondary Band
    val SurfaceBand = Color(0xFFDED6C5)      // Recessed Track
    val Ink = Color(0xFF2A2825)              // Primary Ink
    val SoftInk = Color(0xFF6B6458)          // Muted Text
    val CardSoftInk = Color(0xFF5B5449)      // Accessible secondary on cards
    val Hairline = Color(0x242A2825)         // rgba(42,40,37,0.14)
    val CardSubtle = Color(0x0A2A2825)       // rgba(42,40,37,0.04)
    val CardActive = Color(0xFFE2ECE8)       // Active selection fill
    val AccentTeal = Color(0xFF034F46)       // Deep Forest Teal
    val AccentTealHover = Color(0xFF0B6B5E)  // Hover / Active Teal
    val Plum = Color(0xFF5E224A)             // Secondary Plum
    val Amber = Color(0xFFF0AE39)            // Processing / Warning Dot
    val Cream = Color(0xFFFFFFEB)            // Cream highlight
    val Blush = Color(0xFFF4DCE2)             // Soft blush badge
    val ErrorCrimson = Color(0xFF9C241E)     // Stop / Destructive
    val ErrorCoral = Color(0xFFE26A65)       // Error dot / border
    val White = Color(0xFFFFFFFF)
}

object SkyDiveFonts {
    val Wordmark = FontFamily.Serif
    val Heading = FontFamily.Serif
    val Body = FontFamily.SansSerif
    val Mono = FontFamily.Monospace
}

private val SkyDiveLightColorScheme = lightColorScheme(
    primary = SkyDiveColors.AccentTeal,
    onPrimary = SkyDiveColors.White,
    primaryContainer = SkyDiveColors.CardActive,
    onPrimaryContainer = SkyDiveColors.Ink,
    secondary = SkyDiveColors.Plum,
    onSecondary = SkyDiveColors.White,
    secondaryContainer = SkyDiveColors.Blush,
    onSecondaryContainer = SkyDiveColors.Ink,
    tertiary = SkyDiveColors.Amber,
    onTertiary = SkyDiveColors.Ink,
    background = SkyDiveColors.PaperBg,
    onBackground = SkyDiveColors.Ink,
    surface = SkyDiveColors.PaperElevated,
    onSurface = SkyDiveColors.Ink,
    surfaceVariant = SkyDiveColors.PaperSoft,
    onSurfaceVariant = SkyDiveColors.SoftInk,
    outline = SkyDiveColors.Hairline,
    error = SkyDiveColors.ErrorCrimson,
    onError = SkyDiveColors.White
)

private val SkyDiveTypography = Typography(
    displayLarge = TextStyle(fontFamily = SkyDiveFonts.Wordmark, fontWeight = FontWeight.Medium, fontSize = 34.sp, lineHeight = 38.sp, letterSpacing = (-0.5).sp, color = SkyDiveColors.Ink),
    headlineMedium = TextStyle(fontFamily = SkyDiveFonts.Heading, fontWeight = FontWeight.Normal, fontSize = 22.sp, lineHeight = 28.sp, color = SkyDiveColors.Ink),
    titleMedium = TextStyle(fontFamily = SkyDiveFonts.Body, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp, color = SkyDiveColors.Ink),
    bodyMedium = TextStyle(fontFamily = SkyDiveFonts.Body, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, color = SkyDiveColors.Ink),
    bodySmall = TextStyle(fontFamily = SkyDiveFonts.Body, fontWeight = FontWeight.Normal, fontSize = 12.5.sp, lineHeight = 18.sp, color = SkyDiveColors.SoftInk),
    labelLarge = TextStyle(fontFamily = SkyDiveFonts.Body, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontFamily = SkyDiveFonts.Mono, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, color = SkyDiveColors.SoftInk)
)

@Composable
fun SkyDiveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SkyDiveLightColorScheme,
        typography = SkyDiveTypography,
        content = content
    )
}
