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

    private fun checkPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun readAdbWifiEnabled(): Boolean {
        return runCatching {
            Settings.Global.getInt(appContext.contentResolver, SETTING_ADB_WIFI_ENABLED, 0) == 1
        }.getOrDefault(false)
    }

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

    fun refreshState() {
        _hasPermission.value = checkPermission()
        _isEnabledOnDevice.value = readAdbWifiEnabled()
    }

    fun setWirelessDebuggingEnabled(enabled: Boolean): Result<Unit> {
        if (!hasWriteSecureSettings()) {
            return Result.failure(
                SecurityException("WRITE_SECURE_SETTINGS permission is not granted")
            )
        }
        return runCatching {
            val wrote = Settings.Global.putInt(
                appContext.contentResolver,
                SETTING_ADB_WIFI_ENABLED,
                if (enabled) 1 else 0
            )
            if (!wrote) {
                throw IllegalStateException("System rejected updating adb_wifi_enabled")
            }
            _isEnabledOnDevice.value = readAdbWifiEnabled()
            Log.i(TAG, "Updated adb_wifi_enabled=$enabled (observed=${_isEnabledOnDevice.value})")
            Unit
        }.onFailure { err ->
            Log.w(TAG, "Failed to update adb_wifi_enabled=$enabled", err)
            refreshState()
        }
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
        const val GRANT_PERMISSION_COMMAND =
            "adb shell pm grant dev.desx android.permission.WRITE_SECURE_SETTINGS"
    }
}
