package com.songguomusic.app.data.plugins

import android.util.Base64
import com.songguomusic.app.data.cache.METADATA_FRESH_MS
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

data class PluginAppSource(
    val id: String, val name: String, val accountId: String?, val nickname: String,
    val avatarUrl: String, val capabilities: Set<String>, val scope: String,
    val contentHash: String = "",
    private val metadataLiveScope: String? = null,
) {
    internal fun hasLiveScope(value: String?): Boolean = metadataLiveScope == null || metadataLiveScope == value
    internal fun liveScopeForCache(): String? = metadataLiveScope
    override fun toString(): String = "PluginAppSource(id=$id, name=$name, contentHash=$contentHash)"
}

/** A null payload with a real selection is a resolved missing/disabled source. */
internal data class PluginAppSelection(val key: String?, val source: PluginAppSource?)

data class PluginHomeCard(val playlist: PlatformPlaylist, val songs: List<Song> = emptyList())

data class PluginSnapshotChange(
    val pluginId: String,
    val method: String,
    val resourceId: String,
    val section: String,
    val state: MetadataRefreshState,
    val contentUpdated: Boolean = false,
    val accountScope: String? = null,
    val contentHash: String = "",
    val epoch: Long = 0L,
    private val liveScope: String = "",
) {
    internal fun hasLiveScope(value: String?): Boolean = liveScope == value
    override fun toString(): String = "PluginSnapshotChange(pluginId=$pluginId, method=$method, contentUpdated=$contentUpdated)"
}

/** Persistent collection identities include both the provider and the real account scope. */
@Serializable
private data class PluginCollectionRecipe(
    val pluginId: String, val method: String, val resourceId: String = "",
    val section: String = "", val scope: String,
)

