package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.catalog.qqPayPlayFlag
import com.songguomusic.app.data.remote.catalog.qqWrapperMatchesTrack
import com.songguomusic.app.data.model.readQqSongIdentifiers
import com.songguomusic.app.data.cache.favoriteIdentityKey
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.remote.catalog.parseKugouCatalogReferences
import com.songguomusic.app.data.remote.catalog.validCatalogId
import com.songguomusic.app.data.remote.catalog.CatalogLoadException

import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.cache.PlaylistCatalogDiskCache
import com.songguomusic.app.data.cache.MetadataReadCoordinator
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.cache.MetadataSnapshotFiles
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.cache.PlaylistSongMemoryCache
import com.songguomusic.app.data.cache.PlaylistSongDiskCache
import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.cache.FavoriteSnapshotStore
import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.util.KeyedRequestLanes
import com.songguomusic.app.util.md5Hex as utilMd5Hex
import com.songguomusic.app.util.stableMd5LongId
import kotlinx.coroutines.flow.flowOn
import com.songguomusic.app.util.RecentAccessIndex
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.songguomusic.app.data.remote.PlatformAccountRepository.CachedKugouEnrichment
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.FORM_TEXT
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.JSON
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_ANDROID_UA
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_CLOUD_PREFIX
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_DELETE_RANDOM
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_PC_UA
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.PLAYLIST_CACHE_MS
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.PLAYLIST_SONG_CACHE_MS
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QISHUI_PC_USER_AGENT
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QQ_AUTH_EXPIRED_CODES
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QQ_PC_UA
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QQ_REFRESH_ENDPOINTS
import com.songguomusic.app.data.remote.PlatformAccountRepository.Keys
import com.songguomusic.app.data.remote.PlatformAccountRepository.MetadataOwner
import com.songguomusic.app.data.remote.PlatformAccountRepository.PlaylistReadKey
import com.songguomusic.app.data.remote.PlatformAccountRepository.QishuiLogin

private val QISHUI_DEVICE_ID_REGEX = Regex("^\\d{16}$")
private val QISHUI_INSTALL_ID_REGEX = Regex("^\\d{15}$")

internal fun isQishuiAuthExpiredError(error: Throwable): Boolean = when (error) {
    is MetadataResponseException -> error.statusCode == 401
    is QishuiBusinessRejection -> error.statusCode in setOf(401L, 100001L, 100002L) ||
        error.message.orEmpty().contains("授权失效")
    else -> false
}

internal suspend fun PlatformAccountRepository.captureQishuiLogin(): QishuiLogin? = qishuiLoginLock.withLock {
    val prefs = context.platformAccountStore.data.first()
    val encrypted = prefs[Keys.QISHUI] ?: return@withLock null
    val active = qishuiSession(prefs)?.takeIf { it.loggedIn } ?: return@withLock null
    decryptCookie(prefs, MusicSource.QISHUI).takeIf(String::isNotBlank)?.let { QishuiLogin(encrypted, it, active) }
}

internal fun PlatformAccountRepository.currentQishuiSession(prefs: Preferences, login: QishuiLogin): PlatformSession {
    if (prefs[Keys.QISHUI] != login.encrypted) throw CancellationException("汽水账号已切换")
    return qishuiSession(prefs)?.takeIf { it.loggedIn && login.session.acceptsQishuiIdentity(it.credentialGeneration, it.userId) }
        ?: throw CancellationException("汽水账号已切换")
}

internal suspend fun PlatformAccountRepository.requireQishuiLogin(login: QishuiLogin): PlatformSession {
    currentCoroutineContext().ensureActive()
    return currentQishuiSession(context.platformAccountStore.data.first(), login)
}

internal suspend fun PlatformAccountRepository.identifyQishuiLogin(login: QishuiLogin, force: Boolean = false): QishuiLogin =
    qishuiProfileLanes.withLock(login.session.credentialGeneration) {
        val current = requireQishuiLogin(login)
        if (current.qishuiDirectoryIdVerified && current.userId.isNotBlank() &&
            (!force || (!login.session.qishuiDirectoryIdVerified && current.vipKnown))
        ) {
            return@withLock QishuiLogin(login.encrypted, login.cookie, current)
        }
        val response = qishuiGet("/luna/pc/me", mapOf("aid" to "386088"), login.cookie)
        val baseProfile = parseQishuiProfile(response, login.session.credentialGeneration)
        val commerceVip = fetchQishuiCommerceVip(login)
        val profile = if (commerceVip != null) baseProfile.copy(vipType = commerceVip) else baseProfile
        qishuiLoginLock.withLock {
            context.platformAccountStore.edit { prefs ->
                val merged = profile.applyTo(currentQishuiSession(prefs, login))
                    ?: error("汽水账号资料与当前登录不一致，请重新登录")
                val complete = profile.copy(nickname = merged.nickname, avatarUrl = merged.avatarUrl,
                    vipType = merged.vipType.takeIf { merged.vipKnown })
                prefs[Keys.QISHUI_PROFILE] = encryptPlatformSecret(json.encodeToString(complete))
            }
        }
        QishuiLogin(login.encrypted, login.cookie, requireQishuiLogin(login))
    }

internal suspend fun PlatformAccountRepository.fetchQishuiCommerceVip(login: QishuiLogin): Int? = try {
    requireQishuiLogin(login)
    val body = buildJsonObject {
        put("includes", buildJsonArray { add(JsonPrimitive("membership")) })
    }.toString()
    val request = qishuiPostRequest("/luna/pc/commerce/v2/commerce_info", body, login.cookie)
    val root = albumCollectionWriteClient.newCall(request).readCancellable({ qishuiResponse(it) })
    parseQishuiCommerceVip(root)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

internal suspend fun PlatformAccountRepository.identifiedQishuiLibraryLogin(): QishuiLogin {
    val login = captureQishuiLogin() ?: error("请先登录汽水音乐")
    return try {
        identifyQishuiLogin(login)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        reportQishuiProfileFailure(login, error)
        throw error
    }
}

internal suspend fun PlatformAccountRepository.reportQishuiProfileFailure(login: QishuiLogin, error: Exception) {
    requireQishuiLogin(login)
    val owner = metadataOwner(MusicSource.QISHUI)
    if (owner.credentialHash != login.session.credentialGeneration || owner.accountId != login.session.userId) return
    val message = "汽水账号资料读取失败，${error.message ?: "请刷新重试"}"
    commitMetadata(owner, {
        val directory = retainedCatalog(owner)
        publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = directory?.updatedAtMs, isCached = directory != null, errorMessage = message))
        val collection = qishuiCollectionFor(owner)
        qishuiCollectionState.value = collection.copy(confirmedKinds = emptySet(), sectionWarnings = emptyMap(),
            refresh = collection.refresh.copy(isRefreshing = false, isCached = collection.refresh.updatedAtMs != null, errorMessage = message))
    })
}

