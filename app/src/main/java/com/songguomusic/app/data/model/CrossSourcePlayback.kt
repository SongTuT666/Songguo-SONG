package com.songguomusic.app.data.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val PLAYBACK_ACTUAL_SOURCE_KEY = "playback_actual_source"
internal const val PLAYBACK_ACTUAL_PLUGIN_ID_KEY = "playback_actual_plugin_id"
internal const val PLAYBACK_ACTUAL_SOURCE_LABEL_KEY = "playback_actual_source_label"
internal const val PLAYBACK_ACTUAL_REMOTE_ID_KEY = "playback_actual_remote_id"
internal const val PLAYBACK_ACTUAL_LOCAL_ID_KEY = "playback_actual_local_id"
internal const val PLAYBACK_ACTUAL_STREAM_TYPE_KEY = "playback_actual_stream_type"
internal const val PLAYBACK_ACTUAL_MATCHED_TITLE_KEY = "playback_actual_matched_title"
internal const val PLAYBACK_ACTUAL_MATCHED_ARTIST_KEY = "playback_actual_matched_artist"
internal const val PLAYBACK_ACTUAL_MODE_KEY = "playback_actual_mode"

internal const val PLAYBACK_ACTUAL_MODE_AUTO = "auto"
internal const val PLAYBACK_ACTUAL_MODE_MANUAL = "manual"
internal const val PLAYBACK_ACTUAL_MODE_PINNED = "pinned"

/** Generic actual audio source attached via `playback_actual_*` when cross-source fallback/switching is active. */
internal val Song.actualAudioSource: MusicSource?
    get() = platformData[PLAYBACK_ACTUAL_SOURCE_KEY]
        ?.takeIf(String::isNotBlank)
        ?.let { raw -> MusicSource.entries.firstOrNull { it.name == raw } }

internal val Song.actualAudioPluginId: String?
    get() = platformData[PLAYBACK_ACTUAL_PLUGIN_ID_KEY]?.takeIf(String::isNotBlank)

internal val Song.actualAudioSourceLabel: String?
    get() = platformData[PLAYBACK_ACTUAL_SOURCE_LABEL_KEY]?.takeIf(String::isNotBlank)
        ?: actualAudioSource?.displayName

internal val Song.actualAudioRemoteId: String?
    get() = platformData[PLAYBACK_ACTUAL_REMOTE_ID_KEY]?.takeIf(String::isNotBlank)

internal val Song.actualAudioMode: String?
    get() = platformData[PLAYBACK_ACTUAL_MODE_KEY]?.takeIf(String::isNotBlank)

internal val Song.effectiveAudioSource: MusicSource
    get() = actualAudioSource ?: source

internal val Song.isUsingAlternateAudioSource: Boolean
    get() {
        val actual = actualAudioSource ?: return false
        return actual != source || (actual == MusicSource.PLUGIN && actualAudioPluginId != pluginId)
    }

/**
 * Overlays playable transport from [resolvedCandidate] onto this host [Song] while strictly
 * preserving host identity (`id`, `source`, `remoteId`, `pluginId`, catalog IDs, cover, and metadata)
 * so favorites, playlists, comments, listening history, and queue identity never drift.
 */
