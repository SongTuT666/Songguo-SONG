package com.songguomusic.app.ui.components

import com.songguomusic.app.data.prefs.ONBOARDING_SKIP_ALL_TOKEN
import com.songguomusic.app.data.prefs.decodeSeenOnboardingScenes
import com.songguomusic.app.data.prefs.encodeSeenOnboardingScenes
import com.songguomusic.app.ui.screens.playlist.playlistSearchFieldCanFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingGuideTest {
    @Test
    fun allScenesAndStepsHaveUniqueIdsAndValidFallbackBounds() {
        val sceneIds = OnboardingScene.entries.map(OnboardingScene::id)
        assertEquals(sceneIds.size, sceneIds.toSet().size)
        val stepIds = OnboardingScene.entries.flatMap { it.steps }.map(OnboardingStep::id)
        assertEquals(stepIds.size, stepIds.toSet().size)
        OnboardingScene.entries.forEach { scene ->
            assertTrue(scene.sceneLabel.isNotBlank())
            assertTrue(scene.steps.isNotEmpty())
            scene.steps.forEach { step ->
                assertTrue(step.title.isNotBlank() && step.detail.isNotBlank())
                assertTrue("Step ${step.id} should bind a live anchorKey", !step.anchorKey.isNullOrBlank())
                assertTrue(step.fallbackLeftF < step.fallbackRightF)
                assertTrue(step.fallbackTopF < step.fallbackBottomF)
            }
        }
        assertEquals(2, OnboardingScene.HOME.steps.size)
        assertEquals(1, OnboardingScene.ACCOUNT.steps.size)
        assertEquals(1, OnboardingScene.ACCOUNT_EXPANDED.steps.size)
        assertEquals(4, OnboardingScene.DAILY_PAPER.steps.size)
        assertEquals(2, OnboardingScene.DAILY_CD.steps.size)
        assertEquals(4, OnboardingScene.PLAYLIST.steps.size)
        assertEquals(3, OnboardingScene.PLAYER.steps.size)
    }

    @Test
    fun dailyOnboardingResolvesPaperAndCdModesIndependently() {
        assertNull(resolveDailyOnboardingScene(DailyShelfOnboardingMode.NONE))
        assertEquals(OnboardingScene.DAILY_PAPER, resolveDailyOnboardingScene(DailyShelfOnboardingMode.PAPER))
        assertEquals(OnboardingScene.DAILY_CD, resolveDailyOnboardingScene(DailyShelfOnboardingMode.CD))

        val seenOldCd = decodeSeenOnboardingScenes(encodeSeenOnboardingScenes(setOf(OnboardingScene.DAILY_CD.id)))
        assertTrue(OnboardingScene.isSeen(seenOldCd, OnboardingScene.DAILY_CD))
        assertFalse(OnboardingScene.isSeen(seenOldCd, OnboardingScene.DAILY_PAPER))

        // Legacy skip-all ("*") must still allow the new 相纸歌片 guide once until explicitly seen.
        val legacySkippedState = OnboardingSeenState(
            seenScenes = decodeSeenOnboardingScenes(ONBOARDING_SKIP_ALL_TOKEN),
            dailyPaperSeen = false,
        )
        assertTrue(OnboardingScene.isSeen(legacySkippedState, OnboardingScene.DAILY_CD))
        assertTrue(OnboardingScene.isSeen(legacySkippedState, OnboardingScene.HOME))
        assertFalse(OnboardingScene.isSeen(legacySkippedState, OnboardingScene.DAILY_PAPER))

        val completedPaperState = legacySkippedState.copy(dailyPaperSeen = true)
        assertTrue(OnboardingScene.isSeen(completedPaperState, OnboardingScene.DAILY_PAPER))
    }

    @Test
    fun playlistSearchFieldRejectsFocusWhenPlayerOrPickerCoversSource() {
        assertTrue(playlistSearchFieldCanFocus(editable = true, pickerOwnsSource = false, playerCoversSource = false))
        assertFalse(playlistSearchFieldCanFocus(editable = true, pickerOwnsSource = false, playerCoversSource = true))
        assertFalse(playlistSearchFieldCanFocus(editable = true, pickerOwnsSource = true, playerCoversSource = false))
        assertFalse(playlistSearchFieldCanFocus(editable = false, pickerOwnsSource = false, playerCoversSource = false))
    }

    @Test
    fun encodeDecodeRoundTripAndSkipAllBehavior() {
        val encoded = encodeSeenOnboardingScenes(setOf(OnboardingScene.HOME.id, OnboardingScene.PLAYER.id))
        val decoded = decodeSeenOnboardingScenes(encoded)
        assertTrue(OnboardingScene.isSeen(decoded, OnboardingScene.HOME))
        assertTrue(OnboardingScene.isSeen(decoded, OnboardingScene.PLAYER))
        assertFalse(OnboardingScene.isSeen(decoded, OnboardingScene.ARCHIVE))

        val skipped = decodeSeenOnboardingScenes(ONBOARDING_SKIP_ALL_TOKEN)
        assertTrue(OnboardingScene.entries.all { OnboardingScene.isSeen(skipped, it) })
    }
}