/** Account replacement and all Qishui ledger/disk transitions use this same lock order. */
internal suspend fun <T> PlatformAccountRepository.withQishuiFavorites(login: QishuiLogin, block: suspend (FavoriteStateLedger) -> T): T =
    qishuiLoginLock.withLock {
        val source = MusicSource.QISHUI
        val account = requireQishuiLogin(login).userId
        check(account.isNotBlank() && account == login.session.userId) { "汽水账号资料尚未确认" }
        favoriteStateLock.withLock {
            val state = favoriteStates.getOrPut(source) { FavoriteStateLedger() }
            if (state.bind(account)) favoriteRestored.remove(source)
            if (source !in favoriteRestored) {
                // Older app versions could persist complete coverage from a mixed entity collection.
                state.restore(favoriteSnapshotStore.read(source, account)?.copy(complete = false))
                favoriteRestored.add(source)
                publishFavoriteState(source, state)
            }
            block(state)
        }
    }

internal suspend fun PlatformAccountRepository.qishuiFavorite(
    song: Song, action: QishuiFavoriteAction, expectedOwner: String? = null, expectedCredentialGeneration: String? = null,
    displayedLiked: Boolean? = null,
): Boolean = withContext(Dispatchers.IO) {
    val id = song.remoteId?.takeIf(::validQishuiId) ?: error("缺少汽水歌曲 ID")
    val captured = captureQishuiLogin() ?: throw QishuiBusinessRejection.loginRequired()
    if (expectedCredentialGeneration != null && expectedCredentialGeneration != captured.session.credentialGeneration) {
        throw CancellationException("汽水账号已切换")
    }
    val login = readQishuiHeartState { identifyQishuiLogin(captured) }
    if (expectedOwner != null && expectedOwner != login.session.userId) throw CancellationException("汽水账号已切换")
    val key = song.platformKey()
    // Reserve this UI tap before the account-wide lane: a different track may be waiting for
    // a slow collection read. Account replacement clears the projection under the same locks.
    val tap = if (action == QishuiFavoriteAction.TOGGLE) withQishuiFavorites(login) { state ->
        val intent = QishuiHeartTap(displayedLiked)
        favoriteKnowledge.update { current ->
            val visible = current[MusicSource.QISHUI]?.takeIf { it.accountId == login.session.userId }
                ?: AccountFavoriteSnapshot(login.session.userId, state.confirmed)
            current + (MusicSource.QISHUI to visible.beginTap(key, intent))
        }
        intent
    } else null
    try {
        val checks = QishuiFavoriteChecks(favoriteCheckedAt, login.session.credentialGeneration)
        favoriteWriteLanes.withLock(checks.collectionKey) {
            val checked = withQishuiFavorites(login) { state ->
                state.confirmed?.lookup(key)?.takeIf { checks.isRecent(id) }
            }
            applyQishuiFavorite(action, checked, read = { readQishuiFavorite(login, id, checks) }, tap = tap) { target ->
                if (tap != null && tap.target == null) updateQishuiTap(key, tap, target)
                writeQishuiHeart(login, id, key, target, checks)
            }.also { requireQishuiLogin(login) }
        }
    } finally {
        // No suspension: cancellation, rejection and stale sessions cannot leave a preview behind.
        if (tap != null) updateQishuiTap(key, tap, null)
    }
}

internal fun PlatformAccountRepository.updateQishuiTap(key: String, tap: QishuiHeartTap, target: Boolean?) {
    favoriteKnowledge.update { current ->
        val previous = current[MusicSource.QISHUI] ?: return@update current
        val next = previous.updateTap(key, tap, target)
        if (next === previous) current else current + (MusicSource.QISHUI to next)
    }
}

