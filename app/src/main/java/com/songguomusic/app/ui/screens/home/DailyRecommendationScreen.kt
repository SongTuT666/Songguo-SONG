package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.components.AppNoticeCenter

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import com.songguomusic.app.ui.components.rememberArtworkDiffusion
import com.songguomusic.app.ui.components.rememberArtworkGlassColor

import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.chrome.ChromeBackdropHandoff
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import kotlinx.coroutines.flow.StateFlow
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.BodianCommentsRepository
import com.songguomusic.app.data.remote.DailyRecommendationRefresh
import com.songguomusic.app.data.remote.KugouCommentsRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.NeteaseSongComment
import com.songguomusic.app.data.remote.NeteaseRecommendationRefresh
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QishuiCommentsRepository
import com.songguomusic.app.data.remote.QqCommentsRepository
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.remote.hasFreshNeteaseQualityCatalog
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.data.remote.withNeteaseAvailabilityFrom
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.playbackResolutionFailureNotice
import com.songguomusic.app.player.queuePlaybackUnavailableReason
import com.songguomusic.app.player.resolvedQueueSong
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.AccountPlaylistSongRow
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.paintOnlyRetiringScene
import com.songguomusic.app.ui.components.NeteaseAddToPlaylistDialog
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.screens.catalog.CatalogSongFavorites
import com.songguomusic.app.ui.screens.catalog.platformSongFavorites
import com.songguomusic.app.ui.screens.player.PlayerPlaylistPicker
import com.songguomusic.app.ui.screens.player.currentRow
import com.songguomusic.app.ui.screens.player.playerPlaylistDirectory
import com.songguomusic.app.ui.screens.player.writableForPlayerSong
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassLazyColumn
import com.songguomusic.app.ui.screens.playlist.SongCollectionPagePullRefresh
import com.songguomusic.app.ui.screens.playlist.SongCollectionRefresh
import com.songguomusic.app.ui.screens.playlist.rememberSongCollectionPullState
import com.songguomusic.app.ui.screens.playlist.songCollectionRowKeys
import com.songguomusic.app.ui.screens.playlist.LocalPlaylistHeaderCollapse
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailScene
import com.songguomusic.app.ui.screens.playlist.playlistWallHeaderCollapseSpace
import com.songguomusic.app.ui.screens.playlist.playlistCurrentRow
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassListCard
import com.songguomusic.app.ui.screens.playlist.PlaylistBatchBar
import com.songguomusic.app.ui.screens.playlist.PlaylistBatchSelection
import com.songguomusic.app.ui.screens.playlist.PlaylistSelectableSongRow
import com.songguomusic.app.ui.screens.playlist.rememberPlaylistBatchSelection
import com.songguomusic.app.ui.motion.LocalSongPlayerListScope
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.playlist.PlaylistSongDivider
import dagger.hilt.android.lifecycle.HiltViewModel
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.remote.CrossSourceLyricsEnricher
import com.songguomusic.app.player.MutableLyricPlaybackClockSample
import kotlinx.coroutines.flow.combine
import java.time.LocalDate
import kotlin.math.roundToInt
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class NeteaseRecommendationCollection(val title: String) {
    DAILY("每日推荐"),
    RADAR("私人雷达"),
}

private val dailyRecommendationSources = setOf(
    MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN,
)

private const val DailyPageEnterMs = 220
private const val DailyPageExitMs = 160
private class DailyHeaderSource(val backdrop: CoverBackdrop, val alpha: State<Float>)

internal fun supportsDailyShelf(source: MusicSource, collection: NeteaseRecommendationCollection) =
    collection == NeteaseRecommendationCollection.DAILY && source in dailyRecommendationSources

internal fun recommendationPlayerScope(source: MusicSource, collection: NeteaseRecommendationCollection) =
    if (source == MusicSource.NETEASE) "recommendation:${source.name}:${collection.name}"
    else "recommendation:${source.name}"

// Same policy as AccountPlaylistSongRow. QQ and Qishui verify the active account at playback.
internal fun Song.dailyUnavailableReason() = platformData["unplayable_reason"]
    ?.takeUnless { source == MusicSource.QQ || source == MusicSource.QISHUI }

/** The mini player's track owns the entry position, including when paused. */
internal fun initialDailyShelfPosition(songs: List<Song>, current: Song?): Float =
    playlistCurrentRow(songs, current, preferred = -1).coerceAtLeast(0).toFloat()

internal data class PaperComment(val text: String, val author: String)

/** Keep only printable text in the daily page. Do not change the player's comment feed or cursor. */
internal class PaperCommentPool(rows: List<NeteaseSongComment>, hotFeed: Boolean) {
    private val choices: List<PaperComment>
    private var last: PaperComment? = null

    init {
        val spaces = Regex("""\s+""")
        val ranked = if (hotFeed) rows else rows.filter { it.likedCount > 0 }.sortedByDescending { it.likedCount }
        val comments = ranked.mapNotNull { row ->
            val text = row.content.trim().replace(spaces, " ")
            if (text.none { it.isLetterOrDigit() } || text in setOf("[图片]", "[语音]", "[已删除]") ||
                text.contains("://")) return@mapNotNull null
            PaperComment(text, row.user.nickname.trim().replace(spaces, " "))
        }.distinctBy { it.text }.take(if (hotFeed) 20 else 8)
        // Prefer complete thoughts that fit the existing two-line print area.
        val short = comments.filter { it.text.length <= 36 }
        choices = if (short.size >= 2) short else comments.sortedBy { it.text.length }.take(5)
    }

    fun draw(): PaperComment? {
        val candidates = when {
            last == null && choices.count { it.text.length <= 36 } == 1 -> choices.take(1)
            choices.size > 1 -> choices.filterNot { it == last }
            else -> choices
        }
        return candidates.randomOrNull().also { last = it }
    }
}

// The daily destination gets a new ViewModel on each visit. Keep only the small text pools,
// scoped to the signed-in account and source. No artwork, sessions or responses are retained.
internal data class PaperCommentKey(val source: MusicSource, val owner: String, val track: String)

internal class PaperCommentCache(private val lifetimeMs: Long = 15 * 60_000L) {
    private val entries = LinkedHashMap<PaperCommentKey, Pair<Long, PaperCommentPool>>(64, .75f, true)
    fun read(key: PaperCommentKey, now: Long): PaperCommentPool? {
        val (time, pool) = entries[key] ?: return null
        if (now - time in 0 until lifetimeMs) return pool
        entries.remove(key)
        return null
    }
    fun put(key: PaperCommentKey, now: Long, pool: PaperCommentPool) {
        entries[key] = now to pool
        if (entries.size > 64) entries.remove(entries.keys.first())
    }
}

/** Home and the daily destination share the first page, including an unfinished request.
 * A prefetch never draws a comment, so it cannot advance the random selection. */
@javax.inject.Singleton
class DailyPaperComments @Inject internal constructor(
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val qqComments: dagger.Lazy<QqCommentsRepository>,
    private val kugouComments: dagger.Lazy<KugouCommentsRepository>,
    private val qishuiComments: dagger.Lazy<QishuiCommentsRepository>,
    private val bodianComments: dagger.Lazy<BodianCommentsRepository>,
) {
    // Main-thread keyed access. The originating ViewModel owns IO even while the screen changes.
    private val memory = PaperCommentCache()
    private val reads = mutableMapOf<PaperCommentKey, Deferred<PaperCommentPool?>>()

    internal fun cached(key: PaperCommentKey) = memory.read(key, android.os.SystemClock.elapsedRealtime())

    internal fun warm(scope: CoroutineScope, song: Song, owner: String, stillCurrent: () -> Boolean) {
        // At most the destination and two neighbours. A real on-screen read
        // can always join an in-flight request or start without waiting for these.
        if (reads.size >= 3 || !song.supportsSongComments() || owner.isBlank()) return
        val key = PaperCommentKey(song.source, owner, song.platformRowKey())
        if (cached(key) == null) read(scope, key, song, stillCurrent)
    }

    internal fun read(scope: CoroutineScope, key: PaperCommentKey, song: Song,
        stillCurrent: () -> Boolean): Deferred<PaperCommentPool?> {
        reads[key]?.takeIf { it.isActive }?.let { return it }
        val read = scope.async(start = CoroutineStart.LAZY) {
            try {
                if (!stillCurrent()) return@async null
                val pool = withTimeoutOrNull(8_000L) { fetch(song) } ?: return@async null
                if (!stillCurrent()) return@async null
                memory.put(key, android.os.SystemClock.elapsedRealtime(), pool)
                pool
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                if (reads[key] === currentCoroutineContext()[Job]) reads.remove(key)
            }
        }
        reads[key] = read
        read.start()
        return read
    }

    private suspend fun fetch(song: Song) = withContext(Dispatchers.IO) {
        val comments = when (song.source) {
            MusicSource.NETEASE -> neteaseAccountRepository.loadSongComments(
                song.neteaseServiceId() ?: return@withContext null, NeteaseCommentSort.HOT, pageNumber = 1,
            ).comments
            MusicSource.BODIAN -> bodianComments.get().load(song).comments
            MusicSource.QQ -> qqComments.get().load(song).comments
            MusicSource.KUGOU -> kugouComments.get().loadPage(song, 1).entries.map { it.comment }
            MusicSource.QISHUI -> qishuiComments.get().load(song).comments
            else -> return@withContext null
        }
        PaperCommentPool(comments, hotFeed = song.source == MusicSource.NETEASE || song.source == MusicSource.BODIAN)
    }
}

