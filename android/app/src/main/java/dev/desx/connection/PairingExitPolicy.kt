package dev.desx.connection

/**
 * Pure decision for leaving the SCAN (PairingScreen) destination (AUI-02).
 *
 * Merely visiting the pairing screen and backing out must never tear down an existing
 * authenticated connection. A disconnect is only needed when the current SCAN visit actually
 * started a pairing connection (set when `onPairSuccess` begins the pairing connect); that
 * disconnect goes through `DeckSession.disconnect()` so foreground-service and temp-dev-mode
 * cleanup run, and navigation returns to `previousRoot` either way (CONTROL when the visit
 * started from a live connection).
 */
object PairingExitPolicy {

    enum class ExitAction {
        /** Preserve whatever connection exists and just navigate back. */
        KEEP_CONNECTION,

        /** The visit started a pairing connect: tear it down via `DeckSession.disconnect()`. */
        DISCONNECT_SESSION
    }

    /** Top-bar / system Back from SCAN. */
    fun onBack(pairingConnectionStarted: Boolean): ExitAction = actionFor(pairingConnectionStarted)

    /** PairingScreen's Cancel button (offered while a scanned pairing is pending). */
    fun onCancelPairing(pairingConnectionStarted: Boolean): ExitAction = actionFor(pairingConnectionStarted)

    private fun actionFor(pairingConnectionStarted: Boolean): ExitAction =
        if (pairingConnectionStarted) ExitAction.DISCONNECT_SESSION else ExitAction.KEEP_CONNECTION
}
