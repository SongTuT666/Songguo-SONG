package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.ui.motion.contentArrival
import com.songguomusic.app.ui.motion.LocalSongPlayerOrigins

import androidx.compose.foundation.layout.only

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.hasPlatformFavoriteKey
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.belongsToQishuiLibrary
import com.songguomusic.app.data.remote.QISHUI_LIBRARY_ITEM_MISSING
import com.songguomusic.app.data.remote.QishuiLibraryItemMissing
import com.songguomusic.app.data.remote.credentialGenerationOrNull
import com.songguomusic.app.data.remote.qishuiTrackListNote
import com.songguomusic.app.data.remote.validQishuiId
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.conflictsWithQishuiPlaylist
import com.songguomusic.app.player.queuePlaybackUnavailableReason
import com.songguomusic.app.player.resolvedQueueSong
import com.songguomusic.app.player.deniesQqVip
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Each appearance of an account gets a new object so callbacks cannot survive a switch away and back.
internal class PlaylistPageAccount(val owner: String?, val credentialGeneration: String? = null) {
    fun matches(other: PlaylistPageAccount): Boolean =
        owner == other.owner && credentialGeneration == other.credentialGeneration
}

internal fun PlaylistPageAccount.qishuiEntryProblem(openedFor: PlaylistPageAccount?): String? = when {
    credentialGeneration.isNullOrBlank() -> "请登录汽水音乐后重新打开"
    !validQishuiId(owner.orEmpty()) -> "尚未取得汽水账号资料，请返回音乐库刷新"
    openedFor == null || !matches(openedFor) -> "汽水账号已切换，请返回音乐库重新打开"
    else -> null
}

internal fun PlatformPlaylist.qishuiDetailCountLabel(): String {
    val readCount = qishuiTracks?.size
    return when {
        readCount != null && readCount > 0 && qishuiTrackListNote != null ->
            if (trackCount > readCount) "已读取 $readCount / $trackCount 首" else "已读取 $readCount 首"
        trackCount >= 0 -> "$trackCount 首"
        readCount != null && qishuiTrackListNote == null -> "$readCount 首"
        else -> "曲数未提供"
    }
}

