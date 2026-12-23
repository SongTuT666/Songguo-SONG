package com.songguomusic.app.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.prefs.DEFAULT_FUSION_CACHE_LIMIT_MB
import com.songguomusic.app.player.OfflineAudioCacheIndex
import com.songguomusic.app.player.StorageUsageBreakdown
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun formatFusionCacheStorageDetail(bytes: Long, limitMb: Int): String {
    val used = OfflineAudioCacheIndex.formatByteSize(bytes)
    val budget = if (limitMb <= 0) "已关闭" else "上限 $limitMb MB"
    return "$used · $budget"
}

/**
 * Unified storage breakdown & offline cached tracks card inside Settings -> 播放与搜索 -> 边听边存与缓存管理.
 */
@Composable
internal fun OfflineCacheStorageCard(
    usage: StorageUsageBreakdown,
    fusionCacheLimitMb: Int = DEFAULT_FUSION_CACHE_LIMIT_MB,
    palette: ListeningCardPalette,
    enabled: Boolean,
    onRefreshUsage: suspend () -> StorageUsageBreakdown,
    onOpenOfflineCache: (() -> Unit)?,
    onClearAudioCache: suspend () -> Long,
    onClearFusionCache: suspend () -> Long?,
    onClearArtworkCache: suspend () -> Long,
    onClearLyricsMetadataCache: suspend () -> Long,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val shape = RoundedCornerShape(24.dp)

    LaunchedEffect(Unit) {
        runCatching { onRefreshUsage() }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .settingsDetailSurface(shape)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("settings_offline_cache_storage_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Primary jump row to the full Offline Cached Tracks library page
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(palette.accent.copy(alpha = 0.14f))
                .border(0.85.dp, palette.accent.copy(alpha = 0.36f), RoundedCornerShape(16.dp))
                .clickable(enabled = enabled && onOpenOfflineCache != null, role = Role.Button) {
                    onOpenOfflineCache?.invoke()
                }
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag("settings_open_offline_cache_tracks"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(palette.accent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.LibraryMusic,
                    contentDescription = null,
                    tint = ink,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "已缓存歌曲（${usage.completeTrackCount} 首）",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                )
                Text(
                    text = if (usage.completeTrackCount > 0) {
                        "音频占用 ${OfflineAudioCacheIndex.formatByteSize(usage.audioCacheBytes)} · 无网状态直接可播"
                    } else {
                        "听完一整首在线歌曲后将自动收录，断网也能播放"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "查看已缓存歌曲",
                tint = muted,
                modifier = Modifier.size(20.dp),
            )
        }

        HorizontalDivider(color = ink.copy(alpha = 0.08f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "缓存占用明细",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = ink,
            )
            Text(
                text = "共 ${OfflineAudioCacheIndex.formatByteSize(usage.totalBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = muted,
            )
        }

        var clearingAudio by remember { mutableStateOf(false) }
        var clearingFusion by remember { mutableStateOf(false) }
        var clearingArtwork by remember { mutableStateOf(false) }
        var clearingLyrics by remember { mutableStateOf(false) }

        StorageClearRow(
            title = "离线音频缓存",
            detail = "${OfflineAudioCacheIndex.formatByteSize(usage.audioCacheBytes)} · ${usage.completeTrackCount} 首整曲",
            bytes = usage.audioCacheBytes,
            enabled = enabled && !clearingAudio,
            ink = ink,
            muted = muted,
            onClear = {
                if (clearingAudio) return@StorageClearRow
                clearingAudio = true
                scope.launch {
                    try {
                        val freed = onClearAudioCache()
                        AppNoticeCenter.post("已清理离线音频缓存（释放 ${OfflineAudioCacheIndex.formatByteSize(freed)}）")
                    } finally {
                        clearingAudio = false
                    }
                }
            },
        )
        StorageClearRow(
            title = "智能混音缓存",
            detail = formatFusionCacheStorageDetail(usage.fusionCacheBytes, fusionCacheLimitMb),
            bytes = usage.fusionCacheBytes,
            enabled = enabled && !clearingFusion,
            ink = ink,
            muted = muted,
            rowTag = "settings_fusion_cache_clear",
            onClear = {
                if (clearingFusion) return@StorageClearRow
                clearingFusion = true
                scope.launch {
                    try {
                        val freed = onClearFusionCache()
                        onRefreshUsage()
                        if (freed != null) {
                            AppNoticeCenter.post("已清理智能混音缓存（释放 ${OfflineAudioCacheIndex.formatByteSize(freed)}）")
                        } else {
                            AppNoticeCenter.post("清理智能混音缓存未完成，请重试", failure = true)
                        }
                    } finally {
                        clearingFusion = false
                    }
                }
            },
        )
        StorageClearRow(
            title = "封面与图片缓存",
            detail = OfflineAudioCacheIndex.formatByteSize(usage.artworkCacheBytes),
            bytes = usage.artworkCacheBytes,
            enabled = enabled && !clearingArtwork,
            ink = ink,
            muted = muted,
            onClear = {
                if (clearingArtwork) return@StorageClearRow
                clearingArtwork = true
                scope.launch {
                    try {
                        val freed = onClearArtworkCache()
                        AppNoticeCenter.post("已清理图片缓存（释放 ${OfflineAudioCacheIndex.formatByteSize(freed)}）")
                    } finally {
                        clearingArtwork = false
                    }
                }
            },
        )
        StorageClearRow(
            title = "歌词与元数据缓存",
            detail = OfflineAudioCacheIndex.formatByteSize(usage.lyricsAndMetadataBytes),
            bytes = usage.lyricsAndMetadataBytes,
            enabled = enabled && !clearingLyrics,
            ink = ink,
            muted = muted,
            onClear = {
                if (clearingLyrics) return@StorageClearRow
                clearingLyrics = true
                scope.launch {
                    try {
                        val freed = onClearLyricsMetadataCache()
                        AppNoticeCenter.post("已清理歌词与元数据缓存（释放 ${OfflineAudioCacheIndex.formatByteSize(freed)}）")
                    } finally {
                        clearingLyrics = false
                    }
                }
            },
        )
        Text(
            text = "清理缓存不会删除账号登录态、歌单收藏、时光藏馆聆听记录或已下载的离线语音模型。",
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            color = muted.copy(alpha = 0.78f),
        )
    }
}

@Composable
private fun StorageClearRow(
    title: String,
    detail: String,
    bytes: Long,
    enabled: Boolean,
    ink: Color,
    muted: Color,
    rowTag: String? = null,
    onClear: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    LaunchedEffect(confirming) {
        if (confirming) {
            delay(3_200L)
            confirming = false
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (rowTag != null) Modifier.testTag(rowTag) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = ink)
            Text(text = detail, style = MaterialTheme.typography.labelSmall, color = muted)
        }
        val canClear = enabled && bytes > 0L
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(
                    when {
                        confirming -> Color(0xFFFF6B6B).copy(alpha = 0.22f)
                        canClear -> ink.copy(alpha = 0.08f)
                        else -> ink.copy(alpha = 0.04f)
                    },
                )
                .clickable(enabled = canClear) {
                    if (confirming) {
                        confirming = false
                        onClear()
                    } else {
                        confirming = true
                    }
                }
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = if (confirming) Color(0xFFFF7B7B) else muted.copy(alpha = if (canClear) 0.9f else 0.4f),
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = if (confirming) "再次点击确认" else "清理",
                fontSize = 11.sp,
                fontWeight = if (confirming) FontWeight.SemiBold else FontWeight.Medium,
                color = if (confirming) Color(0xFFFF7B7B) else muted.copy(alpha = if (canClear) 0.92f else 0.42f),
            )
        }
    }
}
