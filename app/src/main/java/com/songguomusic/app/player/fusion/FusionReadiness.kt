package com.songguomusic.app.player.fusion

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

// Compete with neither startup buffering nor the smaller-memory and retry paths.
internal fun parallelFusionWindows(
    freeBytes: Long, cores: Int, remainingMs: Long, bufferedMs: Long,
    attempt: Int, onlinePair: Boolean, fullPcm: Boolean,
): Boolean = onlinePair && fullPcm && attempt == 0 && cores >= 6 &&
    freeBytes >= 192L * 1024 * 1024 && remainingMs >= 55_000L && bufferedMs >= 24_000L

// Keep these children attached to the caller. A late seek, account change,
// network failure or a superseding request must release both extractors.
internal suspend fun <T> readFusionWindows(parallel: Boolean, read: suspend (tail: Boolean) -> T): Pair<T,T> {
    if (!parallel) return read(true) to read(false)
    return coroutineScope {
        val tail = async(Dispatchers.IO) { read(true) }
        val head = read(false)
        tail.await() to head
    }
}

// A burst of artwork and decoder allocations at a song change can disappear
// during the two window reads. Reconsider an ordinary full edit once, without
// weakening the allocation guard, repeating either decode or restarting the clock.
internal class FusionCapacity(
    val initial: Long, private val heap: Long, private val remainingMs: Long, private val full: Boolean,
) {
    private val early = remainingMs >= 40_000L
    val sufficient = initial >= EDIT_BYTES
    val canRecover = full && early && !sufficient && heap >= 192L * MIB && initial >= 96L * MIB
    val readHints = full && early && (sufficient || canRecover)
    fun recovered(afterRead: Long) = canRecover && afterRead >= EDIT_BYTES
    fun detailed(afterRead: Long) = full && early && (sufficient || recovered(afterRead))
    // Keep temporary reduced choices out of a normal replay. On permanently
    // small heaps, the best feasible standard edit is still reusable.
    fun reusable(afterRead: Long) = full && (detailed(afterRead) || heap < 192L * MIB)
    fun review(base: ReviewBudget, afterRead: Long): ReviewBudget {
        if (!recovered(afterRead)) return base
        val options = ReviewBudget.candidates(afterRead, remainingMs)
        return ReviewBudget(maxOf(base.count, options), base.deadlineNs)
    }

    companion object {
        private const val MIB = 1024L * 1024L
        private const val EDIT_BYTES = 140L * MIB

        // Only for an editable standard cache hit. That bridge is already
        // armed and playable, so waiting costs no startup or playback time.
        suspend fun awaitCachedHeadroom(current: () -> Boolean, free: () -> Long): Boolean {
            repeat(5) { pass ->
                if (!current()) return false
                if (free() >= EDIT_BYTES) return true
                if (pass < 4) delay(150)
            }
            return false
        }
    }
}

internal enum class FusionBudget { FULL, COMPACT, WAIT }

// Full stereo edges, two warped decks and aligned vocal tracks peak near 79 MiB. Reserve extra for
// decoding and playback. A compact analysis retains ~8 MiB
// of stereo windows, a short native bridge, bounded decoder scratch and range pages.
internal fun fusionBudget(freeBytes: Long, attempt: Int, remainingMs: Long): FusionBudget = when {
    freeBytes >= 96L * 1024 * 1024 -> FusionBudget.FULL
    freeBytes < 28L * 1024 * 1024 -> FusionBudget.WAIT
    attempt == 0 && remainingMs > 30_000L -> FusionBudget.WAIT
    else -> FusionBudget.COMPACT
}

// Retrying is driven by the existing playing clock. Paused playback never schedules
// a network or decode job, and replacing the pair discards its retry history.
internal fun fusionRetryDelayMs(reason: String, attempt: Int, remainingMs: Long, cutoffMs: Long): Long? {
    val delay = when (reason) {
        "memory_limit" -> when (attempt) {
            0 -> 2_500L
            1 -> 6_000L
            2 -> 12_000L
            else -> 25_000L
        }
        "allocation" -> if (attempt == 0) 12_000L else return null
        "network", "timeout", "resolution" -> if (attempt < 2) 4_000L * (attempt + 1) else return null
        else -> return null
    }
    val latest = remainingMs - cutoffMs - 4_000L
    return minOf(delay, latest).takeIf { it >= 2_000L }
}

/** Transient IO failure says nothing about available heap. The next full read is
 * already serialized by parallelFusionWindows. Reserve short reads for real
 * allocation failures or a shrinking playback window. */
internal fun compactFusionRetry(reason: String, attempt: Int, remainingMs: Long): Boolean = when (reason) {
    "allocation" -> true
    "timeout", "network" -> remainingMs < (if (attempt <= 1) 40_000L else 75_000L)
    else -> false
}

internal fun canStartEnhancement(startMs: Long, positionMs: Long, available: Boolean) =
    available && startMs - positionMs >= 4_800L

/** Only a transient preparation failure can be retried. Never try to overrule a musical veto. */
internal fun retryEnhancement(label: String?, attempt: Int, timeToStartMs: Long): Boolean =
    attempt == 0 && timeToStartMs >= 14_000L && label in setOf("headroom", "read", "resource")

/** Rebind a dropped worker once, continuing from the first unaccepted piece.
 * The cursor advances only after the lane projection (not just a pipe read).
 * An invalid audio block or lost ownership must never be retried. */
internal suspend fun finishStemBatch(
    count: Int, canRetry: () -> Boolean,
    split: suspend (first: Int, accepted: () -> Unit) -> Boolean,
): Boolean {
    var cursor = 0
    repeat(2) { attempt ->
        val finished = try {
            split(cursor) { check(cursor < count); cursor++ }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            false
        }
        currentCoroutineContext().ensureActive()
        if (finished) return cursor == count
        if (attempt > 0 || cursor == count || !canRetry()) return false
        delay(300)
        if (!canRetry()) return false
    }
    return false
}
