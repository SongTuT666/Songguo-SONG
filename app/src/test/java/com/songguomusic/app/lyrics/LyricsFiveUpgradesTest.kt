package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricRubySpan
import com.songguomusic.app.data.model.LyricSubtitleMode
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.remote.AmllTtmlLyricsSource
import com.songguomusic.app.data.remote.LyricMatchCandidate
import com.songguomusic.app.data.remote.deduplicateAndInterleaveMatchCandidates
import com.songguomusic.app.lyrics.alignment.AlignmentLanguage
import com.songguomusic.app.lyrics.alignment.DryVocalStemEnhancer
import com.songguomusic.app.lyrics.alignment.MultilingualAlignmentRegistry
import com.songguomusic.app.player.fusion.StemBlocks
import com.songguomusic.app.player.resolveDesktopLyricSubtitle
import com.songguomusic.app.ui.screens.home.resolvePaperLyricSubtitle
import com.songguomusic.app.visual.emily.DryVocalStemCurveStore
import com.songguomusic.app.visual.emily.SongVocalCurve
import java.io.BufferedReader
import java.io.StringReader
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsFiveUpgradesTest {

    // --- 1. Lyric Motion, AGSL Shader & Breathable Background Vocals ---

    @Test
    fun backgroundVocalExpandsOnlyAroundVocalWindowOrDuringManualBrowseAndSelection() {
        val lead = LyricLine(10_000L, "主歌", durationMs = 2_000L, isBackground = false)
        val bg = LyricLine(10_800L, "(和声)", durationMs = 1_200L, isBackground = true)

        // Lead lines are always expanded.
        assertTrue(isBackgroundVocalExpanded(lead, 0L, 10_000L, 12_000L, false, false, false, false))

        // Background line stays collapsed when far away.
        assertFalse(isBackgroundVocalExpanded(bg, 5_000L, 10_800L, 12_000L, false, false, false, false))
        assertFalse(isBackgroundVocalExpanded(bg, 10_000L, 10_800L, 12_000L, false, false, false, false))

        // Opens ~620ms ahead of entry, stays open while singing and ~780ms after release, then collapses.
        assertTrue(isBackgroundVocalExpanded(bg, 10_300L, 10_800L, 12_000L, false, false, false, false))
        assertTrue(isBackgroundVocalExpanded(bg, 11_200L, 10_800L, 12_000L, true, false, false, false))
        assertTrue(isBackgroundVocalExpanded(bg, 12_500L, 10_800L, 12_000L, false, false, false, false))
        assertFalse(isBackgroundVocalExpanded(bg, 13_000L, 10_800L, 12_000L, false, false, false, false))

        // Always expanded in manual browse or multi-select so users can read/seek/share.
        assertTrue(isBackgroundVocalExpanded(bg, 0L, 10_800L, 12_000L, false, manualBrowse = true, false, false))
        assertTrue(isBackgroundVocalExpanded(bg, 0L, 10_800L, 12_000L, false, false, selectionMode = true, false))
        assertTrue(isBackgroundVocalExpanded(bg, 0L, 10_800L, 12_000L, false, false, false, selected = true))
    }

    @Test
    fun agslShaderSupportsIsotropicMicroZoomAndSubWordLetterRipple() {
        assertTrue(LYRIC_INK_AGSL.contains("uniform float featherPx;"))
        assertTrue(LYRIC_INK_AGSL.contains("float2 rippleMotion("))
        assertTrue(LYRIC_INK_AGSL.contains("float sampleX = p.x;"))
        assertTrue(LYRIC_INK_AGSL.contains("swellCap = 0.042"))
    }

    // --- 2. AMLL Metadata Index Fuzzy Matching & Title Noise Stripping ---

    @Test
    fun amllRawIndexParsesJsonlSafelyAndMatchesCrossPlatformTracks() {
        val jsonl = """
            {"rawLyricFile":"1001-sunny.ttml","metadata":[["musicName",["晴天"]],["artists",["周杰伦"]],["ncmMusicId",["186016"]],["duration",["269000"]]]}
            {"rawLyricFile":"1002-sunny-live.ttml","metadata":[["musicName",["晴天 (Live)"]],["artists",["周杰伦"]],["duration",["05:10"]]]}
            {"rawLyricFile":"1003-hotel.ttml","metadata":[["musicName",["Hotel California"]],["artists",["Eagles"]],["duration",["391"]]]}
            {"rawLyricFile":"../escape.ttml","metadata":[["musicName",["Bad Path"]],["artists",["Hacker"]]]}
            not-valid-json
        """.trimIndent()

        val entries = AmllTtmlLyricsSource.parseAmllRawIndex(BufferedReader(StringReader(jsonl)))
        assertEquals(3, entries.size)
        assertEquals("raw-lyrics/1001-sunny.ttml", entries[0].relativePath)
        assertEquals(269_000L, entries[0].durationMs)
        assertEquals(310_000L, entries[1].durationMs)
        assertEquals(391_000L, entries[2].durationMs)

        // Kugou song (no NetEase/QQ/Spotify ID!) matches AMLL studio track, NOT Live track.
        val kugouSong = Song(
            10L, "晴天", "周杰伦", "叶惠美", 1L, 268_000L, null, 0, 1,
            MusicSource.KUGOU, remoteId = "kg_hash_abc",
        )
        val hits = AmllTtmlLyricsSource.findAmllIndexMatches(
            entries = entries,
            title = kugouSong.title,
            artist = kugouSong.artist,
            durationMs = kugouSong.durationMs,
            song = kugouSong,
        )
        assertEquals(1, hits.size)
        assertEquals("1001-sunny.ttml", hits.first().entry.rawLyricFile)

        // Title noise stripping matches Remastered / feat. tracks cleanly.
        assertEquals("Hotel California", AmllTtmlLyricsSource.stripTitleNoise("Hotel California (2013 Remaster)"))
        assertEquals("Yellow", AmllTtmlLyricsSource.stripTitleNoise("Yellow - 2011 Remastered"))
        val remasterHits = AmllTtmlLyricsSource.findAmllIndexMatches(
            entries = entries,
            title = "Hotel California (2013 Remaster)",
            artist = "Eagles",
            durationMs = 390_500L,
        )
        assertEquals("1003-hotel.ttml", remasterHits.first().entry.rawLyricFile)

        // Custom manual query finds both studio and live variants.
        val customHits = AmllTtmlLyricsSource.findAmllIndexMatches(
            entries = entries,
            title = "",
            artist = "",
            durationMs = 0L,
            customQuery = "晴天",
        )
        assertEquals(2, customHits.size)
    }

    // --- 3. TTML Ruby, 3-Line Subtitle Mode & Offline Japanese/Korean Phonetics ---

    @Test
    fun ttmlParsesRubyContainersAndPreservesExactUtf16OffsetsAndWords() {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:tts="http://www.w3.org/ns/ttml#styling" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body><div>
                <p begin="1.0s" end="4.0s">
                  <span tts:ruby="container">
                    <span tts:ruby="base" begin="1.0s" end="2.2s">未来</span>
                    <span tts:ruby="text">みらい</span>
                  </span>
                  <span begin="2.2s" end="2.8s">へ</span>
                  <span tts:ruby="container">
                    <span tts:ruby="baseContainer">
                      <span tts:ruby="base" begin="2.8s" end="3.4s">歩</span><span tts:ruby="base" begin="3.4s" end="4.0s">く</span>
                    </span>
                    <span tts:ruby="textContainer">
                      <span tts:ruby="text">ある</span><span tts:ruby="text">く</span>
                    </span>
                  </span>
                  <span ttm:role="x-translation">迈向未来</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val doc = requireNotNull(TtmlLyricsParser.parse(xml))
        val line = doc.lines.single()
        assertEquals("未来へ歩く", line.text)
        assertEquals("迈向未来", line.translation)
        assertEquals(
            listOf(
                LyricRubySpan(0, 2, "みらい"),
                LyricRubySpan(3, 4, "ある"),
                LyricRubySpan(4, 5, "く"),
            ),
            line.rubySpans,
        )
        assertEquals(listOf("未来", "へ", "歩", "く"), line.words.map { it.text })
        for (word in line.words) {
            assertEquals(word.text, line.text.substring(word.startChar, word.endChar))
        }

        // PlayerLyricScore automatically generates offline Japanese Hepburn Romaji using Ruby spans!
        val score = PlayerLyricScore(doc)
        val enriched = score.document.lines.single()
        val roma = requireNotNull(enriched.romanization) { "Expected offline Romaji generated from Ruby + Kana" }
        assertTrue(roma.contains("mirai"))
        assertTrue(roma.contains("aruku"))
    }

    @Test
    fun offlinePhoneticsHandlesJapaneseKanaAndKoreanHangulWithoutTouchingChinese() {
        // Japanese Kana: digraphs, sokuon, chōonpu, nasal n'
        assertEquals("sayonara", OfflineLyricPhonetics.japaneseToHepburnRomaji("さよなら"))
        assertEquals("zutto", OfflineLyricPhonetics.japaneseToHepburnRomaji("ずっと"))
        assertEquals("matcha", OfflineLyricPhonetics.japaneseToHepburnRomaji("まっちゃ"))
        assertEquals("hiiroo", OfflineLyricPhonetics.japaneseToHepburnRomaji("ヒーロー"))
        assertEquals("shin'ai", OfflineLyricPhonetics.japaneseToHepburnRomaji("しんあい"))
        assertEquals("shashin", OfflineLyricPhonetics.japaneseToHepburnRomaji("しゃしん"))

        // Korean Hangul: Revised Romanization + liaison (한국어 -> hangugeo, 음악 -> eumak)
        assertEquals("saranghae", OfflineLyricPhonetics.hangulToRevisedRomanization("사랑해"))
        assertEquals("hangugeo", OfflineLyricPhonetics.hangulToRevisedRomanization("한국어"))
        assertEquals("eumak", OfflineLyricPhonetics.hangulToRevisedRomanization("음악"))

        // Chinese & English lines must never be polluted with fake romanization.
        assertNull(OfflineLyricPhonetics.romanizeLine("故事的小黄花"))
        assertNull(OfflineLyricPhonetics.romanizeLine("Hello world forever"))

        // Existing official romanization is preserved untouched.
        val doc = LyricDocument(
            listOf(
                LyricLine(1_000L, "사랑해", romanization = "official-roman"),
                LyricLine(3_000L, "한국어"),
            ),
        )
        val result = OfflineLyricPhonetics.enrichMissingRomanization(doc)
        assertEquals("official-roman", result.lines[0].romanization)
        assertEquals("hangugeo", result.lines[1].romanization)
    }

    @Test
    fun threeLineSubtitleModeResolvesTranslationRomanizationAndBothCleanly() {
        val line = LyricLine(1_000L, "사랑해", translation = "我爱你", romanization = "saranghae")
        val both = line.playerSubtitles(LyricSubtitleMode.BOTH, hasTranslation = true, hasRomanization = true)
        assertEquals("saranghae", both.romanization)
        assertEquals("我爱你", both.translation)

        val transOnly = line.playerSubtitles(LyricSubtitleMode.TRANSLATION, hasTranslation = true, hasRomanization = true)
        assertNull(transOnly.romanization)
        assertEquals("我爱你", transOnly.translation)

        val romaOnly = line.playerSubtitles(LyricSubtitleMode.ROMANIZATION, hasTranslation = true, hasRomanization = true)
        assertEquals("saranghae", romaOnly.romanization)
        assertNull(romaOnly.translation)

        // Identical romanization & translation deduplicate cleanly in BOTH mode.
        val dup = LyricLine(1_000L, "Hello", translation = "Hello", romanization = "hello")
        val dedup = dup.playerSubtitles(LyricSubtitleMode.BOTH, hasTranslation = true, hasRomanization = true)
        assertEquals("hello", dedup.romanization)
        assertNull(dedup.translation)
    }

    // --- 4. Dry Vocal Stem Curve & Multilingual Phonetic Timing ---

    @Test
    fun dryVocalPcmBuildsCrisp50HzCurveAndSplicesIntoMixedCurve() {
        val sr = 16_000
        val totalSec = 4
        val pcm = FloatArray(sr * totalSec)
        // Silence [0..1s], clean 440Hz vocal tone [1..3s], silence [3..4s]
        for (i in sr until (sr * 3)) {
            pcm[i] = (0.45 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
        }
        val dry = requireNotNull(SongVocalCurve.fromDryVocalPcm(pcm, sampleRateHz = sr))
        assertEquals(4_000L, dry.durationMs)
        assertTrue("Expected near-zero silence level at 400ms", dry.rawLevel(400.0) < 0.05f)
        assertTrue("Expected strong vocal level at 2000ms", dry.rawLevel(2_000.0) > 0.75f)
        assertTrue("Expected onset attack near 1000ms", dry.onset(1_000.0) > 0.45f)
        assertTrue("Expected quiet release at 3600ms", dry.rawLevel(3_600.0) < 0.08f)

        // Splice a 2s dry segment at offset 2000ms into a quiet 6s mixed curve via DryVocalStemCurveStore.
        val silentMix = requireNotNull(SongVocalCurve.fromDryVocalPcm(FloatArray(sr * 6), sr))
        DryVocalStemCurveStore.clear()
        DryVocalStemCurveStore.publish("test:track1", 2_000L, dry)
        val enhanced = requireNotNull(DryVocalStemCurveStore.enhance("test:track1", silentMix))
        assertTrue("Expected dry vocal energy spliced at 4000ms", enhanced.rawLevel(4_000.0) > 0.70f)
        assertTrue("Expected untouched silence before splice at 500ms", enhanced.rawLevel(500.0) < 0.05f)
        DryVocalStemCurveStore.clear()
    }

    @Test
    fun multilingualProsodyHandlesJapaneseMoraeKoreanBatchimAndEnglishFunctionWords() {
        // Japanese: small yōon "しゃ", sokuon "ずっ", and long vowel "ヒー" / "ロー" must stay unified morae!
        val jpLine = LyricLine(1_000L, "しゃしん ずっと ヒーロー", durationMs = 3_600L)
        val jpWords = requireNotNull(VocalGuidedWordTiming.guideLine(jpLine, 5_000L, curve = null, trackDurationMs = 8_000L)).words
        assertEquals(listOf("しゃ", "し", "ん", "ずっ", "と", "ヒー", "ロー"), jpWords.map { it.text })
        assertTrue("Chōonpu token 'ヒー' must carry longer duration than plain 'し'", jpWords[5].durationMs > jpWords[1].durationMs)

        // Korean: resonant batchim syllable "랑" carries more weight than open syllable "사".
        val krLine = LyricLine(1_000L, "사랑해", durationMs = 1_800L)
        val krWords = requireNotNull(VocalGuidedWordTiming.guideLine(krLine, 4_000L, curve = null, trackDurationMs = 8_000L)).words
        assertEquals(listOf("사", "랑", "해"), krWords.map { it.text })
        assertTrue("Batchim '랑' (${krWords[1].durationMs}ms) should outlast open '사' (${krWords[0].durationMs}ms)",
            krWords[1].durationMs > krWords[0].durationMs)

        // English: unstressed function words stay lighter than stressed content words; "-le" & silent "-ed" handled.
        assertTrue(VocalGuidedWordTiming.latinWordWeight("the") < VocalGuidedWordTiming.latinWordWeight("forever"))
        assertTrue(VocalGuidedWordTiming.latinWordWeight("in") < VocalGuidedWordTiming.latinWordWeight("heart"))
        assertTrue("Syllabic '-le' in 'little' should outweigh 1-syllable 'walked'",
            VocalGuidedWordTiming.latinWordWeight("little") > VocalGuidedWordTiming.latinWordWeight("walked"))
    }

    // --- 5. Piecewise ("From Current Line") Offset & External TTML/LRC Import/Export ---

    @Test
    fun piecewiseTimingSegmentsShiftOnlyTargetLineAndFollowingWithCompactRoundTrip() {
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "第一句", words = listOf(LyricWord("第一句", 10_000L, 1_000L, 0, 3))),
                LyricLine(60_000L, "副歌起", words = listOf(LyricWord("副歌起", 60_000L, 1_200L, 0, 3))),
                LyricLine(90_000L, "尾声", words = listOf(LyricWord("尾声", 90_000L, 1_500L, 0, 2))),
            ),
        )
        // Make lyrics 500ms faster from 60s onward (positive delta = earlier timestamp).
        val segs1 = LyricFileCodec.updateSegments(emptyList(), fromTimeMs = 60_000L, delta = 500L)
        assertEquals(500L, LyricFileCodec.segmentDeltaAt(segs1, 60_200L))

        val shifted = LyricFileCodec.applyTimingSegments(doc, segs1)
        assertEquals(10_000L, shifted.lines[0].timeMs) // untouched before 60s!
        assertEquals(59_500L, shifted.lines[1].timeMs)
        assertEquals(59_500L, shifted.lines[1].words.single().timeMs)
        assertEquals(89_500L, shifted.lines[2].timeMs)

        // Add a second segment at 90s (-300ms slower -> net +200ms faster at 90s).
        val segs2 = LyricFileCodec.updateSegments(segs1, fromTimeMs = 90_000L, delta = -300L)
        val shifted2 = LyricFileCodec.applyTimingSegments(doc, segs2)
        assertEquals(10_000L, shifted2.lines[0].timeMs)
        assertEquals(59_500L, shifted2.lines[1].timeMs)
        assertEquals(89_800L, shifted2.lines[2].timeMs)

        // Compact single-key DataStore serialization round-trip.
        val encoded = LyricFileCodec.encodeSegmentStore(mapOf("track_a" to segs2))
        val decoded = LyricFileCodec.decodeSegmentStore(encoded)
        assertEquals(segs2, decoded["track_a"])

        // Reset at 60s removes only the 60s segment.
        val afterReset = LyricFileCodec.updateSegments(segs2, fromTimeMs = 60_000L, delta = null)
        assertEquals(1, afterReset.size)
        assertEquals(90_000L, afterReset.single().fromTimeMs)
    }

    @Test
    fun lyricFileCodecImportsEnhancedLrcAndRoundTripsTtmlWithRubyDuetsAndBacking() {
        val elrc = """
            [00:10.00] <00:10.00>Hello <00:10.50>world <00:11.20>
            [00:12.00] <00:12.00>Sing <00:12.40>along <00:13.00>
        """.trimIndent()
        val importedElrc = requireNotNull(LyricFileCodec.parseImportedLyrics(elrc, "demo.lrc"))
        assertEquals("增强 LRC", importedElrc.formatBadge)
        assertEquals(2, importedElrc.document.lines.size)
        assertEquals(LyricTimingSource.NATIVE_WORD, importedElrc.document.lines[0].timingSource)
        assertEquals(listOf("Hello ", "world"), importedElrc.document.lines[0].words.map { it.text })
        assertEquals(500L, importedElrc.document.lines[0].words[0].durationMs)

        // Build rich document with words, Ruby, duet, backing vocal, translation & romanization, then export -> re-parse!
        val rich = LyricDocument(
            lines = listOf(
                LyricLine(
                    timeMs = 5_000L,
                    text = "未来へ",
                    durationMs = 2_000L,
                    words = listOf(
                        LyricWord("未来", 5_000L, 1_200L, 0, 2),
                        LyricWord("へ", 6_200L, 800L, 2, 3),
                    ),
                    translation = "向着未来",
                    romanization = "mirai e",
                    rubySpans = listOf(LyricRubySpan(0, 2, "みらい")),
                ),
                LyricLine(
                    timeMs = 6_000L,
                    text = "(和声)",
                    durationMs = 1_000L,
                    words = listOf(LyricWord("(和声)", 6_000L, 1_000L, 0, 4)),
                    isBackground = true,
                ),
                LyricLine(
                    timeMs = 8_000L,
                    text = "Together",
                    durationMs = 1_500L,
                    words = listOf(LyricWord("Together", 8_000L, 1_500L, 0, 8)),
                    isDuet = true,
                ),
            ),
        )
        val exportedTtml = LyricFileCodec.exportDocumentAsTtml(rich, title = "Future", artist = "Duo", netOffsetMs = 200L)
        val reparsed = requireNotNull(LyricFileCodec.parseImportedLyrics(exportedTtml, "Future.ttml"))
        assertEquals("TTML", reparsed.formatBadge)
        assertEquals(3, reparsed.document.lines.size)
        val first = reparsed.document.lines[0]
        assertEquals("未来へ", first.text)
        assertEquals(4_800L, first.timeMs) // 5000 - 200ms offset baked in!
        assertEquals("向着未来", first.translation)
        assertEquals("mirai e", first.romanization)
        assertEquals(listOf(LyricRubySpan(0, 2, "みらい")), first.rubySpans)
        assertTrue(reparsed.document.lines[1].isBackground)
        assertTrue(reparsed.document.lines[2].isDuet)

        val lrcOut = LyricFileCodec.exportDocumentAsLrc(rich, title = "Future", artist = "Duo")
        assertTrue(lrcOut.contains("[ti:Future]"))
        assertTrue(lrcOut.contains("[00:05.00]未来へ"))
    }

    // --- Round 2 Polish: Ruby Sync, JP Kanji Lexicon, Anti-Jump BG, Cross-View Sync, SCNet Stem Enhancer ---

    @Test
    fun rubyWordHighlightTracksWordCoverageAndCosineTail() {
        val span = LyricRubySpan(0, 2, "みらい")
        val words = listOf(
            LyricWord("未来", 1_000L, 600L, 0, 2),
            LyricWord("へ", 1_600L, 400L, 2, 3),
        )
        val before = computeRubyWordHighlight(span, words, nowMs = 900.0, enhanced = true)
        assertEquals(0.42f, before.first, 0.001f)
        assertEquals(0f, before.second, 0.001f)

        val mid = computeRubyWordHighlight(span, words, nowMs = 1_300.0, enhanced = true)
        assertTrue("Mid-word ruby alpha (${mid.first}) should illuminate above dim", mid.first > 0.60f)
        assertTrue("Mid-word ruby lift (${mid.second}) should float up when enhanced", mid.second > 0.50f)

        val midPlain = computeRubyWordHighlight(span, words, nowMs = 1_300.0, enhanced = false)
        assertEquals(0f, midPlain.second, 0.001f)

        val tail = computeRubyWordHighlight(span, words, nowMs = 1_680.0, enhanced = true)
        assertEquals(1.00f, tail.first, 0.001f)
        assertTrue("Post-release ruby tail (${tail.second}) should glide down smoothly", tail.second > 0.05f)

        val settled = computeRubyWordHighlight(span, words, nowMs = 2_400.0, enhanced = true)
        assertEquals(1.00f, settled.first, 0.001f)
        assertEquals(0f, settled.second, 0.001f)
    }

    @Test
    fun japaneseCoreKanjiLexiconAndExternalStoreRomanizeJapaneseDocsWithoutTouchingChinese() {
        val jpDoc = LyricDocument(
            lines = listOf(
                LyricLine(1_000L, "欠けた丸が夜の 真上"),
                LyricLine(4_000L, "波と 花と"),
                LyricLine(7_000L, "永遠がスタート"),
                LyricLine(10_000L, "黒い 森を通過"),
            ),
        )
        val enrichedJp = OfflineLyricPhonetics.enrichMissingRomanization(jpDoc)
        assertEquals("kaketa maru ga yoru no maue", enrichedJp.lines[0].romanization)
        assertEquals("nami to hana to", enrichedJp.lines[1].romanization)
        assertEquals("eien ga sutaato", enrichedJp.lines[2].romanization)
        assertEquals("kuroi mori o tsuuka", enrichedJp.lines[3].romanization)

        // Pure Chinese document must NEVER trigger Japanese Kanji lexicon.
        val zhDoc = LyricDocument(
            lines = listOf(
                LyricLine(1_000L, "故事的小黄花"),
                LyricLine(4_000L, "黑夜的星空与永远"),
            ),
        )
        val enrichedZh = OfflineLyricPhonetics.enrichMissingRomanization(zhDoc)
        assertNull(enrichedZh.lines[0].romanization)
        assertNull(enrichedZh.lines[1].romanization)

        // Optional external TSV lexicon extends/overrides readings and cleans up deterministically.
        try {
            val loaded = JapaneseLexiconStore.installFromReader(
                BufferedReader(StringReader("# comment\n星屑\tほしくず\n月欠け\tつきかけ\n")),
            )
            assertEquals(2, loaded)
            assertEquals(2, JapaneseLexiconStore.activeExternalEntryCount())
            val customDoc = LyricDocument(
                lines = listOf(
                    LyricLine(1_000L, "かなたの 星屑と月欠け"),
                    LyricLine(3_000L, "きっと 届くよ"),
                ),
            )
            val customEnriched = OfflineLyricPhonetics.enrichMissingRomanization(customDoc)
            assertEquals("kanatano hoshikuzu to tsukikake", customEnriched.lines[0].romanization)
        } finally {
            JapaneseLexiconStore.clearExternal()
        }
        assertEquals(0, JapaneseLexiconStore.activeExternalEntryCount())
    }

    @Test
    fun backgroundVocalAboveFocusStaysExpandedToPreventLayoutJump() {
        val bg = LyricLine(10_800L, "(和声)", durationMs = 1_200L, isBackground = true)
        // Past the linger window (13_000 > 12_000 + 780): collapses only if NOT already above focus.
        assertFalse(
            isBackgroundVocalExpanded(
                bg, 13_000L, 10_800L, 12_000L,
                playingLine = false, manualBrowse = false, selectionMode = false, selected = false,
                isAboveFocus = false,
            ),
        )
        assertTrue(
            isBackgroundVocalExpanded(
                bg, 13_000L, 10_800L, 12_000L,
                playingLine = false, manualBrowse = false, selectionMode = false, selected = false,
                isAboveFocus = true,
            ),
        )
    }

    @Test
    fun desktopAndPaperSubtitleResolversRespectSubtitleMode() {
        val line = LyricLine(
            timeMs = 5_000L,
            text = "黒い 森を通過",
            translation = "穿过黑色的森林",
            romanization = "kuroi mori o tsuuka",
        )
        assertEquals("穿过黑色的森林", resolveDesktopLyricSubtitle(line, line.text, LyricSubtitleMode.TRANSLATION))
        assertEquals("kuroi mori o tsuuka", resolveDesktopLyricSubtitle(line, line.text, LyricSubtitleMode.ROMANIZATION))
        assertEquals("kuroi mori o tsuuka · 穿过黑色的森林", resolveDesktopLyricSubtitle(line, line.text, LyricSubtitleMode.BOTH))

        assertEquals("穿过黑色的森林", resolvePaperLyricSubtitle(line, LyricSubtitleMode.TRANSLATION))
        assertEquals("kuroi mori o tsuuka", resolvePaperLyricSubtitle(line, LyricSubtitleMode.ROMANIZATION))
        assertEquals("kuroi mori o tsuuka · 穿过黑色的森林", resolvePaperLyricSubtitle(line, LyricSubtitleMode.BOTH))
    }

    @Test
    fun dryVocalStemEnhancerSelectsDrumHeavyWindowsUpsamples16kTo44k1AndDetectsLanguage() {
        val sampleRate = 16_000
        val totalSamples = sampleRate * 30 // 30 s
        val pcm = FloatArray(totalSamples) { idx ->
            val sec = idx.toDouble() / sampleRate
            // Very low vocal amplitude around 4s..12s (drum-masked chorus), strong vocal elsewhere.
            val amp = if (sec in 4.0..12.0) 0.015 else 0.72
            (sin(2.0 * PI * 440.0 * sec) * amp).toFloat()
        }
        val curve = requireNotNull(SongVocalCurve.fromDryVocalPcm(pcm, sampleRateHz = sampleRate, stereoInterleaved = false))
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(4_500L, "鼓点副歌第一句", durationMs = 2_000L),
                LyricLine(6_800L, "鼓点副歌第二句", durationMs = 2_000L),
                LyricLine(9_100L, "鼓点副歌第三句", durationMs = 2_000L),
                LyricLine(16_000L, "清晰主歌一", durationMs = 2_000L),
                LyricLine(19_000L, "清晰主歌二", durationMs = 2_000L),
            ),
        )
        val windows = DryVocalStemEnhancer.selectDrumHeavyWindows(doc, curve, maxWindows = 2)
        assertTrue("Should select at least 1 drum-heavy window", windows.isNotEmpty())
        assertTrue("Selected window ${windows.first()}ms should cover the masked 4..12s chorus", windows.first() <= 7_800L)

        // Verify 16k mono -> 44.1k stereo StemBlocks resampling shape & bounds.
        val mono16k = ShortArray(16_000 * 8) { idx ->
            (sin(2.0 * PI * 440.0 * idx / 16_000.0) * 16_000.0).toInt().toShort()
        }
        val stereoBlock = DryVocalStemEnhancer.upsample16kMonoTo44k1StereoStemBlock(mono16k)
        assertEquals(StemBlocks.COUNT, stereoBlock.size)
        assertTrue(stereoBlock.all { it in -1f..1f })
        assertEquals(stereoBlock[200], stereoBlock[201], 0.0001f)

        // Verify multilingual dominant language detection.
        assertEquals(AlignmentLanguage.MANDARIN, MultilingualAlignmentRegistry.detectDominantLanguage(doc))
        assertEquals(
            AlignmentLanguage.JAPANESE,
            MultilingualAlignmentRegistry.detectDominantLanguage(
                LyricDocument(listOf(LyricLine(1_000L, "欠けた丸が夜の真上に"))),
            ),
        )
        assertEquals(
            AlignmentLanguage.KOREAN,
            MultilingualAlignmentRegistry.detectDominantLanguage(
                LyricDocument(listOf(LyricLine(1_000L, "사랑해 보고싶어"))),
            ),
        )
        assertEquals(
            AlignmentLanguage.ENGLISH,
            MultilingualAlignmentRegistry.detectDominantLanguage(
                LyricDocument(listOf(LyricLine(1_000L, "Welcome to the Hotel California"))),
            ),
        )
    }

    @Test
    fun matchCandidateDeduplicationRemovesClonesAndInterleavesKugouAndQq() {
        fun mk(id: String, src: MusicSource, fmt: LyricWordTimingFormat, raw: String) = LyricMatchCandidate(
            id = id,
            title = "These Days",
            artist = "Bon Jovi",
            durationMs = 387_000L,
            sourceLabel = if (src == MusicSource.KUGOU) "酷狗 KRC" else "QQ QRC",
            platformSource = src,
            hasWords = true,
            hasTranslation = true,
            hasRomanization = false,
            matchedLines = 40,
            eligibleLines = 40,
            format = fmt,
            sourceTag = if (src == MusicSource.KUGOU) "cross_source_krc" else "cross_source_qrc",
            rawWordLyrics = raw,
        )
        val k1 = mk("k1", MusicSource.KUGOU, LyricWordTimingFormat.KRC, "payload-a")
        val kDup = mk("k2", MusicSource.KUGOU, LyricWordTimingFormat.KRC, "payload-a")
        val k3 = mk("k3", MusicSource.KUGOU, LyricWordTimingFormat.KRC, "payload-b")
        val k4 = mk("k4", MusicSource.KUGOU, LyricWordTimingFormat.KRC, "payload-c") // capped at 2 identical cards
        val q1 = mk("q1", MusicSource.QQ, LyricWordTimingFormat.QRC, "qq-payload-1")

        val ranked = deduplicateAndInterleaveMatchCandidates(
            cachedHit = null,
            amllCandidates = emptyList(),
            kugouCandidates = listOf(k1, kDup, k3, k4),
            qqCandidates = listOf(q1),
        )
        assertEquals(listOf("k1", "q1", "k3"), ranked.map { it.id })
    }
}
