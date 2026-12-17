package com.songguomusic.app.player

import com.songguomusic.app.data.model.Song
import kotlin.random.Random

/**
 * Remembers the real playback path for a lazy online shuffle queue.
 *
 * A random choice is appended only once. Previous/Next then move a cursor through that path, so
 * going back and forward never draws a different song. A new random bag is filled only after all
 * other items in the current round have been visited.
 */
internal class ShuffleQueueNavigator(
    private val random: Random = Random.Default,
) {
    private var size = 0
    private val history = mutableListOf<Int>()
    private var cursor = -1
    private val remaining = mutableListOf<Int>()

    fun reset(queueSize: Int, currentIndex: Int) {
        clear()
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) return
        size = queueSize
        history += currentIndex
        cursor = 0
        refillRemaining(excluding = currentIndex)
    }

    fun clear() {
        size = 0
        history.clear()
        cursor = -1
        remaining.clear()
    }

    fun next(queueSize: Int, currentIndex: Int): Int {
        if (!ensure(queueSize, currentIndex)) return -1
        if (queueSize == 1) return currentIndex

        if (cursor < history.lastIndex) {
            cursor++
            return history[cursor]
        }

        val next = draw(excluding = currentIndex)
        history += next
        cursor = history.lastIndex
        return next
    }

    fun previous(queueSize: Int, currentIndex: Int): Int {
        if (!ensure(queueSize, currentIndex)) return -1
        if (queueSize == 1) return currentIndex

        if (cursor > 0) {
            cursor--
            return history[cursor]
        }

        // The cursor is already at the beginning of the real playback path. Do not invent a
        // random predecessor and present it as history.
        return currentIndex
    }

    /** Reserve a stable forward neighbour for analysis, including at a new round.
     * Never invent history, advance the cursor, or resurrect a stale queue here. */
    fun reserveNext(queueSize: Int, currentIndex: Int): Int? {
        if (queueSize < 2 || size != queueSize || history.getOrNull(cursor) != currentIndex) return null
        history.getOrNull(cursor + 1)?.let { return it }
        if (remaining.isEmpty()) refillRemaining(excluding = currentIndex)
        return remaining.lastOrNull()
    }

    fun commitReserved(queueSize: Int, currentIndex: Int, expected: Int): Boolean {
        if (reserveNext(queueSize, currentIndex) != expected) return false
        return next(queueSize, currentIndex) == expected
    }

    /** Read the retained path and remaining shuffled bag without advancing either. */
    fun knownNeighbors(queueSize: Int, currentIndex: Int, count: Int): QueueNeighborIndexes {
        if (size != queueSize || count <= 0 || history.getOrNull(cursor) != currentIndex) {
            return QueueNeighborIndexes()
        }
        return QueueNeighborIndexes(
            previous = history.subList((cursor - count).coerceAtLeast(0), cursor).reversed(),
            next = (history.subList(cursor + 1, history.size).asSequence() + remaining.asReversed().asSequence())
                .take(count).toList(),
        )
    }

    /** Records a queue-row selection as a branch in the real playback path. */
    fun select(queueSize: Int, currentIndex: Int, targetIndex: Int): Int {
        if (targetIndex !in 0 until queueSize) return -1
        if (!ensure(queueSize, currentIndex)) {
            reset(queueSize, targetIndex)
            return targetIndex
        }
        if (targetIndex == currentIndex) return currentIndex

        while (history.lastIndex > cursor) history.removeAt(history.lastIndex)
        history += targetIndex
        cursor = history.lastIndex
        remaining.remove(targetIndex)
        return targetIndex
    }

    /**
     * Remaps retained shuffle history & bag indices after a `playNext` queue mutation
     * (removing zero or more duplicate occurrences and optionally inserting at [insertionIndex])
     * so previously forced "play next" items remain intact in exact order.
     */
    fun remapForPlayNext(
        newQueueSize: Int,
        removalsDescending: List<Int>,
        insertionIndex: Int?,
        newCurrentIndex: Int,
    ) {
        if (newQueueSize <= 0 || newCurrentIndex !in 0 until newQueueSize) {
            clear()
            return
        }
        if (size <= 0 || cursor !in history.indices) {
            reset(newQueueSize, newCurrentIndex)
            return
        }
        val removed = removalsDescending.toHashSet()
        fun remap(oldIdx: Int): Int? {
            if (oldIdx in removed) return null
            var shifted = oldIdx - removalsDescending.count { it < oldIdx }
            if (insertionIndex != null && shifted >= insertionIndex) shifted++
            return shifted.takeIf { it in 0 until newQueueSize }
        }
        val remappedHistory = mutableListOf<Int>()
        var newCursor = -1
        for (i in history.indices) {
            val mapped = remap(history[i])
            if (mapped != null) {
                if (i == cursor) newCursor = remappedHistory.size
                remappedHistory += mapped
            }
        }
        if (newCursor !in remappedHistory.indices || remappedHistory[newCursor] != newCurrentIndex) {
            reset(newQueueSize, newCurrentIndex)
            return
        }
        val remappedRemaining = remaining.mapNotNull(::remap)
        history.clear()
        history.addAll(remappedHistory)
        cursor = newCursor
        remaining.clear()
        remaining.addAll(remappedRemaining)
        size = newQueueSize
    }

    /** Pins an explicitly requested "play next" item directly after the cursor without wiping batched items. */
    fun forceNext(queueSize: Int, currentIndex: Int, targetIndex: Int): Int {
        if (targetIndex !in 0 until queueSize) return -1
        if (!ensure(queueSize, currentIndex)) return -1
        if (targetIndex == currentIndex) return currentIndex

        var i = history.lastIndex
        while (i > cursor) {
            if (history[i] == targetIndex) history.removeAt(i)
            i--
        }
        history.add(cursor + 1, targetIndex)
        remaining.remove(targetIndex)
        return targetIndex
    }

    /** Count of unplayed tracks still ahead in the current shuffle round (forward history + bag). */
    fun remainingCount(queueSize: Int, currentIndex: Int): Int {
        if (queueSize <= 0 || size != queueSize || history.getOrNull(cursor) != currentIndex) return 0
        return (history.lastIndex - cursor).coerceAtLeast(0) + remaining.size
    }

    /** Appends newly loaded tail indices without disrupting history, cursor, or an already-reserved next item. */
    fun appendRange(newSize: Int, currentIndex: Int) {
        if (newSize <= size) return
        if (size <= 0 || history.getOrNull(cursor) != currentIndex) {
            reset(newSize, currentIndex)
            return
        }
        val added = (size until newSize).toMutableList()
        added.shuffle(random)
        // Insert before existing tail so remaining.lastOrNull() (possibly reserved by crossfade/fusion) is preserved.
        remaining.addAll(0, added)
        size = newSize
    }

    private fun ensure(queueSize: Int, currentIndex: Int): Boolean {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) {
            clear()
            return false
        }
        if (size != queueSize || cursor !in history.indices || history[cursor] != currentIndex) {
            reset(queueSize, currentIndex)
        }
        return true
    }

    private fun draw(excluding: Int): Int {
        if (remaining.isEmpty()) refillRemaining(excluding)
        return remaining.removeAt(remaining.lastIndex)
    }

    private fun refillRemaining(excluding: Int) {
        remaining.clear()
        remaining += (0 until size).filterNot { it == excluding }
        remaining.shuffle(random)
    }
}

