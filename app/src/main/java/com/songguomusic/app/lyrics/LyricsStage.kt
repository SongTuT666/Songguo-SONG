package com.songguomusic.app.lyrics

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import com.songguomusic.app.data.model.LyricLine
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import com.songguomusic.app.LocalDisplayRefreshRatePreference
import com.songguomusic.app.R
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.MAX_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.data.prefs.MIN_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.displayMaxRefreshRateHz
import com.songguomusic.app.lyrics.alignment.AlignedPage
import com.songguomusic.app.player.AudioVisualFeatures
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import com.songguomusic.app.ui.components.PlaybackMusicSourceMark
import com.songguomusic.app.ui.components.ReferenceButtonCardBackground
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.songguomusic.app.ui.components.QueueListIcon
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.catalog.catalogArtistLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlin.math.abs

private val LyricsActionSlotSize = 42.dp
private val LyricsActionGlyphSize = 25.dp
// Use HighQuality + ICU Phrase word breaking (never Strategy.Balanced) so CJK words
// like "女孩" or "心动" are never chopped in half to force equal-width rows.
internal val lyricBreaks = LineBreak(
    strategy = LineBreak.Strategy.HighQuality,
    strictness = LineBreak.Strictness.Normal,
    wordBreak = LineBreak.WordBreak.Phrase,
)

internal val LyricsStageTopPadding = 12.dp
internal val LyricsStageHeaderHeight = 58.dp

internal data class PlayerTimingControls(
    val globalMs: Long,
    val canAlign: Boolean,
    val acousticRefinementEnabled: Boolean = true,
    val acousticSummaryBadge: String? = null,
    val onAcousticRefinementChange: ((Boolean) -> Unit)? = null,
    val dryVocalStemAvailable: Boolean = false,
    val dryVocalEnhancementEnabled: Boolean = true,
    val dryVocalActiveBadge: String? = null,
    val onDryVocalEnhancementChange: ((Boolean) -> Unit)? = null,
    val segments: List<LyricOffsetSegment> = emptyList(),
    val currentLineAnchorMs: () -> Long = { 0L },
    val adjustSegment: ((fromTimeMs: Long, delta: Long?) -> Unit)? = null,
    val clearSegments: (() -> Unit)? = null,
    val livePreviewLine: (() -> LyricLine?)? = null,
    val livePreviewPositionExactMs: (() -> Double)? = null,
    val adjust: (global: Boolean, delta: Long?) -> Unit,
)
internal data class PronunciationControls(
    val available: Boolean,
    val hasTranslation: Boolean,
    val mode: com.songguomusic.app.data.model.LyricSubtitleMode,
    val onSelectMode: (com.songguomusic.app.data.model.LyricSubtitleMode) -> Unit,
) {
    val selected: Boolean get() = mode == com.songguomusic.app.data.model.LyricSubtitleMode.ROMANIZATION
}

