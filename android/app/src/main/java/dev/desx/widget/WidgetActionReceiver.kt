package dev.desx.widget

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dev.desx.DesxApp
import dev.desx.connection.ConnectionStatus
import dev.desx.connection.ScreenShareAdbPolicy
import dev.desx.service.DeckService

/**
 * Unexported receiver handling privileged home-screen widget toggle actions.
 * Only reachable via immutable app-owned PendingIntents bound by [DeckActionsWidgetProvider].
 */
class WidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (!isAllowedAction(action)) return

        val app = context.applicationContext as? DesxApp ?: return
        val session = app.session
        val status = session.connectionManager.status.value

        if (status != ConnectionStatus.CONNECTED) {
            DeckActionsWidgetProvider.showToast(context, "MConnect is disconnected")
            session.autoConnectCoordinator.attemptDirectReconnect(graceDelayMs = 0L)
            DeckActionsWidgetProvider.updateAll(context, DeckActionsWidgetProvider.snapshotFromSession(session))
            return
        }

        when (action) {
            DeckActionsWidgetProvider.ACTION_TOGGLE_SCREEN_SHARE -> {
                val active = session.connectionManager.screenShareState.value.active
                if (active) {
                    session.stopScreenShare { ok, msg ->
                        if (!ok && msg.isNotBlank()) DeckActionsWidgetProvider.showToast(context, msg)
                    }
                } else if (!ScreenShareAdbPolicy.unconfirmedStartAllowed(
                        isConnected = true,
                        requiresConfirmation = session.screenShareRequiresWirelessDebugging()
                    )
                ) {
                    // ACONN-04 / AFEAT-01 / AUI-03: no dialog surface here — never enable
                    // Developer Options / Wireless Debugging silently from the widget.
                    DeckActionsWidgetProvider.showToast(context, session.screenShareConfirmationMessage())
                } else {
                    DeckActionsWidgetProvider.showToast(context, "Starting screen share…")
                    session.startScreenShare(session.screenSharePrefs.currentParams()) { ok, msg ->
                        if (!ok && msg.isNotBlank()) DeckActionsWidgetProvider.showToast(context, msg)
                    }
                }
            }

            DeckActionsWidgetProvider.ACTION_TOGGLE_ADB -> {
                val connected = session.connectionManager.adbWirelessState.value.connected
                if (connected) {
                    session.disconnectWirelessAdb { ok, msg ->
                        DeckActionsWidgetProvider.showToast(context, if (ok) "Wireless ADB off" else msg)
                    }
                } else {
                    DeckActionsWidgetProvider.showToast(context, "Connecting Wireless ADB…")
                    session.enableAndConnectWirelessAdb { ok, msg ->
                        if (!ok && msg.isNotBlank()) DeckActionsWidgetProvider.showToast(context, msg)
                    }
                }
            }

            DeckActionsWidgetProvider.ACTION_TOGGLE_MIC -> {
                val active = session.isMicLive.value
                if (active) {
                    DeckService.setMic(context, false)
                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED
                ) {
                    DeckService.setMic(context, true)
                } else {
                    DeckActionsWidgetProvider.launchActivityAction(
                        context,
                        DeckActionsWidgetProvider.ACTIVITY_ACTION_MIC_ON
                    )
                }
            }

            DeckActionsWidgetProvider.ACTION_TOGGLE_RECORD -> {
                session.connectionManager.toggleDiscordRecord { result ->
                    if (!result.success && result.message.isNotBlank()) {
                        DeckActionsWidgetProvider.showToast(context, result.message)
                    }
                }
            }

            DeckActionsWidgetProvider.ACTION_TOGGLE_CAMERA -> {
                val active = session.isCameraLive.value
                if (active) {
                    DeckService.setCamera(context, false)
                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED
                ) {
                    DeckService.setCamera(context, true)
                } else {
                    DeckActionsWidgetProvider.launchActivityAction(
                        context,
                        DeckActionsWidgetProvider.ACTIVITY_ACTION_CAMERA_ON
                    )
                }
            }
        }

        DeckActionsWidgetProvider.updateAll(context, DeckActionsWidgetProvider.snapshotFromSession(session))
    }

    companion object {
        private val HANDLED_ACTIONS = setOf(
            DeckActionsWidgetProvider.ACTION_TOGGLE_SCREEN_SHARE,
            DeckActionsWidgetProvider.ACTION_TOGGLE_ADB,
            DeckActionsWidgetProvider.ACTION_TOGGLE_MIC,
            DeckActionsWidgetProvider.ACTION_TOGGLE_RECORD,
            DeckActionsWidgetProvider.ACTION_TOGGLE_CAMERA
        )

        internal fun isAllowedAction(action: String?): Boolean {
            return action != null && action in HANDLED_ACTIONS
        }
    }
}
