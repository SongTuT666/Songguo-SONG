package com.songguomusic.app.lyrics

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricSubtitleMode
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.player.RealAudioStreamInfo
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val posterExportAppScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/**
 * Interactive Liquid Glass Lyrics & Cover Poster preview modal:
 * switch live between 液态玻璃 / 相纸歌片 / 黑胶规格, toggle subtitles & signal chain watermark,
 * save crisp PNG directly to `Pictures/松果SONG/歌词卡片`, or share via system sheet.
 */
@Composable
internal fun LyricsShareSheet(
    song: Song?,
    lines: List<LyricLine>,
    initialIncludeSubtitle: Boolean,
    subtitleMode: LyricSubtitleMode,
    hasTranslation: Boolean,
    hasRomanization: Boolean,
    realStreamInfo: RealAudioStreamInfo?,
    paletteColors: List<Color>,
    glassColor: Color,
    onCompleted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val isDark = ink.luminance() >= 0.5f

    var selectedStyle by remember { mutableStateOf(LyricPosterStyle.LIQUID_GLASS) }
    val hasAnySub = hasTranslation || hasRomanization ||
        lines.any { !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank() }
    var includeSubtitle by remember { mutableStateOf(initialIncludeSubtitle && hasAnySub) }
    val hasSignalSpec = remember(song, realStreamInfo) {
        val (sigIn, sigOut) = resolveSignalChainBadgeLines(song, realStreamInfo)
        sigIn != null || sigOut != null
    }
    var includeSignalChain by remember { mutableStateOf(hasSignalSpec) }

    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var rendering by remember { mutableStateOf(true) }
    var busyAction by remember { mutableStateOf(false) }

    val renderOptions = remember(
        song, lines, selectedStyle, includeSubtitle, subtitleMode,
        hasTranslation, hasRomanization, includeSignalChain, realStreamInfo, paletteColors,
    ) {
        LyricPosterRenderOptions(
            song = song,
            lines = lines,
            style = selectedStyle,
            includeSubtitle = includeSubtitle,
            subtitleMode = subtitleMode,
            hasTranslation = hasTranslation,
            hasRomanization = hasRomanization,
            includeSignalChain = includeSignalChain,
            realStreamInfo = realStreamInfo,
            paletteColors = paletteColors,
        )
    }

    LaunchedEffect(renderOptions) {
        rendering = true
        val next = renderLyricPosterBitmap(context, renderOptions)
        previewBitmap = next
        rendering = false
    }

    DisposableEffect(Unit) {
        onDispose {
            // Do not call Bitmap.recycle() manually: HWUI RenderThread or an in-flight PNG compress()
            // on Dispatchers.IO may still reference this bitmap; Android 8+ NativeAllocationRegistry
            // reclaims native pixel memory safely once all consumers release it.
            previewBitmap = null
        }
    }

    LiquidGlassDialogFrame(
        title = "歌词封面海报",
        song = song,
        glassColor = glassColor,
        onDismiss = onDismiss,
        dimBackdrop = true,
        readingSurfaceBlurDp = 16f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lyrics_share_poster_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Style switcher pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (style in LyricPosterStyle.entries) {
                    val selected = style == selectedStyle
                    val accentColor = if (isDark) Color(0xFF8FE8FF) else Color(0xFF0A6696)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected) accentColor.copy(alpha = if (isDark) 0.24f else 0.16f)
                                else ink.copy(alpha = 0.085f),
                            )
                            .border(
                                width = 0.85.dp,
                                color = if (selected) accentColor.copy(alpha = 0.58f) else ink.copy(alpha = 0.14f),
                                shape = CircleShape,
                            )
                            .clickable(enabled = !busyAction) { selectedStyle = style }
                            .testTag("lyrics_poster_style_${style.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = style.label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) ink else ink.copy(alpha = 0.78f),
                        )
                    }
                }
            }

            // Live poster preview viewport
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 370.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (isDark) Color.Black.copy(alpha = 0.28f) else ink.copy(alpha = 0.06f))
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = previewBitmap
                if (bmp != null && !bmp.isRecycled) {
                    val ratio = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.28f, 1.2f)
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "歌词海报预览",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(ratio),
                    )
                }
                if (rendering) {
                    Box(
                        modifier = Modifier
                            .padding(vertical = 72.dp)
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.2.dp,
                            color = Color.White,
                        )
                    }
                }
            }

            // Optional toggles row (Subtitles / Real Signal Chain watermark)
            if (hasAnySub || hasSignalSpec) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasAnySub) {
                        PosterOptionTogglePill(
                            label = when (subtitleMode) {
                                LyricSubtitleMode.BOTH -> "三行字幕"
                                LyricSubtitleMode.ROMANIZATION -> "显示音译"
                                LyricSubtitleMode.TRANSLATION -> "显示译文"
                            },
                            checked = includeSubtitle,
                            enabled = !busyAction,
                            isDark = isDark,
                            ink = ink,
                            muted = muted,
                            onClick = { includeSubtitle = !includeSubtitle },
                        )
                    }
                    if (hasSignalSpec) {
                        PosterOptionTogglePill(
                            label = "信号链规格水印",
                            checked = includeSignalChain,
                            enabled = !busyAction,
                            isDark = isDark,
                            ink = ink,
                            muted = muted,
                            onClick = { includeSignalChain = !includeSignalChain },
                        )
                    }
                }
            }

            // Bottom Save & Share actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(CircleShape)
                        .background(ink.copy(alpha = if (isDark) 0.13f else 0.085f))
                        .border(0.85.dp, ink.copy(alpha = 0.18f), CircleShape)
                        .clickable(enabled = !rendering && !busyAction && previewBitmap != null) {
                            val bmp = previewBitmap ?: return@clickable
                            val appCtx = context.applicationContext
                            busyAction = true
                            posterExportAppScope.launch {
                                try {
                                    val res = saveRenderedPosterToGallery(appCtx, bmp, song, selectedStyle)
                                    res.onSuccess { saved ->
                                        AppNoticeCenter.post("海报已保存至 ${saved.displayFolder}")
                                        if (scope.isActive) onCompleted()
                                    }.onFailure {
                                        AppNoticeCenter.post("海报保存失败，请重试", failure = true)
                                    }
                                } finally {
                                    if (scope.isActive) busyAction = false
                                }
                            }
                        }
                        .testTag("lyrics_poster_save_btn"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
                    Text("保存到相册", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = ink)
                }

                val shareAccent = if (isDark) Color(0xFF8DF5C6) else Color(0xFF0F7A4D)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(CircleShape)
                        .background(shareAccent.copy(alpha = if (isDark) 0.24f else 0.16f))
                        .border(0.85.dp, shareAccent.copy(alpha = 0.52f), CircleShape)
                        .clickable(enabled = !rendering && !busyAction && previewBitmap != null) {
                            val bmp = previewBitmap ?: return@clickable
                            busyAction = true
                            scope.launch {
                                try {
                                    val ok = shareRenderedPosterBitmap(context, bmp, song)
                                    if (ok) {
                                        onCompleted()
                                    } else if (isActive) {
                                        AppNoticeCenter.post("海报分享失败，请重试", failure = true)
                                    }
                                } finally {
                                    busyAction = false
                                }
                            }
                        }
                        .testTag("lyrics_poster_share_btn"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, tint = ink, modifier = Modifier.size(17.dp))
                    Text("分享海报", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = ink)
                }
            }
        }
    }
}

@Composable
private fun PosterOptionTogglePill(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    isDark: Boolean,
    ink: Color,
    muted: Color,
    onClick: () -> Unit,
) {
    val activeColor = if (isDark) Color(0xFF8DF5C6) else Color(0xFF0F7A4D)
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(
                if (checked) activeColor.copy(alpha = if (isDark) 0.18f else 0.13f)
                else ink.copy(alpha = 0.06f),
            )
            .border(
                width = 0.8.dp,
                color = if (checked) activeColor.copy(alpha = 0.48f) else ink.copy(alpha = 0.12f),
                shape = CircleShape,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (checked) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = activeColor, modifier = Modifier.size(13.dp))
        }
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (checked) activeColor else muted,
        )
    }
}
