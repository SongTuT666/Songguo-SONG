package com.songguomusic.app.visual.emily

import com.songguomusic.app.data.prefs.EmilyVisualSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricAnalysisPolicyTest {
    @Test fun freshInstallDoesNotDependOnVisitingStageOrEnableRemoteReading() {
        val original = EmilyVisualSettings()
        assertEquals(LyricAnalysisPolicy.ON_DEVICE, lyricAnalysisPolicy(original, false))
        assertEquals(LyricAnalysisPolicy.ON_DEVICE, lyricAnalysisPolicy(original, true))
        assertEquals("original", original.stageMode)
    }

    @Test fun explicitStageChoiceAndIndependentMandarinOptIn() {
        for (mode in listOf("parts", "sections", "arrange")) {
            val stage = EmilyVisualSettings(stageMode = mode)
            assertEquals(LyricAnalysisPolicy.ALLOW_STAGE_SOURCE, lyricAnalysisPolicy(stage, false))
            val off = stage.withStageEnabled(false)
            assertEquals(LyricAnalysisPolicy.OFF, lyricAnalysisPolicy(off, false))
            assertEquals(LyricAnalysisPolicy.ON_DEVICE, lyricAnalysisPolicy(off, true))
            assertEquals(mode, off.previousStageMode)
            assertEquals(stage, off.withStageEnabled(true))
        }
    }
}
