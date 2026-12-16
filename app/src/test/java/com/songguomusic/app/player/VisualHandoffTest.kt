package com.songguomusic.app.player

import com.songguomusic.app.player.fusion.FusionLayers
import com.songguomusic.app.player.fusion.FusionOffer
import com.songguomusic.app.player.fusion.FusionTimeline
import com.songguomusic.app.player.fusion.StageTrace
import com.songguomusic.app.player.fusion.StemSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualHandoffTest {
    private val mix = VisualHandoff("source:A", "source:B", 22_000L, 10_000L)

    @Test fun eitherRealItemKeepsTheSameClockAtTheSplit() {
        assertTrue(mix.includes("source:A"))
        assertTrue(mix.includes("source:B"))
        assertFalse(mix.includes("other:B"))
        assertEquals(0f, mix.atAudibleTime(-1).progress)
        assertEquals(10f/22f, mix.atAudibleTime(mix.splitMs).progress)
        assertEquals(.5f, mix.atAudibleTime(11_000).progress)
        assertEquals(1f, mix.atAudibleTime(24_000).progress)
    }

    @Test fun rejectInvalidOrRepeatedOwners() {
        assertFalse(mix.copy(to = mix.from).includes(mix.from))
        assertFalse(mix.copy(lengthMs = 0L).includes(mix.to))
        assertFalse(mix.copy(from = "").includes(mix.to))
    }

    @Test fun readAheadAndNativeDryHandlesNeverExposeTheOtherLyric() {
        val time = FusionTimeline(100_000_000, 108_000_000, 9_000_000, 10_000_000,
            0.0, 0.0, splitBeat = 0, nativeSplitUs = 4_000_000)
        assertTrue(time.valid)
        val overlap = StemSpan(2_000*48, 7_000*48, 4_000*48, false, 0.0)
        val frame = mix.copy(lengthMs = 10_000, splitMs = 4_000)
            .withBridge(FusionOffer(time, FloatArray(0), span = overlap))
        assertEquals(-1L, frame.atAudibleTime(-1).fromPositionMs)
        assertEquals(-1L, frame.atAudibleTime(1_900).toPositionMs)
        assertEquals(101_900L, frame.atAudibleTime(1_900).fromPositionMs)
        assertEquals(104_000L, frame.atAudibleTime(4_000).fromPositionMs)
        assertEquals(3_000L, frame.atAudibleTime(4_000).toPositionMs)
        assertEquals(-1L, frame.atAudibleTime(7_000).fromPositionMs)
        assertEquals(6_000L, frame.atAudibleTime(7_000).toPositionMs)
        assertEquals(0f, frame.atAudibleTime(7_000).fromWeight)
    }

    @Test fun twoWarpedClocksContinueAcrossBothSidesOfTheHinge() {
        val t = FusionTimeline(100_000_000, 118_000_000, 12_000_000, 18_000_000,
            90.0, 120.0, splitBeat = 16, hinged = true)
        assertTrue(t.valid)
        val pivot = t.splitUs / 1000
        val frame = mix.copy(lengthMs = 18_000, splitMs = pivot)
            .withBridge(FusionOffer(t, FloatArray(0), FusionLayers(7_000, 15_000, 5_200)))
        val before = frame.atAudibleTime(pivot - 1)
        val after = frame.atAudibleTime(pivot + 1)
        assertEquals(t.mediaUs(t.startUs + (pivot - 1)*1000)/1000, before.fromPositionMs)
        assertEquals((t.mediaUs(t.startUs + (pivot + 1)*1000)-t.durationUs)/1000, after.toPositionMs)
        assertTrue(after.fromPositionMs - before.fromPositionMs in 1L..3L)
        assertTrue(after.toPositionMs - before.toPositionMs in 1L..3L)
        assertTrue(after.fromWeight > .95f && before.toWeight > .95f)
        assertEquals(12_000L, frame.atAudibleTime(18_000).toPositionMs)
    }

    @Test fun ordinaryLyricsRequireBothMeterColumnsAndIgnoreTheCombinedBeat() {
        val time = FusionTimeline(100_000_000, 112_000_000, 8_000_000, 10_000_000,
            96.0, 96.0, splitBeat = 8)
        val data = ByteArray(100 * 8) { 255.toByte() }
        val voice = ByteArray(200) { if (it % 2 == 0) 190.toByte() else 0 }
        fun tick(levels: ByteArray?, ms: Long) = mix.withBridge(FusionOffer(time, FloatArray(0),
            FusionLayers(3_000, 7_000, 3_000), trace = StageTrace(4_000, data, levels))).atAudibleTime(ms)
        assertEquals(-1f, tick(null, 5_000).lyricVoice(0), 0f)
        assertEquals(-1f, tick(ByteArray(199), 5_000).lyricVoice(1), 0f)
        assertEquals(-1f, tick(voice, 3_940).lyricVoice(0), 0f)
        assertEquals(-1f, tick(voice, 6_040).lyricVoice(1), 0f)
        assertTrue(tick(voice, 5_010).lyricVoice(0) > .8f)
        assertEquals(0f, tick(voice, 5_010).lyricVoice(1), 0f)
        val varied = ByteArray(200) { if (it < 100) 110 else 205.toByte() }
        val begin = tick(varied, 4_990).lyricVoice(1)
        val mid = tick(varied, 5_000).lyricVoice(1)
        val end = tick(varied, 5_010).lyricVoice(1)
        assertTrue(begin < mid && mid < end)
        assertEquals((begin + end) / 2, mid, .0001f)
    }

    @Test fun instrumentalAiFramesDoNotProduceTwoSungLines() {
        val time = FusionTimeline(100_000_000, 112_000_000, 8_000_000, 10_000_000,
            96.0, 96.0, splitBeat = 8)
        val cues = ByteArray(100*8)
        cues[50*8+3] = 180.toByte()
        val frame = mix.copy(lengthMs = 10_000, splitMs = 5_000)
            .withBridge(FusionOffer(time, FloatArray(0), FusionLayers(3_000, 7_000, 3_000),
                trace = StageTrace(4_000, cues)))
        assertEquals(0f, frame.atAudibleTime(4_500).toWeight)
        assertEquals(1f, frame.atAudibleTime(5_000).toWeight)
        assertEquals(1f, frame.atAudibleTime(5_100).fromWeight)
        assertEquals(0f, frame.atAudibleTime(5_600).fromWeight)
        val voices = ByteArray(100*2)
        voices[50*2] = 180.toByte()
        val isolated = frame.withBridge(FusionOffer(time, FloatArray(0),
            trace = StageTrace(4_000, cues, voices)))
        assertEquals(1f, isolated.atAudibleTime(5_000).fromWeight)
        assertEquals(0f, isolated.atAudibleTime(5_000).toWeight)
        val duet = isolated.withBridge(FusionOffer(time, FloatArray(0),
            trace = StageTrace(4_000, cues, voices.copyOf().apply { this[50*2+1] = 167.toByte() })))
        assertEquals(1f, duet.atAudibleTime(5_000).fromWeight)
        assertEquals(1f, duet.atAudibleTime(5_000).toWeight)
    }
}
