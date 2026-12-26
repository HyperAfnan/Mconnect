package dev.desx.connection

import android.util.Log
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.discovery.NetworkConnectivityMonitor
import dev.desx.model.DiscoveredDeck
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private var directReconnectJob: Job? = null
    private var wifiDebounceJob: Job? = null

    companion object {
        private const val TAG = "AutoConnectCoord"
        const val DEFAULT_DISCOVERY_GRACE_MS = 1500L
        const val WIFI_EVENT_DEBOUNCE_MS = 2000L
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

        attemptDirectReconnect(graceDelayMs = DEFAULT_DISCOVERY_GRACE_MS)
        Log.i(TAG, "AutoConnectCoordinator started and observing discovery events")
    }

    /**
     * Debounced handler for Wi-Fi availability callbacks so rapid
     * onAvailable + onCapabilitiesChanged events collapse into a single reconnect attempt.
     */
    fun onWifiAvailable() {
        wifiDebounceJob?.cancel()
        wifiDebounceJob = scope.launch {
            delay(WIFI_EVENT_DEBOUNCE_MS)
            Log.i(TAG, "Wi-Fi available; running discovery burst with direct endpoint fallback")
            discoveryService.startDiscovery()
            attemptDirectReconnect(graceDelayMs = DEFAULT_DISCOVERY_GRACE_MS)
        }
    }

    fun onWifiLost() {
        wifiDebounceJob?.cancel()
        wifiDebounceJob = null
        directReconnectJob?.cancel()
        directReconnectJob = null
        discoveryService.clearDiscoveredDecks()
        Log.i(TAG, "Wi-Fi lost; cleared stale discovered decks")
    }

    /**
     * Attempts to reconnect using mDNS/UDP discovery first, then falls back to the stored
     * [PairedDeck.lastKnownEndpoint] if discovery did not resolve within [graceDelayMs].
     */
    fun attemptDirectReconnect(graceDelayMs: Long = DEFAULT_DISCOVERY_GRACE_MS) {
        if (pairingManager.isLoaded.value && pairingManager.getPairedDecks().isEmpty()) return
        if (connectionManager.isUserDisconnected) return

        val initialStatus = connectionManager.status.value
        if (initialStatus == ConnectionStatus.CONNECTED ||
            initialStatus == ConnectionStatus.CONNECTING ||
            initialStatus == ConnectionStatus.AUTHENTICATING ||
            initialStatus == ConnectionStatus.AUTH_FAILED
        ) {
            return
        }

        discoveryService.triggerDiscoveryBurst()

        directReconnectJob?.cancel()
        directReconnectJob = scope.launch {
            val loadedState = pairingManager.awaitLoaded()
            if (loadedState.pairedDecks.isEmpty()) return@launch

            if (graceDelayMs > 0L) {
                delay(graceDelayMs)
            }

            if (connectionManager.isUserDisconnected) return@launch
            val status = connectionManager.status.value
            if (status != ConnectionStatus.DISCONNECTED && status != ConnectionStatus.RECONNECTING) {
                return@launch
            }

            val paired = pairingManager.getPairedDecks().firstOrNull() ?: return@launch
            if (!DiscoveredDeck.isValidEndpoint(paired.lastKnownEndpoint)) {
                Log.w(TAG, "Skipping direct reconnect: stored endpoint '${paired.lastKnownEndpoint}' is invalid; awaiting discovery")
                return@launch
            }

            Log.i(TAG, "Direct auto-connect fallback to ${paired.deviceName} at ${paired.lastKnownEndpoint}")
            onConnect(paired)
        }
    }

    private fun evaluateDiscoveredDecks(decks: List<DiscoveredDeck>) {
        val pairedDecks = pairingManager.getPairedDecks()
        if (pairedDecks.isEmpty()) return

        for (discovered in decks) {
            val matchingPaired = pairedDecks.find { it.daemonId == discovered.daemonId }
            if (matchingPaired != null) {
                val freshEndpoint = discovered.endpoint
                if (!DiscoveredDeck.isValidEndpoint(freshEndpoint)) {
                    Log.w(TAG, "Ignoring discovered deck ${discovered.instanceName} with invalid endpoint '$freshEndpoint'")
                    continue
                }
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
                    directReconnectJob?.cancel()
                    Log.i(TAG, "Auto-connecting to discovered paired deck ${updatedDeck.deviceName} at $freshEndpoint")
                    onConnect(updatedDeck)
                    return
                }

                // If currently reconnecting or connecting to an outdated endpoint, pivot immediately to the fresh IP
                if ((status == ConnectionStatus.RECONNECTING || status == ConnectionStatus.CONNECTING) &&
                    activeDeck?.daemonId == updatedDeck.daemonId &&
                    activeDeck.lastKnownEndpoint != freshEndpoint
                ) {
                    directReconnectJob?.cancel()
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
        wifiDebounceJob?.cancel()
        wifiDebounceJob = null
        directReconnectJob?.cancel()
        directReconnectJob = null
        networkMonitor.stop()
        Log.i(TAG, "AutoConnectCoordinator stopped")
    }
}