internal data class QueueNeighborIndexes(
    val previous: List<Int> = emptyList(),
    val next: List<Int> = emptyList(),
)

/** Each side stops at a completed loop, so a small queue cannot repeat indefinitely. */
internal fun queueNeighborIndexes(
    queueSize: Int,
    currentIndex: Int,
    count: Int,
    step: (index: Int, forward: Boolean) -> Int,
): QueueNeighborIndexes {
    if (queueSize <= 1 || currentIndex !in 0 until queueSize || count <= 0) return QueueNeighborIndexes()
    fun inDirection(forward: Boolean): List<Int> = buildList {
        var index = currentIndex
        repeat(minOf(count, queueSize - 1)) {
            index = step(index, forward)
            if (index == currentIndex || index !in 0 until queueSize || index in this) return@buildList
            add(index)
        }
    }
    return QueueNeighborIndexes(previous = inDirection(false), next = inDirection(true))
}

/**
 * Once per anticipated queue occurrence, allow one extra URL warm-up close to a crossfade.
 * QQ deliberately strips account-bound stream URLs from neighboring rows. A finished read
 * can therefore still look cold on the next 16 ms tick. Never gate the arrival resolver.
 */
internal class CrossfadePrefetchGate {
    private var request = -1L
    private var revision = -1L
    private val warmed = mutableSetOf<String>()

