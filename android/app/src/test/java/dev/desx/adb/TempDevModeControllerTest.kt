package dev.desx.adb

import dev.desx.connection.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TempDevModeControllerTest {

    private class FakeGateway(
        var permission: Boolean = true,
        var dev: Boolean = true,
        var adb: Boolean = true,
        var adbWifi: Boolean = true,
        val clearsAdbOnDevDisable: Boolean = false
    ) : DevSettingsGateway {
        override fun hasWriteSecureSettings(): Boolean = permission
        override fun isDeveloperOptionsEnabled(): Boolean = dev
        override fun setDeveloperOptionsEnabled(enabled: Boolean): Result<Unit> {
            dev = enabled
            if (!enabled && clearsAdbOnDevDisable) {
                adb = false
            }
            return Result.success(Unit)
        }
        override fun isUsbDebuggingEnabled(): Boolean = adb
        override fun setUsbDebuggingEnabled(enabled: Boolean): Result<Unit> {
            adb = enabled
            return Result.success(Unit)
        }
        override fun isWirelessDebuggingEnabled(): Boolean = adbWifi
        override fun setWirelessDebuggingEnabled(enabled: Boolean): Result<Unit> {
            adbWifi = enabled
            return Result.success(Unit)
        }
    }

    private class FakeStore(
        override var enabled: Boolean = false,
        override var restoreUsbDebugging: Boolean = false
    ) : TempDevModeStore

    private class FakeScheduler : TempDevModeScheduler {
        var lastDelayMs: Long? = null
        private var pendingTask: (() -> Unit)? = null
        var cancelledCount = 0

        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            lastDelayMs = delayMs
            pendingTask = task
            return {
                if (pendingTask === task) {
                    pendingTask = null
                    cancelledCount++
                }
            }
        }

        val hasPending: Boolean get() = pendingTask != null

        fun firePending() {
            val task = pendingTask ?: return
            pendingTask = null
            task()
        }
    }

    @Test
    fun enablesOnConnectAndDisablesImmediatelyOnUserDisconnect() {
        val gateway = FakeGateway(dev = false, adb = false, adbWifi = false)
        val store = FakeStore(enabled = true, restoreUsbDebugging = true)
        val scheduler = FakeScheduler()
        var wirelessDisabledReports = 0
        val controller = TempDevModeController(gateway, store, scheduler) {
            wirelessDisabledReports++
        }

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        assertTrue(gateway.dev)
        assertTrue(gateway.adb)
        assertFalse(store.restoreUsbDebugging)

        gateway.adbWifi = true
        controller.onUserDisconnect()
        assertFalse(gateway.dev)
        assertFalse(gateway.adb)
        assertFalse(gateway.adbWifi)
        assertTrue(store.restoreUsbDebugging)
        assertEquals(1, wirelessDisabledReports)
        assertFalse(scheduler.hasPending)
    }

    @Test
    fun restoresUsbDebuggingOnReconnectWhenOemClearedIt() {
        val gateway = FakeGateway(dev = true, adb = true, adbWifi = false, clearsAdbOnDevDisable = true)
        val store = FakeStore(enabled = true)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        controller.onUserDisconnect()
        assertFalse(gateway.dev)
        assertFalse(gateway.adb)
        assertTrue(store.restoreUsbDebugging)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        assertTrue(gateway.dev)
        assertTrue(gateway.adb)
        assertFalse(store.restoreUsbDebugging)
    }

    @Test
    fun doesNotEnableUsbDebuggingIfUserHadItOff() {
        val gateway = FakeGateway(dev = true, adb = false, adbWifi = true)
        val store = FakeStore(enabled = true)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        controller.onUserDisconnect()
        assertFalse(store.restoreUsbDebugging)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        assertTrue(gateway.dev)
        assertFalse(gateway.adb)
    }

    @Test
    fun debouncesUnexpectedDisconnectFor30SecondsAndCancelsOnReconnect() {
        val gateway = FakeGateway(dev = true, adb = true, adbWifi = true)
        val store = FakeStore(enabled = true)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        controller.onConnectionStatusChanged(ConnectionStatus.RECONNECTING, isUserDisconnected = false)

        assertEquals(30_000L, scheduler.lastDelayMs)
        assertTrue(scheduler.hasPending)
        assertTrue(gateway.dev)

        // Reconnect before timer expires cancels disable.
        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        assertFalse(scheduler.hasPending)
        assertEquals(1, scheduler.cancelledCount)
        assertTrue(gateway.dev)

        // Another unexpected drop fires after 30s.
        controller.onConnectionStatusChanged(ConnectionStatus.DISCONNECTED, isUserDisconnected = false)
        assertTrue(scheduler.hasPending)
        assertTrue(gateway.dev)
        scheduler.firePending()
        assertFalse(gateway.dev)
        assertFalse(gateway.adb)
        assertFalse(gateway.adbWifi)
    }

    @Test
    fun coldStartReconcileDisablesWhenDisconnected() {
        val gateway = FakeGateway(dev = true, adb = true, adbWifi = true)
        val store = FakeStore(enabled = true)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        controller.reconcileInitial(ConnectionStatus.DISCONNECTED)
        assertFalse(gateway.dev)
        assertFalse(gateway.adb)
        assertFalse(gateway.adbWifi)
        assertTrue(store.restoreUsbDebugging)
    }

    @Test
    fun deferredColdStartReconcileWaitsForGraceTimerAndCancelsOnAutoReconnect() {
        val gateway = FakeGateway(dev = true, adb = true, adbWifi = true)
        val store = FakeStore(enabled = true)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        controller.reconcileInitial(ConnectionStatus.DISCONNECTED, deferWhenDisconnected = true)
        assertEquals(30_000L, scheduler.lastDelayMs)
        assertTrue(scheduler.hasPending)
        assertTrue(gateway.dev)
        assertTrue(gateway.adb)

        // Initial StateFlow replay of DISCONNECTED must not disable immediately or duplicate the timer.
        controller.onConnectionStatusChanged(ConnectionStatus.DISCONNECTED, isUserDisconnected = false)
        assertTrue(scheduler.hasPending)
        assertTrue(gateway.dev)

        // Auto-reconnect cancels timer without flapping ADB.
        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        assertFalse(scheduler.hasPending)
        assertEquals(1, scheduler.cancelledCount)
        assertTrue(gateway.dev)
        assertTrue(gateway.adb)

        // If a deferred cold start never reconnects, timer still disables after 30s.
        controller.reconcileInitial(ConnectionStatus.DISCONNECTED, deferWhenDisconnected = true)
        assertTrue(scheduler.hasPending)
        scheduler.firePending()
        assertFalse(gateway.dev)
        assertFalse(gateway.adb)
        assertFalse(gateway.adbWifi)
    }

    @Test
    fun togglingOnWhileDisconnectedDisablesImmediately() {
        val gateway = FakeGateway(dev = true, adb = true, adbWifi = true)
        val store = FakeStore(enabled = false)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        val res = controller.setEnabled(enabled = true, isCurrentlyConnected = false)
        assertTrue(res.isSuccess)
        assertTrue(controller.isEnabled.value)
        assertFalse(gateway.dev)
        assertFalse(gateway.adb)
        assertFalse(gateway.adbWifi)
    }

    @Test
    fun togglingOffCancelsPendingTimerAndLeavesDeviceUntouched() {
        val gateway = FakeGateway(dev = true, adb = true, adbWifi = true)
        val store = FakeStore(enabled = true)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        controller.onConnectionStatusChanged(ConnectionStatus.CONNECTED, isUserDisconnected = false)
        controller.onConnectionStatusChanged(ConnectionStatus.RECONNECTING, isUserDisconnected = false)
        assertTrue(scheduler.hasPending)

        val res = controller.setEnabled(enabled = false, isCurrentlyConnected = false)
        assertTrue(res.isSuccess)
        assertFalse(controller.isEnabled.value)
        assertFalse(scheduler.hasPending)
        assertTrue(gateway.dev)
        assertTrue(gateway.adb)
        assertTrue(gateway.adbWifi)
    }

    @Test
    fun missingPermissionRefusesEnableAndNeverMutatesSettings() {
        val gateway = FakeGateway(permission = false, dev = true, adb = true, adbWifi = true)
        val store = FakeStore(enabled = false)
        val scheduler = FakeScheduler()
        val controller = TempDevModeController(gateway, store, scheduler)

        val res = controller.setEnabled(enabled = true, isCurrentlyConnected = false)
        assertTrue(res.isFailure)
        assertFalse(store.enabled)
        assertFalse(controller.isEnabled.value)
        assertTrue(gateway.dev)
        assertTrue(gateway.adb)
        assertTrue(gateway.adbWifi)
    }

    @Test
    fun parsesPermissionMonitoringProperty() {
        assertEquals(true, WirelessAdbManager.parsePermissionMonitoringDisabled("false"))
        assertEquals(true, WirelessAdbManager.parsePermissionMonitoringDisabled(" 0 "))
        assertEquals(false, WirelessAdbManager.parsePermissionMonitoringDisabled("true"))
        assertEquals(false, WirelessAdbManager.parsePermissionMonitoringDisabled("1"))
        assertEquals(null, WirelessAdbManager.parsePermissionMonitoringDisabled(""))
        assertEquals(null, WirelessAdbManager.parsePermissionMonitoringDisabled(null))
        assertEquals(null, WirelessAdbManager.parsePermissionMonitoringDisabled("unknown"))
    }
}