internal fun Song.withAlternateAudioFrom(
    resolvedCandidate: Song,
    mode: String = PLAYBACK_ACTUAL_MODE_AUTO,
): Song {
    val candidateStreamUrl = if (resolvedCandidate.isLocal) {
        resolvedCandidate.contentUri.toString()
    } else {
        resolvedCandidate.remoteStreamUrl
    }
    val candidateSourceLabel = when (resolvedCandidate.source) {
        MusicSource.PLUGIN -> resolvedCandidate.platformData["pluginName"]
            ?.takeIf(String::isNotBlank)
            ?: resolvedCandidate.pluginId?.takeIf(String::isNotBlank)
            ?: resolvedCandidate.source.displayName
        else -> resolvedCandidate.source.displayName
    }
    val candidateStreamType = resolvedCandidate.platformData["pluginStreamType"]
        ?: resolvedCandidate.platformData["qishui_stream_type"]
        ?: resolvedCandidate.platformData["mime_type"]

    val cleanedHostData = platformData.filterKeys { key ->
        !key.startsWith("playback_actual_") &&
            key != PLAYBACK_REQUESTED_QUALITY_KEY &&
            key != PLAYBACK_RESOLVED_QUALITY_KEY &&
            key != PLAYBACK_QUALITY_LABEL_KEY &&
            key != PLAYBACK_QUALITY_BITRATE_KEY &&
            key != PLAYBACK_QUALITY_CAP_KEY &&
            key != PLAYBACK_AVAILABLE_QUALITIES_KEY &&
            key != PLAYBACK_UNAVAILABLE_QUALITIES_KEY &&
            key != PLAYBACK_ENTITLEMENT_DENIED_KEY &&
            key != "private_playback_account" &&
            key != "playback_offline_cache_key" &&
            key != "playback_offline_cache_bytes" &&
            key != "pluginStreamType" &&
            key != "qishui_stream_type" &&
            key != "unplayable_reason"
    }
    val overlaidData = buildMap {
        putAll(cleanedHostData)
        put(PLAYBACK_ACTUAL_SOURCE_KEY, resolvedCandidate.source.name)
        resolvedCandidate.pluginId?.takeIf(String::isNotBlank)?.let { put(PLAYBACK_ACTUAL_PLUGIN_ID_KEY, it) }
        put(PLAYBACK_ACTUAL_SOURCE_LABEL_KEY, candidateSourceLabel)
        resolvedCandidate.remoteId?.takeIf(String::isNotBlank)?.let { put(PLAYBACK_ACTUAL_REMOTE_ID_KEY, it) }
        if (resolvedCandidate.isLocal) {
            put(PLAYBACK_ACTUAL_LOCAL_ID_KEY, resolvedCandidate.id.toString())
        }
        candidateStreamType?.takeIf(String::isNotBlank)?.let { put(PLAYBACK_ACTUAL_STREAM_TYPE_KEY, it) }
        put(PLAYBACK_ACTUAL_MATCHED_TITLE_KEY, resolvedCandidate.title)
        put(PLAYBACK_ACTUAL_MATCHED_ARTIST_KEY, resolvedCandidate.artist)
        put(PLAYBACK_ACTUAL_MODE_KEY, mode)
        // Preserve private-playback account marker so private alternate streams never enter
        // offline disk cache or bypass private-account revocation when disabled.
        resolvedCandidate.platformData["private_playback_account"]?.takeIf(String::isNotBlank)?.let {
            put("private_playback_account", it)
        }
        // Carry candidate's resolved quality metadata for transparent quality display.
        for (qualityKey in listOf(
            PLAYBACK_REQUESTED_QUALITY_KEY,
            PLAYBACK_RESOLVED_QUALITY_KEY,
            PLAYBACK_QUALITY_LABEL_KEY,
            PLAYBACK_QUALITY_BITRATE_KEY,
            PLAYBACK_QUALITY_CAP_KEY,
            PLAYBACK_AVAILABLE_QUALITIES_KEY,
            PLAYBACK_UNAVAILABLE_QUALITIES_KEY,
        )) {
            resolvedCandidate.platformData[qualityKey]?.takeIf(String::isNotBlank)?.let { put(qualityKey, it) }
        }
    }
    val effectiveDuration = resolvedCandidate.durationMs.takeIf { it > 0L } ?: durationMs
    return copy(
        durationMs = effectiveDuration,
        remoteStreamUrl = candidateStreamUrl,
        remoteHeaders = resolvedCandidate.remoteHeaders,
        qishuiPlayback = resolvedCandidate.qishuiPlayback?.boundToMediaId(stableKey),
        isTrial = resolvedCandidate.isTrial,
        platformData = overlaidData,
    )
}

/** Strips any cross-source audio overlay so the track resolves cleanly against its original source. */
internal fun Song.withoutAlternateAudioSource(): Song = copy(
    remoteStreamUrl = null,
    remoteHeaders = emptyMap(),
    qishuiPlayback = null,
    isTrial = false,
    platformData = platformData.filterKeys { key ->
        !key.startsWith("playback_actual_") &&
            key != PLAYBACK_REQUESTED_QUALITY_KEY &&
            key != PLAYBACK_RESOLVED_QUALITY_KEY &&
            key != PLAYBACK_QUALITY_LABEL_KEY &&
            key != PLAYBACK_QUALITY_BITRATE_KEY &&
            key != PLAYBACK_QUALITY_CAP_KEY &&
            key != PLAYBACK_AVAILABLE_QUALITIES_KEY &&
            key != PLAYBACK_UNAVAILABLE_QUALITIES_KEY &&
            key != PLAYBACK_ENTITLEMENT_DENIED_KEY &&
            key != "private_playback_account" &&
            key != "playback_offline_cache_key" &&
            key != "playback_offline_cache_bytes" &&
            key != "pluginStreamType" &&
            key != "qishui_stream_type"
    },
)

/**
 * Compact persisted mapping remembering a user's chosen audio source for a specific host song
 * (`originalStableKey -> PreferredAudioSourceRecord`). Stored in Settings DataStore as bounded JSON.
 */
