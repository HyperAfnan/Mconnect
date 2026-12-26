package dev.desx.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import dev.desx.DesxApp
import dev.desx.MainActivity
import dev.desx.connection.ConnectionStatus
import dev.desx.service.DeckService
import dev.desx.widget.DeckActionsWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick Settings tile for headless Virtual Camera streaming toggle.
 */
class VirtualCameraTileService : TileService() {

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
                session.isCameraLive
            ) { status, cameraLive ->
                Pair(status, cameraLive)
            }.collect { (status, cameraLive) ->
                updateTileState(status, cameraLive)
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
            updateTileState(status, session.isCameraLive.value)
            return
        }

        if (session.isCameraLive.value) {
            DeckService.setCamera(this, false)
        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            DeckService.setCamera(this, true)
        } else {
            runCatching {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra(
                            DeckActionsWidgetProvider.EXTRA_WIDGET_ACTION,
                            DeckActionsWidgetProvider.ACTIVITY_ACTION_CAMERA_ON
                        )
                    }
                )
            }
        }
    }

    private fun updateTileState(status: ConnectionStatus, cameraLive: Boolean) {
        val tile = qsTile ?: return
        when {
            status != ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_UNAVAILABLE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Disconnected"
                }
            }
            cameraLive -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Live • 1080p"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Tap to stream"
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
