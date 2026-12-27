package dev.desx.connection

/**
 * Pure policy for the screen-share / Android Wireless Debugging confirmation gate
 * (ACONN-04 / AFEAT-01 / AUI-03).
 *
 * Screen share needs Android Developer Options + Wireless Debugging on the phone. Enabling
 * them is a security-relevant device mutation, so it requires explicit user confirmation and
 * is always restored afterwards. Surfaces without a dialog surface (Quick Settings tile,
 * home-screen widget) must never mutate settings on their own.
 */
object ScreenShareAdbPolicy {

    enum class StartAction {
        /** No device mutation needed: send `screen_share_start` right away. */
        START_DIRECTLY,

        /** Android settings would have to be flipped on: show the confirmation dialog first. */
        SHOW_CONFIRMATION
    }

    /**
     * True when starting screen share would require an explicit confirmation because the app
     * can write secure settings (so it *could* enable Developer Options / Wireless Debugging)
     * and Wireless Debugging is currently off. When the permission is missing nothing can be
     * mutated, so no confirmation/disclosure is needed.
     */
    fun requiresConfirmation(
        hasWriteSecureSettings: Boolean,
        isWirelessDebuggingEnabled: Boolean
    ): Boolean = hasWriteSecureSettings && !isWirelessDebuggingEnabled

    /** Dialog-bearing surfaces (ControlScreen): start directly or ask for confirmation. */
    fun startAction(requiresConfirmation: Boolean): StartAction =
        if (requiresConfirmation) StartAction.SHOW_CONFIRMATION else StartAction.START_DIRECTLY

    /**
     * Dialog-less surfaces (QS tile, widget) may only start when no settings mutation is
     * needed and the deck is connected; otherwise they must show a message and write nothing.
     */
    fun unconfirmedStartAllowed(isConnected: Boolean, requiresConfirmation: Boolean): Boolean =
        isConnected && !requiresConfirmation
}
