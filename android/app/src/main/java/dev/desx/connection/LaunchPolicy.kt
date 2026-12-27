package dev.desx.connection

/**
 * Pure launch-time policy for MainActivity's `LaunchedEffect(Unit)` (AUI-01).
 *
 * Activity recreation (rotation, theme change, keyboard, window resize) must not undo an
 * explicit user Disconnect. The user-disconnect flag set by `DeckSession.disconnect()` (and
 * carried by `DeckConnectionManager.isUserDisconnected`) suppresses both the automatic
 * reconnect and the HOME -> CONTROL flip until the user explicitly connects again
 * (`DeckSession.connect()` resets the flag).
 */
object LaunchPolicy {

    /**
     * Result of the launch effect's pairing-state evaluation.
     *
     * @property showControl move the restored screen from HOME to CONTROL.
     * @property autoConnect call `session.connect(paired)` for the stored deck.
     */
    data class LaunchDecision(
        val showControl: Boolean,
        val autoConnect: Boolean
    ) {
        val isNoOp: Boolean get() = !showControl && !autoConnect
    }

    /**
     * Decides what the Activity launch effect should do for a paired deck.
     *
     * Audio/preference loading is intentionally independent of this decision: it is idempotent
     * and always runs (it cannot reverse an explicit disconnect).
     */
    fun resolveLaunchDecision(
        hasPairedDeck: Boolean,
        isUserDisconnected: Boolean,
        connectionStatus: ConnectionStatus,
        currentScreenIsHome: Boolean
    ): LaunchDecision {
        if (!hasPairedDeck || isUserDisconnected) {
            return LaunchDecision(showControl = false, autoConnect = false)
        }
        return LaunchDecision(
            showControl = currentScreenIsHome,
            autoConnect = connectionStatus == ConnectionStatus.DISCONNECTED
        )
    }
}
