package com.songguomusic.app.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.NeteaseSongComment
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.player.SleepTimerState
import com.songguomusic.app.ui.QueueSongFavorite
import com.songguomusic.app.ui.components.AddToPlaylistDialog
import com.songguomusic.app.ui.components.NeteaseCommentsSheet
import com.songguomusic.app.ui.components.SleepTimerSheet
import com.songguomusic.app.ui.components.SoftLiquidActiveTint

/** Opens metadata for a list selection; never changes the current song or playback queue. */
@Composable
internal fun SelectedSongCommentsSheet(
    song: Song,
    glassColor: Color,
    onDismiss: () -> Unit,
    viewModel: NowPlayingViewModel = hiltViewModel(key = "list-song-comments"),
) {
    if (!song.supportsSongComments()) return
    val favorite = rememberPlayerSongFavorite(song, viewModel)
    val actionScope = key(song.platformRowKey()) { rememberCoroutineScope() }
    PlatformSongCommentsSheet(
        song = song,
        glassColor = glassColor,
        isFavorite = favorite?.liked,
        viewModel = viewModel,
        onDismiss = onDismiss,
        onToggleFavorite = { viewModel.togglePlayerFavorite(song, favorite, requirePlayingSong = false, scope = actionScope) },
        viewModelKeyPrefix = "catalog",
        ensureNeteaseComments = true,
    )
}

/** Shared source-dispatched comments sheet across NowPlaying, ImmersivePlaybackCard, and list menus. */
@Composable
internal fun PlatformSongCommentsSheet(
    song: Song,
    glassColor: Color,
    isFavorite: Boolean?,
    viewModel: NowPlayingViewModel,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    viewModelKeyPrefix: String? = null,
    rasterizeRepliesBackdrop: Boolean = false,
    ensureNeteaseComments: Boolean = false,
) {
    fun scopedKey(suffix: String): String? = viewModelKeyPrefix?.let { "$it-$suffix" }
    when (song.source) {
        MusicSource.QQ -> QqSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = isFavorite,
            onDismiss = onDismiss,
            onToggleFavorite = onToggleFavorite,
            viewModel = hiltViewModel(key = scopedKey("qq-comments")),
        )
        MusicSource.KUGOU -> KugouSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = isFavorite,
            onDismiss = onDismiss,
            onToggleFavorite = onToggleFavorite,
            rasterizeRepliesBackdrop = rasterizeRepliesBackdrop,
            viewModel = hiltViewModel(key = scopedKey("kugou-comments")),
        )
        MusicSource.QISHUI -> QishuiSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = isFavorite,
            onDismiss = onDismiss,
            onToggleFavorite = onToggleFavorite,
            viewModel = hiltViewModel(key = scopedKey("qishui-comments")),
        )
        MusicSource.BODIAN -> BodianSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = isFavorite,
            onDismiss = onDismiss,
            onToggleFavorite = onToggleFavorite,
            viewModel = hiltViewModel(key = scopedKey("bodian-comments")),
        )
        MusicSource.NETEASE -> {
            val state by viewModel.commentsUiState.collectAsStateWithLifecycle()
            val loggedIn by viewModel.neteaseLoggedIn.collectAsStateWithLifecycle()
            if (ensureNeteaseComments) {
                LaunchedEffect(song.stableKey) { viewModel.ensureComments(song) }
            }
            val matches = state.songKey == song.stableKey
            NeteaseCommentsSheet(
                song = song,
                rasterizeRepliesBackdrop = rasterizeRepliesBackdrop,
                lazyVoicePlayer = true,
                comments = if (matches) state.comments else emptyList(),
                totalCount = if (matches) state.totalCount else 0L,
                sort = state.sort,
                initialLoading = !matches || state.initialLoading,
                loadingMore = matches && state.loadingMore,
                hasMore = matches && state.hasMore,
                posting = matches && state.posting,
                postedRevision = if (matches) state.postedRevision else 0,
                errorMessage = state.errorMessage.takeIf { matches },
                paginationErrorMessage = state.paginationErrorMessage.takeIf { matches },
                replyThreads = if (matches) state.replyThreads else emptyMap(),
                isLoggedIn = loggedIn,
                isFavorite = isFavorite,
                glassColor = glassColor,
                onDismiss = onDismiss,
                onSortSelected = { viewModel.selectCommentSort(song, it) },
                onLoadMore = { viewModel.loadMoreComments(song) },
                onSendComment = { content, replyId, rootId ->
                    viewModel.sendComment(song, content, replyId, rootId)
                },
                onToggleLike = { comment ->
                    if (loggedIn) viewModel.toggleCommentLike(song, comment.id)
                },
                onLoadReplies = { viewModel.loadCommentReplies(song, it) },
                onLoadMoreReplies = { viewModel.loadMoreCommentReplies(song, it) },
                onToggleFavorite = onToggleFavorite,
            )
        }
        else -> Unit
    }
}

