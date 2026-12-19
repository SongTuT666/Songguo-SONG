package com.songguomusic.app.ui.components

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.util.CoverSaveCategory
import com.songguomusic.app.util.hasSaveableCoverArtwork
import com.songguomusic.app.util.launchSaveCoverToAppFolder

/**
 * Shared "保存封面" menu item for song-list row menus and the player More menu.
 * Runs the full-resolution artwork download on an app-scoped coroutine so dismissing
 * the transient dropdown menu never interrupts the save.
 */
@Composable
internal fun SaveSongCoverMenuItem(
    song: Song,
    onDismiss: () -> Unit,
    category: CoverSaveCategory = CoverSaveCategory.SONG,
    showLeadingIcon: Boolean = true,
) {
    if (!song.hasSaveableCoverArtwork()) return
    SaveSongCoverMenuItem(
        coverUri = song.albumArtUri,
        title = song.title,
        onDismiss = onDismiss,
        category = category,
        showLeadingIcon = showLeadingIcon,
    )
}

@Composable
internal fun SaveSongCoverMenuItem(
    coverUri: Uri?,
    title: String,
    onDismiss: () -> Unit,
    category: CoverSaveCategory = CoverSaveCategory.SONG,
    showLeadingIcon: Boolean = true,
) {
    val uri = coverUri ?: return
    val context = LocalContext.current
    GlassDropdownMenuItem(
        text = { Text("保存封面") },
        leadingIcon = if (showLeadingIcon) ({ Icon(Icons.Rounded.Download, contentDescription = null) }) else null,
        executeImmediately = true,
        onClick = {
            onDismiss()
            launchSaveCoverToAppFolder(context, uri, title, category)
        },
    )
}
