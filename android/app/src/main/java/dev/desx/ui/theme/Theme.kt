package dev.desx.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext

internal fun shouldUseDynamicColor(dynamicColor: Boolean, sdkInt: Int): Boolean =
    dynamicColor && sdkInt >= Build.VERSION_CODES.S

@Composable
fun MConnectTheme(
    colorPreset: ColorPreset = ColorPreset.LAVENDER,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = if (shouldUseDynamicColor(dynamicColor, Build.VERSION.SDK_INT)) {
        dynamicDarkColorScheme(context)
    } else {
        colorPreset.colorScheme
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
    colorPreset: ColorPreset = ColorPreset.LAVENDER,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) = MConnectTheme(
    colorPreset = colorPreset,
    dynamicColor = dynamicColor,
    content = content
)
