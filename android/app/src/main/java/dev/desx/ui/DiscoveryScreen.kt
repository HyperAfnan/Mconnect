package dev.desx.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.model.DiscoveredDeck
import dev.desx.pairing.PairingManager
import dev.desx.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoveryScreen(
    decks: List<DiscoveredDeck>,
    isSearching: Boolean,
    pairingManager: PairingManager,
    onRefresh: () -> Unit,
    onOpenQrScanner: () -> Unit,
    onConnectToDeck: (DiscoveredDeck) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "desx",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = DeckAccent
                            )
                        )
                        Text(
                            text = "Arch Linux Control Deck",
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Discovery",
                            tint = DeckAccent
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = DeckDarkBg
                )
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onOpenQrScanner,
                containerColor = DeckAccent,
                contentColor = DeckDarkBg,
                icon = { Icon(Icons.Default.QrCodeScanner, contentDescription = null) },
                text = { Text("Scan QR Code", fontWeight = FontWeight.Bold) }
            )
        },
        containerColor = DeckDarkBg
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            // Live Status Banner
            DiscoveryStatusBanner(isSearching = isSearching)

            Spacer(modifier = Modifier.height(16.dp))

            if (decks.isEmpty()) {
                EmptyDiscoveryState(isSearching = isSearching, onScanQr = onOpenQrScanner)
            } else {
                Text(
                    text = "DISCOVERED MACHINES (${decks.size})",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = DeckTextSecondary
                    ),
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(decks, key = { it.instanceName }) { deck ->
                        val isPaired = deck.daemonId.isNotEmpty() && pairingManager.isPaired(deck.daemonId)
                        DeckItemCard(
                            deck = deck,
                            isPaired = isPaired,
                            onActionClick = {
                                if (isPaired) {
                                    onConnectToDeck(deck)
                                } else {
                                    onOpenQrScanner()
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DiscoveryStatusBanner(isSearching: Boolean) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val scale by infiniteTransition.animateFloat(
        initialValue = 0.9f,
        targetValue = 1.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = EaseInOutCubic),
            repeatMode = RepeatMode.Reverse
        ),
        label = "radar_scale"
    )

    Surface(
        color = DeckSurface,
        shape = RoundedCornerShape(12.dp),
        border = CardDefaults.outlinedCardBorder(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .scale(if (isSearching) scale else 1f)
                    .clip(CircleShape)
                    .background(if (isSearching) DeckAccent else DeckTextSecondary)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column {
                Text(
                    text = if (isSearching) "Searching LAN for _deck._tcp" else "LAN Discovery Idle",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp)
                )
                Text(
                    text = if (isSearching) "Listening for mDNS beacons on local Wi-Fi" else "Tap refresh to scan again",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp)
                )
            }
        }
    }
}

@Composable
fun DeckItemCard(
    deck: DiscoveredDeck,
    isPaired: Boolean,
    onActionClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(14.dp),
        border = CardDefaults.outlinedCardBorder(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(DeckSurfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Computer,
                            contentDescription = null,
                            tint = if (isPaired) DeckSuccess else DeckAccent
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column {
                        Text(
                            text = deck.instanceName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = deck.endpoint,
                            style = MaterialTheme.typography.labelSmall.copy(color = DeckAccent)
                        )
                    }
                }

                // Paired / Unpaired badge
                Surface(
                    color = if (isPaired) DeckSuccess.copy(alpha = 0.15f) else DeckWarning.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Text(
                        text = if (isPaired) "PAIRED" else "UNPAIRED",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = if (isPaired) DeckSuccess else DeckWarning,
                            fontSize = 10.sp
                        ),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (deck.daemonId.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "ID: ${deck.daemonId.take(18)}...",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = onActionClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isPaired) DeckSuccess else DeckAccent,
                    contentColor = DeckDarkBg
                ),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isPaired) "Connect to Deck" else "Pair with Terminal QR",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun EmptyDiscoveryState(isSearching: Boolean, onScanQr: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Default.WifiTethering,
                contentDescription = null,
                tint = DeckBorder,
                modifier = Modifier.size(64.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = if (isSearching) "Searching for your Arch laptop..." else "No daemons found on Wi-Fi",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Ensure your laptop is on the same network and run:\ndeckd pair",
                style = MaterialTheme.typography.bodyMedium,
                color = DeckTextSecondary
            )

            Spacer(modifier = Modifier.height(20.dp))

            OutlinedButton(
                onClick = onScanQr,
                border = ButtonDefaults.outlinedButtonBorder.copy(brush = androidx.compose.ui.graphics.SolidColor(DeckAccent))
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = DeckAccent)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Scan Terminal QR", color = DeckAccent)
            }
        }
    }
}
