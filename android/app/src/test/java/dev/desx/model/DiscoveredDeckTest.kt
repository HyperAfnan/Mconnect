package dev.desx.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DiscoveredDeckTest {

    @Test
    fun testFormatEndpointRejectsLinkLocalAndScopeId() {
        assertNull(DiscoveredDeck.formatEndpoint("fe80::8a8:4fff:fe95:7846%wlan0", 8765))
        assertNull(DiscoveredDeck.formatEndpoint("fe80::8a8:4fff:fe95:7846", 8765))
        assertNull(DiscoveredDeck.formatEndpoint("[fe80::8a8:4fff:fe95:7846]", 8765))
        assertNull(DiscoveredDeck.formatEndpoint("", 8765))
        assertNull(DiscoveredDeck.formatEndpoint("192.168.29.224", 0))
        assertNull(DiscoveredDeck.formatEndpoint("192.168.29.224", 70000))
    }

    @Test
    fun testFormatEndpointFormatsIpv4AndBracketsGlobalIpv6() {
        assertEquals("192.168.29.224:8765", DiscoveredDeck.formatEndpoint("192.168.29.224", 8765))
        assertEquals("[fd00::1]:8765", DiscoveredDeck.formatEndpoint("fd00::1", 8765))
        assertEquals("[fd00::1]:8765", DiscoveredDeck.formatEndpoint("[fd00::1]", 8765))
    }

    @Test
    fun testIsValidEndpoint() {
        assertTrue(DiscoveredDeck.isValidEndpoint("192.168.29.224:8765"))
        assertTrue(DiscoveredDeck.isValidEndpoint("wss://192.168.29.224:8765"))
        assertTrue(DiscoveredDeck.isValidEndpoint("[fd00::1]:8765"))

        assertFalse(DiscoveredDeck.isValidEndpoint(""))
        assertFalse(DiscoveredDeck.isValidEndpoint("fe80::8a8:4fff:fe95:7846%wlan0:8765"))
        assertFalse(DiscoveredDeck.isValidEndpoint(":8a8:4fff:fe95:7846%wlan0:8765"))
        assertFalse(DiscoveredDeck.isValidEndpoint("fe80::8a8:4fff:fe95:7846:8765"))
        assertFalse(DiscoveredDeck.isValidEndpoint("[fe80::1]:8765"))
        assertFalse(DiscoveredDeck.isValidEndpoint("fd00::1:8765"))
        assertFalse(DiscoveredDeck.isValidEndpoint("192.168.29.224"))
    }

    @Test
    fun testPickBestHostAddressPrefersIpv4OverIpv6() {
        val ipv6LinkLocal = InetAddress.getByName("fe80::8a8:4fff:fe95:7846")
        val ipv6Global = InetAddress.getByName("2405:201:5012:5168::1")
        val ipv4 = InetAddress.getByName("192.168.29.224")

        assertEquals(
            "192.168.29.224",
            DiscoveredDeck.pickBestHostAddress(listOf(ipv6LinkLocal, ipv6Global, ipv4))
        )
        assertEquals(
            "2405:201:5012:5168:0:0:0:1",
            DiscoveredDeck.pickBestHostAddress(listOf(ipv6LinkLocal, ipv6Global))
        )
        assertNull(DiscoveredDeck.pickBestHostAddress(listOf(ipv6LinkLocal)))
    }

    @Test
    fun testExtractHostHandlesIpv4HostnameAndBracketedIpv6() {
        assertEquals("192.168.29.224", DiscoveredDeck.extractHost("192.168.29.224:8765"))
        assertEquals("192.168.29.224", DiscoveredDeck.extractHost("wss://192.168.29.224:8765/"))
        assertEquals("archlinux.local", DiscoveredDeck.extractHost("archlinux.local:8765"))
        assertEquals("archlinux.local", DiscoveredDeck.extractHost("archlinux.local"))
        assertEquals("fd00::1", DiscoveredDeck.extractHost("[fd00::1]:8765"))
        assertEquals("fd00::1", DiscoveredDeck.extractHost("wss://[fd00::1]:8765/"))

        assertNull(DiscoveredDeck.extractHost(""))
        assertNull(DiscoveredDeck.extractHost("[]"))
        assertNull(DiscoveredDeck.extractHost("[fd00::1"))
        assertNull(DiscoveredDeck.extractHost("[fe80::1%wlan0]:8765"))
        assertNull(DiscoveredDeck.extractHost("fd00::1"))
        assertNull(DiscoveredDeck.extractHost("fd00::1:8765"))
    }
}
