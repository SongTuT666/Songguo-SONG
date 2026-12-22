package com.songguomusic.app.lyrics

/**
 * Frame-paced monotonic clock for word-by-word lyric ink rendering.
 *
 * Media3 dynamic scheduling and DSP audio offload can refresh [ExoPlayer.currentPosition] in
 * discrete 50-500 ms bursts or with minor AudioTrack timestamp jitter. This clock extrapolates
 * smoothly at every display vsync (`withFrameNanos`) using the exact monotonic frame delta and
 * gently phase-locks back to fresh audio clock samples without backward steps or visible jumps.
 */
internal class SmoothLyricClock(
    private val snapThresholdMs: Double = DEFAULT_SNAP_THRESHOLD_MS,
    private val backwardSnapThresholdMs: Double = DEFAULT_BACKWARD_SNAP_THRESHOLD_MS,
    private val maxStaleExtrapolationMs: Double = DEFAULT_MAX_STALE_EXTRAPOLATION_MS,
) {
    private var anchored = false
    private var displayMs = 0.0
    private var lastFrameNanos = 0L
    private var lastRawMs = 0L
    private var lastRawChangeNanos = 0L
    private var pendingDriftMs = 0.0
    private var lastSeekRevision = Long.MIN_VALUE
    private var holdingForAudioCatchup = false

    fun reset() {
        anchored = false
        displayMs = 0.0
        lastFrameNanos = 0L
        lastRawMs = 0L
        lastRawChangeNanos = 0L
        pendingDriftMs = 0.0
        lastSeekRevision = Long.MIN_VALUE
        holdingForAudioCatchup = false
    }

    fun sample(
        frameNanos: Long,
        rawPositionMs: Long,
        isPlaying: Boolean,
        playbackSpeed: Float = 1f,
        isBuffering: Boolean = false,
        seekRevision: Long = 0L,
    ): Double {
        val clampedRaw = rawPositionMs.coerceAtLeast(0L)
        val rawDouble = clampedRaw.toDouble()
        val seekChanged = anchored && seekRevision != lastSeekRevision
        if (!anchored || seekChanged) {
            anchored = true
            displayMs = rawDouble
            lastFrameNanos = frameNanos
            lastRawMs = clampedRaw
            lastRawChangeNanos = frameNanos
            pendingDriftMs = 0.0
            lastSeekRevision = seekRevision
            holdingForAudioCatchup = false
            return displayMs
        }
        if (!isPlaying) {
            lastFrameNanos = frameNanos
            lastRawMs = clampedRaw
            lastRawChangeNanos = frameNanos
            pendingDriftMs = 0.0
            if (isBuffering) {
                // Transient mid-song rebuffer: hold the lyric clock steady instead of snapping
                // backwards when AudioTrack stalled or extrapolated slightly ahead.
                if (rawDouble < displayMs - backwardSnapThresholdMs || rawDouble > displayMs + snapThresholdMs) {
                    displayMs = rawDouble
                    holdingForAudioCatchup = false
                } else if (rawDouble < displayMs - HOLD_AHEAD_THRESHOLD_MS) {
                    holdingForAudioCatchup = true
                } else if (rawDouble < displayMs) {
                    pendingDriftMs = rawDouble - displayMs
                }
                return displayMs
            }
            displayMs = rawDouble
            holdingForAudioCatchup = false
            return displayMs
        }

        val dtMs = ((frameNanos - lastFrameNanos) / 1_000_000.0).coerceIn(0.0, MAX_FRAME_DELTA_MS)
        lastFrameNanos = frameNanos
        val speed = playbackSpeed.takeIf { it.isFinite() && it > 0.05f }?.toDouble() ?: 1.0
        val baseStep = dtMs * speed

        val rawChanged = clampedRaw != lastRawMs
        if (rawChanged) {
            lastRawMs = clampedRaw
            lastRawChangeNanos = frameNanos
        }

        if (holdingForAudioCatchup) {
            if (rawDouble < displayMs - backwardSnapThresholdMs || rawDouble >= displayMs + snapThresholdMs) {
                displayMs = rawDouble
                pendingDriftMs = 0.0
                holdingForAudioCatchup = false
                return displayMs
            }
            if (rawDouble < displayMs - HOLD_AHEAD_THRESHOLD_MS) {
                // Keep lyrics rock-steady until real AudioTrack playback catches up.
                return displayMs
            }
            holdingForAudioCatchup = false
            pendingDriftMs = rawDouble - displayMs
        } else if (rawChanged) {
            val predictedMs = displayMs + baseStep
            val errorMs = rawDouble - predictedMs
            if (errorMs >= snapThresholdMs || rawDouble < displayMs - backwardSnapThresholdMs) {
                displayMs = rawDouble
                pendingDriftMs = 0.0
                return displayMs
            }
            if (rawDouble < displayMs - HOLD_AHEAD_THRESHOLD_MS) {
                // AudioTrack underrun / stall timestamp correction reported behind our extrapolated
                // clock: hold steady rather than jumping lyrics backwards.
                holdingForAudioCatchup = true
                pendingDriftMs = 0.0
                return displayMs
            }
            pendingDriftMs = errorMs
        }

        val staleMs = ((frameNanos - lastRawChangeNanos) / 1_000_000.0).coerceAtLeast(0.0)
        if (staleMs > maxStaleExtrapolationMs) {
            // Audio position has genuinely stopped advancing (e.g., buffer underrun); hold steady.
            return displayMs
        }

        val correction = if (baseStep > 0.0) {
            pendingDriftMs.coerceIn(-MAX_SLOWDOWN_RATIO * baseStep, MAX_SPEEDUP_RATIO * baseStep)
        } else 0.0
        pendingDriftMs -= correction
        displayMs = (displayMs + baseStep + correction).coerceAtLeast(0.0)
        return displayMs
    }

    companion object {
        internal const val DEFAULT_SNAP_THRESHOLD_MS = 220.0
        internal const val DEFAULT_BACKWARD_SNAP_THRESHOLD_MS = 1_500.0
        internal const val DEFAULT_MAX_STALE_EXTRAPOLATION_MS = 300.0
        internal const val HOLD_AHEAD_THRESHOLD_MS = 80.0
        private const val MAX_FRAME_DELTA_MS = 100.0
        private const val MAX_SLOWDOWN_RATIO = 0.18
        private const val MAX_SPEEDUP_RATIO = 0.22
    }
}
