package com.songguomusic.app.data.musicarchive

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.data.prefs.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Local arrangement only. The existing settings store also includes it in local backups. */
@Singleton
class ArchiveCollectionRepository @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.dataStore
    private val key = stringPreferencesKey("archive_collection_v1")
    val collection = store.data.map { ArchiveCollectionCodec.decode(it[key]) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    suspend fun setCollected(reference: MusicArchiveTrackReference, collected: Boolean) {
        MusicArchiveCodec.validateTrack(reference)
        store.edit { values ->
            val previous = ArchiveCollectionCodec.decode(values[key])
            val next = previous.filterNot { it.sameSong(reference) }.toMutableList()
            if (collected) {
                require(next.size < 500) { "珍藏已达500首" }
                val position = previous.indexOfFirst { it.sameSong(reference) }.takeIf { it >= 0 } ?: next.size
                next.add(position.coerceAtMost(next.size), reference)
            }
            values[key] = ArchiveCollectionCodec.encode(next)
        }
    }

    suspend fun move(reference: MusicArchiveTrackReference, direction: Int) {
        require(direction == -1 || direction == 1)
        store.edit { values ->
            val next = ArchiveCollectionCodec.decode(values[key]).toMutableList()
            val index = next.indexOfFirst { it.sameSong(reference) }
            val destination = index + direction
            if (index >= 0 && destination in next.indices) {
                val other = next[destination]
                next[destination] = next[index]
                next[index] = other
                values[key] = ArchiveCollectionCodec.encode(next)
            }
        }
    }
}

internal object ArchiveCollectionCodec {
    private val json = Json { ignoreUnknownKeys = true }
    fun decode(raw: String?): List<MusicArchiveTrackReference> {
        if (raw == null) return emptyList()
        return json.decodeFromString<List<MusicArchiveTrackReference>>(raw).also { entries ->
            require(entries.size <= 500)
            entries.forEach(MusicArchiveCodec::validateTrack)
            require(entries.map { it.trackKey to it.accountScopeKey }.distinct().size == entries.size)
        }
    }
    fun encode(entries: List<MusicArchiveTrackReference>): String = json.encodeToString(entries)
}
