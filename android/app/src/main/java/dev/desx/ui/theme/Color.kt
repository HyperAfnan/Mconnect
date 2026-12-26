package dev.desx.ui.theme

import androidx.compose.ui.graphics.Color

// =========================================================================
// Material 3 Dark Theme Palette (Canonical Google M3 / Material You)
// Eliminates legacy bluish/cyan cyberpunk tint in favor of refined M3 dark neutrals
// and iconic M3 Purple/Lavender primary tonal values.
// =========================================================================

// M3 Primary Tonal Palette (Purple / Lavender)
val M3Primary = Color(0xFFD0BCFF)
val M3OnPrimary = Color(0xFF381E72)
val M3PrimaryContainer = Color(0xFF4F378B)
val M3OnPrimaryContainer = Color(0xFFEADDFF)

// M3 Secondary Tonal Palette (Purple Grey)
val M3Secondary = Color(0xFFCCC2DC)
val M3OnSecondary = Color(0xFF332D41)
val M3SecondaryContainer = Color(0xFF4A4458)
val M3OnSecondaryContainer = Color(0xFFE8DEF8)

// M3 Tertiary Tonal Palette (Pink / Rose)
val M3Tertiary = Color(0xFFEFB8C8)
val M3OnTertiary = Color(0xFF492532)
val M3TertiaryContainer = Color(0xFF633B48)
val M3OnTertiaryContainer = Color(0xFFFFD8E4)

// M3 Neutral Dark Surfaces & Backgrounds (Zero blue tint; velvety charcoal)
val M3DarkBg = Color(0xFF141218)
val M3OnDarkBg = Color(0xFFE6E0E9)
val M3Surface = Color(0xFF1D1B20)
val M3SurfaceContainerLowest = Color(0xFF0F0D13)
val M3SurfaceContainerLow = Color(0xFF1D1B20)      // s1 — section cards, control cards
val M3SurfaceContainer = Color(0xFF211F26)         // s2 — saved device card, drawer, update banner
val M3SurfaceContainerHigh = Color(0xFF2B2930)     // s3 — idle tiles, rows, top-bar action pill, dialog
val M3SurfaceContainerHighest = Color(0xFF36343B)
val M3OnSurface = Color(0xFFE6E0E9)
val M3SurfaceVariant = Color(0xFF2B2930)
val M3OnSurfaceVariant = Color(0xFFCAC4D0)
val M3Outline = Color(0xFF79747E)
val M3OutlineVariant = Color(0xFF49454F)
val M3InverseSurface = Color(0xFFE6E0E9)
val M3InverseOnSurface = Color(0xFF1D1B20)
val M3OnAccent = Color(0xFF1D1B20)

// M3 Semantic Status Tokens (Soft pastel tones instead of harsh neons)
val M3Success = Color(0xFF81C784)
val M3OnSuccess = Color(0xFF003915)
val M3Warning = Color(0xFFFFB74D)
val M3OnWarning = Color(0xFF452B00)
val M3Error = Color(0xFFF2B8B5)
val M3OnError = Color(0xFF601410)
val M3ErrorContainer = Color(0xFF8C1D18)
val M3OnErrorContainer = Color(0xFFF9DEDC)

// =========================================================================
// MConnect Semantic Mappings (Replaces legacy bluish constants with M3 tokens)
// =========================================================================
val DeckDarkBg = M3DarkBg
val DeckSurface = M3Surface
val DeckSurfaceVariant = M3SurfaceVariant
val DeckAccent = M3Primary
val DeckAccentHover = M3Secondary
val DeckSuccess = M3Success
val DeckWarning = M3Warning
val DeckDanger = M3Error
val DeckTextPrimary = M3OnDarkBg
val DeckTextSecondary = M3OnSurfaceVariant
val DeckBorder = M3Outline
