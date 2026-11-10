package dev.desx.connection

import android.util.Log
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.discovery.NetworkConnectivityMonitor
import dev.desx.model.DiscoveredDeck
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AutoConnectCoordinator(
    private val pairingManager: PairingManager,
    private val connectionManager: DeckConnectionManager,
    private val discoveryService: DeckDiscoveryService,
    private val networkMonitor: NetworkConnectivityMonitor,
    private val onConnect: (PairedDeck) -> Unit,
    private val scope: CoroutineScope
) {

    private var observerJob: Job? = null

    companion object {
        private const val TAG = "AutoConnectCoord"
    }

    fun start() {
        if (observerJob != null) return

        connectionManager.onConnectionDroppedListener = {
            Log.i(TAG, "Connection lost; triggering instant discovery burst to find deck on LAN")
            discoveryService.triggerDiscoveryBurst()
        }

        networkMonitor.start()
        discoveryService.startDiscovery()

        observerJob = scope.launch {
            discoveryService.discoveredDecks.collectLatest { decks ->
                evaluateDiscoveredDecks(decks)
            }
        }

        Log.i(TAG, "AutoConnectCoordinator started and observing discovery events")
    }

    private fun evaluateDiscoveredDecks(decks: List<DiscoveredDeck>) {
        val pairedDecks = pairingManager.getPairedDecks()
        if (pairedDecks.isEmpty()) return

        for (discovered in decks) {
            val matchingPaired = pairedDecks.find { it.daemonId == discovered.daemonId }
            if (matchingPaired != null) {
                val freshEndpoint = discovered.endpoint
                val updatedDeck = if (matchingPaired.lastKnownEndpoint != freshEndpoint) {
                    Log.i(TAG, "Updating stored endpoint for ${matchingPaired.deviceName} from ${matchingPaired.lastKnownEndpoint} to $freshEndpoint")
                    val updated = matchingPaired.copy(lastKnownEndpoint = freshEndpoint)
                    pairingManager.updatePairedDeck(updated)
                    updated
                } else {
                    matchingPaired
                }

                val status = connectionManager.status.value
                val activeDeck = connectionManager.currentDeck

                // If currently disconnected and not intentionally disconnected by user, auto-connect immediately!
                if (status == ConnectionStatus.DISCONNECTED && !connectionManager.isUserDisconnected) {
                    Log.i(TAG, "Auto-connecting to discovered paired deck ${updatedDeck.deviceName} at $freshEndpoint")
                    onConnect(updatedDeck)
                    return
                }

                // If currently reconnecting or connecting to an outdated endpoint, pivot immediately to the fresh IP
                if ((status == ConnectionStatus.RECONNECTING || status == ConnectionStatus.CONNECTING) &&
                    activeDeck?.daemonId == updatedDeck.daemonId &&
                    activeDeck.lastKnownEndpoint != freshEndpoint
                ) {
                    Log.i(TAG, "Redirecting pending connection to fresh endpoint $freshEndpoint for ${updatedDeck.deviceName}")
                    onConnect(updatedDeck)
                    return
                }
            }
        }
    }

    fun stop() {
        observerJob?.cancel()
        observerJob = null
        networkMonitor.stop()
        Log.i(TAG, "AutoConnectCoordinator stopped")
    }
}
