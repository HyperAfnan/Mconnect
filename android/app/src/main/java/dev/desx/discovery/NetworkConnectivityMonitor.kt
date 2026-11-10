package dev.desx.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log

class NetworkConnectivityMonitor(
    private val context: Context,
    private val onWifiAvailable: () -> Unit,
    private val onWifiLost: () -> Unit = {}
) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    companion object {
        private const val TAG = "NetConnectivityMon"
    }

    fun start() {
        if (callback != null) return

        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            val netCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.i(TAG, "Wi-Fi network connected: $network")
                    onWifiAvailable()
                }

                override fun onLost(network: Network) {
                    Log.i(TAG, "Wi-Fi network lost: $network")
                    onWifiLost()
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities
                ) {
                    if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        Log.d(TAG, "Wi-Fi capabilities verified for network: $network")
                        onWifiAvailable()
                    }
                }
            }

            callback = netCallback
            connectivityManager?.registerNetworkCallback(request, netCallback)
            Log.i(TAG, "Registered Wi-Fi network callback")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register network callback", e)
        }
    }

    fun stop() {
        try {
            callback?.let {
                connectivityManager?.unregisterNetworkCallback(it)
                callback = null
                Log.i(TAG, "Unregistered Wi-Fi network callback")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister network callback: ${e.message}")
        }
    }
}
