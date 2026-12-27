package dev.desx.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AUI-01: Activity recreation after an explicit Disconnect must not auto-reconnect or flip
 * HOME -> CONTROL until the user connects again.
 */
class LaunchPolicyTest {

    @Test
    fun explicitDisconnectSurvivesActivityRecreation() {
        val decision = LaunchPolicy.resolveLaunchDecision(
            hasPairedDeck = true,
            isUserDisconnected = true,
            connectionStatus = ConnectionStatus.DISCONNECTED,
            currentScreenIsHome = true
        )
        assertFalse(decision.showControl)
        assertFalse(decision.autoConnect)
        assertTrue(decision.isNoOp)
    }

    @Test
    fun explicitDisconnectKeepsUserDisconnectedEvenWhileConnectingOrConnected() {
        // The flag is authoritative: any status must not be reversed by recreation alone.
        for (status in ConnectionStatus.values()) {
            val decision = LaunchPolicy.resolveLaunchDecision(
                hasPairedDeck = true,
                isUserDisconnected = true,
                connectionStatus = status,
                currentScreenIsHome = true
            )
            assertFalse("status=$status", decision.autoConnect)
            assertFalse("status=$status", decision.showControl)
        }
    }

    @Test
    fun coldLaunchWithPairedDeckAndNoExplicitDisconnectConnects() {
        val decision = LaunchPolicy.resolveLaunchDecision(
            hasPairedDeck = true,
            isUserDisconnected = false,
            connectionStatus = ConnectionStatus.DISCONNECTED,
            currentScreenIsHome = true
        )
        assertTrue(decision.autoConnect)
        assertTrue(decision.showControl)
    }

    @Test
    fun explicitUserConnectResetsFlagSoLaunchDecisionAllowsConnectAgain() {
        // DeckSession.connect() -> resetUserDisconnect() flips the flag before any relaunch.
        val decision = LaunchPolicy.resolveLaunchDecision(
            hasPairedDeck = true,
            isUserDisconnected = false,
            connectionStatus = ConnectionStatus.DISCONNECTED,
            currentScreenIsHome = false
        )
        assertTrue(decision.autoConnect)
        assertFalse("already on CONTROL", decision.showControl)
    }

    @Test
    fun connectedOrConnectingLaunchDoesNotCallConnectAgain() {
        for (status in listOf(
            ConnectionStatus.CONNECTED,
            ConnectionStatus.CONNECTING,
            ConnectionStatus.AUTHENTICATING,
            ConnectionStatus.RECONNECTING,
            ConnectionStatus.AUTH_FAILED
        )) {
            val decision = LaunchPolicy.resolveLaunchDecision(
                hasPairedDeck = true,
                isUserDisconnected = false,
                connectionStatus = status,
                currentScreenIsHome = true
            )
            assertFalse("status=$status", decision.autoConnect)
            assertTrue("HOME -> CONTROL still shows the live session for $status", decision.showControl)
        }
    }

    @Test
    fun noPairedDeckIsAlwaysANoOp() {
        val decision = LaunchPolicy.resolveLaunchDecision(
            hasPairedDeck = false,
            isUserDisconnected = false,
            connectionStatus = ConnectionStatus.DISCONNECTED,
            currentScreenIsHome = true
        )
        assertFalse(decision.showControl)
        assertFalse(decision.autoConnect)
    }

    @Test
    fun decisionDataClassEquality() {
        assertEquals(
            LaunchPolicy.LaunchDecision(showControl = true, autoConnect = false),
            LaunchPolicy.resolveLaunchDecision(true, false, ConnectionStatus.CONNECTED, true)
        )
    }
}
