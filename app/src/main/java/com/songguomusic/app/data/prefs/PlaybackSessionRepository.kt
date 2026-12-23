package com.songguomusic.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

internal val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "playback_session",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

/** 单个歌单上次播放曲目的轻量定位记录（恢复时从该曲开头播放）。 */
@Serializable
data class PlaylistResumePoint(
    val playlistKey: String,
    val songRowKey: String,
    val songStableKey: String,
    val songTitle: String,
    val songArtist: String = "",
    val songIndex: Int = 0,
    val updatedAt: Long = 0L,
    val qqSongId: String? = null,
    val qqSongMid: String? = null,
)

internal const val MAX_PLAYLIST_RESUME_POINTS = 200

private val NON_PLAYLIST_RESUME_EXACT_KEYS = setOf(
    "NETEASE:FM",
    "NETEASE:HEARTBEAT",
    "QQ:GUESS_LIKE",
    "KUGOU:GUESS_LIKE",
)

private val NON_PLAYLIST_RESUME_PREFIXES = listOf(
    "KUGOU:BRUSH:",
    "QQ:BRUSH:",
    "BODIAN:MODE:",
    "collect:",
)

internal fun isTrackablePlaylistResumeKey(playlistKey: String?): Boolean {
    if (playlistKey.isNullOrBlank()) return false
    if (playlistKey in NON_PLAYLIST_RESUME_EXACT_KEYS) return false
    if (NON_PLAYLIST_RESUME_PREFIXES.any(playlistKey::startsWith)) return false
    return ':' in playlistKey
}

internal fun songMatchesPlaylistResumeScope(song: Song, playlistKey: String): Boolean {
    val prefix = playlistKey.substringBefore(':')
    return when (prefix) {
        "LOCAL" -> song.source == MusicSource.LOCAL
        "NETEASE" -> song.source == MusicSource.NETEASE
        "QQ" -> song.source == MusicSource.QQ
        "KUGOU" -> song.source == MusicSource.KUGOU
        "QISHUI" -> song.source == MusicSource.QISHUI
        "BODIAN" -> song.source == MusicSource.BODIAN
        "PLUGIN", "plugin" -> song.source == MusicSource.PLUGIN
        else -> true
    }
}

internal fun playlistResumePointFrom(
    playlistKey: String,
    song: Song,
    index: Int,
    updatedAt: Long = System.currentTimeMillis(),
): PlaylistResumePoint {
    val qqIds = if (song.source == MusicSource.QQ) song.qqSongIdentifiers() else null
    return PlaylistResumePoint(
        playlistKey = playlistKey,
        songRowKey = song.platformRowKey(),
        songStableKey = song.stableKey,
        songTitle = song.title,
        songArtist = song.displayArtist,
        songIndex = index.coerceAtLeast(0),
        updatedAt = updatedAt,
        qqSongId = qqIds?.id,
        qqSongMid = qqIds?.mid,
    )
}

internal fun updatePlaylistResumePoints(
    previous: List<PlaylistResumePoint>,
    incoming: PlaylistResumePoint,
    maxEntries: Int = MAX_PLAYLIST_RESUME_POINTS,
): List<PlaylistResumePoint> =
    (listOf(incoming) + previous.filterNot { it.playlistKey == incoming.playlistKey })
        .take(maxEntries.coerceAtLeast(1))

internal fun mergePlaylistResumePoints(
    explicit: List<PlaylistResumePoint>,
    recentSessions: List<RecentSession>,
): Map<String, PlaylistResumePoint> {
    val result = LinkedHashMap<String, PlaylistResumePoint>(explicit.size + recentSessions.size)
    explicit.forEach { point ->
        if (point.playlistKey.isNotBlank() && point.playlistKey !in result) {
            result[point.playlistKey] = point
        }
    }
    recentSessions.forEach { session ->
        val key = session.playlistKey
        if (key != null && key !in result && isTrackablePlaylistResumeKey(key)) {
            val song = session.songs.getOrNull(session.index)
            if (song != null && songMatchesPlaylistResumeScope(song, key)) {
                result[key] = playlistResumePointFrom(
                    playlistKey = key,
                    song = song,
                    index = session.index,
                    updatedAt = session.playedAt,
                )
            }
        }
    }
    return result
}

