package com.songguomusic.app.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Upstream audiophile DSP & visual tap sink sitting ahead of [VisualClockAudioSink] -> [DefaultAudioSink].
 *
 * Key architectural advantage verified against Media3 1.11.1:
 * When `DefaultAudioSink` runs with `setEnableFloatOutput(true)`, Media3 bypasses its internal
 * `audioProcessorChain` for 24-bit/32-bit/Float PCM. Placing both read-only visual PCM tapping
 * and Float32 Parametric EQ / ReplayGain here upstream guarantees:
 * 1. Full 24-bit / Float32 precision reaches `AudioTrack` without undithered 16-bit truncation.
 * 2. Spectrum visualizers & Emily reactive particles work across PCM_16, PCM_24, PCM_32 & PCM_FLOAT.
 * 3. Zero-copy byte-exact passthrough whenever EQ/ReplayGain are OFF or USB Bit-Perfect is active.
 */
@UnstableApi
internal class AudiophileDspAudioSink(
    delegate: AudioSink,
    private val spectrum: SpectrumProcessor,
    private val usbBitPerfect: UsbBitPerfectController,
    private val settingsProvider: () -> AudiophileAudioSettings,
    private val isActiveDeck: () -> Boolean,
    private val onInputConfigured: (Format, UsbBitPerfectStatus) -> Unit,
) : ForwardingAudioSink(delegate) {

    @Volatile var lastConfiguredInputFormat: Format? = null
        private set

    private val dsp = ParametricEqDsp()
    private var inputEncoding: Int = C.ENCODING_INVALID
    private var inputSampleRate: Int = 0
    private var inputChannels: Int = 0
    private var isPcmStream: Boolean = false
    @Volatile private var bitPerfectActive: Boolean = false
    private var pendingInputRef: ByteBuffer? = null
    private var pendingPtsUs: Long = Long.MIN_VALUE
    private var pendingOutput: ByteBuffer? = null
    private val pendingTrackResetGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private var appliedTrackResetGeneration: Long = 0L

    fun updateReplayGain(parsed: ParsedReplayGain?) {
        dsp.updateReplayGain(parsed?.trackGainDb, parsed?.trackPeak)
    }

    /** Thread-safe signal from Main thread; consumed on ExoPlayer's playback thread without racing handleBuffer(). */
    fun resetForNewTrack() {
        lastConfiguredInputFormat = null
        dsp.updateReplayGain(null, null)
        pendingTrackResetGeneration.incrementAndGet()
    }

    private fun clearPendingBuffer() {
        pendingInputRef = null
        pendingPtsUs = Long.MIN_VALUE
        pendingOutput = null
    }

    fun activeDspSummary(): String? {
        if (bitPerfectActive) return null
        val settings = settingsProvider()
        val parts = buildList {
            if (settings.eqConfig.hasNonZeroGain) {
                add(if (settings.eqConfig.usesAutoEqParametricBands) "AutoEQ" else "10段EQ")
            }
            when (settings.loudnessNormalization) {
                LoudnessNormalizationMode.REPLAY_GAIN -> if (dsp.activeReplayGainDb != null) add("RG响度")
                LoudnessNormalizationMode.SMART_LEVELER -> add("响度均衡")
                LoudnessNormalizationMode.OFF -> Unit
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun currentReplayGainDb(): Float? = if (bitPerfectActive) null else dsp.activeReplayGainDb

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val format = config.format
        lastConfiguredInputFormat = format
        inputEncoding = format.pcmEncoding
        inputSampleRate = format.sampleRate
        inputChannels = format.channelCount
        isPcmStream = inputEncoding == C.ENCODING_PCM_16BIT ||
            inputEncoding == C.ENCODING_PCM_24BIT ||
            inputEncoding == C.ENCODING_PCM_32BIT ||
            inputEncoding == C.ENCODING_PCM_FLOAT

        val settings = settingsProvider()
        val usbStatus = if (isActiveDeck() && isPcmStream && inputSampleRate > 0) {
            usbBitPerfect.configureForStream(
                sampleRateHz = inputSampleRate,
                channelCount = inputChannels.coerceAtLeast(1),
                preferredBitDepth = pcmEncodingBitDepth(inputEncoding).takeIf { it > 0 } ?: 24,
                pureSpatialBypass = settings.pureSpatialBypassEnabled,
            )
        } else {
            usbBitPerfect.status.value
        }
        bitPerfectActive = usbStatus.bitPerfectActive && settings.usbBitPerfectEnabled

        if (isPcmStream && inputSampleRate > 0 && inputChannels > 0) {
            dsp.configure(inputSampleRate, inputChannels)
            dsp.updateSettings(settings.eqConfig, settings.loudnessNormalization)
        }
        if (isActiveDeck()) {
            onInputConfigured(format, usbStatus)
        }
        super.configure(config)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val activeDeck = isActiveDeck()
        val isNewBuffer = buffer !== pendingInputRef || presentationTimeUs != pendingPtsUs
        val cachedPending = pendingOutput
        val bufferToSend: ByteBuffer = if (!isNewBuffer && cachedPending != null) {
            cachedPending
        } else {
            val resetGen = pendingTrackResetGeneration.get()
            if (resetGen != appliedTrackResetGeneration) {
                appliedTrackResetGeneration = resetGen
                dsp.resetPlaybackStateForNewTrack()
            }
            val settings = settingsProvider()
            val effectiveBitPerfect = settings.usbBitPerfectEnabled && usbBitPerfect.status.value.bitPerfectActive
            bitPerfectActive = effectiveBitPerfect

            if (isPcmStream && !effectiveBitPerfect) {
                dsp.updateSettings(settings.eqConfig, settings.loudnessNormalization)
            }

            val processed = if (isPcmStream && !effectiveBitPerfect && dsp.isActive && buffer.hasRemaining()) {
                dsp.process(buffer, inputEncoding)
            } else {
                buffer
            }

            // Observe PCM directly upstream once per unique buffer when a live consumer is attached
            if (activeDeck && isPcmStream && spectrum.hasActiveObserver && processed.hasRemaining()) {
                spectrum.offerUpstreamPcm(
                    buffer = processed,
                    sampleRate = inputSampleRate,
                    channelCount = inputChannels,
                    pcmEncoding = inputEncoding,
                    presentationTimeUs = presentationTimeUs,
                )
            }

            pendingInputRef = buffer
            pendingPtsUs = presentationTimeUs
            pendingOutput = processed
            processed
        }

        val consumed = super.handleBuffer(bufferToSend, presentationTimeUs, encodedAccessUnitCount)
        if (consumed) {
            if (bufferToSend !== buffer) {
                // Advance caller's original buffer position since delegate consumed our processed copy
                buffer.position(buffer.limit())
            }
            clearPendingBuffer()
        }
        return consumed
    }

    override fun flush() {
        clearPendingBuffer()
        dsp.resetFilterState()
        super.flush()
    }

    override fun reset() {
        clearPendingBuffer()
        dsp.resetFilterState()
        super.reset()
    }
}
