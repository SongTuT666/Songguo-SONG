package com.songguomusic.app.ui.components

import com.songguomusic.app.data.prefs.EmilyVisualSettings
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmilyTuningTest {
    private val defaults = EmilyVisualSettings()
    private val custom = defaults.copy(stageMode = "sections", stageJumpStrength = 1.2f,
        cameraStrength = .7f, depth = .62f, colorBoost = 1.42f, pointScale = 1.3f,
        intensity = .44f, flowSpeed = .65f, lyricScale = 1.21f, lyricGlow = false,
        lyricMotionStyle = "glitch", lyricDisplayMode = "dual", lyricTranslationMode = "current")

    @Test fun eachControlTouchesOnlyItsOwnRendererParameterAndAllPositionsRoundTrip() {
        val all = EmilyDial.entries
        assertEquals(8, all.map { it.tag }.distinct().size)
        assertEquals(setOf("wave","speed","jump","sway"), EmilyDial.rhythm.map { it.example }.toSet())
        for (dial in all) {
            assertEquals(defaults, dial.apply(defaults, Float.NaN))
            assertEquals(dial.minimum, dial.fromPosition(0f), .0001f)
            assertEquals(dial.maximum, dial.fromPosition(1f), .0001f)
            assertEquals(dial.home, dial.fromPosition(dial.position(dial.home)), .0001f)
            val previous = all.map { it.read(custom) }
            for (i in 0..100) {
                val x = dial.fromPosition(i / 100f)
                val v = dial.apply(custom, x)
                assertEquals(v, v.normalized())
                assertEquals(v, EmilyVisualSettings.fromStored(v.toStored()))
                assertTrue(dial.format(x).isNotBlank())
                all.forEachIndexed { j, control ->
                    assertEquals(if (control == dial) x else previous[j], control.read(v), .0001f)
                }
            }
        }
        assertEquals("关闭", EmilyDial.JUMP.format(0f))
        assertEquals("1.00×", EmilyDial.SPEED.format(1f))
        assertEquals("0", EmilyDial.LIGHT.format(1f))
        assertEquals("100%", EmilyDial.SWAY.format(EmilyDial.SWAY.maximum))
    }

    @Test fun comparisonAndResetAreScopedToTheVisiblePage() {
        assertEquals(custom.copy(pointScale = 1f, colorBoost = 1.1f, depth = .28f),
            EmilyTuningSection.COVER.copyLook(custom, defaults))
        assertEquals(custom.copy(cameraStrength = .2f, stageJumpStrength = .2f,
            intensity = .85f, flowSpeed = 1f), EmilyTuningSection.RHYTHM.copyLook(custom, defaults))
        assertEquals(custom.copy(lyricDisplayMode = "cinema", lyricMotionStyle = "float",
            lyricGlow = true, lyricScale = 1f, lyricTranslationMode = "multi"),
            EmilyTuningSection.LYRICS.copyLook(custom, defaults))
        for (part in EmilyTuningSection.entries) {
            val reset = part.copyLook(custom, defaults)
            assertEquals(custom.stageMode, reset.stageMode)
            assertEquals(custom, part.copyLook(reset, custom))
        }
    }

    @Test fun stylesRetainLyricsAndAiAndDontClaimAChangedDialIsAPreset() {
        for (preset in EmilyStagePresets) {
            val next = preset.apply(custom)
            assertEquals(custom.stageMode, next.stageMode)
            assertEquals(custom.lyricMotionStyle, next.lyricMotionStyle)
            assertEquals(custom.lyricScale, next.lyricScale, 0f)
            assertEquals(custom.lyricGlow, next.lyricGlow)
            assertEquals(1, EmilyStagePresets.count { it.matches(next) })
            assertFalse(preset.matches(next.copy(intensity = next.intensity + .01f)))
            assertEquals(next, preset.apply(next))
        }
        assertTrue(EmilyStagePresets.first().matches(defaults))
        assertNull(EmilyStagePresets.firstOrNull { it.matches(custom) })
    }

    @Test fun onlyStageSwitchChangesAiAndItRemembersTheLastChoice() {
        assertFalse(defaults.stageEnabled)
        assertEquals("arrange", defaults.withStageEnabled(true).stageMode)
        assertEquals("original", EmilyVisualSettings.fromStored("""{"stageMode":"unknown"}""").stageMode)
        assertEquals(defaults, EmilyVisualSettings.fromStored("""{"previousStageMode":"bad"}"""))
        for (mode in listOf("parts", "sections", "arrange")) {
            val legacy = EmilyVisualSettings.fromStored("""{"schemaVersion":6,"stageMode":"$mode"}""")
            assertTrue(legacy.stageEnabled)
            assertEquals(mode, legacy.stageMode)
            val off = legacy.withStageEnabled(false)
            assertFalse(off.stageEnabled)
            assertEquals("original", off.stageMode)
            val reopened = EmilyVisualSettings.fromStored(off.toStored())
            assertEquals(legacy, reopened.withStageEnabled(true))
            assertEquals(mode, EmilyStagePresets.last().apply(reopened).withStageEnabled(true).stageMode)
        }
    }

    @Test fun stageIsAvailableUnderAppearanceRegardlessOfTheAudioTransitionMode() {
        assertEquals(SettingsCategory.APPEARANCE, SettingsCategory.forSection("ai-stage"))
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("ai-stems"))
    }

    @Test fun phaseLabelsDistinguishReadyFromLiveFallbackAndReducedMotion() {
        assertNotEquals(emilyStageStatus("ready", true, false), emilyStageStatus("ready", false, false))
        assertTrue(emilyStageStatus("ready", true, false).contains("新分析"))
        assertTrue(emilyStageStatus("preview", true, false).contains("首段"))
        assertNotEquals(emilyStageStatus("preview", true, false), emilyStageStatus("preview", false, false))
        assertTrue(emilyStageStatus("prewarm", true, false).contains("预分析"))
        assertNotEquals(emilyStageStatus("prewarm", true, false), emilyStageStatus("prewarm", false, false))
        assertTrue(emilyStageStatus("unavailable", true, false).contains("实时频谱"))
        assertTrue(emilyStageStatus("ready", true, true).contains("减少"))
        assertTrue(emilyStageStatus("disk", true, false).contains("复用"))
        assertTrue(emilyStageStatus("memory", true, false).contains("复用"))
        assertNotEquals(emilyStageStatus("ready", true, false), emilyStageStatus("disk", true, false))
        assertNotEquals(emilyStageStatus("disk", true, false), emilyStageStatus("memory", true, false))
        assertNotEquals(emilyStageStatus("ready", true, false), emilyStageStatus("prewarm", true, false))
        assertTrue(emilyStageStatus("comparing", true, false).contains("松开后恢复"))
    }
}
