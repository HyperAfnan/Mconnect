package dev.desx.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class ExtendedColorScheme(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val info: Color,
    val onInfo: Color,
    val infoContainer: Color,
    val onInfoContainer: Color
)

val DarkExtendedColorScheme = ExtendedColorScheme(
    success = Color(0xFF81C784),
    onSuccess = Color(0xFF003915),
    successContainer = Color(0xFF1B371F),
    onSuccessContainer = Color(0xFFA5D6A7),
    warning = Color(0xFFFFB74D),
    onWarning = Color(0xFF452B00),
    warningContainer = Color(0xFF4A2800),
    onWarningContainer = Color(0xFFFFCC80),
    info = Color(0xFF90CAF9),
    onInfo = Color(0xFF0D47A1),
    infoContainer = Color(0xFF1565C0),
    onInfoContainer = Color(0xFFBBDEFB)
)

val LocalExtendedColorScheme = staticCompositionLocalOf {
    DarkExtendedColorScheme
}

val MaterialTheme.extendedColorScheme: ExtendedColorScheme
    @Composable
    @ReadOnlyComposable
    get() = LocalExtendedColorScheme.current
