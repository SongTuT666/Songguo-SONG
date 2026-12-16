package com.songguomusic.app.ui.screens.home

import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.util.ArtworkRequest
import kotlin.math.PI
import kotlin.math.sin

private enum class NeteaseModeOrbState {
    IDLE,
    BUSY,
    PLAYING,
}

/**
 * 网易云主页双卡同行：左侧「私人漫游」、右侧「心动模式」。
 * 采用网易云真实封面（私人漫游当前曲目封面 / 我喜欢的音乐心动封面）作为液态玻璃底纹，
 * 无冗余副标题或暂停小字，播放状态由玻璃圆标内 Q 弹切换的动态音波图标表达。
 */
@Composable
internal fun HomeNeteaseModesRow(
    roamCoverUrl: String?,
    heartbeatCoverUrl: String?,
    roamBusy: Boolean,
    heartbeatBusy: Boolean,
    activeMode: String?,
    isPlaying: Boolean,
    clickEnabled: Boolean,
    onStartRoam: () -> Unit,
    onStartHeartbeat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PageCardMetrics.HorizontalPadding)
            .testTag("home_netease_modes_row"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PlatformModeGlassCard(
            title = "私人漫游",
            coverUrl = roamCoverUrl,
            glyph = SoftLiquidGlyph.NETEASE_ROAM,
            accent = Color(0xFFFF6A4D),
            secondaryAccent = Color(0xFFFFA05C),
            active = activeMode == "FM",
            playing = activeMode == "FM" && isPlaying,
            busy = roamBusy,
            enabled = clickEnabled && !roamBusy && !heartbeatBusy,
            onClick = onStartRoam,
            modifier = Modifier
                .weight(1f)
                .testTag("home_netease_roam_card"),
        )
        PlatformModeGlassCard(
            title = "心动模式",
            coverUrl = heartbeatCoverUrl,
            glyph = SoftLiquidGlyph.NETEASE_HEARTBEAT,
            accent = Color(0xFFFF3B6B),
            secondaryAccent = Color(0xFFFF7A96),
            active = activeMode == "HEARTBEAT",
            playing = activeMode == "HEARTBEAT" && isPlaying,
            busy = heartbeatBusy,
            enabled = clickEnabled && !roamBusy && !heartbeatBusy,
            onClick = onStartHeartbeat,
            modifier = Modifier
                .weight(1f)
                .testTag("home_netease_heartbeat_card"),
        )
    }
}

