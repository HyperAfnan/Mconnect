package dev.desx.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import dev.desx.DesxApp
import dev.desx.MainActivity
import dev.desx.R
import dev.desx.connection.ConnectionStatus
import dev.desx.session.DeckSession
import dev.desx.widget.DeckActionsWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Foreground anchor for the application-scoped [DeckSession].
 *
 * Owns no audio itself: it keeps the process alive, holds a partial wake lock so
 * the WebSocket and capture loop survive Doze, and extends its foreground type to
 * `microphone` only while capturing.
 */
class DeckService : LifecycleService() {

    companion object {
        private const val TAG = "DeckService"
        private const val CHANNEL_ID = "desx_session"
        private const val NOTIF_ID = 0xDE5

        const val ACTION_START = "dev.desx.action.START"
        const val ACTION_MIC_ON = "dev.desx.action.MIC_ON"
        const val ACTION_MIC_OFF = "dev.desx.action.MIC_OFF"
        const val ACTION_CAMERA_ON = "dev.desx.action.CAMERA_ON"
        const val ACTION_CAMERA_OFF = "dev.desx.action.CAMERA_OFF"
        const val ACTION_PROJECTION_GRANT = "dev.desx.action.PROJECTION_GRANT"
        const val ACTION_PROJECTION_STOP = "dev.desx.action.PROJECTION_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        const val ACTION_TOGGLE_CLIPBOARD = "dev.desx.action.TOGGLE_CLIPBOARD"
        const val ACTION_PUSH_CLIPBOARD = "dev.desx.action.PUSH_CLIPBOARD"
        const val ACTION_DISCONNECT = "dev.desx.action.DISCONNECT"

        fun grantProjection(context: Context, resultCode: Int, data: Intent) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, DeckService::class.java).apply {
                        action = ACTION_PROJECTION_GRANT
                        putExtra(EXTRA_RESULT_CODE, resultCode)
                        putExtra(EXTRA_PROJECTION_DATA, data)
                    }
                )
            }.onFailure { Log.w(TAG, "Projection service start refused", it) }
        }

        fun stopProjection(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, DeckService::class.java).setAction(ACTION_PROJECTION_STOP)
                )
            }.onFailure { Log.w(TAG, "Projection stop refused", it) }
        }

        fun createChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_session),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notification_channel_session_desc)
                setShowBadge(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }

        fun ensureStarted(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DeckService::class.java).setAction(ACTION_START)
            )
        }

        fun setMic(context: Context, enabled: Boolean) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, DeckService::class.java)
                        .setAction(if (enabled) ACTION_MIC_ON else ACTION_MIC_OFF)
                )
            }.onFailure { Log.w(TAG, "Mic service start refused", it) }
        }

        fun setCamera(context: Context, enabled: Boolean) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, DeckService::class.java)
                        .setAction(if (enabled) ACTION_CAMERA_ON else ACTION_CAMERA_OFF)
                )
            }.onFailure { Log.w(TAG, "Camera service start refused", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DeckService::class.java))
        }
    }

    private lateinit var session: DeckSession
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastForegroundType: Int? = null
    private var lastNotificationSnapshot: NotificationSnapshot? = null

    private data class NotificationSnapshot(
        val status: ConnectionStatus,
        val host: String?,
        val mic: Boolean,
        val cam: Boolean,
        val clipSync: Boolean,
        val projection: Boolean
    )

    private fun launchMainActivityForWidget(widgetAction: String) {
        runCatching {
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(DeckActionsWidgetProvider.EXTRA_WIDGET_ACTION, widgetAction)
            }
            startActivity(intent)
        }.onFailure { Log.w(TAG, "Failed to launch MainActivity fallback for $widgetAction", it) }
    }

    override fun onCreate() {
        super.onCreate()
        session = (application as DesxApp).session
        acquireWakeLock()
        observeSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_MIC_ON -> {
                val camActive = session.isCameraLive.value
                if (!promoteForeground(mic = true, cam = camActive)) {
                    Log.w(TAG, "OS refused microphone foreground type; falling back to MainActivity")
                    session.forceStopMic()
                    launchMainActivityForWidget(DeckActionsWidgetProvider.ACTIVITY_ACTION_MIC_ON)
                    return START_NOT_STICKY
                }
                session.startMic { ok, _ ->
                    if (!ok) {
                        serviceScope.launch { promoteForeground(mic = false, cam = session.isCameraLive.value) }
                    }
                }
            }

            ACTION_MIC_OFF -> {
                session.applyMicOff()
                promoteForeground(mic = false, cam = session.isCameraLive.value)
            }

            ACTION_CAMERA_ON -> {
                val micActive = session.isMicLive.value
                if (!promoteForeground(mic = micActive, cam = true)) {
                    Log.w(TAG, "OS refused camera foreground type; falling back to MainActivity")
                    launchMainActivityForWidget(DeckActionsWidgetProvider.ACTIVITY_ACTION_CAMERA_ON)
                    return START_NOT_STICKY
                }
                session.connectionManager.startCamera(this) { ok, _ ->
                    if (!ok) {
                        serviceScope.launch {
                            promoteForeground(mic = session.isMicLive.value, cam = false)
                        }
                    }
                }
            }

            ACTION_CAMERA_OFF -> {
                session.connectionManager.stopCamera()
                promoteForeground(mic = session.isMicLive.value, cam = false)
            }

            ACTION_PROJECTION_GRANT -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, android.app.Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }
                if (data != null) {
                    val promoted = promoteForeground(
                        mic = session.isMicLive.value,
                        cam = session.isCameraLive.value,
                        projection = true
                    )
                    if (promoted) {
                        val attached = session.connectionManager.attachMediaProjection(resultCode, data)
                        if (!attached) {
                            promoteForeground(
                                mic = session.isMicLive.value,
                                cam = session.isCameraLive.value,
                                projection = false
                            )
                        }
                    }
                }
            }

            ACTION_PROJECTION_STOP -> {
                session.connectionManager.releaseMediaProjection()
                promoteForeground(
                    mic = session.isMicLive.value,
                    cam = session.isCameraLive.value,
                    projection = false
                )
            }

            ACTION_TOGGLE_CLIPBOARD -> {
                session.clipboardSyncManager.toggleSync()
                promoteForeground(mic = session.isMicLive.value, cam = session.isCameraLive.value)
                return START_NOT_STICKY
            }

            ACTION_PUSH_CLIPBOARD -> {
                session.clipboardSyncManager.readAndSendCurrentClipboard()
                return START_NOT_STICKY
            }

            ACTION_DISCONNECT -> {
                session.disconnect()
                stopSelf()
                return START_NOT_STICKY
            }

            null -> {
                promoteForeground(mic = session.isMicLive.value, cam = session.isCameraLive.value)
                serviceScope.launch {
                    if (!session.connectionManager.isUserDisconnected &&
                        session.pairingManager.awaitLoaded().pairedDecks.isNotEmpty()
                    ) {
                        session.autoConnectCoordinator.attemptDirectReconnect(graceDelayMs = 0L)
                    }
                }
            }

            else -> promoteForeground(mic = session.isMicLive.value, cam = session.isCameraLive.value)
        }
        return if (session.connectionManager.isUserDisconnected ||
            (session.pairingManager.isLoaded.value && session.pairingManager.getPairedDecks().isEmpty())
        ) {
            START_NOT_STICKY
        } else {
            START_STICKY
        }
    }

    private data class SessionState(
        val status: ConnectionStatus,
        val host: String?,
        val mic: Boolean,
        val cam: Boolean,
        val clipSync: Boolean
    )

    private fun observeSession() {
        serviceScope.launch {
            combine(
                session.connectionManager.status,
                session.connectionManager.connectedHost,
                session.isMicLive,
                session.isCameraLive,
                session.isClipboardSyncLive
            ) { status, host, mic, cam, clip -> SessionState(status, host, mic, cam, clip) }
                .distinctUntilChanged()
                .collect { state ->
                    val proj = session.connectionManager.isProjectionActive.value
                    promoteForeground(state.mic, state.cam, proj)
                    val shouldStop = state.status == ConnectionStatus.DISCONNECTED &&
                        !state.mic &&
                        !state.cam &&
                        !proj &&
                        (session.connectionManager.isUserDisconnected ||
                            (session.pairingManager.isLoaded.value &&
                                session.pairingManager.getPairedDecks().isEmpty()))
                    if (shouldStop) {
                        stopSelf()
                    }
                }
        }
    }

    /** Returns false when the OS refuses to add the requested foreground service types. */
    private fun promoteForeground(mic: Boolean, cam: Boolean = false, projection: Boolean = false): Boolean {
        val status = session.connectionManager.status.value
        val host = session.connectionManager.connectedHost.value
        val clipSync = session.isClipboardSyncLive.value
        val snapshot = NotificationSnapshot(status, host, mic, cam, clipSync, projection)
        val notification = buildNotification(mic, cam)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            if (lastForegroundType == null) {
                startForeground(NOTIF_ID, notification)
                lastForegroundType = 0
                lastNotificationSnapshot = snapshot
            } else if (lastNotificationSnapshot != snapshot) {
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIF_ID, notification)
                lastNotificationSnapshot = snapshot
            }
            return true
        }

        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (mic) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (cam) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
        }
        if (projection) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }

        // Skip redundant startForeground re-promotions when FGS type has not changed.
        if (lastForegroundType == type) {
            if (lastNotificationSnapshot != snapshot) {
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIF_ID, notification)
                lastNotificationSnapshot = snapshot
            }
            return true
        }

        return try {
            startForeground(NOTIF_ID, notification, type)
            lastForegroundType = type
            lastNotificationSnapshot = snapshot
            true
        } catch (e: Exception) {
            Log.w(TAG, "startForeground(mic/camera/projection) rejected", e)
            runCatching {
                startForeground(
                    NOTIF_ID,
                    buildNotification(false, false),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
                lastForegroundType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                lastNotificationSnapshot = NotificationSnapshot(status, host, mic = false, cam = false, clipSync = clipSync, projection = false)
            }.onFailure {
                lastForegroundType = null
                lastNotificationSnapshot = null
            }
            false
        }
    }

    private fun buildNotification(mic: Boolean, cam: Boolean = false): Notification {
        val status = session.connectionManager.status.value
        val host = session.connectionManager.connectedHost.value ?: getString(R.string.app_name)

        val text = when {
            cam && mic -> "Virtual Camera & Microphone streaming to $host"
            cam -> "Virtual Camera streaming to $host"
            mic -> getString(R.string.notification_mic_streaming, host)
            status == ConnectionStatus.CONNECTED -> getString(R.string.notification_connected, host)
            status == ConnectionStatus.CONNECTING || status == ConnectionStatus.RECONNECTING ->
                getString(R.string.notification_reconnecting)
            else -> getString(R.string.notification_disconnected)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, DeckService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val clipToggleIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, DeckService::class.java).setAction(ACTION_TOGGLE_CLIPBOARD),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val isClipOn = session.isClipboardSyncLive.value
        val clipActionLabel = if (isClipOn) getString(R.string.notification_clip_toggle_on) else getString(R.string.notification_clip_toggle_off)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_desx_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, clipActionLabel, clipToggleIntent)
            .addAction(0, getString(R.string.notification_disconnect), disconnectIntent)
            .build()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "desx:deck")
            .apply {
                setReferenceCounted(false)
                acquire()
            }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        session.forceStopMic()
        session.forceStopCamera()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        lastForegroundType = null
        lastNotificationSnapshot = null
        serviceScope.cancel()
        session.forceStopMic()
        session.forceStopCamera()
        releaseWakeLock()
        super.onDestroy()
    }
}