internal suspend fun PlatformAccountRepository.writeQishuiHeart(
    login: QishuiLogin, id: String, key: String, target: Boolean, checks: QishuiFavoriteChecks,
) {
    val owner = qishuiMetadataOwner(login)
    restoreQishuiLibraryCollection(owner)
    val change = withQishuiFavorites(login) { state ->
        state.beginMutation(key, target, showPending = false)
    }
    var verified: QishuiFavoriteCollection? = null
    try {
        val detail = qishuiSetLiked(login, id, target)
        requireMetadataOwner(owner)
        val updated = qishuiCollectionFor(owner).withVerifiedHeartDetail(detail, System.currentTimeMillis())
        if (!commitMetadata(owner, {
                qishuiCollectionState.value = updated
                playlistSongsCache.update { it - "${owner.source.name}:$QISHUI_LIKED_VIEW_ID" }
            })) throw CancellationException("汽水账号已切换")
        verified = detail.qishuiFavoriteObservation()
        qishuiCollectionFiles.write(owner.source.name, owner.accountId, "mixed", QishuiLibraryCollection(
            updated.rows, updated.refresh.errorMessage, updated.confirmedKinds, updated.sectionWarnings),
            QishuiLibraryCollection.serializer(), checkNotNull(updated.refresh.updatedAtMs),
            commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
    } finally {
        withContext(NonCancellable) {
            withQishuiFavorites(login) { state ->
                val confirmed = verified != null
                val now = System.currentTimeMillis()
                if (!state.finishMutation(change, confirmed, now)) throw CancellationException("汽水账号已切换")
                verified?.let { observed ->
                    val read = state.beginRead()
                    try {
                        if (observed.accept(state, read, now)) checks.recordRead(observed)
                    } finally {
                        state.endRead(read)
                    }
                }
                checks.finishWrite(id, confirmed)
                publishFavoriteState(MusicSource.QISHUI, state)
                if (confirmed) {
                    persistFavoriteState(MusicSource.QISHUI, state)
                    dailyHearts.recordConfirmed(MusicSource.QISHUI.name, login.session.userId, key, target)
                }
            }
        }
    }
}

internal suspend fun PlatformAccountRepository.readQishuiFavorite(login: QishuiLogin, id: String, checks: QishuiFavoriteChecks): Boolean? =
    withFavoriteRead(MusicSource.QISHUI) { lease ->
        val result = try {
            qishuiLikedDetail(login).qishuiFavoriteObservation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            withQishuiFavorites(login) { checks.recordRead(null) }
            throw error
        }
        val observed = result.liked(id)
        withQishuiFavorites(login) { state ->
            if (lease == null || !state.isCurrent(lease)) throw CancellationException("汽水账号已切换")
            if (result.accept(state, lease, System.currentTimeMillis())) {
                checks.recordRead(result)
                publishFavoriteState(MusicSource.QISHUI, state)
                persistFavoriteState(MusicSource.QISHUI, state)
            }
            observed
        }
    }

internal suspend fun PlatformAccountRepository.qishuiLibraryPage(login: QishuiLogin, path: String, query: Map<String, String>,
    itemTypes: List<String> = emptyList()): JsonObject {
    requireQishuiLogin(login)
    return qishuiGet(path, query, login.cookie, itemTypes).also { requireQishuiLogin(login) }
}

/**
 * Reads Qishui's mixed collection list; falls back to the non-PC `/luna/me/collection/mixed`
 * endpoint when `/luna/pc/me/collection/mixed` returns an empty envelope on page 0.
 */
internal suspend fun PlatformAccountRepository.qishuiMixedCollectionPage(
    login: QishuiLogin,
    cursor: String,
    itemTypes: List<String>,
): JsonObject {
    val pcRoot = qishuiLibraryPage(
        login,
        "/luna/pc/me/collection/mixed",
        mapOf("aid" to "386088", "cursor" to cursor, "count" to "50"),
        itemTypes,
    )
    val pcData = (pcRoot["data"] as? JsonObject) ?: pcRoot
    val pcItems = pcData["mixed_collections"] as? JsonArray
    if (cursor.isNotEmpty() || (pcItems != null && pcItems.isNotEmpty())) return pcRoot
    return readAttemptOrNull {
        qishuiLibraryPage(
            login,
            "/luna/me/collection/mixed",
            mapOf(
                "aid" to "386088",
                "app_name" to "luna_pc",
                "version_name" to "3.7.0",
                "version_code" to "30070000",
                "cursor" to cursor,
                "count" to "50",
            ),
            itemTypes,
        )
    } ?: pcRoot
}

internal fun PlatformAccountRepository.qishuiPlaylistReader(login: QishuiLogin) = QishuiAccountPlaylists(login.session.userId, login.session.credentialGeneration) { path, query ->
    qishuiLibraryPage(login, path, query)
}

internal suspend fun PlatformAccountRepository.qishuiLikedDetail(login: QishuiLogin): PlatformPlaylist {
    val owner = qishuiMetadataOwner(login)
    val cached = retainedCatalog(owner)?.takeIf { it.isFresh() }?.value.orEmpty()
    val directoryStatus = catalogRefresh.value[owner.source]?.takeIf { it.owner == owner }?.state
    val prior = cached.confirmedQishuiHeartPlaylist(owner.accountId)?.takeIf {
        directoryStatus?.errorMessage == null && it.belongsToQishuiLibrary(owner.accountId, owner.credentialHash)
    }
    val liked = prior ?: qishuiLikedPlaylist(loadPlaylists(owner.source, forceRefresh = true, allowStaleOnFailure = false), owner.accountId)
    // Only songs observed by this network read may establish current heart membership.
    return qishuiPlaylistReader(login).detail(liked.copy(qishuiTracks = null))
}

internal suspend fun PlatformAccountRepository.qishuiMetadataOwner(login: QishuiLogin): MetadataOwner {
    val owner = metadataOwner(MusicSource.QISHUI)
    if (owner.accountId != login.session.userId || owner.credentialHash != login.session.credentialGeneration) {
        throw CancellationException("汽水账号已切换")
    }
    return owner
}

internal fun PlatformAccountRepository.qishuiCollectionFor(owner: MetadataOwner): QishuiLibraryCollectionState = qishuiCollectionState.value.takeIf {
    it.accountId == owner.accountId && it.generation == owner.credentialHash
} ?: QishuiLibraryCollectionState(owner.accountId, owner.credentialHash)

internal suspend fun PlatformAccountRepository.restoreQishuiLibraryCollectionImpl() {
    val login = captureQishuiLogin()?.takeIf { validQishuiId(it.session.userId) } ?: return
    restoreQishuiLibraryCollection(qishuiMetadataOwner(login))
}

internal suspend fun PlatformAccountRepository.restoreQishuiLibraryCollection(owner: MetadataOwner) {
    if (qishuiCollectionFor(owner).refresh.updatedAtMs != null) return
    val disk = qishuiCollectionFiles.read(owner.source.name, owner.accountId, "mixed", QishuiLibraryCollection.serializer(),
        decodeValueDirectly = true) ?: return
    if (disk.value.rows.any { row -> row.source != owner.source || row.platformData[QISHUI_DIRECTORY_OWNER] != owner.accountId ||
            !validQishuiId(row.id) || row.name.isBlank() || row.trackCount < -1 || row.qishuiTracks.orEmpty().any {
                it.source != owner.source || it.remoteId?.let(::validQishuiId) != true
            } }) return
    requireMetadataOwner(owner)
    val rows = disk.value.rows.map { it.bindQishuiDirectory(owner.credentialHash, owner.accountId) }
    commitMetadata(owner, {
        val current = qishuiCollectionFor(owner)
        if (current.refresh.updatedAtMs == null) qishuiCollectionState.value = current.copy(rows = rows,
            sectionWarnings = if (current.refresh.errorMessage == null) disk.value.sectionWarnings else current.sectionWarnings,
            refresh = current.refresh.copy(updatedAtMs = disk.updatedAtMs, isCached = true, errorMessage = current.refresh.errorMessage ?: disk.value.warning))
    })
}

internal suspend fun PlatformAccountRepository.loadQishuiLibraryCollectionImpl(forceRefresh: Boolean): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
    val login = identifiedQishuiLibraryLogin()
    val owner = qishuiMetadataOwner(login)
    restoreQishuiLibraryCollection(owner)
    val cached = qishuiCollectionFor(owner)
    if (!forceRefresh && !cached.refresh.isCached && cached.refresh.errorMessage == null &&
        cached.refresh.updatedAtMs?.let { MetadataSnapshot(Unit, it).isFresh() } == true) {
        requireMetadataOwner(owner)
        return@withContext cached.rows
    }
    qishuiCollectionReads.read(owner) {
        // Serialize likes detail and mutations for the same account generation.
        val checks = QishuiFavoriteChecks(favoriteCheckedAt, owner.credentialHash)
        favoriteWriteLanes.withLock(checks.collectionKey) {
            requireMetadataOwner(owner)
            val before = qishuiCollectionFor(owner)
            commitMetadata(owner, { qishuiCollectionState.value = before.copy(refresh = before.refresh.copy(isRefreshing = true)) })
            try {
                withQishuiFavorites(login) { }
                val fetched = withFavoriteRead(MusicSource.QISHUI) { lease ->
                    val collection = readQishuiAccountCollections(owner.accountId,
                        loadMixed = { cursor -> qishuiMixedCollectionPage(login, cursor, listOf("album", "playlist")) },
                        loadArtists = { cursor ->
                            qishuiLibraryPage(
                                login,
                                "/luna/me/collection/artist",
                                mapOf(
                                    "aid" to "386088",
                                    "app_name" to "luna_pc",
                                    "version_name" to "3.7.0",
                                    "version_code" to "30070000",
                                    "cursor" to cursor,
                                    "count" to "50",
                                ),
                            )
                        },
                        loadLiked = { qishuiLikedDetail(login) })
                    withQishuiFavorites(login) { state ->
                        if (lease == null || !state.isCurrent(lease)) throw CancellationException("汽水账号已切换")
                        val observations = collection.rows.firstOrNull { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }?.qishuiFavoriteObservation()
                        if (observations == null) checks.recordRead(null)
                        else if (observations.accept(state, lease, System.currentTimeMillis())) {
                            checks.recordRead(observations)
                            publishFavoriteState(owner.source, state)
                            persistFavoriteState(owner.source, state)
                        }
                    }
                    collection
                }
                val now = System.currentTimeMillis()
                val retainedRows = fetched.retainingPartial(before.rows)
                val rows = retainedRows.map { it.bindQishuiDirectory(owner.credentialHash, owner.accountId) }
                val observed = fetched.confirmedKinds.orEmpty().isNotEmpty() || fetched.rows.isNotEmpty()
                val refresh = MetadataRefreshState(updatedAtMs = if (observed) now else before.refresh.updatedAtMs,
                    isCached = fetched.usedPreviousRows(retainedRows), errorMessage = fetched.warning)
                requireMetadataOwner(owner)
                if (!commitMetadata(owner, { qishuiCollectionState.value = before.copy(rows = rows, refresh = refresh,
                    confirmedKinds = fetched.confirmedKinds.orEmpty(), sectionWarnings = fetched.sectionWarnings) })) {
                    throw CancellationException("汽水账号已切换")
                }
                if (observed) {
                    qishuiCollectionFiles.write(owner.source.name, owner.accountId, "mixed", fetched.copy(rows = rows),
                        QishuiLibraryCollection.serializer(), now, commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
                }
                rows
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                requireMetadataOwner(owner)
                commitMetadata(owner, { qishuiCollectionState.value = before.copy(confirmedKinds = emptySet(), sectionWarnings = emptyMap(),
                    refresh = before.refresh.copy(isRefreshing = false, isCached = before.refresh.updatedAtMs != null,
                        errorMessage = "汽水收藏读取失败，${error.message ?: "请刷新重试"}")) })
                throw error
            }
        }
    }.also { requireMetadataOwner(owner) }
}

internal suspend fun PlatformAccountRepository.qishuiPlaylistMetadata(id: String, force: Boolean): PlatformPlaylist {
    val login = identifiedQishuiLibraryLogin()
    val owner = qishuiMetadataOwner(login)
    restoreCachedPlaylists(owner.source)
    restoreQishuiLibraryCollection(owner)
    val item = resolveQishuiLibraryItem(id, owner.accountId, owner.credentialHash,
        retainedCatalog(owner)?.value.orEmpty(), qishuiCollectionFor(owner).rows, force,
        loadDirectory = { loadPlaylists(owner.source, forceRefresh = force, allowStaleOnFailure = false) },
        loadCollection = { loadQishuiLibraryCollection(force) })
    requireMetadataOwner(owner)
    if (item != null) return item
    val fromDirectory = !qishuiMixedView(id) || id == QISHUI_LIKED_VIEW_ID
    val directoryIssue = catalogRefresh.value[owner.source]?.takeIf { fromDirectory && it.owner == owner }?.state?.errorMessage
    (directoryIssue ?: qishuiCollectionFor(owner).issueForItem(id))?.let { error(it) }
    throw QishuiLibraryItemMissing()
}

internal suspend fun PlatformAccountRepository.loadQishuiPlaylistSongs(playlist: PlatformPlaylist, force: Boolean): Pair<PlatformPlaylist, List<Song>> {
    val login = identifiedQishuiLibraryLogin()
    val owner = qishuiMetadataOwner(login)
    if (!playlist.belongsToQishuiLibrary(owner.accountId, owner.credentialHash)) throw CancellationException("汽水账号已切换")
    fun listed() = qishuiLibraryDetail(playlist.id, owner.accountId, owner.credentialHash,
        playlistCache.value[owner.source].orEmpty(), qishuiCollectionFor(owner).rows)
    val row = listed() ?: qishuiPlaylistMetadata(playlist.id, force)
    requireMetadataOwner(owner)
    if (!row.belongsToQishuiLibrary(owner.accountId, owner.credentialHash)) throw CancellationException("汽水账号已切换")
    availableQishuiPlaylistSongs(row, retainedSongs(owner, row.id), force)?.let { return it }
    val cacheKey = "${owner.source.name}:${row.id}"
    return songReads.read(PlaylistReadKey(owner, row.id)) {
        val current = listed() ?: throw QishuiLibraryItemMissing()
        if (current.qishuiNativePlaylistId != row.qishuiNativePlaylistId) throw CancellationException("汽水歌单目录已更新")
        val previous = retainedSongs(owner, row.id)?.takeIf { cached ->
            cached.qishuiDirectoryRow?.let { it.belongsToQishuiLibrary(owner.accountId, owner.credentialHash) &&
                it.qishuiNativePlaylistId == current.qishuiNativePlaylistId } == true
        }
        publishSongRefresh(owner, row.id, MetadataRefreshState(isRefreshing = true, updatedAtMs = previous?.loadedAt, isCached = previous != null))
        try {
            val seed = current.copy(qishuiTracks = previous?.value?.second ?: current.qishuiTracks)
            val detail = qishuiPlaylistReader(login).detail(seed)
            val result = detail to detail.qishuiTracks.orEmpty()
            val now = System.currentTimeMillis()
            requireMetadataOwner(owner)
            val committed = commitMetadata(owner, {
                playlistSongsCache.update { it + (cacheKey to CachedPlatformSongs(now, result, owner.accountId, qishuiDirectoryRow = current)) }
                publishSongRefresh(owner, row.id, MetadataRefreshState(updatedAtMs = now, errorMessage = detail.qishuiTrackListNote))
            }) { listed() == current }
            if (!committed) throw CancellationException("汽水歌单目录已更新")
            result
        } catch (cancelled: CancellationException) {
            commitMetadata(owner, { publishSongRefresh(owner, row.id, MetadataRefreshState(updatedAtMs = previous?.loadedAt, isCached = previous != null)) })
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            publishSongRefresh(owner, row.id, MetadataRefreshState(updatedAtMs = previous?.loadedAt, isCached = previous != null,
                errorMessage = error.message ?: "汽水歌单曲目读取失败"))
            throw error
        }
    }.also { requireMetadataOwner(owner) }
}

internal suspend fun PlatformAccountRepository.qishuiSetLiked(login: QishuiLogin, id: String, liked: Boolean): PlatformPlaylist {
    val path = if (liked) "/luna/pc/me/collection/media" else "/luna/pc/me/collection/media/delete"
    val bodyText = buildJsonObject {
        put("media", buildJsonArray { add(buildJsonObject { put("type", "track"); put("id", id) }) })
        if (liked) put("scene", "")
    }.toString()
    val request = qishuiPostRequest(path, bodyText, login.cookie)
    requireQishuiLogin(login)
    return confirmQishuiFavoriteWrite(id, liked, write = {
        albumCollectionWriteClient.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> runCatching { json.parseToJsonElement(response.body?.string().orEmpty()) as? JsonObject }.getOrNull()
                response.code in 400..499 && response.code != 408 -> throw QishuiBusinessRejection.httpDenied(response.code)
                else -> null
            }
        }
    }, read = {
        requireQishuiLogin(login)
        qishuiLikedDetail(login)
    })
}