internal fun Song.matchesPlaylistResumePoint(point: PlaylistResumePoint): Boolean {
    if (source == MusicSource.QQ) {
        if (point.qqSongId != null || point.qqSongMid != null) {
            return qqSongIdentifiers().matches(QqSongIdentifiers(point.qqSongId, point.qqSongMid))
        }
        return point.songRowKey.isNotBlank() && platformRowKey() == point.songRowKey
    }
    return (point.songRowKey.isNotBlank() && platformRowKey() == point.songRowKey) ||
        (point.songStableKey.isNotBlank() && stableKey == point.songStableKey)
}

internal fun resolvePlaylistResumeRow(songs: List<Song>, point: PlaylistResumePoint?): Int {
    if (point == null || songs.isEmpty()) return -1
    if (songs.getOrNull(point.songIndex)?.matchesPlaylistResumePoint(point) == true) {
        return point.songIndex
    }
    return songs.indexOfFirst { it.matchesPlaylistResumePoint(point) }
}

/** 一条最近播放的歌单/队列记录 */
@Serializable
data class RecentSession(
    val source: String,
    val songIds: List<Long>,
    val index: Int,
    val positionMs: Long,
    val playedAt: Long,
    val songs: List<Song> = emptyList(),
    val playlistKey: String? = null,
    val playlistArtworkUrl: String? = null,
    val accountOwner: String? = null,
) {
    val displayKey: String get() = "${recentQueueSourceKey(songIds, songs).orEmpty()}|${accountOwner.orEmpty()}|" +
        (playlistKey?.let { "playlist:$it" } ?: "session:$source")
}

internal fun Song.recentSourceKey(): String? = if (source == MusicSource.PLUGIN) {
    pluginId?.takeIf(String::isNotBlank)?.let { "plugin:$it" }
} else "builtin:${source.name}"

/** Numeric IDs are comparable only within the verified source of the embedded songs. */
internal fun recentQueueSourceKey(ids: List<Long>, songs: List<Song>): String? {
    val key = songs.firstOrNull()?.recentSourceKey() ?: return null
    return key.takeIf { songs.size == ids.size && songs.indices.all { songs[it].id == ids[it] && songs[it].recentSourceKey() == key } }
}

private data class RecentBucket(val source: String?, val accountOwner: String?)

private fun RecentSession.bucket(): RecentBucket {
    val source = recentQueueSourceKey(songIds, songs)?.takeIf { key ->
        playlistKey == null || when (val prefix = playlistKey.substringBefore(':')) {
            "PLUGIN" -> key.startsWith("plugin:")
            "plugin" -> key == "plugin:${playlistKey.substringAfter(':').substringBefore(':')}"
            else -> key == "builtin:$prefix"
        }
    }
    return RecentBucket(source, accountOwner)
}

internal fun updateRecentSessions(previous: List<RecentSession>, session: RecentSession): List<RecentSession> {
    val incoming = session.bucket()
    val replacing: (RecentSession) -> Boolean = { old ->
        old.bucket() == incoming && when {
            old.playlistKey != null || session.playlistKey != null -> old.playlistKey == session.playlistKey
            incoming.source != null -> old.source == session.source
            else -> old.source == session.source && old.songs.isNotEmpty() &&
                old.songs.map(Song::stableKey) == session.songs.map(Song::stableKey)
        }
    }
    val existingCover = session.playlistKey?.let { previous.firstOrNull(replacing)?.playlistArtworkUrl }
    val updated = session.copy(songs = session.songs.map(Song::withoutResolvedPlaybackQuality),
        playlistArtworkUrl = session.playlistArtworkUrl ?: existingCover)
    val counts = mutableMapOf<RecentBucket, Int>()
    val bucketLimited = (listOf(updated) + previous.filterNot(replacing)).map { it to it.bucket() }.filter { (_, bucket) ->
        val count = counts.getOrDefault(bucket, 0)
        counts[bucket] = count + 1
        count < 10
    }
    if (bucketLimited.size <= 40) return bucketLimited.map { it.first }
    // Keep the newest item for infrequently used sources even when another source fills its shelf.
    val firstBySource = bucketLimited.indices.distinctBy { bucketLimited[it].second.source }.take(40).toSet()
    val rest = bucketLimited.indices.filterNot(firstBySource::contains).take(40 - firstBySource.size).toSet()
    return bucketLimited.mapIndexedNotNull { index, entry -> entry.first.takeIf { index in firstBySource || index in rest } }
}

