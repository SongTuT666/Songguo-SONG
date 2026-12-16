package com.songguomusic.app.visual.emily

/**
 * The full-song analysis decoder must be able to get ahead of playback. Count actual
 * PCM frames accepted by the offline kernel, independent of extractor timestamps.
 * Two slow windows allow a warm-up or an isolated scheduling pause. Incremental CTC
 * reads may legitimately wait between requests and never use this budget.
 */
internal class VocalDecodeBudget(startMs: Long) {
    private var windowStart = startMs
    private var frames = 0L
    private var slow = false

    fun accept(nowMs: Long, addedFrames: Int, rate: Int): Boolean {
        frames += addedFrames
        val elapsed = nowMs - windowStart
        if (elapsed < WINDOW_MS) return true
        val behind = frames * 1_000L < elapsed * rate
        val exhausted = slow && behind
        slow = behind
        frames = 0L
        windowStart = nowMs
        return !exhausted
    }

    private companion object {
        const val WINDOW_MS = 2_000L
    }
}

internal class SlowVocalDecode : IllegalStateException()
