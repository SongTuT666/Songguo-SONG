package com.songguomusic.app.player

import android.content.Context
import android.os.Build
import android.os.Handler
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException
import com.songguomusic.app.data.prefs.AudioDecoderPreference

private const val DECODER_LOG_TAG = "SongguoAudioDecoder"
private const val HIGH_PRECISION_CLOCK_INTERVAL_US = 10_000L

internal enum class AudioDecoderKind(val label: String) {
    HARDWARE("硬件解码"), SOFTWARE("软件解码"), UNKNOWN("类型未确认"),
}

internal data class ActiveAudioDecoder(val name: String, val kind: AudioDecoderKind)

internal fun isInProcessSoftwareDecoder(name: String): Boolean =
    name.contains(".inproc.", ignoreCase = true)

internal fun audioDecoderKind(name: String, sdk: Int, hardware: Boolean, software: Boolean): AudioDecoderKind {
    if (sdk >= 29) return when {
        // Some vendor components with an explicit .sw. marker advertise hardware acceleration.
        // Conflicting signals cannot establish a type. Keep the codec available for fallback.
        hardware && !software && !name.contains(".sw.", ignoreCase = true) -> AudioDecoderKind.HARDWARE
        software && !hardware && !name.contains(".hw.", ignoreCase = true) -> AudioDecoderKind.SOFTWARE
        else -> AudioDecoderKind.UNKNOWN
    }
    // Before API 29 Android has no hardware flag. Media3 marks ALL legacy audio codecs as software.
    return when {
        name.startsWith("OMX.google.", ignoreCase = true) || name.startsWith("OMX.ffmpeg.", ignoreCase = true) ||
            name.startsWith("c2.android.", ignoreCase = true) || name.startsWith("c2.google.", ignoreCase = true) -> AudioDecoderKind.SOFTWARE
        else -> AudioDecoderKind.UNKNOWN
    }
}

internal fun <T> prioritizeAudioDecoders(
    candidates: List<T>,
    preference: AudioDecoderPreference,
    sdk: Int,
    kind: (T) -> AudioDecoderKind,
    nameOf: (T) -> String = { "" },
): List<T> {
    if (preference == AudioDecoderPreference.SYSTEM || candidates.size < 2) return candidates
    val preferred = when (preference) {
        AudioDecoderPreference.SYSTEM -> return candidates
        // On Android 8–9 any actual hardware decoder is in the unclassified group.
        AudioDecoderPreference.HARDWARE -> if (sdk < 29) AudioDecoderKind.UNKNOWN else AudioDecoderKind.HARDWARE
        AudioDecoderPreference.SOFTWARE -> AudioDecoderKind.SOFTWARE
    }
    fun promoteInProcess(items: List<T>): List<T> {
        if (items.size < 2) return items
        val (inProc, external) = items.partition {
            kind(it) == AudioDecoderKind.SOFTWARE && isInProcessSoftwareDecoder(nameOf(it))
        }
        return if (inProc.isEmpty() || external.isEmpty()) items else inProc + external
    }
    val (first, remaining) = candidates.partition { kind(it) == preferred }
    val orderedFirst = if (preference == AudioDecoderPreference.SOFTWARE) promoteInProcess(first) else first
    val orderedRemaining = if (preference == AudioDecoderPreference.HARDWARE) promoteInProcess(remaining) else remaining
    if (orderedFirst.isEmpty()) {
        return if (orderedRemaining === remaining) candidates else orderedRemaining
    }
    if (orderedRemaining.isEmpty()) {
        return if (orderedFirst === first) candidates else orderedFirst
    }
    return orderedFirst + orderedRemaining
}

@UnstableApi
private fun MediaCodecInfo.kind() = audioDecoderKind(name, Build.VERSION.SDK_INT, hardwareAccelerated, softwareOnly)

/** Media3 owns format/DRM checks, decoder fallback, buffering, the audio clock and PCM output. */
@UnstableApi
internal class PreferredAudioRenderer(
    context: Context,
    adapterFactory: MediaCodecAdapter.Factory,
    private val platformSelector: MediaCodecSelector,
    eventHandler: Handler,
    events: AudioRendererEventListener,
    sink: AudioSink,
    private val preference: () -> AudioDecoderPreference,
    private val highPrecisionClockActive: () -> Boolean = { false },
    private val reportActive: (ActiveAudioDecoder?) -> Unit,
) : MediaCodecAudioRenderer(context, adapterFactory, platformSelector, true, eventHandler, events, sink) {
    private var appliedPreference = AudioDecoderPreference.SYSTEM
    private var requiresSecure = false

    private fun candidates(selector: MediaCodecSelector, format: Format, secure: Boolean, mode: AudioDecoderPreference): List<MediaCodecInfo> {
        val ordered = if (mode == AudioDecoderPreference.SYSTEM) selector else MediaCodecSelector { mime, requireSecure, requireTunneling ->
            val available = selector.getDecoderInfos(mime, requireSecure, requireTunneling)
            prioritizeAudioDecoders(available, mode, Build.VERSION.SDK_INT, { it.kind() }, { it.name })
        }
        // Media3 ranks format support after our stable ordering, so it can override an unsuitable preference.
        return super.getDecoderInfos(ordered, format, secure)
    }

    override fun getDecoderInfos(mediaCodecSelector: MediaCodecSelector, format: Format, requiresSecureDecoder: Boolean): List<MediaCodecInfo> {
        appliedPreference = preference()
        requiresSecure = requiresSecureDecoder
        return candidates(mediaCodecSelector, format, requiresSecureDecoder, appliedPreference)
    }

    override fun getDurationToProgressUs(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        isBufferFull: Boolean,
    ): Long {
        val dynamicUs = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs, isBufferFull)
        return if (highPrecisionClockActive()) {
            minOf(dynamicUs, HIGH_PRECISION_CLOCK_INTERVAL_US)
        } else {
            dynamicUs
        }
    }

    override fun shouldReinitCodec(): Boolean {
        if (super.shouldReinitCodec()) return true
        val requested = preference()
        if (requested == appliedPreference) return false
        appliedPreference = requested
        val active = codecInfo ?: return false
        val format = codecInputFormat ?: return false
        // Only reselect once per change. Media3 drains buffered samples before opening the new codec.
        // A failed preferred decoder may have fallen back; never retry it on every audio buffer.
        val first = try { candidates(platformSelector, format, requiresSecure, requested).firstOrNull() }
            catch (_: DecoderQueryException) { null }
        return first != null && first.name != active.name
    }

    override fun onCodecInitialized(name: String, configuration: MediaCodecAdapter.Configuration, timestampMs: Long, initializationDurationMs: Long) {
        super.onCodecInitialized(name, configuration, timestampMs, initializationDurationMs)
        val info = configuration.codecInfo
        val kind = info.kind()
        runCatching {
            Log.i(
                DECODER_LOG_TAG,
                "event=init name=$name kind=${kind.name} inProc=${isInProcessSoftwareDecoder(name)} " +
                    "mime=${info.mimeType} pref=${appliedPreference.storedValue} initMs=$initializationDurationMs",
            )
        }
        // A raw/decrypt-only codec can feed a direct output. It did not decode the compressed music.
        reportActive(if (info.mimeType == MimeTypes.AUDIO_RAW) null else ActiveAudioDecoder(name, kind))
    }

    override fun onCodecReleased(name: String) {
        super.onCodecReleased(name)
        reportActive(null)
    }
}
