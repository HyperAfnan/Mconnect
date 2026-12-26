package dev.desx.ui

import dev.desx.model.DiscoveredDeck
import org.junit.Assert.assertEquals
import org.junit.Test

class V2FormattersTest {

    @Test
    fun formatMemoryMb_formatsMbAndGb() {
        assertEquals("640 MB", V2Formatters.formatMemoryMb(640))
        assertEquals("2.3 GB", V2Formatters.formatMemoryMb(2340))
        assertEquals("16 GB", V2Formatters.formatMemoryTotalGb(16384))
        assertEquals("7.5 GB", V2Formatters.formatMemoryTotalGb(7680))
    }

    @Test
    fun formatRelativeTime_formatsRanges() {
        val now = 500_000_000L
        assertEquals("just now", V2Formatters.formatRelativeTime(now - 20_000L, now))
        assertEquals("4 min ago", V2Formatters.formatRelativeTime(now - 4 * 60_000L, now))
        assertEquals("1 hr ago", V2Formatters.formatRelativeTime(now - 60 * 60_000L, now))
        assertEquals("3 hr ago", V2Formatters.formatRelativeTime(now - 3 * 60 * 60_000L, now))
        assertEquals("2 days ago", V2Formatters.formatRelativeTime(now - 2 * 1_440 * 60_000L, now))
    }

    @Test
    fun formatClipboardSource_mapsDirections() {
        val now = 5_000_000L
        assertEquals("From PC · just now", V2Formatters.formatClipboardSource("desktop", now, now))
        assertEquals("From phone · 12 min ago", V2Formatters.formatClipboardSource("phone", now - 12 * 60_000L, now))
        assertEquals("Clipboard", V2Formatters.formatClipboardSource("idle", 0L, now))
    }

    @Test
    fun filterNearbyUnpaired_excludesPairedDaemonIds() {
        val discovered = listOf(
            DiscoveredDeck("arch", "192.168.1.10", 8765, daemonId = "d1"),
            DiscoveredDeck("thinkpad", "192.168.1.22", 8765, daemonId = "d2"),
            DiscoveredDeck("media", "192.168.1.40", 8765, daemonId = "")
        )
        val result = V2Formatters.filterNearbyUnpaired(discovered, setOf("d1"))
        assertEquals(listOf("thinkpad", "media"), result.map { it.instanceName })
    }

    @Test
    fun extractHostDisplay_stripsSchemeAndPort() {
        assertEquals("192.168.1.14", V2Formatters.extractHostDisplay("wss://192.168.1.14:8765/ws"))
        assertEquals("192.168.1.22", V2Formatters.extractHostDisplay("192.168.1.22:8765"))
        assertEquals("192.168.1.31", V2Formatters.extractHostDisplay("192.168.1.31"))
    }
}
