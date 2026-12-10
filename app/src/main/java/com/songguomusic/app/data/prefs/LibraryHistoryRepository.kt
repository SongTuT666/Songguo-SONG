package com.songguomusic.app.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.validQishuiId
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val Context.libraryHistoryStore by preferencesDataStore("library_history")

internal fun qishuiPlaylistVisit(
    session: PlatformSession?, id: String, openedBy: String?, generation: String?, openedAt: Long,
): LibraryVisit? {
    if (session?.source != MusicSource.QISHUI || !session.loggedIn || openedBy == null || !validQishuiId(openedBy) ||
        session.userId != openedBy || generation.isNullOrBlank() || session.credentialGeneration != generation || !validQishuiId(id)) return null
    return LibraryVisit("QISHUI:$id", MusicSource.QISHUI, openedBy, openedAt)
}

@Singleton
class LibraryHistoryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
) {
    private val visitsKey = stringPreferencesKey("visits_v1")
    private val categoryKey = stringPreferencesKey("category")
    private val codec = Json { ignoreUnknownKeys = true }
    val visits = context.libraryHistoryStore.data.map { decode(it[visitsKey]) }
    val category = context.libraryHistoryStore.data.map {
        runCatching { LibraryCategory.valueOf(it[categoryKey].orEmpty()) }.getOrDefault(LibraryCategory.RECENT)
    }
    suspend fun select(category: LibraryCategory) {
        context.libraryHistoryStore.edit { it[categoryKey] = category.name }
    }
    suspend fun cachedCollection(source: MusicSource, account: String, artists: Boolean): List<LibraryVisit> =
        decode(context.libraryHistoryStore.data.first()[collectionKey(source, account, artists)])
    suspend fun cacheCollection(source: MusicSource, account: String, artists: Boolean, values: List<LibraryVisit>) {
        if (accountId(source) != account) return
        context.libraryHistoryStore.edit { it[collectionKey(source, account, artists)] = codec.encodeToString(values) }
    }
    private fun collectionKey(source: MusicSource, account: String, artists: Boolean) =
        stringPreferencesKey("collection_${source.name}_${account}_${if (artists) "artists" else "albums"}")
    suspend fun accountId(source: MusicSource): String? = when (source) {
        MusicSource.LOCAL -> "local"
        MusicSource.NETEASE -> netease.session.first()?.profile?.userId?.toString()
        else -> platforms.session(source).first()?.takeIf { it.loggedIn }?.userId?.takeIf(String::isNotBlank)
    }
    suspend fun recordPlaylist(
        source: MusicSource, id: String, openedBy: String? = null, generation: String? = null,
        openedAt: Long = System.currentTimeMillis(),
    ) {
        if (source == MusicSource.QISHUI) {
            context.libraryHistoryStore.edit { prefs ->
                val visit = qishuiPlaylistVisit(platforms.session(source).first(), id, openedBy, generation, openedAt) ?: return@edit
                val previous = decode(prefs[visitsKey])
                if (previous.any { it.source == source && it.accountId == visit.accountId && it.key == visit.key && it.visitedAt > openedAt }) return@edit
                prefs[visitsKey] = codec.encodeToString(mergeLibraryVisit(previous, visit))
            }
            return
        }
        if (source == MusicSource.PLUGIN) {
            recordPluginPlaylist(id)
            return
        }
        record("${source.name}:$id", source)
    }
    suspend fun recordPluginPlaylist(id: String) {
        val scope = platforms.pluginPlaylistHistoryScope(id) ?: return
        val visit = LibraryVisit("PLUGIN:$id", MusicSource.PLUGIN, scope, System.currentTimeMillis())
        context.libraryHistoryStore.edit { prefs ->
            if (platforms.pluginPlaylistHistoryScope(id) != scope) return@edit
            prefs[visitsKey] = codec.encodeToString(mergeLibraryVisit(decode(prefs[visitsKey]), visit))
        }
    }
    suspend fun recordAlbum(album: CatalogAlbum) = record(album.stableKey, album.source, album = album)
    suspend fun recordArtist(artist: CatalogArtist) = record(artist.stableKey, artist.source, artist = artist)
    private suspend fun record(key: String, source: MusicSource, album: CatalogAlbum? = null, artist: CatalogArtist? = null) {
        // Qishui library albums and artists open their scoped platform rows and record the entry account there.
        if (source == MusicSource.QISHUI) return
        val account = accountId(source) ?: return
        val visit = LibraryVisit(key, source, account, System.currentTimeMillis(), album, artist)
        context.libraryHistoryStore.edit { prefs ->
            prefs[visitsKey] = codec.encodeToString(mergeLibraryVisit(decode(prefs[visitsKey]), visit))
        }
    }
    private fun decode(raw: String?): List<LibraryVisit> =
        runCatching { codec.decodeFromString<List<LibraryVisit>>(raw.orEmpty()) }.getOrDefault(emptyList())
}
