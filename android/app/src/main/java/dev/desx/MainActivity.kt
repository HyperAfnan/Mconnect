package dev.desx

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.pairing.PairingManager
import dev.desx.ui.DiscoveryScreen
import dev.desx.ui.PairingScreen
import dev.desx.ui.theme.DeckDarkBg
import dev.desx.ui.theme.DesxTheme

enum class ScreenState {
    DISCOVERY,
    PAIRING
}

class MainActivity : ComponentActivity() {

    private lateinit var discoveryService: DeckDiscoveryService
    private lateinit var pairingManager: PairingManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        discoveryService = DeckDiscoveryService(this)
        pairingManager = PairingManager(this)

        setContent {
            DesxTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = DeckDarkBg
                ) {
                    var currentScreen by remember { mutableStateOf(ScreenState.DISCOVERY) }
                    val decks by discoveryService.discoveredDecks.collectAsState()
                    val isSearching by discoveryService.isSearching.collectAsState()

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
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Connecting to ${deck.instanceName} (${deck.endpoint})...",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                        }

                        ScreenState.PAIRING -> {
                            PairingScreen(
                                onBack = { currentScreen = ScreenState.DISCOVERY },
                                onPairSuccess = { payload ->
                                    pairingManager.savePairing(payload)
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Pairing saved for ${payload.deviceName}!",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    currentScreen = ScreenState.DISCOVERY
                                }
                            )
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
}