/** Only for a replaced list or an interrupted landing. A normal tap owns its own spring. */
internal fun restoredDailyShelfPosition(songs: List<Song>, position: Float, inspected: String?): Float {
    val bounded = clampDailyCoverShelfPosition(position, songs.size)
    if (inspected == null) return bounded
    val selected = bounded.roundToInt()
    if (songs.getOrNull(selected)?.stableKey == inspected) return selected.toFloat()
    val index = songs.indexOfFirst { it.stableKey == inspected }
    return if (index >= 0) index.toFloat() else bounded
}

/** Freeze real songs and their owner before a picker or a sequential account mutation. */
internal data class DailyRecommendationBatch(
    val songs: List<Song>,
    val source: MusicSource,
    val accountId: String,
    val collection: NeteaseRecommendationCollection,
)

@HiltViewModel
@SuppressLint("UnsafeOptInUsageError")
class DailyRecommendationViewModel @Inject internal constructor(
    savedStateHandle: SavedStateHandle,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val playerController: PlayerController,
    private val paperLyricsRepository: dagger.Lazy<LyricsRepository>,
    private val paperSettings: dagger.Lazy<SettingsRepository>,
    private val paperEnricher: dagger.Lazy<CrossSourceLyricsEnricher>,
    private val paperComments: DailyPaperComments,
) : ViewModel() {
    val source: MusicSource = runCatching {
        MusicSource.valueOf(savedStateHandle.get<String>("source").orEmpty())
    }.getOrDefault(MusicSource.NETEASE)
    val collection: NeteaseRecommendationCollection = if (source == MusicSource.NETEASE) runCatching {
        NeteaseRecommendationCollection.valueOf(savedStateHandle.get<String>("collection").orEmpty())
    }.getOrDefault(NeteaseRecommendationCollection.DAILY) else NeteaseRecommendationCollection.DAILY
    val supportsBatchActions: Boolean = source in dailyRecommendationSources
    private val initialNeteaseAccountId: String? = if (source == MusicSource.NETEASE) {
        neteaseAccountRepository.peekActiveAccountId()
    } else null
    private val initialCachedSongs: List<Song> = if (source == MusicSource.NETEASE && initialNeteaseAccountId != null) {
        when (collection) {
            NeteaseRecommendationCollection.DAILY -> neteaseAccountRepository.peekCachedDailySongs(initialNeteaseAccountId)
            NeteaseRecommendationCollection.RADAR -> neteaseAccountRepository.peekCachedPrivateRadarSongs(initialNeteaseAccountId)
        }
    } else emptyList()

    val loggedIn = MutableStateFlow(initialNeteaseAccountId != null)
    val songs = MutableStateFlow(initialCachedSongs)
    val currentSong: StateFlow<Song?> = playerController.currentSong
    internal val sessionMetadataReady = playerController.sessionMetadataReady
    val isPlaying: StateFlow<Boolean> = playerController.isPlaying
    internal val paperPosition get() = playerController.positionMs
    internal val dailyCdShelfEnabled by lazy { paperSettings.get().dailyCdShelfEnabled }
    internal val showPaperTranslation get() = paperSettings.get().showLyricsTranslation
    internal val paperSubtitleMode get() = paperSettings.get().lyricsSubtitleMode
    internal fun paperOffset(key: String) = paperSettings.get().run {
        combine(lyricsOffsetMs, trackLyricOffset(key)) { global, track -> global + track }
    }
    internal fun samplePaperClock(key: String, sample: MutableLyricPlaybackClockSample) =
        playerController.readLyricPlaybackClockSample(key, sample)

    internal suspend fun paperLyrics(song: Song): PaperLyrics? {
        val repository = paperLyricsRepository.get()
        val document = repository.peekCachedLyrics(song, includeWordTimings = true, preferNativeWordLines = true)
            ?: repository.loadLyrics(song, includeWordTimings = true, preferNativeWordLines = true,
                recordReadFailure = false, preferTtml = true)
            ?: return null
        val cached = paperEnricher.get().peekCached(song, document) ?: document
        val phonetic = com.songguomusic.app.lyrics.OfflineLyricPhonetics.enrichMissingRomanization(cached)
        val segments = runCatching { paperSettings.get().trackLyricSegments(song.stableKey).first() }.getOrDefault(emptyList())
        val finalDoc = if (segments.isNotEmpty()) {
            com.songguomusic.app.lyrics.LyricFileCodec.applyTimingSegments(phonetic, segments)
        } else phonetic
        return PaperLyrics.from(finalDoc)
    }

    private fun paperKey(song: Song, owner: String): PaperCommentKey? {
        if (owner != accountId.value || song.source != source || !song.supportsSongComments()) return null
        return PaperCommentKey(source, owner, song.platformRowKey())
    }

    internal fun cachedPaperComment(song: Song, owner: String): PaperComment? {
        val key = paperKey(song, owner) ?: return null
        return paperComments.cached(key)?.draw()
    }

    internal suspend fun paperComment(song: Song, owner: String): PaperComment? {
        val key = paperKey(song, owner) ?: return null
        suspend fun load() = paperComments.read(viewModelScope, key, song) { owner == accountId.value }.await()
        val pool = paperComments.cached(key) ?: try {
            load()
        } catch (cancelled: CancellationException) {
            // A shared home prefetch can lose its owner while the sheet is opening.
            currentCoroutineContext().ensureActive()
            if (owner != accountId.value) return null
            load()
        }
        return if (owner == accountId.value) pool?.draw() else null
    }

    internal fun warmPaperComment(song: Song, owner: String) {
        if (paperKey(song, owner) != null) {
            paperComments.warm(viewModelScope, song, owner) { owner == accountId.value }
        }
    }

    val loading = MutableStateFlow(false)

    fun toggleCurrentPlayback() {
        playerController.togglePlay()
    }
    val refreshing = MutableStateFlow(false)
    val resolvingKey = MutableStateFlow<String?>(null)
    val playbackRequestKey = MutableStateFlow<String?>(null)
    val favoritePendingKeys = MutableStateFlow<Set<String>>(emptySet())
    val notice = MutableStateFlow<String?>(null)
    val batchBusy = MutableStateFlow(false)
    val accountId = MutableStateFlow(initialNeteaseAccountId)
    val qqDailyLoadError = MutableStateFlow<String?>(null)
    private var qqDailyWindow: LocalDate? = null
    private var loadJob: Job? = null
    private var batchJob: Job? = null
    private var singleActionJob: Job? = null
    private val favoriteJobs = mutableMapOf<String, Job>()
    private val playbackAvailability = mutableMapOf<String, Song>()

    init {
        val accountFlow: Flow<String> = when (source) {
            MusicSource.NETEASE ->
                neteaseAccountRepository.session
                    .map { it?.profile?.userId?.takeIf { id -> id > 0 }?.toString().orEmpty() }
            MusicSource.QISHUI ->
                platformAccountRepository.session(source)
                    .map(::sessionAccountId)
            MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN ->
                platformAccountRepository.session(source)
                    .map(::sessionAccountId)
            else -> kotlinx.coroutines.flow.flowOf("")
        }
        viewModelScope.launch {
            accountFlow.distinctUntilChanged().collectLatest { activeAccount ->
                val sameSeededAccount = activeAccount.isNotBlank() &&
                    activeAccount == accountId.value &&
                    songs.value.isNotEmpty()
                if (!sameSeededAccount) {
                    // Revoke UI admission before waiting for any old account request to retire.
                    accountId.value = null
                    loggedIn.value = false
                    clearSongs()
                    qqDailyWindow = null
                    qqDailyLoadError.value = null
                }
                val retiring = listOfNotNull(loadJob, batchJob, singleActionJob) + favoriteJobs.values.toList()
                retiring.forEach { it.cancel() }
                retiring.forEach { it.join() }
                loadJob = null
                batchJob = null
                singleActionJob = null
                favoriteJobs.clear()
                favoritePendingKeys.value = emptySet()
                batchBusy.value = false
                resolvingKey.value = null
                playbackRequestKey.value = null
                loading.value = source == MusicSource.NETEASE && activeAccount.isNotBlank() && !sameSeededAccount
                refreshing.value = false
                accountId.value = activeAccount.takeIf(String::isNotBlank)
                loggedIn.value = activeAccount.isNotBlank()
                if (loggedIn.value && source != MusicSource.NETEASE) load()
                if (loggedIn.value && source == MusicSource.QQ) {
                    platformAccountRepository.dailySongsPreview(source).collect { preview ->
                        val current = preview.forAccountWindow(activeAccount, DailyRecommendationRefresh.currentWindowDate())
                        if (current != null) {
                            songs.value = current.songs
                            qqDailyLoadError.value = null
                        } else if (!loading.value || songs.value.isNotEmpty()) {
                            clearSongs()
                            if (qqDailyLoadError.value == null) qqDailyLoadError.value = "每日推荐已更新，请重新加载"
                        }
                    }
                }
            }
        }
    }

    internal fun refresh() = load(forceRefresh = true)

    internal fun qqDailyBadgeRows(rows: List<Song>): Flow<List<Song>> =
        remoteMusicRepository.withQqPlaybackBadges(flowOf(rows))

    internal suspend fun checkNeteaseRecommendations(expectedAccountId: String) {
        // A pull already running can finish first. Its fresh result is reused below.
        loadJob?.join()
        currentCoroutineContext().ensureActive()
        if (accountId.value == expectedAccountId) load()
    }

    internal suspend fun checkQqDailyWindow(owner: String) {
        if (accountId.value != owner || qqDailyWindow == DailyRecommendationRefresh.currentWindowDate()) return
        clearSongs()
        qqDailyLoadError.value = null
        loadJob?.cancelAndJoin()
        batchJob?.join()
        if (accountId.value == owner) load()
    }

    private fun load(forceRefresh: Boolean = false) {
        if (!loggedIn.value || loadJob?.isActive == true || batchBusy.value) return
        val owner = accountId.value
        val window = if (source == MusicSource.QQ) DailyRecommendationRefresh.currentWindowDate() else null
        if (window != null && window != qqDailyWindow) {
            clearSongs()
            qqDailyLoadError.value = null
            qqDailyWindow = window
        }
        loading.value = true
        refreshing.value = forceRefresh
        loadJob = viewModelScope.launch {
            try {
                val loaded = if (source == MusicSource.NETEASE) when (collection) {
                    NeteaseRecommendationCollection.DAILY -> neteaseAccountRepository.loadDailySongs(
                        forceRefresh, allowStaleOnFailure = !forceRefresh,
                    )
                    NeteaseRecommendationCollection.RADAR -> neteaseAccountRepository.loadPrivateRadar(
                        forceRefresh, allowStaleOnFailure = !forceRefresh,
                    ).second
                } else {
                    platformAccountRepository.loadDailySongs(source, forceRefresh, allowStaleOnFailure = !forceRefresh)
                }
                currentCoroutineContext().ensureActive()
                val current = if (window != null) {
                    if (owner != accountId.value || window != DailyRecommendationRefresh.currentWindowDate()) return@launch
                    val preview = platformAccountRepository.dailySongsPreview(source).value.forAccountWindow(owner, window)
                        ?: error("每日推荐已更新，请重新加载")
                    qqDailyLoadError.value = null
                    preview.songs
                } else loaded
                val loadedKeys = current.mapTo(HashSet(), Song::stableKey)
                playbackAvailability.keys.retainAll(loadedKeys)
                songs.value = current
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (window != null && owner == accountId.value) {
                    val valid = platformAccountRepository.dailySongsPreview(source).value
                        .forAccountWindow(owner, DailyRecommendationRefresh.currentWindowDate())
                    songs.value = valid?.songs.orEmpty()
                    val message = error.message ?: "每日推荐暂时不可用，请重新加载"
                    qqDailyLoadError.value = message
                    if (forceRefresh && songs.value.isNotEmpty()) AppNoticeCenter.post(message, failure = true)
                } else if (source != MusicSource.QQ) {
                    val message = error.message ?: "${collection.title}加载失败"
                    notice.value = message
                    AppNoticeCenter.post(
                        if (forceRefresh) "刷新暂未完成，请稍后重试" else message,
                        failure = true,
                    )
                }
            } finally {
                loading.value = false
                refreshing.value = false
            }
        }
    }

    internal suspend fun warmPlaybackTransport() = neteaseAccountRepository.warmPlaybackTransport()

    fun playAll(displayed: List<Song>, displayedOwner: String?, onStarted: () -> Unit) {
        val count = if (source == MusicSource.QQ) displayed.size else songs.value.size
        val index = collectionPlaybackStartIndex(count, playerController.playMode.value) ?: return
        play(index, displayed, displayedOwner, onStarted = onStarted)
    }

    fun play(index: Int, displayed: List<Song>, displayedOwner: String?,
        fromCd: Boolean = false, onStarted: () -> Unit) {
        if (fromCd && (displayedOwner != accountId.value || displayed.getOrNull(index)?.stableKey !=
                songs.value.getOrNull(index)?.stableKey)) {
            AppNoticeCenter.post("每日推荐已更新，请重新点选歌曲", failure = true)
            return
        }
        if (source != MusicSource.QQ) {
            playResolved(index, fromCd, onStarted)
            return
        }
        val selected = displayed.getOrNull(index) ?: return
        val guard = playerController.captureHistoryPlaybackGuard()
        launchSingle(selected, playback = true, expectedOwner = displayedOwner) { owner ->
            val current = platformAccountRepository.dailySongsPreview(source).value
            if (!current.matchesQqDailyBatch(owner, DailyRecommendationRefresh.currentWindowDate(), displayed)) {
                AppNoticeCenter.post("每日推荐已更新，请重新点选歌曲", failure = true)
                return@launchSingle
            }
            if (!playerController.isHistoryPlaybackGuardCurrent(guard)) return@launchSingle
            if (playerController.playQqQueueSelection(displayed, index, "${source.displayName} · $DAILY_RECOMMENDATION_TITLE")) {
                if (fromCd) {
                    if (!awaitCdPlayback(selected.stableKey, displayed)) return@launchSingle
                    checkBatchOwner(owner)
                }
                onStarted()
            } else AppNoticeCenter.post("未能选中这首 QQ 音乐，请重试", failure = true)
        }
    }

    private fun playResolved(index: Int, confirmPlaying: Boolean, onStarted: () -> Unit) {
        val snapshot = songs.value.toList()
        val selected = snapshot.getOrNull(index) ?: return
        val guard = playerController.captureHistoryPlaybackGuard()
        launchSingle(selected, playback = true) { owner ->
            playerController.warmTrackForPlayback(selected)
            val resolution = resolvePlayback(selected, owner)
            currentCoroutineContext().ensureActive()
            checkBatchOwner(owner)
            val playable = resolution.song
            if (!playerController.isHistoryPlaybackGuardCurrent(guard)) return@launchSingle
            val listName = if (source == MusicSource.NETEASE) collection.title else "每日推荐"
            val label = "${source.displayName}$listName"
            if (playable == null) {
                if (!playerController.playAfterUnavailable(snapshot, index, resolution, label)) {
                    postResolutionResult(resolution, "这首歌暂时无法播放")
                    return@launchSingle
                }
            } else {
                if (!playerController.playOnlineQueue(snapshot, index, playable, label)) {
                    AppNoticeCenter.post(queuePlaybackUnavailableReason(selected) ?: "歌曲信息已变化，请重试", failure = true)
                    return@launchSingle
                }
                resolution.message?.let { AppNoticeCenter.post(it) }
            }
            if (confirmPlaying && !awaitCdPlayback(selected.stableKey, snapshot.takeIf { playable == null })) return@launchSingle
            checkBatchOwner(owner)
            onStarted()
        }
    }

    private fun postResolutionResult(resolution: RemoteMusicRepository.PlaybackResolution, fallback: String) {
        val failure = playbackResolutionFailureNotice(resolution.message, resolution.externalStarted, fallback)
        if (failure != null) AppNoticeCenter.post(failure, failure = true)
        else resolution.message?.let { AppNoticeCenter.post(it) }
    }

    // Bound only the UI observation. Timeout releases the listener and button reservation,
    // leaving playback, queue resolution and audio focus entirely with PlayerController.
    private suspend fun awaitCdPlayback(songKey: String, pendingQueue: List<Song>?): Boolean = withTimeoutOrNull(30_000L) {
        if (pendingQueue == null) return@withTimeoutOrNull observeCdPlayback(songKey)
        // A denied first track may advance within this daily batch before Media3 starts.
        val label = playerController.queueSource.value
        playerController.onlineTransitionPending.first { !it }
        val queue = playerController.queue.value
        if (playerController.queueSource.value != label || queue.size != pendingQueue.size ||
            queue.indices.any { queue[it].stableKey != pendingQueue[it].stableKey }) return@withTimeoutOrNull false
        val activeKey = playerController.currentSong.value?.stableKey ?: return@withTimeoutOrNull false
        if (pendingQueue.none { it.stableKey == activeKey }) return@withTimeoutOrNull false
        observeCdPlayback(activeKey)
    } ?: false

    /** Confirm this media item on the real engine, independently of the smoothed UI play flag. */
    private suspend fun observeCdPlayback(songKey: String): Boolean = callbackFlow {
        val active = playerController.player
        fun publish() {
            when {
                active.currentMediaItem?.mediaId != songKey || active.playerError != null ||
                    !active.playWhenReady || active.playbackState == Player.STATE_ENDED -> trySend(false)
                active.playbackState == Player.STATE_READY && active.isPlaying -> trySend(true)
            }
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish()
        }
        active.addListener(listener)
        publish()
        awaitClose { active.removeListener(listener) }
    }.first()

    fun playNext(song: Song) {
        song.dailyUnavailableReason()?.let {
            AppNoticeCenter.post(it, failure = true)
            return
        }
        val guard = playerController.captureHistoryPlaybackGuard()
        launchSingle(song) { owner ->
            val resolution = resolvePlayback(song, owner)
            currentCoroutineContext().ensureActive()
            checkBatchOwner(owner)
            if (!playerController.isHistoryPlaybackGuardCurrent(guard)) return@launchSingle
            resolution.song?.let { resolved ->
                val next = resolvedQueueSong(song, resolved) ?: error("歌曲信息已变化，请重新选择")
                playerController.playNext(next)
            } ?: postResolutionResult(resolution, "当前歌曲暂时无法播放")
        }
    }

    internal fun songFavorites(owner: String?): Flow<CatalogSongFavorites> = flow {
        if (owner == null) {
            emit(CatalogSongFavorites(source))
            return@flow
        }
        if (source != MusicSource.NETEASE) {
            emitAll(platformSongFavorites(source, platformAccountRepository.session(source),
                platformAccountRepository.favoriteSnapshots, displayedOwner = owner) {
                platformAccountRepository.restoreLiked(source)
            })
            return@flow
        }
        coroutineScope {
            launch {
                try {
                    checkBatchOwner(owner)
                    neteaseAccountRepository.refreshLikedSongs()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Confirmed rows stay visible after a failed background read.
                }
            }
            val confirmed = CatalogSongFavorites(source, owner, neteaseLookup = neteaseAccountRepository::cachedLiked)
            emitAll(neteaseAccountRepository.favoriteRevision.map { confirmed.copy(neteaseRevision = it) })
        }
    }

    internal suspend fun prepareDailyHearts(rows: List<Song>, owner: String, generation: String) {
        if (owner != accountId.value || source != MusicSource.QISHUI || favoritePendingKeys.value.isNotEmpty()) return
        try {
            platformAccountRepository.prepareQishuiDailyHearts(rows, owner, generation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A tap can retry a failed read. Never turn an unknown row into an unliked one.
        }
    }

    internal fun toggleFavorite(song: Song, displayed: CatalogSongFavorites): Boolean {
        val owner = displayed.owner
        if (displayed.source != source || (source == MusicSource.QISHUI && displayed.credentialGeneration.isNullOrBlank())) return false
        val songKey = song.platformRowKey()
        if (owner == null || owner != accountId.value || song.source != source || !loggedIn.value ||
            batchBusy.value || songKey in favoritePendingKeys.value) return false
        favoritePendingKeys.value += songKey
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                checkBatchOwner(owner)
                if (song.source == MusicSource.NETEASE) {
                    val id = song.neteaseServiceId() ?: error("这首歌缺少网易云歌曲 ID")
                    neteaseAccountRepository.restoreLikedSongs()
                    val liked = neteaseAccountRepository.cachedLiked(id, owner) ?: run {
                        neteaseAccountRepository.refreshLikedSongs(forceRefresh = true)
                        neteaseAccountRepository.cachedLiked(id, owner)
                    } ?: error("未能确认这首歌的红心状态，请重试")
                    checkBatchOwner(owner)
                    check(neteaseAccountRepository.setSongLikedConfirmed(id, !liked, song, expectedOwner = owner)) {
                        "网易云未确认红心操作"
                    }
                    checkBatchOwner(owner)
                    notice.value = if (liked) "已从网易云我喜欢移除" else "已添加到网易云我喜欢"
                } else {
                    val expectedOwner = owner.takeUnless { it.startsWith("pending:") }
                    val generation = owner.removePrefix("pending:").takeIf { owner.startsWith("pending:") }
                        ?: displayed.credentialGeneration
                    val nowLiked = platformAccountRepository.toggleFavoriteFromUi(
                        song, expectedOwner, generation, displayedLiked = displayed.lookup(song),
                    )
                    checkBatchOwner(owner)
                    notice.value = if (nowLiked) "已添加到${song.source.displayName}我喜欢" else "已从${song.source.displayName}我喜欢移除"
                }
                notice.value?.let { AppNoticeCenter.post(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchAccountChanged) {
                notice.value = "账号已变化，收藏操作已停止"
                AppNoticeCenter.post("账号已变化，收藏操作已停止", failure = true)
            } catch (error: Exception) {
                notice.value = error.message ?: "收藏未完成，请重试"
                AppNoticeCenter.postFailure("收藏未完成，请重试", error)
            } finally {
                if (favoriteJobs[songKey] === currentCoroutineContext()[Job]) {
                    favoriteJobs.remove(songKey)
                    favoritePendingKeys.value -= songKey
                }
            }
        }
        favoriteJobs[songKey] = job
        return job.start()
    }

    private suspend fun resolvePlayback(song: Song, owner: String): RemoteMusicRepository.PlaybackResolution {
        val observed = playbackAvailability[song.stableKey]?.takeIf { it.hasFreshNeteaseQualityCatalog() }
        val request = if (song.hasFreshNeteaseQualityCatalog()) song
            else observed?.let { song.withNeteaseAvailabilityFrom(it) } ?: song
        val resolution = remoteMusicRepository.resolvePlayback(request)
        checkBatchOwner(owner)
        resolution.observedSong?.takeIf {
            it.hasFreshNeteaseQualityCatalog() && it.stableKey == song.stableKey &&
                songs.value.any { current -> current.stableKey == song.stableKey }
        }?.let {
            // Retain catalog metadata only, using the existing six-hour freshness policy.
            playbackAvailability[song.stableKey] = song.copy(remoteStreamUrl = null).withNeteaseAvailabilityFrom(it)
        }
        return resolution
    }

    private fun pickerOwners(expectedOwner: String) = accountId.map { it?.takeIf { owner -> owner == expectedOwner } }

    internal fun writableNeteasePlaylists(expectedOwner: String, refreshes: Flow<Unit>) = playerPlaylistDirectory(
        pickerOwners(expectedOwner), refreshes, "账号已变化，请重新打开歌单列表",
    ) { owner, force ->
        checkBatchOwner(owner)
        val rows = neteaseAccountRepository.loadPlaylists(forceRefresh = force, allowStaleOnFailure = false)
        checkBatchOwner(owner)
        rows.filter(RemotePlaylist::owned)
    }

    internal fun writablePlatformPlaylists(song: Song, expectedOwner: String, refreshes: Flow<Unit>) = playerPlaylistDirectory(
        pickerOwners(expectedOwner), refreshes, "账号已变化，请重新打开歌单列表",
    ) { owner, force ->
        checkBatchOwner(owner)
        val rows = platformAccountRepository.loadPlaylists(source, forceRefresh = force, allowStaleOnFailure = false)
        checkBatchOwner(owner)
        rows.filter { it.writableForPlayerSong(song) }
    }

    private suspend fun addNeteaseSong(target: RemotePlaylist, song: Song, owner: String) {
        val id = song.neteaseServiceId() ?: error("这首歌缺少网易云歌曲 ID")
        val confirmed = if (target.favorite) neteaseAccountRepository.setSongLikedConfirmed(id, true, song, expectedOwner = owner)
            else neteaseAccountRepository.addSongToPlaylistConfirmed(target.id, id, song, expectedOwner = owner)
        check(confirmed) { "网易云未确认收藏到歌单" }
    }

    internal fun addToNeteasePlaylist(target: RemotePlaylist, song: Song, displayedOwner: String) {
        if (song.source != MusicSource.NETEASE || !target.owned) return
        launchSingle(song, expectedOwner = displayedOwner) { owner ->
            addNeteaseSong(target, song, owner)
            checkBatchOwner(owner)
            notice.value = "已收藏到《${target.name}》"
            AppNoticeCenter.post("已加入《${target.name}》")
        }
    }

    internal fun addToPlatformPlaylist(target: PlatformPlaylist, song: Song, displayedOwner: String) {
        if (!target.writableForPlayerSong(song)) return
        launchSingle(song, expectedOwner = displayedOwner) { owner ->
            platformAccountRepository.addToPlaylist(
                target,
                song,
                expectedOwner = owner.takeUnless { it.startsWith("pending:") },
                expectedCredentialGeneration = owner.removePrefix("pending:").takeIf { owner.startsWith("pending:") },
            )
            checkBatchOwner(owner)
            notice.value = "已收藏到《${target.name}》"
            AppNoticeCenter.post("已加入《${target.name}》")
        }
    }

    private fun launchSingle(song: Song, playback: Boolean = false, expectedOwner: String? = accountId.value,
        operation: suspend (String) -> Unit) {
        if (song.source != source || !loggedIn.value || batchBusy.value || resolvingKey.value != null) return
        val owner = expectedOwner?.takeIf { it == accountId.value } ?: return
        // Reserve synchronously so a second click cannot race the coroutine's first frame.
        resolvingKey.value = song.platformRowKey()
        if (playback) playbackRequestKey.value = song.stableKey
        singleActionJob = viewModelScope.launch {
            try {
                checkBatchOwner(owner)
                operation(owner)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchAccountChanged) {
                notice.value = "账号已变化，歌曲操作已停止"
                AppNoticeCenter.post("账号已变化，歌曲操作已停止", failure = true)
            } catch (error: Exception) {
                notice.value = error.message ?: "歌曲操作未完成，请刷新后检查"
                AppNoticeCenter.postFailure("歌曲操作未完成，请重试", error)
            } finally {
                resolvingKey.value = null
                if (playback) playbackRequestKey.value = null
            }
        }
    }

    internal fun captureBatch(selected: List<Song>, owner: String?): DailyRecommendationBatch? {
        if (owner == null || owner != accountId.value || !supportsBatchActions || batchBusy.value || resolvingKey.value != null ||
            favoritePendingKeys.value.isNotEmpty() || !loggedIn.value) return null
        val currentRows = songs.value.associateBy(Song::platformRowKey)
        val targets = selected.filter { it.source == source }.mapNotNull { currentRows[it.platformRowKey()] }
            .distinctBy(Song::platformRowKey)
        return targets.takeIf { it.isNotEmpty() }?.let { DailyRecommendationBatch(it.toList(), source, owner, collection) }
    }

    private class BatchAccountChanged : IllegalStateException()

    private fun sessionAccountId(session: com.songguomusic.app.data.remote.PlatformSession?): String {
        if (session == null || !session.loggedIn) return ""
        return if (source == MusicSource.QISHUI) {
            session.userId.ifBlank {
                session.credentialGeneration.takeIf(String::isNotBlank)?.let { "pending:$it" }.orEmpty()
            }
        } else {
            session.userId
        }
    }

    private suspend fun checkBatchOwner(expected: String) {
        currentCoroutineContext().ensureActive()
        if (accountId.value != expected || !loggedIn.value) throw BatchAccountChanged()
        val actualOwner = when (source) {
            MusicSource.NETEASE -> neteaseAccountRepository.session.first()?.profile?.userId?.toString()
            MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN ->
                sessionAccountId(platformAccountRepository.session(source).first()).takeIf(String::isNotBlank)
            else -> null
        }
        if (actualOwner != expected) throw BatchAccountChanged()
    }

    private fun canStartBatch(batch: DailyRecommendationBatch): Boolean = supportsBatchActions && loggedIn.value &&
        batch.source == source && batch.accountId == accountId.value && batch.collection == collection &&
        !batchBusy.value && resolvingKey.value == null && favoritePendingKeys.value.isEmpty() &&
        batch.songs.isNotEmpty() && batch.songs.all { it.source == source }

    internal fun playNextBatch(batch: DailyRecommendationBatch, onCompleted: () -> Unit) {
        if (!canStartBatch(batch)) return
        batchBusy.value = true
        batchJob = viewModelScope.launch {
            val ready = mutableListOf<Song>()
            var queueCommitStarted = false
            try {
                for (song in batch.songs) {
                    checkBatchOwner(batch.accountId)
                    try {
                        val resolution = resolvePlayback(song, batch.accountId)
                        checkBatchOwner(batch.accountId)
                        resolution.song?.let(ready::add)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (changed: BatchAccountChanged) {
                        throw changed
                    } catch (_: Exception) { /* Other real songs can still resolve. */ }
                }
                checkBatchOwner(batch.accountId)
                if (ready.isEmpty()) {
                    val message = "所选歌曲暂时无法播放，未加入下一首"
                    notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                    return@launch
                }
                // One ordered commit: cancellation during resolution leaves the queue untouched.
                queueCommitStarted = true
                playerController.playNextBatch(ready.toList())
                val message = if (ready.size == batch.songs.size) "已将 ${ready.size} 首歌曲按原顺序设为下一首"
                    else "已按原顺序加入下一首 ${ready.size}/${batch.songs.size} 首，其余歌曲暂时无法播放"
                notice.value = message
                AppNoticeCenter.post(message, failure = ready.size != batch.songs.size)
                if (ready.size == batch.songs.size) onCompleted()
            } catch (cancelled: CancellationException) {
                notice.value = if (queueCommitStarted) "批量加入下一首已中断，请查看当前队列"
                    else "批量加入下一首已取消，未修改队列"
                throw cancelled
            } catch (_: BatchAccountChanged) {
                val message = "账号已变化，批量操作已取消，未修改队列"
                notice.value = message
                AppNoticeCenter.post(message, failure = true)
            } catch (_: Exception) {
                val message = "批量加入下一首未完成，请查看当前队列"
                notice.value = message
                AppNoticeCenter.post(message, failure = true)
            } finally {
                batchBusy.value = false
            }
        }
    }

    internal fun addBatchToPlaylist(target: RemotePlaylist, batch: DailyRecommendationBatch, onCompleted: () -> Unit) {
        if (source != MusicSource.NETEASE || !canStartBatch(batch)) return
        if (!target.owned) {
            val message = "请选择当前账号可编辑的网易云歌单"
            notice.value = message
            AppNoticeCenter.post(message, failure = true)
            return
        }
        collectBatch(batch, target.name, onCompleted) { song ->
            addNeteaseSong(target, song, batch.accountId)
        }
    }

    internal fun addBatchToPlaylist(target: PlatformPlaylist, batch: DailyRecommendationBatch, onCompleted: () -> Unit) {
        if (!canStartBatch(batch)) return
        if (!batch.songs.all { target.writableForPlayerSong(it) }) {
            val message = "请选择当前账号可编辑的${source.displayName}歌单"
            notice.value = message
            AppNoticeCenter.post(message, failure = true)
            return
        }
        collectBatch(batch, target.name, onCompleted) { song ->
            platformAccountRepository.addToPlaylist(
                target,
                song,
                expectedOwner = batch.accountId.takeUnless { it.startsWith("pending:") },
                expectedCredentialGeneration = batch.accountId.removePrefix("pending:")
                    .takeIf { batch.accountId.startsWith("pending:") },
            )
        }
    }

    private fun collectBatch(batch: DailyRecommendationBatch, targetName: String, onCompleted: () -> Unit,
        addSong: suspend (Song) -> Unit) {
        if (!canStartBatch(batch)) return
        batchBusy.value = true
        batchJob = viewModelScope.launch {
            var completed = 0
            var failed = 0
            var attempted = 0
            var accountChanged = false
            try {
                for (song in batch.songs) {
                    try {
                        checkBatchOwner(batch.accountId)
                        attempted++
                        addSong(song)
                        checkBatchOwner(batch.accountId)
                        completed++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: BatchAccountChanged) {
                        accountChanged = true
                        break
                    } catch (_: Exception) {
                        failed++
                    }
                }
                if (!accountChanged) try { checkBatchOwner(batch.accountId) }
                    catch (_: BatchAccountChanged) { accountChanged = true }
                val message = when {
                    accountChanged -> "账号已变化，批量操作已停止；此前确认完成 $completed 首"
                    failed == 0 -> "已将 $completed 首歌曲收藏到《$targetName》"
                    completed == 0 -> "$failed 首歌曲的收藏未能确认完成，请刷新歌单后检查"
                    else -> "已确认收藏 $completed 首，另有 $failed 首未能确认，请刷新歌单后检查"
                }
                notice.value = message
                AppNoticeCenter.post(message, failure = accountChanged || failed > 0)
                if (completed == batch.songs.size && !accountChanged) onCompleted()
            } catch (cancelled: CancellationException) {
                notice.value = "批量收藏已取消；此前确认完成 $completed/${batch.songs.size} 首" +
                    if (attempted > completed) "，其余请刷新歌单后核对" else ""
                throw cancelled
            } catch (_: Exception) {
                val message = "批量收藏未完成；此前确认完成 $completed/${batch.songs.size} 首，请刷新歌单后检查"
                notice.value = message
                AppNoticeCenter.post(message, failure = true)
            } finally {
                batchBusy.value = false
            }
        }
    }

    internal fun cancelBatch() { batchJob?.cancel() }

    fun clearNotice() { notice.value = null }

    private fun clearSongs() {
        songs.value = emptyList()
        playbackAvailability.clear()
    }
}

@Composable
fun DailyRecommendationScreen(
    onOpenMine: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: DailyRecommendationViewModel = hiltViewModel(),
) {
    val motion = LocalSongMotion.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val loggedIn by viewModel.loggedIn.collectAsStateWithLifecycle()
    val songs = viewModel.songs.collectAsStateWithLifecycle().value
    val currentSong by viewModel.currentSong.collectAsStateWithLifecycle()
    val sessionReady by viewModel.sessionMetadataReady.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val playingSongKey = if (isPlaying) currentSong?.stableKey else null
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val qqDailyLoadError by viewModel.qqDailyLoadError.collectAsStateWithLifecycle()
    val resolvingKey by viewModel.resolvingKey.collectAsStateWithLifecycle()
    val playbackRequestKey by viewModel.playbackRequestKey.collectAsStateWithLifecycle()
    val favoritePendingKeys by viewModel.favoritePendingKeys.collectAsStateWithLifecycle()
    val batchBusy by viewModel.batchBusy.collectAsStateWithLifecycle()
    val accountId = viewModel.accountId.collectAsStateWithLifecycle().value
    val badgeSongs = if (viewModel.source == MusicSource.QQ && accountId != null && songs.isNotEmpty()) {
        key(viewModel, accountId, songs) {
            val updates = remember { viewModel.qqDailyBadgeRows(songs) }
            updates.collectAsStateWithLifecycle(initialValue = songs).value
        }
    } else songs
    val favorites = key(viewModel, accountId) {
        val states = remember { viewModel.songFavorites(accountId) }
        states.collectAsStateWithLifecycle(initialValue = CatalogSongFavorites(viewModel.source)).value
    }
    val toggleFavorite: (Song) -> Unit = { song -> viewModel.toggleFavorite(song, favorites) }
    val batchAvailable = viewModel.supportsBatchActions
    val coverShelfEnabled = supportsDailyShelf(viewModel.source, viewModel.collection)
    // Do not start a photo renderer or a comment fetch before the saved choice arrives.
    val cdMode = if (coverShelfEnabled) {
        viewModel.dailyCdShelfEnabled.collectAsStateWithLifecycle(initialValue = null).value ?: return
    } else false
    val playerListScope = recommendationPlayerScope(viewModel.source, viewModel.collection)
    val shelfAvailable = coverShelfEnabled && loggedIn && !accountId.isNullOrBlank() && songs.isNotEmpty()
    // Seed the first drawable frame, including a list that arrived asynchronously.
    // Once shown, neither a song change nor a refresh should take over browsing.
    var shelfWasReady by rememberSaveable(accountId) { mutableStateOf(false) }
    val canSeedShelf = shelfAvailable && (currentSong != null || sessionReady)
    val shelfPosition = rememberSaveable(accountId, shelfWasReady || canSeedShelf) {
        mutableFloatStateOf(if (canSeedShelf) initialDailyShelfPosition(songs, currentSong) else 0f)
    }
    var openedCdSongKey by rememberSaveable(accountId) { mutableStateOf<String?>(null) }
    var cdMoreExpanded by remember(accountId, cdMode) { mutableStateOf(false) }
    var inspectedCdSongKey by rememberSaveable(accountId, cdMode) { mutableStateOf<String?>(null) }
    var showSongList by rememberSaveable(accountId) { mutableStateOf(false) }
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember(viewModel, accountId) { mutableStateOf<Song?>(null) }
    val addToPlaylist: (Song) -> Unit = { song ->
        if (accountId != null && accountId == viewModel.accountId.value && song.source == viewModel.source) addTarget = song
    }
    var batchAddTarget by remember(viewModel, accountId) { mutableStateOf<DailyRecommendationBatch?>(null) }
    val selection = rememberPlaylistBatchSelection(songs,
        resetKey = "${viewModel.source}:${viewModel.collection}:$accountId")
    val refreshAvailable = loggedIn && !batchBusy && !selection.active && !cdMoreExpanded &&
        addTarget == null && batchAddTarget == null
    val activeAccount = accountId
    val generation = favorites.credentialGeneration
    if (viewModel.source == MusicSource.QISHUI && activeAccount != null && generation != null && songs.isNotEmpty()) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(viewModel, lifecycle, activeAccount, generation, songs) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.prepareDailyHearts(songs, activeAccount, generation)
            }
        }
    }
    if (viewModel.source == MusicSource.QQ && activeAccount != null && refreshAvailable) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(viewModel, lifecycle, activeAccount) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    viewModel.checkQqDailyWindow(activeAccount)
                    delay(DailyRecommendationRefresh.millisUntilNextWindow())
                }
            }
        }
    }
    if (viewModel.source == MusicSource.NETEASE && activeAccount != null && refreshAvailable) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        // NavHost resumes only the owning route. Retained surfaces remain idle.
        LaunchedEffect(viewModel, lifecycle, activeAccount) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Let the card-to-page expansion animation settle before background revalidation.
                delay(380L)
                viewModel.checkNeteaseRecommendations(activeAccount)
                while (viewModel.collection == NeteaseRecommendationCollection.DAILY && isActive) {
                    delay(NeteaseRecommendationRefresh.millisUntilNextDailyWindow())
                    viewModel.checkNeteaseRecommendations(activeAccount)
                }
            }
        }
    }
    val visibleSongs = remember(songs) { songs.mapIndexed { index, song -> index to song } }
    val playAll = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        viewModel.playAll(songs, accountId, onStarted = {})
    }
    val leaveSelection = {
        // Read no last-composed busy flag: a just-started job must also accept this Back.
        viewModel.cancelBatch()
        selection.finish()
    }
    BackHandler(enabled = batchAvailable && selection.active, onBack = leaveSelection)
    BackHandler(enabled = shelfAvailable && showSongList && !selection.active) { showSongList = false }
    LaunchedEffect(showSongList) {
        cdMoreExpanded = false
        focusManager.clearFocus()
    }
    LaunchedEffect(songs, accountId, shelfAvailable, canSeedShelf, cdMode) {
        if (!shelfAvailable) return@LaunchedEffect
        if (canSeedShelf && !shelfWasReady) {
            shelfWasReady = true
            // Start alongside the card surface, before navigation and the entrance spring finish.
            if (!cdMode) songs.getOrNull(shelfPosition.floatValue.roundToInt())?.let {
                viewModel.warmPaperComment(it, accountId.orEmpty())
            }
        }
        // A refresh can reorder the inspected record while the list hides the rack.
        shelfPosition.floatValue = restoredDailyShelfPosition(songs, shelfPosition.floatValue, inspectedCdSongKey)
        if (inspectedCdSongKey != null && songs.none { it.stableKey == inspectedCdSongKey }) inspectedCdSongKey = null
        if (openedCdSongKey != null && songs.none { it.stableKey == openedCdSongKey }) openedCdSongKey = null
    }
    LaunchedEffect(isPlaying, currentSong?.stableKey, songs) {
        val activeKey = currentSong?.stableKey
        if (!isPlaying || activeKey == null || songs.none { it.stableKey == activeKey }) {
            openedCdSongKey = null
        }
    }
    val canWarmPlaybackTransport = viewModel.source == MusicSource.NETEASE && loggedIn && songs.isNotEmpty()
    LaunchedEffect(viewModel, accountId, canWarmPlaybackTransport) {
        if (canWarmPlaybackTransport && !accountId.isNullOrBlank()) {
            delay(460L)
            viewModel.warmPlaybackTransport()
        }
    }

    val pullRefreshState = rememberSongCollectionPullState()
    val shelfBackground = remember(viewModel, accountId) { mutableStateOf<DailyHeaderSource?>(null) }
    val listBackground = remember(viewModel, accountId) { mutableStateOf<DailyHeaderSource?>(null) }
    val playFromShelf: (Int) -> Unit = { index ->
        val requestedSong = songs.getOrNull(index)
        if (requestedSong != null && viewModel.resolvingKey.value == null &&
            !viewModel.batchBusy.value && accountId == viewModel.accountId.value &&
            viewModel.songs.value.getOrNull(index)?.stableKey == requestedSong.stableKey
        ) {
            if (viewModel.currentSong.value?.stableKey == requestedSong.stableKey) {
                // A paused track may belong to another queue. Resume it in place.
                if (!viewModel.isPlaying.value) inspectedCdSongKey = requestedSong.stableKey
                viewModel.toggleCurrentPlayback()
            } else {
                inspectedCdSongKey = requestedSong.stableKey
                viewModel.play(index, songs, accountId, fromCd = true) {
                    val startedKey = viewModel.currentSong.value?.stableKey
                        ?.takeIf { key -> songs.any { it.stableKey == key } }
                        ?: requestedSong.stableKey
                    openedCdSongKey = startedKey
                }
            }
        }
    }
    val pageContent: @Composable (Boolean, Boolean, State<Float>?, () -> Float) -> Unit = { displayShelf, ownsInput, exposure, swipeProgress ->
        if (shelfAvailable && exposure != null) {
            // Input changes hands immediately. Keep each artwork producer for its full
            // visible lifetime so the header can still sample the outgoing page.
            val slot = if (displayShelf) shelfBackground else listBackground
            val background = LocalGlassBackgroundBackdrop.current
            if (background != null) DisposableEffect(background, slot, exposure) {
                val entry = DailyHeaderSource(background, exposure)
                slot.value = entry
                onDispose { if (slot.value === entry) slot.value = null }
            }
        }
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                // The paper lifts into the clear space under the header. The list keeps its full inset.
                if (shelfAvailable) Spacer(Modifier.height(
                    if (displayShelf && !cdMode) RecommendationHeaderHeight - 18.dp else RecommendationHeaderHeight))
                else DailyRecommendationHeader(
                    source = viewModel.source,
                    collection = viewModel.collection,
                    refreshEnabled = refreshAvailable && !loading,
                    onRefresh = viewModel::refresh,
                    pullProgress = { pullRefreshState.distanceFraction },
                    refreshing = refreshing,
                )
    
                if (!displayShelf) Box(Modifier.fillMaxWidth().playlistWallHeaderCollapseSpace(LocalPlaylistHeaderCollapse.current))
                if (batchAvailable && loggedIn && !displayShelf && (viewModel.source != MusicSource.QQ || songs.isNotEmpty())) PlaylistBatchBar(
                    selection = selection,
                    visibleSongs = visibleSongs,
                    countLabel = "${songs.size} 首",
                    canPlay = songs.isNotEmpty() && resolvingKey == null && !batchBusy,
                    onPlayAll = playAll,
                    busy = batchBusy || resolvingKey != null || favoritePendingKeys.isNotEmpty(),
                    canRemove = false,
                    onPlayNext = {
                        viewModel.captureBatch(selection.selectedSongs(songs), accountId)?.let {
                            viewModel.playNextBatch(it, selection::finish)
                        }
                    },
                    onCollect = {
                        batchAddTarget = viewModel.captureBatch(selection.selectedSongs(songs), accountId)
                    },
                )
    
                when {
                    !loggedIn -> LoginRequired(viewModel.source, onOpenMine)
                    loading && !refreshing && songs.isEmpty() -> {
                        if (coverShelfEnabled) {
                            val status = "正在准备每日推荐"
                            Box(Modifier.fillMaxSize().semantics { stateDescription = status },
                                contentAlignment = Alignment.Center) {
                                DailyCdPreparationLabel(status)
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    displayShelf && cdMode -> DailyDiscShelf(
                        songs = songs,
                        badgeSongs = badgeSongs,
                        rendererOwnerKey = "${viewModel.source.name}:${viewModel.collection.name}:${accountId.orEmpty()}",
                        positionState = shelfPosition,
                        openedSongKey = if (playingSongKey != null && songs.any { it.stableKey == playingSongKey }) playingSongKey else openedCdSongKey,
                        inspectedSongKey = inspectedCdSongKey,
                        playingSongKey = playingSongKey,
                        onInspect = { inspectedCdSongKey = it },
                        busy = batchBusy || (resolvingKey != null && playbackRequestKey == null),
                        playBusy = playbackRequestKey != null,
                        favoritePendingKeys = favoritePendingKeys,
                        canStartPlayback = { viewModel.resolvingKey.value == null && !viewModel.batchBusy.value },
                        favoriteFor = favorites::lookup,
                        onPlay = playFromShelf,
                        onTogglePlaying = viewModel::toggleCurrentPlayback,
                        onToggleFavorite = toggleFavorite,
                        onShowList = { showSongList = true },
                        onPlayNext = viewModel::playNext,
                        onAddToPlaylist = addToPlaylist,
                        moreExpanded = cdMoreExpanded,
                        onMoreExpandedChange = { cdMoreExpanded = it },
                        onboardingActive = ownsInput,
                        modifier = Modifier.weight(1f),
                        swipeProgress = swipeProgress,
                    )
                    displayShelf -> DailyCoverShelf(
                        songs = songs,
                        badgeSongs = badgeSongs,
                        rendererOwnerKey = "${viewModel.source.name}:${viewModel.collection.name}:${accountId.orEmpty()}",
                        positionState = shelfPosition,
                        openedSongKey = if (playingSongKey != null && songs.any { it.stableKey == playingSongKey }) playingSongKey else openedCdSongKey,
                        inspectedSongKey = inspectedCdSongKey,
                        playingSongKey = playingSongKey,
                        onInspect = { inspectedCdSongKey = it },
                        favoriteFor = favorites::lookup,
                        onHeart = { song ->
                            if (accountId == viewModel.accountId.value && accountId == favorites.owner &&
                                !batchBusy && viewModel.songs.value.any { it.platformRowKey() == song.platformRowKey() }) {
                                viewModel.toggleFavorite(song, favorites)
                            } else false
                        },
                        busy = batchBusy || (resolvingKey != null && playbackRequestKey == null),
                        playbackRequestKey = playbackRequestKey,
                        canStartPlayback = { viewModel.resolvingKey.value == null && !viewModel.batchBusy.value },
                        warmComment = { song ->
                            if (ownsInput && !showSongList) viewModel.warmPaperComment(song, accountId.orEmpty())
                        },
                        lyrics = { selectedSong, ready, entering, area ->
                            DailyPaperCaption(
                                song = selectedSong, viewModel = viewModel, owner = accountId.orEmpty(),
                                currentSong = currentSong, isPlaying = isPlaying,
                                ready = ready, entering = entering, modifier = area,
                            )
                        },
                        onPlay = playFromShelf,
                        onShowList = { showSongList = true },
                        onboardingActive = ownsInput,
                        modifier = Modifier.weight(1f),
                        swipeProgress = swipeProgress,
                    )
                    else -> Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
                        RecommendationSongList(
                            songs = songs,
                            badgeSongs = badgeSongs,
                            playerListScope = playerListScope,
                            title = if (batchAvailable) null else "今日歌曲",
                            emptyMessage = if (viewModel.source == MusicSource.QQ) qqDailyLoadError ?: "QQ 音乐今天的每日推荐暂无曲目"
                                else "这份推荐暂时不可用",
                            palette = palette,
                            resolvingKey = resolvingKey,
                            canStartPlayback = { viewModel.resolvingKey.value == null && !viewModel.batchBusy.value },
                            favoriteFor = favorites::lookup,
                            refreshing = refreshing,
                            refreshEnabled = ownsInput && (refreshing || refreshAvailable && !loading),
                            onReload = viewModel::refresh,
                            onPlay = { index -> viewModel.play(index, songs, accountId, onStarted = onOpenPlayer) },
                            onPlayNext = viewModel::playNext,
                            onToggleFavorite = toggleFavorite,
                            onAddToPlaylist = addToPlaylist,
                            selection = selection.takeIf { batchAvailable },
                            batchBusy = batchBusy,
                        )
                    }
                }
            }
        }
    
        val batch = batchAddTarget
        val pickerSong = addTarget ?: batch?.songs?.firstOrNull()
        if (ownsInput && accountId != null && pickerSong != null && (batch == null || batch.accountId == accountId)) {
            key(viewModel, accountId, pickerSong.platformRowKey(), batch) {
                DailyPlaylistDialog(viewModel, pickerSong, accountId, batch, playbackGlassColor, selection::finish) {
                    addTarget = null
                    batchAddTarget = null
                }
            }
        }
    }
    val focusedShelfIndex by remember(songs, shelfPosition) {
        derivedStateOf {
            if (songs.isEmpty()) 0
            else clampDailyCoverShelfPosition(shelfPosition.floatValue, songs.size).roundToInt().coerceIn(songs.indices)
        }
    }
    val focusedShelfSong = if (shelfAvailable) songs[focusedShelfIndex.coerceIn(songs.indices)] else null
    val sharedShelfTint by animateColorAsState(
        targetValue = if (focusedShelfSong != null) {
            rememberArtworkGlassColor(focusedShelfSong.albumArtUri, focusedShelfSong.albumId)
        } else playbackGlassColor,
        animationSpec = motion.color(),
        label = "dailySharedShelfTint",
    )
    val sharedShelfDiffuse = rememberArtworkDiffusion(focusedShelfSong?.albumArtUri)
    val pageScene: @Composable (Boolean, Boolean, State<Float>?, () -> Float) -> Unit = { displayShelf, ownsInput, exposure, swipeProgress ->
        if (displayShelf && shelfAvailable && focusedShelfSong != null) {
            val shelfContent: @Composable () -> Unit = {
                SongCollectionPagePullRefresh(
                    refresh = SongCollectionRefresh(
                        refreshing = refreshing && ownsInput,
                        enabled = ownsInput && (refreshing || refreshAvailable && !loading),
                        onRefresh = viewModel::refresh,
                        state = if (ownsInput) pullRefreshState else null,
                        showIndicator = false,
                    ),
                    needsVerticalGestureSource = true,
                ) { pageContent(true, ownsInput, exposure, swipeProgress) }
            }
            if (cdMode) {
                DailyShelfBackdrop(
                    playerListScope = playerListScope,
                    fallbackColor = playbackGlassColor,
                    tint = { sharedShelfTint },
                    diffuse = sharedShelfDiffuse,
                    content = shelfContent,
                )
            } else {
                DailyCoverShelfScene(
                    songs = songs,
                    position = shelfPosition,
                    focus = focusedShelfIndex,
                    playerListScope = playerListScope,
                    fallbackColor = playbackGlassColor,
                    content = shelfContent,
                )
            }
        }
        else PlaylistDetailScene(
            songs = songs,
            palette = palette,
            selectionActive = batchAvailable && selection.active,
            artworkDataReady = !loading || refreshing,
            hasHeroContent = false,
            navigationHeight = RecommendationHeaderHeight,
            refresh = SongCollectionRefresh(
                refreshing = refreshing && ownsInput,
                enabled = ownsInput && (refreshing || refreshAvailable && !loading),
                onRefresh = viewModel::refresh,
                state = if (ownsInput) pullRefreshState else null,
                showIndicator = false,
            ),
            immediateUnderlay = if (shelfAvailable) ({
                DailyCoverShelfAtmosphereLayer(
                    tint = { sharedShelfTint },
                    diffuse = sharedShelfDiffuse,
                    modifier = Modifier.fillMaxSize(),
                )
            }) else null,
        ) {
            val wall = LocalGlassBackgroundBackdrop.current
            // Every platform and its floating pickers share this real wall outside its producer.
            CompositionLocalProvider(LocalCoverBackdrop provides wall, LocalPopupCoverBackdrop provides wall) {
                pageContent(false, ownsInput, exposure, swipeProgress)
            }
        }
    }
    if (shelfAvailable) key(viewModel.source, viewModel.collection, accountId) {
        val showReturn = showSongList && !selection.active
        // Expand the top-right disc return capsule only after release commits the list transition,
        // never prematurely during an unreleased upward drag on the CD shelf.
        val returnCapsuleExpansion by animateFloatAsState(
            targetValue = if (showReturn) 1f else 0f,
            animationSpec = motion.spatialSpring(.68f, 480f),
            label = "dailyReturnCapsuleExpansion",
        )
        DailyRecommendationSwipeViewport(
            showingList = showSongList,
            showReturn = showReturn,
            enabled = !selection.active && !batchBusy && !cdMoreExpanded &&
                addTarget == null && batchAddTarget == null,
            onSwitch = { showSongList = !showSongList },
        ) { swipeProgress ->
            AnimatedContent(
                targetState = showSongList,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    // Keep the outgoing backdrop opaque while the incoming scene fades in (no SrcOver
                    // transparency dip and no top-edge vertical gap exposing a black window behind glass).
                    (fadeIn(motion.optical(DailyPageEnterMs)) togetherWith
                        fadeOut(motion.optical(DailyPageExitMs, delayMillis = 60))).using(null)
                },
                label = "dailyRecommendationView",
            ) { displayedList ->
                val ownsInput = displayedList == showSongList
                val exposure = transition.animateFloat(
                    transitionSpec = {
                        motion.optical(
                            if (targetState == EnterExitState.Visible) DailyPageEnterMs else DailyPageExitMs,
                            delayMillis = if (targetState == EnterExitState.Visible) 0 else 60,
                        )
                    },
                    label = "dailyHeaderArtwork",
                ) { if (it == EnterExitState.Visible) 1f else 0f }
                Box(Modifier.paintOnlyRetiringScene(!ownsInput).fillMaxSize()) {
                    pageScene(!displayedList, ownsInput, exposure, swipeProgress)
                }
            }
            // One fixed lens. The existing chrome material maps both moving backgrounds
            // into its local coordinates and blends them before blur, refraction and rim.
            val shelf = shelfBackground.value
            val list = listBackground.value
            val background = list?.backdrop ?: shelf?.backdrop
            val handoff = remember(shelf, list) {
                if (shelf == null || list == null) null else ChromeBackdropHandoff(shelf.backdrop) {
                    dailyHeaderListWeight(shelf.alpha.value, list.alpha.value)
                }
            }
            CompositionLocalProvider(
                LocalGlassBackgroundBackdrop provides background,
                LocalCoverBackdrop provides background,
                LocalGlassDarkInk provides false,
                LocalContentColor provides Color.White,
            ) {
                DailyRecommendationHeader(
                    source = viewModel.source,
                    collection = viewModel.collection,
                    refreshEnabled = refreshAvailable && !loading,
                    onRefresh = viewModel::refresh,
                    onReturnToShelf = if (showReturn) ({ showSongList = false }) else null,
                    shelfExpansion = { returnCapsuleExpansion },
                    backdropHandoff = handoff,
                    pullProgress = { pullRefreshState.distanceFraction },
                    refreshing = refreshing,
                    modifier = Modifier.windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                )
            }
        }
    } else pageScene(false, true, null) { 0f }
}

