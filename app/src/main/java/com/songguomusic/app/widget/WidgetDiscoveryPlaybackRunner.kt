package com.songguomusic.app.widget

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.remote.BodianDiscoveryMode
import com.songguomusic.app.data.remote.KUGOU_GUESS_LIKE_PLAYLIST_KEY
import com.songguomusic.app.data.remote.NETEASE_PERSONAL_FM_PLAYLIST_KEY
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformDiscoveryRepository
import com.songguomusic.app.data.remote.QQ_GUESS_LIKE_PLAYLIST_KEY
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/**
 * Executes Discovery desktop widget quick-play commands (Roam / Brush / Heartbeat / GuessLike)
 * directly from [com.songguomusic.app.player.PlaybackService], including cold process starts.
 */
@OptIn(UnstableApi::class)
@Singleton
class WidgetDiscoveryPlaybackRunner @Inject constructor(
    private val playerController: PlayerController,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformDiscoveryRepository: PlatformDiscoveryRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
) {
    companion object {
        private const val TAG = "WidgetDiscoveryRunner"
        private const val NETEASE_HEARTBEAT_KEY = "NETEASE:HEARTBEAT"
    }

    private val mutex = Mutex()

    suspend fun runRoam(source: MusicSource): Boolean {
        if (!mutex.tryLock()) return false
        return try {
            when (source) {
                MusicSource.QQ -> runQqBrush()
                MusicSource.KUGOU -> runKugouBrush()
                MusicSource.BODIAN -> runBodianMode(BodianDiscoveryMode.PRIVATE_RECOMMEND)
                else -> runNeteasePersonalFm()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Log.w(TAG, "Widget roam playback failed ($source): ${t.message}")
            AppNoticeCenter.post(t.message ?: "启动漫游播放失败")
            false
        } finally {
            mutex.unlock()
        }
    }

    suspend fun runHeartbeat(source: MusicSource): Boolean {
        if (!mutex.tryLock()) return false
        return try {
            when (source) {
                MusicSource.QQ -> runQqGuessLike()
                MusicSource.KUGOU -> runKugouGuessLike()
                MusicSource.BODIAN -> runBodianMode(BodianDiscoveryMode.FRESH_EXPLORE)
                else -> runNeteaseHeartbeat()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Log.w(TAG, "Widget heartbeat playback failed ($source): ${t.message}")
            AppNoticeCenter.post(t.message ?: "启动心动播放失败")
            false
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun runNeteasePersonalFm(): Boolean {
        if (playerController.queuePlaylistKey.value == NETEASE_PERSONAL_FM_PLAYLIST_KEY) {
            playerController.togglePlay()
            return true
        }
        val songs = neteaseAccountRepository.loadPersonalFm(batches = 3)
        currentCoroutineContext().ensureActive()
        return startModeQueue(songs, "私人漫游", NETEASE_PERSONAL_FM_PLAYLIST_KEY)
    }

    private suspend fun runNeteaseHeartbeat(): Boolean {
        if (playerController.queuePlaylistKey.value == NETEASE_HEARTBEAT_KEY) {
            playerController.togglePlay()
            return true
        }
        val preferredSeed = playerController.currentSong.value
            ?.takeIf { it.source == MusicSource.NETEASE }
            ?.neteaseServiceId()
        val songs = neteaseAccountRepository.loadHeartbeatSongs(preferredSeedSongId = preferredSeed)
        currentCoroutineContext().ensureActive()
        return startModeQueue(songs, "心动模式", NETEASE_HEARTBEAT_KEY)
    }

    private suspend fun runQqBrush(): Boolean {
        runCatching { platformDiscoveryRepository.restoreDiskCaches() }
        val selection = platformDiscoveryRepository.qqBrushSelection.value
        if (playerController.queuePlaylistKey.value == selection.playlistKey) {
            playerController.togglePlay()
            return true
        }
        val songs = platformDiscoveryRepository.loadQqBrushSongs(selection, firstPlay = true)
        currentCoroutineContext().ensureActive()
        return startModeQueue(songs, "QQ 刷歌 · ${selection.label}", selection.playlistKey)
    }

    private suspend fun runQqGuessLike(): Boolean {
        if (playerController.queuePlaylistKey.value == QQ_GUESS_LIKE_PLAYLIST_KEY) {
            playerController.togglePlay()
            return true
        }
        val songs = platformDiscoveryRepository.loadQqGuessLikeSongs(firstPlay = true)
        currentCoroutineContext().ensureActive()
        return startModeQueue(songs, "猜你喜欢", QQ_GUESS_LIKE_PLAYLIST_KEY)
    }

    private suspend fun runKugouBrush(): Boolean {
        runCatching { platformDiscoveryRepository.restoreDiskCaches() }
        val selection = platformDiscoveryRepository.kugouBrushSelection.value
        if (playerController.queuePlaylistKey.value == selection.playlistKey) {
            playerController.togglePlay()
            return true
        }
        val songs = platformDiscoveryRepository.loadKugouBrushSongs(selection)
        currentCoroutineContext().ensureActive()
        return startModeQueue(songs, "酷狗刷歌 · ${selection.displayLabel}", selection.playlistKey)
    }

    private suspend fun runKugouGuessLike(): Boolean {
        if (playerController.queuePlaylistKey.value == KUGOU_GUESS_LIKE_PLAYLIST_KEY) {
            playerController.togglePlay()
            return true
        }
        val songs = platformDiscoveryRepository.loadKugouGuessLikeSongs()
        currentCoroutineContext().ensureActive()
        return startModeQueue(songs, "猜你喜欢", KUGOU_GUESS_LIKE_PLAYLIST_KEY)
    }

    private suspend fun runBodianMode(mode: BodianDiscoveryMode): Boolean {
        if (playerController.queuePlaylistKey.value == mode.playlistKey) {
            playerController.togglePlay()
            return true
        }
        val songs = platformDiscoveryRepository.loadBodianModeSongs(mode, nextPage = false)
        currentCoroutineContext().ensureActive()
        return startModeQueue(songs, mode.title, mode.playlistKey)
    }

    private suspend fun startModeQueue(
        songs: List<Song>,
        label: String,
        playlistKey: String,
    ): Boolean {
        val first = songs.firstOrNull() ?: error("${label}暂无可播放歌曲")
        playerController.warmTrackForPlayback(first)
        val resolution = remoteMusicRepository.resolvePlayback(first)
        currentCoroutineContext().ensureActive()
        if (resolution.externalStarted) return false
        val coverUrl = first.remoteArtworkUrl
        val playable = resolution.song
        if (playable == null) {
            return playerController.playAfterUnavailable(
                songs = songs,
                index = 0,
                failure = resolution,
                source = label,
                playlistKey = playlistKey,
                playlistArtworkUrl = coverUrl,
            )
        }
        val started = playerController.playOnlineQueue(
            songs = songs,
            startIndex = 0,
            playableCurrent = playable,
            source = label,
            playlistKey = playlistKey,
            playlistArtworkUrl = coverUrl,
        )
        if (started) resolution.message?.let { AppNoticeCenter.post(it) }
        return started
    }
}
