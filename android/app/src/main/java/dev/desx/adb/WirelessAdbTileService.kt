package dev.desx.adb

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.desx.DesxApp
import dev.desx.connection.ConnectionStatus
import dev.desx.model.AdbWirelessStateData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick Settings tile for one-tap Wireless Debugging connect/disconnect.
 */
class WirelessAdbTileService : TileService() {

    private var listenJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        val app = application as? DesxApp ?: return
        val session = app.session

        listenJob?.cancel()
        listenJob = scope.launch {
            combine(
                session.connectionManager.status,
                session.connectionManager.adbWirelessState
            ) { status, adbState ->
                Pair(status, adbState)
            }.collect { (status, adbState) ->
                updateTileState(status, adbState)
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
        val session = app.session
        val status = session.connectionManager.status.value

        if (status != ConnectionStatus.CONNECTED) {
            Toast.makeText(this, "MConnect: Disconnected from desktop", Toast.LENGTH_SHORT).show()
            updateTileState(status, session.connectionManager.adbWirelessState.value)
            return
        }

        val current = session.connectionManager.adbWirelessState.value
        if (current.connected) {
            session.disconnectWirelessAdb { ok, msg ->
                scope.launch {
                    Toast.makeText(
                        this@WirelessAdbTileService,
                        if (ok) "Wireless ADB off" else msg,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        } else {
            Toast.makeText(this, "Connecting Wireless ADB…", Toast.LENGTH_SHORT).show()
            session.enableAndConnectWirelessAdb { ok, msg ->
                if (!ok && msg.isNotBlank()) {
                    scope.launch {
                        Toast.makeText(this@WirelessAdbTileService, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun updateTileState(status: ConnectionStatus, adbState: AdbWirelessStateData) {
        val tile = qsTile ?: return
        when {
            status != ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_UNAVAILABLE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Disconnected"
                }
            }
            adbState.connected -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = adbState.endpoint ?: "Connected"
                }
            }
            adbState.state in listOf("enabling", "discovering", "connecting", "pairing") -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Connecting…"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Tap to connect"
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
