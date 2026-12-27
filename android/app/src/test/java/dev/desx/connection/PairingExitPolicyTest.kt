package dev.desx.connection

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * AUI-02: leaving SCAN via Back or PairingScreen Cancel must not disconnect an already-active
 * connection unless this visit started a pairing connect.
 */
class PairingExitPolicyTest {

    @Test
    fun backFromScanWithoutPairingKeepsTheLiveConnection() {
        assertEquals(PairingExitPolicy.ExitAction.KEEP_CONNECTION, PairingExitPolicy.onBack(false))
    }

    @Test
    fun cancelWithoutPairingKeepsConnection() {
        assertEquals(PairingExitPolicy.ExitAction.KEEP_CONNECTION, PairingExitPolicy.onCancelPairing(false))
    }

    @Test
    fun backFromScanAfterPairingStartedDisconnectsThePairingSession() {
        assertEquals(PairingExitPolicy.ExitAction.DISCONNECT_SESSION, PairingExitPolicy.onBack(true))
    }

    @Test
    fun cancelAfterPairingStartedDisconnectsThePairingSession() {
        assertEquals(PairingExitPolicy.ExitAction.DISCONNECT_SESSION, PairingExitPolicy.onCancelPairing(true))
    }

    @Test
    fun backAndCancelAgreeForEveryVisitState() {
        for (pairingStarted in listOf(false, true)) {
            assertEquals(
                "pairingStarted=$pairingStarted",
                PairingExitPolicy.onBack(pairingStarted),
                PairingExitPolicy.onCancelPairing(pairingStarted)
            )
        }
    }
}
