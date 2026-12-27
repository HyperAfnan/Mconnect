package dev.desx.adb

import dev.desx.connection.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the feature-scoped temporary enablement added for
 * ACONN-04 / AFEAT-01 / AUI-03 (confirm + restore policy).
 */
class TempDevModeFeatureTest {

    private class FakeGateway(
        var permission: Boolean = true,
        var dev: Boolean = false,
        var adb: Boolean = false,
        var adbWifi: Boolean = false
    ) : DevSettingsGateway {
        val writes = mutableListOf<String>()
        override fun hasWriteSecureSettings(): Boolean = permission
        override fun isDeveloperOptionsEnabled(): Boolean = dev
        override fun setDeveloperOptionsEnabled(enabled: Boolean): Result<Unit> {
            writes += "dev=$enabled"
            dev = enabled
            return Result.success(Unit)
        }
        override fun isUsbDebuggingEnabled(): Boolean = adb
        override fun setUsbDebuggingEnabled(enabled: Boolean): Result<Unit> {
            writes += "usb=$enabled"
            adb = enabled
            return Result.success(Unit)
        }
        override fun isWirelessDebuggingEnabled(): Boolean = adbWifi
        override fun setWirelessDebuggingEnabled(enabled: Boolean): Result<Unit> {
            writes += "wifi=$enabled"
            adbWifi = enabled
            return Result.success(Unit)
        }
    }

    /**
     * In-memory store that behaves like the SharedPreferences-backed store: records live on the
     * store instance, so a second controller sharing the same store mimics a process restart.
     */
    private class FakeFeatureStore(
        override var enabled: Boolean = false,
        override var restoreUsbDebugging: Boolean = false
    ) : TempDevModeStore {
        val records = mutableMapOf<String, TempDevFeatureRecord>()
        override fun readFeatureRecord(feature: String): TempDevFeatureRecord? = records[feature]
        override fun writeFeatureRecord(feature: String, record: TempDevFeatureRecord?) {
            if (record == null) records.remove(feature) else records[feature] = record
        }
    }

