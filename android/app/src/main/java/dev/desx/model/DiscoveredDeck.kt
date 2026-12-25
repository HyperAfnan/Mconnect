package dev.desx.model

import kotlinx.serialization.Serializable
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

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
        get() = formatEndpoint(hostAddress, port) ?: "$hostAddress:$port"

    companion object {
        /**
         * Picks the best usable host address from a list returned by NSD/mDNS.
         * Prefers non-loopback IPv4, falling back to non-link-local IPv6 without a scope ID.
         */
        fun pickBestHostAddress(addresses: List<InetAddress>): String? {
            val ipv4 = addresses.firstOrNull { addr ->
                addr is Inet4Address && !addr.isLoopbackAddress && !addr.hostAddress.isNullOrBlank()
            }
            if (ipv4 != null) {
                return ipv4.hostAddress
            }
            val ipv6 = addresses.firstOrNull { addr ->
                addr is Inet6Address &&
                    !addr.isLoopbackAddress &&
                    !addr.isLinkLocalAddress &&
                    addr.hostAddress?.let { !it.contains('%') && !it.startsWith("fe80:", ignoreCase = true) } == true
            }
            return ipv6?.hostAddress
        }

        /**
         * Formats a host/port pair into a URL-safe `host:port` or `[ipv6]:port` string.
         * Returns null for link-local IPv6 or scope-ID addresses (e.g. `fe80::...%wlan0`).
         */
        fun formatEndpoint(rawHost: String, port: Int): String? {
            if (port !in 1..65535) return null
            val host = rawHost.trim()
            if (host.isEmpty() || host.contains('%')) return null
            if (host.startsWith("fe80:", ignoreCase = true) || host.startsWith("[fe80:", ignoreCase = true)) {
                return null
            }
            return if (host.contains(':') && !host.startsWith("[")) {
                "[$host]:$port"
            } else {
                "$host:$port"
            }
        }

        /**
         * Returns true when [endpoint] is safe to feed into OkHttp as `wss://<endpoint>`.
         * Rejects blank strings, `%` zone/scope IDs, link-local IPv6, and unbracketed IPv6 literals.
         */
        fun isValidEndpoint(endpoint: String): Boolean {
            val trimmed = endpoint.trim()
            if (trimmed.isEmpty() || trimmed.contains('%')) return false
            val withoutScheme = trimmed
                .removePrefix("wss://")
                .removePrefix("ws://")
                .trimEnd('/')
            if (withoutScheme.isEmpty()) return false
            if (withoutScheme.startsWith("fe80:", ignoreCase = true) ||
                withoutScheme.startsWith("[fe80:", ignoreCase = true)
            ) {
                return false
            }

            if (withoutScheme.startsWith("[")) {
                val closeBracket = withoutScheme.indexOf(']')
                if (closeBracket <= 1) return false
                val rest = withoutScheme.substring(closeBracket + 1)
                if (!rest.startsWith(":")) return false
                val port = rest.substring(1).toIntOrNull() ?: return false
                return port in 1..65535
            }

            val firstColon = withoutScheme.indexOf(':')
            val lastColon = withoutScheme.lastIndexOf(':')
            if (firstColon <= 0 || firstColon != lastColon) return false
            val port = withoutScheme.substring(lastColon + 1).toIntOrNull() ?: return false
            return port in 1..65535
        }

        /**
         * Extracts an unbracketed host or IP literal from `host:port`, `[ipv6]:port`,
         * or a URL such as `wss://[fd00::1]:8765/`. Returns null on malformed input,
         * `%` scope IDs, or unbracketed IPv6 literals.
         */
        fun extractHost(endpoint: String): String? {
            val trimmed = endpoint.trim()
            if (trimmed.isEmpty() || trimmed.contains('%')) return null
            val withoutScheme = trimmed
                .removePrefix("wss://")
                .removePrefix("ws://")
                .trimEnd('/')
            if (withoutScheme.isEmpty()) return null

            if (withoutScheme.startsWith("[")) {
                val closeBracket = withoutScheme.indexOf(']')
                if (closeBracket <= 1) return null
                val host = withoutScheme.substring(1, closeBracket)
                val rest = withoutScheme.substring(closeBracket + 1)
                if (rest.isNotEmpty() && !rest.startsWith(":")) return null
                return host.takeIf { it.isNotEmpty() && !it.contains('%') }
            }

            val firstColon = withoutScheme.indexOf(':')
            val lastColon = withoutScheme.lastIndexOf(':')
            return when {
                firstColon == -1 -> withoutScheme
                firstColon > 0 && firstColon == lastColon -> withoutScheme.substring(0, firstColon)
                else -> null
            }
        }
    }
}