/** Shared SleepTimer, PlatformSongCommentsSheet, and AddToPlaylist dialogs for player & immersive card. */
@Composable
internal fun PlayerAuxiliarySheets(
    song: Song?,
    favorite: QueueSongFavorite?,
    sleepTimerState: SleepTimerState,
    showTimerSheet: Boolean,
    showCommentsSheet: Boolean,
    showSourceSwitchSheet: Boolean = false,
    addTarget: Song?,
    glassColor: Color,
    viewModel: NowPlayingViewModel,
    onDismissTimer: () -> Unit,
    onDismissComments: () -> Unit,
    onDismissSourceSwitch: () -> Unit = {},
    onDismissAddTarget: () -> Unit,
    commentsViewModelKeyPrefix: String? = null,
    rasterizeRepliesBackdrop: Boolean = false,
) {
    if (showSourceSwitchSheet && song != null) {
        CrossSourceSwitcherSheet(
            song = song,
            glassColor = glassColor,
            viewModel = viewModel,
            onDismiss = onDismissSourceSwitch,
        )
    }

    if (showTimerSheet) {
        SleepTimerSheet(
            timerState = sleepTimerState,
            glassColor = glassColor,
            activeTint = SoftLiquidActiveTint,
            onSetTimer = { minutes, finishCurrentTrack ->
                viewModel.setSleepTimer(minutes, finishCurrentTrack)
            },
            onCancelTimer = { viewModel.setSleepTimer(null) },
            onFinishCurrentTrackChange = viewModel::setSleepTimerFinishCurrentTrack,
            onDismiss = onDismissTimer,
        )
    }

    if (showCommentsSheet && song != null) {
        PlatformSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = favorite?.liked,
            viewModel = viewModel,
            onDismiss = onDismissComments,
            onToggleFavorite = { viewModel.togglePlayerFavorite(song, favorite) },
            viewModelKeyPrefix = commentsViewModelKeyPrefix,
            rasterizeRepliesBackdrop = rasterizeRepliesBackdrop,
        )
    }

    addTarget?.let { target ->
        if (target.isLocal) {
            val playlists by viewModel.playlists.collectAsStateWithLifecycle()
            AddToPlaylistDialog(
                playlists = playlists,
                onAddTo = { id -> viewModel.addToPlaylist(id, target.id); onDismissAddTarget() },
                onCreateAndAdd = { name -> viewModel.createAndAdd(name, target.id); onDismissAddTarget() },
                onDismiss = onDismissAddTarget,
                song = target,
                glassColor = glassColor,
            )
        } else {
            PlayerCloudPlaylistDialog(
                song = target,
                glassColor = glassColor,
                viewModel = viewModel,
                onDismiss = onDismissAddTarget,
            )
        }
    }
}

/** Shared lifecycle + NeteaseCommentsSheet presentation wrapper for single-sort platform comment feeds. */
@Composable
internal fun SimplePlatformCommentsSheet(
    song: Song,
    ownerKey: Any,
    providerName: String,
    sort: NeteaseCommentSort,
    comments: List<NeteaseSongComment>,
    totalCount: Long?,
    hasFeed: Boolean,
    loading: Boolean,
    hasMore: Boolean,
    posting: Boolean,
    error: String?,
    isLoggedIn: Boolean,
    isFavorite: Boolean?,
    glassColor: Color,
    onOpen: () -> Unit,
    onClose: (String) -> Unit,
    onDismiss: () -> Unit,
    onLoadMore: () -> Unit,
    onRetryInitial: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSendComment: ((content: String, replyToCommentId: Long?, replyThreadRootCommentId: Long?) -> Unit)? = null,
    onToggleLike: ((NeteaseSongComment) -> Unit)? = null,
    postedRevision: Long? = null,
    allowReply: Boolean = true,
) {
    val songKey = song.platformRowKey()
    DisposableEffect(ownerKey, songKey) {
        onOpen()
        onDispose { onClose(songKey) }
    }
    key(songKey) {
        NeteaseCommentsSheet(
            song = song,
            comments = comments,
            totalCount = totalCount,
            sort = sort,
            availableSorts = listOf(sort),
            initialLoading = !hasFeed && loading,
            loadingMore = hasFeed && loading,
            hasMore = hasMore,
            posting = posting,
            errorMessage = error.takeIf { !hasFeed },
            paginationErrorMessage = error.takeIf { hasFeed },
            replyThreads = emptyMap(),
            isLoggedIn = isLoggedIn,
            isFavorite = isFavorite,
            glassColor = glassColor,
            onDismiss = onDismiss,
            onSortSelected = {},
            onLoadMore = onLoadMore,
            onSendComment = onSendComment,
            onToggleLike = onToggleLike,
            onLoadReplies = null,
            onLoadMoreReplies = null,
            onToggleFavorite = onToggleFavorite,
            lazyVoicePlayer = true,
            providerName = providerName,
            onRetryInitial = onRetryInitial,
            postedRevision = postedRevision,
            allowReply = allowReply,
        )
    }
}
