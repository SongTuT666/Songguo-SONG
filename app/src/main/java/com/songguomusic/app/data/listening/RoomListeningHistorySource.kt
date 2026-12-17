package com.songguomusic.app.data.listening

import androidx.room.InvalidationTracker
import com.songguomusic.app.data.db.AppDatabase
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal class RoomListeningHistorySource(
    private val database: AppDatabase,
    private val initializeRecords: suspend () -> Unit,
) : ListeningHistorySource {
    private val dao get() = database.listeningRecordDao()
    private val json = Json { ignoreUnknownKeys = false }

    override suspend fun initialize() = initializeRecords()
    override suspend fun upperOrder() = dao.lastOrder()
    override suspend fun event(eventId: String) = dao.event(eventId)?.toStoredEvent()
    override suspend fun page(query: ListeningHistoryQuery, upperOrder: Long, beforeOrder: Long, limit: Int): List<ListeningStoredEvent> {
        val from = query.from
        val to = query.to
        val useDateIndex = from != null && to != null && !to.isBefore(from) &&
            java.time.temporal.ChronoUnit.DAYS.between(from, to) <= 92L
        val rows = if (useDateIndex) {
            dao.historyPageInDateRange(from.toString(), to.toString(), query.source, upperOrder, beforeOrder, limit)
        } else {
            dao.historyPage(from?.toString(), to?.toString(), query.source, upperOrder, beforeOrder, limit)
        }
        return rows.map { it.toStoredEvent() }
    }

    override fun observeDaySummary(date: LocalDate): Flow<ListeningHistoryDaySummary> = flow {
        initializeRecords()
        emitAll(dao.observeHistoryDay(date.toString()).map { row ->
            ListeningHistoryDaySummary(date, row.eventCount, row.recordedListenedMs, row.legacyListenedMs,
                row.legacySongKeysJson?.let { json.decodeFromString<List<String>>(it).distinct().size } ?: 0,
                row.recordingEnabled, row.cutoverEpochMs)
        })
    }.flowOn(Dispatchers.IO)

    override fun observeChanges(): Flow<Long> = callbackFlow {
        val revision = AtomicLong(0)
        val observer = object : InvalidationTracker.Observer("listening_events", "listening_segments", "listening_legacy_days", "listening_record_state") {
            override fun onInvalidated(tables: Set<String>) { trySend(revision.incrementAndGet()) }
        }
        try {
            withContext(Dispatchers.IO) { database.invalidationTracker.addObserver(observer) }
            trySend(revision.get())
            awaitClose()
        } finally {
            // Also runs if cancellation happens between IO registration and awaitClose.
            withContext(NonCancellable + Dispatchers.IO) {
                database.invalidationTracker.removeObserver(observer)
            }
        }
    }.conflate()
}
