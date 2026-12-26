package dev.desx.audio

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.desx.DesxApp
import dev.desx.connection.ConnectionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick Settings tile for toggling Mic/VC recording (`discord_record_toggle`).
 */
class MicRecordTileService : TileService() {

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
                session.connectionManager.discordState
            ) { status, discordState ->
                Pair(status, discordState?.isRecording == true)
            }.collect { (status, isRecording) ->
                updateTileState(status, isRecording)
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
            updateTileState(status, session.connectionManager.discordState.value?.isRecording == true)
            return
        }

        session.connectionManager.toggleDiscordRecord { result ->
            if (!result.success && result.message.isNotBlank()) {
                scope.launch {
                    Toast.makeText(this@MicRecordTileService, result.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun updateTileState(status: ConnectionStatus, isRecording: Boolean) {
        val tile = qsTile ?: return
        when {
            status != ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_UNAVAILABLE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Disconnected"
                }
            }
            isRecording -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Recording…"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Tap to record"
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
