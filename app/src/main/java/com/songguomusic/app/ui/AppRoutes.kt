package com.songguomusic.app.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_GENERATION
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_OWNER
import com.songguomusic.app.ui.screens.catalog.CatalogRoutes
import com.songguomusic.app.ui.screens.home.RECOMMENDED_KIND_EXCLUSIVE
import com.songguomusic.app.ui.screens.library.LOCAL_CATALOG_KEY

object Routes {
    const val ROOT = "root"
    const val LIBRARY = "library"
    const val OFFLINE_CACHE = "offline_cache"
    const val LOCAL_LIBRARY_DETAIL = "library/detail/{$LOCAL_CATALOG_KEY}"
    const val SETTINGS = "settings"
    const val WIDGET_STUDIO_PATTERN = "widget_studio/{kind}"
    const val SEARCH = "search"
    const val PLAYER = "player"
    const val IMMERSIVE = "immersive"
    const val DAILY_PATTERN = "daily/{source}"
    const val DAILY_COLLECTION_PATTERN = "daily/{source}/{collection}"
    const val RECOMMENDED_PLAYLISTS_PATTERN = "recommended_playlists/{source}/{initialIndex}?kind={kind}"
    const val LISTENING_HISTORY = "listening_history"
    const val PLAYLIST_PATTERN = "playlist/{playlistId}"
    const val NETEASE_PLAYLIST_PATTERN = "netease_playlist/{playlistId}"
    const val PLATFORM_PLAYLIST_PATTERN = "platform_playlist/{source}/{playlistId}?qishuiOwner={qishuiOwner}&qishuiGeneration={qishuiGeneration}&qqOwner={qqOwner}"
    const val SEARCH_PLAYLIST_PATTERN = "catalog_playlist/{source}/{playlistId}?qishuiOwner={qishuiOwner}&qishuiGeneration={qishuiGeneration}" +
        "&qqTitle={qqTitle}&qqCreator={qqCreator}&qqCover={qqCover}&qqCount={qqCount}"

    fun localLibraryDetail(stableKey: String) = "library/detail/${Uri.encode(stableKey)}"
    fun widgetStudio(kindId: String) = "widget_studio/${Uri.encode(kindId)}"
    fun playlist(id: Long) = "playlist/$id"
    fun neteasePlaylist(id: Long) = "netease_playlist/$id"
    fun platformPlaylist(source: String, id: String) = "platform_playlist/$source/${Uri.encode(id)}"
    fun platformPlaylist(playlist: PlatformPlaylist, fromSearch: Boolean = false): String {
        val route = if (fromSearch) "catalog_playlist/${playlist.source.name}/${Uri.encode(playlist.id)}"
            else platformPlaylist(playlist.source.name, playlist.id)
        // Keep the existing summary argument names so restored QQ search entries still open.
        if (fromSearch) {
            return "$route?qqTitle=${Uri.encode(playlist.name)}&qqCreator=${Uri.encode(playlist.creatorName)}" +
                "&qqCover=${Uri.encode(playlist.artworkUrl)}&qqCount=${playlist.trackCount}"
        }
        if (playlist.source == MusicSource.QQ) {
            return playlist.platformData["qq_owner"]?.let { "$route?qqOwner=${Uri.encode(it)}" } ?: route
        }
        if (playlist.source != MusicSource.QISHUI) return route
        val owner = playlist.platformData[QISHUI_DIRECTORY_OWNER] ?: return route
        val generation = playlist.platformData[QISHUI_DIRECTORY_GENERATION] ?: return route
        return "$route?qishuiOwner=${Uri.encode(owner)}&qishuiGeneration=${Uri.encode(generation)}"
    }
    fun daily(source: MusicSource) = "daily/${source.name}"
    fun recommendation(source: MusicSource, collection: String) = "daily/${source.name}/$collection"
    fun recommendedPlaylists(
        source: MusicSource,
        initialIndex: Int,
        kind: String = RECOMMENDED_KIND_EXCLUSIVE,
    ) = "recommended_playlists/${source.name}/${initialIndex.coerceAtLeast(0)}?kind=$kind"
}

internal val DailyRecommendationPageRoutes = setOf(Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN)

