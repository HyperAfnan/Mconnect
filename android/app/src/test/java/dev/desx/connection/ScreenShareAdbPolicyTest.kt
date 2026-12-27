package dev.desx.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ACONN-04 / AFEAT-01 / AUI-03: confirmation gate for screen share enabling Android
 * Developer Options + Wireless Debugging.
 */
class ScreenShareAdbPolicyTest {

    @Test
    fun wirelessDebuggingOffWithWritePermissionRequiresConfirmation() {
        assertTrue(ScreenShareAdbPolicy.requiresConfirmation(hasWriteSecureSettings = true, isWirelessDebuggingEnabled = false))
        assertEquals(
            ScreenShareAdbPolicy.StartAction.SHOW_CONFIRMATION,
            ScreenShareAdbPolicy.startAction(requiresConfirmation = true)
        )
    }

    @Test
    fun wirelessDebuggingAlreadyOnStartsWithoutAnyMutationOrDialog() {
        assertFalse(ScreenShareAdbPolicy.requiresConfirmation(hasWriteSecureSettings = true, isWirelessDebuggingEnabled = true))
        assertEquals(
            ScreenShareAdbPolicy.StartAction.START_DIRECTLY,
            ScreenShareAdbPolicy.startAction(requiresConfirmation = false)
        )
    }

    @Test
    fun withoutWriteSecureSettingsNothingCanBeMutatedSoNoConfirmationIsNeeded() {
        assertFalse(ScreenShareAdbPolicy.requiresConfirmation(hasWriteSecureSettings = false, isWirelessDebuggingEnabled = false))
        assertTrue(
            ScreenShareAdbPolicy.unconfirmedStartAllowed(isConnected = true, requiresConfirmation = false)
        )
    }

    @Test
    fun dialoglessSurfacesCannotStartWhenConfirmationWouldBeRequired() {
        assertFalse(
            ScreenShareAdbPolicy.unconfirmedStartAllowed(isConnected = true, requiresConfirmation = true)
        )
        assertTrue(
            ScreenShareAdbPolicy.unconfirmedStartAllowed(isConnected = true, requiresConfirmation = false)
        )
        assertFalse(
            ScreenShareAdbPolicy.unconfirmedStartAllowed(isConnected = false, requiresConfirmation = false)
        )
    }

    @Test
    fun fullStartDecisionMatrix() {
        data class Case(
            val permission: Boolean,
            val wifi: Boolean,
            val expectedConfirmation: Boolean,
            val expectedUnconfirmedStart: Boolean
        )
        val cases = listOf(
            Case(permission = true, wifi = false, expectedConfirmation = true, expectedUnconfirmedStart = false),
            Case(permission = true, wifi = true, expectedConfirmation = false, expectedUnconfirmedStart = true),
            Case(permission = false, wifi = false, expectedConfirmation = false, expectedUnconfirmedStart = true),
            Case(permission = false, wifi = true, expectedConfirmation = false, expectedUnconfirmedStart = true)
        )
        for (case in cases) {
            val confirm = ScreenShareAdbPolicy.requiresConfirmation(case.permission, case.wifi)
            assertEquals(
                "confirmation permission=${case.permission} wifi=${case.wifi}",
                case.expectedConfirmation,
                confirm
            )
            assertEquals(
                "unconfirmed start permission=${case.permission} wifi=${case.wifi}",
                case.expectedUnconfirmedStart,
                ScreenShareAdbPolicy.unconfirmedStartAllowed(isConnected = true, requiresConfirmation = confirm)
            )
        }
    }
}
