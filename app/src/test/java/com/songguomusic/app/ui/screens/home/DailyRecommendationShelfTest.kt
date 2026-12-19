package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRecommendationShelfTest {
    private val daily = NeteaseRecommendationCollection.DAILY
    private val radar = NeteaseRecommendationCollection.RADAR

    @Test fun headerKeepsTheVisibleListWhenTheShelfTakesInputAndOnlyGraduallyReturns() {
        assertEquals(1f, dailyHeaderListWeight(0f, 1f), 0f)
        val firstFrame = dailyHeaderListWeight(.01f, .96f)
        assertTrue(firstFrame in .98f..1f)
        assertEquals(.75f, dailyHeaderListWeight(.20f, .60f), .0001f)
        assertEquals(0f, dailyHeaderListWeight(1f, 0f), 0f)
    }

    @Test fun headerBlendIsSymmetricAndNeverAddsBlackBetweenUnequalFades() {
        for (step in 0..100) {
            val enter = step / 100f
            val exit = (1f - enter * 1.375f).coerceAtLeast(0f)
            val list = dailyHeaderListWeight(exit, enter)
            val shelf = dailyHeaderListWeight(enter, exit)
            assertTrue(list in 0f..1f)
            assertEquals(1f, list + shelf, .0001f)
        }
        assertEquals(.5f, dailyHeaderListWeight(0f, 0f), 0f)
    }

    @Test fun shelfIsOnlyForTheFiveDailyCards() {
        val cards = setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU,
            MusicSource.QISHUI, MusicSource.BODIAN)
        for (source in MusicSource.entries) {
            assertEquals(source.name, source in cards, supportsDailyShelf(source, daily))
            assertFalse(source.name, supportsDailyShelf(source, radar))
        }
    }

    @Test fun shelfAndListKeepTheExistingSourceAndCollectionIdentity() {
        assertEquals("recommendation:NETEASE:DAILY", recommendationPlayerScope(MusicSource.NETEASE, daily))
        assertEquals("recommendation:NETEASE:RADAR", recommendationPlayerScope(MusicSource.NETEASE, radar))
        for (source in listOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
            assertEquals("recommendation:${source.name}", recommendationPlayerScope(source, daily))
        }
    }

    @Test fun staleRightsHintsDoNotDisableLiveQqAndQishuiResolution() {
        val song = Song(9, "推荐曲目", "歌手", "专辑", 1, 180_000, null, 0, 2, MusicSource.NETEASE,
            remoteId = "9", platformData = mapOf("unplayable_reason" to "暂无权益"))
        assertEquals("暂无权益", song.dailyUnavailableReason())
        assertNull(song.copy(source = MusicSource.QQ).dailyUnavailableReason())
        assertNull(song.copy(source = MusicSource.QISHUI).dailyUnavailableReason())
    }

    @Test fun refreshedShelfFollowsTheInspectedRecordAndBoundsMissingOrUnselectedPositions() {
        val first = Song(1, "第一首", "歌手", "专辑", 1, 180_000, null, 0, 1, MusicSource.QQ, remoteId = "1")
        val second = first.copy(id = 2, remoteId = "2", track = 2)
        val reordered = listOf(second, first)
        assertEquals(1f, restoredDailyShelfPosition(reordered, 0f, first.stableKey), 0f)
        assertEquals(0f, restoredDailyShelfPosition(reordered, .83f, second.stableKey), 0f)
        assertEquals(.3f, restoredDailyShelfPosition(reordered, .3f, null), 0f)
        assertEquals(0f, restoredDailyShelfPosition(listOf(second), 1f, first.stableKey), 0f)
        assertEquals(0f, restoredDailyShelfPosition(emptyList(), 1f, first.stableKey), 0f)
    }

    @Test fun pausedCdCaseRetainsIntermediateClosingProgressWhileExtractedAndClosesBeforeReturn() {
        assertEquals(1f, dailyCdRackItemOpening(opening = 1f, extraction = 1f), 1e-4f)
        assertEquals(0.62f, dailyCdRackItemOpening(opening = 0.62f, extraction = 1f), 1e-4f)
        assertEquals(0.18f, dailyCdRackItemOpening(opening = 0.18f, extraction = 1f), 1e-4f)
        assertEquals(0f, dailyCdRackItemOpening(opening = 0f, extraction = 1f), 1e-4f)
        assertTrue(dailyCdRackItemOpening(opening = 0.8f, extraction = 0.95f) in 0.1f..0.79f)
        assertEquals(0f, dailyCdRackItemOpening(opening = 1f, extraction = 0.9f), 1e-4f)
        assertEquals(0f, dailyCdRackItemOpening(opening = 1f, extraction = 0f), 1e-4f)
    }

    @Test fun cdRackEntranceStaggersMonotonicallyOutwardAndSettlesCleanly() {
        assertEquals(0f, dailyCdRackEntranceProgress(0f, 0), 1e-4f)
        assertEquals(0f, dailyCdRackEntranceProgress(0f, 5), 1e-4f)
        assertEquals(1f, dailyCdRackEntranceProgress(1f, 0), 1e-4f)
        assertEquals(1f, dailyCdRackEntranceProgress(1f, 10), 1e-4f)
        assertEquals(1f, dailyCdRackEntranceProgress(1.03f, 2), 1e-4f)
        val heroMid = dailyCdRackEntranceProgress(0.32f, 0)
        val nearMid = dailyCdRackEntranceProgress(0.32f, 2)
        val farMid = dailyCdRackEntranceProgress(0.32f, 6)
        assertTrue("hero should lead near neighbor: $heroMid vs $nearMid", heroMid > nearMid)
        assertTrue("near neighbor should lead far neighbor: $nearMid vs $farMid", nearMid > farMid)
        // Right-slide distance keeps the hero safely inside the viewport (< 84% width) so GL never culls it.
        val slide = dailyCdRackRightSlideDistance(viewportWidth = 1312f, heroRestX = 396f)
        assertTrue("hero slide should be substantial: $slide", slide in 500f..600f)
        assertTrue("hero start stays inside 84% width", 396f + slide <= 1312f * 0.84f + 0.5f)
        val rightEdgeSlide = dailyCdRackRightSlideDistance(viewportWidth = 1312f, heroRestX = 1120f)
        assertEquals(0f, rightEdgeSlide, 1e-4f)
        assertEquals(0f, dailyShelfChromeStageProgress(0f, 0), 1e-4f)
        assertEquals(1f, dailyShelfChromeStageProgress(1f, 2), 1e-4f)
        assertTrue(dailyShelfChromeStageProgress(0.35f, 0) > dailyShelfChromeStageProgress(0.35f, 2))
    }
}
