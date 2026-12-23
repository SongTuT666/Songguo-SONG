package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.remote.NeteaseCommentUser
import com.songguomusic.app.data.remote.NeteaseSongComment
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRecommendationShelfTest {
    private val daily = NeteaseRecommendationCollection.DAILY
    private val radar = NeteaseRecommendationCollection.RADAR

    @Test fun paperVerseIgnoresCreditsAndChoosesTheFocusedSongAtThePlaybackClock() {
        val score = requireNotNull(PaperLyrics.from(LyricDocument(listOf(
            LyricLine(0, "作词：词作者"), LyricLine(120, " "),
            LyricLine(230, "指挥家 : 演职人员"), LyricLine(300, "Conductor: Orchestra"),
            LyricLine(1000, "first", translation = "第一句"),
            LyricLine(1300, "backing", isBackground = true), LyricLine(3000, "second"),
        ))))
        assertEquals(2, score.lines.size)
        assertEquals(0, score.indexAt(0L))
        assertEquals(0, score.indexAt(2999L))
        assertEquals(1, score.indexAt(3000L))
        assertEquals("第一句", score.lines[score.indexAt(1200L)].translation)
    }

    @Test fun paperVerseKeepsSilenceWhenThereAreNoLeadPhrases() {
        assertNull(PaperLyrics.from(LyricDocument(emptyList())))
        assertNull(PaperLyrics.from(LyricDocument(listOf(LyricLine(0, "//"), LyricLine(100, " ")))))
        assertNull(PaperLyrics.from(LyricDocument(listOf(LyricLine(0, "纯音乐，请欣赏")))))
    }

    @Test fun paperLyricScrollTracksWordCursorAndLineProgressWithoutClippingEnds() {
        // Fits on one line -> never scrolls
        assertEquals(
            0f,
            computePaperLyricScrollPx(900f, 1000f, nowMs = 2_000.0, lineStartMs = 1_000L, lineEndMs = 5_000L),
            0.001f,
        )
        // Reduced motion -> never scrolls
        assertEquals(
            0f,
            computePaperLyricScrollPx(1600f, 1000f, nowMs = 3_000.0, lineStartMs = 1_000L, lineEndMs = 5_000L, motionEnabled = false),
            0.001f,
        )
        // Word-timed single-line scroll follows the active syllable around 48% of viewport width
        val spans = listOf(
            PaperLyricWordSpan(timeMs = 1_000L, durationMs = 1_000L, leftPx = 0f, rightPx = 400f),
            PaperLyricWordSpan(timeMs = 2_000L, durationMs = 1_500L, leftPx = 420f, rightPx = 1_100f),
            PaperLyricWordSpan(timeMs = 3_500L, durationMs = 1_500L, leftPx = 1_120f, rightPx = 1_700f),
        )
        // Early word (< 480px) stays pinned at left start
        assertEquals(
            0f,
            computePaperLyricScrollPx(1_700f, 1_000f, nowMs = 1_500.0, lineStartMs = 1_000L, lineEndMs = 5_000L, wordSpans = spans),
            0.001f,
        )
        // Mid-line word advances smoothly toward maxScroll = 700px
        val midScroll = computePaperLyricScrollPx(
            1_700f, 1_000f, nowMs = 2_750.0, lineStartMs = 1_000L, lineEndMs = 5_000L, wordSpans = spans,
        )
        assertTrue("Expected midScroll in 200..400 but was $midScroll", midScroll in 200f..400f)
        // Late word settles cleanly at maxScroll = 700px
        assertEquals(
            700f,
            computePaperLyricScrollPx(1_700f, 1_000f, nowMs = 4_800.0, lineStartMs = 1_000L, lineEndMs = 5_000L, wordSpans = spans),
            0.001f,
        )
        // Line-timed / translation scroll holds head (14%), glides monotonically, holds tail (14%)
        assertEquals(
            0f,
            computePaperLyricScrollPx(1_600f, 1_000f, nowMs = 1_500.0, lineStartMs = 1_000L, lineEndMs = 5_000L),
            0.001f,
        )
        val halfPan = computePaperLyricScrollPx(1_600f, 1_000f, nowMs = 3_000.0, lineStartMs = 1_000L, lineEndMs = 5_000L)
        assertEquals(300f, halfPan, 1.5f)
        assertEquals(
            600f,
            computePaperLyricScrollPx(1_600f, 1_000f, nowMs = 4_600.0, lineStartMs = 1_000L, lineEndMs = 5_000L),
            0.001f,
        )
        // Unknown end timestamp still scrolls smoothly without NaN or overshoot
        val openEnd = computePaperLyricScrollPx(1_600f, 1_000f, nowMs = 4_000.0, lineStartMs = 1_000L, lineEndMs = null)
        assertTrue(openEnd in 1f..600f)
    }

    @Test fun paperBackgroundUsesTheActualFractionOnBothSidesOfTheSelectionThreshold() {
        for (step in (0..128) + (128 downTo 0)) {
            val t = step / 128f
            val sample = dailyPaperSpan(14f + t, 32)
            assertEquals(14f + t, sample.left + sample.fraction, .00001f)
            assertEquals(sample.left + 1, sample.right)
        }
        assertEquals(DailyPaperSpan(14, 15, .5f), dailyPaperSpan(14.5f, 32))
        assertEquals(DailyPaperSpan(15, 16, 0f), dailyPaperSpan(15f, 32))
    }

    @Test fun backgroundStaysBoundedAtTheEndsAndOnSingleSongShelves() {
        assertEquals(DailyPaperSpan(0, 1, 0f), dailyPaperSpan(-.1f, 32))
        assertEquals(DailyPaperSpan(31, 31, 0f), dailyPaperSpan(31.1f, 32))
        assertEquals(DailyPaperSpan(0, 0, 0f), dailyPaperSpan(.7f, 1))
        assertEquals(DailyPaperSpan(0, 0, 0f), dailyPaperSpan(Float.NaN, 0))
    }

    @Test fun artworkOpacityStaysConstantThroughTheWholeSwipe() {
        for (step in 0..100) {
            val t = step / 100f
            val top = DailyPaperInk * t
            val bottom = dailyPaperFirstAlpha(t) * (1f - top)
            assertEquals(.42f, bottom + top, .00001f)
            assertEquals(.42f * (1f - t), bottom, .00001f)
            assertEquals(dailyPaperFirstAlpha(1f - t) * (1f - .42f * (1f - t)), top, .00001f)
        }
    }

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

    @Test fun entryUsesTheMiniPlayerTrackButOnlyThePlayingCardShowsLyrics() {
        val first = Song(1, "同名", "歌手", "专辑", 1, 180_000, null, 0, 1, MusicSource.NETEASE, remoteId = "1")
        val current = first.copy(id = 2, remoteId = "2", track = 2)
        val songs = listOf(first, current)
        assertEquals(1f, initialDailyShelfPosition(songs, current.copy(title = "播放版本")), 0f)
        assertEquals(1f, initialDailyShelfPosition(songs, current), 0f)
        assertEquals(0f, initialDailyShelfPosition(songs, current.copy(source = MusicSource.QQ)), 0f)
        assertEquals(0f, initialDailyShelfPosition(songs, current.copy(remoteId = "3")), 0f)
        assertEquals(0f, initialDailyShelfPosition(songs, null), 0f)
        assertEquals(0f, initialDailyShelfPosition(emptyList(), current), 0f)
        assertNull(paperLyricKey(current, current, false))
        assertNull(paperLyricKey(first, current, true))
        assertNull(paperLyricKey(first, null, false))
        assertEquals(current.stableKey, paperLyricKey(current, current, true))
    }

    private fun comment(text: String, likes: Long = 0) = NeteaseSongComment(
        1, text, NeteaseCommentUser(1, "听众", ""), likes, false, 0,
    )

    @Test fun hotFeedUsesRealTextAndAvoidsAnImmediateRepeat() {
        val pool = PaperCommentPool(listOf(comment("  清风\n拂面 "), comment("晚霞"), comment("晚霞"),
            comment("[图片]"), comment("  "), comment("https://example.org")), hotFeed = true)
        val pair = setOf(PaperComment("清风 拂面", "听众"), PaperComment("晚霞", "听众"))
        repeat(12) { assertEquals(pair, setOf(pool.draw(), pool.draw())) }
    }

    @Test fun ordinaryFeedRequiresLikesAndUsesOnlyItsMostLikedComments() {
        assertNull(PaperCommentPool(listOf(comment("最新")), hotFeed = false).draw())
        val pool = PaperCommentPool((0L..12L).map { comment("评论$it", it) }, hotFeed = false)
        repeat(16) { assertTrue(requireNotNull(pool.draw()).text.removePrefix("评论").toInt() in 5..12) }
    }

    @Test fun singleShortCommentBeatsTruncationAndEmptyFeedStaysEmpty() {
        val pool = PaperCommentPool(listOf(comment("长".repeat(200)), comment("短评")), true)
        assertEquals("短评", pool.draw()?.text)
        assertEquals("长".repeat(200), pool.draw()?.text)
        assertEquals("短评", pool.draw()?.text)
        assertNull(PaperCommentPool(emptyList(), true).draw())
    }

    @Test fun cachedCommentsAreBoundToOwnerSourceTrackAndTime() {
        val key = PaperCommentKey(MusicSource.NETEASE, "A", "1")
        val cache = PaperCommentCache(lifetimeMs = 1000)
        val pool = PaperCommentPool(listOf(comment("第一条"), comment("第二条")), true)
        cache.put(key, 100, pool)
        assertNull(cache.read(key.copy(owner = "B"), 101))
        assertNull(cache.read(key.copy(source = MusicSource.QQ), 101))
        assertNull(cache.read(key.copy(track = "2"), 101))
        assertEquals(pool, cache.read(key, 1099))
        assertNull(cache.read(key, 1100))
    }

    @Test fun commentCanJoinTheLandingButDoesNotConsumeQuotesMidJump() {
        assertTrue(dailyPaperCommentEntering(2f, 2, 0, false, false))
        assertFalse(dailyPaperCommentEntering(4.01f, 4, 7, false, true))
        assertFalse(dailyPaperCommentEntering(6.54f, 7, 7, false, true))
        assertTrue(dailyPaperCommentEntering(6.76f, 7, 7, false, true))
        assertTrue(dailyPaperCommentEntering(7.21f, 7, 7, false, true))
        assertFalse(dailyPaperCommentEntering(7.02f, 7, 7, true, false))
    }

    @Test fun successiveDoubleTapsCanRemoveAndRestoreTheSameFavoriteWithoutOpening() = runBlocking {
        val gate = DailyPaperTaps(this, 30f)
        val states = mutableListOf<Boolean>()
        var favorite = true
        repeat(4) {
            gate.down(Offset.Zero)
            gate.tap("track", Offset.Zero, { error("single tap escaped") }) {
                favorite = !favorite
                states += favorite
            }
        }
        assertEquals(listOf(false, true), states)
    }

    @Test fun doubleTapHeartsOnlyTheSamePaperAndCancelsItsSingleTap() = runBlocking {
        val actions = mutableListOf<String>()
        val gate = DailyPaperTaps(this, 30f)
        fun tap(key: String, point: Offset) {
            gate.down(point)
            gate.tap(key, point, { actions += "open $key" }, { actions += "heart $key" })
        }
        tap("1", Offset.Zero)
        tap("1", Offset(8f, 8f))
        assertEquals(listOf("heart 1"), actions)
        tap("2", Offset.Zero)
        tap("3", Offset.Zero)
        tap("3", Offset(80f, 0f))
        gate.clear() // play button, drag or exit
        tap("4", Offset.Zero)
        delay(290)
        assertEquals(listOf("heart 1", "open 4"), actions)
    }

    @Test fun newShelfRecognizesQqAliasesAndRejectsContradictoryTrackIds() {
        val song = Song(2, "标题", "歌手", "专辑", 1, 180_000, null, 0, 2, MusicSource.QQ,
            remoteId = "trackMid", platformData = mapOf("songid" to "2"))
        val songs = listOf(song.copy(id = 1, remoteId = "1", platformData = emptyMap()), song)
        val playing = song.copy(remoteId = "2", platformData = emptyMap())
        assertEquals(1f, initialDailyShelfPosition(songs, playing), 0f)
        assertEquals(playing.stableKey, paperLyricKey(song, playing, true))
        assertEquals(0f, initialDailyShelfPosition(songs, playing.copy(platformData = mapOf("mid" to "otherMid"))), 0f)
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

    @Test fun cdEntranceIncludesAllOfTheStaggerInTheVisibilityLimit() {
        for (width in listOf(320f, 1080f, 1312f, 1440f)) {
            for (slot in 0..15) {
                for (center in listOf(.15f, .50f, .69f, .83f, .93f)) {
                    val rest = center * width
                    val trail = minOf(slot, 10) * 18f * 4f
                    val total = dailyCdRackRightSlideDistance(width, rest, trail)
                    assertTrue(total >= 0f)
                    assertTrue(rest + total <= maxOf(rest, width * .84f) + .01f)
                }
            }
        }
    }

    @Test fun unchangedExtractedCdSceneAfterParkAndNewLeaseReceivesAcceptedRevision() {
        val tracker = DailyCdSceneLeaseTracker()
        tracker.resetWebView()
        tracker.beginUiLease()
        tracker.onSceneSubmitted(changed = true)
        assertTrue(tracker.ensureRevisionForFrame())
        val firstLeaseRev = tracker.revision
        tracker.markSent(firstLeaseRev)
        assertTrue(tracker.shouldAcceptPresented(firstLeaseRev, tracker.uiEpoch))
        tracker.markPresented(firstLeaseRev, tracker.uiEpoch)

        // User extracts a CD, swipes up to song list (park), then returns (new lease, identical scene).
        tracker.parkForReuse()
        tracker.beginUiLease()
        val returnEpoch = tracker.uiEpoch
        val returnBoundary = tracker.leaseStartRevision

        // Before the new lease submits its scene, no frame may be submitted or retained-presented.
        assertFalse(tracker.ensureRevisionForFrame())
        assertFalse(tracker.canPresentRetained(firstLeaseRev, hasInFlightSubmissions = false))

        // Returning with an extracted CD skips spatial entrance, so the submitted scene matches previousInput.
        tracker.onSceneSubmitted(changed = false)
        assertTrue(tracker.ensureRevisionForFrame())
        val returnRev = tracker.revision
        assertTrue("return revision $returnRev must exceed boundary $returnBoundary", returnRev > returnBoundary)
        tracker.markSent(returnRev)

        // Stale frames from before the lease boundary must still be rejected.
        assertFalse(tracker.shouldAcceptPresented(firstLeaseRev, returnEpoch))
        assertFalse(tracker.shouldAcceptPresented(returnBoundary, returnEpoch))
        // The new lease's frame must be accepted and mark the epoch presented.
        assertTrue(tracker.shouldAcceptPresented(returnRev, returnEpoch))
        tracker.markPresented(returnRev, returnEpoch)
        assertEquals(returnEpoch, tracker.presentedUiEpoch)
        assertEquals(returnRev, tracker.lastPresentedRevision)
    }

    @Test fun retainedPresentationFastPathAndFollowUpResumeStaySynchronized() {
        val tracker = DailyCdSceneLeaseTracker()
        tracker.resetWebView()
        tracker.beginUiLease()
        tracker.onSceneSubmitted(changed = true)
        tracker.ensureRevisionForFrame()
        val rev1 = tracker.revision
        tracker.markSent(rev1)
        tracker.markPresented(rev1, tracker.uiEpoch)

        // Second round-trip: retained scene matches rev1 and has no in-flight submissions.
        tracker.parkForReuse()
        tracker.beginUiLease()
        val epoch2 = tracker.uiEpoch
        tracker.onSceneSubmitted(changed = false)
        assertTrue(tracker.canPresentRetained(rev1, hasInFlightSubmissions = false))
        assertFalse(tracker.canPresentRetained(rev1, hasInFlightSubmissions = true))
        tracker.markRetainedPresented()
        assertEquals(epoch2, tracker.presentedUiEpoch)
        assertFalse(tracker.canPresentRetained(rev1, hasInFlightSubmissions = false))

        // Follow-up resume frame still advances revision cleanly and updates lastPresentedRevision.
        assertTrue(tracker.ensureRevisionForFrame())
        val rev2 = tracker.revision
        assertTrue(rev2 > tracker.leaseStartRevision)
        tracker.markSent(rev2)
        assertTrue(tracker.shouldAcceptPresented(rev2, epoch2))
        tracker.markPresented(rev2, epoch2)
        assertEquals(rev2, tracker.lastSentRevision)
        assertEquals(rev2, tracker.lastPresentedRevision)
    }

    @Test fun visibilityResizeAndWebViewRecoveryRepaintSubmittedSceneWithoutNewSubmit() {
        val tracker = DailyCdSceneLeaseTracker()
        tracker.resetWebView()
        tracker.beginUiLease()
        tracker.onSceneSubmitted(changed = true)
        tracker.ensureRevisionForFrame()
        val initialRev = tracker.revision
        tracker.markSent(initialRev)
        tracker.markPresented(initialRev, tracker.uiEpoch)

        // Background/foreground or resize invalidates retained presentation without a new submitScene().
        tracker.invalidateRetainedPresentation()
        assertTrue(tracker.sceneSubmittedForLease)
        assertFalse(tracker.shouldAcceptPresented(initialRev, tracker.uiEpoch))
        assertTrue(tracker.ensureRevisionForFrame())
        val repaintedRev = tracker.revision
        assertTrue(repaintedRev > tracker.leaseStartRevision)
        tracker.markSent(repaintedRev)
        assertTrue(tracker.shouldAcceptPresented(repaintedRev, tracker.uiEpoch))
        tracker.markPresented(repaintedRev, tracker.uiEpoch)

        // Render-process recovery resets WebView revisions while keeping the active lease's scene.
        tracker.resetWebView()
        assertTrue(tracker.sceneSubmittedForLease)
        assertTrue(tracker.ensureRevisionForFrame())
        val recoveredRev = tracker.revision
        assertTrue(recoveredRev > tracker.leaseStartRevision)
        tracker.markSent(recoveredRev)
        assertTrue(tracker.shouldAcceptPresented(recoveredRev, tracker.uiEpoch))
    }

    @Test fun paperAtmosphereKeyAndEvictionSurviveUnchangedRefresh() {
        val original = Song(
            id = 101L,
            title = "Stay Gold",
            artist = "宇多田ヒカル",
            album = "HEART STATION",
            albumId = 10L,
            durationMs = 316_000L,
            path = null,
            dateAddedSec = 0L,
            track = 6,
            source = MusicSource.NETEASE,
            remoteId = "101",
            remoteArtworkUrl = "https://p2.music.126.net/abc123/staygold.jpg?param=300y300",
            platformData = mapOf("netease_quality_checked_at" to "1000"),
        )
        val refreshed = original.copy(
            remoteArtworkUrl = "https://p2.music.126.net/abc123/staygold.jpg?param=600y600",
            platformData = mapOf("netease_quality_checked_at" to "2000"),
        )
        assertEquals(dailyPaperAtmosphereKey(original), dailyPaperAtmosphereKey(refreshed))

        // Eviction drops keys removed from the list first, then the farthest unprotected key.
        val songKeys = List(20) { "art:$it" }
        val cached = (0 until 16).map { "art:$it" }.toSet() + "art:stale"
        val protected = (3..9).map { "art:$it" }.toSet()
        assertEquals("art:stale", dailyPaperEvictionKey(cached, protected, songKeys, currentPosition = 6f, maxEntries = 16))
        val cachedLive = (0 until 17).map { "art:$it" }.toSet()
        assertEquals("art:16", dailyPaperEvictionKey(cachedLive, protected, songKeys, currentPosition = 6f, maxEntries = 16))
        assertNull(dailyPaperEvictionKey(protected, protected, songKeys, currentPosition = 6f, maxEntries = 16))
    }

    @Test fun nativePhotoGlHitTestMatchesFrontmostCardAndInlayPlayKey() {
        val back = DailyPhotoHitInstance(
            key = "back",
            seal = 0f,
            playCenterX = 200f,
            playCenterY = 200f,
            playHitRadius = 40f,
            corners = floatArrayOf(100f, 100f, 300f, 100f, 300f, 400f, 100f, 400f),
        )
        val front = DailyPhotoHitInstance(
            key = "front",
            seal = 1f,
            playCenterX = 360f,
            playCenterY = 380f,
            playHitRadius = 44f,
            corners = floatArrayOf(200f, 120f, 420f, 120f, 420f, 440f, 200f, 440f),
        )
        val instances = listOf(back, front)
        assertEquals("@inlay:front", pickDailyPhotoHitInstance(instances, 365f, 382f))
        assertEquals("front", pickDailyPhotoHitInstance(instances, 250f, 250f))
        assertEquals("back", pickDailyPhotoHitInstance(instances, 140f, 250f))
        assertNull(pickDailyPhotoHitInstance(instances, 20f, 20f))
    }

    @Test fun lyricsPosterMainFontScalesDownGracefullyWithLineCount() {
        val short = listOf(LyricLine(0, "一二三四五"))
        val medium = List(4) { LyricLine(it * 1000L, "这是一句中等长度的中文歌词示例") }
        val long = List(8) { LyricLine(it * 1000L, "这是一句相对较长的歌词内容用来验证多行自适应字号") }
        val s = com.songguomusic.app.lyrics.resolvePosterMainFontPx(short)
        val m = com.songguomusic.app.lyrics.resolvePosterMainFontPx(medium)
        val l = com.songguomusic.app.lyrics.resolvePosterMainFontPx(long)
        assertTrue("short ($s) > medium ($m) > long ($l)", s > m && m > l)
    }

    @Test fun lyricsPosterStylesCoverThreeGalleryTemplatesWithPhotoPaperFirst() {
        val styles = com.songguomusic.app.lyrics.LyricPosterStyle.entries
        assertEquals(3, styles.size)
        assertEquals(3, styles.map { it.id }.toSet().size)
        assertEquals(
            listOf("相纸歌片", "黑胶唱片", "极简画报"),
            styles.map { it.label },
        )
        assertEquals(
            com.songguomusic.app.lyrics.LyricPosterStyle.PHOTO_PAPER,
            com.songguomusic.app.lyrics.LyricPosterRenderOptions(
                song = null,
                lines = emptyList(),
            ).style,
        )
    }

    @Test fun lyricsPosterMeshColorClampsExtremesWhilePreservingHue() {
        val clampedWhite = com.songguomusic.app.lyrics.tunePosterMeshColorRgb(
            r = 255, g = 255, b = 255, minLuma = 0.24f, maxLuma = 0.44f,
        )
        val wR = (clampedWhite ushr 16) and 0xFF
        val wG = (clampedWhite ushr 8) and 0xFF
        val wB = clampedWhite and 0xFF
        assertTrue("white should be toned down below 0.46 luma: ($wR,$wG,$wB)", wR in 105..120 && wG in 105..120 && wB in 105..120)

        val clampedBlack = com.songguomusic.app.lyrics.tunePosterMeshColorRgb(
            r = 0, g = 0, b = 0, minLuma = 0.24f, maxLuma = 0.44f,
        )
        val bR = (clampedBlack ushr 16) and 0xFF
        val bG = (clampedBlack ushr 8) and 0xFF
        val bB = clampedBlack and 0xFF
        assertTrue("black should be lifted near 0.24 luma: ($bR,$bG,$bB)", bR in 55..68 && bG in 55..68 && bB in 55..68)

        val vividBlue = com.songguomusic.app.lyrics.tunePosterMeshColorRgb(
            r = 40, g = 120, b = 220, minLuma = 0.24f, maxLuma = 0.44f,
        )
        val vR = (vividBlue ushr 16) and 0xFF
        val vG = (vividBlue ushr 8) and 0xFF
        val vB = vividBlue and 0xFF
        assertTrue("blue hue dominance preserved: ($vR,$vG,$vB)", vB > vG && vG > vR && vB - vR >= 100)
    }
}
