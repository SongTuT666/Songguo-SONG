package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiLibraryReadTest {
    private fun response(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test fun accountRequestPreservesOpaqueCursorAndUsesOnlyDirectoryParameters() {
        val url = qishuiAccountUrl("/luna/pc/user/playlist", mapOf("user_id" to "account", "cursor" to "p+/=& next", "count" to "50"))
        assertEquals("https", url.scheme)
        assertEquals("api.qishui.com", url.host)
        assertEquals("/luna/pc/user/playlist", url.encodedPath)
        assertEquals(setOf("user_id", "cursor", "count"), url.queryParameterNames)
        assertEquals("p+/=& next", url.queryParameter("cursor"))
        assertEquals(emptySet<String>(), qishuiAccountUrl("/luna/pc/me", emptyMap()).queryParameterNames)
    }

    @Test fun directoryIdentityRequiresTheProfilesUserIdAndLegacyProfilesCanStillBeRead() {
        val login = PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = true, credentialGeneration = "g")
        val profile = parseQishuiProfile(response("""{"data":{"me":{"user":{"user_id":"42","nickname":"甲"}}}}"""), "g")
        assertTrue(requireNotNull(profile.applyTo(login)).qishuiDirectoryIdVerified)
        for (body in listOf("""{"data":{"id":"request"}}""", """{"data":{"user":{"sec_uid":"s","open_id":"o"}}}""")) {
            assertThrows(IllegalStateException::class.java) { parseQishuiProfile(response(body), "g") }
        }
        val old = Json.decodeFromString(QishuiProfile.serializer(), """{"generation":"g","userId":"old-open-id","nickname":"甲"}""")
        val restored = requireNotNull(old.applyTo(login))
        assertFalse(restored.qishuiDirectoryIdVerified)
        assertEquals("", restored.userId)
        assertEquals("甲", restored.nickname)
        assertNull(old.applyTo(login.copy(credentialGeneration = "later")))
        val identified = requireNotNull(profile.applyTo(restored))
        assertEquals("42", identified.userId)
        assertTrue(identified.qishuiDirectoryIdVerified)
        assertNull(profile.applyTo(identified.copy(userId = "another-verified-user")))
    }

    @Test fun mixedPagesPreserveTrackIdsCollaboratorsAndSeparateCollectionsFromSongCredits() = runBlocking {
        val cursors = mutableListOf<String>()
        val mixed = readQishuiLibraryCollection("42") { cursor ->
            cursors += cursor
            if (cursor.isEmpty()) response("""{"data":{"media_list":[
                {"media":{"track_wrapper":{"track":{"id":"t","name":"曲","duration_ms":3100,
                 "album":{"id":"a","name":"碟"},"artists":[{"id":"s","name":"乙"},{"id":"other","name":"丙"}]}}}},
                {"type":"track","id":"wrapper-id","media_id":"id-only"}],"has_more":1,"next_cursor":"p+","total":5}}""")
            else response("""{"data":{"media_list":[{"type":"artist","id":"s","name":"乙"},
                {"type":"album","id":"other-album","name":"另一张"},{"type":"playlist","playlist_id":"p","name":"合辑"}],
                "has_more":false,"total_count":5}}""")
        }
        assertEquals(listOf("", "p+"), cursors)
        assertNull(mixed.warning)
        val liked = mixed.rows.single { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }
        val songs = requireNotNull(liked.qishuiTracks)
        assertEquals(listOf("t", "id-only"), songs.map { it.remoteId })
        assertEquals(searchStableId("QISHUI:t"), songs.first().id)
        assertEquals("乙 / 丙", songs.first().artist)
        assertEquals(3100L, songs.first().durationMs)
        assertEquals("曲名暂未获取（id-only）", songs.last().title)
        assertTrue(songs.all { it.source == MusicSource.QISHUI && it.remoteStreamUrl == null })
        val credited = mixed.rows.single { it.name == "碟" }
        assertTrue(credited.qishuiFromLikedTracks)
        assertFalse(credited.qishuiInCollection)
        val collectedArtist = mixed.rows.single { it.name == "乙" }
        assertTrue(collectedArtist.qishuiInCollection)
        assertFalse(collectedArtist.qishuiFromLikedTracks)
        assertEquals(listOf("t"), collectedArtist.qishuiTracks?.map { it.remoteId })
        assertTrue(collectedArtist.qishuiTrackListNote.orEmpty().contains("收藏歌曲"))
        assertEquals(-1, collectedArtist.trackCount)
        assertTrue(mixed.rows.single { it.name == "丙" }.qishuiFromLikedTracks)
        val album = mixed.rows.single { it.name == "另一张" }
        assertTrue(album.qishuiInCollection)
        assertFalse(album.qishuiTrackListAvailable)
        assertEquals(QishuiPlaylistOwnership.COLLECTED, mixed.rows.single { it.id == "p" }.qishuiOwnership)
    }

    @Test fun trackCountAndAnEmbeddedListRetainDifferentLevelsOfEvidence() = runBlocking {
        val rows = readQishuiDirectory("42") { response("""{"playlists":[
            {"id":"unknown","name":"未知"},{"id":"zero","name":"空","track_count":0},
            {"id":"partial","name":"节选","track_count":6,"tracks":[{"id":"t","name":"甲"}]},
            {"id":"bad","name":"无效明细","track_count":0,"tracks":{}},
            {"id":"flag","name":"无效结束标记","track_count":1,"tracks":[{"id":"t"}],"has_more":"?"},
            {"id":"under","name":"曲数过少","track_count":1,"tracks":[{"id":"t"},{"id":"u"}]},
            {"playlist":{"id":"full","name":"两首","track_count":2},"tracks":[{"track_id":"a"},{"track_id":"b"}]}],
            "has_more":false}""") }.rows.associateBy { it.id }
        assertFalse(rows.getValue("unknown").qishuiTrackListAvailable)
        assertEquals(-1, rows.getValue("unknown").trackCount)
        assertNotNull(rows.getValue("unknown").qishuiTrackListNote)
        assertTrue(rows.getValue("zero").qishuiTrackListAvailable)
        assertNull(rows.getValue("zero").qishuiTrackListNote)
        assertEquals(6, rows.getValue("partial").trackCount)
        assertEquals(listOf("t"), rows.getValue("partial").qishuiTracks?.map { it.remoteId })
        assertNotNull(rows.getValue("partial").qishuiTrackListNote)
        assertEquals(-1, rows.getValue("bad").trackCount)
        assertFalse(rows.getValue("bad").qishuiTrackListAvailable)
        assertTrue(rows.getValue("bad").qishuiTrackListNote.orEmpty().contains("格式"))
        assertEquals(listOf("t"), rows.getValue("flag").qishuiTracks?.map { it.remoteId })
        assertNotNull(rows.getValue("flag").qishuiTrackListNote)
        assertEquals(-1, rows.getValue("under").trackCount)
        assertEquals(2, rows.getValue("under").qishuiTracks?.size)
        assertNull(rows.getValue("full").qishuiTrackListNote)
        assertEquals(listOf("a", "b"), rows.getValue("full").qishuiTracks?.map { it.remoteId })
    }

    @Test fun aFailedSecondPageKeepsOldAndConfirmedRowsUntilACompleteReadReplacesThem() = runBlocking {
        val old = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"track","id":"old"}],"has_more":false}""") }
        val partial = readQishuiLibraryCollection("42") { cursor ->
            if (cursor.isEmpty()) response("""{"media_list":[{"track_id":"new"}],"has_more":true,"cursor":"next"}""")
            else error("分页读取失败")
        }
        assertNotNull(partial.warning)
        val liked = partial.retainingPartial(old.rows).single()
        assertEquals(listOf("new", "old"), liked.qishuiTracks?.map { it.remoteId })
        assertEquals(-1, liked.trackCount)
        val empty = readQishuiLibraryCollection("42") { response("""{"media_list":[],"has_more":false,"total":0}""") }
        assertEquals(0, empty.retainingPartial(listOf(liked)).single().trackCount)
        assertNull(empty.warning)
        val unrecognized = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"unknown","id":"wrong"}],"has_more":false}""") }
        assertNotNull(unrecognized.warning)
        assertTrue(unrecognized.rows.isEmpty())
        assertThrows(CancellationException::class.java) {
            runBlocking { readQishuiLibraryCollection("42") { throw CancellationException("switched") } }
        }
        Unit
    }

    @Test fun regularAndCollectedPlaylistsShareIdentityAndKeepBothOwnershipAndKnownTracks() = runBlocking {
        val directory = readQishuiDirectory("42") { response("""{"playlists":[{"id":"p","name":"自建","owner_id":"42"}],"has_more":false}""") }
        val mixed = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"playlist","id":"p","name":"自建",
            "tracks":[{"id":"t","name":"甲"}],"track_count":1}],"has_more":false}""") }
        val bound = mergeQishuiLibraryRows(directory.rows, mixed.rows).single { it.id == "p" }.bindQishuiDirectory("g", "42")
        assertEquals(QishuiPlaylistOwnership.OWNED, bound.qishuiOwnership)
        assertTrue(bound.qishuiInCollection)
        assertEquals(listOf("t"), bound.qishuiTracks?.map { it.remoteId })
        assertTrue(bound.belongsToQishuiLibrary("42", "g"))
        assertFalse(bound.belongsToQishuiLibrary("42", "new-generation"))
        assertFalse(bound.belongsToQishuiLibrary("other-account", "g"))
        assertFalse(bound.belongsToQishuiLibrary(null, null))
        assertFalse(bound.writable)

        val regular = directory.rows.single().bindQishuiDirectory("g", "42")
        val collectedRow = mixed.rows.single { it.id == "p" }
        val current = collectedRow.bindQishuiDirectory("g", "42")
        val otherAccount = collectedRow.bindQishuiDirectory("g", "other-account")
        val oldLogin = regular.bindQishuiDirectory("old-login", "42")
        assertNull(qishuiLibraryDetail("p", "42", "g", listOf(oldLogin), listOf(otherAccount)))
        assertEquals(regular, qishuiLibraryDetail("p", "42", "g", listOf(regular), listOf(otherAccount)))
        assertEquals(current, qishuiLibraryDetail("p", "42", "g", listOf(oldLogin), listOf(current)))
        assertEquals(bound, qishuiLibraryDetail("p", "42", "g", listOf(regular), listOf(current)))
    }

    @Test fun detailUsesCompleteOrderAndKeepsSongsWhenTwoSourcesDisagree() = runBlocking {
        val directory = readQishuiDirectory("42") { response("""{"playlists":[
            {"id":"full","name":"完整","track_count":3,"tracks":[{"id":"b"}]},
            {"id":"parts","name":"节选","track_count":5,"tracks":[{"id":"a"},{"id":"b"}]},
            {"id":"zero","name":"零首","track_count":0},
            {"id":"counts","name":"计数","track_count":2},
            {"id":"order","name":"顺序","track_count":2,"tracks":[{"id":"b"},{"id":"a"}]},
            {"id":"changed","name":"不同歌曲","track_count":1,"tracks":[{"id":"a"}]}],"has_more":false}""") }
        val collection = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"id":"full","type":"playlist","track_count":3,"tracks":[{"id":"c"},{"id":"b"},{"id":"a"}]},
            {"id":"parts","type":"playlist","track_count":5,"tracks":[{"id":"b"},{"id":"c"}]},
            {"id":"zero","type":"playlist","tracks":[{"id":"z"}]},
            {"id":"counts","type":"playlist","track_count":5},
            {"id":"order","type":"playlist","track_count":2,"tracks":[{"id":"a"},{"id":"b"}]},
            {"id":"changed","type":"playlist","track_count":1,"tracks":[{"id":"d"}]}],"has_more":false}""") }
        val rows = mergeQishuiLibraryRows(directory.rows, collection.rows).associateBy { it.id }
        fun ids(key: String) = rows.getValue(key).qishuiTracks?.map { it.remoteId }
        assertEquals(listOf("c", "b", "a"), ids("full"))
        assertNull(rows.getValue("full").qishuiTrackListNote)
        assertEquals(listOf("a", "b", "c"), ids("parts"))
        assertEquals(5, rows.getValue("parts").trackCount)
        assertTrue(rows.getValue("parts").qishuiTrackListNote.orEmpty().contains("顺序"))
        assertEquals(listOf("z"), ids("zero"))
        assertEquals(-1, rows.getValue("zero").trackCount)
        assertNotNull(rows.getValue("zero").qishuiTrackListNote)
        assertEquals(-1, rows.getValue("counts").trackCount)
        assertFalse(rows.getValue("counts").qishuiTrackListAvailable)
        assertNotNull(rows.getValue("counts").qishuiTrackListNote)
        assertEquals(listOf("b", "a"), ids("order"))
        assertTrue(rows.getValue("order").qishuiTrackListNote.orEmpty().contains("顺序"))
        assertEquals(listOf("a", "d"), ids("changed"))
        assertEquals(-1, rows.getValue("changed").trackCount)
        assertNotNull(rows.getValue("changed").qishuiTrackListNote)
    }

    @Test fun malformedMixedPlaylistKeepsLaterTracksAndPreviouslyCollectedEntities() = runBlocking {
        val earlier = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"type":"album","id":"a","name":"专辑"},{"type":"artist","id":"s","name":"歌手"}],"has_more":false}""") }
        val partial = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"type":"playlist","id":"bad","track_count":{}},
            {"type":"track","id":"t","album":{"id":"a","name":"专辑"},"artists":[{"id":"s","name":"歌手"}]}],
            "has_more":false}""") }
        assertNotNull(partial.warning)
        assertTrue(partial.rows.none { it.id == "bad" })
        val retained = partial.retainingPartial(earlier.rows)
        val liked = retained.single { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }
        assertEquals(listOf("t"), liked.qishuiTracks?.map { it.remoteId })
        for (kind in listOf(QishuiLibraryKind.ALBUM, QishuiLibraryKind.ARTIST)) {
            val entity = retained.single { it.qishuiLibraryKind == kind }
            assertTrue(entity.qishuiInCollection)
            assertFalse(entity.qishuiFromLikedTracks)
            assertEquals(-1, entity.trackCount)
            assertEquals(listOf("t"), entity.qishuiTracks?.map { it.remoteId })
            assertTrue(entity.qishuiTrackListNote.orEmpty().contains("署名"))
        }
        val nextPartial = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"track_id":"u","album":{"id":"a","name":"专辑"},"artists":[{"id":"s","name":"歌手"}]},
            {"type":"unknown","id":"x"}],"has_more":false}""") }
        val again = nextPartial.retainingPartial(retained)
        for (kind in listOf(QishuiLibraryKind.ALBUM, QishuiLibraryKind.ARTIST)) {
            val entity = again.single { it.qishuiLibraryKind == kind }
            assertTrue(entity.qishuiInCollection)
            assertEquals(-1, entity.trackCount)
            assertEquals(listOf("u", "t"), entity.qishuiTracks?.map { it.remoteId })
        }
    }

    @Test fun directoryAndCollectionEachSurviveFailureOfTheOtherSource() = runBlocking {
        val failingDirectory = runCatching { readQishuiDirectory("42") { response("""{"status_code":3}""") } }
        val collection = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"track","id":"t"}],"has_more":false}""") }
        assertTrue(failingDirectory.isFailure)
        assertEquals(1, mergeQishuiLibraryRows(failingDirectory.getOrNull()?.rows.orEmpty(), collection.rows).single().trackCount)
        val partialDirectory = readQishuiDirectory("42") { cursor ->
            if (cursor.isEmpty()) response("""{"playlists":[{"id":"p","name":"单"}],"has_more":true,"next_cursor":"next"}""") else error("连接失败")
        }
        val failingCollection = runCatching { readQishuiLibraryCollection("42") { response("""{"data":{}}""") } }
        assertNotNull(partialDirectory.warning)
        assertTrue(failingCollection.isFailure)
        assertEquals("p", mergeQishuiLibraryRows(partialDirectory.rows, failingCollection.getOrNull()?.rows.orEmpty()).single().id)
    }
}
