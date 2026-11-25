package com.example.services

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

enum class AudioDeviceKind {
    PHONE_MIC,
    BLUETOOTH,
    WIRED_HEADSET,
    USB
}

data class AudioInputDeviceOption(
    val deviceId: Int?,
    val title: String,
    val subtitle: String,
    val kind: AudioDeviceKind,
    val isAvailable: Boolean = true
)

interface AudioInputDeviceSource {
    fun listAvailableInputs(): List<AudioInputDeviceOption>
}

object DefaultPhoneOnlyInputSource : AudioInputDeviceSource {
    override fun listAvailableInputs(): List<AudioInputDeviceOption> = listOf(
        AudioInputDeviceOption(
            deviceId = null,
            title = "Phone microphone",
            subtitle = "Built-in · Default",
            kind = AudioDeviceKind.PHONE_MIC,
            isAvailable = true
        )
    )
}

class AndroidAudioInputDeviceManager(
    context: Context
) : AudioInputDeviceSource {

    private val appContext = context.applicationContext

    override fun listAvailableInputs(): List<AudioInputDeviceOption> {
        val defaultOption = AudioInputDeviceOption(
            deviceId = null,
            title = "Phone microphone",
            subtitle = "Built-in · Default",
            kind = AudioDeviceKind.PHONE_MIC,
            isAvailable = true
        )

        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return listOf(defaultOption)

        val externalDevices = mutableListOf<AudioInputDeviceOption>()
        val seenKeys = HashSet<String>()

        runCatching {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            for (device in devices) {
                if (!device.isSource) continue
                val mapped = mapDeviceInfo(device) ?: continue
                val key = "${mapped.kind}:${mapped.title}"
                if (seenKeys.add(key)) {
                    externalDevices += mapped
                }
            }
        }

        return listOf(defaultOption) + externalDevices
    }

    private fun mapDeviceInfo(device: AudioDeviceInfo): AudioInputDeviceOption? {
        val rawName = device.productName?.toString()?.trim().orEmpty()
        val type = device.type

        return when {
            type == AudioDeviceInfo.TYPE_BUILTIN_MIC ||
                type == AudioDeviceInfo.TYPE_TELEPHONY -> {
                // Represented by the primary "Phone microphone" Built-in · Default option
                null
            }
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                AudioInputDeviceOption(
                    deviceId = device.id,
                    title = rawName.ifBlank { "Bluetooth headset" },
                    subtitle = "Connected device · Bluetooth",
                    kind = AudioDeviceKind.BLUETOOTH
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                type == AudioDeviceInfo.TYPE_BLE_HEADSET -> {
                AudioInputDeviceOption(
                    deviceId = device.id,
                    title = rawName.ifBlank { "Bluetooth LE headset" },
                    subtitle = "Connected device · Bluetooth LE",
                    kind = AudioDeviceKind.BLUETOOTH
                )
            }
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> {
                AudioInputDeviceOption(
                    deviceId = device.id,
                    title = rawName.ifBlank { "Wired headset" },
                    subtitle = "Connected device · Wired",
                    kind = AudioDeviceKind.WIRED_HEADSET
                )
            }
            type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && type == AudioDeviceInfo.TYPE_USB_HEADSET) -> {
                AudioInputDeviceOption(
                    deviceId = device.id,
                    title = rawName.ifBlank { "USB microphone" },
                    subtitle = "Connected device · USB",
                    kind = AudioDeviceKind.USB
                )
            }
            else -> null
        }
    }
}
