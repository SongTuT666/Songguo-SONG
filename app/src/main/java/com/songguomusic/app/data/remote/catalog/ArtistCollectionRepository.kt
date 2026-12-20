package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.supportsArtistCatalog
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Real platform artist follow/collection state across all built-in online sources. */
@Singleton
class ArtistCollectionRepository @Inject constructor(
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
) {
    private val engine = CatalogCollectionEngine<CatalogArtist>(
        netease = netease,
        platforms = platforms,
        messages = CatalogCollectionMessages(
            readTimeout = "读取平台歌手关注状态超时，请重新读取；不会按未关注处理",
            paginationAnomaly = "歌手目录较大或分页异常，暂时无法确认关注状态",
            incompleteIdentity = "平台返回的歌手目录身份不完整",
            paginationStuck = "歌手目录分页未前进，暂时无法确认关注状态",
            readFailed = "未能确认平台歌手关注状态，请重新读取；不会按未关注处理",
            uncertainRetry = "上次结果未确认，请先重新读取关注状态",
            writeUnconfirmed = "平台未明确确认歌手关注结果，请先重新读取状态后再操作",
            writeFailed = "无法执行歌手关注操作，请重新读取状态",
            writeTimeout = "平台歌手关注操作超时，结果未确认，请先重新读取状态",
            missingReference = "缺少真实平台歌手或账号标识",
        ),
        sourceOf = CatalogArtist::source,
        idOf = CatalogArtist::id,
        isValidReference = CatalogArtist::isValidCatalogReference,
        supportsCatalog = MusicSource::supportsArtistCatalog,
        aliasesOf = { artist, owner -> setOf("${artist.source.name}:$owner:${artist.id}") },
        directCheck = { target, owner -> platforms.isArtistCollectedDirectly(target, owner) },
        loadPage = { source, offset, owner ->
            val page = if (source == MusicSource.NETEASE) {
                netease.loadCollectionPage(artists = true, offset = offset, expectedOwner = owner)
            } else {
                platforms.loadCollectionPage(source, artists = true, offset = offset, expectedOwner = owner)
            }
            page.artists to page.nextOffset
        },
        applyWrite = { target, desired, owner ->
            when (target.source) {
                MusicSource.NETEASE -> {
                    val id = target.id.toLongOrNull()?.takeIf { it > 0L } ?: error("网易云歌手标识无效")
                    netease.setArtistCollected(id, desired, owner)
                }
                MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN ->
                    platforms.setArtistCollected(target, desired, owner)
                else -> error("该音源暂不支持关注歌手")
            }
        },
    )

    val revision: StateFlow<Long> = engine.revision

    fun owner(source: MusicSource): Flow<String?> = engine.owner(source)

    suspend fun isCollected(artist: CatalogArtist, expectedOwner: String): Boolean =
        engine.isCollected(artist, expectedOwner)

    suspend fun setCollected(artist: CatalogArtist, desired: Boolean, expectedOwner: String) =
        engine.setCollected(artist, desired, expectedOwner)
}
