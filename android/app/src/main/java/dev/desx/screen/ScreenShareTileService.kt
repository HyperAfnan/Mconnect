package dev.desx.screen

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.desx.DesxApp
import dev.desx.connection.ConnectionStatus
import dev.desx.connection.ScreenShareAdbPolicy
import dev.desx.model.ScreenShareStateData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick Settings Tile Widget allowing one-tap wireless screen sharing start/stop
 * using the saved `ScreenSharePrefs` preset and mode toggles.
 */
class ScreenShareTileService : TileService() {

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
                session.connectionManager.screenShareState
            ) { status, screenState ->
                Pair(status, screenState)
            }.collect { (status, screenState) ->
                updateTileState(status, screenState)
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
            updateTileState(status, session.connectionManager.screenShareState.value)
            return
        }

        val current = session.connectionManager.screenShareState.value
        if (current.active) {
            session.stopScreenShare { ok, msg ->
                scope.launch {
                    Toast.makeText(
                        this@ScreenShareTileService,
                        if (ok) "Screen share stopped" else msg,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        } else {
            // ACONN-04 / AFEAT-01 / AUI-03: a tile has no dialog surface, so it must never
            // enable Android Developer Options / Wireless Debugging on its own.
            if (!ScreenShareAdbPolicy.unconfirmedStartAllowed(
                    isConnected = true,
                    requiresConfirmation = session.screenShareRequiresWirelessDebugging()
                )
            ) {
                Toast.makeText(this, session.screenShareConfirmationMessage(), Toast.LENGTH_LONG).show()
                return
            }
            Toast.makeText(this, "Starting wireless screen share…", Toast.LENGTH_SHORT).show()
            session.startScreenShare(session.screenSharePrefs.currentParams()) { ok, msg ->
                if (!ok) {
                    scope.launch {
                        Toast.makeText(this@ScreenShareTileService, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun updateTileState(status: ConnectionStatus, screenState: ScreenShareStateData) {
        val tile = qsTile ?: return
        when {
            status != ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_UNAVAILABLE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Disconnected"
                }
            }
            screenState.active -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Live • Desktop"
                }
            }
            screenState.state == "connecting" -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Starting…"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Tap to share"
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
