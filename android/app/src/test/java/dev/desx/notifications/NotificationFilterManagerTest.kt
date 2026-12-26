package dev.desx.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFilterManagerTest {

    @Test
    fun privacyModeRedactsTitleBodyAndSubtext() {
        val redacted = NotificationFilterManager.Companion.redactContent(
            privacyMode = true,
            title = "Bank OTP",
            body = "Your code is 123456",
            subtext = "alerts@bank.example"
        )
        assertEquals("", redacted.title)
        assertEquals("New notification", redacted.body)
        assertNull(redacted.subtext)

        val visible = NotificationFilterManager.Companion.redactContent(
            privacyMode = false,
            title = "Alice",
            body = "On my way",
            subtext = "Chat"
        )
        assertEquals("Alice", visible.title)
        assertEquals("On my way", visible.body)
        assertEquals("Chat", visible.subtext)
    }

    @Test
    fun debounceCachePrunesExpiredAndCapsSize() {
        var now = 1_000L
        val cache = NotificationFilterManager.Companion.NotificationDebounceCache(
            windowMs = 500L,
            maxEntries = 4
        ) { now }

        assertTrue(cache.shouldAllow("k1"))
        assertFalse(cache.shouldAllow("k1"))

        now = 1_500L
        assertTrue(cache.shouldAllow("k1"))

        now = 2_000L
        assertTrue(cache.shouldAllow("k2"))
        now = 2_050L
        assertTrue(cache.shouldAllow("k3"))
        now = 2_100L
        assertTrue(cache.shouldAllow("k4"))
        now = 2_150L
        assertTrue(cache.shouldAllow("k5"))
        assertTrue("cache must stay bounded", cache.size() <= 4)

        // Advance well past expiry cutoff and trigger prune
        now = 5_000L
        assertTrue(cache.shouldAllow("k6"))
        assertEquals(1, cache.size())
    }

    @Test
    fun forwardedTrackerFiltersRedundantRemovalsAndBoundsSize() {
        val tracker = NotificationFilterManager.Companion.ForwardedNotificationTracker(maxEntries = 2)

        assertFalse(tracker.consume("never-sent"))

        tracker.markForwarded("a")
        tracker.markForwarded("b")
        tracker.markForwarded("c")

        assertEquals(2, tracker.size())
        assertFalse(tracker.consume("a")) // evicted oldest
        assertTrue(tracker.consume("b"))
        assertFalse(tracker.consume("b")) // consumed once

        tracker.clear()
        assertEquals(0, tracker.size())
    }
}
