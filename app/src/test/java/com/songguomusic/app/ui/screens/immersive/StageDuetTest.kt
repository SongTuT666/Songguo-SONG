package com.songguomusic.app.ui.screens.immersive

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.player.VisualHandoff
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class StageDuetTest {
    private val a = Song(1,"a","","",0,190_000,null,0,0)
    private val b = a.copy(id = 2, title = "b")
    private val first = LyricDocument(listOf(LyricLine(170_000,"one","前句",4_000)))
    private val second = LyricDocument(listOf(LyricLine(0,"作曲：xxx"),LyricLine(8_000,"two","后句",3_000)))
    private val mix = VisualHandoff(a.stableKey, b.stableKey, 20_000, 10_000, progress=.48f,
        fromPositionMs=171_000, toPositionMs=9_500, fromWeight=1f, toWeight=.5f)

    @Test fun twoIndependentCuesSurviveTitleHandoffAndPause() = runBlocking {
        val stage = StageDuet(this) { assertEquals(it.stableKey, b.stableKey); second }
        fun tick(value: VisualHandoff?, song: Song = a) =
            stage.sample(value,listOf(a,b),1L,song.stableKey,if (song===a) first else second,100,false)
        assertFalse(tick(mix))
        yield()
        assertFalse(tick(mix))
        assertTrue(tick(mix.copy(progress=.49f)))
        assertTrue(tick(mix.copy(progress=.51f),b))
        assertEquals(171_100,stage.fromMs)
        assertEquals(9_600,stage.toMs)
        assertEquals("one",stage.rows?.from?.text)
        assertEquals("two",stage.rows?.to?.text)
        assertNull(stage.rows?.to?.translation)
        assertTrue(tick(mix.copy(progress=.51f),b))
        assertTrue(tick(mix.copy(progress=.52f,toWeight=0f),b))
        assertFalse(tick(mix.copy(progress=.56f,toWeight=0f),b))
        assertFalse(tick(null,b))
        assertNull(stage.rows)
    }

    @Test fun creditsGapsAndEndedVocalsAreNotOverlappingLyrics() {
        assertNull(stageSungLine(second,4_000))
        assertNull(stageSungLine(null,4_000))
        assertNull(stageSungLine(first,160_000))
        assertNull(stageSungLine(first,175_000))
        assertEquals("two",stageSungLine(second,10_000)?.text)
        assertNull(stageSungLine(LyricDocument(listOf(LyricLine(1000,"last verse"))),25_000))
    }
}
