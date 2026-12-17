package com.songguomusic.app.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.listening.ListeningHistoryCursor
import com.songguomusic.app.data.listening.ListeningHistoryDaySummary
import com.songguomusic.app.data.listening.ListeningHistoryEntry
import com.songguomusic.app.data.listening.ListeningHistoryQuery
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.player.history.HistoryReplayStatus
import com.songguomusic.app.player.history.ListeningHistoryReplay
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ListeningHistoryDetailState(
    val date: LocalDate? = null,
    val query: ListeningHistoryQuery = ListeningHistoryQuery(),
    val entries: List<ListeningHistoryEntry> = emptyList(),
    val summary: ListeningHistoryDaySummary? = null,
    val cursor: ListeningHistoryCursor? = null,
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val hasChanges: Boolean = false,
    val focusedEventId: String? = null,
    val canReturnToSearch: Boolean = false,
    val error: String? = null,
    val operation: String? = null,
    val feedback: String? = null,
    val canOpenPlayer: Boolean = false,
)

/** Owns only screen requests. Generation checks reject a previous date's late result. */
@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ListeningHistoryDetailViewModel @Inject constructor(
    private val records: ListeningRecordRepository,
    private val archive: com.songguomusic.app.data.musicarchive.MusicArchiveRepository,
    private val replay: ListeningHistoryReplay,
) : ViewModel() {
    private val mutableState = MutableStateFlow(ListeningHistoryDetailState())
    val state: StateFlow<ListeningHistoryDetailState> = mutableState.asStateFlow()
    private var initialized = false
    private var generation = 0L
    private var readJob: Job? = null
    private var summaryJob: Job? = null
    private var replayJob: Job? = null
    private var replayGeneration = 0L
    private var searchReturn: ListeningHistoryQuery? = null

    init {
        viewModelScope.launch {
            records.history.observeChanges().collect {
                if (initialized && !mutableState.value.loading) {
                    // The summary continues live; an explicit refresh preserves the reader's position.
                    mutableState.update { state -> state.copy(hasChanges = true) }
                }
            }
        }
    }

    fun initialize(date: LocalDate?) = initialize(date, cancelShared = true)

    internal fun initialize(date: LocalDate?, cancelShared: Boolean) {
        if (initialized) {
            val current = mutableState.value
            open(current.date, current.query, cancelShared = cancelShared)
            return
        }
        initialized = true
        open(date, date?.let { ListeningHistoryQuery(from = it, to = it) } ?: ListeningHistoryQuery(),
            cancelShared = cancelShared)
    }

    internal val replayActivity get() = replay.activity
    internal val replayIdle: Boolean get() = replayJob?.isActive != true && state.value.operation == null
    internal fun cancelSharedReplayIfStillQuiet(generation: Long): Long? = replay.cancelIfStillQuiet(generation)

    fun showDay(date: LocalDate, eventId: String? = null) {
        if (mutableState.value.date == null) searchReturn = mutableState.value.query
        open(date, ListeningHistoryQuery(from = date, to = date), eventId)
    }

    fun search(query: ListeningHistoryQuery) {
        searchReturn = null
        open(null, query)
    }

    fun returnToSearch(): Boolean {
        val query = searchReturn ?: return false
        searchReturn = null
        open(null, query)
        return true
    }

    fun refresh() {
        val current = mutableState.value
        open(current.date, current.query)
    }

    private fun open(date: LocalDate?, query: ListeningHistoryQuery, eventId: String? = null,
        cancelShared: Boolean = true,
    ) {
        cancelReplay(cancelShared)
        readJob?.cancel()
        summaryJob?.cancel()
        val request = ++generation
        mutableState.value = ListeningHistoryDetailState(
            date = date, query = query, focusedEventId = eventId,
            canReturnToSearch = searchReturn != null,
        )
        if (date != null) summaryJob = viewModelScope.launch {
            try {
                records.history.observeDaySummary(date).collect { summary ->
                    if (request == generation) mutableState.update { it.copy(summary = summary) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == generation) mutableState.update { it.copy(error = "无法读取当天汇总，请重试") }
            }
        }
        readJob = viewModelScope.launch {
            try {
                val page = if (eventId != null && date != null) {
                    records.history.pageFrom(eventId, date) ?: records.history.page(query)
                } else records.history.page(query)
                if (request == generation) mutableState.update {
                    it.copy(entries = page.entries, cursor = page.nextCursor, loading = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == generation) mutableState.update { it.copy(loading = false, error = "记录读取失败，请重试") }
            }
        }
    }

    fun loadMore() {
        val current = mutableState.value
        val cursor = current.cursor ?: return
        if (current.loading || current.loadingMore) return
        val request = generation
        mutableState.update { it.copy(loadingMore = true, error = null) }
        readJob = viewModelScope.launch {
            try {
                val page = records.history.page(current.query, cursor = cursor)
                if (request == generation) mutableState.update {
                    it.copy(entries = (it.entries + page.entries).distinctBy(ListeningHistoryEntry::eventId),
                        cursor = page.nextCursor, loadingMore = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == generation) mutableState.update { it.copy(loadingMore = false, error = "下一页读取失败，已有记录仍可查看") }
            }
        }
    }

    fun play(entry: ListeningHistoryEntry) = runReplay("正在准备原来源歌曲") { replay.play(entry.eventId, entry.date) }
    fun enqueueNext(entry: ListeningHistoryEntry) = runReplay("正在加入下一首") { replay.enqueueNext(entry.eventId, entry.date) }
    fun playDay() = playDay(emptySet())

    internal fun playDay(excludedSources: Set<String>, includeShortListening: Boolean = true) {
        val date = mutableState.value.date ?: return
        runReplay("正在准备当天回听") {
            replay.playArchiveDay(date) { maxEntries ->
                archive.dayReplayEntries(
                    date = date,
                    limit = maxEntries + 1,
                    includeShortListening = includeShortListening,
                    excludedSources = excludedSources,
                )
            }
        }
    }

    private fun runReplay(label: String, action: suspend () -> com.songguomusic.app.player.history.HistoryReplayResult) {
        cancelReplay()
        val request = ++replayGeneration
        mutableState.update { it.copy(operation = label, feedback = null, canOpenPlayer = false) }
        val reservation = replay.reserve()
        replayJob = viewModelScope.launch {
            try {
                val result = action()
                if (request == replayGeneration) mutableState.update {
                    it.copy(operation = null, feedback = result.message,
                        canOpenPlayer = result.status == HistoryReplayStatus.STARTED)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == replayGeneration) mutableState.update {
                    it.copy(operation = null, feedback = "回听准备失败，请稍后重试")
                }
            }
        }.also { it.invokeOnCompletion { reservation.close() } }
    }

    fun cancelReplay() = cancelReplay(cancelShared = true)

    private fun cancelReplay(cancelShared: Boolean) {
        replayGeneration++
        if (cancelShared) replay.cancel()
        replayJob?.cancel()
        replayJob = null
        mutableState.update { it.copy(operation = null) }
    }

    /** Leaving is a barrier for both a late read and a late queue replacement. */
    fun leave() = leave(cancelShared = true)

    internal fun leave(cancelShared: Boolean) {
        cancelReplay(cancelShared)
        generation++
        readJob?.cancel()
        summaryJob?.cancel()
    }

    override fun onCleared() {
        replay.cancel()
        super.onCleared()
    }
}
