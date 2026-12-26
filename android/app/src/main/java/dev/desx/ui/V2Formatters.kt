package dev.desx.ui

import dev.desx.model.DiscoveredDeck
import java.util.Locale

internal object V2Formatters {

    fun formatMemoryMb(mb: Long): String {
        return if (mb >= 1000L) {
            String.format(Locale.US, "%.1f GB", mb / 1024.0)
        } else {
            "$mb MB"
        }
    }

    fun formatMemoryTotalGb(mb: Long): String {
        return if (mb >= 1024L) {
            val gb = mb / 1024.0
            if (gb % 1.0 == 0.0 || gb >= 10.0) {
                String.format(Locale.US, "%.0f GB", gb)
            } else {
                String.format(Locale.US, "%.1f GB", gb)
            }
        } else {
            "$mb MB"
        }
    }

    fun formatRelativeTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (timestampMs <= 0L) return "just now"
        val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        return when {
            minutes < 1L -> "just now"
            minutes < 60L -> "$minutes min ago"
            minutes < 1_440L -> {
                val hours = minutes / 60L
                if (hours == 1L) "1 hr ago" else "$hours hr ago"
            }
            else -> {
                val days = minutes / 1_440L
                if (days == 1L) "1 day ago" else "$days days ago"
            }
        }
    }

    fun formatClipboardSource(direction: String, timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        val origin = when (direction) {
            "desktop" -> "From PC"
            "phone" -> "From phone"
            else -> "Clipboard"
        }
        return if (timestampMs > 0L) {
            "$origin · ${formatRelativeTime(timestampMs, nowMs)}"
        } else {
            origin
        }
    }

    fun filterNearbyUnpaired(
        discovered: List<DiscoveredDeck>,
        pairedDaemonIds: Set<String>
    ): List<DiscoveredDeck> {
        return discovered.filter { deck ->
            deck.daemonId.isEmpty() || deck.daemonId !in pairedDaemonIds
        }
    }

    fun extractHostDisplay(endpoint: String): String {
        return endpoint
            .removePrefix("wss://")
            .removePrefix("ws://")
            .substringBefore("/")
            .substringBefore(":")
            .ifBlank { endpoint }
    }
}
