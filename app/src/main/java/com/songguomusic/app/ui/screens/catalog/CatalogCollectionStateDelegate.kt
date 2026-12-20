package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.ui.components.AppNoticeCenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class CatalogCollectionUiSnapshot(
    val key: String = "",
    val owner: String? = null,
    val collected: Boolean? = null,
    val checking: Boolean = false,
    val mutating: Boolean = false,
    val error: String? = null,
)

private data class CatalogCollectionBinding<T>(val target: T?, val owner: String?, val revision: Long)

/** Shared ViewModel state machine for Album & Artist platform collection sync. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CatalogCollectionStateDelegate<T, S>(
    private val scope: CoroutineScope,
    private val noun: String,
    private val keyOf: (T) -> String,
    private val sourceOf: (T) -> MusicSource,
    private val ownerFlow: (MusicSource) -> Flow<String?>,
    private val isCollected: suspend (T, String) -> Boolean,
    private val setCollected: suspend (T, Boolean, String) -> Unit,
    private val toUiState: (CatalogCollectionUiSnapshot) -> S,
) {
    private val targetFlow = MutableStateFlow<T?>(null)
    private val refresh = MutableStateFlow(0L)
    private val snapshot = MutableStateFlow(CatalogCollectionUiSnapshot())
    private val mutableState = MutableStateFlow(toUiState(CatalogCollectionUiSnapshot()))
    val state: StateFlow<S> = mutableState.asStateFlow()
    private var generation = 0L
    private var mutation: Any? = null

    init {
        scope.launch {
            combine(targetFlow, refresh) { target, revision -> target to revision }
                .flatMapLatest { (target, revision) ->
                    if (target == null) flowOf(CatalogCollectionBinding(null, null, revision))
                    else ownerFlow(sourceOf(target)).map { CatalogCollectionBinding(target, it, revision) }
                        .catch { emit(CatalogCollectionBinding(target, null, revision)) }
                }.distinctUntilChanged().collectLatest { binding ->
                    val request = ++generation
                    val target = binding.target
                    val owner = binding.owner
                    setSnapshot(
                        CatalogCollectionUiSnapshot(
                            key = target?.let(keyOf).orEmpty(),
                            owner = owner,
                            checking = target != null && owner != null,
                            mutating = mutation != null,
                        ),
                    )
                    if (target == null || owner == null) return@collectLatest
                    try {
                        val collected = isCollected(target, owner)
                        if (current(request, target, owner)) {
                            updateSnapshot { it.copy(collected = collected, checking = false, error = null) }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (current(request, target, owner)) {
                            val message = safeMessage(error, "暂时无法读取${noun}收藏状态，点击重试")
                            updateSnapshot { it.copy(collected = null, checking = false, error = message) }
                            if (binding.revision > 0) AppNoticeCenter.post(message, failure = true)
                        }
                    }
                }
        }
    }

    fun bind(target: T?) {
        if (targetFlow.value?.let(keyOf) == target?.let(keyOf)) return
        ++generation
        setSnapshot(
            CatalogCollectionUiSnapshot(
                key = target?.let(keyOf).orEmpty(),
                checking = target != null,
                mutating = mutation != null,
            ),
        )
        targetFlow.value = target
    }

    fun act(expectedKey: String) {
        val target = targetFlow.value ?: return
        val before = snapshot.value
        if (keyOf(target) != expectedKey || before.key != expectedKey ||
            before.checking || mutation != null
        ) return
        val owner = before.owner ?: run {
            AppNoticeCenter.post("请先在音乐库登录${sourceOf(target).displayName}，再同步${noun}收藏", failure = true)
            refresh.value++
            return
        }
        val previous = before.collected ?: run {
            refresh.value++
            return
        }
        val desired = !previous
        val request = generation
        val token = Any()
        mutation = token
        updateSnapshot { it.copy(mutating = true, error = null) }
        scope.launch {
            try {
                setCollected(target, desired, owner)
                if (current(request, target, owner)) {
                    updateSnapshot { it.copy(collected = desired, checking = false, error = null) }
                    val sourceName = sourceOf(target).displayName
                    AppNoticeCenter.post(
                        if (desired) "已收藏到${sourceName}的${noun}" else "已取消${sourceName}${noun}收藏",
                    )
                }
            } catch (cancelled: CancellationException) {
                if (current(request, target, owner)) {
                    updateSnapshot { it.copy(collected = null, checking = false, error = "操作结果尚未确认，请重新读取收藏状态") }
                }
                throw cancelled
            } catch (error: Exception) {
                if (current(request, target, owner)) {
                    val message = safeMessage(error, "操作结果尚未确认，请重新读取收藏状态")
                    updateSnapshot { it.copy(collected = null, checking = false, error = message) }
                    AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (mutation === token) {
                    mutation = null
                    updateSnapshot { it.copy(mutating = false) }
                }
            }
        }
    }

    private fun setSnapshot(next: CatalogCollectionUiSnapshot) {
        snapshot.value = next
        mutableState.value = toUiState(next)
    }

    private fun updateSnapshot(transform: (CatalogCollectionUiSnapshot) -> CatalogCollectionUiSnapshot) {
        snapshot.update { prev ->
            val next = transform(prev)
            mutableState.value = toUiState(next)
            next
        }
    }

    private fun current(request: Long, target: T, owner: String): Boolean {
        val key = keyOf(target)
        return generation == request && targetFlow.value?.let(keyOf) == key &&
            snapshot.value.key == key && snapshot.value.owner == owner
    }

    private fun safeMessage(error: Exception, fallback: String): String =
        (error as? CatalogLoadException)?.message ?: fallback
}
