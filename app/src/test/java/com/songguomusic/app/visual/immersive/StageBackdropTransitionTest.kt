package com.songguomusic.app.visual.immersive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageBackdropTransitionTest {
    @Test fun manualFadeStartsGentlyAndFinishesAfterParticlesAtAnyCadence() {
        for (hz in listOf(24, 30, 60, 90, 120)) {
            val fade = StageBackdropTransition()
            assertFalse(fade.isRunning)
            assertEquals(1f, fade.weight, 0f)
            fade.settleFrom(0f)
            val dt = 1f / hz
            repeat(hz * 2) { i ->
                val previous = fade.weight
                val w = fade.advance(dt, dt, false, null)
                val seconds = (i + 1) * dt
                assertTrue(w in previous..1f)
                if (seconds <= .20f) assertTrue(w < .08f)
                if (seconds in .47f.. .51f) assertTrue(w in .34f.. .42f)
                if (seconds in .94f.. .99f) assertTrue(w in .88f.. .94f)
                if (seconds >= 1.2f) assertEquals(1f, w, 0f)
            }
            assertFalse(fade.isRunning)
        }
    }

    @Test fun scaledTimeChangesManualDurationAndReducedMotionSettlesImmediately() {
        val fade = StageBackdropTransition()
        fade.settleFrom(0f)
        repeat(59) { fade.advance(.01f, .02f, false, null) }
        assertEquals(.5f, fade.weight, .0001f)
        assertEquals(1f, fade.advance(0f, .02f, true, null), 0f)
        assertFalse(fade.isRunning)
    }

    @Test fun lateMixPreviewCatchesUpGraduallyAndSleepsOnPause() {
        val fade = StageBackdropTransition()
        fade.settleFrom(0f)
        assertTrue(fade.advance(0f, .033f, false, .85f) in .06f.. .07f)
        repeat(60) { fade.advance(0f, .033f, false, .85f) }
        assertEquals(.85f, fade.weight, 0f)
        assertFalse(fade.isRunning)
        assertTrue(fade.advance(0f, .033f, false, .30f) in .78f.. .80f)
        fade.settleFrom(fade.weight)
        repeat(40) { fade.advance(.033f, .033f, false, null) }
        assertEquals(1f, fade.weight, 0f)
        assertFalse(fade.isRunning)
    }

    @Test fun cancellingMixReversesFromTheVisibleColour() {
        val fade = StageBackdropTransition()
        fade.settleFrom(0f)
        repeat(35) { fade.advance(.02f, .02f, false, .38f) }
        val w = fade.weight
        fade.settleFrom(1f - w)
        assertEquals(w, 1f - fade.advance(0f, 0f, false, null), .00001f)
        repeat(50) { fade.advance(.02f, .02f, false, null) }
        assertEquals(1f, fade.weight, 0f)
    }

    @Test fun rapidSkipsRebaseTheBlurredTextureInsteadOfPromotingAnUnseenCover() {
        val red = intArrayOf(0xffff0000.toInt(), 0xff002040.toInt())
        val blue = intArrayOf(0xff0000ff.toInt(), 0xff804020.toInt())
        val visible = visibleBackdropPixels(red, blue, .25f)
        assertArrayEquals(intArrayOf(0xffbf0040.toInt(), 0xff202838.toInt()), visible)
        assertArrayEquals(visible, visibleBackdropPixels(visible, red, 0f))
        assertArrayEquals(red, visibleBackdropPixels(visible, red, 1f))
    }
}
