package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.model.LibraryVisit
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.prefs.qishuiPlaylistVisit
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QishuiLibraryCollectionState
import com.songguomusic.app.data.remote.QishuiLibraryKind
import com.songguomusic.app.data.remote.bindQishuiDirectory
import com.songguomusic.app.data.remote.qishuiDetailSnapshot
import com.songguomusic.app.data.remote.qishuiLibraryKind
import com.songguomusic.app.data.remote.qishuiTrackListNote
import com.songguomusic.app.data.remote.readQishuiLibraryCollection
import com.songguomusic.app.data.remote.readQishuiPlaylists
import com.songguomusic.app.ui.screens.playlist.PlaylistPageAccount
import com.songguomusic.app.ui.screens.playlist.qishuiDetailCountLabel
import com.songguomusic.app.ui.screens.playlist.qishuiEntryProblem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiLibraryDirectoryTest {
    private val source = MusicSource.QISHUI
    private val active = PlatformSession(source, loggedIn = true, writeReady = true, userId = "101", credentialGeneration = "login-A")
    private val synced = MetadataRefreshState(updatedAtMs = 100L)

    private fun models(
        session: PlatformSession? = active,
        directory: List<PlatformPlaylist> = emptyList(),
        collection: QishuiLibraryCollectionState? = null,
    ) = buildUnifiedPlaylistModels(
        0, emptyList(), emptyMap(), null, emptyList(), mapOf(source to session), mapOf(source to directory), collection,
    ).filter { it.source == source }

    private suspend fun directoryRows(items: String) = readQishuiPlaylists(active.userId) {
        Json.parseToJsonElement("""{"playlists":[$items],"has_more":false}""").jsonObject
    }.map { it.bindQishuiDirectory(active.credentialGeneration, active.userId) }

    private suspend fun collectionState(items: String): QishuiLibraryCollectionState {
        val result = readQishuiLibraryCollection(active.userId) {
            Json.parseToJsonElement("""{"media_list":[$items],"has_more":false}""").jsonObject
        }
        return QishuiLibraryCollectionState(active.userId, active.credentialGeneration,
            result.rows.map { it.bindQishuiDirectory(active.credentialGeneration, active.userId) },
            synced.copy(errorMessage = result.warning))
    }

    @Test fun directoryOwnershipAndCountsStayVisibleWhenOnlyMetadataCanBeOpened() = runBlocking {
        val directory = directoryRows("""
            {"id":"11","title":"自建","owner_id":"101","media_count":0},
            {"id":"12","title":"收藏","is_collected":true,"creator":{"id":"202","nickname":"乙"}},
            {"id":"13","title":"待确认"},
            {"id":"14","title":"节选","owner_id":"101","track_count":5,"tracks":[{"id":"a","name":"一"}]}
        """)
        val rows = models(directory = directory)
        assertEquals(listOf("自建", "待确认", "节选"), rows.filter { it.isMineEntry() }.map { it.name })
        assertEquals(listOf("收藏"), rows.filter { it.isCollectedPlaylist() }.map { it.name })
        assertEquals(listOf("0 首 · 我创建的", "收藏自 乙 · 仅同步目录", "归属未确认 · 仅同步目录"), rows.take(3).map { it.rowDescription() })
        assertFalse(rows[2].owned)
        assertTrue(rows.all { it.destination is PlaylistDestination.Platform })
        assertEquals(listOf("0 首", "曲数未提供", "曲数未提供", "已读取 1 / 5 首"), directory.map { it.qishuiDetailCountLabel() })
        assertNull(directory.first().qishuiTrackListNote)
        assertNotNull(directory[2].qishuiTrackListNote)
        assertTrue(rows.last().rowDescription().contains("完整曲目尚未确认"))
        assertFalse(supportsPlaylistCreation(source))
    }

    @Test fun mixedRowsUseTheirNativeCategoriesAndShareTheSamePlaylistDestination() = runBlocking {
        val directory = directoryRows("""{"id":"p","name":"双目录歌单","owner_id":"101"}""")
        val collection = collectionState("""
            {"type":"playlist","id":"p","name":"双目录歌单","track_count":1,"tracks":[{"id":"inside"}]},
            {"type":"album","id":"p","name":"同名"},
            {"type":"artist","id":"p","name":"同名"},
            {"type":"track","id":"liked","name":"曲","album":{"id":"a","name":"署名专辑"},"artists":[{"id":"s","name":"署名歌手"}]}
        """)
        val rows = models(directory = directory, collection = collection)
        val native = rows.single { it.stableKey == "QISHUI:p" }
        assertTrue(native.isMineEntry())
        assertTrue(native.isCollectedPlaylist())
        assertEquals(listOf("inside"), (native.destination as PlaylistDestination.Platform).playlist.qishuiTracks?.map { it.remoteId })
        assertEquals(1, native.songCount)
        val liked = rows.single { it.qishuiKind == QishuiLibraryKind.LIKED_TRACKS }
        assertTrue(liked.isCollectedPlaylist())
        assertEquals(1, liked.songCount)
        assertEquals(setOf(native, liked), rows.filter { it.isCollectedPlaylist() }.toSet())
        assertEquals(setOf(native, liked), rows.filter { it.isMineEntry() }.toSet())
        val albums = rows.filter { it.qishuiKind == QishuiLibraryKind.ALBUM }
        val artists = rows.filter { it.qishuiKind == QishuiLibraryKind.ARTIST }
        assertEquals(listOf("同名", "署名专辑"), albums.map { it.name })
        assertEquals(listOf("同名", "署名歌手"), artists.map { it.name })
        assertTrue(albums.first().rowDescription().contains("收藏专辑"))
        assertTrue(artists.first().rowDescription().contains("收藏歌手"))
        assertTrue(listOf(albums.last(), artists.last()).all { it.rowDescription().contains("来自收藏歌曲") })
        assertTrue((albums + artists).none { it.countsAsPlaylist })
        assertTrue(rows.all { it.destination is PlaylistDestination.Platform })
        assertEquals(rows.size, rows.distinctBy { it.stableKey }.size)
    }

    @Test fun eachSourceAndEachRowMustMatchBothTheSignedInOwnerAndCredentialGeneration() {
        val raw = PlatformPlaylist(source, "11", "目录", trackCount = -1)
        val current = raw.bindQishuiDirectory(active.credentialGeneration, active.userId)
        val collection = QishuiLibraryCollectionState(active.userId, active.credentialGeneration, listOf(current.copy(id = "m")), synced)
        assertEquals(listOf("QISHUI:11", "QISHUI:m"), models(directory = listOf(current), collection = collection).map { it.stableKey })
        for (session in listOf(null, active.copy(loggedIn = false), active.copy(userId = ""), active.copy(userId = "0"),
            active.copy(credentialGeneration = ""), active.copy(userId = "202"), active.copy(credentialGeneration = "next"))) {
            assertTrue(models(session, listOf(current), collection).isEmpty())
        }
        for (invalid in listOf(raw, raw.bindQishuiDirectory(active.credentialGeneration), current.copy(source = MusicSource.QQ),
            raw.bindQishuiDirectory("next", active.userId), raw.bindQishuiDirectory(active.credentialGeneration, "202"))) {
            assertTrue(models(directory = listOf(invalid), collection = collection.copy(rows = listOf(invalid))).isEmpty())
        }
        for (wrongEnvelope in listOf(collection.copy(accountId = "202"), collection.copy(generation = "next"))) {
            assertEquals(listOf("QISHUI:11"), models(directory = listOf(current), collection = wrongEnvelope).map { it.stableKey })
        }
        assertEquals(listOf("QISHUI:m"), models(directory = listOf(raw), collection = collection).map { it.stableKey })
    }

    @Test fun cachedPartialCollectionsAndSuccessfulEmptyCollectionsHaveDifferentContentAndFeedback() = runBlocking {
        val directory = directoryRows("""{"id":"p","name":"已有歌单","owner_id":"101"}""")
        val empty = collectionState("")
        val emptyLiked = models(collection = empty).single { it.isCollectedPlaylist() }
        assertEquals(0, emptyLiked.songCount)
        assertEquals("0 首", (emptyLiked.destination as PlaylistDestination.Platform).playlist.qishuiDetailCountLabel())
        val partial = collectionState("""{"type":"track","id":"t","name":"部分"},{"type":"unknown","id":"x"}""")
        assertNotNull(partial.refresh.errorMessage)
        val partialRows = models(directory = directory, collection = partial)
        val partialLiked = partialRows.single { it.isCollectedPlaylist() }
        assertTrue(partialRows.any { it.name == "已有歌单" })
        assertEquals(-1, partialLiked.songCount)
        assertEquals("已读取 1 首", (partialLiked.destination as PlaylistDestination.Platform).playlist.qishuiDetailCountLabel())
        val warning = qishuiLibraryFeedback(LibraryCategory.COLLECTED, active, synced, partial.refresh.copy(isCached = true), false)
        assertTrue(warning.issue.orEmpty().contains("部分"))
        assertTrue(warning.issue.orEmpty().contains("保留上次同步结果"))
        val cachedEmpty = qishuiLibraryFeedback(LibraryCategory.ALBUMS, active, null, empty.refresh.copy(isCached = true), false)
        assertNull(cachedEmpty.issue)
        assertTrue(cachedEmpty.emptyMessage.contains("上次同步结果"))
    }

    @Test fun missingProfilePendingReadsErrorsAndConfirmedEmptinessRemainDistinct() {
        fun feedback(category: LibraryCategory, directory: MetadataRefreshState?, collection: MetadataRefreshState?, visits: Boolean = false) =
            qishuiLibraryFeedback(category, active, directory, collection, visits)
        assertTrue(qishuiLibraryFeedback(LibraryCategory.CREATED, null, null, null, false).emptyMessage.contains("登录"))
        val missingProfile = active.copy(userId = "")
        fun missingFeedback(directory: MetadataRefreshState?, collection: MetadataRefreshState?) =
            qishuiLibraryFeedback(LibraryCategory.CREATED, missingProfile, directory, collection, false)
        assertTrue(missingFeedback(synced, synced).issue.orEmpty().contains("账号资料"))
        val profileError = "汽水账号资料请求失败（HTTP 503）"
        val collectionError = "汽水收藏未能取得账号资料"
        assertEquals(QishuiLibraryFeedback(profileError, profileError),
            missingFeedback(synced.copy(errorMessage = profileError), synced.copy(errorMessage = collectionError)))
        assertEquals(QishuiLibraryFeedback(collectionError, collectionError),
            missingFeedback(synced.copy(errorMessage = " "), synced.copy(errorMessage = collectionError)))
        assertTrue(feedback(LibraryCategory.CREATED, null, synced).issue.orEmpty().contains("歌单目录尚未同步"))
        val loading = feedback(LibraryCategory.CREATED, MetadataRefreshState(isRefreshing = true), null)
        assertTrue(loading.emptyMessage.contains("正在同步"))
        assertNull(loading.issue)
        val failedDirectory = MetadataRefreshState(errorMessage = "读取失败")
        assertTrue(feedback(LibraryCategory.CREATED, failedDirectory, synced).issue.orEmpty().contains("歌单目录"))
        for (category in listOf(LibraryCategory.ALBUMS, LibraryCategory.ARTISTS)) {
            val empty = feedback(category, failedDirectory, synced)
            assertNull(empty.issue)
            assertTrue(empty.emptyMessage.contains("暂无"))
            assertTrue(feedback(category, synced, MetadataRefreshState(errorMessage = "读取失败")).issue.orEmpty().contains("汽水收藏"))
        }
        assertTrue(feedback(LibraryCategory.RECENT, failedDirectory, synced).emptyMessage.contains("在本应用打开过"))
        assertNotNull(feedback(LibraryCategory.RECENT, failedDirectory, synced).issue)
        assertTrue(feedback(LibraryCategory.RECENT, synced, synced, visits = true).emptyMessage.contains("当前汽水目录"))
    }

    @Test fun recentUsesOnlyAnActualVisitAndAResolvableRowForTheSameAccount() = runBlocking {
        val collection = collectionState("""{"type":"album","id":"a","name":"专辑"},{"type":"artist","id":"b","name":"歌手"}""")
        val rows = models(collection = collection)
        val album = collection.rows.single { it.qishuiLibraryKind == QishuiLibraryKind.ALBUM }
        val artist = collection.rows.single { it.qishuiLibraryKind == QishuiLibraryKind.ARTIST }
        fun visit(row: PlatformPlaylist, time: Long) = requireNotNull(qishuiPlaylistVisit(active, row.id, active.userId, active.credentialGeneration, time))
        val openedAlbum = visit(album, 12L)
        val openedArtist = visit(artist, 18L)
        val visits = listOf(openedAlbum, openedArtist, openedAlbum.copy(visitedAt = 3L), openedArtist.copy(accountId = "202", visitedAt = 40L),
            openedAlbum.copy(key = "QISHUI:no-longer-present", album = CatalogAlbum(source, "missing", "旧专辑")), openedArtist.copy(accountId = ""))
        fun recent(history: List<LibraryVisit>, available: List<UnifiedPlaylistUiModel> = rows) =
            recentLibraryItems(history, available, mapOf(source to active.userId), null)
        assertTrue(recent(emptyList()).isEmpty())
        assertEquals(listOf("歌手", "专辑"), recent(visits).map { it.name })
        assertTrue(recent(visits, emptyList()).isEmpty())
        assertTrue(recent(listOf(openedAlbum.copy(accountId = "202"), openedArtist.copy(accountId = ""))).isEmpty())
        assertTrue(recentLibraryItems(listOf(openedAlbum.copy(accountId = "")), rows, mapOf(source to ""), null).isEmpty())
    }

    @Test fun anOpenDetailTracksNewSongsAndClearsOnlyAfterItsDirectoriesConfirmRemoval() = runBlocking {
        val regular = directoryRows("""{"id":"p","name":"歌单","track_count":1}""")
        val collected = collectionState("""{"type":"playlist","id":"p","name":"歌单","track_count":1,"tracks":[{"id":"t"}]}""")
        val empty = collected.copy(rows = emptyList())
        val header = requireNotNull(qishuiDetailSnapshot("p", active, regular, synced, empty).value)
        assertNotNull(header.first.qishuiTrackListNote)
        assertTrue(header.second.isEmpty())
        val withSongs = requireNotNull(qishuiDetailSnapshot("p", active, regular, synced, collected).value)
        assertNull(withSongs.first.qishuiTrackListNote)
        assertEquals(listOf("t"), withSongs.second.map { it.remoteId })
        assertNull(qishuiDetailSnapshot("p", active, emptyList(), synced, collected).confirmedAbsentGeneration)
        val uncertain = listOf(MetadataRefreshState(), synced.copy(isRefreshing = true), synced.copy(isCached = true),
            synced.copy(errorMessage = "读取失败"))
        for (state in uncertain) {
            assertNull(qishuiDetailSnapshot("p", active, emptyList(), state, empty).confirmedAbsentGeneration)
            assertNull(qishuiDetailSnapshot("p", active, emptyList(), synced, empty.copy(refresh = state)).confirmedAbsentGeneration)
        }
        assertNull(qishuiDetailSnapshot("p", active, emptyList(), synced, empty.copy(generation = "old")).confirmedAbsentGeneration)
        assertNull(qishuiDetailSnapshot("p", active, emptyList(), synced, collected.copy(accountId = "other")).value)
        val removed = qishuiDetailSnapshot("p", active, emptyList(), synced, empty)
        assertNull(removed.value)
        assertEquals(active.credentialGeneration, removed.confirmedAbsentGeneration)
        val derivedId = collected.rows.single { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }.id
        assertEquals(active.credentialGeneration, qishuiDetailSnapshot(derivedId, active, emptyList(), null, empty).confirmedAbsentGeneration)
    }

    @Test fun aDelayedVisitRequiresItsOriginalEntryIdentityAndOpeningTime() {
        val openedFor = PlaylistPageAccount(active.userId, active.credentialGeneration)
        assertNull(PlaylistPageAccount(active.userId, active.credentialGeneration).qishuiEntryProblem(openedFor))
        assertNotNull(PlaylistPageAccount("202", active.credentialGeneration).qishuiEntryProblem(openedFor))
        assertNotNull(PlaylistPageAccount(active.userId, "next").qishuiEntryProblem(openedFor))
        assertNotNull(PlaylistPageAccount(null, null).qishuiEntryProblem(openedFor))
        assertNotNull(PlaylistPageAccount("", active.credentialGeneration).qishuiEntryProblem(openedFor))
        fun delayed(session: PlatformSession?, owner: String? = active.userId, generation: String? = active.credentialGeneration, id: String = "p") =
            qishuiPlaylistVisit(session, id, owner, generation, 77L)
        assertEquals(LibraryVisit("QISHUI:p", source, active.userId, 77L), delayed(active))
        for (other in listOf(null, active.copy(loggedIn = false), active.copy(userId = "202"), active.copy(credentialGeneration = "next"))) {
            assertNull(delayed(other))
        }
        assertNull(delayed(active.copy(userId = ""), owner = ""))
        assertNull(delayed(active, owner = null))
        assertNull(delayed(active, generation = null))
        assertNull(delayed(active, id = ""))
    }

    @Test fun genericAlbumAndArtistReadsOnlyReceiveTheirSupportedAccounts() {
        val accounts = mapOf(MusicSource.LOCAL to "local", source to "101", MusicSource.NETEASE to "n", MusicSource.QQ to "q", MusicSource.KUGOU to "")
        assertEquals(mapOf(MusicSource.NETEASE to "n", MusicSource.QQ to "q"), onlineCollectionAccounts(accounts, null))
        assertEquals(mapOf(MusicSource.NETEASE to "n"), onlineCollectionAccounts(accounts, MusicSource.NETEASE))
        assertTrue(onlineCollectionAccounts(accounts, source).isEmpty())
    }
}
