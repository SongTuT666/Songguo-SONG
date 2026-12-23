package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.PlaylistResumePoint
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.data.prefs.isTrackablePlaylistResumeKey
import com.songguomusic.app.data.prefs.mergePlaylistResumePoints
import com.songguomusic.app.data.prefs.playlistResumePointFrom
import com.songguomusic.app.data.prefs.resolvePlaylistResumeRow
import com.songguomusic.app.data.prefs.songMatchesPlaylistResumeScope
import com.songguomusic.app.data.prefs.updatePlaylistResumePoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistResumeTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        source: MusicSource = MusicSource.NETEASE,
        remoteId: String? = id.toString(),
        platformData: Map<String, String> = emptyMap(),
    ): Song = Song(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        albumId = 1L,
        durationMs = 200_000L,
        path = if (source == MusicSource.LOCAL) "/music/$id.flac" else null,
        dateAddedSec = 0L,
        track = 1,
        source = source,
        remoteId = if (source == MusicSource.LOCAL) null else remoteId,
        platformData = platformData,
    )

    @Test
    fun resolveFindsTrackAfterPlaylistEditsAndRespectsPreferredOccurrence() {
        val target = song(102, "Night Wind")
        val point = playlistResumePointFrom("NETEASE:88", target, index = 2, updatedAt = 1000L)

        // Exact preferred index wins when duplicates exist.
        val withDuplicates = listOf(target, song(101), target, song(103))
        assertEquals(2, resolvePlaylistResumeRow(withDuplicates, point))

        // Inserting/removing earlier tracks still finds the exact track by identity.
        val shifted = listOf(song(201), song(202), song(203), target, song(204))
        assertEquals(3, resolvePlaylistResumeRow(shifted, point))

        // Removing the saved song cleanly hides the resume point (-1) instead of fuzzy title matching.
        val sameTitleOtherSource = listOf(song(102, "Night Wind", source = MusicSource.QQ, remoteId = "102"))
        assertEquals(-1, resolvePlaylistResumeRow(sameTitleOtherSource, point))
    }

    @Test
    fun qqConflictSafeMatchingNeverPicksWrongRow() {
        val original = song(
            id = 42,
            title = "Track A",
            source = MusicSource.QQ,
            remoteId = "003TrackA",
            platformData = mapOf("songid" to "42", "songmid" to "003TrackA"),
        )
        val conflicting = original.copy(platformData = mapOf("songid" to "99", "songmid" to "003TrackA"))
        val partialMidOnly = original.copy(platformData = mapOf("songmid" to "003TrackA"))
        val point = playlistResumePointFrom("QQ:77", original, index = 0)

        assertEquals(-1, resolvePlaylistResumeRow(listOf(conflicting), point))
        assertEquals(1, resolvePlaylistResumeRow(listOf(conflicting, partialMidOnly), point))
    }

    @Test
    fun updateDeduplicatesMovesToFrontAndCapsAtLimit() {
        val first = playlistResumePointFrom("LOCAL:1", song(1, source = MusicSource.LOCAL), 0, updatedAt = 10L)
        val second = playlistResumePointFrom("LOCAL:2", song(2, source = MusicSource.LOCAL), 1, updatedAt = 20L)
        val third = playlistResumePointFrom("LOCAL:3", song(3, source = MusicSource.LOCAL), 2, updatedAt = 30L)
        val updatedFirst = playlistResumePointFrom("LOCAL:1", song(9, source = MusicSource.LOCAL), 4, updatedAt = 40L)

        var list = updatePlaylistResumePoints(emptyList(), first, maxEntries = 2)
        list = updatePlaylistResumePoints(list, second, maxEntries = 2)
        list = updatePlaylistResumePoints(list, third, maxEntries = 2)
        assertEquals(listOf("LOCAL:3", "LOCAL:2"), list.map(PlaylistResumePoint::playlistKey))

        list = updatePlaylistResumePoints(list, updatedFirst, maxEntries = 2)
        assertEquals(listOf("LOCAL:1", "LOCAL:3"), list.map(PlaylistResumePoint::playlistKey))
        assertEquals(4, list.first().songIndex)
    }

    @Test
    fun mergePrefersExplicitResumePointAndFallsBackToRecentSessions() {
        val recentSong = song(501, "Recent Song")
        val explicitSong = song(502, "Explicit Song")
        val recent = listOf(
            RecentSession(
                source = "歌单 A",
                songIds = listOf(500L, 501L),
                index = 1,
                positionMs = 45_000L,
                playedAt = 100L,
                songs = listOf(song(500, "First"), recentSong),
                playlistKey = "NETEASE:10",
            ),
            RecentSession(
                source = "歌单 B",
                songIds = listOf(501L),
                index = 0,
                positionMs = 12_000L,
                playedAt = 90L,
                songs = listOf(recentSong),
                playlistKey = "NETEASE:20",
            ),
        )
        val explicit = listOf(
            playlistResumePointFrom("NETEASE:10", explicitSong, index = 0, updatedAt = 200L),
        )

        val merged = mergePlaylistResumePoints(explicit, recent)
        assertEquals("Explicit Song", merged["NETEASE:10"]?.songTitle)
        assertEquals("Recent Song", merged["NETEASE:20"]?.songTitle)
        assertEquals(0, merged["NETEASE:20"]?.songIndex)
    }

    @Test
    fun visibilityRulesHideWhenOwnsQueueOrSearchingAndExcludeEndlessRadios() {
        val target = song(10, "Starlight")
        val songs = listOf(song(9), target, song(11))
        val point = playlistResumePointFrom("NETEASE:1", target, index = 1)

        assertEquals(1, playlistResumeCandidateRow(songs, point, ownsQueue = false, searchActive = false))
        assertEquals(-1, playlistResumeCandidateRow(songs, point, ownsQueue = true, searchActive = false))
        assertEquals(-1, playlistResumeCandidateRow(songs, point, ownsQueue = false, searchActive = true))
        assertEquals(-1, playlistResumeCandidateRow(songs, null, ownsQueue = false, searchActive = false))

        assertEquals(2, playlistLocatorTargetRow(currentRow = 2, resumeRow = 1, ownsQueue = true, searchActive = false))
        assertEquals(1, playlistLocatorTargetRow(currentRow = 2, resumeRow = 1, ownsQueue = false, searchActive = false))
        assertEquals(2, playlistLocatorTargetRow(currentRow = 2, resumeRow = -1, ownsQueue = false, searchActive = false))
        assertEquals(-1, playlistLocatorTargetRow(currentRow = 2, resumeRow = 1, ownsQueue = false, searchActive = true))

        assertTrue(isTrackablePlaylistResumeKey("LOCAL:1"))
        assertTrue(isTrackablePlaylistResumeKey("NETEASE:123456"))
        assertTrue(isTrackablePlaylistResumeKey("QQ:dir:99"))
        assertFalse(isTrackablePlaylistResumeKey(null))
        assertFalse(isTrackablePlaylistResumeKey("NETEASE:FM"))
        assertFalse(isTrackablePlaylistResumeKey("NETEASE:HEARTBEAT"))
        assertFalse(isTrackablePlaylistResumeKey("QQ:GUESS_LIKE"))
        assertFalse(isTrackablePlaylistResumeKey("KUGOU:BRUSH:scene:1"))
        assertFalse(isTrackablePlaylistResumeKey("BODIAN:MODE:calm"))

        assertTrue(songMatchesPlaylistResumeScope(target, "NETEASE:1"))
        assertFalse(songMatchesPlaylistResumeScope(song(10, source = MusicSource.QQ), "NETEASE:1"))
        assertNotNull(point.songRowKey)
        assertNull(point.qqSongId)
    }
}
