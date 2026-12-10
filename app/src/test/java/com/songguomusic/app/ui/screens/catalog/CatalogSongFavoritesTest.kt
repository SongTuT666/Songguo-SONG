package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.AccountFavoriteSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogSongFavoritesTest {
    private val track = Song(9001, "Track", "Artist", "Album", 0, 0, null, 0, 0,
        source = MusicSource.NETEASE, remoteId = "42")

    @Test fun neteaseRowsUseTheProviderIdAndDistinguishUnknownFromUnliked() {
        val rows = mapOf(42L to true, 17L to false, 9001L to false)
        val favorites = CatalogSongFavorites(MusicSource.NETEASE, "owner", neteaseLookup = { id, owner ->
            rows[id].takeIf { owner == "owner" }
        })
        assertEquals(true, favorites.lookup(track))
        assertEquals(false, favorites.lookup(track.copy(remoteId = "17")))
        assertNull(favorites.lookup(track.copy(remoteId = "73")))
        assertNull(favorites.lookup(track.copy(remoteId = "invalid")))
        assertEquals(false, favorites.lookup(track.copy(remoteId = null)))
        assertNull(favorites.lookup(track.copy(remoteId = "0")))
        assertNull(favorites.lookup(track.copy(source = MusicSource.KUGOU)))
        assertNull(favorites.copy(owner = null).lookup(track))
    }

    @Test fun qqRowsOnlyUseTheDisplayedAccountsConfirmedProviderIdentity() {
        val qq = track.copy(source = MusicSource.QQ, remoteId = "003TrackA", platformData = mapOf("songid" to "42"))
        val other = qq.copy(platformData = mapOf("songid" to "73"))
        val snapshot = AccountFavoriteSnapshot("owner", FavoriteSnapshot(mapOf("QQ:42|003TrackA" to true, "QQ:73|003TrackA" to false)))
        val favorites = CatalogSongFavorites(MusicSource.QQ, "owner", platform = snapshot)
        assertEquals(true, favorites.lookup(qq))
        assertEquals(false, favorites.lookup(other))
        assertNull(favorites.lookup(qq.copy(platformData = emptyMap())))
        assertNull(favorites.lookup(qq.copy(id = 42L, remoteId = null, platformData = emptyMap())))
        assertNull(favorites.copy(owner = "next-owner").lookup(qq))
        assertNull(favorites.copy(owner = null).lookup(qq))
        assertNull(favorites.lookup(track))
    }
}
