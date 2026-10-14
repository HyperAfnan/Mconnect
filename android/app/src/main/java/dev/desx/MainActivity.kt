package dev.desx

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import dev.desx.connection.ConnectionStatus
import dev.desx.connection.DeckConnectionManager
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import dev.desx.ui.DiscoveryScreen
import dev.desx.ui.PairingScreen
import dev.desx.ui.theme.DeckDarkBg
import dev.desx.ui.theme.DesxTheme

enum class ScreenState {
    DISCOVERY,
    PAIRING,
    CONTROL_DECK
}

class MainActivity : ComponentActivity() {

    private lateinit var discoveryService: DeckDiscoveryService
    private lateinit var pairingManager: PairingManager
    private lateinit var connectionManager: DeckConnectionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        discoveryService = DeckDiscoveryService(this)
        pairingManager = PairingManager(this)
        connectionManager = DeckConnectionManager(pairingManager)

        setContent {
            DesxTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = DeckDarkBg
                ) {
                    var currentScreen by remember { mutableStateOf(ScreenState.DISCOVERY) }
                    val decks by discoveryService.discoveredDecks.collectAsState()
                    val isSearching by discoveryService.isSearching.collectAsState()
                    val connectionStatus by connectionManager.status.collectAsState()
                    val connectedHost by connectionManager.connectedHost.collectAsState()

                    LaunchedEffect(connectionStatus) {
                        if (connectionStatus == ConnectionStatus.CONNECTED) {
                            Toast.makeText(this@MainActivity, "Connected to $connectedHost", Toast.LENGTH_SHORT).show()
                        } else if (connectionStatus == ConnectionStatus.AUTH_FAILED) {
                            Toast.makeText(this@MainActivity, "Authentication failed. Please pair again.", Toast.LENGTH_LONG).show()
                        }
                    }

                    when (currentScreen) {
                        ScreenState.DISCOVERY -> {
                            DiscoveryScreen(
                                decks = decks,
                                isSearching = isSearching,
                                pairingManager = pairingManager,
                                onRefresh = {
                                    discoveryService.stopDiscovery()
                                    discoveryService.startDiscovery()
                                },
                                onOpenQrScanner = {
                                    currentScreen = ScreenState.PAIRING
                                },
                                onConnectToDeck = { deck ->
                                    val paired = pairingManager.getPairedDecks().find { it.daemonId == deck.daemonId }
                                    if (paired != null) {
                                        connectionManager.connect(paired.copy(lastKnownEndpoint = deck.endpoint))
                                    } else {
                                        currentScreen = ScreenState.PAIRING
                                    }
                                }
                            )
                        }

                        ScreenState.PAIRING -> {
                            PairingScreen(
                                onBack = { currentScreen = ScreenState.DISCOVERY },
                                onPairSuccess = { payload ->
                                    pairingManager.savePairing(payload)
                                    val pairedDeck = PairedDeck(
                                        daemonId = payload.daemonId,
                                        deviceName = payload.deviceName,
                                        lastKnownEndpoint = payload.endpoint,
                                        authToken = payload.pairingToken
                                    )
                                    connectionManager.connect(pairedDeck)
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Pairing saved! Connecting...",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    currentScreen = ScreenState.DISCOVERY
                                }
                            )
                        }

                        ScreenState.CONTROL_DECK -> {
                            // Implemented in Phase 4
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        discoveryService.startDiscovery()
    }

    override fun onStop() {
        super.onStop()
        discoveryService.stopDiscovery()
    }

    override fun onDestroy() {
        super.onDestroy()
        connectionManager.disconnect()
    }
}
