package dev.desx.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import dev.desx.model.DiscoveredDeck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class DeckDiscoveryService(private val context: Context) {

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _discoveredDecks = MutableStateFlow<List<DiscoveredDeck>>(emptyList())
    val discoveredDecks: StateFlow<List<DiscoveredDeck>> = _discoveredDecks.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private var discoveryListener: NsdManager.DiscoveryListener? = null

    companion object {
        private const val TAG = "DeckDiscovery"
        const val SERVICE_TYPE = "_deck._tcp."
    }

    fun startDiscovery() {
        if (_isSearching.value) return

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
                    Log.e(TAG, "Discovery start failed with error code: $errorCode")
                    _isSearching.value = false
                }

                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    Log.e(TAG, "Discovery stop failed with error code: $errorCode")
                    _isSearching.value = false
                }

                override fun onDiscoveryStarted(serviceType: String?) {
                    Log.i(TAG, "mDNS discovery started for $serviceType")
                    _isSearching.value = true
                }

                override fun onDiscoveryStopped(serviceType: String?) {
                    Log.i(TAG, "mDNS discovery stopped")
                    _isSearching.value = false
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                    if (serviceInfo == null) return
                    Log.i(TAG, "Service candidate found: ${serviceInfo.serviceName}")
                    resolveService(serviceInfo)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo?) {
                    if (serviceInfo == null) return
                    Log.w(TAG, "Service lost: ${serviceInfo.serviceName}")
                    _discoveredDecks.update { list ->
                        list.filterNot { it.instanceName == serviceInfo.serviceName }
                    }
                }
            }

            discoveryListener = listener
            nsdManager?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)

        } catch (e: Exception) {
            Log.e(TAG, "Exception during startDiscovery", e)
            _isSearching.value = false
        }
    }

    private fun resolveService(serviceInfo: NsdServiceInfo) {
        nsdManager?.resolveService(serviceInfo, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                Log.w(TAG, "Resolve failed for ${serviceInfo?.serviceName} (error $errorCode)")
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

                Log.i(TAG, "Successfully resolved deck: ${deck.instanceName} at ${deck.endpoint} (ID: $daemonId)")

                _discoveredDecks.update { current ->
                    current.filterNot { it.instanceName == deck.instanceName } + deck
                }
            }
        })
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
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping discovery", e)
        } finally {
            _isSearching.value = false
        }
    }
}
