package dev.desx.clipboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardEchoTrackerTest {

    @Test
    fun suppressesMatchingHashOnlyWithinTtl() {
        var now = 1_000L
        val tracker = ClipboardSyncManager.Companion.EchoHashTracker(ttlMs = 3_000L) { now }

        assertFalse(tracker.isSuppressed(42L))

        tracker.record(42L)
        assertTrue(tracker.isSuppressed(42L))
        assertFalse(tracker.isSuppressed(99L))

        now = 3_999L
        assertTrue(tracker.isSuppressed(42L))

        now = 4_000L
        assertFalse(tracker.isSuppressed(42L))
    }

    @Test
    fun overwritesPreviousHashAndResetsTtl() {
        var now = 100L
        val tracker = ClipboardSyncManager.Companion.EchoHashTracker(ttlMs = 3_000L) { now }

        tracker.record(1L)
        now = 2_000L
        tracker.record(2L)

        assertFalse(tracker.isSuppressed(1L))
        assertTrue(tracker.isSuppressed(2L))

        now = 4_999L
        assertTrue(tracker.isSuppressed(2L))

        now = 5_000L
        assertFalse(tracker.isSuppressed(2L))
    }
}