    private class FakeScheduler : TempDevModeScheduler {
        var pending: (() -> Unit)? = null
        var lastDelayMs: Long? = null
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            lastDelayMs = delayMs
            pending = task
            return {
                if (pending === task) pending = null
            }
        }
        val hasPending: Boolean get() = pending != null
        fun firePending() {
            val task = pending ?: return
            pending = null
            task()
        }
    }

    private fun controller(
        gateway: FakeGateway,
        store: FakeFeatureStore,
        scheduler: FakeScheduler = FakeScheduler(),
        onWirelessAdbDisabled: (() -> Unit)? = null
    ) = TempDevModeController(gateway, store, scheduler, onWirelessAdbDisabled = onWirelessAdbDisabled)

    @Test
    fun screenShareEnableTurnsSettingsOnAndRestoreTurnsThemOffAgain() {
        val gateway = FakeGateway(dev = false, adbWifi = false)
        val store = FakeFeatureStore()
        val controller = controller(gateway, store)

        val res = controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertTrue(res.isSuccess)
        val record = res.getOrThrow()
        assertTrue(record.enabledDeveloperOptions)
        assertTrue(record.enabledWirelessDebugging)
        assertFalse(record.hadDeveloperOptions)
        assertFalse(record.hadWirelessDebugging)
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)
        assertNotNull(store.records[TempDevFeatures.SCREEN_SHARE])

        assertTrue(controller.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE))
        assertFalse(gateway.dev)
        assertFalse(gateway.adbWifi)
        assertNull(store.records[TempDevFeatures.SCREEN_SHARE])
    }

    @Test
    fun restorePreservesSettingsTheUserAlreadyHadOn() {
        val gateway = FakeGateway(dev = true, adbWifi = true)
        val store = FakeFeatureStore()
        val controller = controller(gateway, store)

        val res = controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertTrue(res.isSuccess)
        val record = res.getOrThrow()
        assertFalse(record.enabledDeveloperOptions)
        assertFalse(record.enabledWirelessDebugging)
        assertTrue(record.hadDeveloperOptions)
        assertTrue(record.hadWirelessDebugging)
        assertTrue(gateway.writes.isEmpty())

        controller.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)
        assertTrue(gateway.writes.isEmpty())
        assertFalse(controller.hasActiveFeatureRecord(TempDevFeatures.SCREEN_SHARE))
    }

    @Test
    fun restoreOnlyDisablesWirelessDebuggingWhenDeveloperOptionsWereAlreadyOn() {
        val gateway = FakeGateway(dev = true, adbWifi = false)
        val store = FakeFeatureStore()
        val controller = controller(gateway, store)

        controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)

        controller.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertTrue("user's own Developer Options must stay on", gateway.dev)
        assertFalse("Wireless Debugging was enabled by the feature", gateway.adbWifi)
    }

    @Test
    fun restoreOnlyDisablesDeveloperOptionsWhenWirelessDebuggingWasAlreadyOn() {
        val gateway = FakeGateway(dev = false, adbWifi = true)
        val store = FakeFeatureStore()
        val controller = controller(gateway, store)

        controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)

        controller.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertFalse("Developer Options was enabled by the feature", gateway.dev)
        assertTrue("user's own Wireless Debugging must stay on", gateway.adbWifi)
    }

    @Test
    fun persistedRecordRestoresThroughAFreshControllerInstance() {
        val gateway = FakeGateway(dev = false, adbWifi = false)
        val store = FakeFeatureStore()
        val first = controller(gateway, store)
        first.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)

        // Process death: a brand new controller reads the persisted record from the same store.
        val second = controller(gateway, FakeFeatureStore().also { it.records.putAll(store.records) })
        assertTrue(second.hasActiveFeatureRecord(TempDevFeatures.SCREEN_SHARE))
        assertTrue(second.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE))
        assertFalse(gateway.dev)
        assertFalse(gateway.adbWifi)
    }

    @Test
    fun coldStartReconcileRestoresPersistedFeatureEnablement() {
        val gateway = FakeGateway(dev = false, adbWifi = false)
        val store = FakeFeatureStore()
        controller(gateway, store).ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)

        val restarted = controller(gateway, store)
        restarted.reconcileInitial(ConnectionStatus.DISCONNECTED, deferWhenDisconnected = true)
        assertFalse(gateway.dev)
        assertFalse(gateway.adbWifi)
        assertFalse(restarted.hasActiveFeatureRecord(TempDevFeatures.SCREEN_SHARE))
    }

    @Test
    fun doesNotDisableDeveloperOptionsOwnedByArmedTemporaryDeveloperMode() {
        val gateway = FakeGateway(dev = false, adbWifi = false)
        val store = FakeFeatureStore(enabled = true)
        val controller = controller(gateway, store)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        assertTrue(gateway.dev)

        controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        controller.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertTrue("temp-dev-mode keeps Developer Options on while armed", gateway.dev)
        assertFalse("feature enabled Wireless Debugging, so it is restored", gateway.adbWifi)
        assertFalse(controller.hasActiveFeatureRecord(TempDevFeatures.SCREEN_SHARE))
    }

    @Test
    fun missingPermissionRefusesFeatureEnableWithoutAnySettingsWrite() {
        val gateway = FakeGateway(permission = false, dev = false, adbWifi = false)
        val store = FakeFeatureStore()
        val controller = controller(gateway, store)

        val res = controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertTrue(res.isFailure)
        assertTrue(gateway.writes.isEmpty())
        assertFalse(controller.hasActiveFeatureRecord(TempDevFeatures.SCREEN_SHARE))
        assertNull(store.records[TempDevFeatures.SCREEN_SHARE])
    }

    @Test
    fun onUserDisconnectRestoresFeatureScopedEnablement() {
        val gateway = FakeGateway(dev = false, adbWifi = false)
        val store = FakeFeatureStore(enabled = false)
        val controller = controller(gateway, store)
        controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)

        controller.onUserDisconnect()
        assertFalse(gateway.dev)
        assertFalse(gateway.adbWifi)
        assertNull(store.records[TempDevFeatures.SCREEN_SHARE])
    }

    @Test
    fun sharedFeatureEnablementIsRestoredOnlyWhenTheLastFeatureReleases() {
        val gateway = FakeGateway(dev = false, adbWifi = false)
        val store = FakeFeatureStore()
        var wirelessDisabledReports = 0
        val controller = controller(gateway, store, onWirelessAdbDisabled = { wirelessDisabledReports++ })

        controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        // Wireless ADB feature sees both settings already on (enabled by screen share).
        val adbRecord = controller.ensureFeatureDevMode(TempDevFeatures.WIRELESS_ADB).getOrThrow()
        assertFalse(adbRecord.enabledDeveloperOptions)
        assertFalse(adbRecord.enabledWirelessDebugging)

        // Screen share stops while wireless ADB is still active: settings must stay on.
        assertTrue(controller.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE))
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)
        assertEquals(0, wirelessDisabledReports)
        assertTrue(controller.hasActiveFeatureRecord(TempDevFeatures.WIRELESS_ADB))

        // Wireless ADB tears down last: now the inherited restore obligation runs.
        assertTrue(controller.releaseFeatureDevMode(TempDevFeatures.WIRELESS_ADB))
        assertFalse(gateway.dev)
        assertFalse(gateway.adbWifi)
        assertEquals(1, wirelessDisabledReports)
    }

    @Test
    fun controllerDisableSupersedesFeatureEnablement() {
        val gateway = FakeGateway(dev = false, adbWifi = false)
        val store = FakeFeatureStore(enabled = true)
        val controller = controller(gateway, store)
        controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        assertTrue(gateway.dev)
        assertTrue(gateway.adbWifi)

        // User disconnect path when temp-dev-mode is also armed: disableNow() runs.
        controller.onConnectionStatusChanged(ConnectionStatus.DISCONNECTED, isUserDisconnected = true)
        assertFalse(gateway.dev)
        assertFalse(gateway.adbWifi)
        assertFalse(controller.hasActiveFeatureRecord(TempDevFeatures.SCREEN_SHARE))
    }

    @Test
    fun featureEnableCancelsPendingTempDevGraceDisableAndReleaseReArmsIt() {
        val gateway = FakeGateway(dev = true, adbWifi = true)
        val store = FakeFeatureStore(enabled = true)
        val scheduler = FakeScheduler()
        val controller = controller(gateway, store, scheduler)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        controller.onConnectionStatusChanged(ConnectionStatus.DISCONNECTED, isUserDisconnected = false)
        assertTrue(scheduler.hasPending)

        // A confirmed screen share enables prerequisites while the temp-dev grace timer is
        // pending; the timer must not flip the settings off under the feature.
        controller.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE).getOrThrow()
        assertFalse(scheduler.hasPending)

        // Releasing while still disconnected re-arms the grace timer to finish cleanup.
        controller.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
        assertTrue(scheduler.hasPending)
    }

    @Test
    fun explicitWirelessDebuggingWriteIsPermissionCheckedAndKeepsControllerAsWriter() {
        val noPermission = FakeGateway(permission = false, adbWifi = true)
        val denied = controller(noPermission, FakeFeatureStore()).setWirelessDebuggingExplicit(false)
        assertTrue(denied.isFailure)
        assertTrue(noPermission.adbWifi)
        assertTrue(noPermission.writes.isEmpty())

        val gateway = FakeGateway(adbWifi = true)
        val controller = controller(gateway, FakeFeatureStore())
        assertTrue(controller.setWirelessDebuggingExplicit(false).isSuccess)
        assertFalse(gateway.adbWifi)
        assertTrue(controller.setWirelessDebuggingExplicit(true).isSuccess)
        assertTrue(gateway.adbWifi)
    }
}