internal fun PlatformAccountRepository.qishuiRequest(path: String, extra: Map<String, String>, cookie: String, itemTypes: List<String> = emptyList()): Request.Builder = try {
    Request.Builder().url(qishuiAccountUrl(path, extra, itemTypes)).header("Cookie", cookie).header("Accept", "application/json")
} catch (_: IllegalArgumentException) {
    error("汽水音乐请求参数无效")
}

internal fun PlatformAccountRepository.qishuiResponse(response: okhttp3.Response): JsonObject {
    if (!response.isSuccessful) {
        val message = when (response.code) {
            401 -> "汽水音乐登录授权失效，请重新登录"
            403 -> "汽水音乐未授权当前会话读取此项"
            429 -> "汽水音乐限制了请求频率，请稍后重试"
            else -> "汽水音乐请求失败"
        }
        throw MetadataResponseException(response.code, "$message（HTTP ${response.code}）")
    }
    val text = response.body?.string().orEmpty()
    check(text.isNotBlank()) { "汽水音乐未返回此项数据（HTTP ${response.code}）" }
    return runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: error("汽水音乐响应格式无效")
}

internal suspend fun PlatformAccountRepository.qishuiGet(path: String, extra: Map<String, String>, cookie: String, itemTypes: List<String> = emptyList()): JsonObject = try {
    val request = qishuiRequest(path, extra, cookie, itemTypes).get().build()
    albumCollectionWriteClient.newCall(request).readCancellable({ qishuiResponse(it) })
} catch (_: java.io.IOException) {
    throw java.io.IOException("汽水音乐连接失败，请稍后重试")
}

