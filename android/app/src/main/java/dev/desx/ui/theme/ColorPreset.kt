package dev.desx.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

private fun presetColorScheme(
    primary: Color,
    onPrimary: Color,
    primaryContainer: Color,
    onPrimaryContainer: Color,
    secondary: Color,
    onSecondary: Color,
    secondaryContainer: Color,
    onSecondaryContainer: Color,
    tertiary: Color,
    onTertiary: Color,
    tertiaryContainer: Color,
    onTertiaryContainer: Color
): ColorScheme = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    secondary = secondary,
    onSecondary = onSecondary,
    secondaryContainer = secondaryContainer,
    onSecondaryContainer = onSecondaryContainer,
    tertiary = tertiary,
    onTertiary = onTertiary,
    tertiaryContainer = tertiaryContainer,
    onTertiaryContainer = onTertiaryContainer,
    error = M3Error,
    onError = M3OnError,
    errorContainer = M3OnError,
    onErrorContainer = M3OnErrorContainer,
    background = M3DarkBg,
    onBackground = M3OnDarkBg,
    surface = M3Surface,
    onSurface = M3OnSurface,
    surfaceContainerLowest = M3SurfaceContainerLowest,
    surfaceContainerLow = M3SurfaceContainerLow,
    surfaceContainer = M3SurfaceContainer,
    surfaceContainerHigh = M3SurfaceContainerHigh,
    surfaceContainerHighest = M3SurfaceContainerHighest,
    surfaceVariant = M3SurfaceVariant,
    onSurfaceVariant = M3OnSurfaceVariant,
    outline = M3Outline,
    outlineVariant = M3OutlineVariant,
    inverseSurface = M3InverseSurface,
    inverseOnSurface = M3InverseOnSurface,
    scrim = Color(0xFF000000)
)

internal val M3DarkColorScheme = presetColorScheme(
    primary = M3Primary,
    onPrimary = M3OnAccent,
    primaryContainer = M3PrimaryContainer,
    onPrimaryContainer = M3OnPrimaryContainer,
    secondary = M3Secondary,
    onSecondary = M3OnSecondary,
    secondaryContainer = M3SecondaryContainer,
    onSecondaryContainer = M3OnSecondaryContainer,
    tertiary = M3Tertiary,
    onTertiary = M3OnTertiary,
    tertiaryContainer = M3TertiaryContainer,
    onTertiaryContainer = M3OnTertiaryContainer
)

internal val OceanDarkColorScheme = presetColorScheme(
    primary = Color(0xFF8AD0EC),
    onPrimary = Color(0xFF003640),
    primaryContainer = Color(0xFF124C5E),
    onPrimaryContainer = Color(0xFFBFE9F7),
    secondary = Color(0xFFB4CBD5),
    onSecondary = Color(0xFF1E333C),
    secondaryContainer = Color(0xFF344A54),
    onSecondaryContainer = Color(0xFFD0E7F2),
    tertiary = Color(0xFFC5C0E9),
    onTertiary = Color(0xFF2D2A4C),
    tertiaryContainer = Color(0xFF444166),
    onTertiaryContainer = Color(0xFFE2DFFF)
)

internal val ForestDarkColorScheme = presetColorScheme(
    primary = Color(0xFF9CD49F),
    onPrimary = Color(0xFF0B3A1A),
    primaryContainer = Color(0xFF25502C),
    onPrimaryContainer = Color(0xFFB8F0BC),
    secondary = Color(0xFFB6CCB5),
    onSecondary = Color(0xFF223426),
    secondaryContainer = Color(0xFF384B3A),
    onSecondaryContainer = Color(0xFFD2E8D1),
    tertiary = Color(0xFFAACCD2),
    onTertiary = Color(0xFF0D343A),
    tertiaryContainer = Color(0xFF2A4B51),
    onTertiaryContainer = Color(0xFFC6E8EE)
)

enum class ColorPreset(
    val label: String,
    val colorScheme: ColorScheme
) {
    LAVENDER("Lavender", M3DarkColorScheme),
    OCEAN("Ocean", OceanDarkColorScheme),
    FOREST("Forest", ForestDarkColorScheme);

    val swatch: Color get() = colorScheme.primary

    companion object {
        fun fromName(name: String?): ColorPreset =
            entries.firstOrNull { it.name == name } ?: LAVENDER
    }
}
