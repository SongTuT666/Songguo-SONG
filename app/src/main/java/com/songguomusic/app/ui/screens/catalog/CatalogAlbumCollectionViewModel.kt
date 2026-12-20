package com.songguomusic.app.ui.screens.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.remote.catalog.AlbumCollectionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

internal data class AlbumCollectionUiState(
    val albumKey: String = "",
    val owner: String? = null,
    val collected: Boolean? = null,
    val checking: Boolean = false,
    val mutating: Boolean = false,
    val error: String? = null,
)

/** Unknown is distinct from uncollected. Only an explicit tap after a real read may write. */
@HiltViewModel
class CatalogAlbumCollectionViewModel @Inject constructor(
    repository: AlbumCollectionRepository,
) : ViewModel() {
    private val delegate = CatalogCollectionStateDelegate(
        scope = viewModelScope,
        noun = "专辑",
        keyOf = CatalogAlbum::stableKey,
        sourceOf = CatalogAlbum::source,
        ownerFlow = repository::owner,
        isCollected = repository::isCollected,
        setCollected = repository::setCollected,
        toUiState = {
            AlbumCollectionUiState(
                albumKey = it.key,
                owner = it.owner,
                collected = it.collected,
                checking = it.checking,
                mutating = it.mutating,
                error = it.error,
            )
        },
    )

    internal val state: StateFlow<AlbumCollectionUiState> = delegate.state

    internal fun bind(target: CatalogAlbum?) = delegate.bind(target)

    internal fun act(expectedAlbumKey: String) = delegate.act(expectedAlbumKey)
}