internal fun PlatformAccountRepository.qishuiPcClientParams(): Map<String, String> {
    val prefs = context.getSharedPreferences("qishui_passport_web_runtime", Context.MODE_PRIVATE)
    val deviceId = prefs.getString("device_id", null)?.takeIf { QISHUI_DEVICE_ID_REGEX.matches(it) }
        ?: "7412345678901234"
    val installId = prefs.getString("install_id", null)?.takeIf { QISHUI_INSTALL_ID_REGEX.matches(it) }
        ?: "741234567890123"
    return mapOf(
        "ac" to "wifi",
        "aid" to "386088",
        "app_name" to "luna_pc",
        "build_mode" to "master",
        "cdid" to "",
        "channel" to "official",
        "device_id" to deviceId,
        "device_platform" to "windows",
        "device_type" to "Windows",
        "fp" to deviceId,
        "geo_region" to "cn",
        "iid" to installId,
        "network_carrier" to "",
        "os_region" to "cn",
        "os_version" to "Windows 10",
        "region" to "cn",
        "resolution" to "",
        "sim_region" to "",
        "tz_name" to "Asia/Shanghai",
        "version_code" to "30070000",
        "version_name" to "3.7.0",
    )
}

internal fun PlatformAccountRepository.qishuiPostRequest(
    path: String,
    jsonBody: String,
    cookie: String,
    extra: Map<String, String> = emptyMap(),
    localUserHeader: String = "0",
): Request {
    val bytes = jsonBody.toByteArray(Charsets.UTF_8)
    val params = sortedMapOf<String, String>().apply {
        putAll(qishuiPcClientParams())
        putAll(extra)
    }
    val stub = MessageDigest.getInstance("MD5").digest(bytes)
        .joinToString("") { "%02X".format(it.toInt() and 255) }
    return qishuiRequest(path, params, cookie)
        .header("User-Agent", QISHUI_PC_USER_AGENT)
        .header("X-Luna-Background-Type", "foreground")
        .header("X-Luna-Is-Background-Req", "0")
        .header("X-Luna-Is-Local-User", localUserHeader)
        .header("X-SS-STUB", stub)
        .post(albumCollectionOneShotBody(bytes.toRequestBody(JSON)))
        .build()
}

