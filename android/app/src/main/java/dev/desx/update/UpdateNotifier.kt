package dev.desx.update

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.desx.MainActivity
import dev.desx.R

/**
 * Update notification channel + builders. Notifications deep-link into
 * [MainActivity] with [EXTRA_OPEN_UPDATES] or [EXTRA_INSTALL_UPDATE].
 */
object UpdateNotifier {

    const val CHANNEL_ID = "desx_updates"
    private const val NOTIF_ID = 0xDE6
    const val EXTRA_OPEN_UPDATES = "dev.desx.extra.OPEN_UPDATES"
    const val EXTRA_INSTALL_UPDATE = "dev.desx.extra.INSTALL_UPDATE"
    private const val MAX_BIG_TEXT_CHARS = 1000
    private const val REQUEST_CODE_OPEN = 0x1001
    private const val REQUEST_CODE_INSTALL = 0x1002
    private const val REQUEST_CODE_READY = 0x1003

    fun createChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.update_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.update_channel_desc)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission")
    fun notifyUpdateAvailable(context: Context, info: UpdateInfo): Boolean {
        if (!notificationsAllowed(context)) return false
        val actionText = context.getString(R.string.update_notification_action)
        val title = context.getString(R.string.update_notification_title, info.versionName)
        val text = firstNotesLine(info) ?: context.getString(R.string.update_notification_text, info.versionName)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_desx_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notesSummary(info)))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent(context, info, EXTRA_OPEN_UPDATES, REQUEST_CODE_OPEN))
            .addAction(0, actionText, contentIntent(context, info, EXTRA_INSTALL_UPDATE, REQUEST_CODE_INSTALL))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIF_ID, builder.build())
        }.isSuccess
    }

    @SuppressLint("MissingPermission")
    fun notifyInstallReady(context: Context, info: UpdateInfo): Boolean {
        if (!notificationsAllowed(context)) return false
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_desx_notification)
            .setContentTitle(context.getString(R.string.update_ready_title))
            .setContentText(context.getString(R.string.update_ready_text, info.versionName))
            .setAutoCancel(true)
            .setContentIntent(contentIntent(context, info, EXTRA_INSTALL_UPDATE, REQUEST_CODE_READY))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIF_ID, builder.build())
        }.isSuccess
    }

    fun cancel(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIF_ID) }
    }

    fun notificationsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun contentIntent(
        context: Context,
        info: UpdateInfo,
        extraKey: String,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(extraKey, true)
            putExtra("update_version", info.versionName)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun firstNotesLine(info: UpdateInfo): String? =
        info.notes.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.takeIf { it != info.versionName }

    private fun notesSummary(info: UpdateInfo): String {
        val notes = info.notes.trim()
        if (notes.isEmpty()) return info.title
        return if (notes.length > MAX_BIG_TEXT_CHARS) {
            notes.take(MAX_BIG_TEXT_CHARS).trimEnd() + "…"
        } else {
            notes
        }
    }
}
