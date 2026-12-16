package com.songguomusic.app.data.model

import kotlinx.serialization.Serializable

enum class LibraryCategory(val label: String) {
    RECENT("近期"), CREATED("我的"), COLLECTED("收藏"), ALBUMS("专辑"), ARTISTS("歌手"),
}

@Serializable
data class LibraryVisit(
    val key: String,
    val source: MusicSource,
    val accountId: String,
    val visitedAt: Long,
    val album: CatalogAlbum? = null,
    val artist: CatalogArtist? = null,
)

data class AccountCollectionPage(
    val albums: List<CatalogAlbum> = emptyList(),
    val artists: List<CatalogArtist> = emptyList(),
    val nextOffset: Int? = null,
)

/** Deduplicate by identity, not title; one record per account and entity, preserving already-resolved artwork. */
internal fun mergeLibraryVisit(previous: List<LibraryVisit>, visit: LibraryVisit): List<LibraryVisit> {
    val existing = previous.firstOrNull {
        it.key == visit.key && it.source == visit.source && it.accountId == visit.accountId
    }
    val mergedArtist = when {
        visit.artist == null -> existing?.artist
        existing?.artist == null -> visit.artist
        else -> visit.artist.copy(
            artworkUrl = visit.artist.artworkUrl?.takeIf(String::isNotBlank) ?: existing.artist.artworkUrl,
            secondaryId = visit.artist.secondaryId?.takeIf(String::isNotBlank) ?: existing.artist.secondaryId,
            songCount = visit.artist.songCount ?: existing.artist.songCount,
            albumCount = visit.artist.albumCount ?: existing.artist.albumCount,
        )
    }
    val mergedAlbum = when {
        visit.album == null -> existing?.album
        existing?.album == null -> visit.album
        else -> visit.album.copy(
            artworkUrl = visit.album.artworkUrl?.takeIf(String::isNotBlank) ?: existing.album.artworkUrl,
            secondaryId = visit.album.secondaryId?.takeIf(String::isNotBlank) ?: existing.album.secondaryId,
            songCount = visit.album.songCount ?: existing.album.songCount,
        )
    }
    val mergedVisit = visit.copy(album = mergedAlbum, artist = mergedArtist)
    return (listOf(mergedVisit) + previous.filterNot {
        it.key == visit.key && it.source == visit.source && it.accountId == visit.accountId
    }).sortedByDescending { it.visitedAt }.take(300)
}
