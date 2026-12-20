package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal data class CatalogCollectionMessages(
    val readTimeout: String,
    val paginationAnomaly: String,
    val incompleteIdentity: String,
    val paginationStuck: String,
    val readFailed: String,
    val uncertainRetry: String,
    val writeUnconfirmed: String,
    val writeFailed: String,
    val writeTimeout: String,
    val missingReference: String,
)

/** Shared serialized read/write state machine for platform album & artist collections. */
internal class CatalogCollectionEngine<T>(
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val messages: CatalogCollectionMessages,
    private val sourceOf: (T) -> MusicSource,
    private val idOf: (T) -> String,
    private val isValidReference: (T) -> Boolean,
    private val supportsCatalog: (MusicSource) -> Boolean,
    private val aliasesOf: (T, String) -> Set<String>,
    private val canonicalize: suspend (T, numericRequired: Boolean) -> T = { item, _ -> item },
    private val directCheck: suspend (T, String) -> Boolean?,
    private val loadPage: suspend (MusicSource, offset: Int, expectedOwner: String) -> Pair<List<T>, Int?>,
    private val applyWrite: suspend (T, desired: Boolean, expectedOwner: String) -> Unit,
) {
    private val changed = MutableStateFlow(0L)
    val revision: StateFlow<Long> = changed.asStateFlow()
    private val writes = Mutex()
    private val uncertain = mutableSetOf<String>()
    private val uncertainGroups = mutableMapOf<String, Set<String>>()

    fun owner(source: MusicSource): Flow<String?> = when (source) {
        MusicSource.NETEASE -> netease.session.map { it?.profile?.userId?.toString() }
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platforms.session(source).map {
            it?.takeIf { session -> session.loggedIn }?.userId?.takeIf(String::isNotBlank)
        }
        else -> flowOf(null)
    }.distinctUntilChanged()

    /** A failed, truncated, malformed or non-advancing read never means "not collected". */
    suspend fun isCollected(item: T, expectedOwner: String): Boolean =
        withTimeoutOrNull(45_000L) {
            writes.withLock { readUnlocked(item, expectedOwner) }
        } ?: throw CatalogLoadException(messages.readTimeout)

    private suspend fun readUnlocked(item: T, expectedOwner: String): Boolean {
        requireReference(item, expectedOwner)
        try {
            requireOwner(sourceOf(item), expectedOwner)
            val target = canonicalize(item, false)
            val targetSource = sourceOf(target)
            requireOwner(targetSource, expectedOwner)
            if (targetSource != MusicSource.NETEASE) {
                directCheck(target, expectedOwner)?.let { direct ->
                    requireOwner(targetSource, expectedOwner)
                    clearUnknown(item, target, expectedOwner)
                    return direct
                }
            }
            var offset = 0
            val seen = mutableSetOf<Int>()
            while (true) {
                check(offset < 20_000 && seen.add(offset)) { messages.paginationAnomaly }
                requireOwner(targetSource, expectedOwner)
                val (items, next) = loadPage(targetSource, offset, expectedOwner)
                requireOwner(targetSource, expectedOwner)
                check(items.all { sourceOf(it) == targetSource && isValidReference(it) }) {
                    messages.incompleteIdentity
                }
                val targetId = idOf(target)
                if (items.any { idOf(it) == targetId }) {
                    clearUnknown(item, target, expectedOwner)
                    return true
                }
                if (next == null) {
                    clearUnknown(item, target, expectedOwner)
                    return false
                }
                check(next > offset) { messages.paginationStuck }
                offset = next
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw CatalogLoadException(messages.readFailed)
        }
    }

    /** Only explicit desired state; unknown outcomes require a later explicit read, never a replay. */
    suspend fun setCollected(item: T, desired: Boolean, expectedOwner: String) {
        val completed = withTimeoutOrNull<Unit>(90_000L) {
            writes.withLock {
                var keys = aliasesOf(item, expectedOwner)
                var writeAttempted = false
                try {
                    requireReference(item, expectedOwner)
                    requireOwner(sourceOf(item), expectedOwner)
                    check(synchronized(uncertain) { keys.none(uncertain::contains) }) { messages.uncertainRetry }
                    val target = canonicalize(item, true)
                    keys = keys + aliasesOf(target, expectedOwner)
                    check(synchronized(uncertain) { keys.none(uncertain::contains) }) { messages.uncertainRetry }
                    val targetSource = sourceOf(target)
                    requireOwner(targetSource, expectedOwner)
                    if (readUnlocked(target, expectedOwner) == desired) {
                        clearUnknownKeys(keys)
                        return@withLock
                    }
                    requireOwner(targetSource, expectedOwner)
                    writeAttempted = true
                    applyWrite(target, desired, expectedOwner)
                    requireOwner(targetSource, expectedOwner)
                    clearUnknownKeys(keys)
                } catch (cancelled: CancellationException) {
                    if (writeAttempted) markUnknown(keys)
                    throw cancelled
                } catch (error: Exception) {
                    if (writeAttempted) {
                        markUnknown(keys)
                        throw CatalogLoadException(messages.writeUnconfirmed)
                    }
                    throw (error as? CatalogLoadException)
                        ?: CatalogLoadException(error.message ?: messages.writeFailed)
                } finally {
                    if (writeAttempted) {
                        changed.update { if (it == Long.MAX_VALUE) 0L else it + 1L }
                    }
                }
            }
        }
        if (completed == null) throw CatalogLoadException(messages.writeTimeout)
    }

    private suspend fun requireOwner(source: MusicSource, expected: String) {
        check(expected.isNotBlank() && owner(source).first() == expected) { "音乐账号已变化，请重新读取" }
    }

    private fun requireReference(item: T, expected: String) {
        check(supportsCatalog(sourceOf(item)) && isValidReference(item) && expected.isNotBlank()) {
            messages.missingReference
        }
    }

    private fun clearUnknown(original: T, target: T, owner: String) {
        clearUnknownKeys(aliasesOf(original, owner) + aliasesOf(target, owner))
    }

    private fun markUnknown(keys: Set<String>) = synchronized(uncertain) {
        val group = keys + keys.flatMap { uncertainGroups[it].orEmpty() }
        uncertain.addAll(group)
        group.forEach { uncertainGroups[it] = group }
    }

    private fun clearUnknownKeys(keys: Set<String>) = synchronized(uncertain) {
        val group = keys + keys.flatMap { uncertainGroups[it].orEmpty() }
        uncertain.removeAll(group)
        group.forEach(uncertainGroups::remove)
    }
}
