package com.songguomusic.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.serialization.Serializable

internal val Context.statsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "listening_stats",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

@Serializable
internal data class StoredListeningDay(
    val date: String,
    val listenedMs: Long,
    val songKeys: List<String>,
)