/** Keep the portable recent JSON below the backup codec's 32 MiB per-field limit. */
internal fun encodeRecentArchive(
    sessions: List<RecentSession>,
    json: Json,
    maxBytes: Int = 28 * 1024 * 1024,
    rowCache: MutableMap<RecentSession, Pair<String, Int>>? = null,
): String {
    val firstBySource = sessions.indices.distinctBy { sessions[it].bucket().source }.toSet()
    val priority = firstBySource + sessions.indices
    val selected = mutableMapOf<Int, String>()
    var size = 4 // Array brackets and the backup string's quotes.
    for (index in priority) {
        val entry = sessions[index]
        val (row, escapedBytes) = rowCache?.get(entry) ?: run {
            val encoded = json.encodeToString(RecentSession.serializer(), entry)
            val estBytes = encoded.encodeToByteArray().size + encoded.count { it == '"' || it == '\\' }
            (encoded to estBytes).also {
                if (rowCache != null) {
                    if (rowCache.size >= 80) rowCache.clear()
                    rowCache[entry] = it
                }
            }
        }
        val bytes = escapedBytes + if (selected.isEmpty()) 0 else 1
        if (bytes <= maxBytes - size) {
            selected[index] = row
            size += bytes
        }
    }
    return sessions.indices.mapNotNull(selected::get).joinToString(separator = ",", prefix = "[", postfix = "]")
}

