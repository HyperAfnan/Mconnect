package dev.desx.screen

import android.content.Context
import dev.desx.model.ScreenShareStartParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ScreenSharePreset(
    val label: String,
    val maxSize: Int,
    val maxFps: Int,
    val bitrateMbps: Int
) {
    SMOOTH("Smooth", 720, 60, 6),
    BALANCED("Balanced", 1280, 60, 8),
    SHARP("Native", 0, 60, 14);

    companion object {
        fun fromName(name: String?): ScreenSharePreset =
            entries.firstOrNull { it.name == name } ?: BALANCED
    }
}

/**
 * Persists user-selected scrcpy quality presets and mode toggles across restarts,
 * shared by both `WirelessAdbCard` and `ScreenShareTileService`.
 */
class ScreenSharePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _params = MutableStateFlow(load())
    val params: StateFlow<ScreenShareStartParams> = _params.asStateFlow()

    private fun load(): ScreenShareStartParams {
        val preset = ScreenSharePreset.fromName(prefs.getString(KEY_PRESET, ScreenSharePreset.BALANCED.name))
        return ScreenShareStartParams(
            maxSize = preset.maxSize,
            maxFps = preset.maxFps,
            videoBitRateMbps = preset.bitrateMbps,
            audio = prefs.getBoolean(KEY_AUDIO, true),
            stayAwake = prefs.getBoolean(KEY_STAY_AWAKE, true),
            turnScreenOff = prefs.getBoolean(KEY_TURN_SCREEN_OFF, false),
            viewOnly = prefs.getBoolean(KEY_VIEW_ONLY, false),
            newDisplay = prefs.getBoolean(KEY_NEW_DISPLAY, false)
        )
    }

    fun currentParams(): ScreenShareStartParams = _params.value

    fun selectPreset(preset: ScreenSharePreset) {
        prefs.edit().putString(KEY_PRESET, preset.name).apply()
        _params.value = _params.value.copy(
            maxSize = preset.maxSize,
            maxFps = preset.maxFps,
            videoBitRateMbps = preset.bitrateMbps
        )
    }

    fun updateFlags(
        audio: Boolean = _params.value.audio,
        stayAwake: Boolean = _params.value.stayAwake,
        turnScreenOff: Boolean = _params.value.turnScreenOff,
        viewOnly: Boolean = _params.value.viewOnly,
        newDisplay: Boolean = _params.value.newDisplay
    ) {
        prefs.edit()
            .putBoolean(KEY_AUDIO, audio)
            .putBoolean(KEY_STAY_AWAKE, stayAwake)
            .putBoolean(KEY_TURN_SCREEN_OFF, turnScreenOff)
            .putBoolean(KEY_VIEW_ONLY, viewOnly)
            .putBoolean(KEY_NEW_DISPLAY, newDisplay)
            .apply()
        _params.value = _params.value.copy(
            audio = audio,
            stayAwake = stayAwake,
            turnScreenOff = turnScreenOff,
            viewOnly = viewOnly,
            newDisplay = newDisplay
        )
    }

    companion object {
        private const val PREFS_NAME = "desx_screen_share_prefs"
        private const val KEY_PRESET = "preset"
        private const val KEY_AUDIO = "audio"
        private const val KEY_STAY_AWAKE = "stay_awake"
        private const val KEY_TURN_SCREEN_OFF = "turn_screen_off"
        private const val KEY_VIEW_ONLY = "view_only"
        private const val KEY_NEW_DISPLAY = "new_display"
    }
}
