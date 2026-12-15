package com.songguomusic.app.ui.screens.player

import com.songguomusic.app.player.MixKind
import com.songguomusic.app.player.bridgeMixStatus
import com.songguomusic.app.player.MixStage
import com.songguomusic.app.player.MixStatus
import org.junit.Assert.*
import org.junit.Test

class PlayerMixCueTest {
    @Test fun everyDrawnBarHasAValidPhaseAndStaysInsideTheCue() {
        for (p in listOf(0f, .08f, .5f, 1f)) {
            var previous = 0f
            var count = 0
            forEachMixBar(p, p) { x, height, strength ->
                assertTrue(x > previous && x < 1f)
                assertTrue(height in 0f..1f && strength in 0f..1f)
                previous = x
                count++
            }
            assertEquals(com.songguomusic.app.ui.components.QueueEqualizerBarCount, count)
        }
    }

    @Test fun progressDoesNotRestartTextAndOnlyEnhancedAudioGetsAiName() {
        val live = MixStatus(MixStage.MIXING, "Title", .12f)
        assertEquals(live.cueText(), live.copy(progress = .83f).cueText())
        assertEquals("智能混音中", live.cueText())
        assertEquals("AI 混音中", live.copy(ai = true).cueText())
    }

    @Test fun idleAudioNeverShowsActiveCaption() {
        assertEquals("正在准备智能混音", MixStatus(MixStage.PREPARING, "X").cueText())
        assertEquals("智能混音就绪", MixStatus(MixStage.READY, " ").cueText())
        assertEquals("AI 混音就绪", MixStatus(MixStage.READY, " X ", ai = true).cueText())
    }

    @Test fun onlyTheFinalChoiceShowsReadyAfterTwoPreparationStages() {
        fun sequence(enhanced: Boolean) = listOf(
            bridgeMixStatus("B", "planning", false, -1, 0, false),
            bridgeMixStatus("B", "waiting", false, -1, 0, false, retrying = true),
            bridgeMixStatus("B", "armed", true, -1, 9000, false, preparingAi = true),
            bridgeMixStatus("B", "armed", true, -1, 9000, enhanced,
                if (enhanced) MixKind.AI_ARRANGED else MixKind.SMART),
        ).map { checkNotNull(it).cueText() }.distinct()
        val pending = listOf("正在准备智能混音", "正在准备 AI 混音")
        assertEquals(pending + "AI 混音就绪", sequence(true))
        assertEquals(pending + "智能混音就绪", sequence(false))
    }

    @Test fun preparationNamesWorkWhilePlaybackNamesOnlyTheSelectedPrint() {
        val pending = MixStatus(MixStage.PREPARING, "X", kind = MixKind.AI)
        assertEquals("正在准备 AI 混音", pending.cueText())
        assertEquals("智能混音就绪", pending.copy(stage = MixStage.READY).cueText())
        for ((kind, label) in listOf(
            MixKind.SMART to "智能混音",
            MixKind.ADAPTIVE to "自适应混音",
            MixKind.AI_CLASSIC to "AI 混音",
            MixKind.AI_ARRANGED to "AI 混音",
        )) {
            val ai = kind == MixKind.AI_CLASSIC || kind == MixKind.AI_ARRANGED
            val ready = MixStatus(MixStage.READY, "Title", ai = ai, kind = kind)
            val active = ready.copy(stage = MixStage.MIXING)
            assertEquals("${label}就绪", ready.cueText())
            assertEquals("${label}中", active.cueText())
            assertEquals(active.cueText(), active.copy(progress = .56f, nextTitle = "下一首").cueText())
        }
    }
}
