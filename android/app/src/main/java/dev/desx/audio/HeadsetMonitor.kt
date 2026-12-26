package dev.desx.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PhoneHeadsetState(
    val connected: Boolean = false,
    val deviceType: String = "none",
    val deviceName: String? = null
)

internal fun classifyOutputDeviceType(type: Int): String? = when (type) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth"
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE -> "usb"
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
    else -> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) {
            "bluetooth"
        } else {
            null
        }
    }
}

internal fun selectPreferredHeadset(candidates: List<Triple<String, String?, Int>>): PhoneHeadsetState {
    if (candidates.isEmpty()) return PhoneHeadsetState()
    val priority = { type: String ->
        when (type) {
            "bluetooth" -> 0
            "usb" -> 1
            "wired" -> 2
            else -> 3
        }
    }
    val best = candidates.minByOrNull { priority(it.first) } ?: return PhoneHeadsetState()
    return PhoneHeadsetState(
        connected = true,
        deviceType = best.first,
        deviceName = best.second?.takeIf { it.isNotBlank() }
    )
}

/**
 * Event-driven monitor for wired/wireless headsets connected to the Android device.
 * Uses [AudioManager.registerAudioDeviceCallback] with zero polling.
 */
class HeadsetMonitor(
    context: Context,
    private val onChanged: (PhoneHeadsetState) -> Unit = {}
) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(PhoneHeadsetState())
    val state: StateFlow<PhoneHeadsetState> = _state.asStateFlow()

    private var registered = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }
    }

    fun start() {
        if (registered) return
        registered = true
        audioManager.registerAudioDeviceCallback(callback, handler)
        refresh(forceNotify = true)
    }

    fun stop() {
        if (!registered) return
        registered = false
        audioManager.unregisterAudioDeviceCallback(callback)
    }

    fun refresh(forceNotify: Boolean = false) {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val candidates = outputs.mapNotNull { dev ->
            val kind = classifyOutputDeviceType(dev.type) ?: return@mapNotNull null
            Triple(kind, dev.productName?.toString(), dev.type)
        }
        val next = selectPreferredHeadset(candidates)
        val changed = _state.value != next
        _state.value = next
        if (changed || forceNotify) {
            onChanged(next)
        }
    }
}