@Composable
private fun DailyPlaylistDialog(
    viewModel: DailyRecommendationViewModel,
    song: Song,
    owner: String,
    batch: DailyRecommendationBatch?,
    glassColor: Color,
    onBatchCompleted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val editorSong = song.takeIf { batch == null }
    if (song.source == MusicSource.NETEASE) {
        PlayerPlaylistPicker({ viewModel.writableNeteasePlaylists(owner, it) }) { directory, refresh, current ->
            NeteaseAddToPlaylistDialog(
                playlists = directory.rows,
                loading = directory.loading,
                onAddTo = { id ->
                    val target = directory.currentRow(current(), id) { it.id }
                    if (target != null && directory.owner == owner) {
                        if (batch == null) viewModel.addToNeteasePlaylist(target, song, owner)
                        else viewModel.addBatchToPlaylist(target, batch, onBatchCompleted)
                    }
                    onDismiss()
                },
                onRefresh = refresh,
                allowCreate = directory.owner == owner,
                expectedOwner = owner,
                onDismiss = onDismiss,
                song = editorSong,
                glassColor = glassColor,
                errorMessage = directory.errorMessage,
            )
        }
    } else {
        PlayerPlaylistPicker({ viewModel.writablePlatformPlaylists(song, owner, it) }) { directory, refresh, current ->
            PlatformAddToPlaylistDialog(
                source = song.source,
                playlists = directory.rows,
                loading = directory.loading,
                onAddTo = { playlist ->
                    val target = directory.currentRow(current(), playlist.id) { it.id }
                    if (target != null && directory.owner == owner) {
                        if (batch == null) viewModel.addToPlatformPlaylist(target, song, owner)
                        else viewModel.addBatchToPlaylist(target, batch, onBatchCompleted)
                    }
                    onDismiss()
                },
                onRefresh = refresh,
                allowCreate = directory.owner == owner,
                expectedOwner = owner,
                onDismiss = onDismiss,
                song = editorSong,
                glassColor = glassColor,
                errorMessage = directory.errorMessage,
            )
        }
    }
}

