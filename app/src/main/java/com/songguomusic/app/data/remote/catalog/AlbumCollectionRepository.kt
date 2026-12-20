package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.supportsAlbumCatalog
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Real platform album collections, separate from song likes and local visit history. */
@Singleton
class AlbumCollectionRepository @Inject constructor(
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val catalog: MusicCatalogRepository,
) {
    private val engine = CatalogCollectionEngine<CatalogAlbum>(
        netease = netease,
        platforms = platforms,
        messages = CatalogCollectionMessages(
            readTimeout = "读取平台专辑收藏状态超时，请重新读取；不会按未收藏处理",
            paginationAnomaly = "专辑目录较大或分页异常，暂时无法确认收藏状态",
            incompleteIdentity = "平台返回的专辑目录身份不完整",
            paginationStuck = "专辑目录分页未前进，暂时无法确认收藏状态",
            readFailed = "未能确认平台专辑收藏状态，请重新读取；不会按未收藏处理",
            uncertainRetry = "上次结果未确认，请先重新读取收藏状态",
            writeUnconfirmed = "平台未明确确认专辑收藏结果，请先重新读取状态后再操作",
            writeFailed = "无法执行专辑收藏操作，请重新读取状态",
            writeTimeout = "平台专辑收藏操作超时，结果未确认，请先重新读取状态",
            missingReference = "缺少真实平台专辑或账号标识",
        ),
        sourceOf = CatalogAlbum::source,
        idOf = CatalogAlbum::id,
        isValidReference = CatalogAlbum::isValidCatalogReference,
        supportsCatalog = MusicSource::supportsAlbumCatalog,
        aliasesOf = ::aliases,
        canonicalize = ::canonical,
        directCheck = { target, owner -> platforms.isAlbumCollectedDirectly(target, owner) },
        loadPage = { source, offset, owner ->
            val page = if (source == MusicSource.NETEASE) {
                netease.loadCollectionPage(artists = false, offset = offset, expectedOwner = owner)
            } else {
                platforms.loadCollectionPage(source, artists = false, offset = offset, expectedOwner = owner)
            }
            page.albums to page.nextOffset
        },
        applyWrite = { target, desired, owner ->
            when (target.source) {
                MusicSource.NETEASE -> netease.setAlbumCollected(target.id.toLong(), desired, owner)
                MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN ->
                    platforms.setAlbumCollected(target, desired, owner)
                else -> error("该音源暂不支持专辑收藏")
            }
        },
    )

    val revision: StateFlow<Long> = engine.revision

    fun owner(source: MusicSource): Flow<String?> = engine.owner(source)

    suspend fun isCollected(album: CatalogAlbum, expectedOwner: String): Boolean =
        engine.isCollected(album, expectedOwner)

    suspend fun setCollected(album: CatalogAlbum, desired: Boolean, expectedOwner: String) =
        engine.setCollected(album, desired, expectedOwner)

    private suspend fun canonical(album: CatalogAlbum, numericRequired: Boolean): CatalogAlbum {
        if (album.source != MusicSource.QQ) return album
        val numeric = album.id.all(Char::isDigit)
        if (!numeric && (!numericRequired || (album.secondaryId?.toLongOrNull() ?: 0L) > 0L)) return album
        val value = catalog.getAlbum(album).album
        check(
            value.source == MusicSource.QQ && value.isValidCatalogReference() &&
                if (numeric) value.secondaryId?.toLongOrNull() == album.id.toLongOrNull() else value.id == album.id,
        ) { "QQ 音乐专辑身份未确认" }
        if (numericRequired) check((value.secondaryId?.toLongOrNull() ?: 0L) > 0L) { "QQ 专辑缺少真实数字标识" }
        return value
    }

    private fun aliases(album: CatalogAlbum, owner: String): Set<String> = buildSet {
        add("${album.source.name}:$owner:${album.id}")
        if (album.source == MusicSource.QQ) album.secondaryId?.toLongOrNull()?.takeIf { it > 0L }?.let {
            add("${album.source.name}:$owner:$it")
        }
    }
}
