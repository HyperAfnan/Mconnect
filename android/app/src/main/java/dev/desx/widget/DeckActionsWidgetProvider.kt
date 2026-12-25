package dev.desx.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import dev.desx.DesxApp
import dev.desx.MainActivity
import dev.desx.R
import dev.desx.connection.ConnectionStatus
import dev.desx.session.DeckSession
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Home screen AppWidget exposing quick toggles for the 5 core MConnect actions:
 * Screen Share, Wireless Debugging, Phone Mic, Mic Recording (VC record), and Virtual Camera.
 *
 * This exported provider handles only standard AppWidget lifecycle broadcasts (`APPWIDGET_UPDATE`,
 * etc.). All privileged toggle actions are bound via immutable explicit PendingIntents targeting
 * the unexported [WidgetActionReceiver]. Mic and Camera attempt headless toggles via `DeckService`,
 * falling back to `MainActivity` only when runtime permissions are missing or the OS refuses FGS
 * promotion.
 */
class DeckActionsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val snapshot = readCurrentSnapshot(context)
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context, snapshot))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
    }

    data class WidgetSnapshot(
        val connected: Boolean = false,
        val hostName: String? = null,
        val screenShareActive: Boolean = false,
        val adbConnected: Boolean = false,
        val micActive: Boolean = false,
        val recordActive: Boolean = false,
        val cameraActive: Boolean = false
    )

    companion object {
        const val ACTION_TOGGLE_SCREEN_SHARE = "dev.desx.widget.TOGGLE_SCREEN_SHARE"
        const val ACTION_TOGGLE_ADB = "dev.desx.widget.TOGGLE_ADB"
        const val ACTION_TOGGLE_MIC = "dev.desx.widget.TOGGLE_MIC"
        const val ACTION_TOGGLE_RECORD = "dev.desx.widget.TOGGLE_RECORD"
        const val ACTION_TOGGLE_CAMERA = "dev.desx.widget.TOGGLE_CAMERA"

        const val EXTRA_WIDGET_ACTION = "dev.desx.widget.EXTRA_ACTION"
        const val ACTIVITY_ACTION_MIC_ON = "mic_on"
        const val ACTIVITY_ACTION_CAMERA_ON = "camera_on"

        private val COLOR_TEXT_IDLE = Color.parseColor("#E6E0E9")
        private val COLOR_TEXT_DIM = Color.parseColor("#938F99")
        private val COLOR_ICON_IDLE = Color.parseColor("#CAC4D0")
        private val COLOR_ICON_DIM = Color.parseColor("#6D6875")
        private val COLOR_SUCCESS = Color.parseColor("#81C784")
        private val COLOR_DANGER = Color.parseColor("#F2B8B5")

        private val mainHandler = Handler(Looper.getMainLooper())

        fun startObserving(context: Context, session: DeckSession) {
            val appContext = context.applicationContext
            session.scope.launch {
                val connectionFlow = combine(
                    session.connectionManager.status,
                    session.connectionManager.connectedHost,
                    session.connectionManager.screenShareState,
                    session.connectionManager.adbWirelessState
                ) { status, host, screenState, adbState ->
                    Quad(
                        status == ConnectionStatus.CONNECTED,
                        host,
                        screenState.active,
                        adbState.connected
                    )
                }
                val captureFlow = combine(
                    session.isMicLive,
                    session.connectionManager.discordState,
                    session.isCameraLive
                ) { mic, discord, cam ->
                    Triple(mic, discord?.isRecording == true, cam)
                }

                combine(connectionFlow, captureFlow) { conn, cap ->
                    WidgetSnapshot(
                        connected = conn.first,
                        hostName = conn.second,
                        screenShareActive = conn.third,
                        adbConnected = conn.fourth,
                        micActive = cap.first,
                        recordActive = cap.second,
                        cameraActive = cap.third
                    )
                }
                    .distinctUntilChanged()
                    .collect { snapshot ->
                        updateAll(appContext, snapshot)
                    }
            }
        }

        private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

        internal fun snapshotFromSession(session: DeckSession): WidgetSnapshot {
            return WidgetSnapshot(
                connected = session.connectionManager.status.value == ConnectionStatus.CONNECTED,
                hostName = session.connectionManager.connectedHost.value,
                screenShareActive = session.connectionManager.screenShareState.value.active,
                adbConnected = session.connectionManager.adbWirelessState.value.connected,
                micActive = session.isMicLive.value,
                recordActive = session.connectionManager.discordState.value?.isRecording == true,
                cameraActive = session.isCameraLive.value
            )
        }

        private fun readCurrentSnapshot(context: Context): WidgetSnapshot {
            val app = context.applicationContext as? DesxApp ?: return WidgetSnapshot()
            return snapshotFromSession(app.session)
        }

        fun updateAll(context: Context, snapshot: WidgetSnapshot) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, DeckActionsWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            val views = buildRemoteViews(context, snapshot)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildRemoteViews(context: Context, snapshot: WidgetSnapshot): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_mconnect_actions)

            views.setImageViewResource(
                R.id.widget_status_dot,
                if (snapshot.connected) R.drawable.bg_widget_dot_online else R.drawable.bg_widget_dot_offline
            )
            views.setTextViewText(
                R.id.widget_subtitle,
                if (snapshot.connected) snapshot.hostName ?: "Connected" else "Offline"
            )
            views.setTextColor(
                R.id.widget_subtitle,
                if (snapshot.connected) COLOR_SUCCESS else COLOR_TEXT_DIM
            )

            // Header opens app normally
            val openAppIntent = PendingIntent.getActivity(
                context,
                100,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_header, openAppIntent)

            // 1. Screen Share (silent broadcast toggle)
            bindTile(
                views = views,
                containerId = R.id.btn_widget_screen_share,
                iconId = R.id.icon_widget_screen_share,
                labelId = R.id.label_widget_screen_share,
                connected = snapshot.connected,
                active = snapshot.screenShareActive,
                danger = false,
                pendingIntent = broadcastPendingIntent(context, 101, ACTION_TOGGLE_SCREEN_SHARE)
            )

            // 2. Wireless Debugging (silent broadcast toggle)
            bindTile(
                views = views,
                containerId = R.id.btn_widget_adb,
                iconId = R.id.icon_widget_adb,
                labelId = R.id.label_widget_adb,
                connected = snapshot.connected,
                active = snapshot.adbConnected,
                danger = false,
                pendingIntent = broadcastPendingIntent(context, 102, ACTION_TOGGLE_ADB)
            )

            // 3. Mic (silent background toggle via DeckService; opens app only if permission missing / OS refuses)
            bindTile(
                views = views,
                containerId = R.id.btn_widget_mic,
                iconId = R.id.icon_widget_mic,
                labelId = R.id.label_widget_mic,
                connected = snapshot.connected,
                active = snapshot.micActive,
                danger = false,
                pendingIntent = broadcastPendingIntent(context, 103, ACTION_TOGGLE_MIC)
            )

            // 4. Mic Recording (silent broadcast toggle)
            bindTile(
                views = views,
                containerId = R.id.btn_widget_record,
                iconId = R.id.icon_widget_record,
                labelId = R.id.label_widget_record,
                connected = snapshot.connected,
                active = snapshot.recordActive,
                danger = true,
                pendingIntent = broadcastPendingIntent(context, 104, ACTION_TOGGLE_RECORD)
            )

            // 5. Camera (silent background toggle via headless ServiceLifecycleOwner; opens app only if permission missing / OS refuses)
            bindTile(
                views = views,
                containerId = R.id.btn_widget_camera,
                iconId = R.id.icon_widget_camera,
                labelId = R.id.label_widget_camera,
                connected = snapshot.connected,
                active = snapshot.cameraActive,
                danger = false,
                pendingIntent = broadcastPendingIntent(context, 105, ACTION_TOGGLE_CAMERA)
            )

            return views
        }

        private fun bindTile(
            views: RemoteViews,
            containerId: Int,
            iconId: Int,
            labelId: Int,
            connected: Boolean,
            active: Boolean,
            danger: Boolean,
            pendingIntent: PendingIntent
        ) {
            val bgRes = when {
                active && danger -> R.drawable.bg_widget_tile_danger
                active -> R.drawable.bg_widget_tile_active
                else -> R.drawable.bg_widget_tile_idle
            }
            val iconColor = when {
                active && danger -> COLOR_DANGER
                active -> COLOR_SUCCESS
                connected -> COLOR_ICON_IDLE
                else -> COLOR_ICON_DIM
            }
            val textColor = when {
                active && danger -> COLOR_DANGER
                active -> COLOR_SUCCESS
                connected -> COLOR_TEXT_IDLE
                else -> COLOR_TEXT_DIM
            }
            views.setInt(containerId, "setBackgroundResource", bgRes)
            views.setInt(iconId, "setColorFilter", iconColor)
            views.setTextColor(labelId, textColor)
            views.setOnClickPendingIntent(containerId, pendingIntent)
        }

        private fun broadcastPendingIntent(context: Context, requestCode: Int, action: String): PendingIntent {
            val intent = Intent(context, WidgetActionReceiver::class.java).apply {
                setPackage(context.packageName)
                this.action = action
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        internal fun launchActivityAction(context: Context, widgetAction: String) {
            runCatching {
                val intent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_WIDGET_ACTION, widgetAction)
                }
                context.startActivity(intent)
            }.onFailure {
                showToast(context, "Open MConnect to grant permission")
            }
        }

        internal fun showToast(context: Context, message: String) {
            mainHandler.post {
                Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
