package dev.desx.adb

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages Android Wireless Debugging (`Settings.Global.adb_wifi_enabled`) using the
 * one-time granted `WRITE_SECURE_SETTINGS` permission.
 */
class WirelessAdbManager(private val context: Context) {

    private val appContext = context.applicationContext

    private val _hasPermission = MutableStateFlow(checkPermission())
    val hasPermission: StateFlow<Boolean> = _hasPermission.asStateFlow()

    private val _isEnabledOnDevice = MutableStateFlow(readAdbWifiEnabled())
    val isEnabledOnDevice: StateFlow<Boolean> = _isEnabledOnDevice.asStateFlow()

    private val _isPermissionMonitoringDisabled = MutableStateFlow(readPermissionMonitoringDisabled())
    val isPermissionMonitoringDisabled: StateFlow<Boolean?> = _isPermissionMonitoringDisabled.asStateFlow()

    private fun readPermissionMonitoringDisabled(): Boolean? {
        val raw = runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java, String::class.java)
            method.invoke(null, PROP_PERMISSION_ENABLE, "") as? String
        }.getOrNull()
        return parsePermissionMonitoringDisabled(raw)
    }

    private fun checkPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun readGlobalFlag(key: String): Boolean {
        return runCatching {
            Settings.Global.getInt(appContext.contentResolver, key, 0) == 1
        }.getOrDefault(false)
    }

    private fun writeGlobalFlag(key: String, enabled: Boolean): Result<Boolean> {
        if (!hasWriteSecureSettings()) {
            return Result.failure(
                SecurityException("WRITE_SECURE_SETTINGS permission is not granted")
            )
        }
        return runCatching {
            val wrote = Settings.Global.putInt(
                appContext.contentResolver,
                key,
                if (enabled) 1 else 0
            )
            if (!wrote) {
                throw IllegalStateException("System rejected updating $key")
            }
            val observed = readGlobalFlag(key)
            Log.i(TAG, "Updated $key=$enabled (observed=$observed)")
            observed
        }.onFailure { err ->
            Log.w(TAG, "Failed to update $key=$enabled", err)
            refreshState()
        }
    }

    private fun readAdbWifiEnabled(): Boolean = readGlobalFlag(SETTING_ADB_WIFI_ENABLED)

    fun hasWriteSecureSettings(): Boolean {
        val granted = checkPermission()
        _hasPermission.value = granted
        return granted
    }

    fun isWirelessDebuggingEnabled(): Boolean {
        val enabled = readAdbWifiEnabled()
        _isEnabledOnDevice.value = enabled
        return enabled
    }

    fun isDeveloperOptionsEnabled(): Boolean = readGlobalFlag(SETTING_DEVELOPMENT_ENABLED)

    fun isUsbDebuggingEnabled(): Boolean = readGlobalFlag(SETTING_ADB_ENABLED)

    fun refreshState() {
        _hasPermission.value = checkPermission()
        _isEnabledOnDevice.value = readAdbWifiEnabled()
        _isPermissionMonitoringDisabled.value = readPermissionMonitoringDisabled()
    }

    fun setWirelessDebuggingEnabled(enabled: Boolean): Result<Unit> {
        return writeGlobalFlag(SETTING_ADB_WIFI_ENABLED, enabled).map { observed ->
            _isEnabledOnDevice.value = observed
        }
    }

    fun setDeveloperOptionsEnabled(enabled: Boolean): Result<Unit> {
        return writeGlobalFlag(SETTING_DEVELOPMENT_ENABLED, enabled).map { }
    }

    fun setUsbDebuggingEnabled(enabled: Boolean): Result<Unit> {
        return writeGlobalFlag(SETTING_ADB_ENABLED, enabled).map { }
    }

    fun openDeveloperOptions() {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallbackIntent = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(devIntent) }
            .onFailure {
                runCatching { appContext.startActivity(fallbackIntent) }
                    .onFailure { err -> Log.w(TAG, "Failed to open settings", err) }
            }
    }

    companion object {
        private const val TAG = "WirelessAdbManager"
        const val SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled"
        const val SETTING_DEVELOPMENT_ENABLED = "development_settings_enabled"
        const val SETTING_ADB_ENABLED = "adb_enabled"
        const val PROP_PERMISSION_ENABLE = "persist.sys.permission.enable"
        const val GRANT_PERMISSION_COMMAND =
            "adb shell pm grant dev.desx android.permission.WRITE_SECURE_SETTINGS"

        /**
         * Parses Realme/OPPO/OnePlus `persist.sys.permission.enable`.
         * Returns `true` when monitoring is disabled (`"false"`), `false` when still enabled
         * (`"true"`), or `null` when unset or unreadable.
         */
        internal fun parsePermissionMonitoringDisabled(raw: String?): Boolean? {
            return when (raw?.trim()?.lowercase()) {
                "false", "0" -> true
                "true", "1" -> false
                else -> null
            }
        }
    }
}
