package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.*
import com.songguomusic.app.player.VisualHandoff
import com.songguomusic.app.player.fusion.FusionOffer
import com.songguomusic.app.player.fusion.FusionTimeline
import com.songguomusic.app.player.fusion.StageTrace
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LyricTimelineTest {
    private fun line(start: Long, end: Long, name: String = "声") = LyricLine(
        start, name, words = listOf(LyricWord(name, start, end - start, 0, name.length)))
    private fun timeline(vararg lines: LyricLine) = LyricTimeline(LyricDocument(lines.toList()).forPlayerLyrics())

    @Test fun earlyStartStackingAndNestedShortPhraseKeepOneAnchor() {
        val t = timeline(line(100, 3800).copy(timeMs = 900), line(100, 1000).copy(isBackground = true),
            line(700, 1200), line(3500, 4600))
        assertTrue(t.at(99).activeLineIndices.isEmpty())
        assertEquals(setOf(0,1), t.at(100).activeLineIndices)
        assertEquals(0, t.at(600).focusIndex)
        assertEquals(setOf(0,1,2), t.at(700).activeLineIndices)
        assertEquals(setOf(0), t.at(1200).activeLineIndices)
        assertEquals(2, t.at(1200).focusIndex)
        assertEquals(setOf(0,3), t.at(3500).activeLineIndices)
        assertEquals(setOf(3), t.at(3800).activeLineIndices)
        assertEquals(LyricRest.END, t.at(4600).interludeState?.kind)
        val before = t.at(710)
        for (i in 0L..5000L step 8) t.at(i)
        assertSame(before, t.at(710))
    }

    @Test fun backingJoinsWithoutTighteningTheLeadSpringOrChangingItsClock() {
        // Main and backing onsets in the 81.988 s phrase of the TTML regression sample.
        val t = timeline(line(79322, 81923), line(81988, 84331),
            line(82037, 84335).copy(isBackground = true), line(84631, 87276),
            line(84631, 87276).copy(isBackground = true), line(87248, 89528))
        assertEquals(2643L, t.interval(1))
        assertEquals(2617L, t.interval(3))
        assertEquals(lyricResponse(2643L, .18f), lyricResponse(t.interval(1), .18f))
        assertEquals(LyricPreparation.FIRST, t.at(81000).preparation(1))
        assertEquals(LyricPreparation.SECOND, t.at(81000).preparation(2))
        assertEquals(setOf(1), t.at(82036).activeLineIndices)
        assertEquals(setOf(1, 2), t.at(82037).activeLineIndices)
        assertEquals(1, t.at(82037).focusIndex)
        assertEquals(1, t.at(84332).focusIndex)
        assertEquals(2, t.at(84332).voiceIndex)
        assertEquals(LyricPreparation.SECOND, t.at(84332).preparation(4))
        assertEquals(setOf(3, 4), t.at(84631).activeLineIndices)
    }

    @Test fun restPreparesLeadFirstAndDoesNotRetargetAtTheSimultaneousOnset() {
        // Exercise unarranged input as well as the normal sorted player sheet.
        val t = LyricTimeline(LyricDocument(listOf(
            line(0, 1000), line(8000, 9000).copy(isBackground = true), line(8000, 9300),
            line(8000, 9100), line(8450, 8700).copy(isBackground = true), line(8760, 9200))))
        assertNull(t.at(7099).preparation(1))
        assertNull(t.at(7099).preparation(2))
        assertEquals(2, t.at(7100).focusIndex)
        assertEquals(2, t.at(7100).nextLineIndex)
        assertEquals(2, t.at(8000).focusIndex)
        assertEquals(2, t.at(8000).voiceIndex)
        assertEquals(2, (0..5).count { t.at(7100).preparation(it) != null })
        assertEquals(setOf(1, 2, 3), t.at(8000).activeLineIndices)
        assertEquals(8000L, t.interval(0))
        assertEquals(760L, t.interval(2))
        assertEquals(5, t.at(8760).focusIndex)
        assertEquals(2, t.at(7400).focusIndex)
    }

    @Test fun soloBackingAndQuickLeadStillRetargetAndDoNotWarmAnEntireChorus() {
        val t = timeline(line(0, 550), line(600, 880).copy(isBackground = true),
            line(725, 1020), line(750, 920), line(815, 1020), line(880, 940))
        assertEquals(600L, t.interval(0))
        assertNull(t.at(180).preparation(2))
        assertEquals(1, t.at(600).focusIndex)
        assertEquals(125L, t.interval(1))
        assertEquals(25L, t.interval(2))
        assertEquals(LyricPreparation.FIRST, t.at(600).preparation(2))
        assertEquals(LyricPreparation.SECOND, t.at(600).preparation(3))
        assertNull(t.at(600).preparation(4))
        assertEquals(3, t.at(750).focusIndex)
        assertEquals(5, t.at(880).focusIndex)
        assertEquals(5, t.at(959).focusIndex)
        assertEquals(2000L, t.interval(5))
    }

    @Test fun noFalseCountdownDuringSustainsOrEstimatedTails() {
        val t = timeline(LyricLine(0,"作曲：甲乙丙丁"), line(7800,21000), line(8100,8600),line(26000,27000),
            line(33400,34400),line(36000,36800).copy(wordTimingsEstimated = true), line(56000,59000))
        assertEquals(CreditPolicy.DIM, t.at(0).creditPolicy)
        assertEquals(1, t.at(0).focusIndex)
        assertEquals(LyricRest.INTRO, t.at(0).interludeState?.kind)
        assertNull(t.at(7300).interludeState)
        assertNull(t.at(15500).interludeState)
        assertNull(t.at(24000).interludeState)
        assertEquals(LyricRest.INTERLUDE, t.at(27000).interludeState?.kind)
        assertEquals(4, t.at(32500).focusIndex)
        assertNull(t.at(32500).interludeState)
        assertNull(t.at(50500).interludeState)
        assertTrue(t.at(50500).activeLineIndices.isEmpty())
        assertEquals(CreditPolicy.FULL, timeline(LyricLine(0,"作曲：甲")).at(0).creditPolicy)
    }

    @Test fun interludeUsesTheSameVisibleAlphasWithoutDrawingEveryFrame() {
        val rest = InterludeState(LyricRest.INTERLUDE, 43807L, 51638L)
        val stop = rest.endMs - 900L
        var changes = 0
        var previous = 0
        for (ms in rest.startMs until stop step 8L) {
            val packed = rest.indicatorAlphas(ms, true)
            val ramp = (minOf(ms - rest.startMs, stop - ms) / 420f).coerceIn(0f, 1f)
            val progress = (ms - rest.startMs).toFloat() / (rest.endMs - rest.startMs)
            for (dot in 0..2) {
                val ref = (.34f + .45f * (progress * 3f - dot).coerceIn(0f, 1f)) * ramp
                val visible = (packed ushr (8 * dot)) and 255
                assertEquals(ref, visible / 255f, .501f / 255f)
            }
            if (packed != previous) changes++
            previous = packed
        }
        assertTrue(changes in 300..415)
        assertEquals(0, rest.indicatorAlphas(stop, true))
        assertEquals(0, rest.indicatorAlphas(rest.startMs - 1, true))
        assertEquals(0, InterludeState(LyricRest.END, 42, 42).indicatorAlphas(42, false))
        assertEquals(rest.indicatorAlphas(0, false), rest.indicatorAlphas(stop - 1, false))
        assertEquals(0x909090, rest.indicatorAlphas(rest.startMs, false))
    }

    @Test fun repeatedRowsAndUntimedRowsStayDistinct() {
        val t = timeline(LyricLine(0,"一样"), LyricLine(0,"同刻"), LyricLine(2100,"一样"))
        assertEquals(setOf(0,1), t.at(2099).activeLineIndices)
        assertEquals(setOf(2), t.at(2100).activeLineIndices)
        assertEquals(2100, t.interval(0))
        assertEquals(1850L, lyricSeekPosition(2100, 200 + 50))
        assertEquals(0L, lyricSeekPosition(200, 200 + 50))
        assertEquals(LyricLineTapAction.SEEK_TO_HIGHLIGHTED, resolveLyricLineTap(true, 1, 1))
        assertEquals(LyricLineTapAction.RETURN_TO_ARTWORK, resolveLyricLineTap(false, 1, 1))
    }

    @Test fun multiRowForwardRetargetUsesShorterAndStifferResponseForRap() {
        assertTrue(staggerLyricFollow(1,4,120f,true))
        assertFalse(staggerLyricFollow(4,1,-120f,true))
        assertTrue(lyricResponse(240,.3f).wave < lyricResponse(2600,.3f).wave)
        assertTrue(lyricResponse(240,.3f).stiffness > lyricResponse(2600,.3f).stiffness)
        assertEquals(320, lyricViewportAnchor(0,1000))
        assertEquals(0, lyricViewportAnchor(-320,680))
        assertNull(lyricBrowseReturnDelayMs(true,true,true))
        assertNull(lyricBrowseReturnDelayMs(true,false,false))
    }

    @Test fun missingMeterShortensOnlyTheConfirmedSingleListTransfer() = runBlocking {
        val bridge = PlayerLyricBridge(this) { null }
        val score = BridgeSong(PlayerLyricScore(LyricDocument(listOf(line(100, 800)))), 0)
        val mix = VisualHandoff("a", "b", 10_000, 4_000, progress = .39f,
            fromPositionMs = 203_900L, toPositionMs = 14_600L, fromWeight = .6f, toWeight = .4f)
        fun tick(sample: VisualHandoff?, key: String = "a", playing: Boolean = true, owner: Long = 1) =
            bridge.sample(sample, emptyList(), owner, key, score, 0, playing)
        tick(mix)
        assertFalse(bridge.singleIncoming("b")) // companion missing
        tick(mix, "b")
        tick(mix)
        assertTrue(bridge.singleIncoming("b"))
        assertFalse(bridge.singleIncoming("a"))
        assertFalse(bridge.heardIncoming("b"))
        assertNull(bridge.rows)
        tick(mix.copy(progress = .37f)) // seeking backwards within the same window
        assertFalse(bridge.singleIncoming("b"))
        tick(mix)
        tick(mix, playing = false)
        assertFalse(bridge.singleIncoming("b"))
        tick(mix.copy(toPositionMs = -1))
        assertFalse(bridge.singleIncoming("b"))
        tick(mix.copy(progress = .63f))
        assertFalse(bridge.singleIncoming("b"))
        tick(mix.copy(progress = Float.NaN))
        assertFalse(bridge.singleIncoming("b"))
        tick(mix)
        tick(mix, owner = 2)
        assertFalse(bridge.singleIncoming("b"))
        tick(null)
        assertNull(bridge.rows)
    }

    @Test fun bridgeFollowsBothActualClocksAndSurvivesTitleChange() = runBlocking {
        val bridge = PlayerLyricBridge(this) { null }
        val a = BridgeSong(PlayerLyricScore(LyricDocument(listOf(line(10100,11800,"甲")))),50)
        val b = BridgeSong(PlayerLyricScore(LyricDocument(listOf(line(2050,2900,"乙")))),-50)
        val legacy = VisualHandoff("a","b",9000,4000,progress=.4f, fromPositionMs=10310,
            toPositionMs=2160,fromWeight=.9f,toWeight=.5f)
        val clock = FusionTimeline(100_000_000,108_000_000,9_000_000,9_000_000,
            0.0,0.0,splitBeat = 0,nativeSplitUs = 4_000_000)
        val trace = StageTrace(0, ByteArray(450 * 8), ByteArray(450 * 2) { 175.toByte() })
        val mix = legacy.withBridge(FusionOffer(clock, FloatArray(0), trace = trace))
        fun sample(m: VisualHandoff?, key: String, song: BridgeSong?, owner: Long=1) =
            bridge.sample(m, emptyList(),owner,key,song,100,true)
        sample(mix,"a",a)
        assertNull(bridge.rows)
        sample(mix,"b",b)
        assertTrue(bridge.heardIncoming("b"))
        assertFalse(bridge.heardIncoming("a"))
        assertEquals(10460,bridge.fromMs)
        assertEquals(2210,bridge.toMs)
        assertEquals("甲",bridge.rows?.a?.text)
        assertEquals("乙",bridge.rows?.b?.text)
        sample(mix.copy(toWeight=0f),"b",b)
        assertNull(bridge.rows?.b)
        assertEquals("甲",bridge.rows?.a?.text)
        sample(mix.copy(progress=.1f),"b",b)
        assertNull(bridge.rows)
        sample(mix,"a",a)
        assertNotNull(bridge.rows)
        sample(legacy,"a",a)
        assertFalse(bridge.heardIncoming("b"))
        assertNull(bridge.rows)
        sample(mix.copy(toWeight=Float.NaN),"a",a)
        assertNull(bridge.rows)
        sample(mix,"a",a,2)
        assertNull(bridge.rows)
        sample(null,"a",a)
        assertFalse(bridge.heardIncoming("b"))
        assertNull(bridge.rows)
    }
}
