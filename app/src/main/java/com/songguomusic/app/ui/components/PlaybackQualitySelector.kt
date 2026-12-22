package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.motion.sourceSurfaceSpec
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.sourceSurfaceMotion
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.motion.rememberSurfaceOpener
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.followDisplayRefreshRate
import androidx.compose.foundation.layout.Arrangement
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.PlaybackQualityOption
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.playbackQualityOptions
import com.songguomusic.app.data.model.playbackQualityRank
import com.songguomusic.app.data.model.playbackQualityShortLabel
import com.songguomusic.app.player.RealAudioStreamInfo
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.motion.LocalSongMotion

private val QualityMenuShape = RoundedCornerShape(22.dp)
private val QualityChipShape = RoundedCornerShape(6.dp)
private val QualityRowShape = RoundedCornerShape(14.dp)
private val QualityMenuMinimumWidth = 178.dp
private val QualityMenuMaximumWidth = 228.dp
private val QualityMenuRowHorizontalPadding = 24.dp
private val QualityMenuBadgeGap = 10.dp
private val QualityMenuOuterHorizontalPadding = 16.dp
private val QualityMenuRowHeight = 40.dp
private val QualityMenuRowGap = 3.dp
private const val QualityMenuVisibleRows = 5
// Five breathable rows fit cleanly inside the concentric 22dp liquid-glass shell without clipping.
private val QualityMenuMaxHeight = 230.dp
private val QualityLongMenuMaxHeight = 229.dp
private val QualityMenuHorizontalMargin = 16.dp
private val QualityMenuVerticalMargin = 16.dp
private val QualityMenuAnchorGap = 8.dp
private const val QualityMenuOpeningDamping = .68f
private const val QualityMenuClosingDamping = 1f
private const val QualityMenuClosingStiffness = 540f

/** Compact status/entry used by the full player's metadata row. */
@Composable
fun PlaybackQualityChip(
    source: MusicSource,
    quality: PlaybackQuality,
    switching: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    returnTargetKey: String? = null,
    lightweightSurface: Boolean = false,
) {
    val label = remember(source, quality) { qualityChipLabel(source, quality) }
    val sourceVisual = if (returnTargetKey != null) rememberSurfaceVisual() else null
    val glassDark = LocalSongChromeDark.current
    SideEffect {
        // Blend the recorded badge fill, rim and label into the moving glass together.
        // A separate label recording would replace the badge tint as soon as the menu is placed.
        sourceVisual?.fixedGlassDark = glassDark
    }
    val accessibilityLabel = if (switching) {
        "正在切换${source.displayName}音质"
    } else {
        "${source.displayName}当前音质$label，点击切换"
    }

    Box(
        modifier = modifier
            .height(24.dp)
            .then(if (sourceVisual == null) Modifier.trackSurfaceSource(captureBounds = true, cornerRadius = 7.dp)
                else Modifier)
            .clip(RoundedCornerShape(7.dp))
            .clickable(enabled = !switching, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = accessibilityLabel
            }
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = if (sourceVisual != null && returnTargetKey != null)
                Modifier.surfaceControlSource(sourceVisual, listOf(returnTargetKey), 6.dp) else Modifier,
        ) {
            if (lightweightSurface) {
                Box(
                    Modifier.matchParentSize()
                        .background(Color.White.copy(alpha = 0.14f), QualityChipShape)
                        .border(0.75.dp, Color.White.copy(alpha = 0.26f), QualityChipShape),
                )
            } else {
                ReferenceButtonCardBackground(QualityChipShape, Modifier.matchParentSize(),
                    standaloneMenuProgress = { 0f })
            }
            Box(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = SoftLiquidPearlWhite.copy(alpha = if (switching) .18f else .92f),
                    fontSize = 9.sp,
                    lineHeight = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                if (switching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(8.dp),
                        strokeWidth = 1.2.dp,
                        color = SoftLiquidPearlWhite.copy(alpha = 0.82f),
                        trackColor = Color.Transparent,
                    )
                }
            }
        }
    }
}

