package dev.desx.update

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Persisted updater preferences and cached release checkout state.
 */
class UpdatePreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _autoCheck = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CHECK, true))
    val autoCheck: StateFlow<Boolean> = _autoCheck.asStateFlow()

    private val _autoInstall = MutableStateFlow(prefs.getBoolean(KEY_AUTO_INSTALL, false))
    val autoInstall: StateFlow<Boolean> = _autoInstall.asStateFlow()

    private val _updateNotifications = MutableStateFlow(prefs.getBoolean(KEY_UPDATE_NOTIFICATIONS, true))
    val updateNotifications: StateFlow<Boolean> = _updateNotifications.asStateFlow()

    private val _lastCheckedAt = MutableStateFlow(prefs.getLong(KEY_LAST_CHECKED_AT, 0L))
    val lastCheckedAt: StateFlow<Long> = _lastCheckedAt.asStateFlow()

    private val _cachedRelease = MutableStateFlow(readCachedRelease())
    val cachedRelease: StateFlow<UpdateInfo?> = _cachedRelease.asStateFlow()

    fun setAutoCheck(enabled: Boolean) {
        _autoCheck.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_CHECK, enabled).apply()
    }

    fun setAutoInstall(enabled: Boolean) {
        _autoInstall.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_INSTALL, enabled).apply()
    }

    fun setUpdateNotifications(enabled: Boolean) {
        _updateNotifications.value = enabled
        prefs.edit().putBoolean(KEY_UPDATE_NOTIFICATIONS, enabled).apply()
    }

    fun setLastCheckedAt(timestampMs: Long) {
        _lastCheckedAt.value = timestampMs
        prefs.edit().putLong(KEY_LAST_CHECKED_AT, timestampMs).apply()
    }

    fun getLastNotifiedTag(): String? = prefs.getString(KEY_LAST_NOTIFIED_TAG, null)

    fun setLastNotifiedTag(tag: String?) {
        prefs.edit().putString(KEY_LAST_NOTIFIED_TAG, tag).apply()
    }

    fun getCachedRelease(): UpdateInfo? = _cachedRelease.value

    fun setCachedRelease(info: UpdateInfo?) {
        _cachedRelease.value = info
        val encoded = info?.let { runCatching { json.encodeToString(UpdateInfo.serializer(), it) }.getOrNull() }
        prefs.edit().putString(KEY_CACHED_RELEASE, encoded).apply()
    }

    fun getReadyApkPath(): String? = prefs.getString(KEY_READY_APK_PATH, null)

    fun getReadyApkVersion(): String? = prefs.getString(KEY_READY_APK_VERSION, null)

    fun setReadyApk(path: String?, version: String?) {
        prefs.edit()
            .putString(KEY_READY_APK_PATH, path)
            .putString(KEY_READY_APK_VERSION, version)
            .apply()
    }

    private fun readCachedRelease(): UpdateInfo? {
        val encoded = prefs.getString(KEY_CACHED_RELEASE, null) ?: return null
        return runCatching { json.decodeFromString(UpdateInfo.serializer(), encoded) }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "desx_update_prefs"
        private const val KEY_AUTO_CHECK = "auto_check"
        private const val KEY_AUTO_INSTALL = "auto_install"
        private const val KEY_UPDATE_NOTIFICATIONS = "update_notifications"
        private const val KEY_LAST_CHECKED_AT = "last_checked_at"
        private const val KEY_LAST_NOTIFIED_TAG = "last_notified_tag"
        private const val KEY_CACHED_RELEASE = "cached_release"
        private const val KEY_READY_APK_PATH = "ready_apk_path"
        private const val KEY_READY_APK_VERSION = "ready_apk_version"
    }
}
