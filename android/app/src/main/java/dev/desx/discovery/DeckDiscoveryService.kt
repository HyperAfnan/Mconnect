package dev.desx.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import dev.desx.model.DEFAULT_UDP_DISCOVERY_PORT
import dev.desx.model.DiscoveredDeck
import dev.desx.model.DiscoveryAnnouncePayload
import dev.desx.model.DiscoveryProbePayload
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

class DeckDiscoveryService(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _discoveredDecks = MutableStateFlow<List<DiscoveredDeck>>(emptyList())
    val discoveredDecks: StateFlow<List<DiscoveredDeck>> = _discoveredDecks.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var udpJob: Job? = null
    private var udpSocket: DatagramSocket? = null
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val TAG = "DeckDiscovery"
        const val SERVICE_TYPE = "_deck._tcp."
    }

    fun startDiscovery() {
        if (_isSearching.value) {
            triggerDiscoveryBurst()
            return
        }

        _isSearching.value = true

        startMdnsDiscovery()
        startUdpDiscovery()
    }

    private fun startMdnsDiscovery() {
        try {
            // Acquire MulticastLock to ensure mDNS packets are not filtered by Android power-saving
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("desx_mdns_lock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld != true) {
                multicastLock?.acquire()
            }

            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    Log.e(TAG, "mDNS Discovery start failed with error code: $errorCode")
                }

                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    Log.e(TAG, "mDNS Discovery stop failed with error code: $errorCode")
                }

                override fun onDiscoveryStarted(serviceType: String?) {
                    Log.i(TAG, "mDNS discovery started for $serviceType")
                }

                override fun onDiscoveryStopped(serviceType: String?) {
                    Log.i(TAG, "mDNS discovery stopped")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                    if (serviceInfo == null) return
                    Log.i(TAG, "mDNS service candidate found: ${serviceInfo.serviceName}")
                    resolveService(serviceInfo)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo?) {
                    if (serviceInfo == null) return
                    Log.w(TAG, "mDNS service lost: ${serviceInfo.serviceName}")
                    _discoveredDecks.update { list ->
                        list.filterNot { it.instanceName == serviceInfo.serviceName }
                    }
                }
            }

            discoveryListener = listener
            nsdManager?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)

        } catch (e: Exception) {
            Log.e(TAG, "Exception during startMdnsDiscovery", e)
        }
    }

    private fun resolveService(serviceInfo: NsdServiceInfo) {
        nsdManager?.resolveService(serviceInfo, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                Log.w(TAG, "mDNS resolve failed for ${serviceInfo?.serviceName} (error $errorCode)")
            }

            override fun onServiceResolved(resolvedInfo: NsdServiceInfo?) {
                if (resolvedInfo == null) return
                val host = resolvedInfo.host?.hostAddress ?: return
                val port = resolvedInfo.port

                val attributes = resolvedInfo.attributes
                val daemonId = attributes["daemon_id"]?.let { String(it, Charsets.UTF_8) } ?: ""
                val version = attributes["version"]?.let { String(it, Charsets.UTF_8) } ?: "1"

                val deck = DiscoveredDeck(
                    instanceName = resolvedInfo.serviceName,
                    hostAddress = host,
                    port = port,
                    daemonId = daemonId,
                    protocolVersion = version,
                    lastSeenTimestampMs = System.currentTimeMillis()
                )

                Log.i(TAG, "mDNS resolved deck: ${deck.instanceName} at ${deck.endpoint} (ID: $daemonId)")

                _discoveredDecks.update { current ->
                    current.filterNot { it.daemonId.isNotEmpty() && it.daemonId == deck.daemonId || it.instanceName == deck.instanceName } + deck
                }
            }
        })
    }

    private fun startUdpDiscovery() {
        udpJob?.cancel()
        udpJob = scope.launch(Dispatchers.IO) {
            try {
                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 3000
                }
                udpSocket = socket

                // Launch packet receiver loop
                launch {
                    val buffer = ByteArray(2048)
                    while (isActive) {
                        try {
                            val packet = DatagramPacket(buffer, buffer.size)
                            socket.receive(packet)

                            val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                            try {
                                val announce = json.decodeFromString<DiscoveryAnnouncePayload>(text)
                                if (announce.type == "announce") {
                                    val senderIp = packet.address.hostAddress ?: continue
                                    val deck = DiscoveredDeck(
                                        instanceName = announce.deviceName,
                                        hostAddress = senderIp,
                                        port = announce.port,
                                        daemonId = announce.daemonId,
                                        protocolVersion = announce.protocolVersion,
                                        lastSeenTimestampMs = System.currentTimeMillis()
                                    )
                                    Log.i(TAG, "UDP discovery detected deck: ${deck.instanceName} at ${deck.endpoint} (ID: ${deck.daemonId})")
                                    _discoveredDecks.update { current ->
                                        current.filterNot { (it.daemonId.isNotEmpty() && it.daemonId == deck.daemonId) || it.instanceName == deck.instanceName } + deck
                                    }
                                }
                            } catch (e: Exception) {
                                Log.d(TAG, "Ignored non-announcement UDP datagram: ${e.message}")
                            }
                        } catch (e: java.net.SocketTimeoutException) {
                            // Expected read timeout; loop continues
                        } catch (e: Exception) {
                            if (!isActive) break
                            Log.w(TAG, "UDP receive error: ${e.message}")
                            delay(500)
                        }
                    }
                }

                // Send immediate probes and periodic background heartbeats
                while (isActive) {
                    sendUdpProbe(socket)
                    delay(15_000L) // Re-probe every 15 seconds
                }

            } catch (e: Exception) {
                Log.e(TAG, "Error in startUdpDiscovery", e)
            }
        }
    }

    /**
     * Sends a UDP discovery broadcast to 255.255.255.255 and all active subnet broadcast addresses.
     */
    fun triggerDiscoveryBurst() {
        scope.launch(Dispatchers.IO) {
            try {
                val socket = udpSocket ?: DatagramSocket().apply {
                    broadcast = true
                }
                sendUdpProbe(socket)
                delay(200L)
                sendUdpProbe(socket)
                if (udpSocket == null) {
                    socket.close()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to send discovery burst: ${e.message}")
            }
        }
    }

    private fun sendUdpProbe(socket: DatagramSocket) {
        try {
            val probe = DiscoveryProbePayload(type = "discover", protocolVersion = "1")
            val payloadBytes = json.encodeToString(probe).toByteArray(Charsets.UTF_8)

            val broadcastTargets = getBroadcastAddresses()
            for (target in broadcastTargets) {
                try {
                    val packet = DatagramPacket(payloadBytes, payloadBytes.size, target, DEFAULT_UDP_DISCOVERY_PORT)
                    socket.send(packet)
                    Log.d(TAG, "Sent UDP discovery probe to $target:$DEFAULT_UDP_DISCOVERY_PORT")
                } catch (e: Exception) {
                    Log.d(TAG, "Failed to send to $target: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error sending UDP probe: ${e.message}")
        }
    }

    private fun getBroadcastAddresses(): Set<InetAddress> {
        val targets = mutableSetOf<InetAddress>()
        runCatching {
            targets.add(InetAddress.getByName("255.255.255.255"))
        }

        // Try getting directed broadcast address from WifiManager DhcpInfo
        try {
            val dhcp = wifiManager?.dhcpInfo
            if (dhcp != null && dhcp.ipAddress != 0) {
                val broadcast = (dhcp.ipAddress and dhcp.netmask) or dhcp.netmask.inv()
                val quads = ByteArray(4)
                for (k in 0..3) {
                    quads[k] = ((broadcast shr (k * 8)) and 0xFF).toByte()
                }
                targets.add(InetAddress.getByAddress(quads))
            }
        } catch (_: Exception) {}

        // Traverse network interfaces for broadcast addresses
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (networkInterface.isLoopback || !networkInterface.isUp) continue
                for (interfaceAddress in networkInterface.interfaceAddresses) {
                    val broadcast = interfaceAddress.broadcast
                    if (broadcast != null) {
                        targets.add(broadcast)
                    }
                }
            }
        } catch (_: Exception) {}

        return targets
    }

    fun stopDiscovery() {
        try {
            discoveryListener?.let {
                nsdManager?.stopServiceDiscovery(it)
                discoveryListener = null
            }
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
            udpJob?.cancel()
            udpJob = null
            udpSocket?.close()
            udpSocket = null
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping discovery", e)
        } finally {
            _isSearching.value = false
        }
    }
}
