package com.songguomusic.app.data.musicarchive

import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import com.songguomusic.app.data.db.AppDatabase
import com.songguomusic.app.data.listening.ListeningHistoryEntry
import com.songguomusic.app.data.listening.ListeningHistoryQuery
import com.songguomusic.app.data.listening.ListeningRecordCodec
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.listening.ListeningStoredEvent
import com.songguomusic.app.data.listening.isOnlineListeningSource
import com.songguomusic.app.data.listening.toHistoryEntry
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** A bounded read model and a separate writing interface for personal memories. */
@Singleton
class MusicArchiveRepository @Inject constructor(
    private val database: AppDatabase,
    private val records: ListeningRecordRepository,
) {
    private val dao get() = database.musicArchiveDao()

    /** A playback event qualifies as a whole; only its actual positive day segments are summed. */
    suspend fun day(date: LocalDate, limit: Int = 12, offset: Int = 0, includeShortListening: Boolean = false,
        excludedSources: Set<String> = emptySet(), prioritizeCalendarCover: Boolean = false): MusicArchiveDay = withContext(Dispatchers.IO) {
        require(limit in 1..200 && offset >= 0)
        val day = date.toString()
        MusicArchiveCodec.validateDate(day)
        val excludedSourceKeys = calendarExcludedSourceKeys(excludedSources)
        records.initializeAndImportLegacy()
        database.withTransaction {
            val minimum = minimumListenedMs(includeShortListening)
            val summary = dao.monthSummary(day, day, minimum, excludedSourceKeys)
            // Wall pages put the actual date cover first. Rank it before paging so one
            // scoped song occupies one spot across all pages, including when it ranks low.
            val calendarCover = if (prioritizeCalendarCover) {
                dao.calendarCovers(day, day, minimum, excludedSourceKeys).singleOrNull()?.takeIf {
                    !ListeningRecordCodec.decodeMetadata(it.metadataJson).coverUri.isNullOrBlank()
                }
            } else null
            val rows = dao.dayTracks(day, limit, offset, minimum, excludedSourceKeys, calendarCover?.recordedOrder)
            val query = ListeningHistoryQuery(from = date, to = date)
            MusicArchiveDay(date, summary.recordedListenedMs, summary.legacyListenedMs, summary.totalTrackCount,
                summary.eventCount, rows.map { it.toTrack(query) },
                (offset + rows.size).takeIf { rows.isNotEmpty() && it < summary.totalTrackCount })
        }
    }

    /** Day replay uses the same grouped records from one snapshot, even if listening continues. */
    internal suspend fun dayReplayEntries(
        date: LocalDate, limit: Int, includeShortListening: Boolean, excludedSources: Set<String>,
    ): List<ListeningHistoryEntry> = withContext(Dispatchers.IO) {
        require(limit > 0)
        val day = date.toString()
        MusicArchiveCodec.validateDate(day)
        val query = ListeningHistoryQuery(from = date, to = date)
        records.initializeAndImportLegacy()
        database.withTransaction {
            dao.dayTracks(day, limit, 0, minimumListenedMs(includeShortListening),
                calendarExcludedSourceKeys(excludedSources)).map { it.toTrack(query).entry }
        }
    }

    suspend fun calendarCovers(month: YearMonth, today: LocalDate = LocalDate.now(),
        includeShortListening: Boolean = false, wall: Boolean = false,
        prefetchNeighbours: Boolean = false, excludedSources: Set<String> = emptySet()): List<MusicArchiveCalendarCover> = withContext(Dispatchers.IO) {
        if (month > YearMonth.from(today)) return@withContext emptyList()
        val excludedSourceKeys = calendarExcludedSourceKeys(excludedSources)
        records.initializeAndImportLegacy()
        val (from, to) = if (wall && prefetchNeighbours) {
            // Keep the adjacent Pager pages populated without clearing the displayed covers.
            val earliestMonth = YearMonth.of(1, 1)
            val previous = if (month > earliestMonth) month.minusMonths(1) else earliestMonth
            val todayMonth = YearMonth.from(today)
            val next = if (month < todayMonth) month.plusMonths(1) else todayMonth
            calendarBounds(previous, today, wall = true).first to
                calendarBounds(next, today, wall = true).second
        } else calendarBounds(month, today, wall)
        dao.calendarCovers(from.toString(), to.toString(),
            minimumListenedMs(includeShortListening), excludedSourceKeys).map { row ->
            MusicArchiveCalendarCover(LocalDate.parse(row.date), MusicArchiveTrackReference(row.eventId,
                row.trackKey, row.accountScopeKey, ListeningRecordCodec.decodeMetadata(row.metadataJson), row.date))
        }
    }

    /** Daily duration and distinct scoped songs use the same event eligibility as the day list. */
    suspend fun calendarDays(month: YearMonth, today: LocalDate = LocalDate.now(),
        includeShortListening: Boolean = false, wall: Boolean = false,
        excludedSources: Set<String> = emptySet()): List<MusicArchiveCalendarDay> = withContext(Dispatchers.IO) {
        if (month > YearMonth.from(today)) return@withContext emptyList()
        val (from, to) = calendarBounds(month, today, wall)
        readCalendarDays(from, to, includeShortListening, excludedSources)
    }

    internal suspend fun calendarDays(firstMonth: YearMonth, lastMonth: YearMonth, today: LocalDate,
        includeShortListening: Boolean, excludedSources: Set<String>): List<MusicArchiveCalendarDay> =
        withContext(Dispatchers.IO) {
            require(firstMonth <= lastMonth)
            if (firstMonth > YearMonth.from(today)) return@withContext emptyList()
            readCalendarDays(firstMonth.atDay(1), minOf(lastMonth.atEndOfMonth(), today),
                includeShortListening, excludedSources)
        }

    private suspend fun readCalendarDays(from: LocalDate, to: LocalDate, includeShortListening: Boolean,
        excludedSources: Set<String>): List<MusicArchiveCalendarDay> {
        val excludedSourceKeys = calendarExcludedSourceKeys(excludedSources)
        records.initializeAndImportLegacy()
        return dao.calendarDays(from.toString(), to.toString(),
            minimumListenedMs(includeShortListening), excludedSourceKeys).map { row ->
            MusicArchiveCalendarDay(LocalDate.parse(row.date), row.listenedMs, row.songCount)
        }
    }

    suspend fun trackHistory(reference: MusicArchiveTrackReference, before: LocalDate? = null,
        today: LocalDate = LocalDate.now(), includeShortListening: Boolean = false,
        limit: Int = 40): MusicArchiveTrackHistory = withContext(Dispatchers.IO) {
        require(limit in 1..100)
        MusicArchiveCodec.validateTrack(reference)
        records.initializeAndImportLegacy()
        database.withTransaction {
            val minimum = minimumListenedMs(includeShortListening)
            val track = dao.trackSummary(reference.trackKey, reference.accountScopeKey, today.toString(), minimum)
                ?.toTrack(ListeningHistoryQuery(to = today))
            val days = dao.trackDays(reference.trackKey, reference.accountScopeKey, today.toString(),
                before?.toString() ?: "9999-12-31", limit + 1, minimum)
                .map { MusicArchiveTrackDay(LocalDate.parse(it.date), it.listenedMs, it.eventCount) }
            MusicArchiveTrackHistory(reference, track, days.take(limit),
                days.take(limit).lastOrNull()?.date?.takeIf { days.size > limit })
        }
    }

    fun observeMemories(month: YearMonth? = null, limit: Int = 200): Flow<List<MusicArchiveMemory>> {
        require(limit in 1..MusicArchiveCodec.MAX_MEMORIES)
        val from = month?.atDay(1)?.toString() ?: "0001-01-01"
        val to = month?.atEndOfMonth()?.toString() ?: "9999-12-31"
        MusicArchiveCodec.validateDate(from)
        MusicArchiveCodec.validateDate(to)
        return dao.observeMemories(from, to, limit).map { rows -> rows.map { it.toMemory() } }.flowOn(Dispatchers.IO)
    }

    fun observeChanges(includeMemories: Boolean = true): Flow<Long> = callbackFlow {
        val revision = AtomicLong(0)
        val memoryTables = if (includeMemories) arrayOf("music_archive_memories") else emptyArray()
        val observer = object : InvalidationTracker.Observer("listening_events", "listening_segments",
            "listening_legacy_days", "listening_record_state", *memoryTables) {
            override fun onInvalidated(tables: Set<String>) { trySend(revision.incrementAndGet()) }
        }
        try {
            withContext(Dispatchers.IO) {
                records.initializeAndImportLegacy()
                database.invalidationTracker.addObserver(observer)
            }
            trySend(revision.get())
            awaitClose()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                database.invalidationTracker.removeObserver(observer)
            }
        }
    }.conflate()

    suspend fun saveMemory(draft: MusicArchiveMemoryDraft): MusicArchiveMemory = withContext(Dispatchers.IO) {
        records.initializeAndImportLegacy()
        database.withTransaction {
            val old = draft.id?.let { id -> requireNotNull(dao.memory(id)) { "这段记忆已被删除" }.toMemory() }
            // An unchanged association remains editable after its statistical records are removed.
            // New/changed associations must still match the actual original event and account scope.
            if (draft.track != null && draft.track != old?.track) {
                MusicArchiveCodec.validateTrack(draft.track)
                val entry = records.history.event(draft.track.eventId, LocalDate.parse(draft.track.activityDate))
                    ?: error("原活动记录已移除，请保留已有关联或只写日期记忆")
                val reference = MusicArchiveTrack(entry, 0, 0, 0, entry.date, entry.date).reference()
                require(reference == draft.track) { "歌曲关联与原来源、账号或活动日期不一致" }
            }
            if (old == null) require(dao.memoryCount() < MusicArchiveCodec.MAX_MEMORIES) { "音乐记忆已达容量上限，请先整理已有记忆" }
            val now = maxOf(System.currentTimeMillis(), old?.updatedAt ?: 0)
            val memory = MusicArchiveMemory(old?.id ?: UUID.randomUUID().toString(), draft.date.toString(), draft.story.trim(),
                draft.mood, draft.pinned, draft.track, old?.createdAt ?: now, now).also(MusicArchiveCodec::validateMemory)
            dao.putMemory(memory.toEntity())
            memory
        }
    }

    suspend fun setPinned(id: String, pinned: Boolean): Unit = withContext(Dispatchers.IO) {
        database.withTransaction {
            val old = requireNotNull(dao.memory(id)) { "这段记忆已被删除" }.toMemory()
            dao.putMemory(old.copy(pinned = pinned, updatedAt = maxOf(System.currentTimeMillis(), old.updatedAt)).toEntity())
        }
    }

    suspend fun deleteMemory(id: String): Unit = withContext(Dispatchers.IO) {
        require(id.length in 1..512 && id.isNotBlank())
        dao.deleteMemory(id)
    }

    suspend fun snapshotForBackup(): MusicArchiveBackup = withContext(Dispatchers.IO) {
        database.withTransaction { MusicArchiveBackup(dao.memoriesForBackup().map { it.toMemory() }).also(MusicArchiveCodec::validateBackup) }
    }

    /** For isolated verification; production recovery stages a replacement database. */
    suspend fun restoreForBackup(backup: MusicArchiveBackup): Unit = withContext(Dispatchers.IO) {
        MusicArchiveCodec.validateBackup(backup)
        database.withTransaction { MusicArchiveSchema.restoreInto(database.openHelper.writableDatabase, backup) }
    }

    private companion object {
        fun minimumListenedMs(includeShortListening: Boolean) = if (includeShortListening) 1L else 45_000L

        /** One bound value preserves whole-key matches without a SQLite parameter limit per source. */
        fun calendarExcludedSourceKeys(sources: Set<String>): String {
            require(sources.all { it == "LOCAL" || isOnlineListeningSource(it) }) { "未知歌曲来源" }
            return if (sources.isEmpty()) "" else sources.joinToString("|", prefix = "|", postfix = "|")
        }

        /** Complete boundary weeks keep the wall and a selected week's covers in one read range. */
        fun calendarBounds(month: YearMonth, today: LocalDate, wall: Boolean): Pair<LocalDate, LocalDate> {
            val monthEnd = month.atEndOfMonth()
            if (!wall) return month.atDay(1) to minOf(monthEnd, today)
            val earliest = LocalDate.of(1, 1, 1)
            val first = if (month.year == 1 && month.monthValue <= 2) earliest else month.minusMonths(2).atDay(1)
            val monday = maxOf(earliest, first.minusDays((first.dayOfWeek.value - 1).toLong()))
            val sunday = monthEnd.plusDays((7 - monthEnd.dayOfWeek.value).toLong())
            return monday to minOf(sunday, today)
        }
    }
}

private fun MusicArchiveTrackRow.toTrack(query: ListeningHistoryQuery): MusicArchiveTrack {
    val metadata = ListeningRecordCodec.decodeMetadata(metadataJson)
    val entry = requireNotNull(ListeningStoredEvent(eventId, revision, snapshotJson, metadata, recordedOrder).toHistoryEntry(query))
    return MusicArchiveTrack(entry, periodListenedMs, eventCount, recordDays, LocalDate.parse(firstDate), LocalDate.parse(lastDate))
}

private fun MusicArchiveMemoryEntity.toMemory() = MusicArchiveMemory(id, date, story, mood, pinned,
    trackReferenceJson?.let(MusicArchiveCodec::decodeTrack), createdAt, updatedAt).also(MusicArchiveCodec::validateMemory)
private fun MusicArchiveMemory.toEntity() = MusicArchiveMemoryEntity(id, date, story, mood, pinned,
    track?.let(MusicArchiveCodec::encodeTrack), createdAt, updatedAt)
