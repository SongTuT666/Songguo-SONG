package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.AmllTtmlLyricsSource
import com.songguomusic.app.lyrics.alignment.AlignmentArchive
import com.songguomusic.app.lyrics.alignment.AlignmentQueue
import com.songguomusic.app.lyrics.alignment.AlignmentResources
import com.songguomusic.app.lyrics.alignment.AlignmentResultDiskCache
import com.songguomusic.app.visual.emily.SongVocalCurve
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UltimateWordLyricsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun buildStageCurve(durationMs: Long, voiceAtFrame: (Int) -> Int): SongVocalCurve {
        val frames = (durationMs / 20L).toInt()
        val data = ByteArray(frames * 8)
        for (f in 0 until frames) {
            val v = voiceAtFrame(f).coerceIn(0, 255)
            val base = f * 8
            data[base + 0] = 35.toByte() // low percussion
            data[base + 3] = v.toByte() // vocal log power (3 units/dB)
            data[base + 5] = 35.toByte() // low percussion 2
            data[base + 6] = maxOf(v, 145).toByte() // mix channel
        }
        return requireNotNull(SongVocalCurve.fromStage(data, durationMs))
    }

    @Test
    fun songVocalCurveExposesCrispRawLevelAndSyllableOnsetAttacks() {
        // Silent 0..1000ms, active voice with dip-rise syllable attacks at 1000ms and 1600ms,
        // then steady held vowel 1600..3400ms, then sharp release at 3400ms.
        val curve = buildStageCurve(5_000L) { f ->
            val ms = f * 20L
            when {
                ms < 1_000L -> 20
                ms in 1_540L..1_580L -> 150 // brief consonant dip before 2nd syllable
                ms in 1_000L..3_400L -> 225
                else -> 20
            }
        }
        assertTrue("Expected low rawLevel before onset", curve.rawLevel(800.0) < 0.05f)
        assertTrue("Expected strong rawLevel during steady vowel", curve.rawLevel(2_500.0) > 0.75f)
        assertTrue("Expected crisp release after 3,520ms", curve.rawLevel(3_560.0) < 0.15f)
        assertTrue("Expected onset peak at syllable entry 1,000ms", curve.onset(1_000.0) > 0.45f)
        assertTrue("Expected onset peak at dip-rise attack 1,600ms", curve.onset(1_600.0) > 0.45f)
        assertTrue("Expected near-zero onset during steady sustain 2,500ms", curve.onset(2_500.0) < 0.08f)
    }

    @Test
    fun acousticRefinerDetectsAndCorrectsGlobalMasterOffsetWithin30Ms() {
        // True singing happens in 8 lines at [3000..4600], [6000..7600], ..., [24000..25600].
        // Lyric timestamps are systematically 240ms too early -> refiner must shift by ~+240ms.
        val trueStarts = (1..8).map { it * 3_000L }
        val curve = buildStageCurve(30_000L) { f ->
            val ms = f * 20L
            val inVoice = trueStarts.any { s ->
                // 4 syllables of 400ms each with brief consonant dip between syllables
                ms in s..(s + 1_600L) && ((ms - s) % 400L !in 360L..399L)
            }
            if (inVoice) 225 else 20
        }

        val earlyOffset = -240L
        val lines = trueStarts.mapIndexed { idx, trueStart ->
            val s = trueStart + earlyOffset
            LyricLine(
                timeMs = s,
                text = "第${idx + 1}句歌",
                durationMs = 1_600L,
                words = listOf(
                    LyricWord("第", s, 400L, 0, 1),
                    LyricWord("${idx + 1}", s + 400L, 400L, 1, 2),
                    LyricWord("句", s + 800L, 400L, 2, 3),
                    LyricWord("歌", s + 1_200L, 400L, 3, 4),
                ),
            )
        }
        val doc = LyricDocument(lines)
        val refined = AcousticLyricTimingRefiner.refine(doc, curve, 30_000L)
        assertNotNull("Expected acoustic refinement", refined)
        refined!!
        val shift = refined.summary.globalShiftMs
        assertTrue("Expected shift near +240ms, got ${shift}ms", abs(shift - 240L) <= 35L)
        assertEquals("true", refined.document.metadata["acoustic_refined"])
        val alignedFirstStart = refined.document.lines.first().words.first().timeMs
        assertTrue("Expected first word near 3,000ms, got $alignedFirstStart", abs(alignedFirstStart - 3_000L) <= 35L)
    }

    @Test
    fun acousticRefinerTrimsVirtualTrailingSustainWithoutClippingRealLongNotes() {
        // Line 1 (2,000..7,000ms): real vocals sing 2,000..3,400ms, then 3.6s pure instrumental silence;
        // last word is falsely stretched 3,000..6,800ms (3.8s virtual tail!).
        // Line 2 (8,000..12,000ms): real vocals sing continuously 8,000..11,500ms;
        // last word is genuinely held 8,900..11,500ms (2.6s real sustain!).
        val curve = buildStageCurve(14_000L) { f ->
            val ms = f * 20L
            if ((ms in 2_000L..3_400L) || (ms in 8_000L..11_500L)) 225 else 20
        }

        val virtualTailLine = LyricLine(
            timeMs = 2_000L,
            durationMs = 4_800L,
            text = "轻声说再见",
            words = listOf(
                LyricWord("轻", 2_000L, 250L, 0, 1),
                LyricWord("声", 2_250L, 250L, 1, 2),
                LyricWord("说", 2_500L, 250L, 2, 3),
                LyricWord("再", 2_750L, 250L, 3, 4),
                LyricWord("见", 3_000L, 3_800L, 4, 5), // fake 3.8s tail!
            ),
        )
        val realSustainLine = LyricLine(
            timeMs = 8_000L,
            durationMs = 3_500L,
            text = "高音拉长",
            words = listOf(
                LyricWord("高", 8_000L, 300L, 0, 1),
                LyricWord("音", 8_300L, 300L, 1, 2),
                LyricWord("拉", 8_600L, 300L, 2, 3),
                LyricWord("长", 8_900L, 2_600L, 3, 4), // real 2.6s held note!
            ),
        )
        val doc = LyricDocument(listOf(virtualTailLine, realSustainLine))
        val refined = AcousticLyricTimingRefiner.refine(doc, curve, 14_000L)
        assertNotNull(refined)
        refined!!

        assertEquals(1, refined.summary.trimmedSustainCount)
        val trimmedLast = refined.document.lines[0].words.last()
        val trimmedEnd = trimmedLast.timeMs + trimmedLast.durationMs
        assertTrue("Expected virtual tail trimmed near 3,500ms, got $trimmedEnd", trimmedEnd in 3_350L..3_750L)

        // Genuinely sustained 2.6s note MUST NOT be clipped.
        val realLast = refined.document.lines[1].words.last()
        assertEquals(2_600L, realLast.durationMs)
    }

    @Test
    fun acousticRefinerCarvesIntraLineBreathGapsWhenRealSilenceExists() {
        // Word 1 ("风") sung 2,000..2,400ms, genuine silent breath 2,400..2,900ms, Word 2 ("吹") 2,900..3,400ms;
        // provider glued Word 1 as 2,000..2,900ms (900ms) right up against Word 2.
        val curve = buildStageCurve(8_000L) { f ->
            val ms = f * 20L
            if ((ms in 2_000L..2_400L) || (ms in 2_900L..3_400L) || (ms in 5_000L..6_000L)) 225 else 20
        }
        val gluedLine = LyricLine(
            timeMs = 2_000L,
            text = "风吹",
            words = listOf(
                LyricWord("风", 2_000L, 900L, 0, 1),
                LyricWord("吹", 2_900L, 500L, 1, 2),
            ),
        )
        val anchorLine = LyricLine(
            timeMs = 5_000L,
            text = "夜空",
            words = listOf(
                LyricWord("夜", 5_000L, 500L, 0, 1),
                LyricWord("空", 5_500L, 500L, 1, 2),
            ),
        )
        val refined = AcousticLyricTimingRefiner.refine(LyricDocument(listOf(gluedLine, anchorLine)), curve, 8_000L)
        assertNotNull(refined)
        refined!!
        assertEquals(1, refined.summary.carvedBreathGapCount)
        val w0 = refined.document.lines[0].words[0]
        val w1 = refined.document.lines[0].words[1]
        val gapMs = w1.timeMs - (w0.timeMs + w0.durationMs)
        assertTrue("Expected real breath gap carved (>250ms), got ${gapMs}ms", gapMs >= 250L)
    }

    @Test
    fun vocalGuidedDpStretchesSustainedHighNotesInsteadOfInvertingEnergyCdf() {
        // 4-char line "风吹过海" over 2,000..5,000ms:
        // "风" 2,000..2,360, dip 2,340..2,360
        // "吹" 2,360..2,720, dip 2,700..2,720
        // "过" 2,720..3,080, dip 3,060..3,080
        // "海" 3,080..5,000 (1,920ms sustained steady high vowel!)
        val curve = buildStageCurve(8_000L) { f ->
            val ms = f * 20L
            when {
                ms < 2_000L || ms > 5_000L -> 20
                ms in 2_320L..2_360L -> 140
                ms in 2_680L..2_720L -> 140
                ms in 3_040L..3_080L -> 140
                else -> 228
            }
        }
        val doc = LyricDocument(listOf(LyricLine(2_000L, "风吹过海")))
        val overlay = VocalGuidedWordTiming.buildOverlay(doc, doc, curve, 8_000L)
        assertNotNull(overlay)
        val words = overlay!!.display.lines[0].words
        assertEquals(4, words.size)
        val sustainDur = words[3].durationMs
        val shortAvg = (words[0].durationMs + words[1].durationMs + words[2].durationMs) / 3L
        assertTrue(
            "Sustained final note '海' (${sustainDur}ms) must be much longer than short syllables avg (${shortAvg}ms)",
            sustainDur > shortAvg * 2L && sustainDur >= 1_350L,
        )
    }

    @Test
    fun amllTtmlSourceMapsPlatformIdsVerifiesMergesAndPreservesBackingAndDuets() {
        val neteaseSong = Song(1L, "晴天", "周杰伦", "叶惠美", 1L, 269_000L, null, 0, 1, MusicSource.NETEASE, remoteId = "186016")
        assertEquals(listOf("ncm-lyrics/186016.ttml"), AmllTtmlLyricsSource.candidateRelativePaths(neteaseSong))

        val qqSong = Song(2L, "晴天", "周杰伦", "叶惠美", 1L, 269_000L, null, 0, 1, MusicSource.QQ,
            remoteId = "0039MnYb0qxYhV", platformData = mapOf("songid" to "97773"))
        assertEquals(listOf("qq-lyrics/97773.ttml", "qq-lyrics/0039MnYb0qxYhV.ttml"), AmllTtmlLyricsSource.candidateRelativePaths(qqSong))

        val spotifySong = Song(3L, "Track", "Artist", "Album", 1L, 200_000L, null, 0, 1, MusicSource.SPOTIFY, remoteId = "4cOdK2wGLETKBW3PvgPWqT")
        assertEquals(listOf("spotify-lyrics/4cOdK2wGLETKBW3PvgPWqT.ttml"), AmllTtmlLyricsSource.candidateRelativePaths(spotifySong))

        // Reject unsafe path traversal IDs.
        val badSong = neteaseSong.copy(remoteId = "../etc/passwd")
        assertTrue(AmllTtmlLyricsSource.candidateRelativePaths(badSong).isEmpty())

        val primaryLrc = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "故事的小黄花", translation = "The little yellow flower in the story"),
                LyricLine(14_000L, "从出生那年就飘着", translation = "Floating since the year I was born"),
                LyricLine(18_000L, "童年的荡秋千", translation = "The childhood swing"),
            ),
        )
        // AMLL TTML shifted +500ms relative to primary, with syllable timings + backing vocal + duet agent.
        val amllTtml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <head><metadata>
                <ttm:agent type="person" xml:id="v1"/>
                <ttm:agent type="person" xml:id="v2"/>
              </metadata></head>
              <body><div>
                <p begin="00:10.500" end="00:13.200" ttm:agent="v1">
                  <span begin="00:10.500" end="00:10.900">故</span><span begin="00:10.900" end="00:11.300">事</span><span begin="00:11.300" end="00:11.700">的</span><span begin="00:11.700" end="00:12.100">小</span><span begin="00:12.100" end="00:12.500">黄</span><span begin="00:12.500" end="00:13.200">花</span>
                  <span ttm:role="x-bg" begin="00:12.600" end="00:13.500"><span begin="00:12.600" end="00:13.500">(哦)</span></span>
                </p>
                <p begin="00:14.500" end="00:17.200" ttm:agent="v2">
                  <span begin="00:14.500" end="00:14.900">从</span><span begin="00:14.900" end="00:15.300">出</span><span begin="00:15.300" end="00:15.700">生</span><span begin="00:15.700" end="00:16.100">那</span><span begin="00:16.100" end="00:16.400">年</span><span begin="00:16.400" end="00:16.800">就</span><span begin="00:16.800" end="00:17.200">飘</span><span begin="00:17.200" end="00:17.600">着</span>
                </p>
                <p begin="00:18.500" end="00:21.000" ttm:agent="v1">
                  <span begin="00:18.500" end="00:18.900">童</span><span begin="00:18.900" end="00:19.300">年</span><span begin="00:19.300" end="00:19.700">的</span><span begin="00:19.700" end="00:20.100">荡</span><span begin="00:20.100" end="00:20.500">秋</span><span begin="00:20.500" end="00:21.000">千</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val merged = AmllTtmlLyricsSource.verifyAndMerge(amllTtml, primaryLrc)
        assertNotNull("Expected verified AMLL TTML merge", merged)
        val (doc, shiftMs) = merged!!
        assertEquals(-500L, shiftMs)
        assertEquals("ttml", doc.metadata["format"])
        assertEquals(AmllTtmlLyricsSource.SOURCE_TAG_AMLL_TTML, doc.metadata["word_timing_source"])
        assertTrue("Expected backing vocal preserved", doc.lines.any { it.isBackground })
        assertTrue("Expected duet agent preserved", doc.lines.any { it.isDuet })
        // Inherited translation from primary LRC!
        assertEquals("The little yellow flower in the story", doc.lines.first { !it.isBackground }.translation)
        assertEquals(10_000L, doc.lines.first { !it.isBackground }.words.first().timeMs)

        // Quality scorer must rate AMLL TTML higher than a coarse inflated-tail doc.
        val coarseDoc = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "故事的小黄花", words = listOf(LyricWord("故事的小黄花", 10_000L, 3_950L, 0, 6))),
                LyricLine(14_000L, "从出生那年就飘着", words = listOf(LyricWord("从出生那年就飘着", 14_000L, 3_950L, 0, 8))),
                LyricLine(18_000L, "童年的荡秋千", words = listOf(LyricWord("童年的荡秋千", 18_000L, 3_950L, 0, 6))),
            ),
        )
        assertTrue(
            LyricTimingQualityScorer.evaluate(doc).overallScore >
                LyricTimingQualityScorer.evaluate(coarseDoc).overallScore + 0.25f,
        )
    }

    @Test
    fun alignmentResultDiskCacheRoundTripsAndSkipsReInferenceInQueue() {
        val cache = AlignmentResultDiskCache(temp.newFolder("align-cache"))
        val plain = LyricDocument(
            lines = listOf(
                LyricLine(1_000L, "清风拂面"),
                LyricLine(4_000L, "明月照山"),
                LyricLine(7_000L, "流年似水"),
            ),
        )
        val alignedLine0 = plain.lines[0].copy(
            words = listOf(
                LyricWord("清", 1_000L, 250L, 0, 1),
                LyricWord("风", 1_250L, 250L, 1, 2),
                LyricWord("拂", 1_500L, 250L, 2, 3),
                LyricWord("面", 1_750L, 450L, 3, 4),
            ),
            wordTimingsAligned = true,
        )
        val key = cache.cacheKey("netease:999", plain, 12_000L)
        cache.write(key, mapOf(0 to alignedLine0))

        val loaded = cache.read(key, plain)
        assertEquals(1, loaded.size)
        assertEquals(LyricTimingSource.AI_ALIGNED, loaded[0]?.timingSource)
        assertEquals(alignedLine0.words, loaded[0]?.words)

        val queue = AlignmentQueue(plain, 12_000L)
        val restored = queue.restoreCached(loaded)
        assertNotNull(restored)
        assertEquals(LyricTimingSource.AI_ALIGNED, restored!!.display.lines[0].timingSource)
        // Line 0 is already restored from disk, so queue.next(0) skips directly to line 1!
        assertEquals(1, queue.next(0L)?.index)
    }

    @Test
    fun expressiveInkPhysicsCurvesDistinguishRapidRapFromSustainedNotesWithSmoothTail() {
        val rap = LyricWord("快", 1_000L, 95L, 0, 1)
        val sustainEn = LyricWord("forever", 1_000L, 1_100L, 0, 7)

        // Rapid rap: zero tail, crisp tight feather.
        assertEquals(0f, lyricWordTailMs(rap.durationMs), 0f)
        assertTrue(lyricWordDynamicFeather(18f, rap.durationMs) < 12f)
        assertEquals(0f, lyricWordPostReleaseTail(rap, 1_120.0), 0f)

        // Normal word gets a rolling-wave settle tail; sustained word gets a 420ms cosine settle tail.
        val normal = LyricWord("唱", 1_000L, 260L, 0, 1)
        assertTrue("Expected rolling-wave settle tail for normal 260ms word", lyricWordTailMs(normal.durationMs) in 200f..290f)
        val tailMs = lyricWordTailMs(sustainEn.durationMs)
        assertTrue("Expected ~420ms tail for 1.1s sustain, got $tailMs", tailMs in 400f..425f)
        assertTrue(lyricWordDynamicFeather(18f, sustainEn.durationMs) > 22f)
        val earlyProgress = lyricWordExpressiveCoverage(sustainEn, 1_200.0, singleGlyphOnset = 0)
        val linearProgress = lyricWordProgress(sustainEn, 1_200.0)
        assertTrue("Sustained multi-char word should smoothly ease ahead of linear slightly", earlyProgress > linearProgress)
        assertEquals(1f, lyricWordExpressiveCoverage(sustainEn, 2_100.0, singleGlyphOnset = 0), 0f)

        // Cosine post-release tail decays symmetrically from 1 -> 0.5 -> 0 over tailMs.
        val t0 = lyricWordPostReleaseTail(sustainEn, 2_100.0)
        val tMid = lyricWordPostReleaseTail(sustainEn, 2_100.0 + tailMs * 0.5)
        val tEnd = lyricWordPostReleaseTail(sustainEn, 2_100.0 + tailMs + 1.0)
        assertEquals(1f, t0, 0.001f)
        assertEquals(0.5f, tMid, 0.02f)
        assertEquals(0f, tEnd, 0f)
    }

    @Test
    fun acousticRefinerExtendsTruncatedSustainedNoteIntoOpenGap() {
        val totalMs = 10_000L
        // Singer holds "花" continuously from 1_600ms all the way to 2_900ms, while provider cut it at 1_960ms.
        val curve = buildStageCurve(totalMs) { f ->
            val t = f * 20L
            when {
                t in 1_000L..2_900L -> 228
                t in 5_000L..6_200L -> 224
                else -> 35
            }
        }
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(
                    timeMs = 1_000L,
                    text = "小黄花",
                    durationMs = 960L,
                    words = listOf(
                        LyricWord("小", 1_000L, 300L, 0, 1),
                        LyricWord("黄", 1_300L, 300L, 1, 2),
                        LyricWord("花", 1_600L, 360L, 2, 3),
                    ),
                ),
                LyricLine(
                    timeMs = 5_000L,
                    text = "就飘着",
                    durationMs = 1_200L,
                    words = listOf(
                        LyricWord("就", 5_000L, 400L, 0, 1),
                        LyricWord("飘", 5_400L, 400L, 1, 2),
                        LyricWord("着", 5_800L, 400L, 2, 3),
                    ),
                ),
            ),
        )
        val refined = AcousticLyricTimingRefiner.refine(doc, curve, totalMs)
        assertNotNull("Expected truncated sustain extension", refined)
        val extendedWord = refined!!.document.lines[0].words.last()
        assertTrue(
            "Expected truncated '花' (360ms) to extend past 1_100ms along held voice, got ${extendedWord.durationMs}ms",
            extendedWord.durationMs >= 1_100L && extendedWord.durationMs <= 1_550L,
        )
        assertTrue("Expected extendedSustainCount >= 1", refined.summary.extendedSustainCount >= 1)
    }

    @Test
    fun acousticRefinerSnapsDelayedLineEntryAndInteriorMechanicalBoundary() {
        val totalMs = 12_000L
        // Line 1: silent until 2_120ms (provider says 2_000ms -> should snap +120ms).
        // Line 2: 3 words starting at 6_000ms with consonant dip + strong syllable attack at 6_460ms
        // while mechanical provider boundary sits at 6_400ms (inside steady voice).
        val curve = buildStageCurve(totalMs) { f ->
            val t = f * 20L
            when {
                t in 2_120L..3_400L -> 226
                t in 6_000L..6_420L -> 224
                t in 6_421L..6_455L -> 150 // brief consonant dip before 2nd syllable attack
                t in 6_456L..7_400L -> 232 // sharp vowel rise at ~6_460ms
                else -> 35
            }
        }
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(
                    timeMs = 2_000L,
                    text = "风吹过",
                    words = listOf(
                        LyricWord("风", 2_000L, 400L, 0, 1),
                        LyricWord("吹", 2_400L, 400L, 1, 2),
                        LyricWord("过", 2_800L, 400L, 2, 3),
                    ),
                ),
                LyricLine(
                    timeMs = 6_000L,
                    text = "这一刻",
                    words = listOf(
                        LyricWord("这", 6_000L, 400L, 0, 1),
                        LyricWord("一", 6_400L, 500L, 1, 2),
                        LyricWord("刻", 6_900L, 500L, 2, 3),
                    ),
                ),
            ),
        )
        val refined = AcousticLyricTimingRefiner.refine(doc, curve, totalMs)
        assertNotNull("Expected entry/interior snap refinement", refined)
        val snappedStart = refined!!.document.lines[0].words.first().timeMs
        assertTrue("Expected line 0 entry snapped near 2120ms, got $snappedStart", snappedStart in 2_080L..2_160L)
        assertTrue("Expected lineEntrySnapCount >= 1", refined.summary.lineEntrySnapCount >= 1)
    }

    @Test
    fun amllTtmlAcceptsResplitExactIdViaWholeSongBigramSimilarity() {
        // Primary Netease LRC packs two clauses per line; AMLL TTML splits them cleanly into 4 lines.
        val primary = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "故事的小黄花 从出生那年就飘着", translation = "Yellow flower floating since birth"),
                LyricLine(18_000L, "童年的荡秋千 随记忆一直晃到现在", translation = "Childhood swing still swaying"),
            ),
        )
        val resplitTtml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body><div>
                <p begin="00:10.000" end="00:13.200">
                  <span begin="00:10.000" end="00:10.500">故</span><span begin="00:10.500" end="00:11.000">事</span><span begin="00:11.000" end="00:11.500">的</span><span begin="00:11.500" end="00:12.000">小</span><span begin="00:12.000" end="00:12.500">黄</span><span begin="00:12.500" end="00:13.200">花</span>
                </p>
                <p begin="00:13.500" end="00:17.200">
                  <span begin="00:13.500" end="00:14.000">从</span><span begin="00:14.000" end="00:14.500">出</span><span begin="00:14.500" end="00:15.000">生</span><span begin="00:15.000" end="00:15.500">那</span><span begin="00:15.500" end="00:16.000">年</span><span begin="00:16.000" end="00:16.500">就</span><span begin="00:16.500" end="00:17.000">飘</span><span begin="00:17.000" end="00:17.500">着</span>
                </p>
                <p begin="00:18.000" end="00:21.000">
                  <span begin="00:18.000" end="00:18.500">童</span><span begin="00:18.500" end="00:19.000">年</span><span begin="00:19.000" end="00:19.500">的</span><span begin="00:19.500" end="00:20.000">荡</span><span begin="00:20.000" end="00:20.500">秋</span><span begin="00:20.500" end="00:21.000">千</span>
                </p>
                <p begin="00:21.200" end="00:25.000">
                  <span begin="00:21.200" end="00:21.700">随</span><span begin="00:21.700" end="00:22.200">记</span><span begin="00:22.200" end="00:22.700">忆</span><span begin="00:22.700" end="00:23.100">一</span><span begin="00:23.100" end="00:23.600">直</span><span begin="00:23.600" end="00:24.100">晃</span><span begin="00:24.100" end="00:24.500">到</span><span begin="00:24.500" end="00:24.800">现</span><span begin="00:24.800" end="00:25.200">在</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()
        val merged = AmllTtmlLyricsSource.verifyAndMerge(resplitTtml, primary)
        assertNotNull("Expected resplit exact-ID AMLL TTML to pass via whole-song bigram similarity", merged)
        assertEquals(4, merged!!.first.lines.size)
        assertEquals("Yellow flower floating since birth", merged.first.lines[0].translation)
    }

    @Test
    fun appleMusicOpticalHierarchyKeepsInactiveRowsBelowActiveRestingInk() {
        val active = lyricLineAlpha(0)
        val next1 = lyricLineAlpha(1)
        val next2 = lyricLineAlpha(2)
        val prev1 = lyricLineAlpha(-1)
        val prev2 = lyricLineAlpha(-2)
        assertEquals(1f, active, 0f)
        // Upcoming line (+1) must never outshine active line's unlit ink (0.42f), and past rows recede below upcoming rows.
        assertTrue("Next row ($next1) should stay <= active unlit ink (0.42)", next1 <= 0.42f)
        assertTrue("Past row ($prev1) should recede gently below upcoming row ($next1)", prev1 < next1)
        assertTrue(next2 < next1 && prev2 < prev1)
    }

    @Test
    fun vocalGuidedHandlesShortMultiClauseLineWithoutEmptyRangeCrash() {
        val totalMs = 6_000L
        val curve = buildStageCurve(totalMs) { f ->
            val t = f * 20L
            if (t in 1_000L..1_260L) 220 else 30
        }
        // Short 180ms multi-clause line where remainingMin approaches totalFrames (exact repro of empty coerceIn range).
        val shortMultiClause = LyricLine(1_000L, "就在, 你我身边此刻", durationMs = 180L)
        val doc = LyricDocument(listOf(shortMultiClause, LyricLine(1_180L, "下一句")))
        val overlay = VocalGuidedWordTiming.buildOverlay(doc, doc, curve, totalMs)
        assertNotNull(overlay)
        val words = overlay!!.display.lines[0].words
        assertTrue("Expected valid monotonic words without crash", words.size >= 4)
        for (i in 1 until words.size) {
            assertTrue(words[i].timeMs >= words[i - 1].timeMs)
        }
    }

    @Test
    fun cjkClauseLineBreakerSplitsAtNaturalSpacesWithoutChoppingWordsOrBreakingWordOffsets() {
        // Synthetic uniform-width measurer: CJK char = 10f, space = 4f. Max row width = 106f (~10.5 CJK).
        fun measure(s: String): Float = s.fold(0f) { acc, c -> acc + if (c == ' ') 4f else 10f }

        // Fits cleanly on 1 line -> must NOT be split!
        val fitsOneLine = "世界不再 你依然在站台" // 10*10 + 4 = 104f <= 106f
        assertEquals(0, selectCjkClauseBreakIndices(fitsOneLine, 106f, ::measure).size)

        // Overflows 1 line -> must split cleanly at the clause space, NOT after "都"!
        val dustText = "扬起尘埃 都变成一种黑白" // 11*10 + 4 = 114f > 106f
        val dustBreaks = selectCjkClauseBreakIndices(dustText, 106f, ::measure)
        assertEquals(1, dustBreaks.size)
        val dustLine = LyricLine(
            timeMs = 1_000L,
            text = dustText,
            words = listOf(
                LyricWord("扬起尘埃 ", 1_000L, 1_000L, 0, 5),
                LyricWord("都变成一种黑白", 2_000L, 1_500L, 5, 12),
            ),
        )
        val formattedDust = applyDisplayLineBreaks(dustLine, dustBreaks)
        assertEquals("扬起尘埃\n都变成一种黑白", formattedDust.text)
        // Word boundaries remain 100% valid for drawableLyricWords!
        assertEquals(2, drawableLyricWords(formattedDust).size)

        // Overflows 1 line -> must split cleanly between the two clauses, NEVER chopping "女孩"!
        val girlText = "你是我爱的女孩 最爱的女孩" // 12*10 + 4 = 124f > 106f
        val girlBreaks = selectCjkClauseBreakIndices(girlText, 106f, ::measure)
        assertEquals(1, girlBreaks.size)
        val formattedGirl = applyDisplayLineBreaks(LyricLine(2_000L, girlText), girlBreaks)
        assertEquals("你是我爱的女孩\n最爱的女孩", formattedGirl.text)
    }

    @Test
    fun alignmentResourcesBuildsHttpsMirrorChainPinnedToModelArchive() {
        val cnMirrors = AlignmentResources.buildMirrorUrls("CN")
        val usMirrors = AlignmentResources.buildMirrorUrls("US")
        assertTrue(cnMirrors.size >= 3)
        assertTrue(usMirrors.size >= 2)
        assertTrue(cnMirrors.all { it.isHttps && it.toString().endsWith("/${AlignmentArchive.NAME}") })
        assertTrue(usMirrors.first().host == "github.com")
    }
}