@Serializable
@Immutable
internal data class PreferredAudioSourceRecord(
    val source: String,
    val pluginId: String? = null,
    val remoteId: String? = null,
    val localId: Long? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val sourceLabel: String = "",
    val hints: Map<String, String> = emptyMap(),
    val updatedAtMs: Long = 0L,
) {
    val musicSource: MusicSource?
        get() = MusicSource.entries.firstOrNull { it.name == source }

    /** Reconstructs a candidate [Song] usable by [RemoteMusicRepository.resolvePlayback] or local lookup. */
    fun toCandidateSong(): Song? {
        val resolvedSource = musicSource ?: return null
        val candidateId = localId ?: remoteId?.toLongOrNull() ?: (source.hashCode().toLong() shl 32)
        val mergedData = buildMap {
            putAll(hints)
            if (resolvedSource == MusicSource.PLUGIN) {
                if (sourceLabel.isNotBlank()) put("pluginName", sourceLabel)
                pluginId?.takeIf(String::isNotBlank)?.let { put("pluginId", it) }
            }
        }
        return Song(
            id = candidateId,
            title = title,
            artist = artist,
            album = album,
            albumId = 0L,
            durationMs = durationMs,
            path = null,
            dateAddedSec = 0L,
            track = 0,
            source = resolvedSource,
            remoteId = remoteId,
            platformData = mergedData,
            pluginId = pluginId,
        )
    }

    companion object {
        private val ESSENTIAL_HINT_KEYS = setOf(
            "songmid", "songid", "media_mid", "strMediaMid", "album_audio_id", "hash", "sqhash",
            "highhash", "hash_flac", "hash_high", "hash_320", "hash_128", "ogg_320_hash", "ogg_128_hash",
            "file_hash", "sq_hash", "hq_hash", "res_hash",
            "emixsongid", "mixsongid", "album_id", "track_id", "rid", "musicrid", "pluginName", "pluginId",
            "pluginTrackJson", "pluginRawId", "bvid", "cid", "aid",
        )

        fun fromCandidate(candidate: Song, nowMs: Long = System.currentTimeMillis()): PreferredAudioSourceRecord {
            val label = when (candidate.source) {
                MusicSource.PLUGIN -> candidate.platformData["pluginName"]?.takeIf(String::isNotBlank)
                    ?: candidate.pluginId?.takeIf(String::isNotBlank)
                    ?: candidate.source.displayName
                else -> candidate.source.displayName
            }
            val essentialHints = candidate.platformData.filterKeys { key ->
                key in ESSENTIAL_HINT_KEYS || key.startsWith("kugou_") || key.startsWith("qq_") || key.startsWith("plugin")
            }.filterValues { it.length <= 512 }.entries.take(16).associate { it.key to it.value }
            return PreferredAudioSourceRecord(
                source = candidate.source.name,
                pluginId = candidate.pluginId,
                remoteId = candidate.remoteId,
                localId = if (candidate.isLocal) candidate.id else null,
                title = candidate.title,
                artist = candidate.artist,
                album = candidate.album,
                durationMs = candidate.durationMs,
                sourceLabel = label,
                hints = essentialHints,
                updatedAtMs = nowMs,
            )
        }
    }
}

internal object PreferredAudioSourceCodec {
    internal const val MAX_ENTRIES = 240
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun decode(raw: String?): Map<String, PreferredAudioSourceRecord> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, PreferredAudioSourceRecord>>(raw)
                .filterKeys(String::isNotBlank)
                .filterValues { it.musicSource != null }
        }.getOrDefault(emptyMap())
    }

    fun encode(map: Map<String, PreferredAudioSourceRecord>): String {
        if (map.isEmpty()) return ""
        val trimmed = if (map.size <= MAX_ENTRIES) {
            map
        } else {
            map.entries.sortedByDescending { it.value.updatedAtMs }.take(MAX_ENTRIES).associate { it.key to it.value }
        }
        return runCatching { json.encodeToString(trimmed) }.getOrDefault("")
    }
}

/** Match candidate displayed inside the cross-source audio switcher sheet. */
@Immutable
internal data class CrossSourceMatchCandidate(
    val candidateSong: Song,
    val sourceLabel: String,
    val score: Float,
    val isLoggedInSource: Boolean,
    val durationDiffMs: Long?,
    val isCurrentlyActive: Boolean = false,
) {
    val stableCandidateKey: String
        get() = "${candidateSong.sourceIdentity}:${candidateSong.remoteId ?: candidateSong.id}"
}
