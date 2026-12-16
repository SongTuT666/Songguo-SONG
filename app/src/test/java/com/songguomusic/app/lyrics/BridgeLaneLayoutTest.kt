package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.lyrics.alignment.AlignedPage
import com.songguomusic.app.player.VisualHandoff
import com.songguomusic.app.player.fusion.FusionOffer
import com.songguomusic.app.player.fusion.FusionTimeline
import com.songguomusic.app.player.fusion.StageTrace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class BridgeLaneLayoutTest {
    @Test fun bothOriginalRowsRetainTheirNaturalSizeAndAnchor() {
        val a = BridgeLaneSize(82, 27)
        val b = BridgeLaneSize(41, 24)
        val fit = fitBridgeLanes(440, a, b, 1f, .86f)
        assertEquals(a, fit.a)
        assertEquals(b, fit.b)
        assertEquals(1f, fit.scale, 0f)
        assertEquals(26, fit.separation)
        assertEquals(149, fit.top(0f))
        assertEquals(149 - (135 * .42f).roundToInt(), fit.top(.42f))
        assertEquals(149, fit.top(1f) + fit.step)
    }

    @Test fun prioritizeBothLeadsWhenThereIsNoRoomForCompleteSubtitles() {
        val narrow = fitBridgeLanes(254, BridgeLaneSize(104, 65), BridgeLaneSize(104, 65), 1f, .86f)
        assertEquals(BridgeLaneSize(104), narrow.a)
        assertEquals(BridgeLaneSize(104), narrow.b)
        val one = fitBridgeLanes(245, BridgeLaneSize(101, 78), BridgeLaneSize(116, 33), 1f, .86f)
        assertEquals(BridgeLaneSize(101), one.a)
        assertEquals(BridgeLaneSize(116, 33), one.b)
        val generous = fitBridgeLanes(278, BridgeLaneSize(92, 48), BridgeLaneSize(103, 43), 1f, .86f)
        assertTrue(generous.scale in .86f..1f)
        assertEquals(48, generous.a.subtitle)
        assertEquals(43, generous.b.subtitle)
    }

    @Test fun directJumpAndPlaybackChooseTheSameWrappedRows() {
        val cues = BridgeLineStarts(longArrayOf(1400, 2000, 2080, 3720), intArrayOf(0, 40, 80, 120))
        val expected = listOf(1300L to 0f, 1880L to 0f, 1940L to 20f, 2000L to 40f,
            2040L to 60f, 2080L to 80f, 3660L to 85f, 3720L to 90f, 4800L to 90f)
        for (order in listOf(expected, expected.reversed())) {
            for ((time, y) in order) assertEquals(y, cues.offset(time, 90, true), .001f)
        }
        assertEquals(40f, cues.offset(2079, 90, false), 0f)
        assertEquals(80f, cues.offset(2080, 90, false), 0f)
        assertEquals(0f, BridgeLineStarts(LongArray(0), IntArray(0)).offset(5000, 200, true), 0f)
        assertEquals(0f, cues.offset(3000, 0, true), 0f)
    }

    @Test fun mixedViewportSweepKeepsBothTextsInsideWithoutOverlap() {
        for (d in listOf(1f, 1.5f, 2.5f, 2.625f, 3.75f)) {
            fun px(n: Int) = (n * d).roundToInt()
            for (h in listOf(118, 216, 254, 260, 332, 450, 600))
                for (a in listOf(34, 52, 97, 161, 452, 1282))
                    for (b in listOf(38, 88, 143, 280, 880))
                        for (sub in listOf(0, 28, 74, 250)) {
                            val first = BridgeLaneSize(px(a), px(sub))
                            val second = BridgeLaneSize(px(b), px(sub + 17))
                            val f = fitBridgeLanes(px(h), first, second, d, .86f)
                            assertTrue(f.scale in .86f..1f)
                            assertTrue(f.a.text in 1..first.text && f.b.text in 1..second.text)
                            assertTrue(f.a.subtitle == 0 || f.a.subtitle == first.subtitle)
                            assertTrue(f.b.subtitle == 0 || f.b.subtitle == second.subtitle)
                            val topA = f.top(BRIDGE_OVERLAP)
                            val topB = topA + f.step
                            assertTrue(topA >= 0 && topB > topA + (f.a.total * f.scale).roundToInt())
                            assertTrue(topB + (f.b.total * f.scale).roundToInt() <= px(h))
                            assertEquals(f.pairTop, topA)
                            // The second lead can already be above the anchor because
                            // its last line must still fit. Return towards the real solo
                            // position in either direction, never overshoot it.
                            val singleA = minOf(f.anchor, px(h) - (f.a.total * f.scale).roundToInt())
                            val singleB = minOf(f.anchor, px(h) - (f.b.total * f.scale).roundToInt())
                            assertEquals(singleA, f.top(0f))
                            assertEquals(singleB, f.top(1f) + f.step)
                            for (tick in 1..20) {
                                val t = tick / 20f
                                if (t < BRIDGE_OVERLAP) {
                                    assertTrue(f.top(t) in minOf(singleA, topA)..maxOf(singleA, topA))
                                } else {
                                    assertTrue(f.top(t) + f.step in minOf(singleB, topB)..maxOf(singleB, topB))
                                }
                            }
                        }
        }
    }

    @Test fun completeWrappedRowsUseActualLineBoundsForClipping() {
        val edges = intArrayOf(0, 42, 83, 126, 168, 210, 253)
        val times = LongArray(6) { it * 500L }
        val rows = IntArray(6) { it }
        val view = bridgeReadingWindow(edges, times, rows, 147)!!
        assertEquals(10, view.inset)
        assertEquals(127, view.height)
        assertEquals(126, view.lastTop)
        for (i in times.indices) {
            val top = view.starts.offset(times[i], view.lastTop, true)
            assertEquals(edges[(i - 1).coerceIn(0, 3)].toFloat(), top, 0f)
        }
        val lineOnly = bridgeReadingWindow(edges, LongArray(0), IntArray(0), 62)!!
        assertEquals(43, lineOnly.height)
        assertEquals(0f, lineOnly.starts.offset(2700, lineOnly.lastTop, true), 0f)
        assertNull(bridgeReadingWindow(edges, times, rows, 253))
        assertNull(bridgeReadingWindow(IntArray(0), times, rows, 100))
    }

    @Test fun variableFirstAndFinalLeadingDoesNotDimCompleteLines() {
        val edges = intArrayOf(0, 92, 192, 292, 392, 492, 583)
        val times = LongArray(6) { 500L * it }
        val frame = bridgeReadingWindow(edges, times, IntArray(6) { it }, 332)!!
        assertEquals(300, frame.height)
        for (i in times.indices) {
            val top = frame.starts.offset(times[i], frame.lastTop, true)
            val first = edges.indexOf(top.toInt())
            assertTrue(first >= 0)
            assertTrue(top + frame.height >= edges[first + 3])
            bridgeEdgeMasks(edges, top, top + frame.height) { a, b, amount ->
                if (amount > 0f) assertTrue(a >= edges[first + 3] || b <= top)
            }
        }
    }

    @Test fun twoRowWindowNeverCutsThePreviousSyllableWhilePreparingTheNextOne() {
        val edges = IntArray(7) { it * 44 }
        val times = LongArray(6) { 500L + it * 250L }
        val rows = IntArray(6) { it }
        val view = bridgeReadingWindow(edges, times, rows, 107)!!
        assertEquals(88, view.height)
        for (i in 0..4) {
            for (time in times[i] until times[i + 1] step 5) {
                val y = view.starts.offset(time, view.lastTop, true)
                assertTrue(y <= edges[i] && y + view.height >= edges[i + 1])
            }
        }
    }

    @Test fun partialRowsFadeOnlyOutsideTheCompleteSungLine() {
        val edges = intArrayOf(0, 100, 200, 300, 400)
        fun mask(a: Float, b: Float) = buildList {
            bridgeEdgeMasks(edges, a, b) { start, end, alpha ->
                if (end > a && start < b) add(Triple(start, end, alpha))
            }
        }
        assertTrue(mask(0f, 200f).isEmpty())
        assertTrue(mask(100f, 300f).isEmpty())
        assertTrue(mask(100.5f, 299f).isEmpty())
        assertEquals(listOf(Triple(0f, 100f, 1f), Triple(200f, 300f, 1f)), mask(50f, 250f))
        assertEquals(.5f, mask(10f, 210f).first().third, .001f)
        assertEquals(.5f, mask(90f, 290f).last().third, .001f)
        assertTrue(mask(20f, 62f).isEmpty())
        assertTrue(mask(30f, 110f).isEmpty())
    }

    @Test fun movingTwoOrMoreRowsNeverErasesTheCurrentCue() {
        val edges = IntArray(17) { it * 57 }
        val times = LongArray(16) { it * 258L }
        for (capacity in 2..8) {
            val window = bridgeReadingWindow(edges, times, IntArray(16) { it }, capacity * 57 + 4)!!
            for (t in 0L..times.last()) {
                val i = (t / 258).toInt()
                val y = window.starts.offset(t, window.lastTop, true)
                bridgeEdgeMasks(edges, y, y + window.height) { a, b, strength ->
                    assertTrue(strength in 0f..1f)
                    assertTrue(a >= edges[i + 1] || b <= edges[i])
                }
            }
        }
    }

    @Test fun aWrappedWordCannotPushItsOwnStartOffScreenEarly() {
        val edges = IntArray(7) { it * 64 }
        val view = bridgeReadingWindow(edges, longArrayOf(0, 950, 1100), intArrayOf(0, 4, 5), 144)!!
        assertEquals(0f, view.starts.offset(949, view.lastTop, true), 0f)
        assertEquals(192f, view.starts.offset(950, view.lastTop, true), 0f)
        assertTrue(view.starts.offset(1080, view.lastTop, true) in 193f..256f)
        assertEquals(256f, view.starts.offset(1100, view.lastTop, true), 0f)
    }

    @Test fun compactTransitionStartsAtActualSoloPositionAndPreservesSubtitlesUntilFade() {
        val a = BridgeLaneSize(280, 28)
        val b = BridgeLaneSize(230, 76)
        val first = fitBridgeLanes(332, a, BridgeLaneSize(0), 1f, .86f)
        val last = fitBridgeLanes(332, BridgeLaneSize(0), b, 1f, .86f)
        val fit = fitBridgeLanes(332, a, b, 1f, .86f)
        val motion = BridgeLaneMotion(first.a, fit.a, first.scale, fit.scale)
        assertEquals(first.top(0f), fit.top(0f, first, last))
        assertEquals(last.top(1f) + last.step, fit.top(1f, first, last) + fit.step)
        assertEquals(fit.pairTop, fit.top(BRIDGE_OVERLAP, first, last))
        assertEquals(fit.step, motion.occupied(1f) + fit.separation)
        assertEquals(0f, bridgeCompression(0, 0f), 0f)
        assertEquals(0f, bridgeCompression(1, 1f), 0f)
        assertEquals(1f, bridgeCompression(0, BRIDGE_OVERLAP), 0f)
        assertEquals(1f, bridgeCompression(1, BRIDGE_OVERLAP), 0f)
        assertEquals(1f, motion.subAlpha(0f), 0f)
        assertEquals(0f, motion.subAlpha(.35f), 0f)
        for (tick in 0..100) {
            val fraction = tick / 100f
            val required = motion.text(fraction) + if (motion.subAlpha(fraction) > 0) 28 else 0
            assertTrue(motion.occupied(fraction) >= (required * motion.scale(fraction)).roundToInt())
        }
    }

    @Test fun singleVisibleRowDoesNotPreScrollBeforeTheNextCue() {
        val view = bridgeReadingWindow(intArrayOf(0, 40, 80, 120),
            longArrayOf(0, 153, 440), intArrayOf(0, 1, 2), 59)!!
        assertEquals(0f, view.starts.offset(152, view.lastTop, true), 0f)
        assertEquals(40f, view.starts.offset(153, view.lastTop, true), 0f)
        assertEquals(40f, view.starts.offset(439, view.lastTop, true), 0f)
        assertEquals(80f, view.starts.offset(440, view.lastTop, true), 0f)
    }

    @Test fun committedTimingTravelsWithOnlyItsOwnDocumentAndAdjustment() {
        val row = LyricLine(1000, "跟唱", durationMs = 3000)
        val plain = PlayerLyricScore(LyricDocument(listOf(row)))
        val timed = row.copy(wordTimingsAligned = true, words = listOf(
            LyricWord("跟", 1140, 210, 0, 1), LyricWord("唱", 1350, 1120, 1, 2)))
        val display = plain.document.copy(lines = listOf(timed))
        val page = AlignedPage(plain.document, display, LyricTimeline(display), 580, intArrayOf(0))
        val withCues = BridgeSong(plain, 0L, page)
        assertNull(withCues.at(1139))
        assertSame(timed, withCues.at(1140))
        assertEquals(2470L, withCues.copy(adjustment = 50).window(1500)?.end)
        assertNull(withCues.at(2470))
        val otherSheet = PlayerLyricScore(plain.document.copy())
        val other = BridgeSong(otherSheet, 0, page)
        assertSame(row, other.at(1050))
        assertSame(row, BridgeSong(plain, 0).at(1600))
        assertTrue(plain.source.lines.single().words.isEmpty())
    }

    private fun track(id: Long) = Song(id, "test", "", "", 0, 80000L, null, 0, 1)
    private fun sheet(start: Long, label: String, offset: Long) = BridgeSong(PlayerLyricScore(
        LyricDocument(listOf(LyricLine(start, label, words = listOf(
            LyricWord(label, start, 3000L, 0, label.length)))))), offset)
    private fun overlap(a: Song, b: Song): VisualHandoff {
        val time = FusionTimeline(100_000_000, 108_000_000, 9_000_000, 9_000_000, 0.0, 0.0,
            splitBeat = 0, nativeSplitUs = 4_000_000)
        val trace = StageTrace(0, ByteArray(450 * 8), ByteArray(450 * 2) { 175.toByte() })
        return VisualHandoff(a.stableKey, b.stableKey, 9000, 4000, progress = .44f, fromPositionMs = 10080,
            toPositionMs = 2080, fromWeight = .82f, toWeight = .85f)
            .withBridge(FusionOffer(time, FloatArray(0), trace = trace))
    }

    private fun bilingual(start: Long, line: String, translated: Boolean = true): BridgeSong {
        val row = sheet(start, line, 0).score.document.lines.single()
        return BridgeSong(PlayerLyricScore(LyricDocument(listOf(row.copy(
            translation = if (translated) "译 $line" else null, romanization = "读 $line",
        )))), 0)
    }

    @Test fun titleSwitchKeepsBothSubtitleChoicesAttachedToTheirOwnSong() = runBlocking {
        val a = track(1)
        val b = track(2)
        val first = bilingual(10000, "甲")
        val second = bilingual(2000, "乙")
        val mix = overlap(a, b)
        val queue = listOf(a, b)
        val bridge = PlayerLyricBridge(this) { second }
        fun tick(owner: Song, current: BridgeSong?) = bridge.sample(mix, queue, 1, owner.stableKey, current, 0, true)
        bridge.subtitleChoice(a.stableKey, true)
        tick(a, first)
        yield()
        tick(a, first)
        val before = requireNotNull(bridge.rows)
        assertEquals("读 甲", before.a?.playerSubtitle(before.aRoman))
        assertEquals("译 乙", before.b?.playerSubtitle(before.bRoman))
        // B has a title first, then receives its full lyric sheet.
        bridge.subtitleChoice(b.stableKey, false)
        tick(b, null)
        assertSame(before, bridge.rows)
        tick(b, second)
        assertSame(before, bridge.rows)
        bridge.subtitleChoice(b.stableKey, true)
        tick(b, second)
        val after = requireNotNull(bridge.rows)
        assertEquals("读 甲", after.a?.playerSubtitle(after.aRoman))
        assertEquals("读 乙", after.b?.playerSubtitle(after.bRoman))
        assertSame(before.a, after.a)
        assertSame(before.b, after.b)
        assertEquals(10080L, bridge.fromMs)
        assertEquals(2080L, bridge.toMs)
    }

    @Test fun incomingPronunciationOnlyDoesNotReplaceAnOutgoingTranslation() = runBlocking {
        val a = track(1)
        val b = track(2)
        val first = bilingual(10000, "甲")
        val second = bilingual(2000, "乙", translated = false)
        val mix = overlap(a, b)
        val bridge = PlayerLyricBridge(this) { null }
        bridge.subtitleChoice(a.stableKey, false)
        bridge.sample(mix, emptyList(), 1, a.stableKey, first, 0, true)
        bridge.subtitleChoice(b.stableKey, false)
        bridge.sample(mix, emptyList(), 1, b.stableKey, second, 0, true)
        val rows = requireNotNull(bridge.rows)
        assertEquals("译 甲", rows.a?.playerSubtitle(rows.aRoman))
        assertEquals("读 乙", rows.b?.playerSubtitle(rows.bRoman))
        bridge.sample(mix.copy(fromWeight = 0f), emptyList(), 1, b.stableKey, second, 0, true)
        val fading = requireNotNull(bridge.rows)
        assertNull(fading.a)
        assertFalse(fading.aRoman)
        assertTrue(fading.bRoman)
    }

    @Test fun replacedPairNeverInheritsAnUnrelatedSubtitleChoice() = runBlocking {
        val a = track(1)
        val b = track(2)
        val c = track(3)
        val bridge = PlayerLyricBridge(this) { null }
        val first = bilingual(10000, "甲")
        val second = bilingual(2000, "乙")
        val mix = overlap(a, b)
        bridge.subtitleChoice(a.stableKey, true)
        bridge.sample(mix, emptyList(), 1, a.stableKey, first, 0, true)
        bridge.sample(mix, emptyList(), 1, b.stableKey, second, 0, true)
        assertTrue(requireNotNull(bridge.rows).aRoman)
        bridge.subtitleChoice(b.stableKey, false)
        val next = overlap(b, c)
        bridge.sample(next, emptyList(), 2, b.stableKey, first, 0, true)
        bridge.sample(next, emptyList(), 2, c.stableKey, second, 0, true)
        val rows = requireNotNull(bridge.rows)
        assertFalse(rows.aRoman)
        assertFalse(rows.bRoman)
    }

    @Test fun missingAndBlankSubtitleFieldsHaveIdenticalListAndBridgeFallbacks() {
        val raw = LyricLine(1000, "晴", translation = "clear", romanization = "  ")
        assertEquals("clear", raw.playerSubtitle(true))
        assertEquals("clear", raw.playerSubtitle(false))
        val mixed = PlayerLyricScore(LyricDocument(listOf(raw, raw.copy(
            timeMs = 2000, translation = null, romanization = "qing"))))
        val onlyReading = mixed.document.lines.last()
        assertNull(onlyReading.playerSubtitle(mixed.usesRomanization(false)))
        assertEquals("qing", onlyReading.playerSubtitle(mixed.usesRomanization(true)))
        assertNull(raw.copy(translation = "  ").playerSubtitle(true))
    }

    @Test fun prefetchedPairKeepsAdvancingWhileIncomingSheetIsLoading() = runBlocking {
        val a = track(1)
        val b = track(2)
        val original = sheet(10000, "甲", 50)
        val next = sheet(2000, "乙", -50)
        val loaded = CompletableDeferred<BridgeSong>()
        val bridge = PlayerLyricBridge(this) { loaded.await() }
        val mix = overlap(a, b)
        val key = b.stableKey
        assertFalse(bridge.needsClock(key, false, true))
        bridge.sample(mix, listOf(a, b), 7, a.stableKey, original, 100, true)
        assertTrue(bridge.needsClock(key, false, true))
        assertFalse(bridge.needsClock(key, false, false))
        assertFalse(bridge.needsClock(track(3).stableKey, false, true))
        assertNull(bridge.rows)
        loaded.complete(next)
        yield()
        bridge.sample(mix, listOf(a, b), 7, key, null, 100, true)
        assertEquals("甲", bridge.rows?.a?.text)
        assertEquals("乙", bridge.rows?.b?.text)
        assertEquals(13000L, bridge.rows?.aWindow?.end)
        assertEquals(5000L, bridge.rows?.bWindow?.end)
        assertEquals(10230L, bridge.fromMs)
        assertEquals(2130L, bridge.toMs)
        val after = mix.copy(progress = .59f, toPositionMs = 3420, fromPositionMs = 11420, fromWeight = 0f)
        bridge.sample(after, listOf(a, b), 7, key, null, 100, true)
        assertNull(bridge.rows?.a)
        assertEquals("乙", bridge.rows?.b?.text)
        assertEquals(3470L, bridge.toMs)
        bridge.sample(after, listOf(a, b), 7, key, next, 100, true)
        assertNull(bridge.rows)
        bridge.sample(null, listOf(a, b), 7, key, next, 100, true)
        assertFalse(bridge.needsClock(key, false, true))
        assertFalse(bridge.includes(key))
    }

    @Test fun bufferingBackwardsAndOtherSongDoNotKeepStaleRows() = runBlocking {
        val a = track(5)
        val b = track(6)
        val bridge = PlayerLyricBridge(this) { null }
        val mix = overlap(a, b)
        val key = b.stableKey
        fun sample(state: VisualHandoff, active: Boolean = true) =
            bridge.sample(state, emptyList(), 7, key, null, 0, active)
        bridge.sample(mix, emptyList(), 7, a.stableKey, sheet(10000, "甲", 0), 0, true)
        bridge.sample(mix, emptyList(), 7, key, sheet(2000, "乙", 0), 0, true)
        assertNotNull(bridge.rows?.a)
        sample(mix, false)
        assertNull(bridge.rows)
        sample(mix)
        assertNotNull(bridge.rows?.b)
        sample(mix.copy(progress = .24f))
        assertNull(bridge.rows)
        sample(mix)
        assertNotNull(bridge.rows)
        val other = track(7).stableKey
        assertFalse(bridge.includes(other))
        bridge.sample(mix, emptyList(), 7, other, null, 0, true)
        assertFalse(bridge.needsClock(key, false, true))
        assertNull(bridge.rows)
        assertFalse(bridge.needsClock(null, true, true))
    }

    @Test fun splitPreviewWithdrawsOnlyNeighboursAndNeverAnticipatesTheNextWord() = runBlocking {
        val a = track(10)
        val b = track(11)
        val first = sheet(103000, "余音", 50)
        val second = sheet(4200, "起句", -50)
        val mix = overlap(a, b)
        val bridge = PlayerLyricBridge(this) { second }
        val queue = listOf(a, b)
        fun sample(ms: Long, owner: Song = a, playing: Boolean = true) =
            bridge.sample(mix.atAudibleTime(ms), queue, 3, owner.stableKey,
                if (owner == a) first else second, 25, playing)
        sample(3600)
        yield()
        sample(3690)
        assertNull(bridge.retiringContextFor)
        sample(3820)
        assertEquals(a.stableKey, bridge.retiringContextFor)
        assertNull(bridge.rows)
        assertFalse(bridge.heardIncoming(b.stableKey))
        assertEquals(103895L, bridge.fromMs)
        assertEquals(3795L, bridge.toMs)
        sample(3830, playing = false)
        assertNull(bridge.retiringContextFor)
        sample(3940)
        assertEquals(a.stableKey, bridge.retiringContextFor)
        sample(3750)
        assertNull(bridge.retiringContextFor)
        sample(3920)
        sample(4010, b)
        assertNull(bridge.retiringContextFor)
        assertEquals("余音", bridge.rows?.a?.text)
        assertNull(bridge.rows?.b)
        sample(4224, b)
        assertNull(bridge.rows?.b)
        sample(4225, b)
        assertEquals("余音", bridge.rows?.a?.text)
        assertEquals("起句", bridge.rows?.b?.text)
        assertTrue(bridge.heardIncoming(b.stableKey))
        bridge.clear()
        assertNull(bridge.retiringContextFor)
        assertNull(bridge.rows)
    }

    @Test fun splitHasNoPreviewWithMissingMetersUncertainEndsOrAlreadyReleasedLeads() = runBlocking {
        val a = track(12)
        val b = track(13)
        val first = sheet(103000, "余音", 0)
        val bridge = PlayerLyricBridge(this) { sheet(4900, "起句", 0) }
        val queue = listOf(a, b)
        val mix = overlap(a, b)
        val clock = FusionTimeline(100_000_000, 108_000_000, 9_000_000, 9_000_000, 0.0, 0.0,
            splitBeat = 0, nativeSplitUs = 4_000_000)
        fun metered(voices: ByteArray?) = mix.withBridge(FusionOffer(clock, FloatArray(0),
            trace = StageTrace(0, ByteArray(450 * 8) { 180.toByte() }, voices)))
        fun tick(m: VisualHandoff, page: BridgeSong = first) =
            bridge.sample(m.atAudibleTime(3920), queue, 3, a.stableKey, page, 0, true)
        tick(mix)
        yield()
        tick(mix)
        assertEquals(a.stableKey, bridge.retiringContextFor)
        tick(metered(null))
        assertNull(bridge.retiringContextFor)
        tick(metered(ByteArray(5)))
        assertNull(bridge.retiringContextFor)
        tick(metered(ByteArray(900) { if (it % 2 == 0) 0 else 180.toByte() }))
        assertNull(bridge.retiringContextFor)
        tick(mix, sheet(101000, "已结束", 0))
        assertNull(bridge.retiringContextFor)
        tick(mix, BridgeSong(PlayerLyricScore(LyricDocument(listOf(LyricLine(103000, "只有行首")))), 0L))
        assertNull(bridge.retiringContextFor)
        tick(mix)
        bridge.sample(null, queue, 3, a.stableKey, first, 0, true)
        assertNull(bridge.retiringContextFor)
    }

    @Test fun queueCanSupplyCompanionAfterPairIsAlreadyArmedWithoutDuplicateLoads() = runBlocking {
        val a = track(14)
        val b = track(15)
        val original = sheet(10000, "甲", 0)
        val next = sheet(2000, "乙", 0)
        var loads = 0
        val bridge = PlayerLyricBridge(this) {
            assertEquals(b.stableKey, it.stableKey)
            loads++
            next
        }
        val mix = overlap(a, b)
        val partial = listOf(a)
        fun tick(queue: List<Song>, owner: Long = 1) =
            bridge.sample(mix, queue, owner, a.stableKey, original, 0, true)
        repeat(12) { tick(partial) }
        yield()
        assertEquals(0, loads)
        assertNull(bridge.rows)
        repeat(4) { tick(listOf(a, b)) }
        yield()
        tick(listOf(b, a))
        assertEquals(1, loads)
        assertEquals("甲", bridge.rows?.a?.text)
        assertEquals("乙", bridge.rows?.b?.text)
        tick(partial, 2)
        assertNull(bridge.rows)
        assertFalse(bridge.heardIncoming(b.stableKey))
    }

    @Test fun unavailableCompanionIsNotRetriedOnEveryFrameOrQueueUpdate() = runBlocking {
        val a = track(16)
        val b = track(17)
        val first = sheet(10000, "甲", 0)
        var loads = 0
        val bridge = PlayerLyricBridge(this) { loads++; null }
        val mix = overlap(a, b)
        repeat(15) {
            bridge.sample(mix, listOf(a, b, track(it + 20L)), 1, a.stableKey, first, 0, true)
            yield()
        }
        assertEquals(1, loads)
        assertNull(bridge.rows)
        assertNull(bridge.retiringContextFor)
    }
}
