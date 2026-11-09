package dev.desx.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val DarkColorScheme = darkColorScheme(
    primary = DeckAccent,
    secondary = DeckAccentHover,
    background = DeckDarkBg,
    surface = DeckSurface,
    surfaceVariant = DeckSurfaceVariant,
    onPrimary = DeckDarkBg,
    onBackground = DeckTextPrimary,
    onSurface = DeckTextPrimary,
    outline = DeckBorder
)

@Composable
fun MConnectTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = Typography,
        content = content
    )
}

@Composable
fun DesxTheme(content: @Composable () -> Unit) = MConnectTheme(content)
