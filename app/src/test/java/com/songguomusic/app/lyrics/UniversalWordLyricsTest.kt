package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.visual.emily.SongVocalCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalWordLyricsTest {

    @Test
    fun crossSourceAlignerMatchesNeteaseHuiSeTouXiangMergedLinesAgainstKugouKrc() {
        // Real structure returned by Netease for《灰色头像》(许嵩):
        // plain LRC with 2 Kugou clauses merged into 1 line, stray internal spaces ("不 会"),
        // and ~395ms earlier master offset compared to Kugou KRC.
        val neteaseDoc = LyricDocument(
            lines = listOf(
                LyricLine(timeMs = 0L, text = "作词 : 许嵩"),
                LyricLine(timeMs = 1_000L, text = "作曲 : 许嵩"),
                LyricLine(
                    timeMs = 32_600L,
                    text = "昨夜做了一个梦  梦里我们回到手牵着手",
                    translation = "Had a dream last night, holding hands again",
                ),
                LyricLine(timeMs = 39_600L, text = "醒来后发现  你早已离开"),
                LyricLine(timeMs = 78_730L, text = "你灰色头像不 会再跳动"),
                LyricLine(timeMs = 83_100L, text = "哪怕是一句简单的问候"),
                LyricLine(timeMs = 87_200L, text = "心贴心的交流一页页翻阅多难过"),
            ),
            metadata = mapOf("source" to "netease"),
        )

        val kugouKrc = """
            [32995,2354]<0,201,0>昨<201,250,0>夜<451,251,0>做<702,250,0>了<952,401,0>一<1353,251,0>个<1604,750,0>梦
            [35550,3600]<0,300,0>梦<300,300,0>里<600,350,0>我<950,350,0>们<1300,400,0>回<1700,400,0>到<2100,400,0>手<2500,400,0>牵<2900,300,0>着<3200,400,0>手
            [40000,1900]<0,400,0>醒<400,400,0>来<800,350,0>后<1150,350,0>发<1500,400,0>现
            [42200,2400]<0,450,0>你<450,450,0>早<900,500,0>已<1400,500,0>离<1900,500,0>开
            [79125,3600]<0,320,0>你<320,380,0>灰<700,380,0>色<1080,380,0>头<1460,420,0>像<1880,320,0>不<2200,340,0>会<2540,340,0>再<2880,340,0>跳<3220,380,0>动
            [83500,3400]<0,340,0>哪<340,340,0>怕<680,340,0>是<1020,340,0>一<1360,340,0>句<1700,340,0>简<2040,340,0>单<2380,340,0>的<2720,340,0>问<3060,340,0>候
            [87600,4500]<0,300,0>心<300,300,0>贴<600,300,0>心<900,300,0>的<1200,300,0>交<1500,300,0>流<1800,300,0>一<2100,300,0>页<2400,300,0>页<2700,300,0>翻<3000,300,0>阅<3300,300,0>多<3600,400,0>难<4000,500,0>过
        """.trimIndent()

        val parsedKrc = WordTimedLyricsParser.parse(kugouKrc, LyricWordTimingFormat.KRC)
        assertTrue(CrossSourceWordTimingAligner.needsWordTimingEnrichment(neteaseDoc))

        val aligned = CrossSourceWordTimingAligner.align(neteaseDoc, parsedKrc, "cross_source_krc")
        assertNotNull("Expected verified cross-source alignment", aligned)
        aligned!!

        assertEquals(5, aligned.matchedLines)
        assertEquals(5, aligned.eligibleLines)
        assertEquals(1.0f, aligned.coverage, 0.001f)
        assertTrue("Expected ~-395ms global shift, got ${aligned.globalShiftMs}", aligned.globalShiftMs in -450L..-350L)
        assertEquals("cross_source_krc", aligned.document.metadata["word_timing_source"])

        // Credit lines stay untouched.
        assertEquals(LyricTimingSource.LINE_ONLY, aligned.document.lines[0].timingSource)
        assertEquals(LyricTimingSource.LINE_ONLY, aligned.document.lines[1].timingSource)

        // Merged 2-clause line keeps exact Netease text + translation, and gains all 17 native words.
        val line2 = aligned.document.lines[2]
        assertEquals("昨夜做了一个梦  梦里我们回到手牵着手", line2.text)
        assertEquals("Had a dream last night, holding hands again", line2.translation)
        assertEquals(LyricTimingSource.NATIVE_WORD, line2.timingSource)
        assertEquals(17, drawableLyricWords(line2).size)
        // First word starts close to Netease cue 32,600ms (after -395ms shift).
        assertTrue("Expected first word near 32,600ms, got ${line2.words.first().timeMs}", line2.words.first().timeMs in 32_500L..32_700L)

        // Stray space in "不 会" is projected cleanly onto Netease's exact char indices.
        val line4 = aligned.document.lines[4]
        assertEquals("你灰色头像不 会再跳动", line4.text)
        assertEquals(LyricTimingSource.NATIVE_WORD, line4.timingSource)
        val bu = line4.words.first { it.text == "不" }
        val hui = line4.words.first { it.text == "会" }
        assertEquals(line4.text.indexOf('不'), bu.startChar)
        assertEquals(line4.text.indexOf('会'), hui.startChar)
        assertFalse(CrossSourceWordTimingAligner.needsWordTimingEnrichment(aligned.document))
    }

    @Test
    fun crossSourceAlignerHandlesMasterIntroOffsetAndRejectsWrongSongs() {
        val baseDoc = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "第一句歌词在这里唱响"),
                LyricLine(15_000L, "第二句旋律慢慢流淌"),
                LyricLine(20_000L, "第三句副歌响起光芒"),
                LyricLine(25_000L, "第四句结尾轻轻回荡"),
            ),
        )
        // Same song with +2,400 ms intro offset in candidate KRC -> accepted and shifted back to base timeline.
        val shiftedKrc = """
            [12400,3200]<0,320,0>第<320,320,0>一<640,320,0>句<960,320,0>歌<1280,320,0>词<1600,320,0>在<1920,320,0>这<2240,320,0>里<2560,320,0>唱<2880,320,0>响
            [17400,3200]<0,350,0>第<350,350,0>二<700,350,0>句<1050,350,0>旋<1400,350,0>律<1750,350,0>慢<2100,350,0>慢<2450,350,0>流<2800,400,0>淌
            [22400,3200]<0,350,0>第<350,350,0>三<700,350,0>句<1050,350,0>副<1400,350,0>歌<1750,350,0>响<2100,350,0>起<2450,350,0>光<2800,400,0>芒
            [27400,3200]<0,350,0>第<350,350,0>四<700,350,0>句<1050,350,0>结<1400,350,0>尾<1750,350,0>轻<2100,350,0>轻<2450,350,0>回<2800,400,0>荡
        """.trimIndent()
        val ok = CrossSourceWordTimingAligner.align(
            baseDoc,
            WordTimedLyricsParser.parse(shiftedKrc, LyricWordTimingFormat.KRC),
            "cross_source_krc",
        )
        assertNotNull(ok)
        assertEquals(-2_400L, ok!!.globalShiftMs)
        assertEquals(10_000L, ok.document.lines[0].words.first().timeMs)

        // Completely different song -> strictly rejected.
        val wrongSongKrc = """
            [10000,3000]<0,500,0>完<500,500,0>全<1000,500,0>不<1500,500,0>同<2000,500,0>的<2500,500,0>歌
            [15000,3000]<0,500,0>风<500,500,0>吹<1000,500,0>过<1500,500,0>夜<2000,500,0>空<2500,500,0>中
            [20000,3000]<0,500,0>星<500,500,0>光<1000,500,0>闪<1500,500,0>烁<2000,500,0>微<2500,500,0>亮
            [25000,3000]<0,500,0>再<500,500,0>见<1000,500,0>了<1500,500,0>昨<2000,500,0>天<2500,500,0>吧
        """.trimIndent()
        assertNull(
            CrossSourceWordTimingAligner.align(
                baseDoc,
                WordTimedLyricsParser.parse(wrongSongKrc, LyricWordTimingFormat.KRC),
                "cross_source_krc",
            ),
        )
    }

    @Test
    fun vocalGuidedOverlayTrimsSilenceModelsProsodyAndProtectsNativeLines() {
        // Build a 20-second 50 Hz vocal curve:
        // Line 1 (2,000ms..10,000ms): leading silence 2,000..2,400ms, active voice 2,400..5,200ms,
        // then 4.8s trailing instrumental silence (5,200..10,000ms).
        // Line 2 (10,000ms..14,000ms): active voice 10,000..13,400ms.
        val frames = 1000 // 20,000 ms @ 20 ms/frame
        val stageBytes = ByteArray(frames * 8)
        for (f in 0 until frames) {
            val tMs = f * 20L
            val activeVoice = (tMs in 2_400L..5_200L) || (tMs in 10_000L..13_400L)
            val base = f * 8
            stageBytes[base + 0] = 40.toByte() // percussion low
            stageBytes[base + 3] = (if (activeVoice) 225 else 20).toByte() // voice channel
            stageBytes[base + 5] = 40.toByte() // percussion2 low
            stageBytes[base + 6] = (if (activeVoice) 210 else 150).toByte() // mix channel
        }
        val curve = SongVocalCurve.fromStage(stageBytes, 20_000L)
        assertNotNull("Expected synthetic vocal curve", curve)

        val nativeLine = LyricLine(
            timeMs = 500L,
            durationMs = 1_200L,
            text = "原生逐字",
            words = listOf(
                LyricWord("原", 500L, 300L, 0, 1),
                LyricWord("生", 800L, 300L, 1, 2),
                LyricWord("逐", 1_100L, 300L, 2, 3),
                LyricWord("字", 1_400L, 300L, 3, 4),
            ),
        )
        val lineOnlyChinese = LyricLine(
            timeMs = 2_000L,
            text = "昨夜做了一个梦  梦里手牵手",
        )
        val lineOnlyEnglish = LyricLine(
            timeMs = 10_000L,
            text = "A beautiful melody",
        )
        val doc = LyricDocument(lines = listOf(nativeLine, lineOnlyChinese, lineOnlyEnglish))

        val overlay = VocalGuidedWordTiming.buildOverlay(
            original = doc,
            baseDisplay = doc,
            curve = curve,
            trackDurationMs = 20_000L,
        )
        assertNotNull(overlay)
        overlay!!

        // Native line must NEVER be overwritten.
        assertEquals(LyricTimingSource.NATIVE_WORD, overlay.display.lines[0].timingSource)
        assertEquals(nativeLine.words, overlay.display.lines[0].words)

        // Chinese line gets VOCAL_GUIDED words with trailing instrumental silence trimmed well before 10,000ms.
        val guidedZh = overlay.display.lines[1]
        assertEquals(LyricTimingSource.VOCAL_GUIDED, guidedZh.timingSource)
        assertTrue(drawableLyricWords(guidedZh).isNotEmpty())
        val zhLastEnd = guidedZh.words.last().let { it.timeMs + it.durationMs }
        assertTrue("Expected trailing silence trimmed well before 7,000ms, got $zhLastEnd", zhLastEnd in 4_500L..6_200L)
        // Double-space clause pause between "梦" and "梦" should leave a noticeable gap > 0 ms.
        val firstClauseEnd = guidedZh.words[6].let { it.timeMs + it.durationMs }
        val secondClauseStart = guidedZh.words[7].timeMs
        assertTrue("Expected inter-clause pause at double-space break", secondClauseStart > firstClauseEnd)

        // English line gives "beautiful" (3 syllables) longer duration than "A" (1 syllable).
        val guidedEn = overlay.display.lines[2]
        assertEquals(LyricTimingSource.VOCAL_GUIDED, guidedEn.timingSource)
        assertEquals(3, guidedEn.words.size)
        assertTrue(
            "Expected multi-syllable 'beautiful' (${guidedEn.words[1].durationMs}ms) > 'A' (${guidedEn.words[0].durationMs}ms)",
            guidedEn.words[1].durationMs > guidedEn.words[0].durationMs,
        )

        // Also works gracefully when curve is not ready yet (curve = null).
        val noCurveOverlay = VocalGuidedWordTiming.buildOverlay(
            original = doc,
            baseDisplay = doc,
            curve = null,
            trackDurationMs = 20_000L,
        )
        assertNotNull(noCurveOverlay)
        assertEquals(LyricTimingSource.VOCAL_GUIDED, noCurveOverlay!!.display.lines[1].timingSource)
    }

    @Test
    fun playerLyricScoreBrowseKeyStaysStableAcrossWordEnrichment() {
        val plain = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "你灰色头像不会再跳动"),
                LyricLine(15_000L, "哪怕是一句简单的问候"),
            ),
        )
        val enriched = plain.copy(
            lines = plain.lines.map { line ->
                line.copy(
                    words = listOf(
                        LyricWord(line.text.substring(0, 1), line.timeMs, 300L, 0, 1),
                        LyricWord(line.text.substring(1), line.timeMs + 300L, 1_700L, 1, line.text.length),
                    ),
                )
            },
        )
        val before = PlayerLyricScore(plain)
        val after = PlayerLyricScore(enriched)
        assertEquals(before.browseKey, after.browseKey)
    }

    @Test
    fun smartClauseFormatterBreaksMergedCjkClausesLosslesslyAndIdempotently() {
        val longLine = LyricLine(
            timeMs = 160_000L,
            text = "你给过的温柔  在记录之中  全部都保有",
            words = listOf(
                LyricWord("你", 160_000L, 250L, 0, 1),
                LyricWord("给", 160_250L, 250L, 1, 2),
                LyricWord("过", 160_500L, 250L, 2, 3),
                LyricWord("的", 160_750L, 250L, 3, 4),
                LyricWord("温", 161_000L, 300L, 4, 5),
                LyricWord("柔", 161_300L, 450L, 5, 6),
                LyricWord("在", 162_200L, 250L, 8, 9),
                LyricWord("记", 162_450L, 250L, 9, 10),
                LyricWord("录", 162_700L, 250L, 10, 11),
                LyricWord("之", 162_950L, 250L, 11, 12),
                LyricWord("中", 163_200L, 450L, 12, 13),
                LyricWord("全", 164_000L, 250L, 15, 16),
                LyricWord("部", 164_250L, 250L, 16, 17),
                LyricWord("都", 164_500L, 250L, 17, 18),
                LyricWord("保", 164_750L, 250L, 18, 19),
                LyricWord("有", 165_000L, 500L, 19, 20),
            ),
        )
        val shortLine = LyricLine(timeMs = 170_000L, text = "是什么  坠落  升空")
        val singleSpaceCjkLine = LyricLine(timeMs = 175_000L, text = "心贴心的交流 一页页翻阅 多难过")
        val doc = LyricDocument(lines = listOf(longLine, shortLine, singleSpaceCjkLine))

        val formatted = doc.forPlayerLyrics()
        assertEquals("你给过的温柔\n在记录之中 全部都保有", formatted.lines[0].text)
        assertEquals("是什么  坠落  升空", formatted.lines[1].text)
        assertEquals("心贴心的交流\n一页页翻阅 多难过", formatted.lines[2].text)
        // Word offsets stay exact and drawable after rewriting double spaces.
        val words = drawableLyricWords(formatted.lines[0])
        assertEquals(16, words.size)
        assertEquals("在", formatted.lines[0].text.substring(words[6].startChar, words[6].endChar))
        assertEquals("全", formatted.lines[0].text.substring(words[11].startChar, words[11].endChar))
        // Strictly idempotent and preserves browseKey between plain and word-enriched versions.
        assertTrue(formatted === formatted.forPlayerLyrics())
        val plainDoc = LyricDocument(lines = listOf(longLine.copy(words = emptyList()), shortLine, singleSpaceCjkLine))
        assertEquals(PlayerLyricScore(plainDoc).browseKey, PlayerLyricScore(doc).browseKey)
    }

    @Test
    fun crossSourceEnricherFillsMissingTranslationAndRomanizationWithoutOverwritingPrimary() {
        // Foreign Japanese song already having native word timings, missing translation & romaji.
        val jpNative = LyricDocument(
            lines = listOf(
                LyricLine(
                    timeMs = 10_000L,
                    durationMs = 2_000L,
                    text = "ありがとう",
                    words = listOf(LyricWord("ありがとう", 10_000L, 2_000L, 0, 5)),
                ),
                LyricLine(
                    timeMs = 13_000L,
                    durationMs = 2_000L,
                    text = "さようなら",
                    words = listOf(LyricWord("さようなら", 13_000L, 2_000L, 0, 5)),
                ),
                LyricLine(
                    timeMs = 16_000L,
                    durationMs = 2_000L,
                    text = "またあしたね",
                    words = listOf(LyricWord("またあしたね", 16_000L, 2_000L, 0, 6)),
                ),
            ),
        )
        assertFalse(CrossSourceWordTimingAligner.needsWordTimingEnrichment(jpNative))
        assertTrue(CrossSourceWordTimingAligner.needsAuxiliaryEnrichment(jpNative))

        val candidateRaw = listOf(
            LyricLine(10_200L, "ありがとう", words = listOf(LyricWord("ありがとう", 10_200L, 1_500L, 0, 5))),
            LyricLine(13_200L, "さようなら", words = listOf(LyricWord("さようなら", 13_200L, 1_500L, 0, 5))),
            LyricLine(16_200L, "またあしたね", words = listOf(LyricWord("またあしたね", 16_200L, 1_500L, 0, 6))),
        )
        val transLrc = "[00:10.200]谢谢你\n[00:13.200]再见了\n[00:16.200]明天再见"
        val romaLrc = "[00:10.200]a ri ga to u\n[00:13.200]sa yo u na ra\n[00:16.200]ma ta a shi ta ne"
        val candidateWithAux = CrossSourceWordTimingAligner.attachAuxiliaryLrc(candidateRaw, transLrc, romaLrc)

        val aligned = CrossSourceWordTimingAligner.align(jpNative, candidateWithAux, "cross_source_krc")
        assertNotNull(aligned)
        aligned!!
        assertEquals(3, aligned.translationsAdded)
        assertEquals(3, aligned.romanizationsAdded)
        assertEquals("谢谢你", aligned.document.lines[0].translation)
        assertEquals("a ri ga to u", aligned.document.lines[0].romanization)
        // Original native word timing (10,000ms / 2,000ms) MUST NOT be overwritten by candidate (10,200ms / 1,500ms)!
        assertEquals(10_000L, aligned.document.lines[0].words.first().timeMs)
        assertEquals(2_000L, aligned.document.lines[0].words.first().durationMs)

        // Existing primary translation must never be overwritten.
        val withOwnTrans = jpNative.copy(
            lines = jpNative.lines.mapIndexed { idx, l -> if (idx == 0) l.copy(translation = "原源自带翻译") else l },
        )
        val alignedOwn = CrossSourceWordTimingAligner.align(withOwnTrans, candidateWithAux, "cross_source_krc")
        assertNotNull(alignedOwn)
        assertEquals("原源自带翻译", alignedOwn!!.document.lines[0].translation)
        assertEquals(0, alignedOwn.translationsAdded)
        assertEquals(3, alignedOwn.romanizationsAdded)

        // Ordinary Mandarin track with native words does NOT trigger auxiliary lookup.
        val zhNative = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "山水之间清风徐来", words = listOf(LyricWord("山水之间清风徐来", 10_000L, 2_000L, 0, 8))),
                LyricLine(13_000L, "明月照亮远方归途", words = listOf(LyricWord("明月照亮远方归途", 13_000L, 2_000L, 0, 8))),
                LyricLine(16_000L, "一曲长歌醉卧花间", words = listOf(LyricWord("一曲长歌醉卧花间", 16_000L, 2_000L, 0, 8))),
            ),
        )
        assertFalse(CrossSourceWordTimingAligner.needsCrossSourceEnrichment(zhNative))
    }

    @Test
    fun browseTimeAndClipboardLyricsFormattingAreClean() {
        assertEquals("00:00", formatLyricBrowseTime(0L))
        assertEquals("00:00", formatLyricBrowseTime(-500L))
        assertEquals("02:47", formatLyricBrowseTime(167_400L))
        assertEquals("10:05", formatLyricBrowseTime(605_000L))

        val lines = listOf(
            LyricLine(10_000L, "你给过的温柔", translation = "All the warmth you gave", romanization = "ni gei guo de wen rou"),
            LyricLine(15_000L, "你灰色头像不会再跳动"),
        )
        val song = com.songguomusic.app.data.model.Song(
            id = 1L,
            title = "灰色头像",
            artist = "许嵩",
            album = "寻雾启示",
            durationMs = 289_000L,
            albumId = 0L,
            path = "",
            dateAddedSec = 0L,
            track = 0,
        )
        val withTrans = formatLyricsForClipboard(song, lines, includeSubtitle = true, roman = false)
        assertEquals("你给过的温柔\nAll the warmth you gave\n你灰色头像不会再跳动\n\n——《灰色头像》 许嵩", withTrans)
        val withRoma = formatLyricsForClipboard(song, lines, includeSubtitle = true, roman = true)
        assertEquals("你给过的温柔\nni gei guo de wen rou\n你灰色头像不会再跳动\n\n——《灰色头像》 许嵩", withRoma)
        val plainOnly = formatLyricsForClipboard(song, lines, includeSubtitle = false, roman = false)
        assertEquals("你给过的温柔\n你灰色头像不会再跳动\n\n——《灰色头像》 许嵩", plainOnly)
    }
}