/** 播放会话仓库：上次会话（继续播放）+ 最近播放的歌单列表 */
@Singleton
class PlaybackSessionRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val json: Json,
    private val progressStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context, json: Json) : this(context.sessionDataStore, json, context.playbackProgressDataStore)

    data class Session(
        val songIds: List<Long>,
        val index: Int,
        val source: String,
        val positionMs: Long,
        val songs: List<Song> = emptyList(),
        val playlistKey: String? = null,
        val orderedHistoryDay: Boolean = false,
        val accountOwner: String? = null,
        val replayEpochDay: Long? = null,
    )

    data class StartupSession(
        val song: Song,
        val index: Int,
        val source: String,
        val positionMs: Long,
        val playlistKey: String?,
        val orderedHistoryDay: Boolean,
    )

    private val effectivePreferences = PlaybackSessionStorage.observe(store, progressStore)

    /** Reads one derived song without decoding session_songs. All header fields are atomic. */
    val startupSession: Flow<StartupSession?> = effectivePreferences.map { prefs ->
        val index = prefs[PlaybackSessionKeys.INDEX] ?: 0
        val song = decodePlaybackStartupSong(json, prefs[PlaybackSessionKeys.STARTUP_SONG], index,
            prefs[PlaybackSessionKeys.STABLE_KEYS].orEmpty()) ?: return@map null
        StartupSession(song, index, prefs[PlaybackSessionKeys.SOURCE].orEmpty(),
            (prefs[PlaybackSessionKeys.POSITION] ?: 0L).coerceAtLeast(0L), prefs[PlaybackSessionKeys.PLAYLIST],
            prefs[PlaybackSessionKeys.ORDERED_HISTORY_DAY] ?: false)
    }.flowOn(Dispatchers.IO)

    private val sessionDecoder = PlaybackSessionDecoder(json)
    private val recentDecoder = RecentSessionDecoder(json)
    private val playlistResumeDecoder = PlaylistResumeDecoder(json)
    private val recentRowJsonCache = LinkedHashMap<RecentSession, Pair<String, Int>>(64, 0.75f, true)

    private data class ProgressPersistCache(
        val committedRevision: String,
        val stableKeys: String,
        val index: Int,
        val stableKey: String,
        val encodedStartupSong: String?,
    )

    private var progressCache: ProgressPersistCache? = null

    val session: Flow<Session?> = flow {
        // Keep the cold store flow/first() contract, while observers share a bounded decoder.
        // Home and Player can restore the same queue without reparsing its song snapshots.
        effectivePreferences.map { prefs ->
            StoredPlaybackSession(
                ids = prefs[PlaybackSessionKeys.IDS].orEmpty(),
                songs = prefs[PlaybackSessionKeys.SONGS].orEmpty(),
                index = prefs[PlaybackSessionKeys.INDEX] ?: 0,
                source = prefs[PlaybackSessionKeys.SOURCE].orEmpty(),
                positionMs = prefs[PlaybackSessionKeys.POSITION] ?: 0L,
                playlistKey = prefs[PlaybackSessionKeys.PLAYLIST],
                orderedHistoryDay = prefs[PlaybackSessionKeys.ORDERED_HISTORY_DAY] ?: false,
                accountOwner = prefs[PlaybackSessionKeys.ACCOUNT_OWNER],
                replayEpochDay = prefs[PlaybackSessionKeys.REPLAY_DAY],
            )
        }.distinctUntilChanged().collect { stored -> emit(sessionDecoder.decode(stored)) }
    }.flowOn(Dispatchers.Default)

    /** 最近播放的歌单。每个音源账号独立保留，且整份快照有总上限。 */
    val recentSessions: Flow<List<RecentSession>> = store.data
        .map { prefs -> prefs[PlaybackSessionKeys.RECENT].orEmpty() }
        .distinctUntilChanged()
        .map(::decodeRecent)
        .flowOn(Dispatchers.Default)

    /** 每个歌单最近一次播放到的曲目定位记录（优先取独立记录，缺省回退最近播放快照）。 */
    val playlistResumePoints: Flow<Map<String, PlaylistResumePoint>> = store.data
        .map { prefs ->
            prefs[PlaybackSessionKeys.PLAYLIST_RESUME_POINTS].orEmpty() to
                prefs[PlaybackSessionKeys.RECENT].orEmpty()
        }
        .distinctUntilChanged()
        .map { (resumeRaw, recentRaw) ->
            mergePlaylistResumePoints(
                explicit = playlistResumeDecoder.decode(resumeRaw),
                recentSessions = decodeRecent(recentRaw),
            )
        }
        .flowOn(Dispatchers.Default)

    fun observePlaylistResumePoint(playlistKey: String): Flow<PlaylistResumePoint?> =
        playlistResumePoints.map { it[playlistKey] }.distinctUntilChanged()

    suspend fun saveQueue(
        songs: List<Song>, index: Int, source: String, positionMs: Long = 0L, playlistKey: String? = null,
        orderedHistoryDay: Boolean = false, accountOwner: String? = null, replayEpochDay: Long? = null,
        recentSession: RecentSession? = null,
    ) =
        PlaybackSessionStorage.mutex.withLock {
            writeQueueUnlocked(songs.map(Song::withoutResolvedPlaybackQuality), index, source, positionMs,
                playlistKey, orderedHistoryDay, accountOwner, replayEpochDay, recentSession = recentSession)
            Unit
        }

    private suspend fun writeQueueUnlocked(
        snapshots: List<Song>, index: Int, source: String, positionMs: Long, playlistKey: String?,
        orderedHistoryDay: Boolean, accountOwner: String?, replayEpochDay: Long?,
        recentSession: RecentSession? = null,
    ): Preferences =
        store.edit { prefs ->
            prefs[PlaybackSessionKeys.IDS] = snapshots.joinToString(",") { it.id.toString() }
            prefs[PlaybackSessionKeys.SONGS] = json.encodeToString(ListSerializer(Song.serializer()), snapshots)
            prefs[PlaybackSessionKeys.INDEX] = index
            prefs[PlaybackSessionKeys.SOURCE] = source
            prefs[PlaybackSessionKeys.POSITION] = positionMs.coerceAtLeast(0L)
            prefs[PlaybackSessionKeys.STABLE_KEYS] = snapshots.joinToString("\n", transform = Song::stableKey)
            prefs[PlaybackSessionKeys.ORDERED_HISTORY_DAY] = orderedHistoryDay
            if (replayEpochDay == null) prefs.remove(PlaybackSessionKeys.REPLAY_DAY)
            else prefs[PlaybackSessionKeys.REPLAY_DAY] = replayEpochDay
            if (playlistKey == null) prefs.remove(PlaybackSessionKeys.PLAYLIST) else prefs[PlaybackSessionKeys.PLAYLIST] = playlistKey
            if (accountOwner == null) prefs.remove(PlaybackSessionKeys.ACCOUNT_OWNER) else prefs[PlaybackSessionKeys.ACCOUNT_OWNER] = accountOwner
            updateStartupSong(prefs, snapshots.getOrNull(index), index)
            // This commit alone is recoverable if the process stops before a
            // later progress checkpoint. A head for the previous queue cannot apply.
            prefs[PlaybackSessionKeys.REVISION] = UUID.randomUUID().toString()
            if (recentSession != null) {
                val list = updateRecentSessions(decodeRecent(prefs[PlaybackSessionKeys.RECENT].orEmpty()), recentSession)
                prefs[PlaybackSessionKeys.RECENT] = encodeRecentArchive(list, json, rowCache = recentRowJsonCache)
            }
            val resumeSong = snapshots.getOrNull(index)
            if (playlistKey != null && resumeSong != null &&
                isTrackablePlaylistResumeKey(playlistKey) &&
                songMatchesPlaylistResumeScope(resumeSong, playlistKey)
            ) {
                val updatedPoints = updatePlaylistResumePoints(
                    previous = playlistResumeDecoder.decode(prefs[PlaybackSessionKeys.PLAYLIST_RESUME_POINTS].orEmpty()),
                    incoming = playlistResumePointFrom(
                        playlistKey = playlistKey,
                        song = resumeSong,
                        index = index,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                prefs[PlaybackSessionKeys.PLAYLIST_RESUME_POINTS] =
                    json.encodeToString(ListSerializer(PlaylistResumePoint.serializer()), updatedPoints)
            }
        }.also { committed ->
            val committedRevision = committed[PlaybackSessionKeys.REVISION]
            val stableKeys = committed[PlaybackSessionKeys.STABLE_KEYS]
            val key = stableKeys?.let { stableKeyAtIndex(it, index) }
            progressCache = if (!committedRevision.isNullOrBlank() && stableKeys != null && key != null) {
                ProgressPersistCache(
                    committedRevision = committedRevision,
                    stableKeys = stableKeys,
                    index = index,
                    stableKey = key,
                    encodedStartupSong = committed[PlaybackSessionKeys.STARTUP_SONG],
                )
            } else null
        }

    internal class OnlineQueueCommit(
        val session: Session,
        val revision: String,
        val songIds: String,
        val songsJson: String,
        val stableKeys: String,
        val startupSong: String?,
    )

    internal suspend fun saveSelectedOnlineQueue(queue: Session, recent: () -> RecentSession): OnlineQueueCommit =
        PlaybackSessionStorage.mutex.withLock {
            // The proof spans two jobs. Detach catalog lists even when their public type is read-only.
            val canonical = canonicalOnlineQueue(queue, detachCatalog = true)
            val committed = writeOnlineQueueUnlocked(canonical, recent())
            OnlineQueueCommit(
                canonical, requireNotNull(committed[PlaybackSessionKeys.REVISION]),
                requireNotNull(committed[PlaybackSessionKeys.IDS]), requireNotNull(committed[PlaybackSessionKeys.SONGS]),
                requireNotNull(committed[PlaybackSessionKeys.STABLE_KEYS]), committed[PlaybackSessionKeys.STARTUP_SONG],
            )
        }

    internal suspend fun saveResolvedOnlineQueue(queue: Session, recent: () -> RecentSession, first: OnlineQueueCommit?) =
        PlaybackSessionStorage.mutex.withLock {
            val canonical = canonicalOnlineQueue(queue)
            if (first != null && first.session == canonical && currentOnlineQueueMatchesUnlocked(first)) {
                return@withLock
            }
            writeOnlineQueueUnlocked(canonical, recent())
        }

    private fun canonicalOnlineQueue(queue: Session, detachCatalog: Boolean = false): Session = queue.copy(
        songIds = if (detachCatalog) queue.songIds.toList() else queue.songIds,
        positionMs = queue.positionMs.coerceAtLeast(0L),
        songs = queue.songs.map { song ->
            val canonical = song.withoutResolvedPlaybackQuality()
            if (!detachCatalog) canonical else canonical.copy(
                catalogArtists = canonical.catalogArtists.map { it.copy(aliases = it.aliases.toList()) },
                catalogAlbum = canonical.catalogAlbum?.let { album ->
                    album.copy(artists = album.artists.map { it.copy(aliases = it.aliases.toList()) })
                },
            )
        },
    )

    private suspend fun writeOnlineQueueUnlocked(queue: Session, recentSession: RecentSession? = null): Preferences = writeQueueUnlocked(
        queue.songs, queue.index, queue.source, queue.positionMs, queue.playlistKey, queue.orderedHistoryDay, queue.accountOwner,
        queue.replayEpochDay, recentSession = recentSession,
    )

    private suspend fun currentOnlineQueueMatchesUnlocked(first: OnlineQueueCommit): Boolean {
        try {
            val cold = store.data.first()
            val session = first.session
            // Queue mutations replace this revision. A progress write can keep it,
            // so confirm the accepted overlay still describes this exact startup.
            if (cold[PlaybackSessionKeys.REVISION] != first.revision ||
                cold[PlaybackSessionKeys.IDS] != first.songIds ||
                cold[PlaybackSessionKeys.SONGS] != first.songsJson ||
                cold[PlaybackSessionKeys.STABLE_KEYS] != first.stableKeys ||
                cold[PlaybackSessionKeys.INDEX] != session.index ||
                cold[PlaybackSessionKeys.POSITION] != session.positionMs ||
                cold[PlaybackSessionKeys.SOURCE] != session.source ||
                cold[PlaybackSessionKeys.PLAYLIST] != session.playlistKey ||
                cold[PlaybackSessionKeys.ORDERED_HISTORY_DAY] != session.orderedHistoryDay ||
                cold[PlaybackSessionKeys.REPLAY_DAY] != session.replayEpochDay ||
                cold[PlaybackSessionKeys.ACCOUNT_OWNER] != session.accountOwner ||
                cold[PlaybackSessionKeys.STARTUP_SONG] != first.startupSong) return false
            val effective = PlaybackSessionStorage.overlay(cold, progressStore.data.first())
            return effective[PlaybackSessionKeys.INDEX] == session.index &&
                effective[PlaybackSessionKeys.POSITION] == session.positionMs &&
                effective[PlaybackSessionKeys.STARTUP_SONG] == first.startupSong
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
    }

    suspend fun saveProgress(index: Int, positionMs: Long, expectedSongKey: String? = null) =
        PlaybackSessionStorage.mutex.withLock {
            val cached = progressCache
            if (cached != null && cached.index == index &&
                (expectedSongKey == null || cached.stableKey == expectedSongKey)) {
                progressStore.edit { prefs ->
                    prefs.clear()
                    prefs[PlaybackProgressKeys.REVISION] = cached.committedRevision
                    prefs[PlaybackProgressKeys.INDEX] = index
                    prefs[PlaybackProgressKeys.POSITION] = positionMs
                    prefs[PlaybackProgressKeys.STABLE_KEY] = cached.stableKey
                    cached.encodedStartupSong?.let { prefs[PlaybackProgressKeys.STARTUP_SONG] = it }
                }
                return@withLock
            }
            var cold = store.data.first()
            val current = PlaybackSessionStorage.overlay(cold, progressStore.data.first())
            val stableKeys = cold[PlaybackSessionKeys.STABLE_KEYS] ?: sessionDecoder.decode(stored(current))
                ?.songs?.joinToString("\n", transform = Song::stableKey).orEmpty()
            val key = stableKeyAtIndex(stableKeys, index) ?: return@withLock
            if (expectedSongKey != null && key != expectedSongKey) return@withLock
            val startupSong = decodePlaybackStartupSong(json, current[PlaybackSessionKeys.STARTUP_SONG], index, stableKeys)
                ?: sessionDecoder.decode(stored(current))?.songs?.getOrNull(index)?.withoutResolvedPlaybackQuality()
            val revision = cold[PlaybackSessionKeys.REVISION]
            if (revision.isNullOrBlank() || cold[PlaybackSessionKeys.STABLE_KEYS] == null) {
                // Lazy additive migration: retain the complete old snapshot and its
                // last committed header. Only this first checkpoint rewrites cold data.
                val migratedRevision = UUID.randomUUID().toString()
                cold = store.edit { prefs ->
                    prefs[PlaybackSessionKeys.REVISION] = migratedRevision
                    prefs[PlaybackSessionKeys.STABLE_KEYS] = stableKeys
                }
            }
            val committedRevision = requireNotNull(cold[PlaybackSessionKeys.REVISION])
            val encodedStartupSong = startupSong?.let { encodePlaybackStartupSong(json, it, index) }
            progressStore.edit { prefs ->
                prefs.clear()
                prefs[PlaybackProgressKeys.REVISION] = committedRevision
                prefs[PlaybackProgressKeys.INDEX] = index
                prefs[PlaybackProgressKeys.POSITION] = positionMs
                prefs[PlaybackProgressKeys.STABLE_KEY] = key
                if (encodedStartupSong != null) prefs[PlaybackProgressKeys.STARTUP_SONG] = encodedStartupSong
            }
            progressCache = ProgressPersistCache(
                committedRevision = committedRevision,
                stableKeys = stableKeys,
                index = index,
                stableKey = key,
                encodedStartupSong = encodedStartupSong,
            )
            Unit
        }

    /** Catalog refreshes rotate the metadata revision while carrying its effective clock. */
    suspend fun saveQueueMetadata(songs: List<Song>) = PlaybackSessionStorage.mutex.withLock {
        val current = PlaybackSessionStorage.readUnlocked(store, progressStore)
        val before = runCatching {
            json.decodeFromString(ListSerializer(Song.serializer()), current[PlaybackSessionKeys.SONGS].orEmpty())
        }.getOrNull() ?: return@withLock
        val updated = matchingQueueMetadata(before, songs) ?: return@withLock
        if (before == updated) return@withLock
        store.edit { prefs ->
            prefs[PlaybackSessionKeys.SONGS] = json.encodeToString(ListSerializer(Song.serializer()), updated)
            prefs[PlaybackSessionKeys.STABLE_KEYS] = updated.joinToString("\n", transform = Song::stableKey)
            val index = current[PlaybackSessionKeys.INDEX] ?: 0
            prefs[PlaybackSessionKeys.INDEX] = index
            prefs[PlaybackSessionKeys.POSITION] = current[PlaybackSessionKeys.POSITION] ?: 0L
            updateStartupSong(prefs, updated.getOrNull(index), index)
            prefs[PlaybackSessionKeys.REVISION] = UUID.randomUUID().toString()
        }
        progressCache = null
        Unit
    }

    /** First upgrade/legacy backup: derive one preview without regressing a newer session. */
    suspend fun ensureStartupSong(session: Session) = PlaybackSessionStorage.mutex.withLock {
        val song = session.songs.getOrNull(session.index) ?: return@withLock
        val current = PlaybackSessionStorage.readUnlocked(store, progressStore)
        if ((current[PlaybackSessionKeys.INDEX] ?: 0) != session.index ||
            current[PlaybackSessionKeys.SOURCE].orEmpty() != session.source ||
            (current[PlaybackSessionKeys.POSITION] ?: 0L) != session.positionMs) return@withLock
        if (decodePlaybackStartupSong(json, current[PlaybackSessionKeys.STARTUP_SONG], session.index,
                current[PlaybackSessionKeys.STABLE_KEYS].orEmpty()) == song.withoutResolvedPlaybackQuality()) return@withLock
        if (sessionDecoder.decode(stored(current)) != session) return@withLock
        val keys = current[PlaybackSessionKeys.STABLE_KEYS]
        if (keys != null && stableKeyAtIndex(keys, session.index) != song.stableKey) return@withLock
        store.edit { prefs ->
            prefs[PlaybackSessionKeys.INDEX] = session.index
            prefs[PlaybackSessionKeys.POSITION] = session.positionMs
            prefs[PlaybackSessionKeys.STABLE_KEYS] = keys ?: session.songs.joinToString("\n", transform = Song::stableKey)
            updateStartupSong(prefs, song, session.index)
            prefs[PlaybackSessionKeys.REVISION] = UUID.randomUUID().toString()
        }
        progressCache = null
        Unit
    }

    private fun stored(prefs: Preferences) = StoredPlaybackSession(
        prefs[PlaybackSessionKeys.IDS].orEmpty(), prefs[PlaybackSessionKeys.SONGS].orEmpty(),
        prefs[PlaybackSessionKeys.INDEX] ?: 0, prefs[PlaybackSessionKeys.SOURCE].orEmpty(),
        prefs[PlaybackSessionKeys.POSITION] ?: 0L, prefs[PlaybackSessionKeys.PLAYLIST],
        prefs[PlaybackSessionKeys.ORDERED_HISTORY_DAY] ?: false,
        prefs[PlaybackSessionKeys.ACCOUNT_OWNER],
        prefs[PlaybackSessionKeys.REPLAY_DAY],
    )

    private fun updateStartupSong(prefs: androidx.datastore.preferences.core.MutablePreferences,
        song: Song?, index: Int) {
        if (song == null || index < 0) prefs.remove(PlaybackSessionKeys.STARTUP_SONG)
        else prefs[PlaybackSessionKeys.STARTUP_SONG] = encodePlaybackStartupSong(json, song, index)
    }

    private fun decodeRecent(raw: String): List<RecentSession> = recentDecoder.decode(raw)
}

internal data class StoredPlaybackSession(
    val ids: String,
    val songs: String,
    val index: Int,
    val source: String,
    val positionMs: Long,
    val playlistKey: String? = null,
    val orderedHistoryDay: Boolean = false,
    val accountOwner: String? = null,
    val replayEpochDay: Long? = null,
)

internal fun matchingQueueMetadata(stored: List<Song>, updated: List<Song>): List<Song>? =
    if (stored.isNotEmpty() && stored.map(Song::stableKey) == updated.map(Song::stableKey)) {
        updated.map(Song::withoutResolvedPlaybackQuality)
    } else null

/** Reuses only identical serialized queue fields; metadata always comes from one store snapshot. */
internal class PlaybackSessionDecoder(private val json: Json) {
    private var previousIds: String? = null
    private var previousSongs: String? = null
    private var decodedIds: List<Long> = emptyList()
    private var decodedSongs: List<Song> = emptyList()

    @Synchronized
    fun decode(stored: StoredPlaybackSession): PlaybackSessionRepository.Session? {
        if (previousIds != stored.ids) {
            decodedIds = stored.ids.split(",").mapNotNull(String::toLongOrNull)
            previousIds = stored.ids
        }
        if (decodedIds.isEmpty()) return null
        if (previousSongs != stored.songs) {
            decodedSongs = runCatching {
                json.decodeFromString(ListSerializer(Song.serializer()), stored.songs)
            }.getOrDefault(emptyList())
            previousSongs = stored.songs
        }
        return PlaybackSessionRepository.Session(
            songIds = decodedIds,
            index = stored.index,
            source = stored.source,
            positionMs = stored.positionMs,
            songs = decodedSongs,
            playlistKey = stored.playlistKey,
            orderedHistoryDay = stored.orderedHistoryDay,
            accountOwner = stored.accountOwner,
            replayEpochDay = stored.replayEpochDay,
        )
    }
}

/** Shared by recent-history observers and recordSession; retains only the most recent raw value. */
internal class RecentSessionDecoder(private val json: Json) {
    private var previousRaw: String? = null
    private var decoded: List<RecentSession> = emptyList()

    @Synchronized
    fun decode(raw: String): List<RecentSession> {
        if (previousRaw != raw) {
            decoded = runCatching {
                json.decodeFromString(ListSerializer(RecentSession.serializer()), raw)
            }.getOrDefault(emptyList())
            previousRaw = raw
        }
        return decoded
    }
}

internal class PlaylistResumeDecoder(private val json: Json) {
    private var previousRaw: String? = null
    private var decoded: List<PlaylistResumePoint> = emptyList()

    @Synchronized
    fun decode(raw: String): List<PlaylistResumePoint> {
        if (previousRaw != raw) {
            decoded = if (raw.isBlank()) {
                emptyList()
            } else {
                runCatching {
                    json.decodeFromString(ListSerializer(PlaylistResumePoint.serializer()), raw)
                }.getOrDefault(emptyList())
            }
            previousRaw = raw
        }
        return decoded
    }
}
