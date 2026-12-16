package com.songguomusic.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LyricGrabTest {
    @Test fun theFirstDragFramePreservesEveryVisibleRowEvenAtAScrollLimit() {
        val gaps = floatArrayOf(0f, 46f, 138f, 238f)
        for (consumed in listOf(-138f, -96f, -12f, 0f)) {
            for (offset in gaps) {
                val top = 312f
                assertEquals(top + offset, top - consumed + lyricGrabOffset(offset, consumed, 0f), .001f)
                assertEquals(0f, lyricGrabOffset(offset, consumed, 1f), .001f)
            }
        }
    }

    @Test fun heldRowTracksInputWhileNeighborsReturnWithoutOvershoot() {
        for (offset in listOf(-30f, 0f, 46f, 138f, 238f)) {
            var distance = Float.MAX_VALUE
            for (i in 0..120) {
                val progress = i / 120f
                assertEquals(0f, lyricGrabOffset(138f, -138f, progress), .00001f)
                val value = abs(lyricGrabOffset(offset, -138f, progress))
                assertTrue(value <= distance)
                distance = value
            }
            assertEquals(0f, distance, .00001f)
        }
    }

    @Test fun contactUsesActualTranslatedBoxesNotTheUnshiftedLayout() {
        val down = 685f
        assertEquals(0f, lyricContactDistance(down, 540f + 100f, 90), 0f)
        assertEquals(35f, lyricContactDistance(down, 620f + 100f, 80), 0f)
        assertEquals(55f, lyricContactDistance(down, 540f, 90), 0f)
    }

    @Test fun scrollTrailRingBufferInterpolatesAcrossWrapAroundAndGrowth() {
        val trail = LyricScrollTrail(delayNanos = 200_000_000L)
        for (i in 0..80) {
            trail.record(i * 10_000_000L, i * 10f)
        }
        // Retained window covers at least [600ms, 800ms]
        assertEquals(655f, trail.positionAt(655_000_000L), 0.01f)
        assertEquals(795f, trail.positionAt(795_000_000L), 0.01f)
        assertEquals(800f, trail.positionAt(850_000_000L), 0.01f)
    }
}