@Composable
internal fun PlatformModeGlassCard(
    title: String,
    coverUrl: String?,
    glyph: SoftLiquidGlyph,
    accent: Color,
    secondaryAccent: Color,
    active: Boolean,
    playing: Boolean,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    modeChipLabel: String? = null,
    onOpenModePicker: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val motion = LocalSongMotion.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.962f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.56f, stiffness = 560f),
        label = "neteaseModePressScale",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = when {
            playing -> 0.16f
            active -> 0.10f
            else -> 0.06f
        },
        animationSpec = motion.optical(durationMillis = 280),
        label = "neteaseModeGlowAlpha",
    )
    val decorativeMotion = motion.spatialMotionEnabled && LocalDecorativeMotionAllowed.current
    val pulseScale = if (playing && decorativeMotion) {
        val transition = rememberInfiniteTransition(label = "neteaseModePulse")
        val value by transition.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.06f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "neteaseModePulseScale",
        )
        value
    } else 1f

    val orbState = when {
        busy -> NeteaseModeOrbState.BUSY
        playing -> NeteaseModeOrbState.PLAYING
        else -> NeteaseModeOrbState.IDLE
    }
    val accessibilityState = when {
        busy -> "，正在开启"
        playing -> "，播放中"
        else -> ""
    }

    val shape = RoundedCornerShape(18.dp)
    val coverPx = remember(density) { with(density) { 240.dp.roundToPx() }.coerceIn(360, 840) }
    val coverRequest = remember(context, coverUrl, coverPx) {
        coverUrl?.takeIf(String::isNotBlank)?.let { url ->
            ImageRequest.Builder(context)
                .data(ArtworkRequest(Uri.parse(url)))
                .size(coverPx)
                .crossfade(true)
                .build()
        }
    }
    val scrimBrush = remember {
        Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = 0.32f),
            0.62f to Color.Black.copy(alpha = 0.18f),
            1f to Color.Black.copy(alpha = 0.10f),
        )
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .height(100.dp)
            .clip(shape)
            .semantics { contentDescription = "$title$accessibilityState" }
            .rootPagerAwareClickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    onClick()
                },
            ),
    ) {
        // Liquid glass surface carrying the real Netease artwork backdrop (matching 每日推荐 / 私人雷达)
        Box(
            modifier = Modifier
                .matchParentSize()
                .clearLiquidGlass(shape, role = GlassRenderRole.CONTENT),
        ) {
            if (coverRequest != null) {
                AsyncImage(
                    model = coverRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 0.64f },
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scrimBrush),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    accent.copy(alpha = glowAlpha),
                                    secondaryAccent.copy(alpha = glowAlpha * 0.38f),
                                    Color.Transparent,
                                ),
                                center = Offset(size.width * 0.22f, size.height * 0.50f),
                                radius = size.width * 0.88f,
                            ),
                        )
                    },
            )
        }

        if (active) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .border(
                        width = if (playing) 1.dp else 0.8.dp,
                        brush = Brush.linearGradient(
                            listOf(
                                accent.copy(alpha = if (playing) 0.68f else 0.42f),
                                Color.White.copy(alpha = if (playing) 0.30f else 0.18f),
                            ),
                        ),
                        shape = shape,
                    ),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .graphicsLayer {
                        scaleX = pulseScale
                        scaleY = pulseScale
                    }
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                if (playing) accent.copy(alpha = 0.44f) else Color.White.copy(alpha = 0.24f),
                                if (playing) secondaryAccent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.09f),
                            ),
                        ),
                    )
                    .border(
                        width = if (playing) 1.dp else 0.8.dp,
                        color = if (playing) Color.White.copy(alpha = 0.56f) else Color.White.copy(alpha = 0.30f),
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = orbState,
                    transitionSpec = {
                        (scaleIn(
                            initialScale = 0.66f,
                            animationSpec = motion.spatialSpring(dampingRatio = 0.62f, stiffness = 520f),
                        ) + fadeIn(animationSpec = motion.optical(durationMillis = 180)))
                            .togetherWith(
                                scaleOut(
                                    targetScale = 0.76f,
                                    animationSpec = motion.optical(durationMillis = 140),
                                ) + fadeOut(animationSpec = motion.optical(durationMillis = 140)),
                            )
                    },
                    label = "neteaseModeOrbState",
                ) { state ->
                    when (state) {
                        NeteaseModeOrbState.BUSY -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = SoftLiquidPearlWhite,
                                trackColor = SoftLiquidPearlWhite.copy(alpha = 0.22f),
                            )
                        }
                        NeteaseModeOrbState.PLAYING -> {
                            NeteaseModePlayingWave(
                                color = SoftLiquidPearlWhite,
                                animate = motion.animationsEnabled && LocalDecorativeMotionAllowed.current,
                                modifier = Modifier.size(width = 22.dp, height = 19.dp),
                            )
                        }
                        NeteaseModeOrbState.IDLE -> {
                            SoftLiquidIcon(
                                glyph = glyph,
                                tint = SoftLiquidPearlWhite,
                                contentDescription = null,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        lineHeight = 22.sp,
                        shadow = if (coverRequest != null) {
                            Shadow(
                                color = Color.Black.copy(alpha = 0.34f),
                                offset = Offset(0f, 1.5f),
                                blurRadius = 6f,
                            )
                        } else null,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = if (coverRequest != null) Color.White else ClearGlassInk,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!modeChipLabel.isNullOrBlank() && onOpenModePicker != null) {
                    val chipInteraction = remember { MutableInteractionSource() }
                    val chipPressed by chipInteraction.collectIsPressedAsState()
                    val chipScale by animateFloatAsState(
                        targetValue = if (chipPressed) 0.93f else 1f,
                        animationSpec = motion.spatialSpring(dampingRatio = 0.56f, stiffness = 580f),
                        label = "modeChipPressScale",
                    )
                    Row(
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = chipScale
                                scaleY = chipScale
                            }
                            .clip(CircleShape)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.24f),
                                        Color.White.copy(alpha = 0.13f),
                                    ),
                                ),
                            )
                            .border(
                                width = 0.65.dp,
                                brush = Brush.verticalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.48f),
                                        Color.White.copy(alpha = 0.18f),
                                    ),
                                ),
                                shape = CircleShape,
                            )
                            .testTag("${title}_mode_picker_chip")
                            .rootPagerAwareClickable(
                                interactionSource = chipInteraction,
                                indication = null,
                                enabled = enabled,
                                role = Role.Button,
                                onClick = {
                                    if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    onOpenModePicker()
                                },
                            )
                            .padding(start = 8.dp, end = 5.dp, top = 2.5.dp, bottom = 2.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = modeChipLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                shadow = Shadow(
                                    color = Color.Black.copy(alpha = 0.26f),
                                    offset = Offset(0f, 1f),
                                    blurRadius = 3f,
                                ),
                            ),
                            color = Color.White.copy(alpha = 0.95f),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "切换${title}模式与场景",
                            tint = Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NeteaseModePlayingWave(
    color: Color,
    animate: Boolean,
    modifier: Modifier = Modifier,
) {
    val phase = if (animate) {
        val infinite = rememberInfiniteTransition(label = "neteaseModePlayingWave")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1150, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "neteaseModeWavePhase",
        ).value
    } else 0.9f

    Canvas(modifier) {
        val bars = 4
        val gap = size.width * 0.11f
        val barWidth = (size.width - gap * (bars - 1)) / bars
        val radius = CornerRadius(barWidth * 0.5f, barWidth * 0.5f)
        val speeds = floatArrayOf(1.0f, 1.5f, 1.25f, 0.85f)
        val offsets = floatArrayOf(0f, 1.4f, 2.8f, 4.1f)
        val mins = floatArrayOf(0.30f, 0.42f, 0.34f, 0.26f)
        val maxs = floatArrayOf(0.86f, 1.00f, 0.92f, 0.76f)
        for (i in 0 until bars) {
            val wave = if (animate) {
                (sin(phase * speeds[i] + offsets[i]) * 0.5f + 0.5f)
            } else {
                floatArrayOf(0.55f, 0.95f, 0.72f, 0.45f)[i]
            }
            val frac = mins[i] + (maxs[i] - mins[i]) * wave
            val h = (size.height * frac).coerceAtLeast(barWidth)
            val x = i * (barWidth + gap)
            val y = (size.height - h) * 0.5f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, h),
                cornerRadius = radius,
            )
        }
    }
}