internal suspend fun PlatformAccountRepository.qishuiPost(
    login: QishuiLogin,
    path: String,
    jsonBody: String,
    extra: Map<String, String> = emptyMap(),
    localUserHeader: String = "0",
): JsonObject {
    requireQishuiLogin(login)
    val request = qishuiPostRequest(path, jsonBody, login.cookie, extra, localUserHeader)
    return try {
        albumCollectionWriteClient.newCall(request).readCancellable({ qishuiResponse(it) })
    } catch (_: java.io.IOException) {
        throw java.io.IOException("汽水音乐连接失败，请稍后重试")
    }.also { requireQishuiLogin(login) }
}

internal suspend fun PlatformAccountRepository.invalidateQishuiCollectionAfterWrite(login: QishuiLogin) {
    val owner = qishuiMetadataOwner(login)
    qishuiCollectionReads.invalidate { it.source == MusicSource.QISHUI }
    commitMetadata(owner, {
        val current = qishuiCollectionFor(owner)
        qishuiCollectionState.value = current.copy(
            refresh = current.refresh.copy(isCached = true, updatedAtMs = null),
        )
    })
}

internal suspend fun PlatformAccountRepository.loadQishuiDailySongs(login: QishuiLogin): List<Song> {
    val collected = linkedMapOf<String, Song>()
    val targetSize = 18
    for (batch in 1..3) {
        requireQishuiLogin(login)
        val body = buildJsonObject {
            put("played_media", buildJsonArray {
                collected.values.take(30).forEach { song ->
                    val trackId = song.remoteId ?: return@forEach
                    add(buildJsonObject {
                        put("type", "track")
                        put("media_id", trackId)
                        put("duration", (song.durationMs / 1000L).coerceAtLeast(0L))
                        put("played_mills", -1)
                    })
                }
            })
            put("is_first_request", batch == 1)
            put("is_did_first_request", false)
            put("feed_counts", buildJsonObject { put("mix_session_count", batch) })
        }.toString()
        val songs = try {
            val root = qishuiPost(login, "/luna/pc/feed/song-tab", body)
            parseQishuiFeedTracks(root)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (collected.isNotEmpty()) break
            throw error
        }
        if (songs.isEmpty()) break
        songs.forEach { song ->
            song.remoteId?.let { collected.putIfAbsent(it, song) }
        }
        if (collected.size >= targetSize) break
    }
    check(collected.isNotEmpty()) { "汽水音乐每日推荐暂时为空，请稍后重试" }
    return collected.values.toList()
}

internal suspend fun PlatformAccountRepository.reportQishuiPlayedImpl(song: Song) = withContext(Dispatchers.IO) {
    if (song.source != MusicSource.QISHUI) return@withContext
    val trackId = song.remoteId?.takeIf(::validQishuiId) ?: return@withContext
    val login = captureQishuiLogin() ?: return@withContext
    val body = buildJsonObject {
        put("media", buildJsonArray {
            add(buildJsonObject {
                put("type", "track")
                put("id", trackId)
            })
        })
    }.toString()
    try {
        val request = qishuiPostRequest(
            path = "/luna/pc/me/recently-played-media",
            jsonBody = body,
            cookie = login.cookie,
            localUserHeader = "1",
        )
        albumCollectionWriteClient.newCall(request).execute().use { /* fire-and-forget official play report */ }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        /* Playback remains owned by Media3. */
    }
}

