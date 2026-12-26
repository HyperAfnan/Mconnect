package dev.desx.adb

import android.content.Context
import dev.desx.connection.ConnectionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

interface DevSettingsGateway {
    fun hasWriteSecureSettings(): Boolean
    fun isDeveloperOptionsEnabled(): Boolean
    fun setDeveloperOptionsEnabled(enabled: Boolean): Result<Unit>
    fun isUsbDebuggingEnabled(): Boolean
    fun setUsbDebuggingEnabled(enabled: Boolean): Result<Unit>
    fun isWirelessDebuggingEnabled(): Boolean
    fun setWirelessDebuggingEnabled(enabled: Boolean): Result<Unit>
}

interface TempDevModeStore {
    var enabled: Boolean
    var restoreUsbDebugging: Boolean
}

fun interface TempDevModeScheduler {
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
}

class AndroidDevSettingsGateway(
    private val manager: WirelessAdbManager
) : DevSettingsGateway {
    override fun hasWriteSecureSettings(): Boolean = manager.hasWriteSecureSettings()
    override fun isDeveloperOptionsEnabled(): Boolean = manager.isDeveloperOptionsEnabled()
    override fun setDeveloperOptionsEnabled(enabled: Boolean): Result<Unit> =
        manager.setDeveloperOptionsEnabled(enabled)
    override fun isUsbDebuggingEnabled(): Boolean = manager.isUsbDebuggingEnabled()
    override fun setUsbDebuggingEnabled(enabled: Boolean): Result<Unit> =
        manager.setUsbDebuggingEnabled(enabled)
    override fun isWirelessDebuggingEnabled(): Boolean = manager.isWirelessDebuggingEnabled()
    override fun setWirelessDebuggingEnabled(enabled: Boolean): Result<Unit> =
        manager.setWirelessDebuggingEnabled(enabled)
}

class SharedPrefsTempDevModeStore(context: Context) : TempDevModeStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    override var restoreUsbDebugging: Boolean
        get() = prefs.getBoolean(KEY_RESTORE_USB_DEBUGGING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_RESTORE_USB_DEBUGGING, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "desx_temp_dev_mode_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_RESTORE_USB_DEBUGGING = "restore_usb_debugging"
    }
}

/**
 * Keeps Android Developer Options enabled only while connected to the paired desktop
 * (Issue #97). Uses a 30-second grace timer on unexpected disconnects so brief Wi-Fi
 * blips or daemon restarts do not flap ADB.
 *
 * Also remembers whether USB Debugging (`adb_enabled`) was on before disabling
 * Developer Options, because OEM skins such as Samsung One UI 6.1 clear
 * `adb_enabled=0` when `development_settings_enabled=0` and do not auto-restore it.
 */
