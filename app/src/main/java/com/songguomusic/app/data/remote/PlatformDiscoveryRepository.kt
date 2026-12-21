package com.songguomusic.app.data.remote

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.KugouCatalogProvider
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.remote.catalog.parseKugouCatalogReferences
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.catalog.qqArray
import com.songguomusic.app.data.remote.catalog.qqHttpsUrl
import com.songguomusic.app.data.remote.catalog.qqObj
import com.songguomusic.app.data.remote.catalog.qqText
import com.songguomusic.app.util.md5Hex as utilMd5Hex
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val Context.platformDiscoveryStore by preferencesDataStore(
    name = "platform_discovery_cache",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

internal const val KUGOU_BRUSH_PLAYLIST_PREFIX = "KUGOU:BRUSH:"
internal const val KUGOU_GUESS_LIKE_PLAYLIST_KEY = "KUGOU:GUESS_LIKE"
internal const val QQ_GUESS_LIKE_PLAYLIST_KEY = "QQ:GUESS_LIKE"
internal const val QQ_BRUSH_PLAYLIST_PREFIX = "QQ:BRUSH:"
internal const val BODIAN_MODE_PLAYLIST_PREFIX = "BODIAN:MODE:"

enum class KugouBrushMode(
    val id: String,
    val label: String,
    val apiMode: String,
) {
    DEFAULT("default", "默认模式", "normal"),
    FRESH("fresh", "尝鲜模式", "small"),
    FAMILIAR("familiar", "熟悉模式", "familiar"),
}

data class KugouBrushScene(
    val id: String,
    val name: String,
    val tagId: Long? = null,
    val searchKeyword: String = name,
)

@Serializable
data class KugouBrushSelection(
    val modeId: String = KugouBrushMode.DEFAULT.id,
    val sceneId: String? = null,
    val sceneName: String? = null,
    val sceneTagId: Long? = null,
) {
    val mode: KugouBrushMode
        get() = KugouBrushMode.entries.firstOrNull { it.id == modeId } ?: KugouBrushMode.DEFAULT

    val displayLabel: String
        get() = sceneName?.takeIf(String::isNotBlank) ?: mode.label

    val playlistKey: String
        get() = if (!sceneId.isNullOrBlank()) {
            "${KUGOU_BRUSH_PLAYLIST_PREFIX}scene:$sceneId"
        } else {
            "${KUGOU_BRUSH_PLAYLIST_PREFIX}mode:${mode.id}"
        }
}

enum class QqBrushCategory(val title: String) {
    MODE("音乐模式"),
    STYLE("音乐风格"),
    SCENE("生活场景"),
}

data class QqBrushOption(
    val id: String,
    val label: String,
    val category: QqBrushCategory,
    val radioId: Int,
)

@Serializable
data class QqBrushSelection(
    val optionId: String = "mode_default",
    val label: String = "默认模式",
    val radioId: Int = 101,
) {
    val playlistKey: String
        get() = "$QQ_BRUSH_PLAYLIST_PREFIX$optionId:$radioId"
}

enum class BodianDiscoveryMode(
    val id: String,
    val title: String,
    val typeParam: String,
    val fallbackModuleId: Int,
    val fallbackAiIndex: Int,
) {
    PRIVATE_RECOMMEND("private", "私人推荐", "0", 1, 0),
    FRESH_EXPLORE("fresh", "新鲜探索", "1", 11, 1),
    HOT_FAMILIAR("familiar", "热歌熟悉", "2", 3, 2),
    AI_DJ("ai_dj", "AI DJ", "3", 11, 3);

    val playlistKey: String get() = "$BODIAN_MODE_PLAYLIST_PREFIX$id"

    companion object {
        fun fromPlaylistKey(key: String?): BodianDiscoveryMode? {
            if (key == null || !key.startsWith(BODIAN_MODE_PLAYLIST_PREFIX)) return null
            val id = key.removePrefix(BODIAN_MODE_PLAYLIST_PREFIX)
            return entries.firstOrNull { it.id == id }
        }
    }
}

internal val DEFAULT_KUGOU_BRUSH_SCENES: List<KugouBrushScene> = listOf(
    KugouBrushScene("hot", "热歌", searchKeyword = "热门华语热歌"),
    KugouBrushScene("commute", "通勤必听", searchKeyword = "通勤路上听的歌"),
    KugouBrushScene("drive", "驾车", searchKeyword = "开车必听兜风"),
    KugouBrushScene("workout", "动感运动", searchKeyword = "运动跑步健身燃脂"),
    KugouBrushScene("sleep", "助眠", searchKeyword = "睡前助眠轻音乐"),
    KugouBrushScene("dj", "DJ舞曲", searchKeyword = "动感DJ舞曲电音"),
    KugouBrushScene("chill", "慵懒放松", searchKeyword = "慵懒放松下午茶"),
    KugouBrushScene("emo", "深夜EMO", searchKeyword = "深夜emo伤感情歌"),
    KugouBrushScene("cantonese", "粤语", searchKeyword = "经典粤语金曲"),
    KugouBrushScene("ai_music", "AI音乐", searchKeyword = "AI电子氛围音乐"),
    KugouBrushScene("classic", "经典", searchKeyword = "怀旧经典老歌"),
    KugouBrushScene("healing", "疗愈", searchKeyword = "治愈系温暖音乐"),
    KugouBrushScene("gaming", "游戏", searchKeyword = "游戏BGM燃曲电音"),
    KugouBrushScene("happy", "快乐时光", searchKeyword = "开心愉悦轻快流行"),
    KugouBrushScene("rap", "说唱", searchKeyword = "中文说唱HipHop"),
    KugouBrushScene("rock", "摇滚", searchKeyword = "摇滚现场经典"),
    KugouBrushScene("kpop", "K-pop", searchKeyword = "K-pop韩语流行"),
    KugouBrushScene("guofeng", "国风", searchKeyword = "古风国风戏腔"),
    KugouBrushScene("focus", "专注", searchKeyword = "学习工作专注纯音乐"),
)

internal val DEFAULT_QQ_BRUSH_OPTIONS: List<QqBrushOption> = listOf(
    // 模式
    QqBrushOption("mode_explore", "探索模式", QqBrushCategory.MODE, 126),
    QqBrushOption("mode_default", "默认模式", QqBrushCategory.MODE, 101),
    QqBrushOption("mode_familiar", "熟悉模式", QqBrushCategory.MODE, 99),
    // 音乐风格
    QqBrushOption("style_dj", "动感DJ", QqBrushCategory.STYLE, 215),
    QqBrushOption("style_hot", "热门", QqBrushCategory.STYLE, 199),
    QqBrushOption("style_new", "新歌", QqBrushCategory.STYLE, 126),
    QqBrushOption("style_cantonese", "粤语", QqBrushCategory.STYLE, 119),
    QqBrushOption("style_kpop", "Kpop", QqBrushCategory.STYLE, 150),
    QqBrushOption("style_rnb", "R&B", QqBrushCategory.STYLE, 173),
    QqBrushOption("style_indie", "小众宝藏", QqBrushCategory.STYLE, 448),
    QqBrushOption("style_classic", "年代金曲", QqBrushCategory.STYLE, 127),
    QqBrushOption("style_lofi", "Lo-fi音乐", QqBrushCategory.STYLE, 129),
    QqBrushOption("style_remake", "经典再绎", QqBrushCategory.STYLE, 570),
    // 生活场景
    QqBrushOption("scene_sleep", "助眠", QqBrushCategory.SCENE, 368),
    QqBrushOption("scene_workout", "暴汗时刻", QqBrushCategory.SCENE, 269),
    QqBrushOption("scene_focus", "专注", QqBrushCategory.SCENE, 317),
    QqBrushOption("scene_holiday", "放假", QqBrushCategory.SCENE, 140),
    QqBrushOption("scene_walk", "散步", QqBrushCategory.SCENE, 141),
    QqBrushOption("scene_travel", "旅行", QqBrushCategory.SCENE, 192),
    QqBrushOption("scene_home", "宅家", QqBrushCategory.SCENE, 325),
    QqBrushOption("scene_wakeup", "起床", QqBrushCategory.SCENE, 322),
    QqBrushOption("scene_emo", "深夜emo", QqBrushCategory.SCENE, 136),
    QqBrushOption("scene_commute", "通勤", QqBrushCategory.SCENE, 347),
    QqBrushOption("scene_boost", "提神", QqBrushCategory.SCENE, 572),
    QqBrushOption("scene_relax", "放松", QqBrushCategory.SCENE, 211),
)

@Serializable
private data class CachedDiscoveryPlaylists(
    val loadedAt: Long = 0L,
    val playlists: List<NeteaseRecommendedPlaylist> = emptyList(),
    val accountId: String = "",
)

@Serializable
private data class CachedDiscoveryCovers(
    val covers: Map<String, String> = emptyMap(),
    val accountIds: Map<String, String> = emptyMap(),
)

private val KUGOU_REC_PLAYLISTS_KEY = stringPreferencesKey("kugou_rec_playlists_v1")
private val QQ_REC_PLAYLISTS_KEY = stringPreferencesKey("qq_rec_playlists_v1")
private val KUGOU_BRUSH_SELECTION_KEY = stringPreferencesKey("kugou_brush_selection_v1")
private val QQ_BRUSH_SELECTION_KEY = stringPreferencesKey("qq_brush_selection_v1")
private val DISCOVERY_COVERS_KEY = stringPreferencesKey("discovery_covers_v1")

private const val DISCOVERY_PLAYLIST_TTL_MS = 15 * 60_000L
private const val KUGOU_CONCEPT_APP_ID = "3116"
private const val KUGOU_CONCEPT_CLIENT_VER = "11621"
private const val KUGOU_CONCEPT_SALT = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
private const val KUGOU_STANDARD_APP_ID = "1005"
private const val KUGOU_STANDARD_CLIENT_VER = "12029"
private const val KUGOU_STANDARD_SALT = "OIlwieks28dk2k092lksi2UIkp"
private const val KUGOU_RADIO_FAKEM = "ca981cfc583a4c37f28d2d49000013c16a0a"
private const val KUGOU_UA = "Android15-1070-11621-46-0-Discovery-wifi"
private const val QQ_MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"

@Singleton
class PlatformDiscoveryRepository @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val json: Json,
    private val platformAccounts: PlatformAccountRepository,
    private val kugouCatalog: KugouCatalogProvider,
    private val qqCatalog: QqCatalogProvider,
    private val bodianApi: BodianApiClient,
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val kugouRecLock = Mutex()
    private val qqRecLock = Mutex()
    private val kugouSceneLock = Mutex()
    private val previewCoverLock = Mutex()
    private val qqPageCursor = AtomicInteger(0)
    private val kugouPageCursor = AtomicInteger(0)
    private val bodianPageCursors = ConcurrentHashMap<BodianDiscoveryMode, AtomicInteger>()

    @Volatile private var kugouRecLoadedAt = 0L
    @Volatile private var kugouRecAccountId = ""
    @Volatile private var qqRecLoadedAt = 0L
    @Volatile private var qqRecAccountId = ""
    @Volatile private var kugouScenesLoaded = false

    private val _kugouRecommendedPlaylists = MutableStateFlow<List<NeteaseRecommendedPlaylist>>(emptyList())
    val kugouRecommendedPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> = _kugouRecommendedPlaylists.asStateFlow()

    private val _qqRecommendedPlaylists = MutableStateFlow<List<NeteaseRecommendedPlaylist>>(emptyList())
    val qqRecommendedPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> = _qqRecommendedPlaylists.asStateFlow()

    private val _kugouBrushScenes = MutableStateFlow(DEFAULT_KUGOU_BRUSH_SCENES)
    val kugouBrushScenes: StateFlow<List<KugouBrushScene>> = _kugouBrushScenes.asStateFlow()

    private val _kugouBrushSelection = MutableStateFlow(KugouBrushSelection())
    val kugouBrushSelection: StateFlow<KugouBrushSelection> = _kugouBrushSelection.asStateFlow()

    private val _qqBrushSelection = MutableStateFlow(QqBrushSelection())
    val qqBrushSelection: StateFlow<QqBrushSelection> = _qqBrushSelection.asStateFlow()

    private val _qqBrushOptions = MutableStateFlow(DEFAULT_QQ_BRUSH_OPTIONS)
    val qqBrushOptions: StateFlow<List<QqBrushOption>> = _qqBrushOptions.asStateFlow()

    private val _previewCovers = MutableStateFlow<Map<String, String>>(emptyMap())
    val previewCovers: StateFlow<Map<String, String>> = _previewCovers.asStateFlow()

    private suspend fun activeAccountId(source: MusicSource): String =
        readAttemptOrNull { platformAccounts.session(source).first()?.takeIf { it.loggedIn }?.userId }.orEmpty()

    private fun slotSource(slotKey: String): MusicSource? = when {
        slotKey.startsWith("kugou_") -> MusicSource.KUGOU
        slotKey.startsWith("qq_") -> MusicSource.QQ
        slotKey.startsWith("bodian_") -> MusicSource.BODIAN
        else -> null
    }

    suspend fun clearForAccountChange(source: MusicSource) {
        when (source) {
            MusicSource.KUGOU -> {
                _kugouRecommendedPlaylists.value = emptyList()
                kugouRecLoadedAt = 0L
                kugouRecAccountId = ""
            }
            MusicSource.QQ -> {
                _qqRecommendedPlaylists.value = emptyList()
                qqRecLoadedAt = 0L
                qqRecAccountId = ""
            }
            else -> Unit
        }
        val prefix = when (source) {
            MusicSource.KUGOU -> "kugou_"
            MusicSource.QQ -> "qq_"
            MusicSource.BODIAN -> "bodian_"
            else -> return
        }
        _previewCovers.update { map -> map.filterKeys { !it.startsWith(prefix) } }
    }

    suspend fun restoreDiskCaches() = withContext(Dispatchers.IO) {
        val prefs = readAttemptOrNull { context.platformDiscoveryStore.data.first() } ?: return@withContext
        val kugouOwner = activeAccountId(MusicSource.KUGOU)
        val qqOwner = activeAccountId(MusicSource.QQ)
        val bodianOwner = activeAccountId(MusicSource.BODIAN)
        prefs[KUGOU_REC_PLAYLISTS_KEY]?.let { raw ->
            runCatching { json.decodeFromString<CachedDiscoveryPlaylists>(raw) }.getOrNull()?.let { cached ->
                if (cached.accountId == kugouOwner && cached.playlists.isNotEmpty() && _kugouRecommendedPlaylists.value.isEmpty()) {
                    _kugouRecommendedPlaylists.value = cached.playlists
                    kugouRecLoadedAt = cached.loadedAt
                    kugouRecAccountId = cached.accountId
                }
            }
        }
        prefs[QQ_REC_PLAYLISTS_KEY]?.let { raw ->
            runCatching { json.decodeFromString<CachedDiscoveryPlaylists>(raw) }.getOrNull()?.let { cached ->
                if (cached.accountId == qqOwner && cached.playlists.isNotEmpty() && _qqRecommendedPlaylists.value.isEmpty()) {
                    _qqRecommendedPlaylists.value = cached.playlists
                    qqRecLoadedAt = cached.loadedAt
                    qqRecAccountId = cached.accountId
                }
            }
        }
        prefs[KUGOU_BRUSH_SELECTION_KEY]?.let { raw ->
            runCatching { json.decodeFromString<KugouBrushSelection>(raw) }.getOrNull()?.let { saved ->
                _kugouBrushSelection.value = saved
            }
        }
        prefs[QQ_BRUSH_SELECTION_KEY]?.let { raw ->
            runCatching { json.decodeFromString<QqBrushSelection>(raw) }.getOrNull()?.let { saved ->
                _qqBrushSelection.value = saved
            }
        }
        prefs[DISCOVERY_COVERS_KEY]?.let { raw ->
            runCatching { json.decodeFromString<CachedDiscoveryCovers>(raw) }.getOrNull()?.let { saved ->
                val filtered = saved.covers.filter { (slot, _) ->
                    val expected = when (slotSource(slot)) {
                        MusicSource.KUGOU -> kugouOwner
                        MusicSource.QQ -> qqOwner
                        MusicSource.BODIAN -> bodianOwner
                        else -> ""
                    }
                    saved.accountIds[slot].orEmpty() == expected
                }
                if (filtered.isNotEmpty()) {
                    _previewCovers.update { existing -> filtered + existing }
                }
            }
        }
    }

    suspend fun selectKugouBrush(selection: KugouBrushSelection) {
        _kugouBrushSelection.value = selection
        withContext(Dispatchers.IO) {
            try {
                context.platformDiscoveryStore.edit { prefs ->
                    prefs[KUGOU_BRUSH_SELECTION_KEY] = json.encodeToString(selection)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
    }

    suspend fun selectQqBrush(option: QqBrushOption) {
        val next = QqBrushSelection(optionId = option.id, label = option.label, radioId = option.radioId)
        _qqBrushSelection.value = next
        withContext(Dispatchers.IO) {
            try {
                context.platformDiscoveryStore.edit { prefs ->
                    prefs[QQ_BRUSH_SELECTION_KEY] = json.encodeToString(next)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun savePreviewCover(slotKey: String, url: String?, expectedOwner: String? = null) {
        val clean = url?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        previewCoverLock.withLock {
            val owner = slotSource(slotKey)?.let { activeAccountId(it) }.orEmpty()
            if (expectedOwner != null && owner != expectedOwner) return
            if (_previewCovers.value[slotKey] == clean) return
            val snapshot = _previewCovers.updateAndGet { it + (slotKey to clean) }
            val ownerBySource = mutableMapOf<MusicSource, String>()
            slotSource(slotKey)?.let { ownerBySource[it] = owner }
            val accountMap = buildMap {
                snapshot.keys.forEach { key ->
                    val src = slotSource(key)
                    if (src != null) {
                        val resolvedOwner = ownerBySource[src] ?: activeAccountId(src).also { ownerBySource[src] = it }
                        put(key, resolvedOwner)
                    }
                }
            }
            readAttemptOrNull {
                context.platformDiscoveryStore.edit { prefs ->
                    prefs[DISCOVERY_COVERS_KEY] = json.encodeToString(CachedDiscoveryCovers(snapshot, accountMap))
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Kugou Discovery (推荐歌单, 刷歌模式+场景, 猜你喜欢)
    // -------------------------------------------------------------------------

    suspend fun loadKugouRecommendedPlaylists(forceRefresh: Boolean = false): List<NeteaseRecommendedPlaylist> =
        withContext(Dispatchers.IO) {
            val owner = activeAccountId(MusicSource.KUGOU)
            if (kugouRecAccountId != owner) {
                _kugouRecommendedPlaylists.value = emptyList()
                kugouRecLoadedAt = 0L
                kugouRecAccountId = owner
            }
            val now = System.currentTimeMillis()
            if (!forceRefresh && _kugouRecommendedPlaylists.value.isNotEmpty() &&
                now - kugouRecLoadedAt < DISCOVERY_PLAYLIST_TTL_MS
            ) {
                return@withContext _kugouRecommendedPlaylists.value
            }
            kugouRecLock.withLock {
                val activeOwner = activeAccountId(MusicSource.KUGOU)
                if (activeOwner != owner) return@withLock emptyList()
                if (!forceRefresh && _kugouRecommendedPlaylists.value.isNotEmpty() &&
                    System.currentTimeMillis() - kugouRecLoadedAt < DISCOVERY_PLAYLIST_TTL_MS
                ) {
                    return@withLock _kugouRecommendedPlaylists.value
                }
                val page = if (forceRefresh) (kugouPageCursor.incrementAndGet() % 6) + 1 else 1
                val nowSec = System.currentTimeMillis() / 1000L
                val auth = readKugouAuth()
                var playlists = readAttemptOrNull {
                    val body = buildJsonObject {
                        put("appid", auth.appId.toIntOrNull() ?: 3116)
                        put("clientver", auth.clientVer.toIntOrNull() ?: 11621)
                        put("mid", auth.mid)
                        put("clienttime", nowSec)
                        put("key", md5Hex("${auth.appId}${auth.salt}${auth.clientVer}$nowSec"))
                        put("module_id", 1)
                        put("page", page)
                        put("pagesize", 12)
                        put("platform", "android")
                        put("req_multi", 1)
                        put("retrun_min", 5)
                        put("return_special_falg", 1)
                        put("special_recommend", buildJsonObject {
                            put("withtag", 1)
                            put("withsong", 1)
                            put("sort", 1)
                            put("ugc", 1)
                            put("is_selected", 0)
                            put("withrecommend", 1)
                            put("area_code", 1)
                            put("categoryid", 0)
                        })
                        put("userid", auth.userId.toLongOrNull() ?: 0L)
                    }
                    val root = kugouSignedPost(
                        endpoint = "https://gateway.kugou.com/v2/special_recommend",
                        router = "specialrec.service.kugou.com",
                        body = body,
                        auth = auth,
                    )
                    parseKugouRecommendedPlaylists(root)
                }.orEmpty()

                if (playlists.isEmpty()) {
                    val fallbackQuery = listOf("华语精选", "热门流行", "宝藏歌单", "深夜歌单", "欧美精选", "经典怀旧")[(page - 1) % 6]
                    val pageResult = readAttemptOrNull { kugouCatalog.searchPlaylists(fallbackQuery, offset = 0, limit = 12) }
                    playlists = pageResult?.items.orEmpty().mapNotNull { item ->
                        val id = item.id.toLongOrNull() ?: return@mapNotNull null
                        NeteaseRecommendedPlaylist(
                            id = id,
                            name = item.name,
                            coverUrl = item.artworkUrl.orEmpty(),
                            playCount = 0L,
                            trackCount = item.trackCount ?: 0,
                            creatorName = item.creatorName.orEmpty(),
                            copywriter = "酷狗推荐",
                        )
                    }
                }
                if (playlists.isNotEmpty() && activeAccountId(MusicSource.KUGOU) == owner) {
                    val deduped = playlists.distinctBy { it.id }.take(12)
                    _kugouRecommendedPlaylists.value = deduped
                    kugouRecLoadedAt = System.currentTimeMillis()
                    kugouRecAccountId = owner
                    readAttemptOrNull {
                        context.platformDiscoveryStore.edit { prefs ->
                            prefs[KUGOU_REC_PLAYLISTS_KEY] = json.encodeToString(
                                CachedDiscoveryPlaylists(kugouRecLoadedAt, deduped, owner),
                            )
                        }
                    }
                    return@withLock deduped
                }
                _kugouRecommendedPlaylists.value
            }
        }

    suspend fun ensureKugouScenesLoaded() = withContext(Dispatchers.IO) {
        if (kugouScenesLoaded) return@withContext
        kugouSceneLock.withLock {
            if (kugouScenesLoaded) return@withLock
            val auth = readKugouAuth(forceConcept = true)
            val remote = readAttemptOrNull {
                val root = kugouSignedGet(
                    endpoint = "https://gateway.kugou.com/concepts/v1/scene_radio/config",
                    auth = auth,
                )
                parseKugouSceneConfig(root)
            }.orEmpty()
            if (remote.isNotEmpty()) {
                val remoteByName = remote.associateBy { it.name.trim().lowercase() }
                val merged = DEFAULT_KUGOU_BRUSH_SCENES.map { base ->
                    val hit = remoteByName[base.name.trim().lowercase()]
                        ?: remote.firstOrNull { r ->
                            r.name.contains(base.name, ignoreCase = true) ||
                                base.name.contains(r.name, ignoreCase = true)
                        }
                    if (hit != null) base.copy(tagId = hit.tagId) else base
                }
                val knownNames = merged.mapTo(HashSet()) { it.name.trim().lowercase() }
                val extras = remote.filter { it.name.trim().lowercase() !in knownNames }
                _kugouBrushScenes.value = merged + extras
                kugouScenesLoaded = true
            }
        }
    }

    suspend fun loadKugouGuessLikeSongs(excludeKeys: Set<String> = emptySet()): List<Song> =
        withContext(Dispatchers.IO) {
            val owner = activeAccountId(MusicSource.KUGOU)
            val auth = readKugouAuth(forceConcept = true)
            val primary = readAttemptOrNull {
                fetchKugouPersonalRecommend(auth, mode = "normal")
            }.orEmpty()
            val songs = primary.ifEmpty {
                readAttemptOrNull { fetchKugouAiRecommend(auth) }.orEmpty()
            }.ifEmpty {
                readAttemptOrNull { platformAccounts.loadDailySongs(MusicSource.KUGOU) }.orEmpty().shuffled()
            }
            val filtered = filterDistinctSongs(songs, excludeKeys)
            filtered.firstOrNull()?.remoteArtworkUrl?.let { savePreviewCover("kugou_guess", it, owner) }
            filtered
        }

    suspend fun loadKugouBrushSongs(
        selection: KugouBrushSelection = _kugouBrushSelection.value,
        excludeKeys: Set<String> = emptySet(),
    ): List<Song> = withContext(Dispatchers.IO) {
        val owner = activeAccountId(MusicSource.KUGOU)
        val auth = readKugouAuth(forceConcept = true)
        var songs: List<Song> = emptyList()
        if (!selection.sceneId.isNullOrBlank()) {
            ensureKugouScenesLoaded()
            val scene = _kugouBrushScenes.value.firstOrNull { it.id == selection.sceneId }
                ?: KugouBrushScene(selection.sceneId, selection.sceneName.orEmpty(), selection.sceneTagId)
            val tagId = scene.tagId ?: selection.sceneTagId
            if (tagId != null && tagId > 0L) {
                songs = readAttemptOrNull {
                    val body = buildJsonObject {
                        put("recall_type", "song")
                        put("pagesize", 12)
                        put("filter_list", buildJsonArray { })
                    }
                    val root = kugouSignedPost(
                        endpoint = "https://gateway.kugou.com/concepts/v1/scene/concept_scene_song",
                        router = null,
                        body = body,
                        auth = auth,
                        extraParams = mapOf("tagid" to tagId.toString()),
                    )
                    parseKugouDiscoverySongs(root)
                }.orEmpty()
            }
            if (songs.isEmpty()) {
                // Scene fallback via Kugou playlist catalog matching the scene theme
                val keyword = scene.searchKeyword.ifBlank { scene.name }
                songs = readAttemptOrNull {
                    val page = kugouCatalog.searchPlaylists(keyword, offset = 0, limit = 6)
                    val picked = page.items.shuffled().firstOrNull()
                    if (picked != null) kugouCatalog.publicPlaylist(picked.id).second.shuffled().take(18) else emptyList()
                }.orEmpty()
            }
        }
        if (songs.isEmpty()) {
            songs = readAttemptOrNull {
                fetchKugouPersonalRecommend(auth, mode = selection.mode.apiMode)
            }.orEmpty()
        }
        if (songs.isEmpty()) {
            songs = readAttemptOrNull { fetchKugouAiRecommend(auth) }.orEmpty()
        }
        if (songs.isEmpty()) {
            songs = readAttemptOrNull { platformAccounts.loadDailySongs(MusicSource.KUGOU) }.orEmpty().shuffled()
        }
        val filtered = filterDistinctSongs(songs, excludeKeys)
        filtered.firstOrNull()?.remoteArtworkUrl?.let { savePreviewCover("kugou_brush", it, owner) }
        filtered
    }

    suspend fun warmKugouModeCovers() = withContext(Dispatchers.IO) {
        val current = _previewCovers.value
        coroutineScope {
            if (current["kugou_brush"].isNullOrBlank()) {
                async { readAttemptOrNull { loadKugouBrushSongs() } }
            }
            if (current["kugou_guess"].isNullOrBlank()) {
                async { readAttemptOrNull { loadKugouGuessLikeSongs() } }
            }
        }
    }

    private suspend fun fetchKugouPersonalRecommend(auth: KugouSignAuth, mode: String): List<Song> {
        val nowSec = System.currentTimeMillis() / 1000L
        val body = buildJsonObject {
            put("clienttime", nowSec)
            put("key", md5Hex("${auth.appId}${auth.salt}${auth.clientVer}$nowSec"))
            put("fakem", KUGOU_RADIO_FAKEM)
            put("action", "play")
            put("mode", mode)
            put("userid", auth.userId.toLongOrNull() ?: 0L)
            if (auth.token.isNotBlank()) put("token", auth.token)
            put("song_pool_id", if (mode == "familiar") 1 else 0)
        }
        val root = kugouSignedPost(
            endpoint = "https://gateway.kugou.com/persnfm.service/v2/personal_recommend",
            router = null,
            body = body,
            auth = auth,
            clientTimeOverride = nowSec.toString(),
        )
        return parseKugouDiscoverySongs(root)
    }

    private suspend fun fetchKugouAiRecommend(auth: KugouSignAuth): List<Song> {
        val body = buildJsonObject {
            put("page", 1)
            put("pagesize", 12)
            put("source", 2)
            put("apiver", 2)
            put("userid", auth.userId.toLongOrNull() ?: 0L)
        }
        val root = kugouSignedPost(
            endpoint = "https://gateway.kugou.com/concepts/v1/ai/recommend_song",
            router = null,
            body = body,
            auth = auth,
        )
        return parseKugouDiscoverySongs(root)
    }

    // -------------------------------------------------------------------------
    // QQ Music Discovery (推荐歌单, 猜你喜欢, 刷歌模式+风格+场景)
    // -------------------------------------------------------------------------

    suspend fun loadQqRecommendedPlaylists(forceRefresh: Boolean = false): List<NeteaseRecommendedPlaylist> =
        withContext(Dispatchers.IO) {
            val owner = activeAccountId(MusicSource.QQ)
            if (qqRecAccountId != owner) {
                _qqRecommendedPlaylists.value = emptyList()
                qqRecLoadedAt = 0L
                qqRecAccountId = owner
            }
            val now = System.currentTimeMillis()
            if (!forceRefresh && _qqRecommendedPlaylists.value.isNotEmpty() &&
                now - qqRecLoadedAt < DISCOVERY_PLAYLIST_TTL_MS
            ) {
                return@withContext _qqRecommendedPlaylists.value
            }
            qqRecLock.withLock {
                if (activeAccountId(MusicSource.QQ) != owner) return@withLock emptyList()
                if (!forceRefresh && _qqRecommendedPlaylists.value.isNotEmpty() &&
                    System.currentTimeMillis() - qqRecLoadedAt < DISCOVERY_PLAYLIST_TTL_MS
                ) {
                    return@withLock _qqRecommendedPlaylists.value
                }
                val page = if (forceRefresh) (qqPageCursor.incrementAndGet() % 6) + 1 else 1
                val cookie = platformAccounts.cookieOrNull(MusicSource.QQ)
                val payload = buildJsonObject {
                    put("comm", buildQqComm(cookie))
                    if (page == 1) {
                        put("recomPlaylist", buildJsonObject {
                            put("module", "playlist.HotRecommendServer")
                            put("method", "get_hot_recommend")
                            put("param", buildJsonObject {
                                put("async", 1)
                                put("cmd", 2)
                            })
                        })
                    }
                    put("playlist", buildJsonObject {
                        put("module", "playlist.PlayListPlazaServer")
                        put("method", "get_playlist_by_category")
                        put("param", buildJsonObject {
                            put("id", 3317)
                            put("curPage", page)
                            put("size", 12)
                            put("order", 5)
                            put("titleid", 3317)
                        })
                    })
                }
                val root = readAttemptOrNull { postQqMusicu(payload, cookie) }
                val parsed = root?.let(::parseQqRecommendedPlaylists).orEmpty()
                if (parsed.isNotEmpty() && activeAccountId(MusicSource.QQ) == owner) {
                    val deduped = parsed.distinctBy { it.id }.take(12)
                    _qqRecommendedPlaylists.value = deduped
                    qqRecLoadedAt = System.currentTimeMillis()
                    qqRecAccountId = owner
                    readAttemptOrNull {
                        context.platformDiscoveryStore.edit { prefs ->
                            prefs[QQ_REC_PLAYLISTS_KEY] = json.encodeToString(
                                CachedDiscoveryPlaylists(qqRecLoadedAt, deduped, owner),
                            )
                        }
                    }
                    return@withLock deduped
                }
                _qqRecommendedPlaylists.value
            }
        }

    suspend fun loadQqRecommendedPlaylistSongs(playlistId: Long): List<Song> = withContext(Dispatchers.IO) {
        if (playlistId <= 0L) return@withContext emptyList()
        val cookie = platformAccounts.cookieOrNull(MusicSource.QQ)
        val musicuSongs = readAttemptOrNull {
            val pageSize = 100
            val collected = mutableListOf<Song>()
            val seenKeys = HashSet<String>()
            suspend fun fetchPage(begin: Int): Pair<Int?, Pair<Int, List<Song>>> {
                val payload = buildJsonObject {
                    put("comm", buildQqComm(cookie))
                    put("req_0", buildJsonObject {
                        put("module", "music.srfDissInfo.DissInfo")
                        put("method", "CgiGetDiss")
                        put("param", buildJsonObject {
                            put("disstid", playlistId)
                            put("dirid", 0)
                            put("song_begin", begin)
                            put("song_num", pageSize)
                            put("onlysonglist", begin > 0)
                            put("orderlist", true)
                            put("userinfo", begin == 0)
                            put("tag", begin == 0)
                        })
                    })
                }
                val root = postQqMusicu(payload, cookie)
                val data = root.qqObj("req_0")?.qqObj("data")
                val reportedTotal = data?.qqText("total_song_num")?.toIntOrNull()
                    ?: data?.qqObj("dirinfo")?.qqText("songnum")?.toIntOrNull()
                val rawCount = data?.qqArray("songlist")?.size ?: 0
                return reportedTotal to (rawCount to parseQqRecommendedPlaylistTracks(root))
            }
            val (firstTotal, firstPair) = fetchPage(0)
            val (firstRawCount, firstPageSongs) = firstPair
            for (song in firstPageSongs) {
                if (seenKeys.add(song.stableKey)) collected += song
            }
            if (firstRawCount > 0 && firstPageSongs.isNotEmpty()) {
                val effectiveStep = firstRawCount.coerceAtLeast(1)
                if (firstTotal != null && firstTotal > effectiveStep) {
                    val offsets = buildList {
                        var off = effectiveStep
                        var pageCount = 1
                        while (off < firstTotal && pageCount < 20) {
                            add(off)
                            off += effectiveStep
                            pageCount++
                        }
                    }
                    val sem = Semaphore(3)
                    val remainingPages = coroutineScope {
                        offsets.map { off ->
                            async { sem.withPermit { readAttemptOrNull { fetchPage(off).second.second }.orEmpty() } }
                        }.awaitAll()
                    }
                    for (songs in remainingPages) {
                        for (song in songs) {
                            if (seenKeys.add(song.stableKey)) collected += song
                        }
                    }
                } else if (firstTotal == null && firstRawCount >= pageSize) {
                    var begin = firstRawCount
                    var pages = 1
                    while (pages < 20) {
                        pages++
                        val (reportedTotal, pair) = fetchPage(begin)
                        val (rawCount, pageSongs) = pair
                        var added = 0
                        for (song in pageSongs) {
                            if (seenKeys.add(song.stableKey)) {
                                collected += song
                                added++
                            }
                        }
                        if (rawCount == 0 || added == 0) break
                        begin += rawCount
                        if (reportedTotal != null && begin >= reportedTotal) break
                        if (rawCount < pageSize && reportedTotal == null) break
                    }
                }
            }
            collected.toList()
        }.orEmpty()
        if (musicuSongs.isNotEmpty()) return@withContext musicuSongs

        val cgiSongs = readAttemptOrNull {
            val url = Uri.parse("https://i.y.qq.com/qzone-music/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg").buildUpon()
                .appendQueryParameter("type", "1")
                .appendQueryParameter("json", "1")
                .appendQueryParameter("utf8", "1")
                .appendQueryParameter("onlysong", "0")
                .appendQueryParameter("disstid", playlistId.toString())
                .appendQueryParameter("format", "json")
                .appendQueryParameter("g_tk", "5381")
                .appendQueryParameter("loginUin", "0")
                .appendQueryParameter("hostUin", "0")
                .appendQueryParameter("inCharset", "utf8")
                .appendQueryParameter("outCharset", "utf-8")
                .appendQueryParameter("notice", "0")
                .appendQueryParameter("platform", "yqq")
                .appendQueryParameter("needNewCode", "0")
                .build()
                .toString()
            val req = Request.Builder()
                .url(url)
                .get()
                .header("Referer", "https://y.qq.com/")
                .header("Origin", "https://y.qq.com")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .apply {
                    cookie?.let(::qqRequestCookie)?.takeIf(String::isNotBlank)?.let { header("Cookie", it) }
                }
                .build()
            client.newCall(req).readCancellable { resp ->
                val raw = resp.body?.string().orEmpty().trim()
                if (!resp.isSuccessful || raw.isBlank()) return@readCancellable emptyList()
                val cleaned = if (raw.startsWith("{")) raw else {
                    val start = raw.indexOf('{')
                    val end = raw.lastIndexOf('}')
                    if (start >= 0 && end > start) raw.substring(start, end + 1) else ""
                }
                if (cleaned.isBlank()) return@readCancellable emptyList()
                val root = json.parseToJsonElement(cleaned) as? JsonObject ?: return@readCancellable emptyList()
                parseQqRecommendedPlaylistTracks(root)
            }
        }.orEmpty()
        cgiSongs
    }

    suspend fun loadQqGuessLikeSongs(
        firstPlay: Boolean = true,
        excludeKeys: Set<String> = emptySet(),
    ): List<Song> = withContext(Dispatchers.IO) {
        val owner = activeAccountId(MusicSource.QQ)
        val songs = fetchQqRadioSongs(radioId = 99, firstPlay = firstPlay)
        val filtered = filterDistinctSongs(songs, excludeKeys)
        filtered.firstOrNull()?.remoteArtworkUrl?.let { savePreviewCover("qq_guess", it, owner) }
        filtered
    }

    suspend fun loadQqBrushSongs(
        selection: QqBrushSelection = _qqBrushSelection.value,
        firstPlay: Boolean = true,
        excludeKeys: Set<String> = emptySet(),
    ): List<Song> = withContext(Dispatchers.IO) {
        val owner = activeAccountId(MusicSource.QQ)
        var songs = fetchQqRadioSongs(radioId = selection.radioId, firstPlay = firstPlay)
        if (songs.isEmpty() && selection.radioId != 101) {
            songs = fetchQqRadioSongs(radioId = 101, firstPlay = firstPlay)
        }
        val filtered = filterDistinctSongs(songs, excludeKeys)
        filtered.firstOrNull()?.remoteArtworkUrl?.let { savePreviewCover("qq_brush", it, owner) }
        filtered
    }

    suspend fun warmQqModeCovers() = withContext(Dispatchers.IO) {
        val current = _previewCovers.value
        coroutineScope {
            if (current["qq_guess"].isNullOrBlank()) {
                async { readAttemptOrNull { loadQqGuessLikeSongs(firstPlay = true) } }
            }
            if (current["qq_brush"].isNullOrBlank()) {
                async { readAttemptOrNull { loadQqBrushSongs(firstPlay = true) } }
            }
        }
    }

    private suspend fun fetchQqRadioSongs(radioId: Int, firstPlay: Boolean): List<Song> {
        val cookie = platformAccounts.cookieOrNull(MusicSource.QQ)
        val payload = buildJsonObject {
            put("comm", buildQqComm(cookie))
            put("songlist", buildJsonObject {
                put("module", "pf.radiosvr")
                put("method", "GetRadiosonglist")
                put("param", buildJsonObject {
                    put("id", radioId)
                    put("firstplay", if (firstPlay) 1 else 0)
                    put("num", 12)
                })
            })
        }
        val root = postQqMusicu(payload, cookie)
        return parseQqRadioTracks(root)
    }

    // -------------------------------------------------------------------------
    // Bodian Discovery (私人推荐, 新鲜探索, 热歌熟悉, AI DJ)
    // -------------------------------------------------------------------------

    suspend fun loadBodianModeSongs(
        mode: BodianDiscoveryMode,
        nextPage: Boolean = false,
        excludeKeys: Set<String> = emptySet(),
    ): List<Song> = withContext(Dispatchers.IO) {
        val owner = activeAccountId(MusicSource.BODIAN)
        val cookie = platformAccounts.cookieOrNull(MusicSource.BODIAN)
        val auth = cookie?.let(::parseBodianAuth)
        val cursor = bodianPageCursors.computeIfAbsent(mode) { AtomicInteger(0) }
        val page = if (nextPage) (cursor.incrementAndGet() % 10) + 1 else {
            cursor.set(0)
            1
        }
        var songs = readAttemptOrNull {
            val data = bodianApi.get(
                path = "service/music/recommendList",
                params = mapOf("pn" to page.toString(), "rn" to "12", "type" to mode.typeParam),
                auth = auth,
            )
            parseBodianDiscoverySongs(data)
        }.orEmpty()

        if (songs.isEmpty()) {
            songs = readAttemptOrNull {
                val data = bodianApi.get(
                    path = "service/home/module",
                    params = mapOf("moduleId" to mode.fallbackModuleId.toString()),
                    auth = auth,
                )
                parseBodianDiscoverySongs(data)
            }.orEmpty()
        }
        if (songs.isEmpty()) {
            songs = readAttemptOrNull {
                val data = bodianApi.get(
                    path = "service/home/aiPlaylistDetail",
                    params = mapOf("index" to mode.fallbackAiIndex.toString()),
                    auth = auth,
                )
                parseBodianDiscoverySongs(data)
            }.orEmpty()
        }
        val filtered = filterDistinctSongs(songs, excludeKeys)
        filtered.firstOrNull()?.remoteArtworkUrl?.let { savePreviewCover("bodian_${mode.id}", it, owner) }
        filtered
    }

    suspend fun warmBodianModeCovers() = withContext(Dispatchers.IO) {
        val current = _previewCovers.value
        coroutineScope {
            for (mode in BodianDiscoveryMode.entries) {
                if (current["bodian_${mode.id}"].isNullOrBlank()) {
                    async { readAttemptOrNull { loadBodianModeSongs(mode, nextPage = false) } }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Unified Endless Radio Tail Extension (used by PlayerController)
    // -------------------------------------------------------------------------

    fun isEndlessDiscoveryKey(playlistKey: String?): Boolean {
        if (playlistKey.isNullOrBlank()) return false
        return playlistKey == KUGOU_GUESS_LIKE_PLAYLIST_KEY ||
            playlistKey.startsWith(KUGOU_BRUSH_PLAYLIST_PREFIX) ||
            playlistKey == QQ_GUESS_LIKE_PLAYLIST_KEY ||
            playlistKey.startsWith(QQ_BRUSH_PLAYLIST_PREFIX) ||
            playlistKey.startsWith(BODIAN_MODE_PLAYLIST_PREFIX)
    }

    suspend fun fetchEndlessDiscoveryBatch(
        playlistKey: String,
        excludeKeys: Set<String>,
    ): List<Song> = when {
        playlistKey == KUGOU_GUESS_LIKE_PLAYLIST_KEY -> loadKugouGuessLikeSongs(excludeKeys)
        playlistKey.startsWith(KUGOU_BRUSH_PLAYLIST_PREFIX) -> {
            val suffix = playlistKey.removePrefix(KUGOU_BRUSH_PLAYLIST_PREFIX)
            val sel = when {
                suffix.startsWith("scene:") -> {
                    val sceneId = suffix.removePrefix("scene:")
                    val current = _kugouBrushSelection.value
                    if (current.sceneId == sceneId) current
                    else {
                        val scene = _kugouBrushScenes.value.firstOrNull { it.id == sceneId }
                        KugouBrushSelection(
                            modeId = current.modeId,
                            sceneId = sceneId,
                            sceneName = scene?.name,
                            sceneTagId = scene?.tagId,
                        )
                    }
                }
                suffix.startsWith("mode:") -> {
                    val modeId = suffix.removePrefix("mode:")
                    KugouBrushSelection(modeId = modeId)
                }
                else -> _kugouBrushSelection.value
            }
            loadKugouBrushSongs(sel, excludeKeys)
        }
        playlistKey == QQ_GUESS_LIKE_PLAYLIST_KEY -> loadQqGuessLikeSongs(firstPlay = false, excludeKeys = excludeKeys)
        playlistKey.startsWith(QQ_BRUSH_PLAYLIST_PREFIX) -> {
            val suffix = playlistKey.removePrefix(QQ_BRUSH_PLAYLIST_PREFIX)
            val radioId = suffix.substringAfterLast(':').toIntOrNull()
                ?: _qqBrushSelection.value.radioId
            val optionId = if (':' in suffix) suffix.substringBeforeLast(':') else _qqBrushSelection.value.optionId
            loadQqBrushSongs(
                selection = QqBrushSelection(optionId = optionId, radioId = radioId),
                firstPlay = false,
                excludeKeys = excludeKeys,
            )
        }
        playlistKey.startsWith(BODIAN_MODE_PLAYLIST_PREFIX) -> {
            val mode = BodianDiscoveryMode.fromPlaylistKey(playlistKey) ?: BodianDiscoveryMode.PRIVATE_RECOMMEND
            loadBodianModeSongs(mode, nextPage = true, excludeKeys = excludeKeys)
        }
        else -> emptyList()
    }

    // -------------------------------------------------------------------------
    // Low-level HTTP helpers
    // -------------------------------------------------------------------------

    private data class KugouSignAuth(
        val appId: String,
        val clientVer: String,
        val salt: String,
        val userId: String,
        val token: String,
        val dfid: String,
        val mid: String,
        val cookieHeader: String,
    )

    private suspend fun readKugouAuth(forceConcept: Boolean = false): KugouSignAuth {
        val rawCookie = platformAccounts.cookieOrNull(MusicSource.KUGOU).orEmpty()
        val map = parseCookiePairs(rawCookie)
        val userId = map["userid"] ?: map["UserId"] ?: "0"
        val token = map["token"] ?: map["Token"].orEmpty()
        val dfid = map["dfid"] ?: map["kg_dfid"] ?: "-"
        val mid = map["kg_mid"] ?: map["KUGOU_API_MID"] ?: map["mid"] ?: md5Hex("songguo-kg-discovery")
        val edition = if (forceConcept) KugouClientEdition.CONCEPT else KugouClientEdition.fromCookie(rawCookie)
        val isConcept = edition != KugouClientEdition.STANDARD
        return KugouSignAuth(
            appId = if (isConcept) KUGOU_CONCEPT_APP_ID else KUGOU_STANDARD_APP_ID,
            clientVer = if (isConcept) KUGOU_CONCEPT_CLIENT_VER else KUGOU_STANDARD_CLIENT_VER,
            salt = if (isConcept) KUGOU_CONCEPT_SALT else KUGOU_STANDARD_SALT,
            userId = userId,
            token = token,
            dfid = dfid,
            mid = mid,
            cookieHeader = rawCookie,
        )
    }

    private suspend fun kugouSignedPost(
        endpoint: String,
        router: String?,
        body: JsonObject,
        auth: KugouSignAuth,
        extraParams: Map<String, String> = emptyMap(),
        clientTimeOverride: String? = null,
    ): JsonObject {
        val now = clientTimeOverride ?: (System.currentTimeMillis() / 1000L).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid,
            "mid" to auth.mid,
            "uuid" to "-",
            "appid" to auth.appId,
            "clientver" to auth.clientVer,
            "clienttime" to now,
        )
        if (auth.userId != "0" && auth.userId.isNotBlank()) params["userid"] = auth.userId
        if (auth.token.isNotBlank()) params["token"] = auth.token
        params.putAll(extraParams)
        val bodyStr = body.toString()
        params["signature"] = kugouAndroidSignature(params, bodyStr, auth.salt)
        val url = Uri.parse(endpoint).buildUpon().apply {
            params.forEach { (k, v) -> appendQueryParameter(k, v) }
        }.build().toString()
        val req = Request.Builder()
            .url(url)
            .post(bodyStr.toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
            .header("User-Agent", KUGOU_UA)
            .header("dfid", auth.dfid)
            .header("mid", auth.mid)
            .header("clienttime", now)
            .header("kg-rc", "1")
            .header("kg-thash", "5d816a0")
            .header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
            .apply {
                if (!router.isNullOrBlank()) header("x-router", router)
                kugouRequestCookie(auth.cookieHeader).takeIf(String::isNotBlank)?.let { header("Cookie", it) }
            }
            .build()
        return client.newCall(req).readCancellable { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful || raw.isBlank()) {
                error("酷狗接口返回 ${resp.code}")
            }
            json.parseToJsonElement(raw) as? JsonObject ?: JsonObject(emptyMap())
        }
    }

    private suspend fun kugouSignedGet(
        endpoint: String,
        auth: KugouSignAuth,
        extraParams: Map<String, String> = emptyMap(),
    ): JsonObject {
        val now = (System.currentTimeMillis() / 1000L).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid,
            "mid" to auth.mid,
            "uuid" to "-",
            "appid" to auth.appId,
            "clientver" to auth.clientVer,
            "clienttime" to now,
        )
        if (auth.userId != "0" && auth.userId.isNotBlank()) params["userid"] = auth.userId
        if (auth.token.isNotBlank()) params["token"] = auth.token
        params.putAll(extraParams)
        params["signature"] = kugouAndroidSignature(params, "", auth.salt)
        val url = Uri.parse(endpoint).buildUpon().apply {
            params.forEach { (k, v) -> appendQueryParameter(k, v) }
        }.build().toString()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", KUGOU_UA)
            .header("dfid", auth.dfid)
            .header("mid", auth.mid)
            .header("clienttime", now)
            .apply {
                kugouRequestCookie(auth.cookieHeader).takeIf(String::isNotBlank)?.let { header("Cookie", it) }
            }
            .build()
        return client.newCall(req).readCancellable { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful || raw.isBlank()) {
                error("酷狗场景接口返回 ${resp.code}")
            }
            json.parseToJsonElement(raw) as? JsonObject ?: JsonObject(emptyMap())
        }
    }

    private fun buildQqComm(cookie: String?): JsonObject {
        val map = parseCookiePairs(cookie.orEmpty())
        val uin = listOf("musicid", "str_musicid", "uin", "qqmusic_uin", "wxuin", "userid", "p_uin", "luin")
            .firstNotNullOfOrNull { normalizeQqNumericUin(map[it]) }
            ?: "0"
        val authst = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "strMusicKey")
            .firstNotNullOfOrNull { map[it]?.takeIf(String::isNotBlank) }
        return buildJsonObject {
            put("cv", 4747474)
            put("ct", 24)
            put("format", "json")
            put("inCharset", "utf-8")
            put("outCharset", "utf-8")
            put("notice", 0)
            put("platform", "yqq.json")
            put("needNewCode", 1)
            put("uin", uin)
            if (!authst.isNullOrBlank()) put("authst", authst)
        }
    }

    private suspend fun postQqMusicu(payload: JsonObject, cookie: String?): JsonObject {
        val req = Request.Builder()
            .url(QQ_MUSICU_URL)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Referer", "https://y.qq.com/")
            .header("Origin", "https://y.qq.com")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .apply {
                cookie?.let(::qqRequestCookie)?.takeIf(String::isNotBlank)?.let { header("Cookie", it) }
            }
            .build()
        return client.newCall(req).readCancellable { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful || raw.isBlank()) {
                error("QQ 音乐接口返回 ${resp.code}")
            }
            json.parseToJsonElement(raw) as? JsonObject ?: JsonObject(emptyMap())
        }
    }
}

// =============================================================================
// Pure, Unit-Testable Parsers for Kugou / QQ / Bodian Discovery
// =============================================================================

private fun parseCookiePairs(cookie: String): Map<String, String> {
    if (cookie.isBlank()) return emptyMap()
    val out = linkedMapOf<String, String>()
    cookie.split(';').forEach { part ->
        val idx = part.indexOf('=')
        if (idx > 0) {
            val k = part.substring(0, idx).trim()
            val v = part.substring(idx + 1).trim()
            if (k.isNotEmpty() && v.isNotEmpty()) out[k] = v
        }
    }
    return out
}

private fun md5Hex(input: String): String = utilMd5Hex(input)

private fun filterDistinctSongs(songs: List<Song>, excludeKeys: Set<String>): List<Song> {
    val seen = HashSet<String>(excludeKeys)
    val result = mutableListOf<Song>()
    for (song in songs) {
        if (seen.add(song.stableKey)) result += song
    }
    return if (result.isNotEmpty() || excludeKeys.isNotEmpty()) result else songs.distinctBy(Song::stableKey)
}

internal fun parseKugouRecommendedPlaylists(root: JsonObject): List<NeteaseRecommendedPlaylist> {
    val data = root["data"] as? JsonObject ?: root
    val rows = (data["special_list"] as? JsonArray)
        ?: (data["list"] as? JsonArray)
        ?: (data["info"] as? JsonArray)
        ?: return emptyList()
    return rows.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val id = obj.kgLong("specialid", "special_id", "id") ?: return@mapNotNull null
        val name = obj.kgStr("specialname", "name", "title").orEmpty().trim()
        if (name.isBlank()) return@mapNotNull null
        val cover = obj.kgStr("flexible_cover", "imgurl", "img", "pic", "cover")
            ?.replace("{size}", "400")
            ?.replace("http://", "https://")
            .orEmpty()
        val playCount = obj.kgLong("playcount", "play_count", "collectcount") ?: 0L
        val trackCount = obj.kgLong("songcount", "song_count", "count")?.toInt() ?: 0
        val creator = obj.kgStr("nickname", "username", "author").orEmpty()
        val tag = obj.kgStr("tag", "intro", "recommend_reason").orEmpty().ifBlank { "酷狗推荐" }
        NeteaseRecommendedPlaylist(
            id = id,
            name = name,
            coverUrl = cover,
            playCount = playCount,
            trackCount = trackCount,
            creatorName = creator,
            copywriter = tag,
        )
    }
}

internal fun parseKugouSceneConfig(root: JsonObject): List<KugouBrushScene> {
    val data = root["data"] as? JsonObject ?: root
    val rows = (data["scenes"] as? JsonArray)
        ?: (data["list"] as? JsonArray)
        ?: return emptyList()
    return rows.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val name = obj.kgStr("scene_name", "name", "title")?.trim().orEmpty()
        if (name.isBlank()) return@mapNotNull null
        val sceneId = obj.kgStr("scene_id", "id") ?: name
        val tagId = obj.kgLong("tagid", "tag_id")?.takeIf { it > 0L }
        KugouBrushScene(id = "live_$sceneId", name = name, tagId = tagId, searchKeyword = name)
    }
}

internal fun parseKugouDiscoverySongs(root: JsonObject): List<Song> {
    val data = root["data"] as? JsonObject ?: root
    val rows = (data["song_list"] as? JsonArray)
        ?: (data["list"] as? JsonArray)
        ?: (data["info"] as? JsonArray)
        ?: return emptyList()
    return rows.mapNotNull { el ->
        val item = el as? JsonObject ?: return@mapNotNull null
        val audioInfo = item["audio_info"] as? JsonObject
        val base = item["base"] as? JsonObject
        val hash128 = item.kgStr("hash_128", "hash") ?: audioInfo?.kgStr("hash_128", "hash")
        val hash320 = item.kgStr("hash_320", "320hash") ?: audioInfo?.kgStr("hash_320")
        val hashFlac = item.kgStr("hash_flac", "sqhash") ?: audioInfo?.kgStr("hash_flac")
        val hashHigh = item.kgStr("hash_high") ?: audioInfo?.kgStr("hash_high")
        val hash = hash128 ?: hash320 ?: hashFlac ?: hashHigh ?: return@mapNotNull null
        val rawName = item.kgStr("songname", "song_name", "audio_name", "name", "filename")
            ?: base?.kgStr("audio_name", "songname")
            ?: ""
        var title = item.kgStr("songname", "song_name").orEmpty()
        var artist = item.kgStr("author_name", "singername", "singer_name").orEmpty()
        if (artist.isBlank()) {
            val authors = (item["authors"] as? JsonArray) ?: (item["singerinfo"] as? JsonArray)
            artist = authors.orEmpty().mapNotNull { a ->
                (a as? JsonObject)?.kgStr("author_name", "name")
            }.joinToString(" / ")
        }
        if (title.isBlank()) {
            val split = rawName.split(" - ", limit = 2)
            if (split.size == 2) {
                if (artist.isBlank()) artist = split[0].trim()
                title = split[1].trim()
            } else {
                title = rawName.trim()
            }
        }
        if (title.isBlank()) return@mapNotNull null
        val albumInfo = item["album_info"] as? JsonObject ?: item["albuminfo"] as? JsonObject
        val album = item.kgStr("album_name", "remark") ?: albumInfo?.kgStr("album_name", "name").orEmpty()
        val albumId = item.kgStr("album_id") ?: albumInfo?.kgStr("album_id", "id")
        val albumAudioId = item.kgStr("album_audio_id", "mixsongid")
            ?: base?.kgStr("album_audio_id")
        val cover = (item.kgStr("sizable_cover", "union_cover", "cover", "img", "trans_param_cover")
            ?: (item["trans_param"] as? JsonObject)?.kgStr("union_cover")
            ?: albumInfo?.kgStr("sizable_cover", "cover"))
            ?.replace("{size}", "500")
            ?.replace("http://", "https://")
        val rawDuration = item.kgLong("timelength", "duration")
            ?: audioInfo?.kgLong("duration", "timelength")
            ?: 0L
        val durationMs = if (rawDuration in 1L..3600L) rawDuration * 1000L else rawDuration.coerceAtLeast(0L)
        val refs = runCatching { parseKugouCatalogReferences(item) }.getOrNull()
        val platformData = linkedMapOf(
            "hash" to hash,
        ).apply {
            hash128?.let { put("file_hash", it) }
            albumId?.takeIf(String::isNotBlank)?.let { put("album_id", it) }
            albumAudioId?.takeIf(String::isNotBlank)?.let { put("album_audio_id", it) }
            hash320?.let { put("hash_320", it); put("hq_hash", it) }
            hashFlac?.let { put("hash_flac", it); put("sq_hash", it) }
            hashHigh?.let { put("hash_high", it); put("res_hash", it) }
            if (refs?.artistsComplete == true) put("catalog_artists_complete", "true")
        }
        Song(
            id = com.songguomusic.app.util.stableSha256Id("KUGOU:${hash.lowercase()}"),
            title = title,
            artist = artist.ifBlank { "未知歌手" },
            album = album,
            albumId = 0L,
            durationMs = durationMs,
            path = null,
            dateAddedSec = 0L,
            track = 0,
            source = MusicSource.KUGOU,
            remoteId = hash,
            remoteArtworkUrl = cover,
            platformData = platformData,
            catalogArtists = refs?.artists.orEmpty(),
            catalogAlbum = refs?.album,
        )
    }
}

internal fun parseQqRecommendedPlaylists(root: JsonObject): List<NeteaseRecommendedPlaylist> {
    val out = mutableListOf<NeteaseRecommendedPlaylist>()
    val seen = HashSet<Long>()

    fun addRow(
        id: Long?,
        name: String?,
        cover: String?,
        playCount: Long,
        trackCount: Int,
        creator: String,
    ) {
        if (id == null || id <= 0L || name.isNullOrBlank() || !seen.add(id)) return
        out += NeteaseRecommendedPlaylist(
            id = id,
            name = name.trim(),
            coverUrl = qqHttpsUrl(cover.orEmpty()).orEmpty(),
            playCount = playCount.coerceAtLeast(0L),
            trackCount = trackCount.coerceAtLeast(0),
            creatorName = creator.trim(),
            copywriter = "QQ音乐推荐",
        )
    }

    val hotRows = root.qqObj("recomPlaylist")?.qqObj("data")?.qqArray("v_hot").orEmpty()
    for (el in hotRows) {
        val obj = el as? JsonObject ?: continue
        addRow(
            id = obj.qqText("content_id")?.toLongOrNull(),
            name = obj.qqText("title"),
            cover = obj.qqText("cover"),
            playCount = obj.qqText("listen_num")?.toLongOrNull() ?: 0L,
            trackCount = 0,
            creator = obj.qqText("username").orEmpty(),
        )
    }

    val plazaRows = root.qqObj("playlist")?.qqObj("data")?.qqArray("v_playlist").orEmpty()
    for (el in plazaRows) {
        val obj = el as? JsonObject ?: continue
        val creator = obj.qqObj("creator_info")?.qqText("nick").orEmpty()
        addRow(
            id = obj.qqText("tid")?.toLongOrNull(),
            name = obj.qqText("title"),
            cover = obj.qqText("cover_url_medium") ?: obj.qqText("cover_url_small") ?: obj.qqText("cover_url_big"),
            playCount = obj.qqText("access_num")?.toLongOrNull() ?: 0L,
            trackCount = obj.qqText("song_ids")?.split(',')?.count { it.isNotBlank() } ?: 0,
            creator = creator,
        )
    }
    return out
}

internal fun parseQqRadioTracks(root: JsonObject): List<Song> {
    val data = root.qqObj("songlist")?.qqObj("data")
        ?: root.qqObj("req_0")?.qqObj("data")
        ?: return emptyList()
    val rows = data.qqArray("track_list") ?: data.qqArray("tracks") ?: return emptyList()
    return rows.mapNotNull { el ->
        (el as? JsonObject)?.let(::parseQqCatalogSong)
    }
}

internal fun parseQqRecommendedPlaylistTracks(root: JsonObject): List<Song> {
    val musicuRows = root.qqObj("req_0")?.qqObj("data")?.qqArray("songlist")
    if (!musicuRows.isNullOrEmpty()) {
        val parsed = musicuRows.mapNotNull { el -> (el as? JsonObject)?.let(::parseQqCatalogSong) }
        if (parsed.isNotEmpty()) return parsed
    }
    val cdEntry = root.qqArray("cdlist")?.firstOrNull() as? JsonObject
    val cgiRows = cdEntry?.qqArray("songlist")
    if (!cgiRows.isNullOrEmpty()) {
        return cgiRows.mapNotNull { el -> (el as? JsonObject)?.let(::parseQqCatalogSong) }
    }
    return emptyList()
}

internal fun parseBodianDiscoverySongs(data: JsonObject): List<Song> {
    val direct = data.bodianArray("musicList", "list", "songs").mapNotNull(::parseBodianSong)
    if (direct.isNotEmpty()) return direct
    val groups = data.bodianArray("songList")
    val nested = mutableListOf<Song>()
    for (group in groups) {
        nested += group.bodianArray("musicList", "list").mapNotNull(::parseBodianSong)
    }
    if (nested.isNotEmpty()) return nested
    return parseBodianDailySongsPayload(data)
}

private fun JsonObject.kgStr(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }

private fun JsonObject.kgLong(vararg keys: String): Long? =
    keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull() }
