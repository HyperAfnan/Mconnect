package dev.desx.audio

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.desx.DesxApp
import dev.desx.MainActivity
import dev.desx.connection.ConnectionStatus
import dev.desx.model.AudioBridgeStateData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick Settings tile for toggling the bidirectional Wireless Audio Bridge (PC ↔ Phone).
 */
class AudioBridgeTileService : TileService() {

    private var listenJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        val app = application as? DesxApp ?: return
        val cm = app.session.connectionManager

        listenJob?.cancel()
        listenJob = scope.launch {
            combine(
                cm.status,
                cm.audioBridgeState,
                cm.isProjectionActive
            ) { status, bridge, proj ->
                Triple(status, bridge, proj)
            }.collect { (status, bridge, proj) ->
                updateTileState(status, bridge, proj)
            }
        }
    }

    override fun onStopListening() {
        listenJob?.cancel()
        listenJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? DesxApp ?: return
        val cm = app.session.connectionManager
        val status = cm.status.value
        val bridge = cm.audioBridgeState.value
        val proj = cm.isProjectionActive.value

        if (status != ConnectionStatus.CONNECTED) {
            Toast.makeText(this, "MConnect: Disconnected from desktop", Toast.LENGTH_SHORT).show()
            updateTileState(status, bridge, proj)
            return
        }

        when {
            bridge.activeDirection != "off" -> {
                cm.stopAudioBridge()
            }
            bridge.status == "awaiting_projection" && !proj -> {
                // MediaProjection consent must be requested from an Activity.
                runCatching {
                    val launch = Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val pi = android.app.PendingIntent.getActivity(
                            this,
                            0xAB1,
                            launch,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                        )
                        startActivityAndCollapse(pi)
                    } else {
                        @Suppress("DEPRECATION")
                        startActivityAndCollapse(launch)
                    }
                }
            }
            else -> {
                val target = if (bridge.pcHeadset.connected && !bridge.phoneHeadset.connected && proj) {
                    "phone_to_pc"
                } else {
                    "pc_to_phone"
                }
                cm.startAudioBridge(target)
            }
        }
    }

    private fun updateTileState(
        status: ConnectionStatus,
        bridge: AudioBridgeStateData,
        projectionActive: Boolean
    ) {
        val tile = qsTile ?: return
        when {
            status != ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_UNAVAILABLE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Disconnected"
                }
            }
            bridge.activeDirection == "pc_to_phone" -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "PC → Phone"
                }
            }
            bridge.activeDirection == "phone_to_pc" -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Phone → PC"
                }
            }
            bridge.status == "awaiting_projection" && !projectionActive -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Allow Phone Audio"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Tap to bridge"
                }
            }
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        listenJob?.cancel()
        listenJob = null
        scope.cancel()
        super.onDestroy()
    }
}