class TempDevModeController(
    private val gateway: DevSettingsGateway,
    private val store: TempDevModeStore,
    private val scheduler: TempDevModeScheduler,
    private val disconnectDebounceMs: Long = DEFAULT_DISCONNECT_DEBOUNCE_MS,
    private val onWirelessAdbDisabled: (() -> Unit)? = null
) {
    private val lock = Any()
    private var cancelPendingDisable: (() -> Unit)? = null
    private var lastStatus: ConnectionStatus? = null
    private var isConnectedNow: Boolean = false

    private val _isEnabled = MutableStateFlow(store.enabled)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    constructor(
        gateway: DevSettingsGateway,
        store: TempDevModeStore,
        scope: CoroutineScope,
        disconnectDebounceMs: Long = DEFAULT_DISCONNECT_DEBOUNCE_MS,
        onWirelessAdbDisabled: (() -> Unit)? = null
    ) : this(
        gateway = gateway,
        store = store,
        scheduler = TempDevModeScheduler { delayMs, task ->
            val job = scope.launch {
                delay(delayMs)
                task()
            }
            return@TempDevModeScheduler { job.cancel() }
        },
        disconnectDebounceMs = disconnectDebounceMs,
        onWirelessAdbDisabled = onWirelessAdbDisabled
    )

    fun setEnabled(enabled: Boolean, isCurrentlyConnected: Boolean): Result<Unit> {
        if (enabled) {
            if (!gateway.hasWriteSecureSettings()) {
                return Result.failure(
                    SecurityException("WRITE_SECURE_SETTINGS permission is not granted")
                )
            }
            synchronized(lock) {
                cancelPendingLocked()
                store.enabled = true
                _isEnabled.value = true
                isConnectedNow = isCurrentlyConnected
                lastStatus = if (isCurrentlyConnected) ConnectionStatus.CONNECTED else ConnectionStatus.DISCONNECTED
            }
            if (isCurrentlyConnected) {
                enableNow()
            } else {
                disableNow()
            }
            return Result.success(Unit)
        } else {
            synchronized(lock) {
                cancelPendingLocked()
                store.enabled = false
                _isEnabled.value = false
            }
            return Result.success(Unit)
        }
    }

    /**
     * Reconciles Developer Options state on cold start so a crash, force-stop, or
     * reboot while connected does not leave Developer Options stuck enabled.
     * When [deferWhenDisconnected] is true, schedules the 30s grace timer instead
     * of disabling synchronously so an immediate auto-reconnect does not flap ADB.
     */
    fun reconcileInitial(status: ConnectionStatus, deferWhenDisconnected: Boolean = false) {
        val shouldDisableNow: Boolean
        val shouldScheduleDisable: Boolean
        val shouldEnable: Boolean
        synchronized(lock) {
            lastStatus = status
            isConnectedNow = (status == ConnectionStatus.CONNECTED)
            val active = store.enabled && gateway.hasWriteSecureSettings()
            shouldDisableNow = active && status != ConnectionStatus.CONNECTED && !deferWhenDisconnected
            shouldScheduleDisable = active && status != ConnectionStatus.CONNECTED && deferWhenDisconnected
            shouldEnable = active && status == ConnectionStatus.CONNECTED
        }
        when {
            shouldEnable -> enableNow()
            shouldDisableNow -> disableNow()
            shouldScheduleDisable -> scheduleDisable()
        }
    }

    fun onUserDisconnect() {
        val shouldDisable: Boolean
        synchronized(lock) {
            cancelPendingLocked()
            isConnectedNow = false
            lastStatus = ConnectionStatus.DISCONNECTED
            shouldDisable = store.enabled && gateway.hasWriteSecureSettings()
        }
        if (shouldDisable) {
            disableNow()
        }
    }

    fun onConnectionStatusChanged(status: ConnectionStatus, isUserDisconnected: Boolean) {
        val action: Action
        synchronized(lock) {
            val prev = lastStatus
            lastStatus = status
            isConnectedNow = (status == ConnectionStatus.CONNECTED)

            if (!store.enabled || !gateway.hasWriteSecureSettings()) {
                cancelPendingLocked()
                return
            }

            action = when (status) {
                ConnectionStatus.CONNECTED -> {
                    cancelPendingLocked()
                    Action.ENABLE
                }
                ConnectionStatus.CONNECTING,
                ConnectionStatus.AUTHENTICATING -> {
                    Action.NONE
                }
                ConnectionStatus.DISCONNECTED,
                ConnectionStatus.RECONNECTING,
                ConnectionStatus.AUTH_FAILED -> {
                    if (isUserDisconnected) {
                        cancelPendingLocked()
                        Action.DISABLE_NOW
                    } else if (prev == ConnectionStatus.CONNECTED || (prev != status && cancelPendingDisable == null)) {
                        Action.SCHEDULE_DISABLE
                    } else {
                        Action.NONE
                    }
                }
            }
        }

        when (action) {
            Action.ENABLE -> enableNow()
            Action.DISABLE_NOW -> disableNow()
            Action.SCHEDULE_DISABLE -> scheduleDisable()
            Action.NONE -> Unit
        }
    }

    private fun scheduleDisable() {
        synchronized(lock) {
            if (cancelPendingDisable != null || !store.enabled || isConnectedNow) return
            cancelPendingDisable = scheduler.schedule(disconnectDebounceMs) {
                val shouldRun: Boolean
                synchronized(lock) {
                    cancelPendingDisable = null
                    shouldRun = store.enabled && !isConnectedNow && gateway.hasWriteSecureSettings()
                }
                if (shouldRun) {
                    disableNow()
                }
            }
        }
    }

    private fun cancelPendingLocked() {
        cancelPendingDisable?.invoke()
        cancelPendingDisable = null
    }

    private fun enableNow() {
        if (!gateway.isDeveloperOptionsEnabled()) {
            gateway.setDeveloperOptionsEnabled(true)
        }
        if (store.restoreUsbDebugging) {
            val res = gateway.setUsbDebuggingEnabled(true)
            if (res.isSuccess) {
                store.restoreUsbDebugging = false
            }
        }
    }

    private fun disableNow() {
        // Persist intent to restore USB debugging if it is currently active so OEMs
        // that clear adb_enabled on dev=0 (e.g., Samsung One UI) come back cleanly.
        if (gateway.isUsbDebuggingEnabled()) {
            store.restoreUsbDebugging = true
        }
        if (gateway.isWirelessDebuggingEnabled()) {
            gateway.setWirelessDebuggingEnabled(false)
            onWirelessAdbDisabled?.invoke()
        }
        if (gateway.isUsbDebuggingEnabled()) {
            gateway.setUsbDebuggingEnabled(false)
        }
        if (gateway.isDeveloperOptionsEnabled()) {
            gateway.setDeveloperOptionsEnabled(false)
        }
    }

    private enum class Action {
        NONE,
        ENABLE,
        DISABLE_NOW,
        SCHEDULE_DISABLE
    }

    companion object {
        const val DEFAULT_DISCONNECT_DEBOUNCE_MS = 30_000L
    }
}