    fun claim(queueRequest: Long, audioRevision: Long, nextUid: String?): Boolean {
        if (nextUid.isNullOrBlank()) return false
        if (request != queueRequest || revision != audioRevision) {
            warmed.clear()
            request = queueRequest
            revision = audioRevision
        }
        return warmed.add(nextUid)
    }
}

/** Plans a small circular warm-up window without ever expanding the whole online queue. */
internal fun onlineQueuePrefetchIndexes(
    queueSize: Int,
    centerIndex: Int,
    forward: Int = 4,
    backward: Int = 1,
): List<Int> {
    if (queueSize <= 1 || centerIndex !in 0 until queueSize) return emptyList()
    return buildList {
        for (offset in 1..forward.coerceAtLeast(0)) add((centerIndex + offset) % queueSize)
        for (offset in 1..backward.coerceAtLeast(0)) {
            add((centerIndex - offset).mod(queueSize))
        }
    }.distinct().filter { it != centerIndex }
}

/** Sequential fallback for an online queue that only exposes its current item to Media3. */
internal fun nextOnlineQueueIndex(
    queueSize: Int,
    currentIndex: Int,
): Int {
    if (queueSize <= 0 || currentIndex !in 0 until queueSize) return -1
    if (queueSize == 1) return currentIndex
    return (currentIndex + 1) % queueSize
}

internal const val PERSONAL_FM_EXTEND_REMAINING_THRESHOLD = 4

/** Returns true when an endless Netease Personal FM queue is close enough to its tail to prefetch more tracks. */
internal fun shouldProactivelyExtendPersonalFm(
    playlistKey: String?,
    fmPlaylistKey: String,
    queueSize: Int,
    currentIndex: Int,
    playMode: PlayMode,
    shuffleRemainingCount: Int,
): Boolean {
    if (playlistKey != fmPlaylistKey || queueSize <= 0 || currentIndex !in 0 until queueSize) return false
    val remaining = if (playMode == PlayMode.SHUFFLE) {
        shuffleRemainingCount
    } else {
        (queueSize - 1 - currentIndex).coerceAtLeast(0)
    }
    return remaining <= PERSONAL_FM_EXTEND_REMAINING_THRESHOLD
}

/** Returns true when advancing forward would hit the tail of Personal FM and should wait for fresh FM tracks first. */
internal fun shouldAwaitPersonalFmAtTail(
    playlistKey: String?,
    fmPlaylistKey: String,
    queueSize: Int,
    currentIndex: Int,
    playMode: PlayMode,
    shuffleRemainingCount: Int,
): Boolean {
    if (playlistKey != fmPlaylistKey || queueSize <= 0 || currentIndex !in 0 until queueSize) return false
    return if (playMode == PlayMode.SHUFFLE) {
        shuffleRemainingCount <= 0
    } else {
        currentIndex >= queueSize - 1
    }
}

/** Filters freshly fetched Personal FM songs against the existing queue, falling back past recent window if Netease cycles. */
internal fun filterFreshPersonalFmSongs(
    candidates: List<Song>,
    existingQueue: List<Song>,
): List<Song> {
    if (candidates.isEmpty()) return emptyList()
    val existingKeys = existingQueue.mapTo(HashSet(existingQueue.size)) { it.stableKey }
    val fresh = candidates.filter { existingKeys.add(it.stableKey) }
    if (fresh.isNotEmpty()) return fresh
    val recentKeys = existingQueue.takeLast(12).mapTo(HashSet()) { it.stableKey }
    val cycled = LinkedHashSet<String>()
    return candidates.filter { it.stableKey !in recentKeys && cycled.add(it.stableKey) }
}
