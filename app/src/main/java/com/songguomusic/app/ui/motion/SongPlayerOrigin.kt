package com.songguomusic.app.ui.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.screens.playlist.LocalGlassListActive

internal data class SongPlayerOrigin(
    val owner: String, val scope: String, val songKey: String, val uri: String?,
    val source: PlayerCoverSource, val token: Any,
)

internal data class SongPlayerLaunch(
    val owner: String, val scope: String?, val songKey: String, val uri: String?,
    val origin: SongPlayerOrigin?, val generation: Int,
) {
    val collectionEntry: Boolean get() = scope == null

    fun matchesArtwork(currentSongKey: String?, currentUri: String?): Boolean =
        songKey == currentSongKey && uri == currentUri
}

/** Only live UI coordinates are retained. No bitmap cache or persisted playback state. */
internal class SongPlayerOrigins {
    private val entries = linkedMapOf<Any, () -> SongPlayerOrigin?>()
    private var generation = 0
    var pending: SongPlayerLaunch? = null
        private set

    fun register(token: Any, provider: () -> SongPlayerOrigin?) { entries[token] = provider }
    fun unregister(token: Any) { entries.remove(token) }

    fun launch(owner: String, scope: String, songKey: String, uri: String?, instance: Any? = null) {
        val origin = entries.values.asSequence().mapNotNull { it() }.lastOrNull {
            it.owner == owner && it.scope == scope && it.songKey == songKey && it.uri == uri &&
                (instance == null || it.token === instance) && valid(it)
        }
        pending = SongPlayerLaunch(owner, scope, songKey, uri, origin, ++generation)
    }

    fun launchCollection(owner: String, songKey: String, uri: String?) {
        pending = SongPlayerLaunch(owner, scope = null, songKey = songKey, uri = uri,
            origin = null, generation = ++generation)
    }

    fun takeLaunch(owner: String, songKey: String?): SongPlayerLaunch? {
        val launch = pending ?: return null
        if (launch.owner != owner || launch.songKey != songKey) return null
        pending = null
        return launch
    }

    fun cancelPending() { pending = null; generation++ }
    fun isCurrent(launch: SongPlayerLaunch): Boolean = launch.generation == generation

    fun launchOrigin(launch: SongPlayerLaunch, currentSongKey: String?, currentUri: String?): SongPlayerOrigin? {
        val original = launch.origin ?: return null
        if (!launch.matchesArtwork(currentSongKey, currentUri)) return null
        return entries[original.token]?.invoke()?.takeIf {
            it.owner == launch.owner && it.scope == launch.scope && it.songKey == currentSongKey &&
                it.uri == currentUri && valid(it)
        }
    }

    private fun valid(origin: SongPlayerOrigin): Boolean =
        usablePlayerCoverSource(origin.source, origin.owner, origin.uri) != null
}

internal val LocalSongPlayerOrigins = staticCompositionLocalOf<SongPlayerOrigins?> { null }
internal val LocalSongPlayerListScope = staticCompositionLocalOf { "songs" }
internal val LocalSongPlayerArtworkHidden = staticCompositionLocalOf<(String, String, String?, Any) -> Boolean> { { _, _, _, _ -> false } }

/** The original onPlay/rights/queue action runs unchanged after freezing its UI origin. */
@Composable
internal fun rememberSongPlayerLaunch(song: Song, onPlay: () -> Unit, originInstance: Any? = null): () -> Unit {
    val origins = LocalSongPlayerOrigins.current
    val owner = LocalSurfaceOwner.current
    val scope = LocalSongPlayerListScope.current
    val currentPlay = rememberUpdatedState(onPlay)
    return remember(origins, owner, scope, song.stableKey, song.albumArtUri, originInstance) {
        {
            owner?.let { origins?.launch(it, scope, song.stableKey, song.albumArtUri?.toString(), originInstance) }
            currentPlay.value()
        }
    }
}

@Composable
internal fun rememberPlayerLaunchWithoutSongOrigin(onPlay: () -> Unit): () -> Unit {
    val origins = LocalSongPlayerOrigins.current
    val current = rememberUpdatedState(onPlay)
    return remember(origins) { { origins?.cancelPending(); current.value() } }
}

/** A clipped, detached, inactive or failed thumbnail cannot be a return destination. */
internal fun songPlayerOriginCoordinates(coordinates: LayoutCoordinates?): Pair<Rect, Size>? {
    if (coordinates == null || !coordinates.isAttached) return null
    val root = coordinates.findRootCoordinates()
    val bounds = coordinates.boundsInRoot()
    if (kotlin.math.abs(bounds.width - coordinates.size.width) > 1f ||
        kotlin.math.abs(bounds.height - coordinates.size.height) > 1f) return null
    val rootSize = Size(root.size.width.toFloat(), root.size.height.toFloat())
    val viewport = Rect(Offset.Zero, rootSize)
    if (!viewport.contains(bounds.topLeft) || !viewport.contains(bounds.bottomRight - Offset(.01f, .01f))) return null
    return bounds to rootSize
}

@Composable
internal fun RegisterSongPlayerArtwork(song: Song?, coordinates: () -> LayoutCoordinates?, loaded: Boolean,
    instance: Any? = null): Any {
    val origins = LocalSongPlayerOrigins.current
    val owner = LocalSurfaceOwner.current
    val scope = LocalSongPlayerListScope.current
    val active = LocalGlassListActive.current
    val defaultToken = remember(song?.stableKey, song?.albumArtUri, owner, scope) { Any() }
    val token = instance ?: defaultToken
    val latestLoaded = rememberUpdatedState(loaded)
    val latestActive = rememberUpdatedState(active)
    val latestCoordinates = rememberUpdatedState(coordinates)
    DisposableEffect(origins, owner, scope, token, song) {
        if (origins != null && owner != null && song != null) origins.register(token) {
            if (!latestLoaded.value || !latestActive.value) null else
                songPlayerOriginCoordinates(latestCoordinates.value())?.let { (bounds, size) ->
                    val uri = song.albumArtUri?.toString()
                    SongPlayerOrigin(owner, scope, song.stableKey, uri,
                        PlayerCoverSource(owner, uri, bounds, size, prepared = true, originToken = token), token)
                }
        }
        onDispose { origins?.unregister(token) }
    }
    return token
}
