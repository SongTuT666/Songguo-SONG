package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.ui.theme.SongText as Text

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.MusicCatalogRepository
import com.songguomusic.app.data.remote.catalog.hasCompleteEmbeddedCatalogArtists
import com.songguomusic.app.data.remote.catalog.isMissingCatalogArtistPortrait
import com.songguomusic.app.data.remote.catalog.knownCatalogReferences
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.glassOpenPageAction
import com.songguomusic.app.ui.components.GlassDialogPageHandoff
import com.songguomusic.app.ui.components.GlassPanelInputHandoff
import com.songguomusic.app.ui.components.GlassPanelMotion
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal data class CatalogArtistPickerState(
    val song: Song? = null,
    val artists: List<CatalogArtist> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val showPicker: Boolean = false,
) {
    val singleArtist: CatalogArtist? get() = artists.singleOrNull()
}

/** Resolve before navigating: a picker is transient and never adds an intermediate page. */
@HiltViewModel
class CatalogArtistPickerViewModel @Inject constructor(private val repository: MusicCatalogRepository) : ViewModel() {
    internal val state = MutableStateFlow(CatalogArtistPickerState())
    private var job: Job? = null
    private var generation = 0

    internal fun viewArtists(song: Song) = viewArtists(song, viewModelScope)

    /** The same request state machine can be exercised without an Android Main dispatcher. */
    internal fun viewArtists(song: Song, requestScope: CoroutineScope) {
        dismiss()
        val known = song.knownCatalogReferences().artists
        if (song.hasCompleteEmbeddedCatalogArtists(known)) {
            state.value = CatalogArtistPickerState(song, known, showPicker = known.size > 1)
            if (known.size > 1) {
                launchPortraitEnrichment(song, known, generation, requestScope)
            }
            return
        }
        val token = generation
        // Wait for verified identities before mounting a selector: a single result
        // must enter the artist page directly instead of dismissing an empty card.
        state.value = CatalogArtistPickerState(song = song, loading = true)
        job = requestScope.launch {
            try {
                val artists = repository.resolveSongArtists(song, enrichPortraits = false)
                if (artists.isEmpty()) throw CatalogLoadException("这首歌曲暂未提供可查看的歌手")
                if (generation == token) {
                    state.value = CatalogArtistPickerState(song, artists, showPicker = artists.size > 1)
                    if (artists.size > 1) {
                        launchPortraitEnrichment(song, artists, token, requestScope)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == token) state.value = CatalogArtistPickerState(song = song,
                    error = (error as? CatalogLoadException)?.message ?: "歌手资料加载失败，请检查网络后重试", showPicker = true)
            }
        }
    }

    private fun launchPortraitEnrichment(
        song: Song,
        artists: List<CatalogArtist>,
        token: Int,
        requestScope: CoroutineScope,
    ) {
        if (artists.none { isMissingCatalogArtistPortrait(it.source, it.artworkUrl) }) return
        // Embedded/resolved references identify the artists but may omit portraits. Keep
        // the picker immediately usable while the repository enriches these same real IDs.
        job = requestScope.launch {
            try {
                val portraits = repository.enrichSongArtistPortraits(artists).associateBy(CatalogArtist::stableKey)
                if (generation == token && state.value.song?.stableKey == song.stableKey && state.value.showPicker) {
                    state.value = state.value.copy(artists = state.value.artists.map { artist ->
                        artist.copy(artworkUrl = portraits[artist.stableKey]?.artworkUrl ?: artist.artworkUrl)
                    })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Portraits are optional; keep verified choices available on failure.
            }
        }
    }

    internal fun retry() { state.value.song?.let(::viewArtists) }
    internal fun dismiss() {
        generation++
        job?.cancel()
        job = null
        state.value = CatalogArtistPickerState()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun CatalogArtistPickerDialog(
    state: CatalogArtistPickerState,
    glassColor: Color,
    onArtist: (CatalogArtist) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    pageHandoff: GlassDialogPageHandoff? = null,
    backgroundPlaybackBar: (@Composable (Modifier) -> Unit)? = null,
    inputHandoff: GlassPanelInputHandoff? = null,
    onPanelReady: ((GlassPanelMotion) -> (() -> Unit))? = null,
) {
    val localInput = remember(state.song?.stableKey) { GlassPanelInputHandoff() }
    LiquidGlassDialogFrame(title = "选择歌手", song = state.song, glassColor = glassColor,
        onDismiss = onDismiss, pageHandoff = pageHandoff, backgroundPlaybackBar = backgroundPlaybackBar,
        buttonGlassExpansion = true, inputHandoff = inputHandoff ?: localInput,
        retireCardInputOnClose = true, onPanelReady = onPanelReady) {
        Column(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }.testTag("catalog_artist_picker")) {
            when {
                state.loading -> Column(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text("正在读取歌手资料…", color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.height(16.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                state.error != null -> Column(Modifier.padding(20.dp)) {
                    Text(state.error, color = MaterialTheme.colorScheme.onSurface)
                    TextButton(onClick = onRetry) { Text("重试") }
                }
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(state.artists, key = CatalogArtist::stableKey) { artist ->
                        Row(Modifier.fillMaxWidth().catalogEntrySource(artist.stableKey)
                            .clickable(role = Role.Button, onClickLabel = "查看歌手${artist.name}",
                                onClick = if (pageHandoff == null) glassCommittedAction { onArtist(artist) }
                                    else glassOpenPageAction("catalog:${artist.stableKey}") { onArtist(artist) })
                            .testTag("catalog_artist_choice_${artist.stableKey}")
                            .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            ArtworkImage(artist.artworkUrl?.let(Uri::parse), Modifier.size(44.dp), cornerRadius = 22.dp)
                            Spacer(Modifier.width(14.dp))
                            Text(artist.name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
