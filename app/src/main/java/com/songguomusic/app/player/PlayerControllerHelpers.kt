@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.songguomusic.app.player

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.metadata.MetadataRenderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.songguomusic.app.network.NetworkQualityAdvisor
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.data.db.RecentDao
import com.songguomusic.app.data.db.RecentPlayEntity
import com.songguomusic.app.data.model.CrossSourceMatchCandidate
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_STREAM_TYPE_KEY
import com.songguomusic.app.data.model.PreferredAudioSourceRecord
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_CAP_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioRemoteId
import com.songguomusic.app.data.model.actualAudioSource
import com.songguomusic.app.data.model.actualAudioSourceLabel
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.effectiveAudioSource
import com.songguomusic.app.data.model.entitlementDeniedPlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.data.model.mergeEntitlementDeniedQualities
import com.songguomusic.app.data.model.mergePlaybackQualityAvailability
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.playbackQualityCap
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.playbackQualityRank
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.supportsPlaybackQuality
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.model.withoutAlternateAudioSource
import com.songguomusic.app.data.remote.PlaybackFailureKind
import com.songguomusic.app.data.remote.hasFreshNeteaseQualityCatalog
import com.songguomusic.app.data.remote.withNeteaseAvailabilityFrom
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.listening.ListeningTrackMetadata
import com.songguomusic.app.data.remote.NETEASE_PERSONAL_FM_PLAYLIST_KEY
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.player.listening.*
import com.songguomusic.app.player.history.HistoryPlaybackGuard
import com.songguomusic.app.player.history.HistoryReplayEngine
import com.songguomusic.app.player.history.historyReplayDayQueueSource
import com.songguomusic.app.player.history.historyReplayTrackMatches
import com.songguomusic.app.player.history.planHistorySingleReplay
import com.songguomusic.app.player.history.restoredHistoryReplayDay
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.data.prefs.recentQueueSourceKey
import com.songguomusic.app.data.prefs.recentSourceKey
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import com.songguomusic.app.data.prefs.MAX_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.local.resolveSavedPlaybackQueue
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.ui.components.warmPlayerAndSharedArtwork
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.usesPrivatePlaybackAccount
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.player.fusion.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId
import java.security.MessageDigest
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton


/** Stateless constants, audio attributes, neighbor cache keys, and MediaItem mapping for PlayerController. */
internal const val TAG = "SongguoMusic"
internal const val NEIGHBOR_AUDIO_MAX_AGE_MS = 5 * 60_000L
internal const val NEIGHBOR_AUDIO_MAX_RESOLUTIONS = 12
internal const val NEIGHBOR_AUDIO_START_BUFFER_MS = 5_000L
internal const val NEIGHBOR_AUDIO_YIELD_BUFFER_MS = 2_500L
internal const val BACKGROUND_PLAYING_INTERVAL_MS = 4_500L
internal const val PROGRESS_PERSIST_INTERVAL_MS = 15_000L
internal const val BACKGROUND_PROGRESS_PERSIST_INTERVAL_MS = 60_000L
internal const val MAX_ONLINE_REFRESH_ATTEMPTS = 3
internal fun buildMusicAudioAttributes(pureSpatialBypass: Boolean): AudioAttributes =
    AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setSpatializationBehavior(
            if (pureSpatialBypass) C.SPATIALIZATION_BEHAVIOR_NEVER
            else C.SPATIALIZATION_BEHAVIOR_AUTO,
        )
        .build()

internal fun Song.canPrefetchNeighborAudio(): Boolean =
    !isLocal && source != MusicSource.SPOTIFY && !isTrial && qishuiPlayback == null && !usesPrivatePlaybackAccount &&
        externalPlaybackUri.isNullOrBlank() && durationMs > 0L

internal fun Song.neighborAudioIdentity(): String = "$stableKey\u0000${platformData["album_audio_id"].orEmpty()}"

internal fun neighborAudioKey(song: Song, authority: String): String? {
    song.platformData[PLAYBACK_OFFLINE_CACHE_KEY]
        ?.takeIf { isAudioDiskCacheKey(it) && song.remoteStreamUrl?.startsWith("$OFFLINE_CACHE_URI_SCHEME://") == true }
        ?.let { return it }
    if (!song.canPrefetchNeighborAudio()) return null
    val raw = song.remoteStreamUrl ?: return null
    val parsed = raw.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() } ?: return null
    val streamType = (if (song.isUsingAlternateAudioSource) {
        song.platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY]
    } else {
        song.platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY]
            ?: song.platformData["pluginStreamType"]
            ?: song.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY]
    }).orEmpty().lowercase()
    val ext = parsed.encodedPath.lowercase().substringAfterLast('.', "")
    if (ext in setOf("m3u", "m3u8", "mpd", "ism", "isml") ||
        streamType in setOf("hls", "dash", "smoothstreaming", "m3u8", "mpd", "application/vnd.apple.mpegurl", "application/dash+xml")) return null
    // Key by stable track identity + account authority + quality + container extension (omitting
    // rotating CDN mirrors & ephemeral query tokens!) so streamed bytes written to SimpleCache
    // stay reusable across Next -> Prev revisits, replays, and signed URL refreshes.
    val safeExt = ext.takeIf { it.length in 2..5 }.orEmpty()
    val fingerprint = accountFingerprint(
        song.neighborAudioIdentity(),
        song.actualAudioSource?.name.orEmpty(),
        song.actualAudioRemoteId.orEmpty(),
        authority,
        song.requestedPlaybackQuality?.name.orEmpty(),
        song.resolvedPlaybackQuality?.name.orEmpty(),
        song.platformData[PLAYBACK_QUALITY_BITRATE_KEY].orEmpty(),
        streamType,
        safeExt,
    )
    return STREAM_AUDIO_CACHE_KEY_PREFIX + fingerprint
}

internal fun accountFingerprint(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        digest.update(0.toByte())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

@UnstableApi
internal fun Song.toMediaItem(neighborCacheKey: String? = null): MediaItem {
    val activeSource = effectiveAudioSource
    val transportHeaders = remoteHeaders.takeIf {
        activeSource == MusicSource.PLUGIN ||
            (activeSource == MusicSource.QISHUI && qishuiPlayback != null) ||
            ((activeSource == MusicSource.QISHUI || activeSource == MusicSource.BODIAN) && it.isNotEmpty()) ||
            (isUsingAlternateAudioSource && it.isNotEmpty())
    }
    return MediaItem.Builder()
        .setMediaId(stableKey)
        .setUri(contentUri)
        .setCustomCacheKey(neighborCacheKey)
        .setTag(
            transportHeaders
                // Even an expired grant must stay on the DRM path. The callback rechecks scope and expiry.
                ?.let { headers ->
                    PlaybackHttpRequest(headers, qishuiPlayback?.takeIf { activeSource == MusicSource.QISHUI })
                }
                ?: qishuiPlayback?.takeIf { activeSource == MusicSource.QISHUI }?.let { grant ->
                    PlaybackHttpRequest(emptyMap(), grant)
                },
        )
        .setMimeType(
            pluginStreamMimeType(
                if (isUsingAlternateAudioSource) {
                    platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY]
                } else {
                    platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY]
                        ?: platformData["pluginStreamType"]
                        ?: platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY]
                },
            ),
        )
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(albumArtUri)
                .setExtras(android.os.Bundle().apply { putString(SYSTEM_FAVORITE_ROW_KEY, platformRowKey()) })
                .build()
        )
        .build()
}
