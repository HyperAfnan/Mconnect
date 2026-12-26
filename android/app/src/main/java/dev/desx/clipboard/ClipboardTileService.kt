package dev.desx.clipboard

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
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
 * Quick Settings Tile Widget in the Android notification bar / shade.
 *
 * Allows one-tap toggling of automatic clipboard synchronization and instant
 * manual clipboard push to the Arch Linux desktop from anywhere in the OS.
 */
class ClipboardTileService : TileService() {

    companion object {
        private const val TAG = "ClipboardTileService"
    }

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
                session.clipboardSyncManager.isSyncEnabled
            ) { status, enabled ->
                Pair(status, enabled)
            }.collect { (status, enabled) ->
                updateTileState(status, enabled)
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
            updateTileState(status, session.clipboardSyncManager.isSyncEnabled.value)
            return
        }

        val syncManager = session.clipboardSyncManager
        val isNowEnabled = syncManager.toggleSync()

        if (isNowEnabled) {
            // Actively read and send current clipboard since tile click provides user focus
            val sent = syncManager.readAndSendCurrentClipboard { ok, msg ->
                if (ok) {
                    Toast.makeText(this, "📋 Clipboard synced to desktop", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Clipboard Sync: ON ($msg)", Toast.LENGTH_SHORT).show()
                }
            }
            if (!sent) {
                Toast.makeText(this, "Clipboard Sync: ON", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Clipboard Sync: OFF (Paused)", Toast.LENGTH_SHORT).show()
        }

        updateTileState(status, isNowEnabled)
    }

    private fun updateTileState(status: ConnectionStatus, isEnabled: Boolean) {
        val tile = qsTile ?: return

        when {
            status != ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_UNAVAILABLE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Disconnected"
                }
            }
            isEnabled -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Active • Synced"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Paused"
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
