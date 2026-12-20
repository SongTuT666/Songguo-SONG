package com.songguomusic.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.model.MusicSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val Context.searchPreferencesStore: DataStore<Preferences> by
    preferencesDataStore(
        name = "search_preferences",
        corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
            androidx.datastore.preferences.core.emptyPreferences()
        },
        produceMigrations = { listOf(SearchHistoryLimitMigration) },
    )

private val searchHistoryKey = stringPreferencesKey("query_history_v1")
private val selectedSearchSourceKey = stringPreferencesKey("selected_source")

private val selectableSearchSources = setOf(
    MusicSource.NETEASE,
    MusicSource.KUGOU,
    MusicSource.QQ,
    MusicSource.QISHUI,
    MusicSource.BODIAN,
    MusicSource.LOCAL,
)

internal fun normalizeSearchSourceSelection(raw: String?): String? {
    val value = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    browsingPluginId(value)?.let { return "plugin:$it" }
    val builtinName = if (value.startsWith("builtin:")) value.removePrefix("builtin:") else value
    val source = runCatching { MusicSource.valueOf(builtinName) }.getOrNull() ?: return null
    return "builtin:${source.name}".takeIf { source in selectableSearchSources }
}

private fun encodeSearchSourceSelection(selection: String): String? {
    val normalized = normalizeSearchSourceSelection(selection) ?: return null
    return if (normalized.startsWith("builtin:")) normalized.removePrefix("builtin:") else normalized
}

internal fun normalizeSearchHistory(items: List<String>): List<String> {
    val seen = hashSetOf<String>()
    return items.asSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .filter { seen.add(it.lowercase(Locale.ROOT)) }
        .take(5)
        .toList()
}

private fun Preferences.readSavedQueries(): List<String>? = runCatching {
    val raw = this[searchHistoryKey] ?: return null
    Json.decodeFromString<List<String>>(raw)
}.getOrNull()

internal object SearchHistoryLimitMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData.readSavedQueries()?.let { it != normalizeSearchHistory(it) } ?: false

    override suspend fun migrate(currentData: Preferences): Preferences {
        val history = currentData.readSavedQueries() ?: return currentData
        return currentData.toMutablePreferences().apply {
            this[searchHistoryKey] = Json.encodeToString(normalizeSearchHistory(history))
        }
    }

    override suspend fun cleanUp() = Unit
}

@Singleton
class SearchHistoryRepository internal constructor(private val store: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.searchPreferencesStore)

    val history: Flow<List<String>> = store.data.map { prefs ->
        normalizeSearchHistory(prefs.readSavedQueries().orEmpty())
    }

    val selectedSourceSelection: Flow<String?> = store.data.map { prefs ->
        normalizeSearchSourceSelection(prefs[selectedSearchSourceKey])
    }.distinctUntilChanged()

    suspend fun rememberQuery(query: String) {
        val normalized = query.trim()
        if (normalized.isBlank()) return
        store.edit { prefs ->
            val updated = normalizeSearchHistory(listOf(normalized) + prefs.readSavedQueries().orEmpty())
            prefs[searchHistoryKey] = Json.encodeToString(updated)
        }
    }

    suspend fun clearHistory() {
        store.edit { prefs -> prefs.remove(searchHistoryKey) }
    }

    suspend fun setSelectedSourceSelection(selection: String) {
        val encoded = encodeSearchSourceSelection(selection) ?: return
        store.edit { prefs -> prefs[selectedSearchSourceKey] = encoded }
    }
}