/** Only active ink and the optional resting indicator sample the high frequency clock. */
@Composable
internal fun LyricsStage(
    song: Song?,
    score: PlayerLyricScore?,
    alignment: AlignedPage?,
    timing: PlayerTimingControls,
    vocalGain: (Double) -> Float,
    bridge: PlayerLyricBridge,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    settingsEnabled: Boolean = true,
    offsetMs: Long = 0L,
    fontSizeSp: Float = 26f,
    showTranslation: Boolean = true,
    subtitleMode: com.songguomusic.app.data.model.LyricSubtitleMode = com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION,
    glassColor: Color = Color(0xFF2B3540),
    onSeek: (Long) -> Unit = {},
    onFontSizeChange: (Float) -> Unit = {},
    onShowTranslationChange: (Boolean) -> Unit = {},
    onSubtitleModeChange: (com.songguomusic.app.data.model.LyricSubtitleMode) -> Unit = {},
    onOpenQueue: () -> Unit = {},
    onRequestArtwork: () -> Unit = {},
    isPlaying: Boolean = false,
    lyricPositionMs: () -> Long = { 0L },
    lyricPositionExactMs: (() -> Double)? = null,
    bodyModifier: Modifier = Modifier,
    bodySongKey: String? = song?.stableKey,
    trackTravel: () -> Float = { 0f },
    matchControls: LyricMatchControls? = null,
    desktopLyricsControls: DesktopLyricsQuickControls? = null,
    audioEnergyFlow: StateFlow<AudioVisualFeatures>? = null,
    paletteColors: List<Color> = emptyList(),
    realStreamInfo: com.songguomusic.app.player.RealAudioStreamInfo? = null,
) {
    val document = score?.document
    val hasTranslation = score?.hasTranslation == true
    val effectiveSubtitleMode = score?.effectiveSubtitleMode(subtitleMode) ?: subtitleMode
    val pronunciation = PronunciationControls(
        available = document?.hasRomanization == true,
        hasTranslation = hasTranslation,
        mode = effectiveSubtitleMode,
        onSelectMode = onSubtitleModeChange,
    )
    SideEffect {
        if (settingsEnabled && bodySongKey == song?.stableKey) {
            bridge.subtitleChoice(
                bodySongKey,
                effectiveSubtitleMode == com.songguomusic.app.data.model.LyricSubtitleMode.ROMANIZATION,
            )
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("lyrics_stage")
            .padding(top = LyricsStageTopPadding),
    ) {
        LyricsSongHeader(
            song = song,
            showTranslation = showTranslation,
            offsetMs = offsetMs,
            fontSizeSp = fontSizeSp,
            glassColor = glassColor,
            settingsEnabled = settingsEnabled,
            onShowTranslationChange = onShowTranslationChange,
            timing = timing,
            pronunciation = pronunciation,
            onFontSizeChange = onFontSizeChange,
            onOpenQueue = onOpenQueue,
            onRequestArtwork = onRequestArtwork,
            matchControls = matchControls,
            desktopLyricsControls = desktopLyricsControls,
        )

        Spacer(Modifier.height(8.dp))

        // LazyListState already restores the physical position. Restore its owner in the
        // same song and document scope so follow cannot undo it during Activity recreation.
        val browsing = key(bodySongKey, score?.browseKey) {
            rememberSaveable { mutableStateOf(false) }
        }
        val showBridge = bridge.rows != null && bridge.includes(song?.stableKey) && !browsing.value && settingsEnabled
        // Keep the incoming word solid as the ordinary list regains its surroundings.
        // This state lives outside the keyed song subtree, including during the title change.
        val motion = LocalSongMotion.current
        val retiring = motion.spatialMotionEnabled && settingsEnabled && !browsing.value &&
            bodySongKey != null && bridge.retiringContextFor == bodySongKey
        val surroundings = animateFloatAsState(
            if (showBridge || retiring) 0f else 1f,
            motion.optical(if (showBridge) 90 else if (retiring) 210 else 295),
            label = "lyricSurroundings",
        )
        LaunchedEffect(showBridge, bridge.rows) {
            if (showBridge) bridge.rows?.let { rows ->
                android.util.Log.i("SongLyricMix", "A=${bridge.fromMs} B=${bridge.toMs} " +
                    "lanes=${rows.a != null}/${rows.b != null} gains=${bridge.fromLevel}/${bridge.toLevel}")
            }
        }
        // Never crossfade two copies of a word. Only one surface owns the visible glyphs.
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (showBridge) 0f else 1f }) list@{
                if (score == null || score.document.lines.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(bodyModifier)
                            .testTag("lyrics_empty_artwork_return")
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClickLabel = "返回封面",
                                onClick = onRequestArtwork,
                            ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Column {
                            Text(
                                text = stringResource(if (loading) R.string.lyrics_loading else R.string.no_lyrics),
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 25.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (!loading) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = stringResource(R.string.no_lyrics_hint),
                                    color = Color.White.copy(alpha = 0.4f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    return@list
                }

                // Keep one header and one list. A new song starts from its own lyric anchor
                // rather than inheriting the old song's scroll position or browse gesture.
                key(bodySongKey, score.browseKey) {
                    LyricsFlow(
                        song = song,
                        score = score,
                        alignment = alignment?.takeIf { it.original === document },
                        vocalGain = vocalGain,
                        audioEnergyFlow = audioEnergyFlow,
                        paletteColors = paletteColors,
                        glassColor = glassColor,
                        realStreamInfo = realStreamInfo,
                        subtitleMode = effectiveSubtitleMode,
                        browsing = browsing,
                        offsetMs = offsetMs + timing.globalMs,
                        fontSizeSp = fontSizeSp,
                        showTranslation = showTranslation,
                        isPlaying = isPlaying,
                        lyricPositionMs = lyricPositionMs,
                        lyricPositionExactMs = lyricPositionExactMs,
                        trackTravel = trackTravel,
                        surroundings = { surroundings.value },
                        onSeek = onSeek,
                        onRequestArtwork = onRequestArtwork,
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .then(bodyModifier),
                    )
                }
            }
            if (showBridge) {
                PlayerBridgeLanes(bridge, fontSizeSp, showTranslation)
            }
        }
    }
}

@Composable
private fun LyricsSongHeader(
    song: Song?,
    showTranslation: Boolean,
    offsetMs: Long,
    fontSizeSp: Float,
    glassColor: Color,
    settingsEnabled: Boolean,
    onShowTranslationChange: (Boolean) -> Unit,
    timing: PlayerTimingControls,
    pronunciation: PronunciationControls,
    onFontSizeChange: (Float) -> Unit,
    onOpenQueue: () -> Unit,
    onRequestArtwork: () -> Unit,
    matchControls: LyricMatchControls? = null,
    desktopLyricsControls: DesktopLyricsQuickControls? = null,
) {
    // Keep the action slots intact; align their glyphs with the host's end gutter.
    val actionGlyphEndOffset = (LyricsActionSlotSize - LyricsActionGlyphSize) / 2
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(LyricsStageHeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LyricsTrackIdentity(song, onRequestArtwork)
        Spacer(Modifier.width(6.dp))
        LyricsSettingsAction(
            enabled = settingsEnabled,
            showTranslation = showTranslation,
            offsetMs = offsetMs,
            fontSizeSp = fontSizeSp,
            glassColor = glassColor,
            onShowTranslationChange = onShowTranslationChange,
            timing = timing,
            pronunciation = pronunciation,
            onFontSizeChange = onFontSizeChange,
            slotSize = LyricsActionSlotSize,
            matchControls = matchControls,
            desktopLyricsControls = desktopLyricsControls,
        )
        IconButton(onClick = onOpenQueue, modifier = Modifier.size(LyricsActionSlotSize)) {
            QueueListIcon(
                contentDescription = stringResource(R.string.queue_title),
                tint = SoftLiquidPearlWhite.copy(alpha = 0.78f),
                modifier = Modifier.size(LyricsActionGlyphSize).offset(x = actionGlyphEndOffset),
            )
        }
    }
}

/** One identity at a time. Actions to the right never move or change owners. */
@Composable
private fun RowScope.LyricsTrackIdentity(liveSong: Song?, onRequestArtwork: () -> Unit) {
    val motion = LocalSongMotion.current
    val latest by rememberUpdatedState(liveSong)
    var shown by remember { mutableStateOf(liveSong) }
    val travel = remember { Animatable(0f) }
    val live = shown?.stableKey == liveSong?.stableKey
    val song = if (live) liveSong else shown
    if (live) SideEffect { shown = liveSong }
    LaunchedEffect(liveSong?.stableKey, motion) {
        if (!motion.animationsEnabled || shown == null || latest == null) {
            shown = latest
            travel.snapTo(0f)
            return@LaunchedEffect
        }
        if (shown?.stableKey != latest?.stableKey) {
            val remaining = (1f - abs(travel.value)).coerceIn(0f, 1f)
            if (remaining > 0f) {
                travel.animateTo(if (travel.value > 0f) 1f else -1f, motion.optical((140 * remaining).toInt()))
            }
            shown = latest
            travel.snapTo(1f)
        }
        if (travel.value != 0f) travel.animateTo(0f, motion.optical(305))
    }
    Row(
        Modifier.weight(1f).graphicsLayer {
            val phase = travel.value.coerceIn(-1f, 1f)
            alpha = 1f - phase * phase
            translationY = phase * 11.dp.toPx()
            transformOrigin = TransformOrigin(0f, .5f)
            scaleX = 1f - abs(phase) * .035f
            scaleY = scaleX
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkImage(
            uri = song?.albumArtUri,
            contentScale = ContentScale.Crop,
            cornerRadius = 10.dp,
            fallbackSeed = song?.albumId ?: 0,
            usePreparedPlayerArtwork = true,
            usePreparedMiniPlayerThumbnail = true,
            modifier = Modifier
                .size(50.dp)
                .testTag("lyrics_header_artwork")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "返回封面",
                    onClick = onRequestArtwork,
                ),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song?.title ?: "未在播放",
                color = Color.White.copy(alpha = 0.88f),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().songMetadataMarquee(),
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song?.displayArtist.orEmpty(),
                    color = Color.White.copy(alpha = 0.64f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                        .catalogArtistLink(liveSong.takeIf { live })
                        .songMetadataMarquee(),
                )
                if (song != null) {
                    Spacer(Modifier.width(4.dp))
                    PlaybackMusicSourceMark(
                        song = song,
                        modifier = Modifier.size(12.dp).testTag("lyrics_player_source_mark"),
                    )
                }
                if (song?.requiresVipBadge() == true) {
                    Spacer(Modifier.width(5.dp))
                    SongVipBadge(song = song)
                }
            }
        }
    }
}

