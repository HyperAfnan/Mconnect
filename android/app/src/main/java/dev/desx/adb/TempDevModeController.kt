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

    /**
     * Feature-scoped prior-state records (see [TempDevFeatureRecord]). Persisted so a restore
     * survives process death and is reconciled on cold start. The default implementations are
     * in-memory no-ops for test fakes; [SharedPrefsTempDevModeStore] persists them.
     */
    fun readFeatureRecord(feature: String): TempDevFeatureRecord? = null
    fun writeFeatureRecord(feature: String, record: TempDevFeatureRecord?) {}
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

    override fun readFeatureRecord(feature: String): TempDevFeatureRecord? {
        if (!prefs.getBoolean(activeKey(feature), false)) return null
        return TempDevFeatureRecord(
            feature = feature,
            enabledDeveloperOptions = prefs.getBoolean(featureKey(feature, KEY_SUFFIX_ENABLED_DEV), false),
            enabledWirelessDebugging = prefs.getBoolean(featureKey(feature, KEY_SUFFIX_ENABLED_WIFI), false),
            hadDeveloperOptions = prefs.getBoolean(featureKey(feature, KEY_SUFFIX_HAD_DEV), false),
            hadWirelessDebugging = prefs.getBoolean(featureKey(feature, KEY_SUFFIX_HAD_WIFI), false)
        )
    }

    override fun writeFeatureRecord(feature: String, record: TempDevFeatureRecord?) {
        val editor = prefs.edit()
        if (record == null) {
            editor.putBoolean(activeKey(feature), false)
        } else {
            editor.putBoolean(activeKey(feature), true)
                .putBoolean(featureKey(feature, KEY_SUFFIX_ENABLED_DEV), record.enabledDeveloperOptions)
                .putBoolean(featureKey(feature, KEY_SUFFIX_ENABLED_WIFI), record.enabledWirelessDebugging)
                .putBoolean(featureKey(feature, KEY_SUFFIX_HAD_DEV), record.hadDeveloperOptions)
                .putBoolean(featureKey(feature, KEY_SUFFIX_HAD_WIFI), record.hadWirelessDebugging)
        }
        editor.apply()
    }

    private fun activeKey(feature: String): String = "feature_${feature}_active"
    private fun featureKey(feature: String, suffix: String): String = "feature_${feature}_$suffix"

    companion object {
        private const val PREFS_NAME = "desx_temp_dev_mode_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_RESTORE_USB_DEBUGGING = "restore_usb_debugging"
        private const val KEY_SUFFIX_ENABLED_DEV = "enabled_developer_options"
        private const val KEY_SUFFIX_ENABLED_WIFI = "enabled_wireless_debugging"
        private const val KEY_SUFFIX_HAD_DEV = "had_developer_options"
        private const val KEY_SUFFIX_HAD_WIFI = "had_wireless_debugging"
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
        // A persisted feature record means the previous process had screen share / wireless ADB
        // enablement armed; those features do not survive process death, so reconcile them too.
        releaseAllFeatureRecords()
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
        // Explicit disconnect tears down screen share / wireless ADB as well: restore only the
        // settings those features turned on (temp-dev-mode cleanup below handles its own settings).
        releaseAllFeatureRecords()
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

    /**
     * Whether a feature currently has an active persisted enablement record.
     */
    fun hasActiveFeatureRecord(feature: String): Boolean = store.readFeatureRecord(feature) != null

    /**
     * Ensures the Android debugging prerequisites for a feature are enabled, remembering the
     * prior device state in the persisted store so [releaseFeatureDevMode] restores only the
     * settings this feature actually turned on (ACONN-04 / AFEAT-01 / AUI-03).
     *
     * Callers must have obtained explicit user confirmation (or an explicit user request for
     * wireless ADB); this must never be reached from a silent path. Serialized under the
     * controller lock so it cannot interleave with the temp-dev-mode state machine.
     */
    fun ensureFeatureDevMode(
        feature: String,
        enableWirelessDebugging: Boolean = true
    ): Result<TempDevFeatureRecord> {
        if (!gateway.hasWriteSecureSettings()) {
            return Result.failure(
                SecurityException("WRITE_SECURE_SETTINGS permission is not granted")
            )
        }
        synchronized(lock) {
            val existing = store.readFeatureRecord(feature)
            val hadDevOptions = gateway.isDeveloperOptionsEnabled()
            val hadWireless = gateway.isWirelessDebuggingEnabled()
            val record = TempDevFeatureRecord(
                feature = feature,
                enabledDeveloperOptions = !hadDevOptions || existing?.enabledDeveloperOptions == true,
                enabledWirelessDebugging = (enableWirelessDebugging && !hadWireless) ||
                    existing?.enabledWirelessDebugging == true,
                hadDeveloperOptions = existing?.hadDeveloperOptions ?: hadDevOptions,
                hadWirelessDebugging = existing?.hadWirelessDebugging ?: hadWireless
            )
            if (record != existing) {
                // Persist before writing so a crash mid-flight still restores what we changed.
                store.writeFeatureRecord(feature, record)
            }
            var failure: Throwable? = null
            if (!hadDevOptions) {
                gateway.setDeveloperOptionsEnabled(true).onFailure { failure = failure ?: it }
            }
            if (enableWirelessDebugging && !hadWireless) {
                gateway.setWirelessDebuggingEnabled(true).onFailure { failure = failure ?: it }
            }
            // Keep a pending temp-dev-mode grace disable from flipping the settings off while
            // this feature still relies on them.
            if (store.enabled && !isConnectedNow) {
                cancelPendingLocked()
            }
            return if (failure != null) Result.failure(failure) else Result.success(record)
        }
    }

    /**
     * Restores the Android debugging settings a feature enabled (only those it flipped on;
     * settings the user already had on are preserved). Persisted records make this survive
     * process death. Returns true when an active record was found and released.
     */
    fun releaseFeatureDevMode(feature: String): Boolean {
        val released = synchronized(lock) { releaseFeatureLocked(feature) }
        if (released) {
            synchronized(lock) {
                val otherFeatureActive = TempDevFeatures.ALL.any { store.readFeatureRecord(it) != null }
                if (!otherFeatureActive && store.enabled && !isConnectedNow) {
                    // Temp-dev-mode is armed but disconnected; let its grace timer finish cleanup.
                    scheduleDisable()
                }
            }
        }
        return released
    }

    /**
     * Explicit `adb_wifi_enabled` write requested by the user ("Disconnect ADB") or by the
     * paired desktop (`adb_wireless_set_enabled`). Keeps the controller as the single writer
     * for Android ADB settings so feature bookkeeping stays consistent.
     */
    fun setWirelessDebuggingExplicit(enabled: Boolean): Result<Unit> {
        if (!gateway.hasWriteSecureSettings()) {
            return Result.failure(
                SecurityException("WRITE_SECURE_SETTINGS permission is not granted")
            )
        }
        synchronized(lock) {
            return gateway.setWirelessDebuggingEnabled(enabled)
        }
    }

    private fun releaseAllFeatureRecords() {
        synchronized(lock) {
            for (feature in TempDevFeatures.ALL) {
                releaseFeatureLocked(feature)
            }
        }
    }

    /**
     * Caller must hold [lock] (or be reentrant). Hands the restore obligation to another active
     * feature record when one exists, so settings still in use are not disabled underneath it.
     */
    private fun releaseFeatureLocked(feature: String): Boolean {
        val record = store.readFeatureRecord(feature) ?: return false
        store.writeFeatureRecord(feature, null)
        val successor = TempDevFeatures.ALL
            .filter { it != feature }
            .mapNotNull { store.readFeatureRecord(it) }
            .firstOrNull()
        if (successor != null) {
            val merged = successor.copy(
                enabledDeveloperOptions = successor.enabledDeveloperOptions || record.enabledDeveloperOptions,
                enabledWirelessDebugging = successor.enabledWirelessDebugging || record.enabledWirelessDebugging
            )
            if (merged != successor) {
                store.writeFeatureRecord(successor.feature, merged)
            }
        } else {
            restoreFeatureSettingsLocked(record)
        }
        return true
    }

    private fun restoreFeatureSettingsLocked(record: TempDevFeatureRecord) {
        if (record.enabledWirelessDebugging && gateway.isWirelessDebuggingEnabled()) {
            gateway.setWirelessDebuggingEnabled(false)
            onWirelessAdbDisabled?.invoke()
        }
        // An armed temp-dev-mode owns Developer Options: never fight it by disabling a setting
        // it is deliberately keeping on for the connected session.
        if (!store.enabled && record.enabledDeveloperOptions && gateway.isDeveloperOptionsEnabled()) {
            // OEM skins (e.g. Samsung One UI) clear adb_enabled when dev options turn off;
            // remember the user's USB debugging so temp-dev-mode can restore it later.
            if (gateway.isUsbDebuggingEnabled()) {
                store.restoreUsbDebugging = true
            }
            gateway.setDeveloperOptionsEnabled(false)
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
        // A controller-driven disable supersedes any feature-scoped enablement: release those
        // records first so only settings this app turned on are restored.
        synchronized(lock) {
            for (feature in TempDevFeatures.ALL) {
                releaseFeatureLocked(feature)
            }
        }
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