internal suspend fun PlatformAccountRepository.createQishuiAccountPlaylist(
    normalizedName: String,
    expectedOwner: String?,
    onCreated: (PlatformPlaylist) -> Unit,
): List<PlatformPlaylist> {
    require(normalizedName.length <= 30 && normalizedName.none(Char::isISOControl)) {
        "汽水歌单名称最多 30 个字符且不能包含控制字符"
    }
    val login = identifiedQishuiLibraryLogin()
    val owner = qishuiMetadataOwner(login)
    check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已变化，请重新选择" }
    val body = buildJsonObject {
        put("name", normalizedName)
        put("is_private", false)
        put("media", buildJsonArray { })
    }.toString()
    val response = qishuiPost(login, "/luna/pc/me/playlist", body)
    requireQishuiPcWriteSuccess(response, "汽水音乐未确认新建歌单请求，请刷新后重试")
    val createdId = parseQishuiCreatedPlaylistId(response)
        ?: error("汽水音乐未返回新建歌单标识，请刷新确认")
    val optimistic = PlatformPlaylist(
        source = MusicSource.QISHUI,
        id = createdId,
        name = normalizedName,
        trackCount = 0,
        artworkUrl = "",
        writable = true,
        favorite = false,
        platformData = mapOf(
            "qishuiOwnership" to QishuiPlaylistOwnership.OWNED.name,
            QISHUI_DIRECTORY_OWNER to owner.accountId,
            QISHUI_DIRECTORY_GENERATION to owner.credentialHash,
            "qishuiNativePlaylistId" to createdId,
            "qishuiPlaylistType" to "2",
        ),
        owned = true,
        creatorName = login.session.nickname,
    ).bindQishuiDirectory(owner.credentialHash, owner.accountId)
    requireMetadataOwner(owner)
    onCreated(optimistic)
    val refreshed = try {
        loadPlaylists(MusicSource.QISHUI, forceRefresh = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    requireMetadataOwner(owner)
    return playlistLoadLocks.computeIfAbsent(MusicSource.QISHUI) { Mutex() }.withLock {
        requireMetadataOwner(owner)
        val previous = retainedCatalog(owner)
        val base = if (refreshed != null) playlistCache.value[MusicSource.QISHUI].orEmpty() else previous?.value.orEmpty()
        val merged = if (base.any { it.id == optimistic.id }) {
            base
        } else {
            val favoriteIndex = base.indexOfFirst(PlatformPlaylist::favorite)
            if (favoriteIndex >= 0) {
                buildList(base.size + 1) {
                    addAll(base.subList(0, favoriteIndex + 1))
                    add(optimistic)
                    addAll(base.subList(favoriteIndex + 1, base.size))
                }
            } else {
                listOf(optimistic) + base
            }
        }
        val updatedAt = if (refreshed != null) playlistCacheLoadedAt.value[MusicSource.QISHUI] ?: System.currentTimeMillis()
        else previous?.updatedAtMs ?: (System.currentTimeMillis() - PLAYLIST_CACHE_MS)
        synchronized(metadataGuard) {
            if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
            playlistCache.update { it + (MusicSource.QISHUI to merged) }
            playlistCacheLoadedAt.update { it + (MusicSource.QISHUI to updatedAt) }
            val state = catalogRefresh.value[MusicSource.QISHUI]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishCatalogRefresh(owner, state.copy(updatedAtMs = updatedAt, isCached = refreshed == null))
        }
        playlistCatalogDiskCache.writePlatform(
            MusicSource.QISHUI,
            owner.accountId,
            merged,
            updatedAt,
            commit = { replace -> commitMetadata(owner, replace) },
        ) { metadataOwnerIsCurrent(owner) }
        requireMetadataOwner(owner)
        merged
    }
}

internal suspend fun PlatformAccountRepository.updateQishuiAccountPlaylist(
    playlistId: String,
    normalizedName: String,
    description: String?,
    expectedOwner: String?,
): PlatformPlaylist {
    require(normalizedName.length <= 30 && normalizedName.none(Char::isISOControl)) {
        "汽水歌单名称最多 30 个字符且不能包含控制字符"
    }
    val login = identifiedQishuiLibraryLogin()
    val owner = qishuiMetadataOwner(login)
    check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已切换，请重试" }
    val lock = playlistLoadLocks.computeIfAbsent(MusicSource.QISHUI) { Mutex() }
    return lock.withLock {
        requireMetadataOwner(owner)
        val currentList = playlistCache.value[MusicSource.QISHUI].orEmpty()
        val target = currentList.firstOrNull { it.id == playlistId }
            ?: error("未找到该汽水歌单，请刷新后重试")
        check(target.isQishuiOrdinaryWritable()) { "只能编辑自己创建的普通汽水歌单" }
        val nativeId = checkNotNull(target.qishuiNativePlaylistId)
        val cleanDesc = description?.trim()
        val body = buildJsonObject {
            put("playlist_id", nativeId)
            put("name", normalizedName)
            if (cleanDesc != null) put("description", cleanDesc)
        }.toString()
        val response = qishuiPost(login, "/luna/pc/me/playlist/update", body)
        requireQishuiPcWriteSuccess(response, "汽水音乐未确认编辑歌单结果，请刷新确认")
        requireMetadataOwner(owner)
        val updatedAt = System.currentTimeMillis()
        val extraDesc = if (cleanDesc != null) mapOf("description" to cleanDesc) else emptyMap()
        val updatedPlaylist = synchronized(metadataGuard) {
            if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
            val updatedList = playlistCache.value[MusicSource.QISHUI].orEmpty().map { row ->
                if (row.id != playlistId) row
                else row.copy(name = normalizedName, platformData = row.platformData + extraDesc)
            }
            playlistCache.update { it + (MusicSource.QISHUI to updatedList) }
            playlistCacheLoadedAt.update { it + (MusicSource.QISHUI to updatedAt) }
            val cacheKey = "${MusicSource.QISHUI.name}:$playlistId"
            playlistSongsCache.get(cacheKey)?.let { cached ->
                val updatedMeta = cached.value.first.copy(
                    name = normalizedName,
                    platformData = cached.value.first.platformData + extraDesc,
                )
                val updatedDir = cached.qishuiDirectoryRow?.copy(
                    name = normalizedName,
                    platformData = cached.qishuiDirectoryRow.platformData + extraDesc,
                )
                playlistSongsCache.update {
                    it + (cacheKey to cached.copy(value = updatedMeta to cached.value.second, qishuiDirectoryRow = updatedDir))
                }
            }
            updatedList.firstOrNull { it.id == playlistId }
                ?: target.copy(name = normalizedName, platformData = target.platformData + extraDesc)
        }
        playlistCatalogDiskCache.writePlatform(
            MusicSource.QISHUI,
            owner.accountId,
            playlistCache.value[MusicSource.QISHUI].orEmpty(),
            updatedAt,
            commit = { replace -> commitMetadata(owner, replace) },
        ) { metadataOwnerIsCurrent(owner) }
        _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlistId))
        updatedPlaylist
    }
}