internal val SourceCardPageRoutes = setOf(
    Routes.LIBRARY, Routes.OFFLINE_CACHE, Routes.LOCAL_LIBRARY_DETAIL, Routes.SETTINGS, Routes.WIDGET_STUDIO_PATTERN, Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN,
    Routes.RECOMMENDED_PLAYLISTS_PATTERN, Routes.LISTENING_HISTORY,
    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
)
internal val SourceExpandedPageRoutes = SourceCardPageRoutes + setOf(
    CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN, Routes.IMMERSIVE,
)
internal val SharedCoverBackgroundRoutes = setOf(
    Routes.LIBRARY, Routes.OFFLINE_CACHE, Routes.LOCAL_LIBRARY_DETAIL, Routes.SETTINGS, Routes.WIDGET_STUDIO_PATTERN, Routes.SEARCH, Routes.LISTENING_HISTORY,
    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
    CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN,
)
internal val CustomBackgroundPageRoutes = setOf(
    Routes.ROOT, Routes.SETTINGS, Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN,
    Routes.LISTENING_HISTORY, Routes.OFFLINE_CACHE,
    CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN,
    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
)

internal fun usesCoverAmbientRoute(route: String?): Boolean = route in setOf(
    Routes.ROOT, Routes.LIBRARY, Routes.OFFLINE_CACHE, Routes.LOCAL_LIBRARY_DETAIL, Routes.SETTINGS, Routes.WIDGET_STUDIO_PATTERN, Routes.SEARCH, Routes.PLAYER, Routes.IMMERSIVE,
    Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN, Routes.RECOMMENDED_PLAYLISTS_PATTERN, Routes.LISTENING_HISTORY,
    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
    CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN, CatalogRoutes.SONG_PATTERN,
)

internal val PlaybackDockHorizontalPadding = 20.dp

/** The Mini has one stable dock; the queue remains anchored above it. */
internal const val MINI_PLAYER_QUEUE_ANCHOR_GAP_DP = 80

internal fun miniPlayerBottomPaddingTargetDp(): Int = 14

/** Keeps global player chrome hidden until the exiting full-screen player is no longer visible. */
internal fun shouldShowMiniPlayer(
    currentRoute: String?,
    visibleRoutes: List<String?>,
    playerRoute: String,
): Boolean = currentRoute != null &&
    currentRoute != playerRoute &&
    visibleRoutes.none { it == playerRoute }

/** A popped page stays visible until its exit finishes. Keep the same Full in its
 * destination underlay until then, rather than lifting it above that departing page.
 * Stack indices also cover the first pop frame before currentBackStack catches up. */
internal fun shouldKeepCurrentPlayerInNavigation(
    currentOwner: String,
    visibleOwners: List<String>,
    backStackOwners: List<String>,
): Boolean {
    val currentIndex = backStackOwners.indexOf(currentOwner)
    return visibleOwners.any { owner ->
        if (owner == currentOwner) false
        else backStackOwners.indexOf(owner).let { it < 0 || it > currentIndex }
    }
}

internal enum class PlayerSurfaceHost { NAVIGATION, FLOATING, PARKED }

/** A retained full player is the backdrop for its immersive launch, never the Home bar. */
internal fun shouldRenderHomeBarDuringImmersive(immersiveVisible: Boolean, fromPlayer: Boolean, uncovered: Boolean): Boolean =
    !immersiveVisible || (!fromPlayer && uncovered)

internal val LocalPlayerSurface = staticCompositionLocalOf<@Composable (String) -> Unit> { { } }
internal val LocalPlayerSurfaceVisible = staticCompositionLocalOf<(String) -> Boolean> { { false } }
internal val LocalPlayerSurfaceInputActive = staticCompositionLocalOf<(String) -> Boolean> { { false } }
internal val LocalPlayerSurfaceNavigationHost = staticCompositionLocalOf<(String) -> Boolean> { { true } }
internal val LocalPlayerOverlayCoversContent = staticCompositionLocalOf { false }
internal val LocalCatalogPlaybackBar = staticCompositionLocalOf<@Composable (String, Modifier) -> Unit> { { _, _ -> } }

/** Keep physical screen corners on the moving bounds, without scaling the player layout. */
internal data class PlayerSurfaceClip(val width: Float, val height: Float, val corners: Shape) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        corners.createOutline(Size(width.coerceAtLeast(0f), height.coerceAtLeast(0f)), layoutDirection, density)
}

internal fun Modifier.sourceInputEnabled(enabled: Boolean): Modifier = pointerInput(enabled) {
    if (!enabled) awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

internal fun shouldDeferHiddenRootArchive(
    firstHomeDrag: Boolean,
    rootInputAvailable: Boolean,
    archiveWasComposed: Boolean,
    archiveExposed: Boolean,
    currentIsHome: Boolean,
    settledIsHome: Boolean,
    targetIsHomeOrLibrary: Boolean,
): Boolean = firstHomeDrag && rootInputAvailable && !archiveWasComposed && !archiveExposed &&
    currentIsHome && settledIsHome && targetIsHomeOrLibrary

/** Non-inline restartable boundary that isolates frequent pager/chrome state reads from AppRoot(). */
@Composable
internal fun IsolatedAppRootScope(content: @Composable () -> Unit) {
    content()
}
