package dev.desx.audio

import android.media.AudioDeviceInfo
import dev.desx.model.AudioBridgeStateData
import dev.desx.model.HeadsetInfoData
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioBridgeTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun classifyOutputDeviceTypes() {
        assertEquals("bluetooth", classifyOutputDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals("bluetooth", classifyOutputDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals("usb", classifyOutputDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals("usb", classifyOutputDeviceType(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertEquals("wired", classifyOutputDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals("wired", classifyOutputDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertNull(classifyOutputDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertNull(classifyOutputDeviceType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
    }

    @Test
    fun selectPreferredHeadsetPrioritizesBluetoothOverUsbOverWired() {
        assertFalse(selectPreferredHeadset(emptyList()).connected)

        val candidates = listOf(
            Triple("wired", "3.5mm Earphones", AudioDeviceInfo.TYPE_WIRED_HEADPHONES),
            Triple("usb", "USB DAC", AudioDeviceInfo.TYPE_USB_HEADSET),
            Triple("bluetooth", "AirBass Earbuds", AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        )
        val btWin = selectPreferredHeadset(candidates)
        assertTrue(btWin.connected)
        assertEquals("bluetooth", btWin.deviceType)
        assertEquals("AirBass Earbuds", btWin.deviceName)

        val usbWin = selectPreferredHeadset(candidates.dropLast(1))
        assertEquals("usb", usbWin.deviceType)
        assertEquals("USB DAC", usbWin.deviceName)

        val wiredWin = selectPreferredHeadset(candidates.take(1))
        assertEquals("wired", wiredWin.deviceType)
        assertEquals("3.5mm Earphones", wiredWin.deviceName)
    }

    @Test
    fun boundedPacketQueueDropsOldestWhenFull() {
        val q = BoundedPacketQueue(maxPackets = 3)
        assertTrue(q.push(byteArrayOf(1)))
        assertTrue(q.push(byteArrayOf(2)))
        assertTrue(q.push(byteArrayOf(3)))
        assertFalse(q.push(byteArrayOf(4)))
        assertEquals(3, q.size())
        assertEquals(2.toByte(), q.poll()!![0])
        assertEquals(3.toByte(), q.poll()!![0])
        assertEquals(4.toByte(), q.poll()!![0])
        assertNull(q.poll())
    }

    @Test
    fun audioBridgeStateJsonRoundTrip() {
        val original = AudioBridgeStateData(
            autoEnabled = true,
            activeDirection = "pc_to_phone",
            manualOverride = null,
            mutePcSpeakers = true,
            bitrateKbps = 96,
            pcHeadset = HeadsetInfoData(connected = false, deviceType = "none", deviceName = null),
            phoneHeadset = HeadsetInfoData(connected = true, deviceType = "bluetooth", deviceName = "Buds"),
            projectionReady = false,
            status = "streaming",
            error = null
        )
        val encoded = json.encodeToString(original)
        assertTrue(encoded.contains("\"active_direction\":\"pc_to_phone\""))
        assertTrue(encoded.contains("\"mute_pc_speakers\":true"))
        val decoded = json.decodeFromString<AudioBridgeStateData>(encoded)
        assertEquals(original, decoded)
    }
}
