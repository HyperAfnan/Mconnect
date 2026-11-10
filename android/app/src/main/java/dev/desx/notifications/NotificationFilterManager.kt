package dev.desx.notifications

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages notification filtering rules, per-app blocklists, and anti-flood debouncing.
 * Persists preferences across app sessions in SharedPreferences.
 */
class NotificationFilterManager(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _masterEnabled = MutableStateFlow(prefs.getBoolean(KEY_MASTER_ENABLED, true))
    val masterEnabled: StateFlow<Boolean> = _masterEnabled.asStateFlow()

    private val _ignoreOngoing = MutableStateFlow(prefs.getBoolean(KEY_IGNORE_ONGOING, true))
    val ignoreOngoing: StateFlow<Boolean> = _ignoreOngoing.asStateFlow()

    private val _privacyMode = MutableStateFlow(prefs.getBoolean(KEY_PRIVACY_MODE, false))
    val privacyMode: StateFlow<Boolean> = _privacyMode.asStateFlow()

    private val _blockedPackages = MutableStateFlow<Set<String>>(
        prefs.getStringSet(KEY_BLOCKED_PACKAGES, emptySet()) ?: emptySet()
    )
    val blockedPackages: StateFlow<Set<String>> = _blockedPackages.asStateFlow()

    // Key -> last forwarded monotonic timestamp in milliseconds
    private val debounceCache = ConcurrentHashMap<String, Long>()

    /**
     * Determines whether an incoming StatusBarNotification satisfies all filtering criteria.
     */
    fun shouldForward(sbn: StatusBarNotification): Boolean {
        // 1. Master toggle check
        if (!_masterEnabled.value) return false

        // 2. Strict loopback prevention: never sync notifications originating from MConnect itself
        if (sbn.packageName == "dev.desx") return false

        // 3. Ongoing/sticky foreground service filter (e.g. music players, pedometers, VPNs)
        if (_ignoreOngoing.value && sbn.isOngoing) return false

        // 4. Per-app blocklist filter
        if (_blockedPackages.value.contains(sbn.packageName)) return false

        // 5. Anti-flood / debounce rate limiter (drops rapid-fire duplicate key updates under 500ms)
        val now = SystemClock.elapsedRealtime()
        val prev = debounceCache.put(sbn.key, now)
        if (prev != null && (now - prev) < DEBOUNCE_WINDOW_MS) {
            return false
        }

        return true
    }

    fun setMasterEnabled(enabled: Boolean) {
        _masterEnabled.value = enabled
        prefs.edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    }

    fun setIgnoreOngoing(ignore: Boolean) {
        _ignoreOngoing.value = ignore
        prefs.edit().putBoolean(KEY_IGNORE_ONGOING, ignore).apply()
    }

    fun setPrivacyMode(enabled: Boolean) {
        _privacyMode.value = enabled
        prefs.edit().putBoolean(KEY_PRIVACY_MODE, enabled).apply()
    }

    fun blockPackage(packageName: String) {
        val updated = _blockedPackages.value.toMutableSet().apply { add(packageName) }
        _blockedPackages.value = updated
        prefs.edit().putStringSet(KEY_BLOCKED_PACKAGES, updated).apply()
    }

    fun unblockPackage(packageName: String) {
        val updated = _blockedPackages.value.toMutableSet().apply { remove(packageName) }
        _blockedPackages.value = updated
        prefs.edit().putStringSet(KEY_BLOCKED_PACKAGES, updated).apply()
    }

    fun togglePackage(packageName: String) {
        if (isPackageBlocked(packageName)) {
            unblockPackage(packageName)
        } else {
            blockPackage(packageName)
        }
    }

    fun isPackageBlocked(packageName: String): Boolean {
        return _blockedPackages.value.contains(packageName)
    }

    fun blockAll(packages: Collection<String>) {
        val updated = _blockedPackages.value.toMutableSet().apply { addAll(packages) }
        _blockedPackages.value = updated
        prefs.edit().putStringSet(KEY_BLOCKED_PACKAGES, updated).apply()
    }

    fun allowAll() {
        _blockedPackages.value = emptySet()
        prefs.edit().putStringSet(KEY_BLOCKED_PACKAGES, emptySet()).apply()
    }

    companion object {
        private const val PREFS_NAME = "desx_notification_prefs"
        private const val KEY_MASTER_ENABLED = "notif_master_enabled"
        private const val KEY_IGNORE_ONGOING = "notif_ignore_ongoing"
        private const val KEY_PRIVACY_MODE = "notif_privacy_mode"
        private const val KEY_BLOCKED_PACKAGES = "notif_blocked_packages"
        private const val DEBOUNCE_WINDOW_MS = 500L

        @Volatile
        private var instance: NotificationFilterManager? = null

        fun getInstance(context: Context): NotificationFilterManager {
            return instance ?: synchronized(this) {
                instance ?: NotificationFilterManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