internal val LYRICS_FONT_SIZE_STEPS = listOf(18f, 22f, 26f, 30f)
internal const val CURRENT_LYRIC_SIZE_RATIO = 1.14f

internal fun previousLyricsFontSize(current: Float): Float =
    LYRICS_FONT_SIZE_STEPS.lastOrNull { it < current - 0.01f }
        ?: MIN_LYRICS_FONT_SIZE_SP

internal fun nextLyricsFontSize(current: Float): Float =
    LYRICS_FONT_SIZE_STEPS.firstOrNull { it > current + 0.01f }
        ?: MAX_LYRICS_FONT_SIZE_SP

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LyricsFlow(
    song: Song?,
    score: PlayerLyricScore,
    alignment: AlignedPage?,
    vocalGain: (Double) -> Float,
    audioEnergyFlow: StateFlow<AudioVisualFeatures>?,
    paletteColors: List<Color>,
    glassColor: Color,
    realStreamInfo: com.songguomusic.app.player.RealAudioStreamInfo?,
    subtitleMode: com.songguomusic.app.data.model.LyricSubtitleMode,
    browsing: MutableState<Boolean>,
    offsetMs: Long,
    fontSizeSp: Float,
    showTranslation: Boolean,
    isPlaying: Boolean,
    lyricPositionMs: () -> Long,
    lyricPositionExactMs: (() -> Double)?,
    trackTravel: () -> Float,
    surroundings: () -> Float,
    onSeek: (Long) -> Unit,
    onRequestArtwork: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    // Keep gesture, scroll and row identities tied to the original sheet across asynchronous updates.
    val document = score.document
    val timeline = alignment?.timeline ?: score.timeline
    val rows = alignment?.display?.lines ?: document.lines
    // Only this derivedStateOf observes the frame clock. Derive focusIndex separately so
    // LyricsFlow itself only recomposes on focus changes, while individual rows observe their own section.
    val intervalState = remember(timeline, lyricPositionMs) {
        derivedStateOf(structuralEqualityPolicy()) { timeline.at(lyricPositionMs()) }
    }
    val currentIndex by remember(intervalState) {
        derivedStateOf { intervalState.value.focusIndex }
    }
    LaunchedEffect(rows) {
        val counts = rows.groupingBy { it.timingSource }.eachCount()
        android.util.Log.i("SongLyricSheet", counts.toString())
    }
    val browseKey = score.browseKey
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex)
    val followMotion = remember(browseKey) { LyricsFollowMotion() }
    var manualBrowse by browsing
    var selectedIndices by remember(browseKey) { mutableStateOf<Set<Int>>(emptySet()) }
    val selectionMode = selectedIndices.isNotEmpty()
    var showSharePosterSheet by remember(browseKey) { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val actionScope = rememberCoroutineScope()
    BackHandler(enabled = selectionMode) {
        selectedIndices = emptySet()
    }
    val userScrollConnection = remember(browseKey) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f && !manualBrowse) {
                    followMotion.takeOver(listState)
                    manualBrowse = true
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(manualBrowse, selectionMode, browseKey, motion) {
        if (manualBrowse || selectionMode) followMotion.closeWave(motion)
    }
    val roman = subtitleMode == com.songguomusic.app.data.model.LyricSubtitleMode.ROMANIZATION
    LaunchedEffect(currentIndex, manualBrowse, selectionMode, browseKey, motion, fontSizeSp, showTranslation, subtitleMode) {
        if (!manualBrowse && !selectionMode) {
            val viewport = snapshotFlow { listState.layoutInfo }
                .filter { it.viewportSize.height > 0 }
                .first()
            val anchor = lyricViewportAnchor(viewport.viewportStartOffset, viewport.viewportEndOffset)
            followMotion.follow(listState, currentIndex.coerceIn(rows.indices), -anchor, motion, isPlaying, timeline.interval(currentIndex))
        }
    }
    LaunchedEffect(manualBrowse, selectionMode, isPlaying, browseKey) {
        if (!manualBrowse || selectionMode || !isPlaying) return@LaunchedEffect
        snapshotFlow { lyricBrowseReturnDelayMs(manualBrowse, isPlaying, listState.isScrollInProgress) }
            .collectLatest { waitMs ->
                if (waitMs != null) {
                    delay(waitMs)
                    if (!listState.isScrollInProgress) manualBrowse = false
                }
            }
    }
    val returnToLive = remember(followMotion, browsing) {
        {
            followMotion.reset()
            browsing.value = false
        }
    }

    val browseFocusState = remember(listState, followMotion) {
        derivedStateOf {
            if (!manualBrowse) return@derivedStateOf null
            val info = listState.layoutInfo
            val anchor = lyricViewportAnchor(info.viewportStartOffset, info.viewportEndOffset)
            info.visibleItemsInfo.minByOrNull { item ->
                abs(item.offset + followMotion.rowOffsetPx(item.index) - anchor)
            }?.index
        }
    }
    val reservedFontSize = fontSizeSp * CURRENT_LYRIC_SIZE_RATIO
    val followIsLive = isPlaying && !manualBrowse && motion.spatialMotionEnabled
    val typeMotion = remember(motion, followIsLive) {
        if (followIsLive) lyricFocusSpring(motion) else lyricFollowSpec(motion)
    }
    val interlude = remember(intervalState) {
        derivedStateOf(structuralEqualityPolicy()) { intervalState.value.interludeState }
    }
    val interludeActive = !manualBrowse && !selectionMode && isPlaying &&
        interlude.value != null && interlude.value?.kind != LyricRest.END
    val interludeEnergy = remember(browseKey) { mutableFloatStateOf(0f) }
    LaunchedEffect(audioEnergyFlow, interludeActive) {
        if (!interludeActive || audioEnergyFlow == null) {
            interludeEnergy.floatValue = 0f
            return@LaunchedEffect
        }
        audioEnergyFlow.collect { features ->
            interludeEnergy.floatValue = features.energy.coerceIn(0f, 1f)
        }
    }
    val lineStyle = LocalTextStyle.current.copy(
        color = Color.White, fontSize = reservedFontSize.sp, fontWeight = FontWeight.Bold,
        lineHeight = (reservedFontSize * 1.24f).sp, textAlign = TextAlign.Start,
        lineBreak = lyricBreaks,
    )
    val refreshPref = LocalDisplayRefreshRatePreference.current
    val hostView = LocalView.current
    val activeLyricHighHz = remember(hostView, refreshPref) {
        if (android.os.Build.VERSION.SDK_INT >= 35 &&
            refreshPref != DisplayRefreshRatePreference.POWER_SAVING_60
        ) {
            displayMaxRefreshRateHz(hostView).toFloat().takeIf { it > 60f } ?: 0f
        } else 0f
    }
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    BoxWithConstraints(
        modifier
            .testTag("lyrics_scroll")
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = "返回封面",
                onClick = onRequestArtwork,
            ),
    ) {
        val rowWidthPx = constraints.maxWidth
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val edge = 18.dp.toPx().coerceAtMost(size.height * .25f)
                    val topRect = androidx.compose.ui.geometry.Rect(0f, 0f, size.width, edge)
                    val bottomTop = (size.height - edge).coerceAtLeast(edge)
                    val bottomRect = androidx.compose.ui.geometry.Rect(0f, bottomTop, size.width, size.height)
                    val topMask = Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black,
                        startY = 0f,
                        endY = edge,
                    )
                    val bottomMask = Brush.verticalGradient(
                        0f to Color.Black,
                        1f to Color.Transparent,
                        startY = bottomTop,
                        endY = size.height,
                    )
                    val edgePaint = androidx.compose.ui.graphics.Paint()
                    val travelRangePx = 72.dp.toPx()
                    val liftPadPx = 10.dp.toPx()
                    onDrawWithContent {
                        if (edge <= 0.5f || bottomTop <= edge) {
                            drawContent()
                            return@onDrawWithContent
                        }
                        val info = listState.layoutInfo
                        val items = info.visibleItemsInfo
                        var needsTopFade = false
                        var needsBottomFade = false
                        if (items.isNotEmpty()) {
                            val viewportStart = info.viewportStartOffset
                            val travelPad = travelRangePx * trackTravel().coerceIn(0f, 1f)
                            for (i in items.indices) {
                                val item = items[i]
                                val rowY = (item.offset - viewportStart) + followMotion.rowOffsetPx(item.index)
                                if (rowY - liftPadPx < edge) needsTopFade = true
                                if (rowY + item.size + travelPad + liftPadPx > bottomTop) needsBottomFade = true
                                if (needsTopFade && needsBottomFade) break
                            }
                        }
                        // Skip edge masks completely whenever no visible row enters the 18 dp fade strips.
                        if (!needsTopFade && !needsBottomFade) {
                            drawContent()
                            return@onDrawWithContent
                        }
                        // Draw middle rows directly to the main framebuffer (each row owns its own
                        // graphicsLayer RenderNode, so Skia quick-rejects non-edge rows) and isolate
                        // only the active 18 dp edge strips with tiny saveLayers instead of a 12 MB
                        // full-viewport offscreen FBO on every 120 Hz frame.
                        val middleTop = if (needsTopFade) edge else 0f
                        val middleBottom = if (needsBottomFade) bottomTop else size.height
                        clipRect(
                            left = 0f, top = middleTop, right = size.width, bottom = middleBottom,
                        ) {
                            this@onDrawWithContent.drawContent()
                        }
                        val canvas = drawContext.canvas
                        if (needsTopFade) {
                            canvas.saveLayer(topRect, edgePaint)
                            try {
                                clipRect(
                                    left = 0f, top = 0f, right = size.width, bottom = edge,
                                ) {
                                    this@onDrawWithContent.drawContent()
                                    drawRect(
                                        brush = topMask,
                                        topLeft = androidx.compose.ui.geometry.Offset.Zero,
                                        size = topRect.size,
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            } finally {
                                canvas.restore()
                            }
                        }
                        if (needsBottomFade) {
                            canvas.saveLayer(bottomRect, edgePaint)
                            try {
                                clipRect(
                                    left = 0f, top = bottomTop, right = size.width, bottom = size.height,
                                ) {
                                    this@onDrawWithContent.drawContent()
                                    drawRect(
                                        brush = bottomMask,
                                        topLeft = bottomRect.topLeft,
                                        size = bottomRect.size,
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            } finally {
                                canvas.restore()
                            }
                        }
                    }
                }
                .pointerInput(followMotion) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        followMotion.contact(down.position.y)
                    }
                }
                .nestedScroll(userScrollConnection),
            contentPadding = PaddingValues(
                top = maxHeight * LYRICS_ANCHOR_FRACTION,
                bottom = maxHeight * (1f - LYRICS_ANCHOR_FRACTION),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(
                items = rows,
                key = { index, line -> "${line.timeMs}:$index" },
                contentType = { _, _ -> "lyric_line" },
            ) { index, line ->
                val section by remember(intervalState, index) {
                    derivedStateOf(structuralEqualityPolicy()) { intervalState.value.row(index) }
                }
                val rowAnchor = section.focusIndex
                val visualIndex = if (manualBrowse) browseFocusState.value ?: rowAnchor else rowAnchor
                val relativeIndex = if (visualIndex >= 0) index - visualIndex else Int.MAX_VALUE
                val playingLine = section.active
                val window = timeline.window(index)
                val credit = timeline.credit(index) && section.creditPolicy == CreditPolicy.DIM
                val dim = !manualBrowse && (credit || section.rest)
                val align = if (line.isDuet) TextAlign.End else TextAlign.Start
                val tapAction = resolveLyricLineTap(manualBrowse, index, visualIndex)
                val seekPosition = if (tapAction == LyricLineTapAction.SEEK_TO_HIGHLIGHTED && line.text.isNotBlank()) {
                    lyricSeekPosition(line.sungStartMs, offsetMs)
                } else {
                    null
                }
                // Reserve the emphasized text's bounds in both states. Only drawing changes,
                // so line wrapping, browsing anchors and the playback controls cannot jump.
                // Clamp distance outside -2..2 so off-focus rows never restart transitions on every tick.
                val focusDistance = if (relativeIndex == Int.MAX_VALUE) 3 else relativeIndex.coerceIn(-3, 3)
                val singing = playingLine && !manualBrowse
                val focused = focusDistance == 0 && !dim
                val lyricScale = animateFloatAsState(
                    when {
                        focused -> 1f
                        singing -> .946f
                        else -> 1f / CURRENT_LYRIC_SIZE_RATIO
                    }, typeMotion, visibilityThreshold = .002f, label = "currentLyricSize",
                )
                val preEntry by remember(dim, focusDistance, interlude, lyricPositionMs) {
                    derivedStateOf(structuralEqualityPolicy()) {
                        if (!dim || focusDistance != 0) false else {
                            val restEnd = interlude.value?.endMs ?: 0L
                            restEnd > 0L && (restEnd - lyricPositionMs()) in 0L..1_550L
                        }
                    }
                }
                val lyricAlpha = animateFloatAsState(
                    when {
                        selectionMode -> if (index in selectedIndices) 1f else .30f
                        manualBrowse -> if (focusDistance == 0) 1f else lyricLineAlpha(focusDistance).coerceAtLeast(.34f)
                        credit -> .28f
                        singing -> if (line.isBackground) .86f else 1f
                        dim -> if (focusDistance == 0) {
                            // Gently warm upcoming row right before vocal entry so eyes lock onto the first word.
                            if (preEntry) .62f else .44f
                        } else lyricLineAlpha(focusDistance)
                        focusDistance == 0 -> .64f
                        else -> lyricLineAlpha(focusDistance)
                    }, motion.optical(220), label = "currentLyricLight",
                )
                val lyricLift = animateFloatAsState(
                    when {
                        !focused || manualBrowse || selectionMode || !motion.spatialMotionEnabled -> 0f
                        followIsLive -> -3f
                        else -> -2f
                    }, typeMotion, visibilityThreshold = .002f, label = "currentLyricLift",
                )
                val rowSelected = index in selectedIndices
                val isAboveFocus = visualIndex >= 0 && index < visualIndex
                val bgExpanded = if (!line.isBackground) {
                    true
                } else {
                    remember(line, window, playingLine, manualBrowse, selectionMode, rowSelected, isAboveFocus, lyricPositionMs) {
                        derivedStateOf(structuralEqualityPolicy()) {
                            isBackgroundVocalExpanded(
                                line = line,
                                positionMs = lyricPositionMs(),
                                singStartMs = window?.start ?: line.sungStartMs,
                                singEndMs = window?.end,
                                playingLine = playingLine,
                                manualBrowse = manualBrowse,
                                selectionMode = selectionMode,
                                selected = rowSelected,
                                isAboveFocus = isAboveFocus,
                            )
                        }
                    }.value
                }
                val rowVerticalPad = if (line.isBackground) 8.dp else 14.dp
                val bgTransformOrigin = TransformOrigin(if (line.isDuet) 1f else 0f, 0.5f)
                AnimatedVisibility(
                    visible = bgExpanded,
                    enter = if (line.isBackground && motion.spatialMotionEnabled) {
                        expandVertically(
                            animationSpec = motion.spatialSpring(dampingRatio = 0.86f, stiffness = 280f),
                            expandFrom = Alignment.Top,
                        ) + fadeIn(motion.optical(240)) + scaleIn(
                            motion.optical(260),
                            initialScale = 0.94f,
                            transformOrigin = bgTransformOrigin,
                        )
                    } else {
                        fadeIn(motion.optical(0))
                    },
                    exit = if (line.isBackground && motion.spatialMotionEnabled) {
                        shrinkVertically(
                            animationSpec = motion.spatialSpring(dampingRatio = 0.90f, stiffness = 240f),
                            shrinkTowards = Alignment.Top,
                        ) + fadeOut(motion.optical(280)) + scaleOut(
                            motion.optical(260),
                            targetScale = 0.94f,
                            transformOrigin = bgTransformOrigin,
                        )
                    } else {
                        fadeOut(motion.optical(0))
                    },
                ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            // A short stagger belongs to the incoming sentence and
                            // its translation together. Normal following stays intact.
                            val entry = trackTravel().coerceIn(0f, 1f)
                            val lag = (index - rowAnchor.coerceAtLeast(0)).coerceIn(0, 4) * .055f
                            val local = (entry / (1f - lag)).coerceAtMost(1f)
                            val extra = local - entry
                            translationY = followMotion.rowOffsetPx(index) + 72.dp.toPx() * extra
                            val arrival = if (entry == 0f || lag == 0f) 1f else
                                ((1f - local * local) / (1f - entry * entry).coerceAtLeast(.001f)).coerceIn(0f, 1f)
                            alpha = if (manualBrowse || selectionMode || playingLine || index == rowAnchor) arrival
                                else arrival * surroundings().coerceIn(0f, 1f)
                        }
                        .testTag(if (seekPosition == null) "lyrics_line_$index" else "lyrics_browse_seek_row_$index")
                        .semantics { selected = playingLine || rowSelected }
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = when {
                                selectionMode -> if (rowSelected) "取消选中这句歌词" else "选中这句歌词"
                                seekPosition == null -> "返回封面"
                                else -> "跳到这句歌词"
                            },
                            onLongClickLabel = "多选歌词复制或分享",
                            onLongClick = {
                                if (line.text.isNotBlank()) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (index in selectedIndices) {
                                        selectedIndices = selectedIndices - index
                                    } else if (selectedIndices.size < MAX_SHARE_LYRIC_LINES) {
                                        selectedIndices = selectedIndices + index
                                    } else {
                                        Toast.makeText(context, "最多同时选择 $MAX_SHARE_LYRIC_LINES 句歌词", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onClick = {
                                if (selectionMode) {
                                    if (line.text.isNotBlank()) {
                                        if (index in selectedIndices) {
                                            selectedIndices = selectedIndices - index
                                        } else if (selectedIndices.size < MAX_SHARE_LYRIC_LINES) {
                                            selectedIndices = selectedIndices + index
                                        } else {
                                            Toast.makeText(context, "最多同时选择 $MAX_SHARE_LYRIC_LINES 句歌词", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } else if (seekPosition == null) {
                                    onRequestArtwork()
                                } else {
                                    onSeek(seekPosition)
                                    returnToLive()
                                }
                            },
                        )
                        // Keep exact 0 dp horizontal padding at all times so selection never indents or shifts lyrics.
                        // Generous vertical breathing room keeps buoyant lift + soft halo unclipped.
                        .padding(vertical = rowVerticalPad),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.Start,
                    ) {
                    val hasRuby = line.rubySpans.isNotEmpty()
                    val effectiveLineStyle = remember(lineStyle, align, line.isBackground, fontSizeSp, hasRuby) {
                        val baseSize = if (line.isBackground) fontSizeSp * .84f else reservedFontSize
                        lineStyle.copy(
                            textAlign = align,
                            fontSize = if (line.isBackground) baseSize.sp else lineStyle.fontSize,
                            lineHeight = when {
                                hasRuby -> (baseSize * 1.48f).sp
                                line.isBackground -> (fontSizeSp * 1.06f).sp
                                else -> lineStyle.lineHeight
                            },
                        )
                    }
                    val displayLine = remember(line, rowWidthPx, effectiveLineStyle) {
                        formatLyricDisplayLine(line, rowWidthPx, textMeasurer, effectiveLineStyle)
                    }
                    WordTimedLyricText(
                        line = displayLine,
                        active = playingLine,
                        singStartMs = window?.start ?: line.timeMs,
                        singEndMs = window?.end,
                        vocalGain = vocalGain,
                        enhanced = !manualBrowse,
                        preparation = if (followIsLive) section.preparation else null,
                        lyricPositionMs = lyricPositionMs,
                        lyricPositionExactMs = lyricPositionExactMs,
                        style = effectiveLineStyle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (hasRuby) Modifier.padding(top = 6.dp) else Modifier)
                            .then(
                                if (playingLine && isPlaying && motion.animationsEnabled && activeLyricHighHz > 60f) {
                                    Modifier.preferredFrameRate(activeLyricHighHz)
                                } else Modifier
                            )
                            .graphicsLayer {
                            scaleX = lyricScale.value.coerceAtMost(1f)
                            scaleY = lyricScale.value.coerceAtMost(1.04f)
                            alpha = lyricAlpha.value
                            translationY = lyricLift.value.dp.toPx()
                            // Multi-pass Canvas fallback on API 26-32 brightens when ModulateAlpha
                            // pushes partial opacity into two SrcOver passes; isolate only then.
                            compositingStrategy = if (playingLine &&
                                android.os.Build.VERSION.SDK_INT < 33 &&
                                lyricAlpha.value < 0.999f
                            ) {
                                CompositingStrategy.Offscreen
                            } else {
                                CompositingStrategy.ModulateAlpha
                            }
                            transformOrigin = TransformOrigin(if (line.isDuet) 1f else 0f, 0.5f)
                        },
                    )
                    if (showTranslation) {
                        val subs = line.playerSubtitles(
                            mode = subtitleMode,
                            hasTranslation = score.hasTranslation,
                            hasRomanization = document.hasRomanization,
                        )
                        if (!subs.isEmpty) {
                            val subtitleAlpha = animateFloatAsState(
                                targetValue = when {
                                    selectionMode -> if (index in selectedIndices) 0.80f else 0.24f
                                    singing && !manualBrowse -> if (line.isBackground) 0.66f else 0.82f
                                    focused -> 0.66f
                                    else -> (lyricAlpha.value * 0.72f).coerceIn(0.16f, 0.34f)
                                },
                                animationSpec = motion.optical(220),
                                label = "lyricSubtitleAlpha",
                            )
                            val dualMode = subs.romanization != null && subs.translation != null
                            subs.romanization?.let { romaText ->
                                Text(
                                    text = romaText,
                                    style = LocalTextStyle.current.copy(lineBreak = lyricBreaks),
                                    color = Color.White,
                                    fontSize = (fontSizeSp * if (dualMode) 0.54f else 0.62f).coerceAtLeast(13f).sp,
                                    fontWeight = if (singing || focused) FontWeight.Medium else FontWeight.Normal,
                                    lineHeight = (fontSizeSp * if (dualMode) 0.72f else 0.82f).sp,
                                    textAlign = align,
                                    softWrap = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp)
                                        .graphicsLayer {
                                            alpha = subtitleAlpha.value * if (dualMode) 0.84f else 1f
                                            translationY = lyricLift.value.dp.toPx()
                                            compositingStrategy = CompositingStrategy.ModulateAlpha
                                        },
                                )
                            }
                            subs.translation?.let { translation ->
                                Text(
                                    text = translation,
                                    style = LocalTextStyle.current.copy(lineBreak = lyricBreaks),
                                    color = Color.White,
                                    fontSize = (fontSizeSp * 0.62f).coerceAtLeast(14f).sp,
                                    fontWeight = if (singing || focused) FontWeight.Medium else FontWeight.Normal,
                                    lineHeight = (fontSizeSp * 0.82f).sp,
                                    textAlign = align,
                                    softWrap = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = if (dualMode) 3.dp else 5.dp)
                                        .graphicsLayer {
                                            alpha = subtitleAlpha.value
                                            translationY = lyricLift.value.dp.toPx()
                                            compositingStrategy = CompositingStrategy.ModulateAlpha
                                        },
                                )
                            }
                        }
                    }
                    }
                    // Clean right-edge checkmark overlay without shadow box or text indentation.
                    AnimatedVisibility(
                        visible = rowSelected,
                        modifier = Modifier.align(Alignment.CenterEnd),
                        enter = fadeIn(motion.optical(140)) + scaleIn(motion.optical(160), initialScale = 0.72f),
                        exit = fadeOut(motion.optical(110)) + scaleOut(motion.optical(110), targetScale = 0.72f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "已选中",
                            tint = SoftLiquidPearlWhite.copy(alpha = 0.92f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                }
            }
        }
        val rest = interlude.value
        if (!manualBrowse && !selectionMode && rest != null && rest.kind != LyricRest.END) {
            val animate = motion.animationsEnabled
            val dots = remember(rest, lyricPositionMs, animate) {
                derivedStateOf(structuralEqualityPolicy()) {
                    rest.indicatorAndCoalesce(if (animate) lyricPositionMs() else 0L, animate)
                }
            }
            val smoothedEnergy = remember(rest) { floatArrayOf(0f) }
            Canvas(Modifier.align(Alignment.TopEnd).size(44.dp, 28.dp).graphicsLayer {}.semantics {
                contentDescription = if (rest.kind == LyricRest.INTRO) "前奏" else "间奏"
            }) {
                val packed = dots.value
                val rawEnergy = if (animate) interludeEnergy.floatValue else 0f
                smoothedEnergy[0] += (rawEnergy - smoothedEnergy[0]) * 0.18f
                val pulse = smoothedEnergy[0].coerceIn(0f, 1f)
                val coalesce = ((packed ushr 24) and 255) / 255f
                val spacing = 10.dp.toPx() * (0.68f + 0.32f * coalesce)
                for (i in 0..2) {
                    val alphaInt = (packed ushr (8 * i)) and 255
                    val alphaF = alphaInt / 255f
                    if (alphaF <= 0.004f) continue
                    val dotCenter = center + Offset((i - 1) * spacing, 0f)
                    val radius = (2.35f + 0.85f * alphaF * pulse).dp.toPx()
                    if (pulse > 0.06f) {
                        drawCircle(
                            Color.White.copy(alpha = (alphaF * pulse * 0.24f).coerceIn(0f, 0.32f)),
                            radius * 1.85f,
                            dotCenter,
                        )
                    }
                    drawCircle(Color.White.copy(alpha = alphaF), radius, dotCenter)
                }
            }
        }
        // Feature 1: Standalone transparent liquid-glass browse time capsule at the reading focus line.
        val focusedBrowseLine = if (manualBrowse && !selectionMode) rows.getOrNull(browseFocusState.value ?: -1) else null
        val focusedBrowseSeekMs = focusedBrowseLine
            ?.takeIf { it.text.isNotBlank() }
            ?.let { lyricSeekPosition(it.sungStartMs, offsetMs) }
        var lastBrowseSeekMs by remember { mutableLongStateOf(0L) }
        if (focusedBrowseSeekMs != null) lastBrowseSeekMs = focusedBrowseSeekMs
        AnimatedVisibility(
            visible = manualBrowse && !selectionMode && focusedBrowseSeekMs != null,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(y = (maxHeight * LYRICS_ANCHOR_FRACTION - 16.dp).coerceAtLeast(52.dp)),
            enter = fadeIn(motion.optical(140)) + scaleIn(motion.optical(160), initialScale = 0.92f),
            exit = fadeOut(motion.optical(110)) + scaleOut(motion.optical(120), targetScale = 0.94f),
        ) {
            val targetMs = focusedBrowseSeekMs ?: lastBrowseSeekMs
            Box(
                modifier = Modifier
                    .testTag("lyrics_browse_time_pill")
                    .clip(CircleShape)
                    .clickable(
                        enabled = focusedBrowseSeekMs != null,
                        role = Role.Button,
                        onClickLabel = "跳转到当前预览歌词时间",
                    ) {
                        val seekMs = focusedBrowseSeekMs ?: return@clickable
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSeek(seekMs)
                        returnToLive()
                    },
                contentAlignment = Alignment.Center,
            ) {
                ReferenceButtonCardBackground(CircleShape, Modifier.matchParentSize())
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = SoftLiquidPearlWhite.copy(alpha = 0.94f),
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = formatLyricBrowseTime(targetMs),
                        color = SoftLiquidPearlWhite.copy(alpha = 0.96f),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
        // Feature 5: Minimal icon-only transparent liquid-glass multi-select bar (Copy / Share / Close).
        AnimatedVisibility(
            visible = selectionMode,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
            enter = fadeIn(motion.optical(160)) + slideInVertically(motion.optical(180)) { it / 2 },
            exit = fadeOut(motion.optical(130)) + slideOutVertically(motion.optical(140)) { it / 2 },
        ) {
            val orderedSelected = remember(selectedIndices, rows) {
                selectedIndices.sorted().mapNotNull { rows.getOrNull(it) }
            }
            Box(
                modifier = Modifier
                    .testTag("lyrics_selection_bar")
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                ReferenceButtonCardBackground(CircleShape, Modifier.matchParentSize())
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = {
                            if (copyLyricsToClipboard(
                                    context = context,
                                    song = song,
                                    lines = orderedSelected,
                                    includeSubtitle = showTranslation,
                                    subtitleMode = subtitleMode,
                                    hasTranslation = score.hasTranslation,
                                    hasRomanization = document.hasRomanization,
                                )
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                Toast.makeText(context, "已复制 ${orderedSelected.size} 句歌词", Toast.LENGTH_SHORT).show()
                                selectedIndices = emptySet()
                            }
                        },
                        enabled = orderedSelected.isNotEmpty(),
                        trackSource = false,
                        elasticTap = true,
                        modifier = Modifier.size(44.dp).testTag("lyrics_selection_copy"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制歌词",
                            tint = SoftLiquidPearlWhite,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            if (orderedSelected.isEmpty()) return@IconButton
                            showSharePosterSheet = true
                        },
                        enabled = orderedSelected.isNotEmpty(),
                        trackSource = false,
                        elasticTap = true,
                        modifier = Modifier.size(44.dp).testTag("lyrics_selection_share"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "分享歌词海报",
                            tint = SoftLiquidPearlWhite,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            showSharePosterSheet = false
                            selectedIndices = emptySet()
                        },
                        trackSource = false,
                        elasticTap = true,
                        modifier = Modifier.size(44.dp).testTag("lyrics_selection_close"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "取消选择",
                            tint = SoftLiquidPearlWhite.copy(alpha = 0.88f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            if (showSharePosterSheet && orderedSelected.isNotEmpty()) {
                LyricsShareSheet(
                    song = song,
                    lines = orderedSelected,
                    initialIncludeSubtitle = showTranslation,
                    subtitleMode = subtitleMode,
                    hasTranslation = score.hasTranslation,
                    hasRomanization = document.hasRomanization,
                    realStreamInfo = realStreamInfo,
                    paletteColors = paletteColors,
                    glassColor = glassColor,
                    onCompleted = {
                        showSharePosterSheet = false
                        selectedIndices = emptySet()
                    },
                    onDismiss = { showSharePosterSheet = false },
                )
            }
        }
        AnimatedVisibility(
            visible = manualBrowse && !selectionMode,
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(motion.optical(140)),
            exit = fadeOut(motion.optical(110)),
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .testTag("lyrics_return_to_current")
                    .clickable(
                        enabled = manualBrowse,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = returnToLive,
                    ),
                contentAlignment = Alignment.TopEnd,
            ) {
                // Match the header's visual column without moving the 48 dp touch target.
                Box(
                    modifier = Modifier.size(width = LyricsActionGlyphSize, height = LyricsActionSlotSize),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = "回到当前歌词",
                        tint = SoftLiquidPearlWhite,
                        modifier = Modifier.size(23.dp),
                    )
                }
            }
        }
    }
}

private const val MAX_SHARE_LYRIC_LINES = 8

private fun isCjkOrClauseChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x4E00..0x9FFF ||
        code in 0x3400..0x4DBF ||
        code in 0x3040..0x30FF ||
        code in 0xAC00..0xD7AF ||
        ch == '，' || ch == '、' || ch == '；' || ch == '。' || ch == '！' || ch == '？'
}

/**
 * Finds natural CJK inter-clause space break indices when a lyric line overflows [maxWidthPx].
 * Pure helper (also unit-testable with any width measurer) that keeps exact string length so every
 * [LyricWord] UTF-16 offset remains 100% preserved.
 */
internal fun selectCjkClauseBreakIndices(
    text: String,
    maxWidthPx: Float,
    measureSegmentWidth: (String) -> Float,
): IntArray {
    if (text.length < 6 || '\n' in text || maxWidthPx <= 0f) return IntArray(0)
    if (measureSegmentWidth(text) <= maxWidthPx) return IntArray(0)

    // Collect candidate inter-clause spaces where at least one neighboring non-space char is CJK.
    val candidates = ArrayList<Int>(4)
    var i = 1
    while (i < text.lastIndex) {
        if (text[i] == ' ' || text[i] == '\u3000') {
            var end = i
            while (end + 1 < text.lastIndex && (text[end + 1] == ' ' || text[end + 1] == '\u3000')) {
                end++
            }
            val leftChar = text[i - 1]
            val rightChar = text[end + 1]
            if (!leftChar.isWhitespace() && !rightChar.isWhitespace() &&
                (isCjkOrClauseChar(leftChar) || isCjkOrClauseChar(rightChar))
            ) {
                candidates += end
            }
            i = end + 1
        } else {
            i++
        }
    }
    if (candidates.isEmpty()) return IntArray(0)

    // First choice: a single clean break where BOTH halves fit on 1 line, closest to visual midpoint.
    var bestSingle = -1
    var bestBalance = Float.POSITIVE_INFINITY
    val totalLen = text.length.toFloat()
    for (idx in candidates) {
        val left = text.substring(0, idx).trimEnd()
        val right = text.substring(idx + 1).trimStart()
        if (left.isEmpty() || right.isEmpty()) continue
        if (measureSegmentWidth(left) <= maxWidthPx && measureSegmentWidth(right) <= maxWidthPx) {
            val balance = abs(idx / totalLen - 0.50f)
            if (balance < bestBalance) {
                bestBalance = balance
                bestSingle = idx
            }
        }
    }
    if (bestSingle >= 0) return intArrayOf(bestSingle)

    // Multi-clause fallback (3+ clauses): greedily break at the rightmost clause space that fits each row.
    val breaks = ArrayList<Int>(3)
    var rowStart = 0
    while (rowStart < text.length) {
        val tail = text.substring(rowStart).trimStart()
        if (tail.isEmpty() || measureSegmentWidth(tail) <= maxWidthPx) break
        var chosen = -1
        for (idx in candidates) {
            if (idx <= rowStart) continue
            val seg = text.substring(rowStart, idx).trim()
            if (seg.isNotEmpty() && measureSegmentWidth(seg) <= maxWidthPx) {
                chosen = idx
            } else if (chosen >= 0) {
                break
            }
        }
        if (chosen < 0) break
        breaks += chosen
        rowStart = chosen + 1
    }
    return breaks.toIntArray()
}

internal fun applyDisplayLineBreaks(line: LyricLine, breakIndices: IntArray): LyricLine {
    if (breakIndices.isEmpty()) return line
    val chars = line.text.toCharArray()
    for (idx in breakIndices) {
        if (idx in chars.indices && (chars[idx] == ' ' || chars[idx] == '\u3000')) {
            chars[idx] = '\n'
        }
    }
    val newText = String(chars)
    if (newText == line.text) return line
    if (line.words.isEmpty()) return line.copy(text = newText)
    var wordsChanged = false
    val newWords = line.words.map { w ->
        if (w.startChar in 0..newText.length && w.endChar in w.startChar..newText.length) {
            val expected = newText.substring(w.startChar, w.endChar)
            if (expected != w.text) {
                wordsChanged = true
                w.copy(text = expected)
            } else w
        } else w
    }
    return if (wordsChanged) line.copy(text = newText, words = newWords) else line.copy(text = newText)
}

private fun formatLyricDisplayLine(
    line: LyricLine,
    rowWidthPx: Int,
    textMeasurer: TextMeasurer,
    style: TextStyle,
): LyricLine {
    if (rowWidthPx <= 0 || line.text.length < 6 || '\n' in line.text) return line
    val hasSpace = line.text.any { it == ' ' || it == '\u3000' }
    if (!hasSpace) return line
    // Leave tiny 2 px safety margin so StaticLayout never wraps a tight 1-line fit onto 2 rows.
    val limitPx = (rowWidthPx - 2).coerceAtLeast(1).toFloat()
    val breaks = selectCjkClauseBreakIndices(line.text, limitPx) { seg ->
        textMeasurer.measure(
            text = seg,
            style = style,
            maxLines = 1,
            softWrap = false,
            constraints = Constraints(maxWidth = Constraints.Infinity),
        ).size.width.toFloat()
    }
    return applyDisplayLineBreaks(line, breaks)
}

internal fun formatLyricBrowseTime(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}

internal enum class LyricLineTapAction {
    RETURN_TO_ARTWORK,
    SEEK_TO_HIGHLIGHTED,
}

internal fun resolveLyricLineTap(
    manualBrowse: Boolean,
    tappedIndex: Int,
    highlightedIndex: Int,
): LyricLineTapAction =
    if (manualBrowse && tappedIndex == highlightedIndex) LyricLineTapAction.SEEK_TO_HIGHLIGHTED
    else LyricLineTapAction.RETURN_TO_ARTWORK

internal fun lyricSeekPosition(timeMs: Long, offsetMs: Long): Long? =
    timeMs.takeIf { it >= 0L }?.let { (it - offsetMs).coerceAtLeast(0L) }

internal fun lyricBrowseReturnDelayMs(manualBrowse: Boolean, isPlaying: Boolean, isScrolling: Boolean): Long? =
    if (manualBrowse && isPlaying && !isScrolling) 4_000L else null

internal const val BG_VOCAL_REVEAL_LEAD_MS = 620L
internal const val BG_VOCAL_LINGER_TAIL_MS = 780L

/**
 * Apple Music Sing / AMLL style breathable background vocal visibility:
 * - Upcoming background vocal lines collapse cleanly (`0.dp`) and breathe open shortly before vocal entry.
 * - Already-sung background rows above the current focus (`isAboveFocus == true`) stay quietly expanded
 *   at dimmed past opacity as they scroll off-screen, preventing sudden vertical layout jumps on the active line.
 * - Always expanded during manual browse or multi-select so users can read, seek, or share every row.
 */
internal fun isBackgroundVocalExpanded(
    line: LyricLine,
    positionMs: Long,
    singStartMs: Long,
    singEndMs: Long?,
    playingLine: Boolean,
    manualBrowse: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    isAboveFocus: Boolean = false,
): Boolean {
    if (!line.isBackground) return true
    if (manualBrowse || selectionMode || selected || playingLine || isAboveFocus) return true
    val endMs = singEndMs ?: (singStartMs + (line.durationMs ?: 2_600L).coerceAtLeast(800L))
    return positionMs in (singStartMs - BG_VOCAL_REVEAL_LEAD_MS)..(endMs + BG_VOCAL_LINGER_TAIL_MS)
}