/**
 * Expand the playback badge into the shared live-glass menu on both player surfaces.
 *
 * [qualityCap] records the last resolved lower tier for this song. It is descriptive rather than
 * a permanent lock: account tickets and CDN availability can change, so users may explicitly retry.
 */
@Composable
fun PlaybackQualityMenu(
    expanded: Boolean,
    source: MusicSource,
    selectedQuality: PlaybackQuality,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
    availableQualities: Set<PlaybackQuality>,
    neteaseSvipActive: Boolean?,
    switching: Boolean,
    glassColor: Color,
    onDismissRequest: () -> Unit,
    onQualitySelected: (PlaybackQuality) -> Unit,
    modifier: Modifier = Modifier,
    harmonizeWithArtwork: Boolean = false,
    returnTargetKey: String? = null,
    realStreamInfo: RealAudioStreamInfo? = null,
) {
    val options = remember(source) { playbackQualityOptions(source) }
    val showStreamTelemetry = realStreamInfo?.hasVerifiedStream == true
    val density = androidx.compose.ui.platform.LocalDensity.current
    val motion = LocalSongMotion.current
    val textMeasurer = rememberTextMeasurer()
    val titleStyle = remember {
        TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
    }
    val membershipStyle = remember {
        TextStyle(fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
    }
    val menuWidth = remember(options, density, textMeasurer, titleStyle, membershipStyle) {
        val widestRow = options.maxOfOrNull { option ->
            val titleWidth = textMeasurer.measure(option.title, style = titleStyle).size.width
            val membershipWidth = option.membershipLabel?.let { label ->
                textMeasurer.measure(label, style = membershipStyle).size.width + with(density) { 14.dp.roundToPx() }
            } ?: 0
            titleWidth + membershipWidth
        } ?: 0
        with(density) { widestRow.toDp() }
            .plus(QualityMenuRowHorizontalPadding)
            .plus(QualityMenuBadgeGap)
            .plus(QualityMenuOuterHorizontalPadding)
            .plus(14.dp)
            .coerceIn(QualityMenuMinimumWidth, QualityMenuMaximumWidth)
    }
    val menuMaxHeight = if (options.size > QualityMenuVisibleRows) {
        QualityLongMenuMaxHeight
    } else {
        QualityMenuMaxHeight
    }
    val selectedIndex = options.indexOfFirst { it.quality == selectedQuality }.coerceAtLeast(0)
    val firstVisibleIndex = calculateQualityMenuFirstVisibleIndex(
        selectedIndex = selectedIndex,
        optionCount = options.size,
    )
    val selectedScrollOffset = with(density) {
        ((QualityMenuRowHeight + QualityMenuRowGap) * firstVisibleIndex).roundToPx()
    }
    val scrollState = rememberScrollState(initial = selectedScrollOffset)
    LaunchedEffect(expanded, source, selectedQuality, scrollState.maxValue) {
        if (expanded) {
            scrollState.scrollTo(selectedScrollOffset.coerceAtMost(scrollState.maxValue))
        }
    }
    val menuTag = if (harmonizeWithArtwork) "immersive_playback_quality_menu" else "playback_quality_menu"
    val menuContent: @Composable () -> Unit = {
        val contentTint = MaterialTheme.colorScheme.onSurface
        val requestExit = LocalGlassMenuExit.current
        Column(Modifier.padding(8.dp)) {
            if (showStreamTelemetry && realStreamInfo != null) {
                RealAudioStreamHeader(
                    info = realStreamInfo,
                    contentTint = contentTint,
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(0.6.dp)
                        .background(contentTint.copy(alpha = 0.12f)),
                )
                Spacer(Modifier.height(6.dp))
            }
            Column(
                Modifier.heightIn(max = menuMaxHeight).verticalScroll(scrollState),
            ) {
                options.forEachIndexed { index, option ->
                    QualityOptionRow(
                        source = source,
                        option = option,
                        selected = option.quality == selectedQuality,
                        qualityCap = qualityCap,
                        unavailableQualities = unavailableQualities,
                        qualityAvailabilityKnown = qualityAvailabilityKnown,
                        availableQualities = availableQualities,
                        neteaseSvipActive = neteaseSvipActive,
                        switching = switching,
                        contentTint = contentTint,
                        artworkGlassColor = glassColor,
                        onClick = {
                            val commit = { onQualitySelected(option.quality) }
                            if (requestExit == null) commit() else requestExit(commit)
                        },
                    )
                    if (index != options.lastIndex) Spacer(Modifier.height(QualityMenuRowGap))
                }
            }
        }
    }
    if (returnTargetKey != null) {
        LiquidGlassDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier.width(menuWidth).testTag(menuTag),
            glassColor = glassColor,
            returnTargetKey = returnTargetKey,
            ownerInline = true,
            paneTitle = "播放音质",
            shape = QualityMenuShape,
            anchorToReturnTarget = true,
            sourceCapsuleMorph = true,
            matchSourceCapsuleBackdrop = true,
            capsuleOpeningDamping = QualityMenuOpeningDamping,
            capsuleClosingDamping = QualityMenuClosingDamping,
            capsuleClosingStiffness = QualityMenuClosingStiffness,
            smoothCapsuleClosing = true,
            morphCornerRadiusDp = 22f,
            sourceShadowElevationDp = 0f,
            verticalContentPadding = 0.dp,
        ) { menuContent() }
        return
    }
    var menuOrigin by remember { mutableStateOf(TransformOrigin(0f, 1f)) }
    val positionProvider = remember(density) {
        PlaybackQualityPopupPositionProvider(density) { _, origin -> menuOrigin = origin }
    }
    val opener = rememberSurfaceOpener(expanded)
    val visibilityState = remember { MutableTransitionState(false) }
    visibilityState.targetState = expanded
    val transition = rememberTransition(visibilityState, label = "qualityMenu")
    val animatedReveal by transition.animateFloat(
        transitionSpec = { sourceSurfaceSpec(motion, targetState, SourceSurfaceKind.MENU) },
        label = "qualityReveal",
    ) { if (it) 1f else 0f }
    val reveal = if (motion.animationsEnabled) animatedReveal else if (expanded) 1f else 0f
    if (expanded || (motion.animationsEnabled &&
            (visibilityState.currentState || visibilityState.targetState || !visibilityState.isIdle))) {
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = onDismissRequest,
            properties = if (!expanded) PopupProperties(
                flags = android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            ) else PopupProperties(
                focusable = true,
                dismissOnBackPress = true,
                dismissOnClickOutside = true,
                clippingEnabled = true,
            ),
        ) {
            FollowDisplayRefreshRate()
            ProvideFloatingGlassBackdrop {
                Box(
                    Modifier.followDisplayRefreshRate()
                        .sourceSurfaceMotion({ reveal }, fallbackOrigin = menuOrigin,
                            anchor = opener.anchor(expanded), exitToBottom = opener.exitsDown(expanded), cornerRadius = 22.dp)
                        .trackSurfaceSource()
                        .pointerInput(expanded) {
                            if (!expanded) awaitPointerEventScope {
                                while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                    .changes.forEach { it.consume() }
                            }
                        },
                ) {
                    Surface(
                        modifier = modifier.width(menuWidth).testTag(menuTag),
                        shape = QualityMenuShape,
                        color = Color.Transparent,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                    ) {
                        LiquidGlassOverlay(shape = QualityMenuShape, glassColor = glassColor, revealProgress = { reveal }) {
                            menuContent()
                        }
                    }
                }
            }
        }
    }
}

