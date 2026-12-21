package com.songguomusic.app.player

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.prefs.DEFAULT_DESKTOP_LYRICS_FONT_SP
import com.songguomusic.app.data.prefs.DESKTOP_LYRICS_COLOR_COUNT
import com.songguomusic.app.data.prefs.MAX_DESKTOP_LYRICS_FONT_SP
import com.songguomusic.app.data.prefs.MIN_DESKTOP_LYRICS_FONT_SP
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopLyricsOverlayTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun desktopLyricsPreferencesPersistClampAndUnlockOnDisable() = runBlocking {
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("desktop-lyrics"))
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(folder.root, "desktop_lyrics.preferences_pb")
        }
        try {
            val repo = SettingsRepository(store)
            val init = repo.desktopLyricsConfig.first()
            assertFalse(init.enabled)
            assertFalse(init.locked)
            assertTrue(init.showTranslation)
            assertEquals(DEFAULT_DESKTOP_LYRICS_FONT_SP, init.fontSizeSp, 0.01f)
            assertEquals(0, init.colorPreset)

            repo.setDesktopLyricsEnabled(true)
            repo.setDesktopLyricsLocked(true)
            repo.setDesktopLyricsShowTranslation(false)
            repo.setDesktopLyricsFontSizeSp(99f)
            repo.setDesktopLyricsColorPreset(99)
            repo.setDesktopLyricsPositionYFraction(2.0f)

            val updated = repo.desktopLyricsConfig.first()
            assertTrue(updated.enabled)
            assertTrue(updated.locked)
            assertFalse(updated.showTranslation)
            assertEquals(MAX_DESKTOP_LYRICS_FONT_SP, updated.fontSizeSp, 0.01f)
            assertEquals(DESKTOP_LYRICS_COLOR_COUNT - 1, updated.colorPreset)
            assertEquals(0.88f, updated.positionYFraction, 0.001f)

            repo.setDesktopLyricsFontSizeSp(4f)
            repo.setDesktopLyricsColorPreset(-3)
            repo.setDesktopLyricsPositionYFraction(-1f)
            repo.setDesktopLyricsLandscapePositionYFraction(0.18f)
            val lowClamped = repo.desktopLyricsConfig.first()
            assertEquals(MIN_DESKTOP_LYRICS_FONT_SP, lowClamped.fontSizeSp, 0.01f)
            assertEquals(0, lowClamped.colorPreset)
            assertEquals(0.02f, lowClamped.positionYFraction, 0.001f)
            assertEquals(0.18f, lowClamped.landscapePositionYFraction, 0.001f)
            assertEquals(0.02f, resolveDesktopLyricsYFraction(lowClamped, isLandscape = false), 0.001f)
            assertEquals(0.18f, resolveDesktopLyricsYFraction(lowClamped, isLandscape = true), 0.001f)

            // Disabling desktop lyrics must automatically clear lock state so re-enabling isn't stuck locked.
            repo.setDesktopLyricsEnabled(false)
            val disabled = repo.desktopLyricsConfig.first()
            assertFalse(disabled.enabled)
            assertFalse(disabled.locked)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun wordSweepTracksSyllablesAndLeavesLineOnlyLyricsFull() {
        val wordLine = LyricLine(
            timeMs = 1_000L,
            text = "星光落满窗",
            words = listOf(
                LyricWord(text = "星光", timeMs = 1_000L, durationMs = 400L, startChar = 0, endChar = 2),
                LyricWord(text = "落满", timeMs = 1_600L, durationMs = 400L, startChar = 2, endChar = 4),
                LyricWord(text = "窗", timeMs = 2_000L, durationMs = 500L, startChar = 4, endChar = 5),
            ),
        )
        assertEquals(0f, computeDesktopLyricWordCharProgress(wordLine, 900L), 0.001f)
        assertEquals(1f, computeDesktopLyricWordCharProgress(wordLine, 1_200L), 0.001f)
        assertEquals(2f, computeDesktopLyricWordCharProgress(wordLine, 1_500L), 0.001f)
        assertEquals(3f, computeDesktopLyricWordCharProgress(wordLine, 1_800L), 0.001f)
        assertEquals(4.5f, computeDesktopLyricWordCharProgress(wordLine, 2_250L), 0.001f)
        assertEquals(1f, computeDesktopLyricWordSweepFraction(wordLine, 3_000L), 0.001f)

        val lineOnly = LyricLine(timeMs = 1_000L, text = "普通行级歌词")
        assertEquals(1f, computeDesktopLyricWordSweepFraction(lineOnly, 1_050L), 0.001f)

        // Constant-velocity pixel sweep interpolates linearly across variable-width words at sub-ms resolution
        val pxAtMidFirst = computeDesktopLyricSweepPx(
            line = wordLine,
            textLen = wordLine.text.length,
            fullWidthPx = 200f,
            adjustedPosMs = 1_200.0,
            measurePrefix = { it * 40f },
        )
        assertEquals(40f, pxAtMidFirst, 0.01f)
        val pxQuarterIntoSecond = computeDesktopLyricSweepPx(
            line = wordLine,
            textLen = wordLine.text.length,
            fullWidthPx = 200f,
            adjustedPosMs = 1_700.0,
            measurePrefix = { it * 40f },
        )
        assertEquals(100f, pxQuarterIntoSecond, 0.01f)
    }

    @Test
    fun activeLineSearchAndWindowYClampingWorkAccurately() {
        val lines = listOf(
            LyricLine(timeMs = 5_000L, text = "第一句"),
            LyricLine(timeMs = 9_000L, text = "   "),
            LyricLine(timeMs = 12_000L, text = "第二句"),
        )
        assertNull(findActiveDesktopLyricLine(lines, 4_999L))
        assertEquals("第一句", findActiveDesktopLyricLine(lines, 5_000L)?.text)
        assertNull(findActiveDesktopLyricLine(lines, 10_000L))
        assertEquals("第二句", findActiveDesktopLyricLine(lines, 15_000L)?.text)

        val y = computeDesktopLyricsWindowY(
            screenHeightPx = 3_168,
            viewHeightPx = 220,
            yFraction = 0.25f,
            topInsetPx = 120,
            bottomInsetPx = 80,
        )
        assertTrue(y in 120..(3_168 - 80 - 220))
        val backFrac = computeDesktopLyricsYFraction(
            windowY = y,
            screenHeightPx = 3_168,
            viewHeightPx = 220,
            topInsetPx = 120,
            bottomInsetPx = 80,
        )
        assertEquals(0.25f, backFrac, 0.01f)
    }

    @Test
    fun coverAccentLiftProducesBrightOpaqueReadableColor() {
        val darkBlue = 0xFF0A1E3D.toInt()
        val lifted = liftAccentForDesktopLyrics(darkBlue)
        assertEquals(0xFF, (lifted ushr 24) and 0xFF)
        val r = (lifted ushr 16) and 0xFF
        val g = (lifted ushr 8) and 0xFF
        val b = lifted and 0xFF
        assertTrue("Expected bright lifted highlight channel >= 240, got ($r,$g,$b)", maxOf(r, g, b) >= 240)
        assertEquals(DESKTOP_LYRICS_COLOR_PRESETS[0].previewArgb, liftAccentForDesktopLyrics(0xFF222222.toInt()))
        assertEquals(DESKTOP_LYRICS_COLOR_PRESETS[2].previewArgb, resolveDesktopLyricsHighlightColor(2, darkBlue))
    }

    @Test
    fun inAppForegroundAutoHideAndLandscapeCutoutBoundsWorkCleanly() {
        // Hidden inside 松果 SONG unless user is actively inside Settings preview
        assertFalse(
            shouldDisplayDesktopLyricsOverlay(
                enabled = true,
                canDrawOverlays = true,
                pausedHidden = false,
                appInForeground = true,
                settingsPreviewActive = false,
            ),
        )
        assertTrue(
            shouldDisplayDesktopLyricsOverlay(
                enabled = true,
                canDrawOverlays = true,
                pausedHidden = false,
                appInForeground = true,
                settingsPreviewActive = true,
            ),
        )
        assertTrue(
            shouldDisplayDesktopLyricsOverlay(
                enabled = true,
                canDrawOverlays = true,
                pausedHidden = false,
                appInForeground = false,
                settingsPreviewActive = false,
            ),
        )
        assertFalse(
            shouldDisplayDesktopLyricsOverlay(
                enabled = true,
                canDrawOverlays = true,
                pausedHidden = true,
                appInForeground = false,
                settingsPreviewActive = false,
            ),
        )

        // Landscape gaming display (3168x1440, density 3.5, 110px left camera notch)
        val (left, right) = computeDesktopLyricsContentHorizontalBounds(
            viewWidthPx = 3_168f,
            safeLeftPx = 110,
            safeRightPx = 0,
            isLandscape = true,
            density = 3.5f,
        )
        assertTrue("Left bound must clear left cutout", left >= 110f + 24f * 3.5f)
        assertEquals(540f * 3.5f, right - left, 1f)
    }
}
