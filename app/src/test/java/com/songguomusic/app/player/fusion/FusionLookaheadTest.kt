package com.songguomusic.app.player.fusion

import com.songguomusic.app.player.PlayMode
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class FusionLookaheadTest {

    @Test fun lookaheadPolicyPermitsHealthySequentialAndDeterministicShuffleIdleWindows() {
        assertTrue(
            shouldRunFusionLookahead(
                aiEnabled = true, isPlaying = true, isMixing = false, preparingPrimaryAi = false,
                remainingMs = 120_000L, nextDurationMs = 180_000L, playMode = PlayMode.LIST_LOOP,
                powerSaveMode = false, thermalThrottled = false, sameTrack = false,
                eitherTrial = false, sleepWaitingForTrackEnd = false,
            ),
        )
        // Deterministic shuffle bag (ShuffleQueueNavigator / ExoPlayer ShuffleOrder) is permitted down to 38 s remaining.
        assertTrue(
            shouldRunFusionLookahead(
                aiEnabled = true, isPlaying = true, isMixing = false, preparingPrimaryAi = false,
                remainingMs = 38_000L, nextDurationMs = 180_000L, playMode = PlayMode.SHUFFLE,
                powerSaveMode = false, thermalThrottled = false, sameTrack = false,
                eitherTrial = false, sleepWaitingForTrackEnd = false,
            ),
        )
        // Reject when remaining time is too short (< 38 s), mixing active, primary AI still running, or repeat-one.
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 37_999L, 180_000L, PlayMode.LIST_LOOP, false, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, true, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, true, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, false, false, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(false, true, false, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 120_000L, 35_000L, PlayMode.LIST_LOOP, false, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 120_000L, 180_000L, PlayMode.REPEAT_ONE, false, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, true, false, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, true, false, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, false, true, false, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, false, false, true, false))
        assertFalse(shouldRunFusionLookahead(true, true, false, false, 120_000L, 180_000L, PlayMode.LIST_LOOP, false, false, false, false, true))
    }

    @Test fun diskCacheHasCachedEntryDetectsStandardAndAiEntriesWithoutReadingSamples() {
        val dir = Files.createTempDirectory("song-lookahead-cache").toFile()
        try {
            val cache = FusionDiskCache(dir)
            val key = "a".repeat(64)
            assertFalse(cache.hasCachedEntry(key, ai = true))
            cache.setLimitMb(32)
            assertFalse(cache.hasCachedEntry(key, ai = true))
            val t = FusionTimeline(1_000_000L, 5_000_000L, 2_000_000L, 2_000_000L, 0.0, 0.0, 0, nativeSplitUs = 1_000_000L)
            val offer = FusionOffer(t, FloatArray(48_000 * 4) { 0.1f }, aiArrangement = "groove")
            cache.write(key, offer, ai = true, cacheRevision = cache.revision)
            assertTrue(cache.hasCachedEntry(key, ai = true))
            assertFalse(cache.hasCachedEntry(key, ai = false))
            cache.setLimitMb(0)
            assertFalse(cache.hasCachedEntry(key, ai = true))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun diskCacheHasCachedStemChecksSizeWithoutReadingPayload() {
        val dir = Files.createTempDirectory("song-stem-head-check").toFile()
        try {
            val cache = FusionDiskCache(dir)
            val id = "b".repeat(64)
            cache.setLimitMb(64)
            assertFalse(cache.hasCachedStem(id, cache.revision))
            val parts = Array(4) { FloatArray(StemBlocks.COUNT) { 0.05f } }
            cache.writeStems(id, parts, cache.revision)
            assertTrue(cache.hasCachedStem(id, cache.revision))
            assertFalse(cache.hasCachedStem(id, cache.revision + 1))
            assertFalse(cache.hasCachedStem("not-a-digest", cache.revision))
        } finally {
            dir.deleteRecursively()
        }
    }
}
