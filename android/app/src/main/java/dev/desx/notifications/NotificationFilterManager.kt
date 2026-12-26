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

    // Bounded anti-flood debounce cache (key -> last forwarded monotonic timestamp in ms)
    private val debounceCache = NotificationDebounceCache(
        windowMs = DEBOUNCE_WINDOW_MS,
        maxEntries = MAX_DEBOUNCE_ENTRIES,
        clockMs = { SystemClock.elapsedRealtime() }
    )

    // Tracks keys actually forwarded so redundant notification_remove frames are skipped
    private val forwardedKeys = ForwardedNotificationTracker(MAX_FORWARDED_KEYS)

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
        return debounceCache.shouldAllow(sbn.key)
    }

    fun markForwarded(key: String) {
        forwardedKeys.markForwarded(key)
    }

    fun consumeForwarded(key: String): Boolean {
        return forwardedKeys.consume(key)
    }

    fun clearForwardedKeys() {
        forwardedKeys.clear()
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
        const val DEBOUNCE_WINDOW_MS = 500L
        const val MAX_DEBOUNCE_ENTRIES = 256
        const val MAX_FORWARDED_KEYS = 512

        /**
         * Bounded monotonic debounce cache that prunes expired entries and evicts
         * the oldest key when saturated to prevent unbounded memory growth.
         */
        internal class NotificationDebounceCache(
            private val windowMs: Long = DEBOUNCE_WINDOW_MS,
            private val maxEntries: Int = MAX_DEBOUNCE_ENTRIES,
            private val clockMs: () -> Long
        ) {
            private val entries = ConcurrentHashMap<String, Long>()

            @Synchronized
            fun shouldAllow(key: String): Boolean {
                val now = clockMs()
                val expiryCutoff = now - (windowMs * 2L)

                if (entries.size > maxEntries / 2) {
                    entries.entries.removeIf { it.value < expiryCutoff }
                }

                val prev = entries[key]
                if (prev != null && (now - prev) < windowMs) {
                    return false
                }

                if (!entries.containsKey(key) && entries.size >= maxEntries) {
                    val oldest = entries.entries.minByOrNull { it.value }?.key
                    if (oldest != null) {
                        entries.remove(oldest)
                    }
                }

                entries[key] = now
                return true
            }

            fun size(): Int = entries.size
        }

        /**
         * Bounded set of forwarded notification keys so removals are sent only
         * for notifications that were actually mirrored to the desktop.
         */
        internal class ForwardedNotificationTracker(
            private val maxEntries: Int = MAX_FORWARDED_KEYS
        ) {
            private val keys = LinkedHashMap<String, Boolean>(64, 0.75f, true)

            @Synchronized
            fun markForwarded(key: String) {
                keys[key] = true
                while (keys.size > maxEntries) {
                    val it = keys.entries.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
            }

            @Synchronized
            fun consume(key: String): Boolean {
                return keys.remove(key) != null
            }

            @Synchronized
            fun clear() {
                keys.clear()
            }

            @Synchronized
            fun size(): Int = keys.size
        }

        internal data class RedactedNotificationContent(
            val title: String,
            val body: String,
            val subtext: String?
        )

        internal fun redactContent(
            privacyMode: Boolean,
            title: String,
            body: String,
            subtext: String?
        ): RedactedNotificationContent {
            return if (privacyMode) {
                RedactedNotificationContent(
                    title = "",
                    body = "New notification",
                    subtext = null
                )
            } else {
                RedactedNotificationContent(
                    title = title,
                    body = body,
                    subtext = subtext
                )
            }
        }

        @Volatile
        private var instance: NotificationFilterManager? = null

        fun getInstance(context: Context): NotificationFilterManager {
            return instance ?: synchronized(this) {
                instance ?: NotificationFilterManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
