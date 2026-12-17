package com.songguomusic.app.ui.screens.home

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.listening.ListeningHistoryEntry
import com.songguomusic.app.data.listening.ListeningHistoryQuery
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class ArchiveHistoryActions(
    val search: (ListeningHistoryQuery) -> Unit = {},
    val day: (LocalDate) -> Unit = {},
    val refresh: () -> Unit = {},
    val more: () -> Unit = {},
    val play: (ListeningHistoryEntry) -> Unit = {},
    val next: (ListeningHistoryEntry) -> Unit = {},
    val playDay: () -> Unit = {},
    val cancel: () -> Unit = {},
    val locate: (ListeningHistoryEntry) -> Unit = {},
)

internal val ArchiveSongRowCoverSize = 54.dp
internal val ArchiveSongRowTextGap = 12.dp

@Composable
internal fun ArchiveHeading(text: String) {
    Text(text, Modifier.padding(start = 24.dp, top = 22.dp, bottom = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun ArchiveSearchPanel(keyword: String, onKeyword: (String) -> Unit,
    expanded: Boolean, onExpand: () -> Unit, source: String?, onSource: (String?) -> Unit,
    from: String, onFrom: (String) -> Unit, to: String, onTo: (String) -> Unit,
    valid: Boolean, palette: ListeningCardPalette, showKeyword: Boolean = true) {
    val motion = LocalSongMotion.current
    Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp).testTag("archive_search_panel")) {
        if (showKeyword) OutlinedTextField(keyword, onKeyword, Modifier.fillMaxWidth().testTag("archive_search_keyword"),
            label = { Text("歌名或歌手") }, singleLine = true, shape = RoundedCornerShape(20.dp))
        TextButton(onExpand, Modifier.heightIn(min = 48.dp).testTag("archive_search_filters")) {
            Text("日期与来源")
            Icon(Icons.Rounded.ExpandMore, null, Modifier.padding(start = 6.dp).size(18.dp))
        }
        AnimatedVisibility(expanded, enter = fadeIn(motion.fade()) + expandVertically(motion.surface()),
            exit = fadeOut(motion.fade()) + shrinkVertically(motion.surface())) {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(from, onFrom, Modifier.weight(1f).testTag("archive_search_from"),
                        label = { Text("起始日期") }, placeholder = { Text("年-月-日") }, singleLine = true,
                        isError = !valid, shape = RoundedCornerShape(18.dp))
                    OutlinedTextField(to, onTo, Modifier.weight(1f).testTag("archive_search_to"),
                        label = { Text("结束日期") }, placeholder = { Text("年-月-日") }, singleLine = true,
                        isError = !valid, shape = RoundedCornerShape(18.dp))
                }
                if (!valid) Text("请使用 YYYY-MM-DD，结束日期应晚于或等于起始日期", Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                LazyRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item("all", contentType = "source_pill") { ArchiveFilterPill("全部来源", source == null, palette, "archive_source_all") { onSource(null) } }
                    items(ListeningHistoryQuery.SOURCES.toList(), key = { it }, contentType = { "source_pill" }) { value ->
                        ArchiveFilterPill(archiveSourceLabel(value), source == value, palette, "archive_source_$value") { onSource(value) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveFilterPill(label: String, active: Boolean, palette: ListeningCardPalette,
    tag: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(Modifier.heightIn(min = 48.dp).tintedGlassCard(tintedGlassSurfaceColors(palette.backgroundColors),
        palette.accent, shape, role = GlassRenderRole.CONTROL).clip(shape)
        .background(if (active) palette.accent.copy(alpha = .12f) else androidx.compose.ui.graphics.Color.Transparent)
        .rootPagerAwareClickable(role = Role.Tab, onClick = onClick).semantics { selected = active }
        .padding(horizontal = 16.dp, vertical = 12.dp).testTag(tag), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelLarge,
            color = if (active) palette.accent else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
internal fun ArchiveRecordCard(entry: ListeningHistoryEntry, showDate: Boolean, enabled: Boolean,
    palette: ListeningCardPalette, onBounds: (Rect) -> Unit, onOpen: () -> Unit, onPlay: () -> Unit,
    openEnabled: Boolean = true) {
    val title = entry.metadata.title.ifBlank { "未保存歌名" }
    val rowCoordinates = androidx.compose.runtime.remember {
        arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Row(Modifier.fillMaxWidth().onGloballyPositioned {
            rowCoordinates[0] = it
            onBounds(it.boundsInWindow())
        }
            .testTag("archive_record_${entry.eventId}"), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 82.dp).clip(RoundedCornerShape(16.dp))
                .rootPagerAwareClickable(enabled = openEnabled, role = Role.Button, onClick = {
                    rowCoordinates[0]?.takeIf { it.isAttached }?.let { onBounds(it.boundsInWindow()) }
                    onOpen()
                })
                .testTag("archive_record_open_${entry.eventId}").padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ArtworkImage(entry.metadata.coverUri?.let(Uri::parse), Modifier.size(ArchiveSongRowCoverSize),
                    cornerRadius = 12.dp, fallbackSeed = entry.eventId)
                Column(Modifier.weight(1f).padding(start = ArchiveSongRowTextGap)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(entry.metadata.artist.ifBlank { "未保存歌手" }, Modifier.padding(top = 3.dp),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${archiveRecordStamp(entry, showDate)} · ${compactArchiveDuration(entry.dayListenedMs)}",
                        Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            GlassIconButton(onPlay, enabled = enabled, modifier = Modifier.size(48.dp).testTag("archive_play_${entry.eventId}")) {
                SoftLiquidIcon(SoftLiquidGlyph.PLAY, contentDescription = "回听$title", modifier = Modifier.size(22.dp), tint = palette.accent)
            }
        }
        HorizontalDivider(Modifier.padding(start = ArchiveSongRowCoverSize + ArchiveSongRowTextGap),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .07f))
    }
}

@Composable
internal fun ArchiveRecordDetails(entry: ListeningHistoryEntry, enabled: Boolean,
    actions: ArchiveHistoryActions, onDay: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(22.dp).testTag("archive_record_detail")) {
        ArtworkImage(entry.metadata.coverUri?.let(Uri::parse), Modifier.size(108.dp),
            cornerRadius = 18.dp, fallbackSeed = entry.eventId)
        Text(entry.metadata.title.ifBlank { "未保存歌名" }, Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.titleLarge)
        Text(entry.metadata.artist.ifBlank { "未保存歌手" }, Modifier.padding(top = 5.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(archiveRecordStamp(entry, true), Modifier.padding(top = 18.dp), style = MaterialTheme.typography.bodyMedium)
        Text("当日实听 ${compactArchiveDuration(entry.dayListenedMs)}", Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium)
        Text(buildList {
            add(archiveSourceLabel(entry.source))
            if (!entry.snapshot.isEffective) add("短试听")
            if (entry.snapshot.hasTrialPlayback) add("来源试听")
            if (entry.isCrossDay) add("跨日聆听，此处为当日时长")
        }.joinToString(" · "), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onDay, modifier = Modifier.heightIn(min = 48.dp).testTag("archive_record_original_day")) { Text("这一天") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton({ actions.next(entry) }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("archive_record_enqueue_next")) { Text("下一首播放") }
            TextButton({ actions.play(entry) }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("archive_record_replay")) { Text("回听") }
        }
    }
}

private fun archiveSourceLabel(source: String): String =
    MusicSource.entries.firstOrNull { it.name == source }?.displayName ?: if (source == "LOCAL") "本地" else source

private val ARCHIVE_STAMP_FULL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
private val ARCHIVE_STAMP_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

private fun archiveRecordStamp(entry: ListeningHistoryEntry, showDate: Boolean): String {
    val zone = runCatching { ZoneId.of(entry.firstDayActivity.zoneId) }.getOrDefault(ZoneId.systemDefault())
    return Instant.ofEpochMilli(entry.firstDayActivity.epochMs).atZone(zone)
        .format(if (showDate) ARCHIVE_STAMP_FULL else ARCHIVE_STAMP_TIME)
}

@Composable
internal fun ArchiveInlineError(message: String, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        TextButton(onClick = retry) { Text("重试") }
    }
}

internal fun compactArchiveDuration(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1_000L
    return when {
        ms <= 0L -> "0秒"
        seconds == 0L -> "不足1秒"
        seconds < 60L -> "${seconds}秒"
        seconds < 3_600L -> "${seconds / 60}分${seconds % 60}秒"
        else -> "${seconds / 3_600}小时${seconds / 60 % 60}分"
    }
}