internal fun calculateQualityMenuFirstVisibleIndex(
    selectedIndex: Int,
    optionCount: Int,
    visibleRows: Int = QualityMenuVisibleRows,
): Int {
    if (optionCount <= 0 || visibleRows <= 0) return 0
    val safeSelectedIndex = selectedIndex.coerceIn(0, optionCount - 1)
    val maximumFirstIndex = (optionCount - visibleRows).coerceAtLeast(0)
    return (safeSelectedIndex - (visibleRows - 1)).coerceIn(0, maximumFirstIndex)
}

@Composable
private fun QualityOptionRow(
    source: MusicSource,
    option: PlaybackQualityOption,
    selected: Boolean,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
    availableQualities: Set<PlaybackQuality>,
    neteaseSvipActive: Boolean?,
    switching: Boolean,
    contentTint: Color,
    artworkGlassColor: Color,
    onClick: () -> Unit,
) {
    // New songs carry an explicit (possibly sparse) unavailable set. Only old cached/session rows
    // fall back to the former monotonic cap so they are corrected immediately after upgrading.
    val blockedBySong = isPlaybackQualityUnavailableForSong(
        quality = option.quality,
        qualityCap = qualityCap,
        unavailableQualities = unavailableQualities,
        qualityAvailabilityKnown = qualityAvailabilityKnown,
        source = source,
    )
    val blockedByMembership = source == MusicSource.NETEASE &&
        option.requiresSvip &&
        neteaseSvipActive == false
    val unconfirmed = isNeteaseQualityUnconfirmed(source, option.quality, availableQualities, unavailableQualities)
    val enabled = !switching && option.isAvailable && !blockedByMembership && !blockedBySong && !unconfirmed
    val alpha = when {
        !option.isAvailable -> 0.40f
        blockedByMembership -> 0.40f
        blockedBySong -> 0.36f
        unconfirmed -> 0.42f
        else -> 1f
    }
    val accessibilityDetail = when {
        !option.isAvailable -> option.unavailableReason ?: "当前不可用"
        blockedByMembership -> "当前账号非 SVIP，切换失败"
        blockedBySong -> "当前歌曲不提供此档音质"
        unconfirmed -> "尚未确认当前歌曲提供此档音质，请稍后重新打开播放页"
        selected && switching -> "正在切换"
        selected -> "当前选中"
        else -> null
    }
    val glassDark = LocalSongChromeDark.current
    val selectedAccent = remember(artworkGlassColor, glassDark) {
        artworkSelectedQualityAccent(artworkGlassColor, glassDark)
    }
    val selectedBgBrush = remember(selectedAccent, glassDark) {
        Brush.verticalGradient(
            colors = if (glassDark) {
                listOf(
                    selectedAccent.copy(alpha = 0.28f),
                    selectedAccent.copy(alpha = 0.14f),
                )
            } else {
                listOf(
                    selectedAccent.copy(alpha = 0.16f),
                    selectedAccent.copy(alpha = 0.08f),
                )
            },
        )
    }
    val selectedBorder = if (glassDark) {
        selectedAccent.copy(alpha = 0.56f)
    } else {
        selectedAccent.copy(alpha = 0.40f)
    }
    val titleColor = if (selected) {
        if (glassDark) Color(0xFFFFFFFF) else selectedAccent
    } else {
        contentTint.copy(alpha = 0.78f * alpha)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(QualityMenuRowHeight)
            .clip(QualityRowShape)
            .then(
                if (selected) {
                    Modifier
                        .background(selectedBgBrush, QualityRowShape)
                        .border(0.85.dp, selectedBorder, QualityRowShape)
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .semantics {
                role = Role.Button
                this.selected = selected
                contentDescription = buildString {
                    append(option.title)
                    option.membershipLabel?.let {
                        append('，')
                        append(it)
                    }
                    accessibilityDetail?.let {
                        append('，')
                        append(it)
                    }
                }
            }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = option.title,
            color = titleColor,
            fontSize = 13.5.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        option.membershipLabel?.let { membership ->
            Spacer(Modifier.width(QualityMenuBadgeGap))
            val badgeText = if (unconfirmed && !blockedByMembership && !blockedBySong) "待确认" else membership
            val quietLabel = badgeText == "免费" || badgeText == "待确认"
            if (quietLabel) {
                Text(
                    text = badgeText,
                    color = contentTint.copy(alpha = 0.44f * alpha),
                    fontSize = 9.5.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
            } else {
                val isSvipTier = badgeText.contains("SVIP", ignoreCase = true) || badgeText.contains("超")
                val pillBg = if (isSvipTier) {
                    Color(0xFFF3C35A).copy(alpha = (if (glassDark) 0.20f else 0.16f) * alpha)
                } else {
                    contentTint.copy(alpha = (if (glassDark) 0.13f else 0.09f) * alpha)
                }
                val pillInk = if (isSvipTier) {
                    if (glassDark) Color(0xFFFFDA80).copy(alpha = 0.96f * alpha)
                    else Color(0xFFA86A00).copy(alpha = 0.96f * alpha)
                } else {
                    contentTint.copy(alpha = 0.84f * alpha)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(pillBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeText,
                        color = pillInk,
                        fontSize = 9.5.sp,
                        lineHeight = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

internal fun artworkSelectedQualityAccent(glassColor: Color, glassDark: Boolean): Color {
    val r = glassColor.red.coerceIn(0f, 1f)
    val g = glassColor.green.coerceIn(0f, 1f)
    val b = glassColor.blue.coerceIn(0f, 1f)
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val lRaw = (max + min) * 0.5f
    val sRaw = if (delta <= 1e-4f) 0f else delta / (1f - kotlin.math.abs(2f * lRaw - 1f))
    val hue = when {
        delta <= 1e-4f -> 0f
        max == r -> 60f * (((g - b) / delta) % 6f)
        max == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }

    val neutralCover = sRaw < 0.08f
    val s = if (neutralCover) sRaw.coerceAtMost(0.06f)
        else if (glassDark) sRaw.coerceIn(0.45f, 0.86f) else sRaw.coerceIn(0.42f, 0.78f)
    val l = if (neutralCover) (if (glassDark) 0.88f else 0.28f)
        else if (glassDark) lRaw.coerceIn(0.68f, 0.82f) else lRaw.coerceIn(0.28f, 0.42f)
    return Color.hsl(hue = hue, saturation = s, lightness = l)
}

internal fun isPlaybackQualityUnavailableForSong(
    quality: PlaybackQuality,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
    source: MusicSource? = null,
): Boolean = quality in unavailableQualities || (
    !qualityAvailabilityKnown &&
        qualityCap != null &&
        if (source != null) {
            playbackQualityRank(source, quality) > playbackQualityRank(source, qualityCap)
        } else {
            quality.rank > qualityCap.rank
        }
    )

internal fun isNeteaseQualityUnconfirmed(
    source: MusicSource,
    quality: PlaybackQuality,
    available: Set<PlaybackQuality>,
    unavailable: Set<PlaybackQuality>,
): Boolean = source == MusicSource.NETEASE && quality in setOf(
    PlaybackQuality.SKY, PlaybackQuality.JYMASTER, PlaybackQuality.VIVID, PlaybackQuality.JYEFFECT,
) && quality !in available && quality !in unavailable

internal data class PlaybackQualityPopupPlacement(
    val x: Int,
    val y: Int,
    val placedAboveAnchor: Boolean,
)

/**
 * Aligns the selector's leading edge with the VIP/quality badge group while keeping it inside the
 * window. The compact popup grows from the badge into the artwork space above; very short windows
 * fall back below the anchor without changing the player layout.
 */
internal fun calculatePlaybackQualityPopupPlacement(
    windowWidth: Int,
    windowHeight: Int,
    popupWidth: Int,
    popupHeight: Int,
    anchorLeft: Int,
    anchorTop: Int,
    anchorBottom: Int,
    horizontalMargin: Int,
    verticalMargin: Int,
    anchorGap: Int,
): PlaybackQualityPopupPlacement {
    val horizontalRoom = (windowWidth - popupWidth).coerceAtLeast(0)
    val minimumX = horizontalMargin.coerceIn(0, horizontalRoom)
    val maximumX = (horizontalRoom - horizontalMargin).coerceAtLeast(minimumX)
    val x = anchorLeft.coerceIn(minimumX, maximumX)

    val minimumY = verticalMargin.coerceAtLeast(0)
    val maximumY = (windowHeight - verticalMargin - popupHeight).coerceAtLeast(minimumY)
    val aboveY = anchorTop - anchorGap - popupHeight
    val belowY = anchorBottom + anchorGap
    val fitsAbove = aboveY >= minimumY
    val placedAbove = fitsAbove
    val targetY = if (placedAbove) aboveY else belowY

    return PlaybackQualityPopupPlacement(
        x = x,
        y = targetY.coerceIn(minimumY, maximumY),
        placedAboveAnchor = placedAbove,
    )
}

private class PlaybackQualityPopupPositionProvider(
    density: Density,
    private val onPlacement: (Boolean, TransformOrigin) -> Unit,
) : PopupPositionProvider {
    private val horizontalMargin = with(density) { QualityMenuHorizontalMargin.roundToPx() }
    private val verticalMargin = with(density) { QualityMenuVerticalMargin.roundToPx() }
    private val anchorGap = with(density) { QualityMenuAnchorGap.roundToPx() }

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val placement = calculatePlaybackQualityPopupPlacement(
            windowWidth = windowSize.width,
            windowHeight = windowSize.height,
            popupWidth = popupContentSize.width,
            popupHeight = popupContentSize.height,
            anchorLeft = anchorBounds.left,
            anchorTop = anchorBounds.top,
            anchorBottom = anchorBounds.bottom,
            horizontalMargin = horizontalMargin,
            verticalMargin = verticalMargin,
            anchorGap = anchorGap,
        )
        onPlacement(placement.placedAboveAnchor, TransformOrigin(
            (anchorBounds.center.x - placement.x).toFloat() / popupContentSize.width.coerceAtLeast(1),
            (anchorBounds.center.y - placement.y).toFloat() / popupContentSize.height.coerceAtLeast(1),
        ))
        return IntOffset(placement.x, placement.y)
    }
}

private fun qualityChipLabel(source: MusicSource, quality: PlaybackQuality): String {
    val short = playbackQualityShortLabel(source, quality)
    return when (source) {
        MusicSource.QQ -> short.removePrefix("QQ ")
        MusicSource.KUGOU -> short.removePrefix("KG ")
        else -> short
    }
}

@Composable
private fun RealAudioStreamHeader(
    info: RealAudioStreamInfo,
    contentTint: Color,
) {
    val glassDark = LocalSongChromeDark.current
    val sourceAccent = if (glassDark) Color(0xFF8FE8FF) else Color(0xFF0A6696)
    val outputAccent = when {
        info.usbBitPerfectActive -> if (glassDark) Color(0xFFFFDE82) else Color(0xFF9E6200)
        else -> if (glassDark) Color(0xFF8DF5C6) else Color(0xFF0F7A4D)
    }
    val bluetoothAccent = if (glassDark) Color(0xFFAEC8FF) else Color(0xFF2E56B2)
    val bluetoothPrimary = info.formatBluetoothSummary().orEmpty()
    val bluetoothSecondary = if (info.bluetoothCodec != null && !info.outputDeviceName.isNullOrBlank()) {
        info.outputDeviceName
    } else {
        ""
    }

    val inputPrimary = buildList {
        info.codecLabel?.let(::add)
        val depthRate = buildList {
            if (info.inputBitDepth > 0 && info.isLosslessCodec) add("${info.inputBitDepth}bit")
            if (info.inputSampleRateHz > 0) add(com.songguomusic.app.player.formatSampleRateKhz(info.inputSampleRateHz))
        }.joinToString(" / ")
        if (depthRate.isNotEmpty()) add(depthRate)
    }.joinToString(" · ")
    val inputSecondary = buildList {
        if (info.inputBitrateBps >= 1_000) add("${info.inputBitrateBps / 1_000} kbps")
        if (info.channelCount > 2) add("${info.channelCount}ch")
    }.joinToString(" · ")

    val rateText = com.songguomusic.app.player.formatSampleRateKhz(
        info.outputSampleRateHz.takeIf { it > 0 } ?: info.inputSampleRateHz,
    )
    val outputPrimary = when {
        info.usbBitPerfectActive -> buildList {
            add("USB 独占")
            if (rateText.isNotEmpty()) add(rateText)
            val bits = com.songguomusic.app.player.pcmEncodingBitDepth(info.outputEncoding)
            if (bits > 0) add("${bits}bit")
        }.joinToString(" · ")
        info.outputOffload -> buildList {
            add("DSP 硬件直通")
            if (rateText.isNotEmpty()) add(rateText)
        }.joinToString(" · ")
        info.outputEncoding != androidx.media3.common.C.ENCODING_INVALID -> buildList {
            add(com.songguomusic.app.player.pcmEncodingDisplayName(info.outputEncoding))
            if (rateText.isNotEmpty()) add(rateText)
        }.joinToString(" · ")
        else -> ""
    }
    val outputSecondary = buildList {
        info.dspSummary?.let(::add)
        if (info.pureSpatialBypass && !info.usbBitPerfectActive && !info.outputOffload) add("纯净防染音")
    }.joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(if (glassDark) Color.Black.copy(alpha = 0.18f) else contentTint.copy(alpha = 0.055f))
            .padding(horizontal = 9.dp, vertical = 7.dp)
            .testTag("playback_quality_stream_telemetry"),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (!info.actualAudioSourceLabel.isNullOrBlank()) {
                    "真实信号链 · ${info.actualAudioSourceLabel}"
                } else {
                    "真实信号链"
                },
                color = contentTint.copy(alpha = 0.54f),
                fontSize = 9.5.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            val badgeText = when {
                info.usbBitPerfectActive -> "USB 独占"
                info.outputOffload -> "硬件直通"
                info.isHighPrecisionOutput -> "高精直出"
                else -> null
            }
            if (badgeText != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(outputAccent.copy(alpha = if (glassDark) 0.18f else 0.14f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = badgeText,
                        color = outputAccent,
                        fontSize = 8.5.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
        if (inputPrimary.isNotEmpty() || inputSecondary.isNotEmpty()) {
            StreamChainLine(
                tag = "源",
                accent = sourceAccent,
                primary = inputPrimary.ifEmpty { inputSecondary },
                secondary = if (inputPrimary.isNotEmpty()) inputSecondary else "",
                glassDark = glassDark,
            )
        }
        if (outputPrimary.isNotEmpty()) {
            StreamChainLine(
                tag = "出",
                accent = outputAccent,
                primary = outputPrimary,
                secondary = outputSecondary,
                glassDark = glassDark,
            )
        }
        if (bluetoothPrimary.isNotEmpty()) {
            StreamChainLine(
                tag = "蓝",
                accent = bluetoothAccent,
                primary = bluetoothPrimary,
                secondary = bluetoothSecondary,
                glassDark = glassDark,
            )
        }
    }
}

@Composable
private fun StreamChainLine(
    tag: String,
    accent: Color,
    primary: String,
    secondary: String,
    glassDark: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 1.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(accent.copy(alpha = if (glassDark) 0.18f else 0.14f))
                .padding(horizontal = 4.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = tag,
                color = accent,
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = primary,
                color = accent.copy(alpha = if (glassDark) 0.96f else 0.94f),
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (secondary.isNotEmpty()) {
                Text(
                    text = secondary,
                    color = accent.copy(alpha = if (glassDark) 0.72f else 0.76f),
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Derive compact badge label for Local Music and Plugin tracks from verified decoder specs or MediaStore metadata. */
internal fun localOrPluginStreamBadge(
    song: Song,
    realStreamInfo: RealAudioStreamInfo?,
): String? {
    if (realStreamInfo?.hasVerifiedStream == true) {
        return realStreamInfo.shortLocalBadge()
    }
    val mime = song.platformData["local_mime_type"]?.lowercase().orEmpty()
    val ext = song.path?.substringAfterLast('.', "")?.lowercase().orEmpty()
    val bitrateBps = song.platformData["local_bitrate_bps"]?.toLongOrNull()
        ?: song.platformData[PLAYBACK_QUALITY_BITRATE_KEY]?.toLongOrNull()
        ?: 0L
    val lossless = "flac" in mime || "alac" in mime || "wav" in mime || "x-wav" in mime ||
        "aiff" in mime || "dsd" in mime || "ape" in mime ||
        ext in setOf("flac", "alac", "wav", "aiff", "aif", "ape", "wv", "dsf", "dff")
    return when {
        lossless && bitrateBps >= 1_600_000L -> "Hi-Res"
        lossless -> "SQ"
        bitrateBps >= 256_000L -> "HQ"
        "opus" in mime || ext == "opus" -> "OPUS"
        "ogg" in mime || "vorbis" in mime || ext == "ogg" -> "OGG"
        "aac" in mime || "mp4" in mime || ext in setOf("m4a", "aac") -> "AAC"
        "mpeg" in mime || ext == "mp3" -> "MP3"
        else -> null
    }
}

/** Read-only audio spec badge + real signal chain popover for Local Music & Plugin songs. */
@Composable
fun AudioStreamSpecChip(
    badgeLabel: String,
    realStreamInfo: RealAudioStreamInfo?,
    song: Song,
    glassColor: Color,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    returnTargetKey: String? = null,
    lightweightSurface: Boolean = false,
) {
    val sourceVisual = if (returnTargetKey != null) rememberSurfaceVisual() else null
    val glassDark = LocalSongChromeDark.current
    SideEffect { sourceVisual?.fixedGlassDark = glassDark }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .height(24.dp)
                .then(
                    if (sourceVisual == null) Modifier.trackSurfaceSource(captureBounds = true, cornerRadius = 7.dp)
                    else Modifier,
                )
                .clip(RoundedCornerShape(7.dp))
                .clickable { onExpandedChange(true) }
                .semantics {
                    role = Role.Button
                    contentDescription = "音频规格 $badgeLabel，点击查看真实信号链"
                }
                .padding(horizontal = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = if (sourceVisual != null && returnTargetKey != null) {
                    Modifier.surfaceControlSource(sourceVisual, listOf(returnTargetKey), 6.dp)
                } else Modifier,
            ) {
                if (lightweightSurface) {
                    Box(
                        Modifier.matchParentSize()
                            .background(Color.White.copy(alpha = 0.14f), QualityChipShape)
                            .border(0.75.dp, Color.White.copy(alpha = 0.26f), QualityChipShape),
                    )
                } else {
                    ReferenceButtonCardBackground(
                        QualityChipShape,
                        Modifier.matchParentSize(),
                        standaloneMenuProgress = { 0f },
                    )
                }
                Box(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeLabel,
                        color = SoftLiquidPearlWhite.copy(alpha = 0.92f),
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
        if (returnTargetKey != null) {
            LiquidGlassDropdownMenu(
                expanded = expanded,
                onDismissRequest = { onExpandedChange(false) },
                modifier = Modifier.width(236.dp).testTag("audio_stream_spec_menu"),
                glassColor = glassColor,
                returnTargetKey = returnTargetKey,
                ownerInline = true,
                paneTitle = "音频规格",
                shape = QualityMenuShape,
                anchorToReturnTarget = true,
                sourceCapsuleMorph = true,
                matchSourceCapsuleBackdrop = true,
                capsuleOpeningDamping = QualityMenuOpeningDamping,
                capsuleClosingDamping = QualityMenuClosingDamping,
                capsuleClosingStiffness = QualityMenuClosingStiffness,
                smoothCapsuleClosing = true,
                morphCornerRadiusDp = 22f,
                sourceShadowElevationDp = 0f,
                verticalContentPadding = 0.dp,
            ) {
                val contentTint = MaterialTheme.colorScheme.onSurface
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (realStreamInfo?.hasVerifiedStream == true) {
                        RealAudioStreamHeader(info = realStreamInfo, contentTint = contentTint)
                    } else {
                        val fallbackMime = song.platformData["local_mime_type"]?.substringAfter('/')?.uppercase()
                            ?: song.path?.substringAfterLast('.', "")?.uppercase()?.takeIf { it.isNotBlank() }
                        val fallbackKbps = (song.platformData["local_bitrate_bps"]?.toLongOrNull()
                            ?: song.platformData[PLAYBACK_QUALITY_BITRATE_KEY]?.toLongOrNull())
                            ?.takeIf { it >= 1_000L }
                            ?.let { "${it / 1_000L}kbps" }
                        val summary = listOfNotNull(fallbackMime, fallbackKbps).joinToString(" · ")
                            .ifBlank { "${song.source.displayName} · $badgeLabel" }
                        Text(
                            text = "音频规格 · $summary",
                            color = contentTint.copy(alpha = 0.90f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "高精浮点 / USB 独占 / 10 段 PEQ 可在设置中调节",
                        color = contentTint.copy(alpha = 0.58f),
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                    )
                }
            }
        }
    }
}
