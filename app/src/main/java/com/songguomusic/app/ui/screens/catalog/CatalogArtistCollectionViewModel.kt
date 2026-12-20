package com.songguomusic.app.ui.screens.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.remote.catalog.ArtistCollectionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

internal data class ArtistCollectionUiState(
    val artistKey: String = "",
    val owner: String? = null,
    val collected: Boolean? = null,
    val checking: Boolean = false,
    val mutating: Boolean = false,
    val error: String? = null,
)

/** Unknown is distinct from uncollected. Only an explicit tap after a real read may write. */
@HiltViewModel
class CatalogArtistCollectionViewModel @Inject constructor(
    repository: ArtistCollectionRepository,
) : ViewModel() {
    private val delegate = CatalogCollectionStateDelegate(
        scope = viewModelScope,
        noun = "歌手",
        keyOf = CatalogArtist::stableKey,
        sourceOf = CatalogArtist::source,
        ownerFlow = repository::owner,
        isCollected = repository::isCollected,
        setCollected = repository::setCollected,
        toUiState = {
            ArtistCollectionUiState(
                artistKey = it.key,
                owner = it.owner,
                collected = it.collected,
                checking = it.checking,
                mutating = it.mutating,
                error = it.error,
            )
        },
    )

    internal val state: StateFlow<ArtistCollectionUiState> = delegate.state

    internal fun bind(target: CatalogArtist?) = delegate.bind(target)

    internal fun act(expectedArtistKey: String) = delegate.act(expectedArtistKey)
}
