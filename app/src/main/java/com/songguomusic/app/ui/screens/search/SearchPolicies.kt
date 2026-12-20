package com.songguomusic.app.ui.screens.search

import androidx.compose.ui.graphics.Color
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.catalog.isPublicPlaylistResult
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull

internal data class SearchCardPalette(
    val glassColor: Color,
) {
    val secondaryText: Color get() = Color.White.copy(alpha = 0.86f)
}

/** Keep the same cover color as the MiniPlayer; reflection and transparency come from its material. */
internal fun deriveSearchCardPalette(glassColor: Color): SearchCardPalette {
    val source = glassColor.takeIf {
        it != Color.Unspecified && it.alpha > 0.01f &&
            it.red.isFinite() && it.green.isFinite() && it.blue.isFinite()
    }?.copy(alpha = 1f) ?: Color(0xFF33573E)
    return SearchCardPalette(source)
}

internal data class CatalogSearchKey(
    val query: String,
    val source: MusicSource,
    val kind: SearchResultKind,
    val pluginScope: String? = null,
) {
    fun acceptsPlaylist(row: PlatformPlaylist): Boolean = kind == SearchResultKind.PLAYLISTS && row.source == source && row.isPublicPlaylistResult()
}

/** Only the request that still owns the spinner may release it. */
internal fun MutableStateFlow<Boolean>.finishSearchLoading(requestGeneration: Long, currentGeneration: Long) {
    if (requestGeneration == currentGeneration) value = false
}

internal data class SearchListPosition(val index: Int = 0, val offset: Int = 0)

internal data class SearchDetailReturn(
    val owner: String,
    val key: CatalogSearchKey,
    val browsingSelection: String?,
    val position: SearchListPosition,
) {
    fun matches(owner: String, key: CatalogSearchKey, browsingSelection: String?): Boolean =
        this.owner == owner && this.key == key && this.browsingSelection == browsingSelection

    /** Artist resolution and a multi-artist picker can outlive the result row that opened them. */
    fun afterSongPageOpens(isCurrent: () -> Boolean, save: (SearchDetailReturn) -> Unit): (() -> Unit)? {
        if (key.kind != SearchResultKind.SONGS || !isCurrent()) return null
        return { if (isCurrent()) save(this) }
    }
}

internal data class SearchFavoriteAccount(val source: MusicSource, val owner: String?, val generation: String?) {
    fun stillMatches(current: SearchFavoriteAccount?): Boolean = current != null &&
        source == current.source && generation == current.generation && (owner == null || owner == current.owner)
}

internal fun PlatformSession?.searchFavoriteAccount(): SearchFavoriteAccount? {
    if (this == null || !loggedIn) return null
    val owner = userId.takeIf(String::isNotBlank)
    return when (source) {
        MusicSource.QQ -> owner?.let { SearchFavoriteAccount(source, it, credentialGeneration.takeIf(String::isNotBlank)) }
        MusicSource.QISHUI -> credentialGeneration.takeIf(String::isNotBlank)?.let { SearchFavoriteAccount(source, owner, it) }
        MusicSource.BODIAN -> owner?.let { SearchFavoriteAccount(source, it, null) }
        else -> null
    }
}

internal data class SearchFavoriteRows(
    val account: SearchFavoriteAccount? = null,
    val known: Map<String, Boolean> = emptyMap(),
)

/** The repository serializes the flip. A read started on an old row must never authorize a new write. */
internal suspend fun toggleConfirmedSearchFavorite(
    cached: () -> Boolean?,
    refresh: suspend () -> Boolean,
    stillCurrent: () -> Boolean,
    toggle: suspend () -> Boolean,
): Boolean? {
    if (!stillCurrent()) return null
    if (cached() == null) refresh()
    return if (stillCurrent()) toggle() else null
}

