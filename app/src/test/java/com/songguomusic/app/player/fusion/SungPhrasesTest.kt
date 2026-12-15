package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.player.songPhrases

class SungPhrasesTest {
    private val lines = SungPhrases.from(listOf(
        SungPhrases.Line(121.5,124.0,0), SungPhrases.Line(126.0,127.5,1),
        SungPhrases.Line(129.0,null,2), SungPhrases.Line(145.0,null,3)))
    @Test fun timingIsLocalToEachEdgeAndLongBreaksAreNotHeldNotes() {
        val a=lines.align(119.0,40.0,.5) { .88 }
        assertEquals(2.5,a.first!!,1e-8)
        assertEquals(1.0,a.cut(4.0),1e-8)
        assertEquals(.0,a.cut(5.0),1e-8)
        assertEquals(.0,a.cut(18.0),1e-8)
        assertTrue(a.omission(4.0)>.8)
        assertTrue(a.closure(5.0)>.9)
        assertTrue(a.entrance(2.1)>a.entrance(4.5))
        val none=SungPhrases.NONE.align(0.0,20.0,.5) { .9 }
        assertEquals(.0,SectionSearch.lineFit(8.0,17.0,none,none,.8),1e-8)
    }

    @Test fun revisitOnlyASupportedMatchingSequenceOfDifferentLines() {
        val ids=listOf(1,2,3,4,1,2,3,5)
        val t=listOf(1.0,3.0,5.0,7.0,9.05,11.0,13.1,15.0)
        fun events(motif: List<Int>, times: List<Double> = t, volume: Double=.5) =
            SungPhrases.from(times.mapIndexed { i,x -> SungPhrases.Line(x,null,motif[i]) })
                .align(.0,22.0,.5) { volume }
        assertEquals(16,events(ids).lastAnswer(4.90,4))
        assertNull(events(ids).lastAnswer(12.9,4))
        assertNull(events(ids,volume=.0).lastAnswer(4.9,4))
        assertNull(events(List(8){3}).lastAnswer(4.9,4))
        assertNull(events(listOf(1,2,3,4,1,2,4,5)).lastAnswer(4.9,4))
        assertNull(events(ids,t.mapIndexed { i,x -> if (i==5) x+.72 else x }).lastAnswer(4.9,4))
        assertNull(events(ids).lastAnswer(3.94,4))
    }

    @Test fun requireAMeasuredTrailingPhraseAndTimeForItsRelease() {
        val chorus = List(4) { SungPhrases.Line(1.0+it*4.0,null,1) }
        val song = SungPhrases.from(chorus)
        val marks = song.align(.0,20.0,.5) { .62 }
        assertEquals(15.85,checkNotNull(marks.resolution(17.0)),.01)
        assertNull(marks.resolution(14.0))
        assertNull(marks.resolution(21.0))
        assertNull(song.align(.0,20.0,.5) { .0 }.resolution(17.0))
        val next = SungPhrases.from(chorus+SungPhrases.Line(15.0,16.6,9))
        assertNull(next.align(.0,20.0,.5) { .6 }.resolution(17.0))
    }

    @Test fun faintRegularTailStaysProtectedEvenIfTwoRepetitionsLosePresence() {
        val x = SungPhrases.from(List(4) { SungPhrases.Line(2.0+it*3.0,null,1) })
        val quiet = x.align(.0,16.0,.5) { if (it in 2.0..3.2 || it in 7.8..9.0) .61 else .0 }
        assertTrue(quiet.refrainLoss(4.75)>.5)
        assertEquals(.0,quiet.refrainLoss(11.2),.0001)
        assertEquals(.0,quiet.spaces(13.0,2.0),.0001)
        val blank=x.align(.0,16.0,.5) { .0 }
        assertEquals(.0,blank.refrainLoss(4.75),.0001)
    }

    @Test fun titleCanMoveAfterTheWholeFirstSungLine() {
        val a = lines.align(119.0,40.0,.5) { .62 }
        val song = SungPhrases.from(List(7) { SungPhrases.Line(4.0+it*1.3,5.1+it*1.3,it) })
        val b = song.align(0.0,28.0,.5) { .72 }
        assertTrue(b.leadIn(2.0,12.0,a,23.0)>.8)
        assertEquals(.0,b.leadIn(4.3,12.0,a,23.0),.0001)
        assertEquals(.0,b.leadIn(2.0,5.5,a,23.0),.0001)
        assertEquals(.0,b.leadIn(2.0,12.0,b,12.0),.0001)
    }

    @Test fun ignoreCreditsAndArtificialWordDurations() {
        val doc=LyricDocument(listOf(
            LyricLine(0,"作曲 : Composer"),LyricLine(1000,""),
            LyricLine(2900,"One",words=listOf(LyricWord("One",3000,890,0,3))),
            LyricLine(6050,"Two",words=listOf(LyricWord("Two",6500,5000,0,3)),wordTimingsEstimated=true)))
        val a=songPhrases(doc).align(.0,12.0,.51) { .9 }
        assertEquals(3.0,a.first!!,1e-8)
        assertEquals(6.05,a.nextLine(3.6)!!,.001)
        assertEquals(.0,a.cut(10.1),1e-8)
        assertFalse(songPhrases(null).present)
    }

    @Test fun keepTwoReturningFinalLinesButIgnoreRepeatedCriesAndMissingEnds() {
        fun ending(gap: Double=5.0, wordCount: Int=5, timed: Boolean=true, y: Int=2): SungPhrases.Landmarks {
            fun line(t: Double,id: Int) = SungPhrases.Line(t,if(timed) t+3.0 else null,id,
                List(wordCount){ k -> SungPhrases.Word(t+k*.3,k) })
            return SungPhrases.from(listOf(line(0.0,1),line(3.1,2),line(6.2,3),
                line(9.2+gap,1),line(12.3+gap,y))).align(.0,35.0,.5) { .65 }
        }
        assertEquals(1.0,ending().lostReturn(10.0),1e-7)
        assertTrue(ending().lostReturn(17.2) in 0.35..0.65)
        assertEquals(.0,ending().lostReturn(20.1),1e-7)
        assertEquals(.0,ending(gap=.12).lostReturn(8.0),1e-7)
        assertEquals(.0,ending(wordCount=1).lostReturn(10.0),1e-7)
        assertEquals(.0,ending(timed=false).lostReturn(10.0),1e-7)
        assertEquals(.0,ending(y=1).lostReturn(10.0),1e-7)
        assertEquals(.0,ending(y=4).lostReturn(10.0),1e-7)
    }

    @Test fun inletKeepsBeatPhaseAndDoesNotMistakeAPickupForTheFirstLine() {
        fun opening(time: Double,words: Int,lines: Int=2): SungPhrases.Landmarks {
            val rows=listOf(SungPhrases.Line(1.0,1.5,0,listOf(SungPhrases.Word(1.0,77))))+
                List(lines){i ->
                    val at=time+i*4.0
                    SungPhrases.Line(at,at+3.7,1+i,List(words){j->SungPhrases.Word(at+.4*j,245+j)})
                }
            return SungPhrases.from(rows).align(.0,40.0,.5){.66}
        }
        assertEquals(8,opening(10.2,6).openingBars(14.1,4))
        assertEquals(12,opening(10.2,6).openingBars(15.56,4))
        assertNull(opening(10.2,6).openingBars(12.5,4))
        assertNull(opening(10.2,2).openingBars(14.1,4))
        assertNull(opening(10.2,6,1).openingBars(14.1,4))
        assertNull(opening(1.2,7).openingBars(5.0,4))
    }
}
