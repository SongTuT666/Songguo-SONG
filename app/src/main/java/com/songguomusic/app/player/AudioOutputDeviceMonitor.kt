package com.songguomusic.app.player

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monitors the live routed media output device (zero runtime permissions required across API 26–37)
 * and safely collects real Bluetooth A2DP / LE Audio codec, sample rate, and bit depth telemetry
 * when `BLUETOOTH_CONNECT` (API 31+) or install-time `BLUETOOTH` (API 26–30) is available.
 */
internal class AudioOutputDeviceMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _activeDevice = MutableStateFlow(AudioOutputDeviceInfo())
    val activeDevice: StateFlow<AudioOutputDeviceInfo> = _activeDevice.asStateFlow()

    @Volatile private var a2dpProxy: BluetoothA2dp? = null
    private val broadcastCodecsByDevice = java.util.concurrent.ConcurrentHashMap<String, BluetoothCodecTelemetry>()
    @Volatile private var unnamedBroadcastCodec: BluetoothCodecTelemetry? = null
    @Volatile private var a2dpProxyRequested = false
    @Volatile private var receiverRegistered = false
    @Volatile private var released = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshNow()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            removedDevices?.forEach { dev ->
                val isBt = dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    dev.type == TYPE_BLE_HEADSET_COMPAT ||
                    dev.type == TYPE_BLE_SPEAKER_COMPAT ||
                    dev.type == TYPE_BLE_BROADCAST_COMPAT
                if (isBt) {
                    val key = normalizeDeviceNameKey(dev.productName?.toString())
                    if (key != null) {
                        broadcastCodecsByDevice.remove(key)
                    }
                    unnamedBroadcastCodec = null
                }
            }
            refreshNow()
        }
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            refreshNow(configs)
        }
    }

    private val codecBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (released || intent == null) return
            if (intent.action == ACTION_A2DP_CODEC_CONFIG_CHANGED) {
                val status = readCodecStatusExtra(intent)
                val parsed = status?.let { parseBluetoothCodecStatus(it) }
                if (parsed != null) {
                    val eventKey = normalizeDeviceNameKey(readBluetoothDeviceExtraName(intent))
                    if (eventKey != null) {
                        broadcastCodecsByDevice[eventKey] = parsed
                    } else {
                        unnamedBroadcastCodec = parsed
                    }
                }
                refreshNow()
            } else if (intent.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    val eventKey = normalizeDeviceNameKey(readBluetoothDeviceExtraName(intent))
                    if (eventKey != null) {
                        broadcastCodecsByDevice.remove(eventKey)
                    } else {
                        unnamedBroadcastCodec = null
                    }
                }
                refreshNow()
            }
        }
    }

    private val a2dpServiceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (released) {
                runCatching { bluetoothManager?.adapter?.closeProfileProxy(profile, proxy) }
                return
            }
            if (profile == BluetoothProfile.A2DP && proxy is BluetoothA2dp) {
                a2dpProxy = proxy
                refreshNow()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = null
                broadcastCodecsByDevice.clear()
                unnamedBroadcastCodec = null
                refreshNow()
            }
        }
    }

    init {
        runCatching {
            audioManager?.registerAudioDeviceCallback(deviceCallback, mainHandler)
            audioManager?.registerAudioPlaybackCallback(playbackCallback, mainHandler)
        }
        registerBluetoothReceiverSafely()
        ensureA2dpProxyIfPermitted()
        refreshNow()
    }

    fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** Called after user grants BLUETOOTH_CONNECT in Settings or on output transitions. */
    fun refreshNow(activeConfigs: List<AudioPlaybackConfiguration>? = null) {
        if (released) return
        val am = audioManager ?: return
        val permissionOk = hasBluetoothConnectPermission()
        if (permissionOk) {
            ensureA2dpProxyIfPermitted()
        }
        val routed = resolveRoutedOutputDevice(am, activeConfigs)
        val builtWithoutCodec = buildOutputDeviceInfo(
            device = routed,
            permissionGranted = permissionOk,
            codecTelemetry = null,
        )
        if (_activeDevice.value.profileKey != builtWithoutCodec.profileKey &&
            (_activeDevice.value.isBluetooth || !builtWithoutCodec.isBluetooth)
        ) {
            unnamedBroadcastCodec = null
        }
        val built = buildOutputDeviceInfo(
            device = routed,
            permissionGranted = permissionOk,
            codecTelemetry = resolveBluetoothTelemetry(routed, permissionOk),
        )
        if (_activeDevice.value != built) {
            _activeDevice.value = built
        }
    }

    fun release() {
        released = true
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { audioManager?.unregisterAudioPlaybackCallback(playbackCallback) }
        if (receiverRegistered) {
            receiverRegistered = false
            runCatching { appContext.unregisterReceiver(codecBroadcastReceiver) }
        }
        val proxy = a2dpProxy
        a2dpProxy = null
        if (proxy != null) {
            runCatching { bluetoothManager?.adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
        }
    }

    private fun registerBluetoothReceiverSafely() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(ACTION_A2DP_CODEC_CONFIG_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(codecBroadcastReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                appContext.registerReceiver(codecBroadcastReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    private fun ensureA2dpProxyIfPermitted() {
        if (a2dpProxy != null || a2dpProxyRequested || !hasBluetoothConnectPermission()) return
        runCatching {
            val adapter: BluetoothAdapter = bluetoothManager?.adapter ?: return
            if (!adapter.isEnabled) return
            if (adapter.getProfileProxy(appContext, a2dpServiceListener, BluetoothProfile.A2DP)) {
                a2dpProxyRequested = true
            }
        }
    }

    private fun resolveRoutedOutputDevice(
        am: AudioManager,
        activeConfigs: List<AudioPlaybackConfiguration>?,
    ): AudioDeviceInfo? {
        // 1. API 33+: exact system media routing table (accurate even while paused or multi-device connected)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val routed = runCatching {
                val attrs = PlatformAudioAttributes.Builder()
                    .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                    .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                am.getAudioDevicesForAttributes(attrs)
            }.getOrNull().orEmpty()
            pickHighestPriorityMediaDevice(routed)?.let { return it }
        }
        // 2. API 31+: live active playback configuration route (catches Quick Settings media output switches)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val configs = activeConfigs ?: runCatching { am.activePlaybackConfigurations }.getOrNull().orEmpty()
            val mediaDevice = configs
                .asSequence()
                .filter { it.audioAttributes.usage == PlatformAudioAttributes.USAGE_MEDIA }
                .mapNotNull { runCatching { it.audioDeviceInfo }.getOrNull() }
                .firstOrNull { it.isSink }
            if (mediaDevice != null) return mediaDevice
        }
        // 3. API 26–32 fallback: enumerate connected output sinks by standard Android media priority
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
        return pickHighestPriorityMediaDevice(outputs)
    }

    private fun pickHighestPriorityMediaDevice(devices: List<AudioDeviceInfo>): AudioDeviceInfo? {
        val sinks = devices.filter { it.isSink }
        if (sinks.isEmpty()) return null
        return sinks.maxByOrNull { devicePriority(it.type) }
    }

    internal fun devicePriority(type: Int): Int = Companion.devicePriority(type)

    private fun normalizeDeviceNameKey(raw: String?): String? =
        raw?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank)

    @SuppressLint("MissingPermission")
    private fun resolveBluetoothTelemetry(
        routed: AudioDeviceInfo?,
        permissionGranted: Boolean,
    ): BluetoothCodecTelemetry? {
        if (routed == null) return null
        val type = routed.type
        val isLeAudio = type == TYPE_BLE_HEADSET_COMPAT ||
            type == TYPE_BLE_SPEAKER_COMPAT ||
            type == TYPE_BLE_BROADCAST_COMPAT
        if (isLeAudio) {
            val rate = routed.sampleRates.maxOrNull()?.takeIf { it > 0 } ?: 48_000
            return BluetoothCodecTelemetry(
                codecName = "LC3",
                sampleRateHz = rate,
                bitDepth = 0,
                bitrateHint = "LE Audio",
                isLeAudio = true,
            )
        }
        if (type != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return null
        if (!permissionGranted) return null

        // Prefer live reflective query on BluetoothA2dp proxy, falling back to per-device broadcast status.
        val routedNameKey = normalizeDeviceNameKey(routed.productName?.toString())
        val proxy = a2dpProxy
        if (proxy != null) {
            val status = queryA2dpCodecStatusReflectively(proxy, routed)
            val parsed = status?.let(::parseBluetoothCodecStatus)
            if (parsed != null) {
                if (routedNameKey != null) {
                    broadcastCodecsByDevice[routedNameKey] = parsed
                } else {
                    unnamedBroadcastCodec = parsed
                }
                return parsed
            }
        }
        return routedNameKey?.let { broadcastCodecsByDevice[it] } ?: unnamedBroadcastCodec
    }

    @SuppressLint("MissingPermission")
    private fun queryA2dpCodecStatusReflectively(
        proxy: BluetoothA2dp,
        routed: AudioDeviceInfo,
    ): Any? = runCatching {
        val activeDevice: BluetoothDevice? = runCatching {
            val m = proxy.javaClass.getMethod("getActiveDevice")
            m.invoke(proxy) as? BluetoothDevice
        }.getOrNull() ?: runCatching {
            val connected = proxy.connectedDevices
            val routedName = routed.productName?.toString()?.trim()
            connected.firstOrNull { dev -> runCatching { proxy.isA2dpPlaying(dev) }.getOrDefault(false) }
                ?: connected.firstOrNull { dev -> !routedName.isNullOrBlank() && dev.name.equals(routedName, ignoreCase = true) }
                ?: connected.firstOrNull()
        }.getOrNull()

        if (activeDevice == null) return@runCatching null
        val getCodecStatus = proxy.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java)
        getCodecStatus.invoke(proxy, activeDevice)
    }.getOrNull()

    private fun readCodecStatusExtra(intent: Intent): Any? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val clazz = Class.forName("android.bluetooth.BluetoothCodecStatus")
            intent.getParcelableExtra(EXTRA_CODEC_STATUS_COMPAT, clazz)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_CODEC_STATUS_COMPAT)
        }
    }.getOrNull()

    @SuppressLint("MissingPermission")
    private fun readBluetoothDeviceExtraName(intent: Intent): String? = runCatching {
        if (!hasBluetoothConnectPermission()) return@runCatching null
        val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        dev?.name?.trim()?.takeIf(String::isNotBlank)
    }.getOrNull()

    companion object {
        private const val ACTION_A2DP_CODEC_CONFIG_CHANGED =
            "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
        private const val EXTRA_CODEC_STATUS_COMPAT = "android.bluetooth.extra.CODEC_STATUS"

        private const val TYPE_BLE_HEADSET_COMPAT = 26
        private const val TYPE_BLE_SPEAKER_COMPAT = 27
        private const val TYPE_HDMI_EARC_COMPAT = 29
        private const val TYPE_BLE_BROADCAST_COMPAT = 30

        private val CAR_ASCII_WORD_REGEX = Regex(
            """\b(?:car|auto|carplay|carlife|carwith|mycar|bmw|audi|benz|mercedes|tesla|byd|nio|xpeng|li\s+auto|geely|toyota|honda|volkswagen|vw|mazda|porsche|ford|chevrolet|hyundai|kia)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val CAR_CJK_KEYWORDS = listOf("车载", "汽车", "车机", "座舱")

        internal fun classifyCategory(type: Int, productName: String?): AudioOutputCategory = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> AudioOutputCategory.SPEAKER
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioOutputCategory.USB_DAC
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE -> AudioOutputCategory.WIRED
            AudioDeviceInfo.TYPE_BUS -> AudioOutputCategory.BLUETOOTH_CAR
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            TYPE_BLE_HEADSET_COMPAT,
            TYPE_BLE_SPEAKER_COMPAT,
            TYPE_BLE_BROADCAST_COMPAT -> {
                val rawName = productName.orEmpty()
                if (CAR_ASCII_WORD_REGEX.containsMatchIn(rawName) || CAR_CJK_KEYWORDS.any { it in rawName }) {
                    AudioOutputCategory.BLUETOOTH_CAR
                } else {
                    AudioOutputCategory.BLUETOOTH_HEADSET
                }
            }
            else -> AudioOutputCategory.OTHER
        }

        internal fun devicePriority(type: Int): Int = when (type) {
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> 90
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE -> 80
            TYPE_BLE_HEADSET_COMPAT,
            TYPE_BLE_SPEAKER_COMPAT,
            TYPE_BLE_BROADCAST_COMPAT,
            AudioDeviceInfo.TYPE_HEARING_AID -> 75
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 70
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 55
            AudioDeviceInfo.TYPE_BUS,
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            TYPE_HDMI_EARC_COMPAT -> 50
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> 15
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_TELEPHONY,
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
            AudioDeviceInfo.TYPE_UNKNOWN -> 0
            else -> 5
        }

        internal fun canonicalProfileKey(category: AudioOutputCategory, productName: String?): String {
            if (category == AudioOutputCategory.SPEAKER) {
                return AudioOutputDeviceInfo.BUILTIN_SPEAKER_PROFILE_KEY
            }
            val cleaned = productName.orEmpty()
                .trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("""\s+"""), " ")
                .take(48)
            val phoneModel = Build.MODEL.orEmpty().trim().lowercase(Locale.ROOT)
            if (category == AudioOutputCategory.WIRED && (cleaned.isBlank() || cleaned == phoneModel)) {
                return AudioOutputDeviceInfo.WIRED_DEFAULT_PROFILE_KEY
            }
            val token = cleaned.takeIf { it.isNotBlank() && it != phoneModel } ?: "default"
            return "${category.code}:$token"
        }

        internal fun buildOutputDeviceInfo(
            device: AudioDeviceInfo?,
            permissionGranted: Boolean,
            codecTelemetry: BluetoothCodecTelemetry?,
        ): AudioOutputDeviceInfo {
            if (device == null) return AudioOutputDeviceInfo()
            val rawName = device.productName?.toString()?.trim()?.takeIf(String::isNotBlank)
            val category = classifyCategory(device.type, rawName)
            val key = canonicalProfileKey(category, rawName)
            val phoneModel = Build.MODEL.orEmpty().trim()
            val display = when {
                category == AudioOutputCategory.SPEAKER -> AudioOutputCategory.SPEAKER.label
                rawName != null && !rawName.equals(phoneModel, ignoreCase = true) -> rawName
                else -> category.label
            }
            val needsPermission = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && !permissionGranted
            return AudioOutputDeviceInfo(
                profileKey = key,
                category = category,
                displayName = display,
                bluetoothCodec = codecTelemetry,
                bluetoothPermissionMissing = needsPermission,
            )
        }

        internal fun parseBluetoothCodecStatus(statusObj: Any): BluetoothCodecTelemetry? = runCatching {
            val configObj = statusObj.javaClass.getMethod("getCodecConfig").invoke(statusObj)
                ?: return@runCatching null
            parseBluetoothCodecConfig(configObj)
        }.getOrNull()

        internal fun parseBluetoothCodecConfig(configObj: Any): BluetoothCodecTelemetry? = runCatching {
            val codecType = (configObj.javaClass.getMethod("getCodecType").invoke(configObj) as? Int) ?: -1
            val sampleRateMask = (configObj.javaClass.getMethod("getSampleRate").invoke(configObj) as? Int) ?: 0
            val bitsMask = (configObj.javaClass.getMethod("getBitsPerSample").invoke(configObj) as? Int) ?: 0
            val specific1 = (configObj.javaClass.getMethod("getCodecSpecific1").invoke(configObj) as? Long) ?: 0L

            // Prefer API 35+ extended codec name, then hidden getCodecName() (catches LHDC/aptX Adaptive), then standard map.
            val extendedName = runCatching {
                val ext = configObj.javaClass.getMethod("getExtendedCodecType").invoke(configObj)
                ext?.javaClass?.getMethod("getCodecName")?.invoke(ext) as? String
            }.getOrNull()?.takeIf(String::isNotBlank)

            val hiddenName = runCatching {
                configObj.javaClass.getMethod("getCodecName").invoke(configObj) as? String
            }.getOrNull()?.takeIf { it.isNotBlank() && !it.equals("INVALID CODEC", ignoreCase = true) }

            val rawName = extendedName ?: hiddenName ?: standardCodecName(codecType)
                ?: extractCodecNameFromToString(configObj.toString())
                ?: return@runCatching null
            val normalizedName = normalizeBluetoothCodecLabel(rawName)

            val sampleRateHz = decodeBluetoothSampleRateMask(sampleRateMask)
            val bitDepth = decodeBluetoothBitsMask(bitsMask)
            val bitrateHint = if (normalizedName.equals("LDAC", ignoreCase = true)) {
                decodeLdacBitrateHint(specific1)
            } else {
                null
            }
            BluetoothCodecTelemetry(
                codecName = normalizedName,
                sampleRateHz = sampleRateHz,
                bitDepth = bitDepth,
                bitrateHint = bitrateHint,
                isLeAudio = normalizedName.equals("LC3", ignoreCase = true),
            )
        }.getOrNull()

        internal fun standardCodecName(codecType: Int): String? = when (codecType) {
            0 -> "SBC"
            1 -> "AAC"
            2 -> "aptX"
            3 -> "aptX HD"
            4 -> "LDAC"
            5 -> "LC3"
            6 -> "Opus"
            else -> null
        }

        internal fun normalizeBluetoothCodecLabel(raw: String): String {
            val upper = raw.trim().uppercase(Locale.ROOT)
            return when {
                "LHDC" in upper && "V5" in upper -> "LHDC V5"
                "LHDC" in upper && "V3" in upper -> "LHDC V3"
                "LHDC" in upper -> "LHDC"
                "LLAC" in upper -> "LLAC"
                "LDAC" in upper -> "LDAC"
                "APTX" in upper && "LOSSLESS" in upper -> "aptX Lossless"
                "APTX" in upper && "ADAPTIVE" in upper -> "aptX Adaptive"
                "APTX" in upper && "HD" in upper -> "aptX HD"
                "APTX" in upper -> "aptX"
                "LC3" in upper -> "LC3"
                "AAC" in upper -> "AAC"
                "OPUS" in upper -> "Opus"
                "SBC" in upper -> "SBC"
                else -> raw.trim().take(20)
            }
        }

        private const val SAMPLE_RATE_MASK_44100 = 1
        private const val SAMPLE_RATE_MASK_48000 = 2
        private const val SAMPLE_RATE_MASK_88200 = 4
        private const val SAMPLE_RATE_MASK_96000 = 8
        private const val SAMPLE_RATE_MASK_176400 = 16
        private const val SAMPLE_RATE_MASK_192000 = 32

        private const val BITS_MASK_16 = 1
        private const val BITS_MASK_24 = 2
        private const val BITS_MASK_32 = 4

        internal fun decodeBluetoothSampleRateMask(mask: Int): Int = when {
            (mask and SAMPLE_RATE_MASK_192000) != 0 -> 192_000
            (mask and SAMPLE_RATE_MASK_176400) != 0 -> 176_400
            (mask and SAMPLE_RATE_MASK_96000) != 0 -> 96_000
            (mask and SAMPLE_RATE_MASK_88200) != 0 -> 88_200
            (mask and SAMPLE_RATE_MASK_48000) != 0 -> 48_000
            (mask and SAMPLE_RATE_MASK_44100) != 0 -> 44_100
            else -> 0
        }

        internal fun decodeBluetoothBitsMask(mask: Int): Int = when {
            (mask and BITS_MASK_32) != 0 -> 32
            (mask and BITS_MASK_24) != 0 -> 24
            (mask and BITS_MASK_16) != 0 -> 16
            else -> 0
        }

        internal fun decodeLdacBitrateHint(codecSpecific1: Long): String? = when (codecSpecific1) {
            1000L -> "990kbps"
            1001L -> "660kbps"
            1002L -> "330kbps"
            1003L -> "自适应"
            else -> null
        }

        private fun extractCodecNameFromToString(text: String): String? {
            val m = Regex("""mCodecType=([A-Za-z0-9 _-]+)""").find(text)
            return m?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() && !it.all(Char::isDigit) }
        }
    }
}
