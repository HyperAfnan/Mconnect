package dev.desx.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ThemeState(
    val preset: ColorPreset = ColorPreset.LAVENDER,
    val useWallpaperColors: Boolean = false
)

/**
 * Persists the user-selected color preset and Material You wallpaper color toggle.
 */
class ThemePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<ThemeState> = _state.asStateFlow()

    private fun load(): ThemeState = ThemeState(
        preset = ColorPreset.fromName(prefs.getString(KEY_PRESET, ColorPreset.LAVENDER.name)),
        useWallpaperColors = prefs.getBoolean(KEY_WALLPAPER_COLORS, false)
    )

    fun selectPreset(preset: ColorPreset) {
        prefs.edit()
            .putString(KEY_PRESET, preset.name)
            .putBoolean(KEY_WALLPAPER_COLORS, false)
            .apply()
        _state.value = _state.value.copy(preset = preset, useWallpaperColors = false)
    }

    fun setUseWallpaperColors(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WALLPAPER_COLORS, enabled).apply()
        _state.value = _state.value.copy(useWallpaperColors = enabled)
    }

    companion object {
        private const val PREFS_NAME = "desx_theme_prefs"
        private const val KEY_PRESET = "preset"
        private const val KEY_WALLPAPER_COLORS = "use_wallpaper_colors"
    }
}
