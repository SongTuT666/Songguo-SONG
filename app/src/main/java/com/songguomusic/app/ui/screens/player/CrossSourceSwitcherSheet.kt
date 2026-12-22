package com.songguomusic.app.ui.screens.player

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.CrossSourceMatchCandidate
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioSourceLabel
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.CommentGlassBackground
import com.songguomusic.app.ui.components.CommentsGlassSheet
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalReferenceMenuSheetExpansion
import com.songguomusic.app.ui.components.MusicSourceMark
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SourceModalSheet
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.liquidTouchLight
import com.songguomusic.app.ui.components.playbackGlassForegroundColor
import com.songguomusic.app.ui.components.rememberGlassPanelMotion
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.ui.theme.songTextColor
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val SwitcherPrimaryText: Color
    @Composable get() = playbackGlassForegroundColor(SoftLiquidPearlWhite.copy(alpha = 0.98f))
private val SwitcherSecondaryText: Color
    @Composable get() = playbackGlassForegroundColor(SoftLiquidPearlWhite.copy(alpha = 0.78f))
private val SwitcherDivider: Color
    @Composable get() = playbackGlassForegroundColor(SoftLiquidPearlWhite.copy(alpha = 0.18f))

/**
 * Bottom-anchored Liquid Glass cross-source audio switcher sheet sharing the exact presentation,
 * live backdrop lens, drag-to-dismiss, and source-morph motion language as the Comments sheet.
 */