/** Reuse only this exact query/source/kind's real results, never another provider's content. */
internal fun retainSearchContent(displayed: CatalogSearchKey?, requested: CatalogSearchKey,
    onlineEnabled: Boolean): Boolean = onlineEnabled && requested.query.isNotBlank() &&
    requested.source != MusicSource.LOCAL && displayed == requested

/** Used on the ViewModel's main dispatcher; an explicit submit releases the typing wait. */
internal class SearchRequestDebouncer<K>(private val waitMs: Long = 350L) {
    private class Pending<K>(val key: K, val signal: CompletableDeferred<Unit>)
    private var pending: Pending<K>? = null
    private var immediateKey: K? = null

    fun clearSubmit() {
        immediateKey = null
    }

    fun restart(key: K) {
        immediateKey = key
    }

    fun submit(key: K) {
        val waiting = pending
        if (waiting != null && waiting.key == key) {
            immediateKey = null
            waiting.signal.complete(Unit)
        } else {
            // setQuery and submit run together before combine consumes the new query.
            immediateKey = key
        }
    }

    suspend fun await(key: K) {
        if (immediateKey == key) {
            immediateKey = null
            return
        }
        // A submit for an obsolete source/query must not affect later typing.
        immediateKey = null
        val waiting = Pending(key, CompletableDeferred<Unit>())
        pending = waiting
        try {
            withTimeoutOrNull(waitMs) { waiting.signal.await() }
        } finally {
            if (pending === waiting) pending = null
        }
    }
}

internal data class SearchSourceOption(
    val source: MusicSource,
    val pluginId: String? = null,
    val pluginName: String? = null,
) {
    val selectionKey: String
        get() = if (source == MusicSource.PLUGIN && !pluginId.isNullOrBlank()) {
            "plugin:$pluginId"
        } else {
            "builtin:${source.name}"
        }

    val displayName: String
        get() = if (source == MusicSource.PLUGIN) pluginName ?: source.displayName else source.displayName
}

internal fun buildSearchSourceOptions(
    onlyCurrentSource: Boolean,
    browsingSelection: String?,
    installedPlugins: List<InstalledMusicPlugin> = emptyList(),
    searchablePlugins: List<InstalledMusicPlugin> = emptyList(),
    fallbackSelection: String? = null,
): List<SearchSourceOption> {
    val allOptions = buildList {
        for (source in searchSourceOptions) {
            if (source == MusicSource.PLUGIN) continue
            if (source == MusicSource.LOCAL) {
                for (plugin in searchablePlugins.distinctBy { it.manifest.id }) {
                    add(
                        SearchSourceOption(
                            source = MusicSource.PLUGIN,
                            pluginId = plugin.manifest.id,
                            pluginName = plugin.manifest.name,
                        ),
                    )
                }
            }
            add(SearchSourceOption(source))
        }
    }
    if (!onlyCurrentSource) return allOptions

    val targetKey = browsingSelection ?: fallbackSelection
    if (targetKey != null) {
        allOptions.firstOrNull { it.selectionKey == targetKey }?.let { return listOf(it) }
        val pluginId = targetKey.takeIf { it.startsWith("plugin:") }?.removePrefix("plugin:")
        if (!pluginId.isNullOrBlank()) {
            val pluginName = installedPlugins.firstOrNull { it.manifest.id == pluginId }?.manifest?.name
            return listOf(SearchSourceOption(MusicSource.PLUGIN, pluginId, pluginName))
        }
    }
    return listOf(allOptions.firstOrNull() ?: SearchSourceOption(MusicSource.NETEASE))
}

internal data class SearchSourceScope(
    val source: MusicSource,
    val browsingSelection: String? = null,
    val pluginId: String? = null,
    val pluginName: String? = null,
    val plugin: PluginAppSource? = null,
    val unavailableMessage: String? = null,
) {
    val selectionKey: String
        get() = if (source == MusicSource.PLUGIN && !pluginId.isNullOrBlank()) {
            "plugin:$pluginId"
        } else {
            "builtin:${source.name}"
        }

    val pluginScope: String?
        get() = plugin?.let { "${it.id}\u0000${it.scope}\u0000${it.contentHash}" }

    fun includes(song: Song): Boolean =
        song.source == source && (pluginId == null || song.pluginId == pluginId)

    fun key(query: String, kind: SearchResultKind): CatalogSearchKey =
        CatalogSearchKey(query.trim(), source, resolveSearchResultKind(source, kind), pluginScope)
}