internal suspend fun PlatformAccountRepository.setQishuiPlaylistCollected(
    playlistId: String,
    collect: Boolean,
    expectedOwner: String?,
) {
    val login = identifiedQishuiLibraryLogin()
    val owner = qishuiMetadataOwner(login)
    check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已切换，请重试" }
    val nativeId = playlistId.removePrefix("song-library:playlist:").trim()
        .takeIf(::validQishuiId)
        ?: error("汽水歌单编号无效")
    val path = if (collect) "/luna/pc/me/collection/playlist" else "/luna/pc/me/collection/playlist/delete"
    val body = buildJsonObject {
        put("playlist_ids", buildJsonArray { add(JsonPrimitive(nativeId)) })
    }.toString()
    val response = qishuiPost(login, path, body)
    requireQishuiPcWriteSuccess(
        response,
        if (collect) "汽水音乐未确认收藏歌单结果，请刷新确认" else "汽水音乐未确认取消收藏歌单结果，请刷新确认",
    )
    requireMetadataOwner(owner)
    invalidateQishuiCollectionAfterWrite(login)
    catalogReads.invalidate { it.source == MusicSource.QISHUI }
    try {
        loadQishuiLibraryCollection(forceRefresh = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
    try {
        loadPlaylists(MusicSource.QISHUI, forceRefresh = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
    _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlistId))
}

internal suspend fun PlatformAccountRepository.deleteQishuiAccountPlaylist(
    playlistId: String,
    expectedOwner: String?,
): List<PlatformPlaylist> {
    val login = identifiedQishuiLibraryLogin()
    val owner = qishuiMetadataOwner(login)
    check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已切换，请重试" }
    // Re-read authoritative directory before a destructive delete.
    loadPlaylists(MusicSource.QISHUI, forceRefresh = true, allowStaleOnFailure = false)
    requireMetadataOwner(owner)
    val lock = playlistLoadLocks.computeIfAbsent(MusicSource.QISHUI) { Mutex() }
    return lock.withLock {
        requireMetadataOwner(owner)
        val target = playlistCache.value[MusicSource.QISHUI].orEmpty().firstOrNull { it.id == playlistId }
            ?: error("未找到该汽水歌单，请刷新后重试")
        check(target.isQishuiOrdinaryWritable()) { "只能删除自己创建的普通汽水歌单" }
        val nativeId = checkNotNull(target.qishuiNativePlaylistId)
        val body = buildJsonObject {
            put("playlist_ids", buildJsonArray { add(JsonPrimitive(nativeId)) })
        }.toString()
        val response = qishuiPost(login, "/luna/pc/me/playlist/delete", body)
        requireQishuiPcWriteSuccess(response, "汽水音乐未确认删除歌单结果，请刷新确认")
        requireMetadataOwner(owner)
        val updatedAt = System.currentTimeMillis()
        val remaining = synchronized(metadataGuard) {
            if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
            playlistCache.value[MusicSource.QISHUI].orEmpty().filterNot { it.id == playlistId }.also { value ->
                playlistCache.update { it + (MusicSource.QISHUI to value) }
                playlistCacheLoadedAt.update { it + (MusicSource.QISHUI to updatedAt) }
                publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
            }
        }
        invalidatePlaylistSongs(MusicSource.QISHUI, playlistId)
        catalogReads.invalidate { it.source == MusicSource.QISHUI }
        playlistDiskCache.remove(MusicSource.QISHUI, owner.accountId, playlistId)
        playlistCatalogDiskCache.writePlatform(
            MusicSource.QISHUI,
            owner.accountId,
            remaining,
            updatedAt,
            commit = { replace -> commitMetadata(owner, replace) },
        ) { metadataOwnerIsCurrent(owner) }
        requireMetadataOwner(owner)
        remaining
    }
}

internal suspend fun PlatformAccountRepository.mutateQishuiPlaylist(
    playlist: PlatformPlaylist,
    song: Song,
    desired: Boolean,
    expectedOwner: String? = null,
    expectedCredentialGeneration: String? = null,
) {
    check(playlist.source == MusicSource.QISHUI && song.source == MusicSource.QISHUI) { "歌曲来源与目标歌单不一致" }
    val trackId = song.remoteId?.takeIf(::validQishuiId) ?: error("缺少汽水歌曲 ID")
    val captured = captureQishuiLogin() ?: throw QishuiBusinessRejection.loginRequired()
    if (!expectedCredentialGeneration.isNullOrBlank() &&
        captured.session.credentialGeneration != expectedCredentialGeneration
    ) {
        throw CancellationException("汽水账号已切换")
    }
    val login = identifyQishuiLogin(captured)
    val owner = qishuiMetadataOwner(login)
    check(expectedOwner == null || (expectedOwner.isNotBlank() && owner.accountId == expectedOwner)) {
        "音乐账号已切换，请重试"
    }
    if (playlist.favorite) {
        qishuiFavorite(
            song = song,
            action = if (desired) QishuiFavoriteAction.LIKE else QishuiFavoriteAction.UNLIKE,
            expectedOwner = owner.accountId,
            expectedCredentialGeneration = owner.credentialHash,
        )
        _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlist.id))
        return
    }
    check(playlist.isQishuiOrdinaryWritable()) { "该汽水歌单不可编辑" }
    val nativeId = checkNotNull(playlist.qishuiNativePlaylistId)
    val laneKey = "QISHUI:$nativeId"
    playlistSongLanes.withLock(laneKey) {
        requireMetadataOwner(owner)
        val path = if (desired) "/luna/pc/me/playlist/media/append" else "/luna/pc/me/playlist/media/delete"
        val body = buildJsonObject {
            put("playlist_id", nativeId)
            put("media", buildJsonArray {
                add(buildJsonObject {
                    put("id", trackId)
                    put("type", "track")
                })
            })
        }.toString()
        val response = qishuiPost(login, path, body)
        requireQishuiPcWriteSuccess(
            response,
            if (desired) "汽水音乐未确认加入歌单结果，请刷新后重试" else "汽水音乐未确认移出歌单结果，请刷新后重试",
        )
        requireMetadataOwner(owner)
        val cacheKey = "${MusicSource.QISHUI.name}:${playlist.id}"
        songReads.invalidate { it.owner.source == MusicSource.QISHUI && it.playlistId == playlist.id }
        val now = System.currentTimeMillis()
        synchronized(metadataGuard) {
            if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
            val cachedEntry = playlistSongsCache.get(cacheKey)?.takeIf { it.accountId == owner.accountId }
            val currentRow = playlistCache.value[MusicSource.QISHUI].orEmpty().firstOrNull { it.id == playlist.id }
            if (cachedEntry != null) {
                val previousSongs = cachedEntry.value.second
                val nextSongs = if (desired) {
                    if (previousSongs.any { it.matchesPlatformTrack(song) }) previousSongs else listOf(song) + previousSongs
                } else {
                    previousSongs.filterNot { it.matchesPlatformTrack(song) }
                }
                val nextRow = (currentRow ?: cachedEntry.qishuiDirectoryRow ?: playlist).copy(
                    trackCount = nextSongs.size,
                    qishuiTracks = nextSongs,
                )
                val nextDetail = cachedEntry.value.first.copy(
                    trackCount = nextSongs.size,
                    qishuiTracks = nextSongs,
                )
                playlistCache.update { all ->
                    all + (MusicSource.QISHUI to all[MusicSource.QISHUI].orEmpty().map { row ->
                        if (row.id == playlist.id) nextRow else row
                    })
                }
                playlistSongsCache.update {
                    it + (cacheKey to CachedPlatformSongs(now, nextDetail to nextSongs, owner.accountId, qishuiDirectoryRow = nextRow))
                }
                publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = now))
            } else {
                if (currentRow != null && currentRow.trackCount >= 0) {
                    val nextCount = (currentRow.trackCount + if (desired) 1 else -1).coerceAtLeast(0)
                    val nextRow = currentRow.copy(trackCount = nextCount, qishuiTracks = null)
                    playlistCache.update { all ->
                        all + (MusicSource.QISHUI to all[MusicSource.QISHUI].orEmpty().map { row ->
                            if (row.id == playlist.id) nextRow else row
                        })
                    }
                }
                playlistSongsCache.update { it - cacheKey }
            }
        }
        _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlist.id))
    }
}
