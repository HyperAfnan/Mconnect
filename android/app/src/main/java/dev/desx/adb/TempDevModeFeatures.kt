package dev.desx.adb

/**
 * Identifiers for the feature-scoped temporary enablement handled by
 * [TempDevModeController] (ACONN-04 / AFEAT-01 / AUI-03).
 *
 * Each identifier names a feature that may need Android Developer Options and
 * Wireless Debugging enabled for its duration. The controller records the prior
 * device state under this key so it can restore only what that feature changed.
 */
object TempDevFeatures {
    const val SCREEN_SHARE = "screen_share"
    const val WIRELESS_ADB = "wireless_adb"
    val ALL: List<String> = listOf(SCREEN_SHARE, WIRELESS_ADB)
}

/**
 * Persisted record of the Android debugging settings a single feature flipped on,
 * so [TempDevModeController] can later restore only what that feature changed.
 *
 * `enabled*` tracks transitions this feature actually performed (`false -> true`).
 * `had*` keeps the prior values for diagnostics and to make sure settings the user
 * already had enabled are never turned off by a restore.
 */
data class TempDevFeatureRecord(
    val feature: String,
    val enabledDeveloperOptions: Boolean,
    val enabledWirelessDebugging: Boolean,
    val hadDeveloperOptions: Boolean,
    val hadWirelessDebugging: Boolean
)