private class PlaylistAddSelection(val songs: List<Song>, val batch: Boolean)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltViewModel
class PlatformPlaylistViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    savedStateHandle: SavedStateHandle,
    private val accountRepository: PlatformAccountRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {
    private val source = MusicSource.valueOf(checkNotNull(savedStateHandle["source"]))
    private val playlistId: String = checkNotNull(savedStateHandle["playlistId"])
    internal val unavailablePlaylistMessage = if (source == MusicSource.QISHUI) QISHUI_LIBRARY_ITEM_MISSING else "歌单不可用，请确认账号登录状态"
    private val openedAt = savedStateHandle.get<Long>("qishuiOpenedAt") ?: System.currentTimeMillis().also {
        if (source == MusicSource.QISHUI) savedStateHandle["qishuiOpenedAt"] = it
    }
    private var qishuiEntryAccount: PlaylistPageAccount? = if (source == MusicSource.QISHUI) {
        val owner = savedStateHandle.get<String>("qishuiOwner")
        val generation = savedStateHandle.get<String>("qishuiGeneration")
        if (owner == null && generation == null) null else PlaylistPageAccount(owner, generation)
    } else null
    private var loadRequest = 0L
    private var writableRequest = 0L
    private val playlistSession = accountRepository.playlistSession(source, playlistId)
    private val pageAccounts = (if (source == MusicSource.PLUGIN) {
        accountRepository.playlistAccountOwner(source, playlistId).map { PlaylistPageAccount(it) }
    } else {
        playlistSession.map { session ->
            val active = session?.takeIf { it.loggedIn }
            PlaylistPageAccount(active?.userId, active?.credentialGenerationOrNull?.takeIf { source == MusicSource.QQ || source == MusicSource.QISHUI })
        }
    }).distinctUntilChanged(PlaylistPageAccount::matches)
    internal val pageAccount = MutableStateFlow<PlaylistPageAccount?>(null)
    val playlist = MutableStateFlow<PlatformPlaylist?>(null)
    val songs = MutableStateFlow<List<Song>>(emptyList())
    internal val displaySongs = if (source == MusicSource.QQ) remoteMusicRepository.withQqPlaybackBadges(songs) else songs
    internal suspend fun readMissingQqPrice(song: Song, page: PlaylistPageAccount) {
        val owner = page.owner ?: return
        if (pageAccount.value === page) remoteMusicRepository.readMissingQqPlaylistPrice(song, owner, page.credentialGeneration)
    }

    val loading = MutableStateFlow(true)
    val refreshing = MutableStateFlow(false)
    val resolvingIndex = MutableStateFlow<Int?>(null)
    val notice = MutableStateFlow<String?>(null)
    val loadError = MutableStateFlow<String?>(null)
    val cachedRefreshError = accountRepository.playlistRefreshState(source, playlistId).map { state ->
        if (!state.isRefreshing && state.errorMessage != null) "${source.displayName}歌单刷新失败，请重试" else null
    }.distinctUntilChanged()
    internal fun favoriteLookup(owner: String?, favoritePlaylist: Boolean): Flow<(Song) -> Boolean?> = when (source) {
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI -> accountRepository.favoriteSnapshots
            .map { it[source] }.distinctUntilChanged().map { snapshot ->
                { song: Song -> snapshot?.lookup(song, owner) }
            }
        MusicSource.PLUGIN -> accountRepository.pluginFavoriteRevision.map {
            { song: Song ->
                if (owner == null || accountRepository.pluginSongAccountOwner(song) != owner) null
                else accountRepository.cachedLiked(song).takeIf { accountRepository.pluginSongAccountOwner(song) == owner }
            }
        }
        else -> accountRepository.likedKeys.map { liked ->
            { song: Song -> favoritePlaylist || song.hasPlatformFavoriteKey(liked) }
        }
    }
    val writablePlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    val playlistsLoading = MutableStateFlow(false)
    val playlistsError = MutableStateFlow<String?>(null)
    val deletingPlaylist = MutableStateFlow(false)
    val batchBusy = MutableStateFlow(false)
    val accountAvatarUrl = playlistSession
        .map { it?.takeIf { account -> account.loggedIn }?.avatarUrl.orEmpty() }
        .distinctUntilChanged()

    init {
        if (source != MusicSource.QISHUI) viewModelScope.launch {
            delay(420L)
            libraryHistory.recordPlaylist(source, playlistId)
        }
        viewModelScope.launch {
            var qishuiVisitRecorded = savedStateHandle.get<Boolean>("qishuiVisitRecorded") == true
            pageAccounts.collectLatest { account ->
                val switched = pageAccount.value != null
                ++loadRequest
                ++writableRequest
                pageAccount.value = account
                playlist.value = null
                songs.value = emptyList()
                loadError.value = null
                notice.value = null
                loading.value = false
                refreshing.value = false
                writablePlaylists.value = emptyList()
                playlistsError.value = null
                playlistsLoading.value = false
                resolvingIndex.value = null
                deletingPlaylist.value = false
                batchBusy.value = false
                if (source == MusicSource.QISHUI) {
                    if (qishuiEntryAccount == null) {
                        // Older routes carry only the ID. Bind them once, including a signed-out first appearance.
                        qishuiEntryAccount = account
                        savedStateHandle["qishuiOwner"] = account.owner.orEmpty()
                        savedStateHandle["qishuiGeneration"] = account.credentialGeneration.orEmpty()
                    }
                    account.qishuiEntryProblem(qishuiEntryAccount)?.let { message ->
                        loadError.value = message
                        return@collectLatest
                    }
                }
                if (account.owner == null) return@collectLatest
                load(forceRefresh = switched, refreshMetadata = switched)
                coroutineScope {
                    if (source == MusicSource.QISHUI && !qishuiVisitRecorded) launch {
                        delay(420L)
                        playlist.filterNotNull().first { it.id == playlistId && it.belongsToQishuiLibrary(account.owner, account.credentialGeneration) }
                        if (isCurrent(account)) {
                            libraryHistory.recordPlaylist(source, playlistId, account.owner, account.credentialGeneration, openedAt)
                            qishuiVisitRecorded = true
                            savedStateHandle["qishuiVisitRecorded"] = true
                        }
                    }
                    accountRepository.observePlaylistSongs(source, playlistId).collect { snapshot ->
                        if (snapshot.accountId != account.owner) return@collect
                        val cached = snapshot.value
                        if (cached != null) {
                            if (source == MusicSource.QISHUI && !cached.first.belongsToQishuiLibrary(account.owner, account.credentialGeneration)) return@collect
                            playlist.value = cached.first
                            songs.value = cached.second
                        } else if (source == MusicSource.QISHUI && snapshot.confirmedAbsentGeneration != null &&
                            snapshot.confirmedAbsentGeneration == account.credentialGeneration) {
                            playlist.value = null
                            songs.value = emptyList()
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            accountRepository.playlistMutations.collectLatest { mutation ->
                if (mutation.source == source && mutation.playlistId == playlistId && !batchBusy.value && !refreshing.value) load()
            }
        }
    }

    internal fun canRefreshAccount(account: PlaylistPageAccount?): Boolean =
        source != MusicSource.QISHUI || account != null && account.qishuiEntryProblem(qishuiEntryAccount) == null

    internal fun refresh() {
        if (loading.value || refreshing.value || batchBusy.value || deletingPlaylist.value || resolvingIndex.value != null) return
        load(forceRefresh = true, refreshMetadata = true, userRefresh = true)
    }

    private fun load(forceRefresh: Boolean = false, refreshMetadata: Boolean = false, userRefresh: Boolean = false) {
        val account = pageAccount.value?.takeIf { it.owner != null } ?: return
        if (!canRefreshAccount(account)) return
        val request = ++loadRequest
        loading.value = songs.value.isEmpty()
        refreshing.value = userRefresh
        loadError.value = null
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || request != loadRequest) return@launch
                val resolvedMeta = accountRepository.playlistMetadata(source, playlistId, forceRefresh = refreshMetadata)
                if (!isCurrent(account) || request != loadRequest) return@launch
                if (source == MusicSource.QISHUI) {
                    check(resolvedMeta.belongsToQishuiLibrary(account.owner, account.credentialGeneration)) { "汽水目录归属已变化" }
                    // Both directories publish their own rows and completeness notes through observePlaylistSongs.
                    return@launch
                }
                if (playlist.value == null) playlist.value = resolvedMeta
                accountRepository.loadPlaylistSongs(resolvedMeta, forceRefresh = forceRefresh, allowStaleOnFailure = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account) && request == loadRequest) {
                    if (error is QishuiLibraryItemMissing) return@launch
                    val message = playlistLoadErrorMessage(error, source.displayName)
                    loadError.value = message
                    notice.value = message
                    if (userRefresh || songs.value.isNotEmpty()) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (request == loadRequest) {
                    loading.value = false
                    refreshing.value = false
                }
            }
        }
    }

    private suspend fun isCurrent(account: PlaylistPageAccount): Boolean =
        account.matches(pageAccounts.first()) && pageAccount.value === account

    private fun accountForWrite(account: PlaylistPageAccount): String? = when (source) {
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.PLUGIN ->
            account.owner?.takeIf(String::isNotBlank) ?: error("请先登录${source.displayName}账号")
        MusicSource.QISHUI -> account.owner?.takeIf(String::isNotBlank)
        else -> null
    }

    private fun unavailablePlaybackReason(song: Song): String? =
        queuePlaybackUnavailableReason(song, song.conflictsWithQishuiPlaylist("${source.name}:$playlistId"))

    fun playAll(shuffle: Boolean? = null, onStarted: () -> Unit) {
        val index = collectionPlaybackStartIndex(songs.value.size, playerController.playMode.value, shuffle) ?: return
        play(index, shuffle, onStarted)
    }

    fun play(index: Int, shuffle: Boolean? = null, onStarted: () -> Unit) {
        if (resolvingIndex.value != null || batchBusy.value) return
        val snapshot = songs.value
        val song = snapshot.getOrNull(index) ?: return
        unavailablePlaybackReason(song)?.let { message ->
            AppNoticeCenter.post(message)
            return
        }
        val rowKey = song.platformRowKey()
        song.platformData["unplayable_reason"]?.takeUnless { song.source == MusicSource.QQ }?.let {
            notice.value = it
            return
        }
        val account = pageAccount.value ?: return
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                if (song.source == MusicSource.QQ) {
                    val rows = songs.value
                    if (rows.getOrNull(index)?.platformRowKey() != rowKey) return@launch
                    if (playerController.playQqQueueSelection(rows, index, playlist.value?.name ?: source.displayName,
                            playlistKey = "${source.name}:$playlistId", playlistArtworkUrl = playlist.value?.artworkUrl, shuffle = shuffle)) {
                        notice.value = null
                        onStarted()
                    }
                    return@launch
                }
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                val playable = resolution.song
                if (!isCurrent(account) || !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                val currentSongs = songs.value
                if (currentSongs.getOrNull(index)?.platformRowKey() != rowKey) return@launch
                if (playable == null) {
                    notice.value = resolution.message ?: "当前账号暂不支持播放这首歌"
                    return@launch
                }
                val sourceLabel = playlist.value?.name ?: source.displayName
                val started = playerController.playOnlineQueue(
                    songs = currentSongs,
                    startIndex = index,
                    playableCurrent = playable,
                    source = sourceLabel,
                    playlistKey = "${source.name}:$playlistId",
                    playlistArtworkUrl = playlist.value?.artworkUrl,
                    shuffle = shuffle,
                )
                if (started) {
                    resolution.message?.let { notice.value = it }
                    onStarted()
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    fun playNext(song: Song) {
        if (batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        unavailablePlaybackReason(song)?.let { AppNoticeCenter.post(it); return }
        val rowKey = song.platformRowKey()
        val index = songs.value.indexOfFirst { it.platformRowKey() == rowKey }.takeIf { it >= 0 } ?: return
        val account = pageAccount.value ?: return
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || songs.value.none { it.platformRowKey() == rowKey }) return@launch
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                if (!isCurrent(account) || songs.value.none { it.platformRowKey() == rowKey } ||
                    !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                val resolved = resolution.song
                if (resolved == null) {
                    val message = resolution.message ?: if (resolution.deniesQqVip(song, songs.value)) {
                        "当前 QQ 音乐账号没有这首歌的会员播放权益"
                    } else "当前歌曲暂时无法播放"
                    if (song.source == MusicSource.QQ) AppNoticeCenter.post(message, failure = true) else notice.value = message
                    return@launch
                }
                val playable = selectedPlaybackResult(song, resolved) ?: run {
                    AppNoticeCenter.post("QQ 音乐返回的播放资料与所选歌曲不符，请重试", failure = true)
                    return@launch
                }
                playerController.playNext(playable)
                val message = "《${song.title}》已设为下一首"
                if (song.source == MusicSource.QQ) AppNoticeCenter.post(message) else notice.value = message
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    private fun selectedPlaybackResult(row: Song, playable: Song): Song? =
        if (row.source == MusicSource.QQ) resolvedQueueSong(row, playable, songs.value) else playable

    internal fun containsDisplayedTracks(tracks: List<Song>): Boolean {
        if (tracks.size == 1) return displayedIndex(tracks.first()) != null
        val displayed = songs.value.mapTo(HashSet(), Song::platformRowKey)
        return tracks.all { it.platformRowKey() in displayed }
    }

    private fun displayedIndex(song: Song): Int? {
        val rowKey = song.platformRowKey()
        return songs.value.indexOfFirst { it.platformRowKey() == rowKey }.takeIf { it >= 0 }
    }

    internal fun remove(song: Song, account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account || batchBusy.value ||
            resolvingIndex.value != null || deletingPlaylist.value) return
        val target = playlist.value?.takeIf { it.canBatchRemoveSongs() && !it.favorite && it.matchesSource(song) } ?: return
        val index = displayedIndex(song) ?: return
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || displayedIndex(song) == null) return@launch
                accountRepository.removeFromPlaylist(target, song, expectedOwner = accountForWrite(account))
                if (isCurrent(account)) {
                    notice.value = if (source == MusicSource.PLUGIN) "已从《${target.name}》移除，歌单已刷新"
                        else "已从${source.displayName}云端移除，歌单已自动刷新"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) notice.value = error.message ?: "移除歌曲失败"
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    internal fun toggleFavorite(song: Song, account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account || batchBusy.value ||
            resolvingIndex.value != null || deletingPlaylist.value || playlist.value?.matchesSource(song) != true) return
        val index = displayedIndex(song) ?: return
        val sourceName = song.platformData["pluginName"] ?: song.source.displayName
        val favoriteName = if (song.source == MusicSource.PLUGIN) "${sourceName}喜欢的音乐" else "${sourceName}我喜欢"
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || displayedIndex(song) == null) return@launch
                if (source == MusicSource.QISHUI) check(!account.credentialGeneration.isNullOrBlank()) { "请重新确认汽水音乐登录状态" }
                val liked = accountRepository.toggleFavoriteFromUi(song, expectedOwner = accountForWrite(account),
                    expectedCredentialGeneration = account.credentialGeneration)
                if (!isCurrent(account)) return@launch
                val message = if (liked) "已添加到$favoriteName" else "已从${favoriteName}移除"
                notice.value = message
                AppNoticeCenter.post(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    notice.value = error.message ?: "${sourceName}红心操作失败"
                    AppNoticeCenter.postFailure("${sourceName}红心操作未完成", error)
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    internal fun loadWritablePlaylists(account: PlaylistPageAccount?, forceRefresh: Boolean = false) {
        if (account == null || pageAccount.value !== account) return
        val request = ++writableRequest
        val pluginId = playlist.value?.platformData?.get("pluginId")
        playlistsLoading.value = true
        playlistsError.value = null
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || request != writableRequest) return@launch
                check(source != MusicSource.PLUGIN || !pluginId.isNullOrBlank()) { "插件歌单来源无效" }
                val targets = accountRepository.loadPlaylists(source, forceRefresh = forceRefresh, pluginId = pluginId,
                    allowStaleOnFailure = false).filter { target ->
                    target.writable && target.source == source &&
                        (source != MusicSource.PLUGIN || target.platformData["pluginId"] == pluginId)
                }
                if (isCurrent(account) && request == writableRequest) writablePlaylists.value = targets
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account) && request == writableRequest) {
                    playlistsError.value = playlistLoadErrorMessage(error, source.displayName)
                }
            } finally {
                if (request == writableRequest) playlistsLoading.value = false
            }
        }
    }

    internal fun closeWritablePlaylists(account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account) return
        ++writableRequest
        playlistsLoading.value = false
        playlistsError.value = null
    }

    internal fun addToPlaylist(target: PlatformPlaylist, song: Song, account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account || batchBusy.value || resolvingIndex.value != null ||
            deletingPlaylist.value || target !in writablePlaylists.value || !target.matchesSource(song)) return
        val index = displayedIndex(song) ?: return
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || displayedIndex(song) == null) return@launch
                accountRepository.addToPlaylist(target, song, expectedOwner = accountForWrite(account))
                if (isCurrent(account)) {
                    notice.value = "已收藏到《${target.name}》"
                    AppNoticeCenter.post("已加入《${target.name}》")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    notice.value = error.message ?: "收藏到歌单失败"
                    AppNoticeCenter.post("未能加入《${target.name}》", failure = true)
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    internal fun playNextBatch(selected: List<Song>, account: PlaylistPageAccount?, onCompleted: () -> Unit) {
        if (account == null || pageAccount.value !== account || batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        val tracks = selected.distinctBy(Song::platformRowKey)
        if (tracks.isEmpty()) return
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        batchBusy.value = true
        viewModelScope.launch {
            val readySongs = mutableListOf<Song>()
            var firstBlockedReason: String? = null
            try {
                // Resolve in playlist order and commit only after the whole preparation remains valid.
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    if (!isCurrent(account)) return@launch
                    val unavailable = unavailablePlaybackReason(song)
                    if (unavailable != null) {
                        if (firstBlockedReason == null) firstBlockedReason = unavailable
                        continue
                    }
                    try {
                        val resolution = remoteMusicRepository.resolvePlayback(song)
                        val playable = resolution.song
                        if (playable == null) {
                            if (firstBlockedReason == null && resolution.deniesQqVip(song, songs.value)) {
                                firstBlockedReason = resolution.message ?: "当前 QQ 音乐账号没有这首歌的会员播放权益"
                            }
                            continue
                        }
                        selectedPlaybackResult(song, playable)?.let(readySongs::add)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Other selected songs can still be resolved legitimately.
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!isCurrent(account) || !containsDisplayedTracks(tracks)) return@launch
                if (!playerController.isHistoryPlaybackGuardCurrent(playerGuard)) {
                    notice.value = "播放状态已变化，未修改播放队列"
                    return@launch
                }
                if (readySongs.isNotEmpty()) playerController.playNextBatch(readySongs.toList())
                val summary = when (readySongs.size) {
                    0 -> "所选歌曲暂时无法播放，未修改播放队列"
                    tracks.size -> "已将 ${readySongs.size} 首歌曲按原顺序设为下一首"
                    else -> "已加入下一首 ${readySongs.size}/${tracks.size} 首，其余歌曲暂时无法播放"
                }
                if (firstBlockedReason != null) {
                    notice.value = null
                    AppNoticeCenter.post(if (readySongs.isEmpty()) firstBlockedReason else "$summary。$firstBlockedReason",
                        failure = readySongs.isEmpty())
                } else notice.value = summary
                if (readySongs.size == tracks.size) onCompleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent(account)) notice.value = "加入下一首未完成，请查看播放队列"
            } finally {
                if (pageAccount.value === account) batchBusy.value = false
            }
        }
    }

    internal fun addBatchToPlaylist(target: PlatformPlaylist, selected: List<Song>, account: PlaylistPageAccount?, onCompleted: () -> Unit) {
        mutateBatch(target, selected, account, removing = false, onCompleted = onCompleted)
    }

    internal fun removeBatch(target: PlatformPlaylist, selected: List<Song>, account: PlaylistPageAccount?, onCompleted: () -> Unit) {
        mutateBatch(target, selected, account, removing = true, onCompleted = onCompleted)
    }

    private fun mutateBatch(
        target: PlatformPlaylist,
        selected: List<Song>,
        account: PlaylistPageAccount?,
        removing: Boolean,
        onCompleted: () -> Unit,
    ) {
        if (account == null || pageAccount.value !== account || batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        val tracks = selected.distinctBy(Song::platformRowKey)
        if (tracks.isEmpty()) return
        if ((!removing && target !in writablePlaylists.value) || target.source != source || tracks.any { !target.matchesSource(it) } ||
            (removing && (!target.canBatchRemoveSongs() || target.id != playlistId))) {
            notice.value = "当前歌单不支持这项批量操作"
            return
        }
        batchBusy.value = true
        viewModelScope.launch {
            var completed = 0
            try {
                if (!isCurrent(account) || !containsDisplayedTracks(tracks)) return@launch
                val owner = account.owner
                if (owner.isNullOrBlank()) {
                    notice.value = "请先登录${target.source.displayName}账号"
                    return@launch
                }
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    if (!isCurrent(account)) return@launch
                    try {
                        // Captured songs retain stable identity even as cache updates remove rows.
                        if (removing) accountRepository.removeFromPlaylist(target, song, expectedOwner = owner)
                        else accountRepository.addToPlaylist(target, song, expectedOwner = owner)
                        currentCoroutineContext().ensureActive()
                        if (!isCurrent(account)) return@launch
                        completed++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Count only acknowledged operations; do not turn partial success into success.
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!isCurrent(account)) return@launch
                val action = if (removing && target.favorite) "取消收藏" else if (removing) "移除" else "收藏"
                val confirmation = if (target.source == MusicSource.PLUGIN) "" else "，云端已确认"
                val message = if (completed == tracks.size) {
                    if (removing && target.favorite) "已取消收藏 $completed 首歌曲$confirmation"
                    else if (removing) "已从《${target.name}》移除 $completed 首歌曲$confirmation"
                    else "已收藏 $completed 首歌曲到《${target.name}》$confirmation"
                } else {
                    "已$action $completed/${tracks.size} 首，其余 ${tracks.size - completed} 首未完成，请确认账号与歌单权限"
                }
                notice.value = message
                AppNoticeCenter.post(message, failure = completed != tracks.size)
                if (completed == tracks.size) onCompleted()
                if (completed > 0) load(forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent(account)) notice.value = "批量操作未完成，已确认 $completed/${tracks.size} 首"
            } finally {
                if (pageAccount.value === account) batchBusy.value = false
            }
        }
    }

    fun clearNotice() { notice.value = null }

    internal fun deletePlaylist(account: PlaylistPageAccount?, onDeleted: () -> Unit) {
        if (account == null || pageAccount.value !== account || deletingPlaylist.value || batchBusy.value) return
        val target = playlist.value ?: run {
            notice.value = "该平台歌单不可删除"
            return
        }
        if (!canDeletePlatformPlaylist(
                source = target.source,
                playlistId = target.id,
                platformData = target.platformData,
                owned = target.owned,
                writable = target.writable,
                favorite = target.favorite,
            )
        ) {
            notice.value = "该平台歌单不可删除"
            return
        }
        deletingPlaylist.value = true
        viewModelScope.launch {
            try {
                if (!isCurrent(account)) return@launch
                accountRepository.deletePlaylist(target.source, target.id, expectedOwner = accountForWrite(account))
                if (isCurrent(account)) onDeleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) notice.value = error.message ?: "删除${target.source.displayName}歌单失败"
            } finally {
                if (pageAccount.value === account) deletingPlaylist.value = false
            }
        }
    }
}

