package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.bindQishuiDirectory
import com.songguomusic.app.ui.screens.playlist.PlaylistPageAccount
import com.songguomusic.app.ui.screens.playlist.qqEntryProblem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicPlaylistRoutingTest {
    @Test fun personalQqDetailRetainsTheAccountThatOpenedIt() {
        val page = PlaylistPageAccount("701", "current")
        assertNull(page.qqEntryProblem(null, null))
        assertNull(page.qqEntryProblem("701", "current"))
        assertTrue(page.qqEntryProblem("702", null) != null)
        assertTrue(page.qqEntryProblem("701", "old") != null)
        assertTrue(PlaylistPageAccount(null).qqEntryProblem("701", "current") != null)
    }

    @Test fun publicRoutingChecksNativeIdsAndRejectsLibraryRowsWithTheSameId() {
        assertTrue(publicPlaylistIdAllowed(MusicSource.QQ, "12345678901"))
        for (id in listOf("", "0", "01", "+1", "歌单", "9223372036854775808")) {
            assertFalse(publicPlaylistIdAllowed(MusicSource.QQ, id))
        }
        val row = PlatformPlaylist(MusicSource.QISHUI, "922337203685477580812", "公开歌单", writable = false,
            platformData = mapOf(QISHUI_PUBLIC_PLAYLIST to "true"))
        assertTrue(row.isPublicPlaylistResult())
        assertTrue(row.copy(id = "playlist-A").isPublicPlaylistResult())
        assertFalse(row.copy(platformData = emptyMap()).isPublicPlaylistResult())
        assertFalse(row.copy(id = "song-library:track:liked").isPublicPlaylistResult())
        assertFalse(row.bindQishuiDirectory("private-generation", "42").isPublicPlaylistResult())
        assertFalse(row.copy(writable = true).isPublicPlaylistResult())
        assertFalse(row.copy(source = MusicSource.LOCAL).isPublicPlaylistResult())

        assertTrue(publicPlaylistIdAllowed(MusicSource.NETEASE, "2230318386"))
        assertFalse(publicPlaylistIdAllowed(MusicSource.NETEASE, "0"))
        assertTrue(
            PlatformPlaylist(
                source = MusicSource.NETEASE,
                id = "2230318386",
                name = "网易公开歌单",
                writable = false,
                platformData = mapOf(NETEASE_PUBLIC_PLAYLIST_KEY to "true"),
            ).isPublicPlaylistResult(),
        )
        assertFalse(
            PlatformPlaylist(
                source = MusicSource.NETEASE,
                id = "2230318386",
                name = "网易公开歌单",
                writable = false,
                platformData = emptyMap(),
            ).isPublicPlaylistResult(),
        )

        assertTrue(publicPlaylistIdAllowed(MusicSource.KUGOU, "6409645"))
        assertFalse(publicPlaylistIdAllowed(MusicSource.KUGOU, "-1"))
        assertTrue(
            PlatformPlaylist(
                source = MusicSource.KUGOU,
                id = "6409645",
                name = "酷狗公开歌单",
                writable = false,
                platformData = mapOf(KUGOU_PUBLIC_PLAYLIST_KEY to "true"),
            ).isPublicPlaylistResult(),
        )
        assertFalse(
            PlatformPlaylist(
                source = MusicSource.KUGOU,
                id = "6409645",
                name = "酷狗公开歌单",
                writable = true,
                platformData = mapOf(KUGOU_PUBLIC_PLAYLIST_KEY to "true"),
            ).isPublicPlaylistResult(),
        )
    }
}