@Composable
internal fun CrossSourceSwitcherSheet(
    song: Song,
    glassColor: Color,
    viewModel: NowPlayingViewModel,
    onDismiss: () -> Unit,
) {
    val panelMotion = rememberGlassPanelMotion(returnKey = "audio-source:${song.stableKey}")
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val switching by viewModel.audioSourceSwitching.collectAsStateWithLifecycle()
    val cardShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)

    var queryText by remember(song.stableKey) {
        mutableStateOf("${song.title} ${song.artist}".trim())
    }
    var rememberMapping by remember(song.stableKey) { mutableStateOf(true) }
    var loading by remember(song.stableKey) { mutableStateOf(true) }
    var candidates by remember(song.stableKey) { mutableStateOf<List<CrossSourceMatchCandidate>>(emptyList()) }
    var searchNonce by remember(song.stableKey) { mutableIntStateOf(0) }
    var activeCandidateKey by remember(song.stableKey) { mutableStateOf<String?>(null) }
    var submitting by remember(song.stableKey) { mutableStateOf(false) }

    LaunchedEffect(song.stableKey, searchNonce) {
        loading = true
        val custom = if (searchNonce == 0) null else queryText.trim().takeIf(String::isNotBlank)
        candidates = try {
            viewModel.searchCrossSourceCandidates(customQuery = custom, expectedHostSong = song)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        loading = false
    }

    val dismissWithAnimation = {
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        panelMotion.dismiss { currentOnDismiss() }
    }

    val triggerSearch: () -> Unit = {
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        searchNonce += 1
    }

    SourceModalSheet(
        panelMotion = panelMotion,
        onDismissRequest = dismissWithAnimation,
        scrimColor = Color.Black.copy(alpha = 0.30f),
        title = "跨音源换源播放",
        focusContainerOnOpen = true,
        softInputAdjustMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
    ) {
        CommentsGlassSheet(
            shape = cardShape,
            heightFraction = 0.80f,
            glassColor = glassColor,
            footer = { backdrop ->
                CrossSourceSearchFooter(
                    value = queryText,
                    onValueChange = { queryText = it },
                    loading = loading,
                    glassColor = glassColor,
                    backdrop = backdrop,
                    onSearch = triggerSearch,
                )
            },
        ) {
            val primaryInk = SwitcherPrimaryText
            val secondaryInk = SwitcherSecondaryText
            val lightInk = playbackGlassForegroundColor(SoftLiquidPearlWhite) != SoftLiquidPearlWhite
            val accentGreen = if (lightInk) Color(0xFF0F7A4D) else Color(0xFF8DF5C6)
            val accentCyan = if (lightInk) Color(0xFF0A6696) else Color(0xFF8FE8FF)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("cross_source_switcher_sheet"),
            ) {
                // Header mirroring CommentSongHeader: 54dp artwork + title/artist + optional Restore pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 16.dp, top = 13.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkImage(
                        uri = song.albumArtUri,
                        modifier = Modifier.size(54.dp),
                        contentScale = ContentScale.Crop,
                        cornerRadius = 14.dp,
                        fallbackSeed = song.albumId,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            color = primaryInk,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = song.displayArtist,
                            color = secondaryInk,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (song.isUsingAlternateAudioSource) {
                        Spacer(Modifier.width(8.dp))
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(primaryInk.copy(alpha = 0.12f))
                                .border(0.75.dp, primaryInk.copy(alpha = 0.22f), CircleShape)
                                .clickable(enabled = !switching && !submitting) {
                                    submitting = true
                                    scope.launch {
                                        val error = try {
                                            viewModel.switchAudioSource(
                                                candidate = null,
                                                rememberForTrack = true,
                                                expectedHostStableKey = song.stableKey,
                                            )
                                        } finally {
                                            submitting = false
                                        }
                                        if (error == null) {
                                            AppNoticeCenter.post("已恢复原音源：${song.source.displayName}")
                                            dismissWithAnimation()
                                        } else {
                                            AppNoticeCenter.post(error, failure = true)
                                        }
                                    }
                                }
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Restore,
                                contentDescription = "恢复原音源",
                                tint = primaryInk,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "恢复原源",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = primaryInk,
                            )
                        }
                    }
                }

                HorizontalDivider(color = SwitcherDivider)

                // Status & "记住本曲" toolbar mirroring CommentsToolbar rhythm
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val statusLine = when {
                        song.isUsingAlternateAudioSource ->
                            "歌单来源：${song.source.displayName} · 当前音频：${song.actualAudioSourceLabel ?: song.source.displayName}"
                        song.isTrial ->
                            "当前仅 30 秒试听 · 可选下方其他音源播放完整版"
                        else ->
                            "换源播放 · 当前原音源：${song.source.displayName}"
                    }
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (song.isTrial) {
                            if (lightInk) Color(0xFFB35C00) else Color(0xFFFFCF75)
                        } else {
                            secondaryInk
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (rememberMapping) accentGreen.copy(alpha = if (lightInk) 0.14f else 0.18f)
                                else primaryInk.copy(alpha = 0.08f),
                            )
                            .border(
                                width = 0.75.dp,
                                color = if (rememberMapping) accentGreen.copy(alpha = 0.50f) else primaryInk.copy(alpha = 0.14f),
                                shape = CircleShape,
                            )
                            .clickable { rememberMapping = !rememberMapping }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (rememberMapping) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = accentGreen,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Text(
                            text = "记住本曲",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = if (rememberMapping) accentGreen else secondaryInk,
                        )
                    }
                }

                // Candidate list filling remaining height above the floating bottom search pill
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    when {
                        loading -> {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(bottom = 54.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.1.dp,
                                    color = primaryInk.copy(alpha = 0.76f),
                                )
                                Text(
                                    text = "正在检索本地与已登录音源...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondaryInk,
                                )
                            }
                        }
                        candidates.isEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(horizontal = 24.dp)
                                    .padding(bottom = 54.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapHoriz,
                                    contentDescription = null,
                                    tint = secondaryInk.copy(alpha = 0.65f),
                                    modifier = Modifier.size(28.dp),
                                )
                                Text(
                                    text = "暂未找到可替代音源，可在下方精简关键词重搜",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondaryInk,
                                )
                            }
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(top = 2.dp, bottom = 84.dp),
                            ) {
                                itemsIndexed(
                                    items = candidates,
                                    key = { _, item -> item.stableCandidateKey },
                                    contentType = { _, _ -> "cross_source_candidate" },
                                ) { index, item ->
                                    val isBusyThis = (switching || submitting) && activeCandidateKey == item.stableCandidateKey
                                    CrossSourceCandidateRow(
                                        item = item,
                                        busy = isBusyThis,
                                        enabled = !switching && !submitting,
                                        lightInk = lightInk,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                        accentGreen = accentGreen,
                                        accentCyan = accentCyan,
                                        onSelect = {
                                            if (submitting || switching) return@CrossSourceCandidateRow
                                            keyboard?.hide()
                                            focusManager.clearFocus(force = true)
                                            submitting = true
                                            activeCandidateKey = item.stableCandidateKey
                                            scope.launch {
                                                val error = try {
                                                    viewModel.switchAudioSource(
                                                        candidate = item.candidateSong,
                                                        rememberForTrack = rememberMapping,
                                                        expectedHostStableKey = song.stableKey,
                                                    )
                                                } finally {
                                                    submitting = false
                                                    activeCandidateKey = null
                                                }
                                                if (error == null) {
                                                    AppNoticeCenter.post("已切换音频至 ${item.sourceLabel}")
                                                    dismissWithAnimation()
                                                } else {
                                                    AppNoticeCenter.post(error, failure = true)
                                                }
                                            }
                                        },
                                    )
                                    if (index < candidates.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 56.dp, end = 18.dp),
                                            color = SwitcherDivider,
                                            thickness = 0.7.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CrossSourceSearchFooter(
    value: String,
    onValueChange: (String) -> Unit,
    loading: Boolean,
    glassColor: Color,
    backdrop: CoverBackdrop,
    onSearch: () -> Unit,
) {
    val fieldHeight = 46.dp
    val composerShape = RoundedCornerShape(25.dp)
    val primaryInk = SwitcherPrimaryText
    val secondaryInk = SwitcherSecondaryText

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp)
            .clip(composerShape),
    ) {
        val source = backdrop.takeIf { it.geometrySignal != null && !it.layer.isReleased }
            ?: LocalGlassBackgroundBackdrop.current
        val dark = LocalReferenceMenuSheetExpansion.current?.sourceAppearanceDark() ?: LocalSongChromeDark.current
        CompositionLocalProvider(
            LocalGlassBackgroundBackdrop provides source,
            LocalCoverBackdrop provides source,
            LocalSongChromeDark provides dark,
        ) {
            val settled = if (LocalSongMotion.current.spatialMotionEnabled) ({ 1f }) else null
            CommentGlassBackground(composerShape, Modifier.matchParentSize(), glassColor, settled)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidTouchLight(composerShape)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(12.dp))
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = secondaryInk,
                modifier = Modifier.size(18.dp),
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = songTextColor(primaryInk),
                ),
                cursorBrush = Brush.verticalGradient(listOf(SoftLiquidActiveTint, SoftLiquidActiveTint)),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = "输入歌名或歌手搜索其他音源",
                                color = secondaryInk,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(fieldHeight)
                    .clip(RoundedCornerShape(21.dp))
                    .padding(horizontal = 10.dp),
            )
            Spacer(Modifier.width(5.dp))
            val enabled = value.isNotBlank() && !loading
            Box(
                modifier = Modifier
                    .height(fieldHeight)
                    .width(68.dp)
                    .clip(RoundedCornerShape(21.dp))
                    .background(
                        if (enabled) {
                            Brush.linearGradient(
                                listOf(
                                    lerp(SoftLiquidActiveTint, Color.White, 0.12f),
                                    SoftLiquidActiveTint.copy(alpha = 0.88f),
                                ),
                            )
                        } else {
                            Brush.linearGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.08f),
                                    Color.White.copy(alpha = 0.05f),
                                ),
                            )
                        },
                    )
                    .clickable(enabled = enabled, onClick = onSearch),
                contentAlignment = Alignment.Center,
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = primaryInk.copy(alpha = 0.82f),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(
                        text = "搜索",
                        color = primaryInk.copy(alpha = if (enabled) 0.96f else 0.36f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun CrossSourceCandidateRow(
    item: CrossSourceMatchCandidate,
    busy: Boolean,
    enabled: Boolean,
    lightInk: Boolean,
    primaryInk: Color,
    secondaryInk: Color,
    accentGreen: Color,
    accentCyan: Color,
    onSelect: () -> Unit,
) {
    val song = item.candidateSong
    val selectionKey = if (song.source == MusicSource.PLUGIN) {
        "plugin:${song.pluginId.orEmpty()}"
    } else {
        "builtin:${song.source.name}"
    }
    val rowHighlight = if (item.isCurrentlyActive) {
        accentGreen.copy(alpha = if (lightInk) 0.10f else 0.14f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowHighlight)
            .clickable(enabled = enabled, onClick = onSelect)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MusicSourceMark(
            selection = selectionKey,
            modifier = Modifier.size(26.dp),
            contentDescription = item.sourceLabel,
            transparentBackground = true,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val badgeText = when {
                    item.isCurrentlyActive -> "当前"
                    song.isLocal -> "本地无网"
                    item.isLoggedInSource -> "已登录"
                    else -> null
                }
                if (badgeText != null) {
                    val badgeColor = if (item.isCurrentlyActive || song.isLocal) accentGreen else accentCyan
                    Text(
                        text = badgeText,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeColor,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeColor.copy(alpha = if (lightInk) 0.14f else 0.18f))
                            .padding(horizontal = 6.dp, vertical = 1.5.dp),
                    )
                }
            }
            val meta = buildList {
                add(item.sourceLabel)
                if (song.artist.isNotBlank()) add(song.artist)
                if (song.durationMs > 0L) add(formatCandidateDuration(song.durationMs))
                item.durationDiffMs?.takeIf { it > 4_000L }?.let { diff ->
                    add("时长差${abs(diff / 1000L)}s")
                }
            }.joinToString(" · ")
            Text(
                text = meta,
                style = MaterialTheme.typography.labelMedium,
                color = secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = primaryInk,
            )
        } else if (item.isCurrentlyActive) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "当前音源",
                tint = accentGreen,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun formatCandidateDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}
