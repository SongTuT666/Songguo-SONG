package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.LyricWordTimingFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLyricFormatsTest {
    private fun ttml(body: String, head: String = "") =
        """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:m="http://www.w3.org/ns/ttml#metadata" xmlns:i="http://music.apple.com/lyric-ttml-internal"><head><metadata>$head</metadata></head><body><div>$body</div></body></tt>"""

    @Test fun sourceTracksEstimationAndCopiesWithoutPromotingAnEstimateToNative() {
        val plain = LyricLine(100, "北风")
        val estimated = LyricDocument(listOf(plain)).withEstimatedWordTimings(4000).lines.single()
        val aligned = plain.copy(words = listOf(LyricWord("北风", 50, 250, 0, 2)), wordTimingsAligned = true)
        assertEquals(LyricTimingSource.LINE_ONLY, plain.timingSource)
        assertEquals(LyricTimingSource.ESTIMATED, estimated.timingSource)
        assertEquals(LyricTimingSource.ESTIMATED, estimated.copy(wordTimingsAligned = true).timingSource)
        assertEquals(LyricTimingSource.AI_ALIGNED, aligned.timingSource)
        assertEquals(LyricTimingSource.NATIVE_WORD, aligned.copy(wordTimingsAligned = false).timingSource)
        assertEquals(LyricTimingSource.LINE_ONLY, aligned.copy(words = emptyList()).timingSource)
    }

    @Test fun sortedByRealWordOnsetWithStableSameTimeVoicePriority() {
        val late = LyricLine(1100, "迟", words = listOf(LyricWord("迟", 1250, 400, 0, 1)))
        val early = LyricLine(1300, "早", words = listOf(LyricWord("早", 1050, 600, 0, 1)))
        val background = early.copy(isBackground = true)
        val mixed = LyricDocument(listOf(late, background, early))
        assertEquals(listOf(early, background, late), mixed.forPlayerLyrics().lines)
        assertEquals(listOf(late, background, early), mixed.lines)
        assertEquals(1300L, early.timeMs)
    }

    @Test fun nativeYrcQrcKrcHaveIndependentBackingCuesWithoutTakingTranslationOrInventingAnAgent() {
        val inputs = mapOf(
            LyricWordTimingFormat.YRC to "[3000,1200](3000,1000,0)夜(3700,440,0)（啊）",
            LyricWordTimingFormat.QRC to "[3000,1200]夜(3000,1000)（啊）(3700,440)",
            LyricWordTimingFormat.KRC to "[3000,1200]<0,1000,0>夜<700,440,0>（啊）",
        )
        for ((format, input) in inputs) {
            val raw = WordTimedLyricsParser.parse(input, format).single()
            val doc = LyricDocument(listOf(raw.copy(translation = "(night)", romanization = "yè")))
            val (lead, echo) = doc.forPlayerLyrics().lines
            assertEquals("夜", lead.text)
            assertFalse(lead.isBackground)
            assertEquals(1000L, lead.durationMs)
            assertEquals("(night)", lead.translation)
            assertEquals("yè", lead.romanization)
            assertTrue(echo.isBackground)
            assertNull(echo.romanization)
            assertNull(echo.translation)
            assertNull(echo.agent)
            assertEquals("（啊）", echo.text)
            assertEquals(3700L, echo.sungStartMs)
            assertEquals(440L, echo.durationMs)
            assertEquals(LyricWord("（啊）", 3700, 440, 0, 3), echo.words.single())
            assertEquals("夜（啊）", doc.lines.single().text)
        }
    }

    @Test fun multipleBackingPhrasesDoNotBreakEmojiOrFollowingWordRanges() {
        val raw = "[1500,2200](1500,500,0)深🌙 (1800,400,0)(月) (2200,500,0)藏(2500,200,0)(啊)"
        val original = WordTimedLyricsParser.parse(raw, LyricWordTimingFormat.YRC)
        val rows = LyricDocument(original).forPlayerLyrics().lines
        assertEquals(listOf("深🌙 藏", "(月)", "(啊)"), rows.map { it.text })
        assertEquals(2200L, rows.first().words.last().timeMs)
        for (line in rows) for (word in line.words)
            assertEquals(word.text, line.text.substring(word.startChar, word.endChar))
    }

    @Test fun noBackgroundGuessForTranslationPlainLrcOrAnInseparableWord() {
        val ordinary = LrcParser.parse("[00:01]天空\n[00:02](对白)", "[00:01](sky)")!!.withEstimatedWordTimings(5000)
        assertSame(ordinary, ordinary.forPlayerLyrics())
        assertTrue(ordinary.lines.none { it.isBackground })
        val native = WordTimedLyricsParser.parse("[2000,500](2000,500,0)天(空)", LyricWordTimingFormat.YRC)
        val source = LyricDocument(native)
        assertSame(source, source.forPlayerLyrics())
    }

    @Test fun sameOnsetAndFastLyricsUseAuxiliaryTracksOnceWithoutStealingExactMatches() {
        val doc = LrcParser.parse(
            "[offset:+120]\n[00:01]作词：甲\n[00:02]上\n[00:02.20]下\n[00:02.20]中\n[00:03]停",
            "[00:02.20]Down\n[00:02.20]Middle",
            romanizationLrc = "[00:01]name\n[00:02.20]xià\n[00:02.20]zhōng\n[00:03.32]unused",
        )!!
        assertTrue(doc.hasRomanization)
        assertEquals(listOf(null, null, "xià", "zhōng", null), doc.lines.map { it.romanization })
        assertEquals(listOf(null, null, "Down", "Middle", null), doc.lines.map { it.translation })
        assertEquals(2320L, doc.lines[2].timeMs)
    }

    @Test fun serverPlaceholderAndIdenticalPronunciationDoNotExposeADeadSwitch() {
        val doc = LrcParser.parse("[00:01]A\n[00:02]B\n[00:03]C", "[00:03]译",
            romanizationLrc = "[00:01]//\n[00:02]B\n[00:03]译")!!
        assertFalse(doc.hasRomanization)
    }

    @Test fun clockSupportsAppleTimeExpressionsAndRejectsAmbiguousOrOverflowingValues() {
        mapOf("1:02:03.125" to 3723125L, "01:15.80" to 75800L, "4.2" to 4200L,
            "0.014s" to 14L, "114ms" to 114L, "0" to 0L).forEach { (input, expected) ->
                assertEquals(expected, TtmlLyricsParser.timeMs(input))
            }
        listOf("-1", "3:11:22:03", "NaN", "1:60.1", "32:00:00", "86401s", "1:01ms").forEach {
            assertNull(TtmlLyricsParser.timeMs(it))
        }
    }

    @Test fun inlineAuxiliariesTimedEchoAndExplicitDuetAreKeptSeparate() {
        val doc = TtmlLyricsParser.parse(ttml(
            """
            <p m:agent="a" begin="4.5s" end="6.800">
                <span begin="4.25s" end="5.0s">歌</span><span begin="5.0s" dur="1s">声</span>
                <span m:role="x-translation" xml:lang="en">song</span>
                <span m:role="x-translation" xml:lang="zh-Hans">唱歌</span>
                <span m:role="x-roman">gē shēng</span>
                <span m:role="x-bg"><span begin="5200ms" end="6.8s">(和)</span><span m:role="x-roman">hé</span></span>
            </p>
            <p m:agent="b" begin="00:05.500" dur="1.5s">与你</p>
            <p m:agent="group" begin="7s" end="8s">齐唱</p>
            """,
            """<m:agent xml:id="a" type="person"/><m:agent xml:id="b" type="person"/><m:agent xml:id="group" type="group"/>""",
        ))!!
        assertEquals(4, doc.lines.size)
        val (lead, echo, response, chorus) = doc.lines
        assertEquals("歌声", lead.text)
        assertEquals("a", lead.agent)
        assertFalse(lead.isDuet)
        assertEquals(4250L, lead.sungStartMs)
        assertEquals(4500L, lead.timeMs)
        assertEquals("唱歌", lead.translation)
        assertEquals("gē shēng", lead.romanization)
        assertEquals(1000L, lead.words.last().durationMs)
        assertEquals("(和)", echo.text)
        assertEquals("hé", echo.romanization)
        assertTrue(echo.isBackground)
        assertEquals(5200L, echo.timeMs)
        assertEquals(1600L, echo.durationMs)
        assertTrue(response.isDuet)
        assertEquals(1500L, response.durationMs)
        assertEquals(LyricTimingSource.LINE_ONLY, response.timingSource)
        assertFalse(chorus.isDuet)
    }

    @Test fun headTranslationsAndTransliterationsAreKeyedByLineAndLane() {
        val doc = TtmlLyricsParser.parse(ttml(
            """<p i:key="A" begin="0s">秋<span m:role="x-bg" begin="0.4s" end="1s">⟮声⟯</span></p>
               <p i:key="B" begin="5s">冬</p>""",
            """<i:iTunesMetadata>
            <translations><translation xml:lang="zh-Hans">
                <text for="B">寒冬</text><text for="A">金秋<span m:role="x-bg">回声</span></text>
            </translation></translations>
            <transliterations><transliteration xml:lang="zh-Latn">
                <text for="A"><span begin="0" end="0.2">qiū</span><span m:role="x-bg">shēng</span></text>
            </transliteration></transliterations></i:iTunesMetadata>""",
        ))!!
        assertEquals(listOf("秋", "⟮声⟯", "冬"), doc.lines.map { it.text })
        assertEquals(listOf("金秋", "回声", "寒冬"), doc.lines.map { it.translation })
        assertEquals(listOf("qiū", "shēng", null), doc.lines.map { it.romanization })
        assertTrue(doc.lines.all { it.words.isEmpty() })
    }

    @Test fun nestedTimedSpansKeepUtf16SpacesEntitiesNewlineAndRepeatedWords() {
        val input = ttml("""<p begin="2s" end="5s"><span begin="2s" end="4s"><span begin="2s" end="3s"> 👩‍🎤</span> <span begin="3s" end="4s">é</span></span> &amp; <br/><span begin="4s" end="5s">é </span></p>""")
        val line = TtmlLyricsParser.parse(input)!!.lines.single()
        assertEquals("👩‍🎤 é & \né", line.text)
        assertEquals(3, line.words.size)
        assertEquals(line.text.lastIndexOf("é"), line.words.last().startChar)
        for (word in line.words) assertEquals(word.text, line.text.substring(word.startChar, word.endChar))
    }

    @Test fun malformedMissingTimeUnboundedAndExternalXmlAllFailClosed() {
        val valid = ttml("""<p begin="1.0">风</p>""")
        assertNull(TtmlLyricsParser.parse("not XML"))
        assertNull(TtmlLyricsParser.parse(ttml("<p>无时间</p>")))
        assertNull(TtmlLyricsParser.parse("""<!DOCTYPE tt [<!ENTITY other SYSTEM "file:///nonexistent">]>$valid"""))
        assertNull(TtmlLyricsParser.parse(ttml("<div>".repeat(40) + """<p begin="1.0">风</p>""" + "</div>".repeat(40))))
        assertNull(TtmlLyricsParser.parse(valid + " ".repeat(1_048_576)))
        assertEquals("风", TtmlLyricsParser.parse(valid)!!.lines.single().text)
    }

    private val cast = """<m:agent xml:id="a" type="person"/><m:agent xml:id="b" type="person"/>"""

    @Test fun twoAgentsInOneParagraphOverlapIndependentlyOnlyOnThePlayerSheet() {
        val source = TtmlLyricsParser.parse(ttml("""
            <div m:agent="a"><p begin="0.8s" end="6s">
                <span begin="1s" end="1.7s">云</span><span begin="1.7s" end="4.8s">落</span>
                <span m:agent="#b"><span begin="2.6s" end="3s">风</span><span begin="3s" end="4s">起</span></span>
                <span m:role="x-translation">Clouds fall, wind rises</span><span m:role="x-roman">yún luò fēng qǐ</span>
                <span m:role="x-bg" begin="3.1s" end="5s">回声</span>
                <span m:role="x-translation x-bg" begin="3.1s" end="5s">Echo</span>
            </p></div>""", cast))!!
        val score = PlayerLyricScore(source)
        assertEquals(listOf("云落风起", "回声"), source.lines.map { it.text })
        val rows = score.document.lines
        assertEquals(listOf("云落", "风起", "回声"), rows.map { it.text })
        assertEquals(listOf(false, true, false), rows.map { it.isDuet })
        assertEquals(listOf(false, false, true), rows.map { it.isBackground })
        assertEquals(listOf("Clouds fall, wind rises", null, "Echo"), rows.map { it.translation })
        assertEquals(listOf("yún luò fēng qǐ", null, null), rows.map { it.romanization })
        assertEquals(listOf(1000L, 2600L, 3100L), rows.map { it.timeMs })
        assertEquals(listOf(3800L, 1400L, 1900L), rows.map { it.durationMs })
        for (row in rows) for (word in row.words) assertEquals(word.text, row.text.substring(word.startChar, word.endChar))
        assertSame(score.document, score.document.forPlayerLyrics())
        with(score.timeline) {
            assertEquals(setOf(0), at(2599).activeLineIndices)
            assertEquals(setOf(0, 1), at(2600).activeLineIndices)
            assertEquals(setOf(0, 1, 2), at(3100).activeLineIndices)
            assertEquals(1, at(3100).focusIndex)
            assertEquals(setOf(0, 2), at(4000).activeLineIndices)
            assertEquals(1, at(4000).focusIndex)
            assertEquals(0, at(4000).voiceIndex)
            assertEquals(setOf(2), at(4800).activeLineIndices)
            assertTrue(at(5000).activeLineIndices.isEmpty())
            assertEquals(setOf(0, 1), at(2600).activeLineIndices)
        }
    }

    @Test fun soloOverrideNestedBackingAndUntimedSoloKeepTheirExplicitSide() {
        val doc = TtmlLyricsParser.parse(ttml("""
            <p m:agent="a" begin="6s" end="9s">
                <span m:agent="b" begin="6s" end="7s">听</span><span m:agent="b" begin="7s" end="8.6s">海</span>
                <span m:agent="a"><span m:role="x-bg" begin="7.2s" end="8s">听</span></span>
            </p>
            <p begin="10s" end="12s"><span m:agent="b">明月</span></p>""", cast))!!.forPlayerLyrics()
        assertEquals(listOf("听海", "听", "明月"), doc.lines.map { it.text })
        assertEquals(listOf("b", "a", "b"), doc.lines.map { it.agent })
        assertEquals(listOf(true, false, true), doc.lines.map { it.isDuet })
        assertTrue(doc.lines[1].isBackground)
        assertEquals(LyricTimingSource.LINE_ONLY, doc.lines.last().timingSource)
    }

    @Test fun concurrentAgentsWithoutParagraphOwnerKeepUtf16AndRepeatOrder() {
        val doc = TtmlLyricsParser.parse(ttml("""
            <p><span m:agent="a" begin="1s" end="4s"> 👩‍🎤 </span>
               <span m:agent="b" begin="1s" end="2s">é </span><span m:agent="b" begin="2s" end="3s">é</span>
               <span m:agent="a" begin="5s" end="6s"> 👩‍🎤</span></p>"""))!!.forPlayerLyrics()
        assertEquals(listOf("👩‍🎤", "é é", "👩‍🎤"), doc.lines.map { it.text })
        assertEquals(listOf("a", "b", "a"), doc.lines.map { it.agent })
        assertEquals(listOf(0, 3), doc.lines[1].words.map { it.startChar })
        assertTrue(doc.lines[1].isDuet)
        assertEquals(setOf(0, 1), LyricTimeline(doc).at(1000).activeLineIndices)
    }

    @Test fun ambiguousOrIncompleteCuesKeepTheOriginalParagraphIntact() {
        val doc = TtmlLyricsParser.parse(ttml("""
            <p m:agent="a"><span begin="1s" end="3s">风</span>吹过<span m:agent="b" begin="2s" end="3s">海</span></p>
            <p m:agent="a"><span begin="4s" end="5s">A</span><span m:agent="b" begin="4s" end="6s">&#x0301;啊</span></p>
            <p><span begin="7s" end="8s">谁</span><span m:agent="b" begin="8s" end="9s">呀</span></p>
            <p m:agent="a" begin="10s"><span m:agent="b">上</span><span>下</span></p>
            <p m:agent="a"><span m:agent="b" begin="11s" end="12s">千</span>山</p>""", cast))!!
        assertSame(doc, doc.forPlayerLyrics())
        assertEquals(listOf("风吹过海", "Á啊", "谁呀", "上下", "千山"), doc.lines.map { it.text })
        assertTrue(drawableLyricWords(doc.lines[1]).isEmpty())
    }

    @Test fun annotationSubtreesNeverSingAndTheOnlyTimedBackgroundSurvives() {
        val rows = TtmlLyricsParser.parse(ttml("""
            <p><span m:role="x-bg" m:agent="b"><span begin="2s" end="3s">和</span></span></p>
            <p m:role="x-translation" begin="3s">译词<span m:role="x-bg" begin="3s">和声译词</span></p>
            <p m:agent="a" begin="5s">风<span m:role="x-translation">Wind<span m:role="x-bg" begin="5s">echo</span></span></p>
            <p m:role="x-roman x-bg" begin="6s">fēng</p>""", cast))!!.forPlayerLyrics().lines
        assertEquals(listOf("和", "风"), rows.map { it.text })
        assertTrue(rows.first().isBackground)
        assertTrue(rows.first().isDuet)
        assertEquals("Wind", rows.last().translation)
    }

    @Test fun groupsOrIdListsDoNotOccupyTheSecondSoloPosition() {
        val doc = TtmlLyricsParser.parse(ttml("""
            <p m:agent="a b" begin="1s">一起</p><p m:agent="a" begin="2s">一</p>
            <p m:agent="ab" begin="3s">一同</p><p m:agent="b" begin="4s">二</p>""",
            """<m:agent xml:id="ab" type="group"/><m:agent xml:id="v1000"/>"""))!!
        assertEquals(listOf(false, false, false, true), doc.lines.map { it.isDuet })
        assertEquals("a b", TtmlLyricsParser.singerId(" #a  #b "))
        listOf("", "#", " ", "a/../b", "https://example.invalid/a", "a".repeat(257)).forEach {
            assertNull(TtmlLyricsParser.singerId(it))
        }
    }

    @Test fun innerVoiceOverrideUsesTheTimedParentButNeverDividesASharedCue() {
        val doc = TtmlLyricsParser.parse(ttml("""
            <p m:agent="a"><span begin="1s" end="3s">我</span>
                <span begin="2s" end="4s"> <span m:agent="b">你</span></span></p>
            <p m:agent="a"><span begin="5s" end="6s">他<span m:agent="b">她</span></span>
                <span begin="6s" end="7s" m:agent="b">们</span></p>""", cast))!!
        val rows = doc.forPlayerLyrics().lines
        assertEquals(listOf("我", "你", "他她们"), rows.map { it.text })
        assertEquals(2000L, rows[1].sungStartMs)
        assertTrue(rows[1].isDuet)
        assertSame(doc.lines[1], rows[2])
        assertEquals(listOf("他她", "们"), rows[2].words.map { it.text })
    }

    @Test fun innerNotesAttachOnlyToAnExistingUnambiguousBackingLane() {
        val doc = TtmlLyricsParser.parse(ttml("""
            <p begin="1s" end="3s">风
                <span m:role="x-bg" begin="2s" end="4s">声</span>
                <span m:role="x-translation">Wind<span m:role="x-bg" begin="2s" end="4s">Echo</span></span>
                <span m:role="x-roman">fēng<span m:role="x-bg">shēng</span></span></p>
            <p begin="5s" end="7s">雨<span m:role="x-bg" begin="5s">一</span>
                <span m:role="x-bg" begin="6s">二</span>
                <span m:role="x-translation">Rain<span m:role="x-bg">ambiguous</span></span></p>"""))!!
        assertEquals(listOf("风", "声", "雨", "一", "二"), doc.lines.map { it.text })
        assertEquals(listOf("Wind", "Echo", "Rain", null, null), doc.lines.map { it.translation })
        assertEquals(listOf("fēng", "shēng", null, null, null), doc.lines.map { it.romanization })
    }

    @Test fun prettyPrintedLatinTtmlPreservesSpacesWhileKeepingCjkAdjacent() {
        val latin = TtmlLyricsParser.parse(ttml("""
            <p begin="1s" end="4s">
                <span begin="1s" end="2s">Hello</span>
                <span begin="2s" end="3s">world,</span>
                <span begin="3s" end="4s">yeah</span>
            </p>"""))!!.lines.single()
        assertEquals("Hello world, yeah", latin.text)
        assertEquals(listOf("Hello", "world,", "yeah"), latin.words.map { it.text })
        for (word in latin.words) {
            assertEquals(word.text, latin.text.substring(word.startChar, word.endChar))
        }
    }

    @Test fun earlyOnsetYrcHandlesBothRelativeAndAbsoluteTimestamps() {
        val relative = WordTimedLyricsParser.parse(
            "[200,1500](0,400,0)Hi (400,500,0)you",
            LyricWordTimingFormat.YRC,
        ).single()
        assertEquals(listOf(200L, 600L), relative.words.map { it.timeMs })

        val absolute = WordTimedLyricsParser.parse(
            "[200,1500](200,400,0)Hi (600,500,0)you",
            LyricWordTimingFormat.YRC,
        ).single()
        assertEquals(listOf(200L, 600L), absolute.words.map { it.timeMs })
    }
}
