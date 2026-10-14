package dev.desx.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class DeckTile(
    val id: String,
    val title: String,
    val action: String,
    val iconName: String,
    val colorHex: String = "#00E5FF",
    val position: Int = 0
)

class DeckLayoutManager(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val PREFS_NAME = "desx_layout_prefs"
        private const val KEY_TILES = "deck_tiles"

        fun defaultTiles(): List<DeckTile> = listOf(
            DeckTile(
                id = "vol_up",
                title = "Vol +",
                action = "audio_volume_up",
                iconName = "volume_up",
                colorHex = "#00E5FF",
                position = 0
            ),
            DeckTile(
                id = "vol_down",
                title = "Vol -",
                action = "audio_volume_down",
                iconName = "volume_down",
                colorHex = "#00E5FF",
                position = 1
            ),
            DeckTile(
                id = "mute",
                title = "Mute",
                action = "audio_mute_toggle",
                iconName = "volume_off",
                colorHex = "#FFB300",
                position = 2
            ),
            DeckTile(
                id = "browser",
                title = "Browser",
                action = "app_launch_browser",
                iconName = "language",
                colorHex = "#00E676",
                position = 3
            ),
            DeckTile(
                id = "terminal",
                title = "Terminal",
                action = "app_launch_terminal",
                iconName = "terminal",
                colorHex = "#E040FB",
                position = 4
            ),
            DeckTile(
                id = "lock",
                title = "Lock",
                action = "system_lock",
                iconName = "lock",
                colorHex = "#FF1744",
                position = 5
            )
        )
    }

    fun getTiles(): List<DeckTile> {
        val raw = prefs.getString(KEY_TILES, null) ?: return defaultTiles()
        return try {
            json.decodeFromString<List<DeckTile>>(raw)
        } catch (e: Exception) {
            defaultTiles()
        }
    }

    fun saveTiles(tiles: List<DeckTile>) {
        val raw = json.encodeToString(tiles)
        prefs.edit().putString(KEY_TILES, raw).apply()
    }
}