internal fun resolveSearchSourceScope(
    selectedSearchSelection: String?,
    browsingSelection: String?,
    availableOptions: List<SearchSourceOption>,
    installedPlugins: List<InstalledMusicPlugin>,
    searchablePlugins: Set<String>,
    pluginSnapshots: Map<String, PluginAppSource>,
): SearchSourceScope {
    val chosen = selectedSearchSelection?.let { key ->
        availableOptions.firstOrNull { it.selectionKey == key }
    } ?: browsingSelection?.let { key ->
        availableOptions.firstOrNull { it.selectionKey == key }
    } ?: availableOptions.firstOrNull()
        ?: SearchSourceOption(MusicSource.NETEASE)

    if (chosen.source == MusicSource.PLUGIN && !chosen.pluginId.isNullOrBlank()) {
        val pluginId = chosen.pluginId
        val installed = installedPlugins.firstOrNull { it.manifest.id == pluginId }
        val name = installed?.manifest?.name ?: chosen.pluginName ?: "此插件音源"
        val target = pluginSnapshots[pluginId]?.takeIf {
            it.id == pluginId && it.contentHash == installed?.contentHash
        }
        val unavailable = when {
            installed == null -> "${name}暂不可用"
            !installed.enabled -> "${name}已停用，请在音源管理中开启"
            "search" !in installed.capabilities -> "${name}暂不支持搜索"
            pluginId !in searchablePlugins -> "请先登录${name}后再搜索"
            target == null -> "正在准备${name}，请稍候"
            else -> null
        }
        return SearchSourceScope(
            source = MusicSource.PLUGIN,
            browsingSelection = chosen.selectionKey,
            pluginId = pluginId,
            pluginName = name,
            plugin = target,
            unavailableMessage = unavailable,
        )
    }

    return SearchSourceScope(
        source = chosen.source,
        browsingSelection = chosen.selectionKey,
        unavailableMessage = null,
    )
}

internal data class SearchSourceIconPose(val scaleX: Float, val scaleY: Float, val offsetYDp: Float)

/** Follow the card's current progress, including when the user reverses it. */
internal fun searchSourceIconPose(progress: Float): SearchSourceIconPose {
    val arrival = referenceCardSmoothPhase(progress, .10f, .53f)
    val rebound = referenceCardSmoothPhase(progress, .32f, .64f) *
        (1f - referenceCardSmoothPhase(progress, .70f, .96f))
    val size = .66f + .34f * arrival
    return SearchSourceIconPose(
        scaleX = size + .19f * rebound,
        scaleY = size + .15f * rebound,
        offsetYDp = 4f * (1f - arrival) - 1.5f * rebound,
    )
}

internal data class SearchSourceTrayItemPose(
    val translationXPx: Float,
    val scaleX: Float,
    val scaleY: Float,
    val alpha: Float,
)

/**
 * Smoothly fades out the left-side search icon and query/placeholder text early during the
 * rightward-anchored source tray expansion so the popping icons never collide with text.
 */
