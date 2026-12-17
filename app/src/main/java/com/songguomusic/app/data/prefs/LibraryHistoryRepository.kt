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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val Context.libraryHistoryStore by preferencesDataStore(
    name = "library_history",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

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
    val visits = context.libraryHistoryStore.data
        .map { it[visitsKey] }
        .distinctUntilChanged()
        .map(::decode)
        .flowOn(Dispatchers.Default)
    val category = context.libraryHistoryStore.data
        .map { it[categoryKey] }
        .distinctUntilChanged()
        .map { raw -> runCatching { LibraryCategory.valueOf(raw.orEmpty()) }.getOrDefault(LibraryCategory.RECENT) }
    suspend fun select(category: LibraryCategory) {
        safeEdit { it[categoryKey] = category.name }
    }
    suspend fun cachedCollection(source: MusicSource, account: String, artists: Boolean): List<LibraryVisit> =
        decode(context.libraryHistoryStore.data.first()[collectionKey(source, account, artists)])
    suspend fun cacheCollection(source: MusicSource, account: String, artists: Boolean, values: List<LibraryVisit>) {
        if (accountId(source) != account) return
        safeEdit { it[collectionKey(source, account, artists)] = codec.encodeToString(values) }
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
        if (source == MusicSource.QISHUI || source == MusicSource.QQ && openedBy != null) {
            safeEdit { prefs ->
                val session = platforms.session(source).first()
                val visit = if (source == MusicSource.QISHUI) {
                    qishuiPlaylistVisit(session, id, openedBy, generation, openedAt) ?: return@safeEdit
                } else {
                    if (session?.loggedIn != true || openedBy.isNullOrBlank() || session.userId != openedBy ||
                        generation.isNullOrBlank() || session.credentialGeneration != generation) return@safeEdit
                    LibraryVisit("QQ:$id", source, openedBy, openedAt)
                }
                val previous = decode(prefs[visitsKey])
                if (previous.any { it.source == source && it.accountId == visit.accountId && it.key == visit.key && it.visitedAt > openedAt }) return@safeEdit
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
        safeEdit { prefs ->
            if (platforms.pluginPlaylistHistoryScope(id) != scope) return@safeEdit
            prefs[visitsKey] = codec.encodeToString(mergeLibraryVisit(decode(prefs[visitsKey]), visit))
        }
    }
    suspend fun recordAlbum(album: CatalogAlbum) = record(album.stableKey, album.source, album = album)
    suspend fun recordArtist(artist: CatalogArtist) = record(artist.stableKey, artist.source, artist = artist)

    /** Updates stored artist metadata (e.g. resolved avatar URL) in-place without changing recent visit order. */
    suspend fun updateArtistMetadata(artist: CatalogArtist) {
        if (artist.artworkUrl.isNullOrBlank()) return
        val account = accountId(artist.source) ?: return
        safeEdit { prefs ->
            val current = decode(prefs[visitsKey])
            var changed = false
            val updated = current.map { visit ->
                if (visit.key == artist.stableKey && visit.source == artist.source && visit.accountId == account) {
                    val existing = visit.artist
                    if (existing == null || existing.artworkUrl != artist.artworkUrl ||
                        existing.albumCount != artist.albumCount || existing.songCount != artist.songCount
                    ) {
                        changed = true
                        visit.copy(
                            artist = artist.copy(
                                secondaryId = artist.secondaryId?.takeIf(String::isNotBlank) ?: existing?.secondaryId,
                                songCount = artist.songCount ?: existing?.songCount,
                                albumCount = artist.albumCount ?: existing?.albumCount,
                            ),
                        )
                    } else visit
                } else visit
            }
            if (changed) prefs[visitsKey] = codec.encodeToString(updated)
        }
    }

    /** Updates stored album metadata (e.g. resolved cover URL) in-place without changing recent visit order. */
    suspend fun updateAlbumMetadata(album: CatalogAlbum) {
        if (album.artworkUrl.isNullOrBlank()) return
        val account = accountId(album.source) ?: return
        safeEdit { prefs ->
            val current = decode(prefs[visitsKey])
            var changed = false
            val updated = current.map { visit ->
                if (visit.key == album.stableKey && visit.source == album.source && visit.accountId == account) {
                    val existing = visit.album
                    if (existing == null || existing.artworkUrl != album.artworkUrl || existing.songCount != album.songCount) {
                        changed = true
                        visit.copy(
                            album = album.copy(
                                secondaryId = album.secondaryId?.takeIf(String::isNotBlank) ?: existing?.secondaryId,
                                songCount = album.songCount ?: existing?.songCount,
                            ),
                        )
                    } else visit
                } else visit
            }
            if (changed) prefs[visitsKey] = codec.encodeToString(updated)
        }
    }
    private suspend fun record(key: String, source: MusicSource, album: CatalogAlbum? = null, artist: CatalogArtist? = null) {
        // Qishui playlists record their entry-scoped account in recordPlaylist; real albums and artists record here.
        if (source == MusicSource.QISHUI && album == null && artist == null) return
        val account = accountId(source) ?: return
        if (source == MusicSource.QISHUI && !validQishuiId(account)) return
        val visit = LibraryVisit(key, source, account, System.currentTimeMillis(), album, artist)
        safeEdit { prefs ->
            prefs[visitsKey] = codec.encodeToString(mergeLibraryVisit(decode(prefs[visitsKey]), visit))
        }
    }
    private suspend fun safeEdit(transform: suspend (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        try {
            context.libraryHistoryStore.edit { prefs -> transform(prefs) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            // Non-critical history/cache persistence failure must not crash playback or UI navigation.
        }
    }
    private fun decode(raw: String?): List<LibraryVisit> =
        runCatching { codec.decodeFromString<List<LibraryVisit>>(raw.orEmpty()) }.getOrDefault(emptyList())
}