@Composable
private fun RecommendationSongList(
    songs: List<Song>,
    badgeSongs: List<Song>,
    playerListScope: String,
    title: String?,
    emptyMessage: String,
    palette: ListeningCardPalette,
    resolvingKey: String?,
    canStartPlayback: () -> Boolean,
    favoriteFor: (Song) -> Boolean?,
    refreshing: Boolean,
    refreshEnabled: Boolean,
    onReload: () -> Unit,
    onPlay: (Int) -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    joinedContainer: Boolean = false,
    selection: PlaylistBatchSelection? = null,
    batchBusy: Boolean = false,
) {
    val rowKeys = remember(songs) { songCollectionRowKeys(songs) }
    val content: @Composable () -> Unit = {
        PlaylistGlassLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 132.dp),
        ) {
            if (songs.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Filled.CloudOff, contentDescription = null)
                        Spacer(Modifier.height(8.dp))
                        Text(emptyMessage)
                        Button(onClick = onReload, enabled = refreshEnabled && !refreshing,
                            modifier = Modifier.padding(top = 12.dp)) {
                            Text("重新加载")
                        }
                    }
                }
            } else {
                if (title != null) item {
                    Text(
                        "$title · ${songs.size} 首",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = RecommendationHorizontalPadding, vertical = 16.dp),
                    )
                    HorizontalDivider(
                        Modifier.padding(horizontal = RecommendationHorizontalPadding),
                        color = Color.White.copy(alpha = .18f),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                itemsIndexed(songs, key = { index, song -> rowKeys.getOrNull(index) ?: "${song.platformRowKey()}_$index" }, contentType = { _, _ -> "daily_song" }) { index, song ->
                    val isFavorite = favoriteFor(song)
                    val row: @Composable () -> Unit = { AccountPlaylistSongRow(
                        song = song,
                        vipBadgeSong = badgeSongs.getOrNull(index) ?: song,
                        isFavorite = isFavorite == true,
                        favoriteStatusKnown = isFavorite != null,
                        busy = resolvingKey == song.platformRowKey() || batchBusy,
                        selectionMode = selection?.active == true,
                        canStartPlayback = canStartPlayback,
                        canRemoveFromCurrent = false,
                        onPlay = { onPlay(index) },
                        onPlayNext = { onPlayNext(song) },
                        onToggleFavorite = { onToggleFavorite(song) },
                        onAddToPlaylist = { onAddToPlaylist(song) },
                        onRemoveFromCurrent = {},
                    ) }
                    if (selection != null) PlaylistSelectableSongRow(selection, index, song,
                        enabled = !batchBusy && resolvingKey == null, content = row)
                    else row()
                    if (index < songs.lastIndex) {
                        PlaylistSongDivider(
                            palette = palette,
                            contentStartPadding = 80.dp,
                        )
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalSongPlayerListScope provides playerListScope) {
        if (joinedContainer) {
            content()
        } else {
            PlaylistGlassListCard(
                palette = palette,
                followSongListEnd = true,
                modifier = Modifier.fillMaxSize().padding(horizontal = PageCardMetrics.HorizontalPadding),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun LoginRequired(source: MusicSource, onOpenMine: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.CloudOff, contentDescription = null)
            Spacer(Modifier.height(10.dp))
            Text("登录${source.displayName}后获取专属推荐", fontWeight = FontWeight.SemiBold)
            Button(onClick = onOpenMine, modifier = Modifier.padding(top = 14.dp)) { Text("前往我的账号") }
        }
    }
}
