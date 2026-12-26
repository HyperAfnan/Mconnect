package dev.desx.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.connection.ConnectionStatus
import dev.desx.model.DiscoveredDeck
import dev.desx.pairing.PairedDeck
import dev.desx.ui.components.MConnectTopBar
import dev.desx.ui.components.TopBarTrailingAction
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    pairedDecks: List<PairedDeck>,
    discoveredDecks: List<DiscoveredDeck>,
    isSearching: Boolean,
    connectionStatus: ConnectionStatus,
    onOpenMenu: () -> Unit,
    onOpenScan: () -> Unit,
    onRefresh: () -> Unit,
    onConnectSavedDeck: (PairedDeck, DiscoveredDeck?) -> Unit,
    modifier: Modifier = Modifier
) {
    val pairedIds = remember(pairedDecks) { pairedDecks.map { it.daemonId }.toSet() }
    val nearbyUnpaired = remember(discoveredDecks, pairedIds) {
        V2Formatters.filterNearbyUnpaired(discoveredDecks, pairedIds)
    }
    val discoveredById = remember(discoveredDecks) {
        discoveredDecks.filter { it.daemonId.isNotEmpty() }.associateBy { it.daemonId }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface
                ) {
                    Text(data.visuals.message, fontSize = 14.sp)
                }
            }
        },
        topBar = {
            MConnectTopBar(
                title = "Mconnect",
                onOpenMenu = onOpenMenu,
                trailingAction = TopBarTrailingAction.ScanQr(onClick = onOpenScan)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (pairedDecks.isNotEmpty()) {
                item(key = "saved_header") {
                    Text(
                        text = "Saved devices",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }

                items(pairedDecks, key = { "saved_${it.daemonId}" }) { deck ->
                    val liveMatch = discoveredById[deck.daemonId]
                    val subtitle = when {
                        liveMatch != null -> "Online on LAN"
                        deck.lastKnownEndpoint.isNotBlank() -> V2Formatters.extractHostDisplay(deck.lastKnownEndpoint)
                        else -> "Paired"
                    }
                    val isConnecting = connectionStatus == ConnectionStatus.CONNECTING
                    SavedDeviceCard(
                        name = deck.deviceName.ifBlank { "Arch Linux" },
                        subtitle = subtitle,
                        buttonLabel = if (isConnecting) "Connecting…" else "Connect",
                        onConnect = { onConnectSavedDeck(deck, liveMatch) }
                    )
                }
            }

            item(key = "nearby_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (pairedDecks.isNotEmpty()) 10.dp else 0.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Nearby devices",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier
                            .size(44.dp)
                            .semantics { contentDescription = "Search again" }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (isSearching && nearbyUnpaired.isEmpty()) {
                item(key = "searching") {
                    Text(
                        text = "Searching your network…",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp)
                    )
                }
            } else if (nearbyUnpaired.isEmpty()) {
                item(key = "empty_nearby") {
                    Text(
                        text = if (pairedDecks.isEmpty()) {
                            "No devices found yet. Run mconnect pair on your PC or tap the camera button to scan."
                        } else {
                            "No other devices found on your network."
                        },
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 28.dp)
                    )
                }
            } else {
                items(nearbyUnpaired, key = { "nearby_${it.instanceName}" }) { deck ->
                    NearbyDeviceCard(
                        name = deck.instanceName,
                        ip = V2Formatters.extractHostDisplay(deck.endpoint),
                        onConnect = {
                            coroutineScope.launch {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                snackbarHostState.showSnackbar(
                                    message = "${deck.instanceName} is not paired yet. Scan its QR code.",
                                    duration = SnackbarDuration.Short
                                )
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedDeviceCard(
    name: String,
    subtitle: String,
    buttonLabel: String,
    onConnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Laptop,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Button(
                onClick = onConnect,
                shape = RoundedCornerShape(22.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(44.dp)
                    .widthIn(min = 104.dp)
            ) {
                Text(
                    text = buttonLabel,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun NearbyDeviceCard(
    name: String,
    ip: String,
    onConnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Computer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = ip,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onConnect,
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(44.dp)
                    .widthIn(min = 104.dp)
            ) {
                Text(
                    text = "Connect",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}
