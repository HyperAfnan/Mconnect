package dev.desx.notifications

import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import dev.desx.DesxApp
import dev.desx.model.NotificationPostPayload
import dev.desx.model.NotificationRemovePayload

class DeckNotificationListenerService : NotificationListenerService() {

    private lateinit var filterManager: NotificationFilterManager

    override fun onCreate() {
        super.onCreate()
        filterManager = NotificationFilterManager.getInstance(this)
        activeServiceInstance = this
        Log.i(TAG, "DeckNotificationListenerService created")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::filterManager.isInitialized) {
            filterManager.clearForwardedKeys()
        }
        if (activeServiceInstance === this) {
            activeServiceInstance = null
        }
        Log.i(TAG, "DeckNotificationListenerService destroyed")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeServiceInstance = this
        Log.i(TAG, "DeckNotificationListenerService connected to Android notification system")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (::filterManager.isInitialized) {
            filterManager.clearForwardedKeys()
        }
        if (activeServiceInstance === this) {
            activeServiceInstance = null
        }
        Log.i(TAG, "DeckNotificationListenerService disconnected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return

        if (!filterManager.shouldForward(sbn)) {
            return
        }

        try {
            val appInfo = packageManager.getApplicationInfo(sbn.packageName, 0)
            val appName = packageManager.getApplicationLabel(appInfo).toString()
            val extras = sbn.notification.extras

            val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            val rawSubText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

            val rawBody = if (!bigText.isNullOrBlank()) bigText else text
            val content = NotificationFilterManager.redactContent(
                privacyMode = filterManager.privacyMode.value,
                title = rawTitle,
                body = rawBody,
                subtext = rawSubText
            )

            val payload = NotificationPostPayload(
                key = sbn.key,
                packageName = sbn.packageName,
                appName = appName,
                title = content.title,
                body = content.body,
                subtext = content.subtext,
                isOngoing = sbn.isOngoing,
                isClearable = sbn.isClearable,
                category = sbn.notification.category,
                timestamp = sbn.postTime
            )

            // Forward to active connection and track key so removal only fires when mirrored
            val conn = DesxApp.instance?.session?.connectionManager ?: return
            conn.sendNotificationPost(payload)
            filterManager.markForwarded(sbn.key)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract/forward notification for ${sbn.packageName}", e)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == "dev.desx") return
        if (!filterManager.consumeForwarded(sbn.key)) return

        try {
            val payload = NotificationRemovePayload(key = sbn.key)
            DesxApp.instance?.session?.connectionManager?.sendNotificationRemove(payload)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to forward notification removal for ${sbn.packageName}", e)
        }
    }

    companion object {
        private const val TAG = "DeckNotifService"

        @Volatile
        private var activeServiceInstance: DeckNotificationListenerService? = null

        /**
         * Dismisses a notification on Android given its unique notification key.
         * Returns true if the service is active and the cancel call was dispatched.
         */
        fun cancelNotification(key: String): Boolean {
            val service = activeServiceInstance
            return if (service != null) {
                try {
                    service.cancelNotification(key)
                    Log.i(TAG, "Cancelled notification on phone: $key")
                    true
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to cancel notification: $key", e)
                    false
                }
            } else {
                Log.w(TAG, "Cannot cancel notification ($key): service not bound")
                false
            }
        }

        fun isNotificationAccessGranted(context: Context): Boolean {
            val packages = NotificationManagerCompat.getEnabledListenerPackages(context)
            return packages.contains(context.packageName)
        }
    }
}
