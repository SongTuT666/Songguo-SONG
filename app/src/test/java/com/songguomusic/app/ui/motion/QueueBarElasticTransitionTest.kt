package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.SnapSpec
import androidx.compose.ui.geometry.Rect
import com.songguomusic.app.ui.components.ButtonGlassExpansionProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueBarElasticTransitionTest {

    @Test
    fun queueBarSurfaceSpecUsesHarmonizedUnderdampedQElasticSpringsAndHonorsReducedMotion() {
        val normal = SongMotionScheme(systemDurationScale = 1f, animationSpeed = 1f)
        val open = queueBarSurfaceSpec(normal, opening = true) as SpringSpec<Float>
        val close = queueBarSurfaceSpec(normal, opening = false) as SpringSpec<Float>
        assertEquals(QueueBarOpeningDamping, open.dampingRatio, 1e-4f)
        assertEquals(QueueBarOpeningStiffness, open.stiffness, 1e-4f)
        assertEquals(QueueBarClosingDamping, close.dampingRatio, 1e-4f)
        assertEquals(QueueBarClosingStiffness, close.stiffness, 1e-4f)
        assertTrue(open.dampingRatio in 0.70f..0.85f)
        assertTrue(close.dampingRatio in 0.75f..0.90f)

        val disabled = SongMotionScheme(systemDurationScale = 0f, animationSpeed = 1f)
        assertTrue(queueBarSurfaceSpec(disabled, opening = true) is SnapSpec<Float>)
        assertTrue(queueBarSurfaceSpec(disabled, opening = false) is SnapSpec<Float>)
    }

    @Test
    fun bottomDockedCenteredPlaybackBarExpandsSymmetricallyAndReboundsAboveUpperEdge() {
        val density = 4f
        val fullBar = Rect(left = 80f, top = 2608f, right = 1360f, bottom = 2840f)
        val queueCard = Rect(left = 80f, top = 1240f, right = 1360f, bottom = 2840f)

        // Mid-expansion preserves exact horizontal bounds and bottom dock lock.
        val mid = elasticCapsuleMenuBounds(fullBar, queueCard, progress = 0.45f, density = density, bottomDocked = true)
        assertEquals(80f, mid.left, 0.5f)
        assertEquals(1360f, mid.right, 0.5f)
        assertEquals(2840f, mid.bottom, 0.5f)
        assertTrue(mid.top in queueCard.top..fullBar.top)

        // Opening Q-elastic overshoot lifts only the upper edge smoothly within bounded range.
        val over = elasticCapsuleMenuBounds(fullBar, queueCard, progress = 1.03f, density = density, bottomDocked = true)
        assertEquals(80f, over.left, 0.5f)
        assertEquals(1360f, over.right, 0.5f)
        assertEquals(2840f, over.bottom, 0.5f)
        assertTrue(over.top < queueCard.top)
        assertTrue(queueCard.top - over.top <= 11f * density + 0.1f)

        // Closing soft catch compresses only the upper edge symmetrically with zero horizontal skew.
        val catchClose = elasticCapsuleMenuBounds(fullBar, queueCard, progress = -0.02f, density = density, bottomDocked = true)
        assertEquals(80f, catchClose.left, 0.5f)
        assertEquals(1360f, catchClose.right, 0.5f)
        assertEquals(2840f, catchClose.bottom, 0.5f)
        assertTrue(catchClose.top > fullBar.top)
        assertTrue(catchClose.top - fullBar.top <= 4f * density + 0.1f)
    }

    @Test
    fun compactCenteredMiniBarExpandsHorizontallySymmetricallyWithoutRightBias() {
        val density = 4f
        val compactBar = Rect(left = 328f, top = 2608f, right = 1112f, bottom = 2840f)
        val queueCard = Rect(left = 80f, top = 1240f, right = 1360f, bottom = 2840f)

        val mid = elasticCapsuleMenuBounds(compactBar, queueCard, progress = 0.5f, density = density, bottomDocked = true)
        assertEquals(720f, mid.center.x, 0.5f)
        assertEquals(2840f, mid.bottom, 0.5f)
    }

    @Test
    fun playbackBarContentAlphaWaitsForTravellingCurrentTrackBeforeBloomingRows() {
        val profile = ButtonGlassExpansionProfile.PLAYBACK_BAR
        assertEquals(0f, profile.contentAlpha(0f), 1e-4f)
        assertEquals(0f, profile.contentAlpha(0.35f), 1e-4f)
        assertTrue(profile.contentAlpha(0.60f) in 0.35f..0.65f)
        assertEquals(1f, profile.contentAlpha(0.85f), 1e-4f)
        assertEquals(1f, profile.contentAlpha(1f), 1e-4f)
    }
}
