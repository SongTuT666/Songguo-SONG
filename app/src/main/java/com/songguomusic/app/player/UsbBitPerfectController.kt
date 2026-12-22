package com.songguomusic.app.player

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val USB_BIT_PERFECT_TAG = "SongguoUsbBitPerfect"

/**
 * Manages Android 14+ (API 34+) USB DAC Bit-Perfect exclusive mixer attributes
 * (`AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT`) so wired USB-C DACs receive
 * bit-exact native sample rates (44.1 / 48 / 88.2 / 96 / 176.4 / 192 kHz) without
 * Android AudioFlinger 48 kHz resampling or mixing.
 *
 * Completely safe no-op on Android < 14 and resilient to any OEM HAL rejection.
 */
internal class UsbBitPerfectController(
    context: Context,
) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mutableStatus = MutableStateFlow(UsbBitPerfectStatus())
    val status: StateFlow<UsbBitPerfectStatus> = mutableStatus.asStateFlow()

    private val lock = Any()
    @Volatile private var enabled = false
    @Volatile private var lastRequestedSampleRate = 48_000
    @Volatile private var lastRequestedChannels = 2
    @Volatile private var lastPureSpatialBypass = false
    private var activeDeviceId: Int? = null
    private var registeredCallback: AudioDeviceCallback? = null

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && audioManager != null) {
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    refreshDeviceState()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    refreshDeviceState()
                }
            }
            registeredCallback = callback
            runCatching {
                audioManager?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
            }
            refreshDeviceState()
        }
    }

    fun setEnabled(enable: Boolean, pureSpatialBypass: Boolean) {
        synchronized(lock) {
            enabled = enable
            lastPureSpatialBypass = pureSpatialBypass
            if (!enable) {
                clearPreferredAttributes()
            }
            refreshDeviceState()
        }
    }

    /**
     * Negotiates a matching Bit-Perfect USB mixer profile right before an [AudioTrack] opens.
     * Returns the matched [AudioDeviceInfo] + negotiated format if Bit-Perfect succeeded, else null.
     */
    fun configureForStream(
        sampleRateHz: Int,
        channelCount: Int,
        preferredBitDepth: Int,
        pureSpatialBypass: Boolean,
    ): UsbBitPerfectStatus = synchronized(lock) {
        lastRequestedSampleRate = sampleRateHz.coerceAtLeast(8_000)
        lastRequestedChannels = channelCount.coerceIn(1, 8)
        lastPureSpatialBypass = pureSpatialBypass

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || audioManager == null) {
            val empty = UsbBitPerfectStatus()
            mutableStatus.value = empty
            return@synchronized empty
        }
        configureApi34(audioManager, sampleRateHz, channelCount, preferredBitDepth, pureSpatialBypass)
    }

    fun refreshDeviceState() {
        synchronized(lock) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || audioManager == null) {
                mutableStatus.value = UsbBitPerfectStatus()
                return
            }
            configureApi34(
                audioManager,
                lastRequestedSampleRate,
                lastRequestedChannels,
                preferredBitDepth = 24,
                pureSpatialBypass = lastPureSpatialBypass,
            )
        }
    }

    fun clearPreferredAttributes() {
        synchronized(lock) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || audioManager == null) return
            clearPreferredAttributesApi34(audioManager)
        }
    }

    fun release() {
        synchronized(lock) {
            clearPreferredAttributes()
            val cb = registeredCallback ?: return
            registeredCallback = null
            runCatching { audioManager?.unregisterAudioDeviceCallback(cb) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun configureApi34(
        am: AudioManager,
        sampleRateHz: Int,
        channelCount: Int,
        preferredBitDepth: Int,
        pureSpatialBypass: Boolean,
    ): UsbBitPerfectStatus {
        val usbDevice = findUsbOutputDevice(am)
        if (usbDevice == null) {
            if (activeDeviceId != null) clearPreferredAttributesApi34(am)
            val disconnected = UsbBitPerfectStatus(usbConnected = false)
            mutableStatus.value = disconnected
            return disconnected
        }
        val deviceName = usbDevice.productName?.toString()?.takeIf { it.isNotBlank() } ?: "USB DAC"
        val supported = runCatching { am.getSupportedMixerAttributes(usbDevice) }.getOrNull().orEmpty()
        val bitPerfectList = supported.filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        if (bitPerfectList.isEmpty()) {
            val unsupported = UsbBitPerfectStatus(
                usbConnected = true,
                deviceName = deviceName,
                bitPerfectSupported = false,
                bitPerfectActive = false,
            )
            mutableStatus.value = unsupported
            return unsupported
        }

        if (!enabled) {
            if (activeDeviceId != null) clearPreferredAttributesApi34(am)
            val standby = UsbBitPerfectStatus(
                usbConnected = true,
                deviceName = deviceName,
                bitPerfectSupported = true,
                bitPerfectActive = false,
            )
            mutableStatus.value = standby
            return standby
        }

        val best = selectBestBitPerfectMixerAttributes(bitPerfectList, sampleRateHz, channelCount, preferredBitDepth)
        if (best == null) {
            clearPreferredAttributesApi34(am)
            val fallback = UsbBitPerfectStatus(
                usbConnected = true,
                deviceName = deviceName,
                bitPerfectSupported = true,
                bitPerfectActive = false,
            )
            mutableStatus.value = fallback
            return fallback
        }

        val platformAttrs = buildPlatformMusicAttributes(pureSpatialBypass)
        val applied = runCatching {
            am.setPreferredMixerAttributes(platformAttrs, usbDevice, best)
        }.onFailure { err ->
            Log.w(USB_BIT_PERFECT_TAG, "setPreferredMixerAttributes failed for $deviceName", err)
        }.getOrDefault(false)

        if (applied) {
            activeDeviceId = usbDevice.id
        }
        val activeStatus = UsbBitPerfectStatus(
            usbConnected = true,
            deviceName = deviceName,
            bitPerfectSupported = true,
            bitPerfectActive = applied,
            negotiatedSampleRateHz = if (applied) best.format.sampleRate else 0,
            negotiatedBitDepth = if (applied) pcmEncodingBitDepth(best.format.encoding) else 0,
        )
        mutableStatus.value = activeStatus
        return activeStatus
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun clearPreferredAttributesApi34(am: AudioManager) {
        val usbDevice = findUsbOutputDevice(am)
        if (usbDevice != null) {
            runCatching { am.clearPreferredMixerAttributes(buildPlatformMusicAttributes(false), usbDevice) }
            runCatching { am.clearPreferredMixerAttributes(buildPlatformMusicAttributes(true), usbDevice) }
        }
        activeDeviceId = null
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun findUsbOutputDevice(am: AudioManager): AudioDeviceInfo? =
        runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { device ->
                device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    device.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
        }.getOrNull()

    companion object {
        internal fun buildPlatformMusicAttributes(pureSpatialBypass: Boolean): PlatformAudioAttributes {
            val builder = PlatformAudioAttributes.Builder()
                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                builder.setSpatializationBehavior(
                    if (pureSpatialBypass) PlatformAudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER
                    else PlatformAudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO,
                )
            }
            return builder.build()
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        internal fun selectBestBitPerfectMixerAttributes(
            candidates: List<AudioMixerAttributes>,
            targetSampleRateHz: Int,
            targetChannels: Int,
            preferredBitDepth: Int,
        ): AudioMixerAttributes? {
            if (candidates.isEmpty()) return null
            val desiredMask = if (targetChannels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val exactRate = candidates.filter { it.format.sampleRate == targetSampleRateHz }
            val pool = exactRate.ifEmpty { candidates }
            return pool.maxByOrNull { attr ->
                val fmt = attr.format
                var score = 0
                if (fmt.sampleRate == targetSampleRateHz) score += 10_000
                if (fmt.channelMask == desiredMask || fmt.channelCount == targetChannels) score += 1_000
                val bits = pcmEncodingBitDepth(fmt.encoding)
                score += when {
                    fmt.encoding == AudioFormat.ENCODING_PCM_FLOAT -> 400
                    bits == preferredBitDepth -> 380
                    bits >= 32 -> 350
                    bits >= 24 -> 320
                    bits == 16 -> 200
                    else -> 50
                }
                score
            }
        }
    }
}