internal fun searchSourceTrayLeftContentAlpha(expandProgress: Float): Float {
    val t = (1f - (expandProgress.coerceIn(0f, 1f) / 0.42f)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Computes each platform mark's spring-driven leftward pop-out pose inside the search capsule.
 * The active mark stays anchored on the right (`distanceFromRight == 0`) while other marks fan
 * out leftward with elastic overshoot and settle cleanly back into their slots.
 */
internal fun searchSourceTrayItemPose(
    expandProgress: Float,
    distanceFromRight: Int,
    slotStepPx: Float,
): SearchSourceTrayItemPose {
    if (distanceFromRight <= 0) {
        val overshoot = (expandProgress - 1f).coerceAtLeast(0f)
        val pulse = 1f + 0.55f * overshoot
        return SearchSourceTrayItemPose(
            translationXPx = 0f,
            scaleX = pulse,
            scaleY = 1f + 0.35f * overshoot,
            alpha = 1f,
        )
    }
    val leadDelay = ((distanceFromRight - 1).coerceAtLeast(0) * 0.032f).coerceAtMost(0.18f)
    val clamped = expandProgress.coerceIn(0f, 1f)
    val travel = ((clamped - leadDelay) / (1f - leadDelay)).coerceIn(0f, 1f)
    // Preserve the spring's natural overshoot while gently damping far-left travel so the
    // leftmost platform icon bounces visibly without colliding with the capsule's left edge.
    val damping = 1f / (1f + 0.24f * distanceFromRight)
    val overshoot = (expandProgress - 1f).coerceAtLeast(0f) * damping
    val undershoot = expandProgress.coerceAtMost(0f) * damping
    val effective = travel + overshoot + undershoot
    val alpha = (travel / 0.34f).coerceIn(0f, 1f)
    return SearchSourceTrayItemPose(
        translationXPx = (1f - effective) * (distanceFromRight * slotStepPx),
        scaleX = (0.44f + 0.56f * travel + 0.65f * overshoot).coerceAtLeast(0.35f),
        scaleY = (0.44f + 0.56f * travel + 0.42f * overshoot).coerceAtLeast(0.35f),
        alpha = alpha,
    )
}

/**
 * Mutually exclusive surfaces attached to the search field on the home page.
 *
 * Keeping this as one value avoids the old invalid state where tapping the source icon opened
 * both the source picker and the full search surface at the same time.
 */
internal enum class HomeSearchSurface {
    NONE,
    SEARCH,
    SOURCE_PICKER,
}

internal enum class HomeSearchEvent {
    SEARCH_FIELD_TAPPED,
    SOURCE_BUTTON_TAPPED,
    SOURCE_SELECTED,
    DISMISS,
}

internal fun reduceHomeSearchSurface(
    current: HomeSearchSurface,
    event: HomeSearchEvent,
): HomeSearchSurface = when (event) {
    HomeSearchEvent.SEARCH_FIELD_TAPPED -> HomeSearchSurface.SEARCH
    HomeSearchEvent.SOURCE_BUTTON_TAPPED -> {
        if (current == HomeSearchSurface.SOURCE_PICKER) HomeSearchSurface.NONE
        else HomeSearchSurface.SOURCE_PICKER
    }
    HomeSearchEvent.SOURCE_SELECTED,
    HomeSearchEvent.DISMISS,
    -> HomeSearchSurface.NONE
}

/** Action to perform for one system-back press while the home search UI is active. */
internal enum class SearchBackAction {
    HIDE_IME,
    COLLAPSE_SOURCE_PICKER,
    CLOSE_SEARCH,
    PROPAGATE,
}

/** Edge-back and cancelled/dragged taps must never dismiss the popup scrim. */
internal fun isSearchDismissTap(
    startX: Float,
    width: Float,
    edgeInset: Float,
    maxDistance: Float,
    touchSlop: Float,
): Boolean = startX > edgeInset && startX < width - edgeInset && maxDistance <= touchSlop

/**
 * Resolves back in visible-layer order. The IME always gets the first back press; the search
 * surface remains mounted so a second back press can close it without losing the current query.
 */
internal fun searchBackAction(
    searchVisible: Boolean,
    sourcePickerVisible: Boolean,
    imeVisible: Boolean,
): SearchBackAction = when {
    imeVisible -> SearchBackAction.HIDE_IME
    sourcePickerVisible -> SearchBackAction.COLLAPSE_SOURCE_PICKER
    searchVisible -> SearchBackAction.CLOSE_SEARCH
    else -> SearchBackAction.PROPAGATE
}