@Singleton
class PluginAppRepository @Inject constructor(
    private val plugins: MusicPluginRepository,
    layout: MineLayoutRepository,
    diskCache: PluginSnapshotDiskCache,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val contentChanges = plugins.contentChanges
    private val accounts = plugins.accountChanges.onStart { emit("") }
    /** Digest of enabled plugins, versions, and live account scopes for Immersive analysis authority. */
    internal val analysisScopeFingerprint: Flow<String> = combine(plugins.store.plugins, accounts) { installed, _ ->
        installed.filter { it.enabled }.sortedBy { it.manifest.id }.joinToString("\n") { plugin ->
            val id = plugin.manifest.id
            "$id:${plugin.contentHash}:${plugins.liveMetadataCacheScope(id).orEmpty()}"
        }
    }.distinctUntilChanged()
    private val metadata = object : LinkedHashMap<String, PlatformPlaylist>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlatformPlaylist>?) = size > 512
    }
    private val metadataLiveOwners = mutableMapOf<String, String?>()
    private val mutableSnapshotChanges = MutableSharedFlow<PluginSnapshotChange>(extraBufferCapacity = 64,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val snapshotChanges = mutableSnapshotChanges.asSharedFlow()
    private val snapshots = PluginBusinessSnapshotCache(scope, diskCache, ::snapshotIsCurrent,
        changed = { key, state, updated, epoch ->
            if (updated) synchronized(metadata) {
                metadata.entries.removeAll { it.value.platformData["pluginId"] == key.pluginId }
                metadataLiveOwners.keys.retainAll(metadata.keys)
            }
            mutableSnapshotChanges.tryEmit(PluginSnapshotChange(key.pluginId, key.method,
                key.resourceId, key.section, state, updated, key.accountScope, key.contentHash, epoch, key.liveScopeForEvent()))
        })

    internal val activeSelection: StateFlow<PluginAppSelection?> = combine(
        layout.sourceSwitcherSelection, plugins.store.plugins, accounts,
    ) { selection, installed, _ ->
        val id = selection?.takeIf { it.startsWith("plugin:") }?.removePrefix("plugin:")
        PluginAppSelection(selection, installed.firstOrNull { it.manifest.id == id && it.enabled }?.let(::snapshot))
    }.stateIn(scope, SharingStarted.Eagerly, null)

    val activeSource: StateFlow<PluginAppSource?> = activeSelection.map { it?.source }
        .stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch { plugins.initialize() }
        scope.launch {
            merge(plugins.accountChanges, contentChanges).collect { id ->
                invalidateSnapshots(id)
            }
        }
        scope.launch {
            var previous: Map<String, Pair<Boolean, String>>? = null
            plugins.store.plugins.collect { installed ->
                val current = installed.associate { it.manifest.id to (it.enabled to it.contentHash) }
                previous?.let { old ->
                    (old.keys + current.keys).filter { old[it] != current[it] }.forEach(::invalidateSnapshots)
                }
                previous = current
            }
        }
    }

    suspend fun source(id: String): PluginAppSource {
        plugins.initialize()
        var installed = plugins.store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
            ?: throw MusicPluginException("此音源已停用，请重新启用", "disabled")
        if (installed.capabilities.isEmpty()) {
            plugins.capabilities(id)
            installed = plugins.store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
                ?: throw MusicPluginException("此音源已停用，请重新启用", "disabled")
        }
        return snapshot(installed)
    }

    internal fun snapshotForPlugin(id: String): PluginAppSource? =
        plugins.store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }?.let(::snapshot)

    private fun snapshot(plugin: InstalledMusicPlugin): PluginAppSource {
        val account = plugins.accountSnapshot(plugin.manifest.id)
        return PluginAppSource(plugin.manifest.id, plugin.manifest.name, account?.text("id"),
            account?.text("name") ?: account?.text("nickname").orEmpty(),
            account?.text("imageUrl") ?: account?.text("avatarUrl").orEmpty(),
            plugin.capabilities, plugins.accountScope(plugin.manifest.id), plugin.contentHash,
            plugins.liveMetadataCacheScope(plugin.manifest.id))
    }

    private fun checkScope(source: PluginAppSource) {
        if (plugins.store.plugins.value.none { it.manifest.id == source.id && it.enabled &&
                (source.contentHash.isEmpty() || it.contentHash == source.contentHash) } ||
            plugins.accountScope(source.id) != source.scope || !source.hasLiveScope(plugins.liveMetadataCacheScope(source.id))) {
            throw MusicPluginException("音源或账号已变化，请重新打开", "changed")
        }
    }

    private suspend fun invoke(source: PluginAppSource, method: String, arguments: JsonObject = JsonObject(emptyMap())): JsonElement {
        checkScope(source)
        if (method !in source.capabilities) throw MusicPluginException("此音源未提供这项功能", "unsupported")
        val value = plugins.call(source.id, method, arguments, expectedAccountScope = source.scope)
        checkScope(source)
        return value
    }

    private fun snapshotIsCurrent(key: PluginSnapshotKey): Boolean =
        plugins.store.plugins.value.any { it.manifest.id == key.pluginId && it.enabled && it.contentHash == key.contentHash } &&
            plugins.persistentMetadataAccountScope(key.pluginId) == key.accountScope &&
            key.hasLiveScope(plugins.liveMetadataCacheScope(key.pluginId))

    private fun invalidateSnapshots(pluginId: String) {
        snapshots.invalidate(pluginId)
        synchronized(metadata) {
            metadata.entries.removeAll { it.value.platformData["pluginId"] == pluginId }
            metadataLiveOwners.keys.retainAll(metadata.keys)
        }
    }

    private fun snapshotKey(source: PluginAppSource, method: String, resourceId: String = "", section: String = ""): PluginSnapshotKey {
        checkScope(source)
        return PluginSnapshotKey(source.id, source.contentHash, plugins.persistentMetadataAccountScope(source.id),
            method, resourceId, section, source.liveScopeForCache() ?: plugins.liveMetadataCacheScope(source.id).orEmpty())
    }

    fun snapshotRefreshState(source: PluginAppSource, method: String, resourceId: String = "", section: String = ""): MetadataRefreshState {
        val current = plugins.store.plugins.value.firstOrNull { it.manifest.id == source.id && it.enabled }?.let(::snapshot)
            ?: return MetadataRefreshState()
        if (current.scope != source.scope || current.contentHash != source.contentHash) return MetadataRefreshState()
        return runCatching { snapshots.state(snapshotKey(current, method, resourceId, section)) }
            .getOrElse { MetadataRefreshState() }
    }

    fun isCurrent(change: PluginSnapshotChange): Boolean {
        val live = plugins.liveMetadataCacheScope(change.pluginId)
        return change.hasLiveScope(live) && snapshots.accepts(
            PluginSnapshotKey(change.pluginId, change.contentHash, change.accountScope,
                change.method, change.resourceId, change.section, live.orEmpty()), change.epoch)
    }

    fun playlistSnapshotRefreshState(encodedId: String): MetadataRefreshState {
        val recipe = runCatching { decode(encodedId) }.getOrNull() ?: return MetadataRefreshState()
        val current = plugins.store.plugins.value.firstOrNull { it.manifest.id == recipe.pluginId && it.enabled }?.let(::snapshot)
            ?: return MetadataRefreshState()
        if (recipe.scope != current.scope) return MetadataRefreshState()
        return if (recipe.method == "home") snapshotRefreshState(current, "home")
            else snapshotRefreshState(current, recipe.method, recipe.resourceId, recipe.section)
    }

    fun snapshotMatchesPlaylist(change: PluginSnapshotChange, encodedId: String): Boolean {
        val recipe = runCatching { decode(encodedId) }.getOrNull() ?: return false
        return recipe.pluginId == change.pluginId && recipe.method == change.method &&
            (recipe.method == "home" || recipe.resourceId == change.resourceId && recipe.section == change.section)
    }

    suspend fun home(source: PluginAppSource, force: Boolean = false): List<PluginHomeCard> = homeSnapshot(source, force).value

    suspend fun homeSnapshot(source: PluginAppSource, force: Boolean = false): MetadataSnapshot<List<PluginHomeCard>> {
        val current = checkedSource(source)
        val cards = mutableListOf<PluginHomeCard>()
        var updatedAt: Long? = null
        if ("home" in current.capabilities) {
            val snapshot = homePayloadSnapshot(current, force)
            val payload = snapshot.value
            updatedAt = snapshot.updatedAtMs
            val root = payload as? JsonObject ?: JsonObject(emptyMap())
            val sections = listOf(root) + root.objects("sections")
            sections.forEachIndexed { index, section ->
                val title = section.text("title").orEmpty().ifBlank { if (index == 0) "推荐歌曲" else "推荐 ${index}" }
                val tracks = section["tracks"] as? JsonArray ?: section["episodes"] as? JsonArray
                if (tracks != null && tracks.isNotEmpty()) {
                    val songs = plugins.songs(current.id, tracks)
                    val item = collection(current, "home", section = if (index == 0) "__root" else section.text("title") ?: "#$index",
                        name = title, image = songs.firstOrNull()?.remoteArtworkUrl.orEmpty(), count = songs.size)
                    cards += PluginHomeCard(item, songs)
                }
                for ((field, method) in listOf("playlists" to "playlist", "albums" to "album", "artists" to "artist", "stations" to "stationNext", "shows" to "show")) {
                    if (method !in current.capabilities) continue
                    section.objects(field).forEach { entity ->
                        val id = entity.text("id") ?: return@forEach
                        cards += PluginHomeCard(collection(current, method, id, name = entity.text("name") ?: title,
                            image = entity.text("imageUrl").orEmpty(), count = entity.count(), entity = entity))
                    }
                }
            }
        }
        // Daily track pages can use the app's existing native song-list destination.
        val manifest = plugins.store.plugins.value.firstOrNull { it.manifest.id == current.id }?.manifest
        if ("browse" in current.capabilities) manifest?.navigation.orEmpty().filter {
            !it.page.isNullOrBlank() && (it.page.contains("daily", true) || it.title.orEmpty().contains("每日"))
        }.forEach { navigation ->
            val page = navigation.page.orEmpty()
            if (cards.none { it.playlist.platformData["pluginResourceId"] == page }) {
                cards += PluginHomeCard(collection(current, "browse", page, name = navigation.title ?: page))
            }
        }
        if (cards.isEmpty()) {
            for ((method, title) in listOf("liked" to "喜欢的音乐", "recent" to "最近播放")) {
                if (method in current.capabilities) cards += PluginHomeCard(collection(current, method, name = title))
            }
            if ("playlists" in current.capabilities) {
                val directory = playlistDirectorySnapshot(current, force)
                updatedAt = updatedAt?.let { minOf(it, directory.updatedAtMs) } ?: directory.updatedAtMs
                directory.value.filterNot(PlatformPlaylist::favorite).forEach { playlist ->
                    cards += PluginHomeCard(playlist)
                }
            }
        }
        checkScope(current)
        return MetadataSnapshot(cards.distinctBy { it.playlist.id }, updatedAt ?: System.currentTimeMillis())
    }

    private suspend fun homePayload(source: PluginAppSource, force: Boolean): JsonElement {
        return homePayloadSnapshot(source, force).value
    }

    private suspend fun homePayloadSnapshot(source: PluginAppSource, force: Boolean): MetadataSnapshot<JsonElement> {
        return snapshots.getSnapshot(snapshotKey(source, "home"), force, 60_000L) {
            invoke(source, "home").also {
                if (it !is JsonObject) throw MusicPluginException("音源推荐响应无效，请刷新后重试", "invalid")
            }
        }
    }

    /** One authoritative directory supplies both created and collected categories. */
    suspend fun playlistDirectory(source: PluginAppSource, force: Boolean = false): List<PlatformPlaylist> =
        playlistDirectorySnapshot(source, force).value

    suspend fun playlistDirectorySnapshot(source: PluginAppSource, force: Boolean = false): MetadataSnapshot<List<PlatformPlaylist>> {
        val current = checkedSource(source)
        var updatedAt = System.currentTimeMillis()
        val rows = if ("playlists" in current.capabilities) {
            val snapshot = snapshots.getSnapshot(snapshotKey(current, "playlists"), force, METADATA_FRESH_MS) {
                JsonArray(entities(current, "playlists"))
            }
            updatedAt = snapshot.updatedAtMs
            (snapshot.value as JsonArray).mapNotNull { it as? JsonObject }
        } else emptyList()
        val playlists = rows.mapNotNull { item ->
            val id = item.text("id") ?: return@mapNotNull null
            collection(current, "playlist", id, name = item.text("name") ?: "歌单",
                image = item.text("imageUrl").orEmpty(), count = item.count(), entity = item)
        }
        val liked = if ("liked" in current.capabilities) listOf(collection(current, "liked", name = "喜欢的音乐")) else emptyList()
        checkScope(current)
        return MetadataSnapshot((liked + playlists).distinctBy(PlatformPlaylist::id), updatedAt)
    }

    suspend fun library(source: PluginAppSource, category: LibraryCategory, force: Boolean = false): List<PlatformPlaylist> {
        val current = checkedSource(source)
        val result = when (category) {
            LibraryCategory.CREATED, LibraryCategory.COLLECTED -> {
                val owned = category == LibraryCategory.CREATED
                playlistDirectory(current, force).filter { it.owned == owned }
            }
            LibraryCategory.RECENT -> {
                val page = navigationPage(current, "recent")
                val method = if ("recent" in current.capabilities) "recent" else "browse"
                if (method == "browse" && (page == null || "browse" !in current.capabilities)) emptyList()
                else {
                    val payload = invoke(current, method, buildJsonObject { if (page != null && method == "browse") put("page", page) })
                    val songs = plugins.songs(current.id, JsonArray(trackRows(payload)))
                    if (songs.isEmpty()) emptyList() else listOf(collection(current, method, if (method == "browse") page.orEmpty() else "",
                        name = "最近播放", image = songs.first().remoteArtworkUrl.orEmpty(), count = songs.size))
                }
            }
            LibraryCategory.ALBUMS -> {
                val albums = if ("savedAlbums" in current.capabilities) pagedEntities(current, "savedAlbums", "albums")
                    else catalogEntities(current, "albums", force)
                albums.mapNotNull { item ->
                    val albumId = item.text("id")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    collection(current, "album", albumId, name = item.text("name") ?: "专辑", image = item.text("imageUrl").orEmpty(), count = item.count())
                }
            }
            LibraryCategory.ARTISTS -> {
                val navigation = plugins.store.plugins.value.firstOrNull { it.manifest.id == current.id }?.manifest?.navigation.orEmpty()
                    .firstOrNull { it.page != null && (it.page == "artists" || it.page.contains("follow", true) || it.title.orEmpty().contains("关注")) }
                val artists = if (navigation != null && "browse" in current.capabilities) {
                    val response = invoke(current, "browse", buildJsonObject { put("page", navigation.page.orEmpty()) })
                    nestedEntities(response, "artists")
                } else catalogEntities(current, "artists", force)
                artists.mapNotNull { item ->
                    val artistId = item.text("id")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    collection(current, "artist", artistId, name = item.text("name") ?: "艺人", image = item.text("imageUrl").orEmpty())
                }
            }
        }
        checkScope(current)
        return result.distinctBy { it.id }
    }

    suspend fun librarySnapshot(source: PluginAppSource, category: LibraryCategory, force: Boolean = false): MetadataSnapshot<List<PlatformPlaylist>> {
        if (category == LibraryCategory.CREATED || category == LibraryCategory.COLLECTED) {
            val directory = playlistDirectorySnapshot(source, force)
            val owned = category == LibraryCategory.CREATED
            return MetadataSnapshot(directory.value.filter { it.owned == owned }, directory.updatedAtMs)
        }
        return MetadataSnapshot(library(source, category, force), System.currentTimeMillis())
    }

    fun pluginIdForPlaylist(encodedId: String): String? = runCatching { decode(encodedId).pluginId }.getOrNull()
    fun scopeForPlaylist(encodedId: String): String? = runCatching { decode(encodedId).scope }.getOrNull()

    private fun navigationPage(source: PluginAppSource, page: String): String? =
        plugins.store.plugins.value.firstOrNull { it.manifest.id == source.id }?.manifest?.navigation
            .orEmpty().firstOrNull { it.page == page }?.page

    private suspend fun catalogEntities(source: PluginAppSource, field: String, force: Boolean): List<JsonObject> {
        if ("home" !in source.capabilities) throw MusicPluginException("此音源未提供这类内容", "unsupported")
        return nestedEntities(homePayload(source, force), field).ifEmpty {
            throw MusicPluginException("此音源未提供这类内容", "unsupported")
        }
    }

    private fun nestedEntities(value: JsonElement, field: String): List<JsonObject> {
        val root = value as? JsonObject ?: return emptyList()
        return root.objects(field) + root.objects("sections").flatMap { nestedEntities(it, field) }
    }

    private fun trackRows(value: JsonElement): List<JsonObject> = when (value) {
        is JsonArray -> value.mapNotNull { it as? JsonObject }
        is JsonObject -> value.objects("tracks") + value.objects("episodes") + value.objects("sections").flatMap(::trackRows)
        else -> emptyList()
    }

    suspend fun playlistMetadata(encodedId: String, force: Boolean = false): PlatformPlaylist {
        val recipe = decode(encodedId)
        val current = source(recipe.pluginId)
        verifyRecipe(recipe, current)
        if (!force) synchronized(metadata) {
            metadata[encodedId]?.takeIf { it.platformData["pluginContentHash"] == current.contentHash &&
                metadataLiveOwners[encodedId] == plugins.liveMetadataCacheScope(current.id) }?.let {
                checkScope(current)
                return it
            }
        }
        val value = collectionPayload(current, recipe, force)
        val objectValue = value as? JsonObject
        val entity = when (recipe.method) {
            "album" -> objectValue?.get("album") as? JsonObject
            "artist" -> objectValue?.get("artist") as? JsonObject
            "show" -> objectValue?.get("show") as? JsonObject
            else -> objectValue
        }
        val name = when (recipe.method) {
            "liked" -> "喜欢的音乐"
            "recent" -> "最近播放"
            "home" -> recipe.section.takeUnless { it.startsWith("__") || it.startsWith("#") } ?: "推荐歌曲"
            else -> entity?.text("name") ?: entity?.text("title") ?: current.name
        }
        return collection(current, recipe.method, recipe.resourceId, recipe.section, name,
            entity?.text("imageUrl").orEmpty(), entity?.count() ?: -1, entity)
    }

    suspend fun playlistSongs(playlist: PlatformPlaylist, force: Boolean = false): List<Song> =
        playlistSongsSnapshot(playlist, force).value

    suspend fun playlistSongsSnapshot(playlist: PlatformPlaylist, force: Boolean = false): MetadataSnapshot<List<Song>> {
        val recipe = decode(playlist.id)
        val current = source(recipe.pluginId)
        verifyRecipe(recipe, current)
        val snapshot = collectionPayloadSnapshot(current, recipe, force)
        val value = snapshot.value
        val songs = plugins.songs(current.id, JsonArray(trackRows(value))).distinctBy { it.stableKey }
        if (songs.isEmpty() && (nestedEntities(value, "playlists").isNotEmpty() || nestedEntities(value, "albums").isNotEmpty())) {
            throw MusicPluginException("此推荐入口包含专辑或歌单，请从首页对应专辑或歌单打开", "unsupported")
        }
        checkScope(current)
        return MetadataSnapshot(songs, snapshot.updatedAtMs)
    }

    private suspend fun collectionPayload(source: PluginAppSource, recipe: PluginCollectionRecipe, force: Boolean): JsonElement {
        return collectionPayloadSnapshot(source, recipe, force).value
    }

    private suspend fun collectionPayloadSnapshot(source: PluginAppSource, recipe: PluginCollectionRecipe, force: Boolean): MetadataSnapshot<JsonElement> {
        if (recipe.method == "home") {
            val snapshot = homePayloadSnapshot(source, force)
            val value = snapshot.value as? JsonObject ?: return MetadataSnapshot(JsonArray(emptyList()), snapshot.updatedAtMs)
            if (recipe.section == "__root") return MetadataSnapshot(value, snapshot.updatedAtMs)
            val sections = value.objects("sections")
            val section = sections.firstOrNull { it.text("title") == recipe.section }
                ?: recipe.section.removePrefix("#").toIntOrNull()?.let { sections.getOrNull(it - 1) }
                ?: throw MusicPluginException("这组推荐已经变化，请返回首页刷新", "changed")
            return MetadataSnapshot(section, snapshot.updatedAtMs)
        }
        return snapshots.getSnapshot(snapshotKey(source, recipe.method, recipe.resourceId, recipe.section), force, METADATA_FRESH_MS) {
            loadCollectionPayload(source, recipe).also {
                if (it !is JsonObject && it !is JsonArray) throw MusicPluginException("音源歌曲响应无效，请刷新后重试", "invalid")
            }
        }
    }

    private suspend fun loadCollectionPayload(source: PluginAppSource, recipe: PluginCollectionRecipe): JsonElement {
        if (recipe.method == "liked") return JsonArray(pagedEntities(source, "liked", "tracks"))
        val args = buildJsonObject {
            if (recipe.method == "browse") put("page", recipe.resourceId)
            else if (recipe.resourceId.isNotBlank()) put("id", recipe.resourceId)
            put("offset", 0)
        }
        val first = invoke(source, recipe.method, args)
        val page = first as? JsonObject ?: return first
        if (!page.flag("more")) return first
        val rows = trackRows(first).toMutableList()
        val seenPages = mutableSetOf(rows.joinToString("\u0000") { it.text("id").orEmpty() })
        var more = true
        while (more) {
            if (rows.isEmpty()) throw MusicPluginException("音源分页没有返回歌曲，请刷新后重试")
            val next = invoke(source, recipe.method, JsonObject(args + ("offset" to JsonPrimitive(rows.size))))
            val nextRows = trackRows(next)
            if (nextRows.isEmpty() || !seenPages.add(nextRows.joinToString("\u0000") { it.text("id").orEmpty() })) {
                throw MusicPluginException("音源返回了无效分页，请刷新后重试")
            }
            rows += nextRows
            more = (next as? JsonObject)?.flag("more") == true
        }
        val listKey = if ("episodes" in page && "tracks" !in page) "episodes" else "tracks"
        return JsonObject(page + (listKey to JsonArray(rows)) + ("more" to JsonPrimitive(false)))
    }

    suspend fun createPlaylist(pluginId: String, name: String, expectedScope: String? = null): PlatformPlaylist {
        require(name.isNotBlank()) { "歌单名称不能为空" }
        val source = source(pluginId)
        require(expectedScope == null || expectedScope == source.scope) { "音源账号已变化，请刷新后重试" }
        val item = invoke(source, "createPlaylist", buildJsonObject { put("name", name) }) as? JsonObject
            ?: throw MusicPluginException("音源未返回新歌单信息")
        val id = item.text("id")?.takeIf(String::isNotBlank) ?: throw MusicPluginException("音源未返回新歌单身份")
        return collection(source, "playlist", id, name = item.text("name") ?: name,
            image = item.text("imageUrl").orEmpty(), count = item.count(), entity = JsonObject(item + ("mine" to JsonPrimitive(true))))
    }

    suspend fun renamePlaylist(playlist: PlatformPlaylist, name: String) {
        require(name.isNotBlank()) { "歌单名称不能为空" }
        mutate(playlist, "renamePlaylist", buildJsonObject { put("name", name) })
    }

    suspend fun deletePlaylist(playlist: PlatformPlaylist) = mutate(playlist, "deletePlaylist")

    suspend fun addToPlaylist(playlist: PlatformPlaylist, song: Song) = mutateSong(playlist, song, true)
    suspend fun removeFromPlaylist(playlist: PlatformPlaylist, song: Song) = mutateSong(playlist, song, false)

    private suspend fun mutateSong(playlist: PlatformPlaylist, song: Song, add: Boolean) {
        val recipe = decode(playlist.id)
        require(song.pluginId == recipe.pluginId && !song.remoteId.isNullOrBlank()) { "请选择同一音源的歌曲与歌单" }
        if (recipe.method == "liked") {
            val source = source(recipe.pluginId)
            verifyRecipe(recipe, source)
            invoke(source, if (song.platformData["pluginKind"] == "episode") "likeEpisode" else "like", buildJsonObject {
                put("id", song.remoteId.orEmpty()); put("on", add)
            })
        } else mutate(playlist, if (add) "addToPlaylist" else "removeFromPlaylist", buildJsonObject {
            put("trackIds", JsonArray(listOf(JsonPrimitive(song.remoteId.orEmpty()))))
        })
    }

    private suspend fun mutate(playlist: PlatformPlaylist, method: String, extra: JsonObject = JsonObject(emptyMap())) {
        val recipe = decode(playlist.id)
        require(recipe.method == "playlist" && playlist.owned) { "此歌单不支持修改" }
        val source = source(recipe.pluginId)
        verifyRecipe(recipe, source)
        require(playlist.platformData["pluginFixed"] != "true") { "此歌单不支持这项修改" }
        invoke(source, method, JsonObject(extra + ("id" to JsonPrimitive(recipe.resourceId))))
        synchronized(metadata) { metadata.remove(playlist.id) }
    }

    private suspend fun checkedSource(expected: PluginAppSource): PluginAppSource {
        val current = source(expected.id)
        if (current.scope != expected.scope || expected.contentHash.isNotEmpty() && current.contentHash != expected.contentHash) {
            throw MusicPluginException("音源或账号已变化，请刷新", "changed")
        }
        return current
    }

    private fun verifyRecipe(recipe: PluginCollectionRecipe, source: PluginAppSource) {
        if (recipe.scope != source.scope) throw MusicPluginException("这份内容属于此前账号，请从音乐库重新打开", "changed")
    }

    private suspend fun entities(source: PluginAppSource, method: String): List<JsonObject> {
        val value = invoke(source, method)
        return when (value) {
            is JsonArray -> value.mapNotNull { it as? JsonObject }
            is JsonObject -> (value[method] as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?: throw MusicPluginException("音源目录响应无效，请刷新后重试", "invalid")
            else -> throw MusicPluginException("音源目录响应无效，请刷新后重试", "invalid")
        }
    }

    private suspend fun pagedEntities(source: PluginAppSource, method: String, field: String): List<JsonObject> {
        val result = mutableListOf<JsonObject>()
        val seenPages = mutableSetOf<String>()
        var offset = 0
        while (true) {
            val value = invoke(source, method, buildJsonObject { put("offset", offset) })
            if (value is JsonArray) { result += value.mapNotNull { it as? JsonObject }; break }
            val page = value as? JsonObject ?: break
            val rows = page.objects(field)
            val more = page.flag("more")
            if (rows.isEmpty()) {
                if (more) throw MusicPluginException("音源分页没有返回内容，请刷新后重试")
                break
            }
            val signature = rows.joinToString("\u0000") { it.text("id").orEmpty() }
            if (!seenPages.add(signature)) throw MusicPluginException("音源返回了重复分页，请刷新后重试")
            result += rows
            if (!more) break
            offset += rows.size
        }
        return result
    }

    private fun collection(
        source: PluginAppSource, method: String, resourceId: String = "", section: String = "",
        name: String, image: String = "", count: Int = -1, entity: JsonObject? = null,
    ): PlatformPlaylist {
        val recipe = PluginCollectionRecipe(source.id, method, resourceId, section, source.scope)
        val id = "plugin1." + Base64.encodeToString(json.encodeToString(PluginCollectionRecipe.serializer(), recipe).toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val favorite = method == "liked"
        val owned = favorite || entity?.flag("mine") == true
        val fixed = entity?.flag("fixed") == true
        val writable = owned && !fixed && (if (favorite) "like" else "addToPlaylist") in source.capabilities
        val data = mapOf("pluginId" to source.id, "pluginMethod" to method, "pluginResourceId" to resourceId,
            "pluginContentHash" to source.contentHash,
            "pluginScope" to source.scope, "pluginName" to source.name,
            "pluginFixed" to fixed.toString(),
            "pluginCanRemove" to (owned && !fixed && (if (favorite) "like" else "removeFromPlaylist") in source.capabilities).toString(),
            "pluginCanDelete" to (owned && !fixed && !favorite && method == "playlist" && "deletePlaylist" in source.capabilities).toString(),
            "pluginCanRename" to (owned && !fixed && !favorite && method == "playlist" && "renamePlaylist" in source.capabilities).toString())
        val playlist = PlatformPlaylist(MusicSource.PLUGIN, id, name, count, image, writable,
            data, owned, entity?.text("owner").orEmpty(), favorite)
        synchronized(metadata) {
            metadata[id] = playlist
            metadataLiveOwners[id] = source.liveScopeForCache()
            metadataLiveOwners.keys.retainAll(metadata.keys)
        }
        return playlist
    }

    private fun decode(id: String): PluginCollectionRecipe {
        require(id.startsWith("plugin1.") && id.length <= 16_384) { "插件内容身份无效，请重新打开" }
        val recipe = json.decodeFromString(PluginCollectionRecipe.serializer(), Base64.decode(id.removePrefix("plugin1."), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).toString(Charsets.UTF_8))
        require(recipe.pluginId.isNotBlank() && recipe.scope.isNotBlank() && recipe.method in
            setOf("home", "browse", "playlist", "album", "artist", "stationNext", "show", "liked", "recent")) { "插件内容身份无效，请重新打开" }
        require(recipe.method in setOf("home", "liked", "recent") || recipe.resourceId.isNotBlank()) { "插件内容身份缺少资源，请重新打开" }
        return recipe
    }
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.flag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.objects(key: String): List<JsonObject> = (get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
private fun JsonObject.count(): Int = (get("trackCount") as? JsonPrimitive)?.intOrNull ?: (get("episodeCount") as? JsonPrimitive)?.intOrNull ?: -1
