package dev.desx.model

import kotlinx.serialization.Serializable

@Serializable
data class DiscoveredDeck(
    val instanceName: String,
    val hostAddress: String,
    val port: Int,
    val daemonId: String = "",
    val protocolVersion: String = "1",
    val lastSeenTimestampMs: Long = System.currentTimeMillis()
) {
    val endpoint: String
        get() = "$hostAddress:$port"
}
