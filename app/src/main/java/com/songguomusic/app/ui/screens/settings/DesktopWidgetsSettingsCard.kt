package com.songguomusic.app.ui.screens.settings

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.widget.EXTRA_WIDGET_CONFIGURE_KIND
import com.songguomusic.app.widget.SongDiscoveryCompactWidgetProvider
import com.songguomusic.app.widget.SongDiscoveryWidgetProvider
import com.songguomusic.app.widget.SongListeningWallLargeWidgetProvider
import com.songguomusic.app.widget.SongListeningWallWidgetProvider
import com.songguomusic.app.widget.SongPlaybackBarWidgetProvider
import com.songguomusic.app.widget.SongPlaybackSquareWidgetProvider
import com.songguomusic.app.widget.SongPlaybackWidgetProvider
import com.songguomusic.app.widget.WidgetConfigureActivity
import com.songguomusic.app.widget.WidgetConfigureKind

@Composable
internal fun DesktopWidgetsSettingsCard(
    palette: ListeningCardPalette,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val playbackCount = remember(refreshTick) {
        queryWidgetIds(context, SongPlaybackWidgetProvider::class.java).size +
            queryWidgetIds(context, SongPlaybackBarWidgetProvider::class.java).size +
            queryWidgetIds(context, SongPlaybackSquareWidgetProvider::class.java).size
    }
    val wallCount = remember(refreshTick) {
        queryWidgetIds(context, SongListeningWallWidgetProvider::class.java).size +
            queryWidgetIds(context, SongListeningWallLargeWidgetProvider::class.java).size
    }
    val discoveryCount = remember(refreshTick) {
        queryWidgetIds(context, SongDiscoveryWidgetProvider::class.java).size +
            queryWidgetIds(context, SongDiscoveryCompactWidgetProvider::class.java).size
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .settingsDetailSurface(RoundedCornerShape(22.dp)),
    ) {
        WidgetCatalogRow(
            title = "松果SONG",
            subtitle = if (playbackCount > 0) "已添加 $playbackCount 个 · 2×2 / 4×1 / 4×2" else "2×2 / 4×1 / 4×2",
            glyph = SoftLiquidGlyph.PLAYBACK_SEARCH,
            onClick = { openWidgetStudio(context, WidgetConfigureKind.PLAYBACK) },
        )
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 18.dp),
            thickness = 0.6.dp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
        )
        WidgetCatalogRow(
            title = "时光藏馆",
            subtitle = if (wallCount > 0) "已添加 $wallCount 个 · 4×2 / 4×4" else "4×2 / 4×4",
            glyph = SoftLiquidGlyph.LISTENING_ARCHIVE,
            onClick = { openWidgetStudio(context, WidgetConfigureKind.LISTENING_WALL) },
        )
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 18.dp),
            thickness = 0.6.dp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
        )
        WidgetCatalogRow(
            title = "发现音乐",
            subtitle = if (discoveryCount > 0) "已添加 $discoveryCount 个 · 2×2 / 4×2" else "2×2 / 4×2",
            glyph = SoftLiquidGlyph.NETEASE_ROAM,
            onClick = { openWidgetStudio(context, WidgetConfigureKind.DISCOVERY) },
        )
    }
}

@Composable
private fun WidgetCatalogRow(
    title: String,
    subtitle: String,
    glyph: SoftLiquidGlyph,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SoftLiquidIcon(
            tint = MaterialTheme.colorScheme.onSurface,
            glyph = glyph,
            contentDescription = null,
            modifier = Modifier.size(25.dp),
        )
        Spacer(Modifier.width(13.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        )
    }
}

private fun queryWidgetIds(context: Context, providerClass: Class<*>): IntArray = runCatching {
    AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, providerClass))
}.getOrDefault(IntArray(0))

private fun openWidgetStudio(context: Context, kind: WidgetConfigureKind) {
    val intent = Intent(context, WidgetConfigureActivity::class.java).apply {
        putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        putExtra(EXTRA_WIDGET_CONFIGURE_KIND, kind.id)
    }
    runCatching { context.startActivity(intent) }
}
