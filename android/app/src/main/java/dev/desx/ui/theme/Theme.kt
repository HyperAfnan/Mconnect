package dev.desx.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val M3DarkColorScheme = darkColorScheme(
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
    onTertiaryContainer = M3OnTertiaryContainer,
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

@Composable
fun MConnectTheme(
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context)
    } else {
        M3DarkColorScheme
    }

    CompositionLocalProvider(
        LocalExtendedColorScheme provides DarkExtendedColorScheme
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}

@Composable
fun DesxTheme(
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) = MConnectTheme(dynamicColor = dynamicColor, content = content)