@Composable
fun PlatformPlaylistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: PlatformPlaylistViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val songs by viewModel.displaySongs.collectAsStateWithLifecycle(initialValue = viewModel.songs.value)
    val account = viewModel.pageAccount.collectAsStateWithLifecycle().value
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val songArrival = Modifier.contentArrival(viewModel, hasContent = songs.isNotEmpty(), loading = loading && !refreshing)
    val requestError by viewModel.loadError.collectAsStateWithLifecycle()
    val cachedRefreshError by viewModel.cachedRefreshError.collectAsStateWithLifecycle(initialValue = null)
    val loadError = requestError ?: cachedRefreshError.takeIf { account?.owner != null && !loading && !refreshing }
    val trackListNote = playlist?.takeIf { it.source == MusicSource.QISHUI }?.qishuiTrackListNote
    val emptyTrackMessage = if (songs.isEmpty()) listOfNotNull(trackListNote, loadError).distinct().takeIf { it.isNotEmpty() }
        ?.joinToString("\n") else loadError
    val resolvingIndexState = viewModel.resolvingIndex.collectAsStateWithLifecycle()
    val favoritePlaylist = playlist?.favorite == true
    val isSongFavorite by key(viewModel, account, favoritePlaylist) {
        remember { viewModel.favoriteLookup(account?.owner, favoritePlaylist) }
            .collectAsStateWithLifecycle(initialValue = { _: Song -> null })
    }
    val anyResolving by remember(resolvingIndexState) { derivedStateOf { resolvingIndexState.value != null } }
    val writablePlaylists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val playlistsError by viewModel.playlistsError.collectAsStateWithLifecycle()
    val deletingPlaylist by viewModel.deletingPlaylist.collectAsStateWithLifecycle()
    val batchBusyState = viewModel.batchBusy.collectAsStateWithLifecycle()
    val batchBusy by batchBusyState
    val accountAvatarUrl by viewModel.accountAvatarUrl.collectAsStateWithLifecycle(initialValue = "")
    val accountAvatarUri = remember(accountAvatarUrl) {
        accountAvatarUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val selection = rememberPlaylistBatchSelection(songs, resetKey = account)
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember(account) { mutableStateOf<PlaylistAddSelection?>(null) }
    var batchUnfavoriteTarget by remember(account) { mutableStateOf<Pair<PlatformPlaylist, List<Song>>?>(null) }
    var showDeletePlaylistConfirm by rememberSaveable(account) { mutableStateOf(false) }
    fun openPicker(selected: List<Song>, batch: Boolean) {
        if (account == null || viewModel.pageAccount.value !== account || selected.isEmpty() || !viewModel.containsDisplayedTracks(selected)) return
        addTarget = PlaylistAddSelection(selected.toList(), batch)
        viewModel.loadWritablePlaylists(account)
    }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleSongs = remember(songs, searchQuery) { playlistVisibleSongs(songs, searchQuery) }
    val rowKeys = remember(songs) { songCollectionRowKeys(songs) }
    val canDeletePlaylist = playlist?.let { current ->
        canDeletePlatformPlaylist(
            source = current.source,
            playlistId = current.id,
            platformData = current.platformData,
            owned = current.owned,
            writable = current.writable,
            favorite = current.favorite,
        )
    } == true
    val operationBusy = batchBusy || anyResolving || deletingPlaylist
    val accountCanRefresh = viewModel.canRefreshAccount(account)
    val refreshEnabled = accountCanRefresh && (refreshing || !loading && !selection.active && !operationBusy)
    val playAll = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        if (viewModel.pageAccount.value === account) viewModel.playAll(onStarted = onOpenCollectionPlayer)
    }
    val shuffle = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        if (viewModel.pageAccount.value === account) viewModel.playAll(shuffle = true, onStarted = onOpenCollectionPlayer)
    }
    val playerOrigins = LocalSongPlayerOrigins.current
    val hero = playlist?.let { current ->
        val countLabel = when {
            current.source == MusicSource.QISHUI -> current.qishuiDetailCountLabel()
            (current.platformData["unavailable_track_count"]?.toIntOrNull() ?: 0) > 0 -> "${songs.size} / ${current.trackCount} 首可用"
            else -> "${current.trackCount.takeIf { it > 0 } ?: songs.size} 首"
        }
        val heroDetails = listOfNotNull(countLabel, trackListNote?.takeIf { songs.isNotEmpty() },
            "刷新失败".takeIf { loadError != null && songs.isNotEmpty() }).joinToString(" · ")
        RemotePlaylistHeroSpec(
            artworkUri = current.artworkUrl.takeIf(String::isNotBlank)?.let(Uri::parse),
            fallbackSeed = "${current.source.name}:${current.id}",
            title = current.name,
            source = current.source,
            accountAvatarUri = accountAvatarUri,
            creatorLabel = current.creatorName,
            sourceSelection = musicSourceMarkSelection(current.source, current.platformData["pluginId"]),
            sourceLabel = current.platformData["pluginName"]?.takeIf(String::isNotBlank) ?: current.source.displayName,
            countLabel = heroDetails,
            favorite = current.favorite,
            canBatchRemove = current.canBatchRemoveSongs(),
            canRemoveFromCurrent = current.canBatchRemoveSongs() && !current.favorite,
        )
    }

    RemotePlaylistDetailScaffold(
        hero = hero,
        songs = songs,
        visibleSongs = visibleSongs,
        rowKeys = rowKeys,
        palette = palette,
        selection = selection,
        loading = loading,
        refreshing = refreshing,
        refreshEnabled = refreshEnabled,
        onRefresh = viewModel::refresh,
        backdropOwner = account?.credentialGeneration ?: account?.owner,
        songArrival = songArrival,
        searchActive = searchActive,
        searchQuery = searchQuery,
        onSearchActiveChange = { searchActive = it },
        onSearchQueryChange = { searchQuery = it },
        onBack = onBack,
        overflowActions = buildList {
            if (playlist?.source != MusicSource.QISHUI) add(
                PlaylistOverflowAction(
                    label = "随机播放",
                    enabled = songs.isNotEmpty() && !operationBusy,
                    playback = PlaylistOverflowPlayback(
                        start = { onStarted ->
                            if (viewModel.pageAccount.value === account) {
                                playerOrigins?.cancelPending()
                                viewModel.playAll(shuffle = true, onStarted = onStarted)
                            }
                        },
                        openPlayer = onOpenCollectionPlayer,
                    ),
                ),
            )
            add(
                PlaylistOverflowAction(
                    label = "刷新歌单",
                    enabled = accountCanRefresh && !loading && !refreshing && !operationBusy,
                    onClick = viewModel::refresh,
                ),
            )
            if (canDeletePlaylist) {
                add(
                    PlaylistOverflowAction(
                        label = "删除歌单",
                        enabled = !loading && !operationBusy,
                        destructive = true,
                        onClick = { showDeletePlaylistConfirm = true },
                    ),
                )
            }
        },
        unavailableMessage = loadError ?: viewModel.unavailablePlaylistMessage,
        canPlay = playlist?.source != MusicSource.QISHUI && songs.isNotEmpty() && !operationBusy,
        batchBarBusy = operationBusy,
        rowSelectionEnabled = !operationBusy,
        onPlayAll = playAll,
        onShuffle = shuffle,
        onBatchPlayNext = { viewModel.playNextBatch(selection.selectedSongs(songs), account, selection::finish) },
        onBatchCollect = { openPicker(selection.selectedSongs(songs), batch = true) },
        onBatchRemove = {
            val currentPlaylist = playlist ?: return@RemotePlaylistDetailScaffold
            selection.selectedSongs(songs).toList().takeIf { it.isNotEmpty() }?.let {
                if (currentPlaylist.favorite) batchUnfavoriteTarget = currentPlaylist to it
                else viewModel.removeBatch(currentPlaylist, it, account, selection::finish)
            }
        },
        loadError = emptyTrackMessage,
        onRetryLoad = viewModel::refresh,
        isSongFavorite = isSongFavorite,
        isSongBusy = remember(resolvingIndexState, batchBusyState) {
            { originalIndex: Int, _: Song -> batchBusyState.value || resolvingIndexState.value == originalIndex }
        },
        canStartPlayback = { !selection.active && !viewModel.batchBusy.value && viewModel.resolvingIndex.value == null },
        onPlaySong = { originalIndex, song ->
            if (viewModel.pageAccount.value === account && viewModel.songs.value.getOrNull(originalIndex)?.platformRowKey() == song.platformRowKey()) {
                viewModel.play(originalIndex, onStarted = onOpenPlayer)
            }
        },
        onPlayNextSong = { song -> if (viewModel.pageAccount.value === account) viewModel.playNext(song) },
        onToggleFavoriteSong = { song -> viewModel.toggleFavorite(song, account) },
        onAddSongToPlaylist = { song -> openPicker(listOf(song), batch = false) },
        onRemoveSongFromCurrent = { song -> viewModel.remove(song, account) },
        onReadMissingQqPrice = if (hero?.source == MusicSource.QQ && account?.owner != null) {
            { song -> viewModel.readMissingQqPrice(song, account) }
        } else null,
    )

    addTarget?.let { picked ->
        val first = picked.songs.first()
        fun closePicker() {
            if (addTarget === picked) {
                addTarget = null
                viewModel.closeWritablePlaylists(account)
            }
        }
        PlatformAddToPlaylistDialog(
            source = first.source,
            playlists = writablePlaylists.filter { it.id != playlist?.id && it.matchesSource(first) },
            loading = playlistsLoading,
            errorMessage = playlistsError,
            onAddTo = { target ->
                if (addTarget === picked) {
                    closePicker()
                    if (picked.batch) viewModel.addBatchToPlaylist(target, picked.songs, account, selection::finish)
                    else viewModel.addToPlaylist(target, first, account)
                }
            },
            onRefresh = { if (addTarget === picked) viewModel.loadWritablePlaylists(account, forceRefresh = true) },
            onDismiss = ::closePicker,
            song = first.takeUnless { picked.batch },
            expectedOwner = account?.owner,
            glassColor = playbackGlassColor,
        )
    }

    batchUnfavoriteTarget?.let { captured ->
        val (target, selectedSongs) = captured
        LiquidGlassConfirmDialog(
            title = "取消收藏所选歌曲",
            message = "确定取消收藏“${target.name}”中的所选 ${selectedSongs.distinctBy(Song::platformRowKey).size} 首歌曲吗？",
            confirmLabel = "取消收藏",
            confirmEnabled = !operationBusy,
            destructive = true,
            glassColor = palette.accent,
            onConfirm = {
                if (batchUnfavoriteTarget === captured) {
                    batchUnfavoriteTarget = null
                    viewModel.removeBatch(target, selectedSongs, account, selection::finish)
                }
            },
            onDismiss = { if (batchUnfavoriteTarget === captured) batchUnfavoriteTarget = null },
        )
    }

    if (showDeletePlaylistConfirm && canDeletePlaylist) {
        playlist?.let { target ->
            LiquidGlassConfirmDialog(
                title = "删除歌单",
                message = "确定删除${target.source.displayName}歌单“${target.name}”吗？",
                confirmLabel = "删除",
                confirmEnabled = !deletingPlaylist,
                destructive = true,
                glassColor = palette.accent,
                onConfirm = {
                    showDeletePlaylistConfirm = false
                    viewModel.deletePlaylist(account, onBack)
                },
                onDismiss = { showDeletePlaylistConfirm = false },
            )
        }
    }
}

private fun PlatformPlaylist.canBatchRemoveSongs(): Boolean =
    if (source == MusicSource.PLUGIN) platformData["pluginCanRemove"] == "true"
    else writable && (!favorite || (owned && source in setOf(MusicSource.QQ, MusicSource.KUGOU)))

private fun PlatformPlaylist.matchesSource(song: Song): Boolean = source == song.source &&
    (source != MusicSource.PLUGIN || platformData["pluginId"] == song.pluginId)
