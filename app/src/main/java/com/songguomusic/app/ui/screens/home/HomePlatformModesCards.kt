package com.songguomusic.app.ui.screens.home

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.DirectionsSubway
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterVintage
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.Weekend
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.songguomusic.app.data.remote.BodianDiscoveryMode
import com.songguomusic.app.data.remote.KugouBrushMode
import com.songguomusic.app.data.remote.KugouBrushScene
import com.songguomusic.app.data.remote.KugouBrushSelection
import com.songguomusic.app.data.remote.QqBrushCategory
import com.songguomusic.app.data.remote.QqBrushOption
import com.songguomusic.app.data.remote.QqBrushSelection
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text

/** 网易云独立小卡：私人漫游 */
@Composable
internal fun HomeNeteaseRoamCard(
    coverUrl: String?,
    busy: Boolean,
    active: Boolean,
    playing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlatformModeGlassCard(
        title = "私人漫游",
        coverUrl = coverUrl,
        glyph = SoftLiquidGlyph.NETEASE_ROAM,
        accent = Color(0xFFFF6A4D),
        secondaryAccent = Color(0xFFFFA05C),
        active = active,
        playing = playing,
        busy = busy,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_netease_roam_card"),
    )
}

/** 网易云独立小卡：心动模式 */
@Composable
internal fun HomeNeteaseHeartbeatCard(
    coverUrl: String?,
    busy: Boolean,
    active: Boolean,
    playing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlatformModeGlassCard(
        title = "心动模式",
        coverUrl = coverUrl,
        glyph = SoftLiquidGlyph.NETEASE_HEARTBEAT,
        accent = Color(0xFFFF3B6B),
        secondaryAccent = Color(0xFFFF7A96),
        active = active,
        playing = playing,
        busy = busy,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_netease_heartbeat_card"),
    )
}

/** 酷狗独立小卡：刷歌（支持模式与场景切换，切换后需轻点卡片开始播放） */
@Composable
internal fun HomeKugouBrushCard(
    coverUrl: String?,
    brushSelection: KugouBrushSelection,
    busy: Boolean,
    active: Boolean,
    playing: Boolean,
    enabled: Boolean,
    onStartBrush: () -> Unit,
    onOpenBrushPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlatformModeGlassCard(
        title = "刷歌",
        coverUrl = coverUrl,
        glyph = SoftLiquidGlyph.NETEASE_ROAM,
        accent = Color(0xFF2F8CFF),
        secondaryAccent = Color(0xFF5FC3FF),
        active = active,
        playing = playing,
        busy = busy,
        enabled = enabled,
        onClick = onStartBrush,
        modeChipLabel = brushSelection.displayLabel,
        onOpenModePicker = onOpenBrushPicker,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_kugou_brush_card"),
    )
}

/** 酷狗独立小卡：猜你喜欢 */
@Composable
internal fun HomeKugouGuessCard(
    coverUrl: String?,
    busy: Boolean,
    active: Boolean,
    playing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlatformModeGlassCard(
        title = "猜你喜欢",
        coverUrl = coverUrl,
        glyph = SoftLiquidGlyph.NETEASE_HEARTBEAT,
        accent = Color(0xFFFF5A79),
        secondaryAccent = Color(0xFFFF98A6),
        active = active,
        playing = playing,
        busy = busy,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_kugou_guess_card"),
    )
}

/** QQ 音乐独立小卡：猜你喜欢 */
@Composable
internal fun HomeQqGuessCard(
    coverUrl: String?,
    busy: Boolean,
    active: Boolean,
    playing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlatformModeGlassCard(
        title = "猜你喜欢",
        coverUrl = coverUrl,
        glyph = SoftLiquidGlyph.NETEASE_HEARTBEAT,
        accent = Color(0xFF22C97D),
        secondaryAccent = Color(0xFF6BE8AA),
        active = active,
        playing = playing,
        busy = busy,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_qq_guess_card"),
    )
}

/** QQ 音乐独立小卡：刷歌（支持模式、音乐风格与生活场景切换，切换后需轻点卡片开始播放） */
@Composable
internal fun HomeQqBrushCard(
    coverUrl: String?,
    brushSelection: QqBrushSelection,
    busy: Boolean,
    active: Boolean,
    playing: Boolean,
    enabled: Boolean,
    onStartBrush: () -> Unit,
    onOpenBrushPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlatformModeGlassCard(
        title = "刷歌",
        coverUrl = coverUrl,
        glyph = SoftLiquidGlyph.NETEASE_ROAM,
        accent = Color(0xFF19B69A),
        secondaryAccent = Color(0xFF6ADCC6),
        active = active,
        playing = playing,
        busy = busy,
        enabled = enabled,
        onClick = onStartBrush,
        modeChipLabel = brushSelection.label,
        onOpenModePicker = onOpenBrushPicker,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_qq_brush_card"),
    )
}

/** 波点音乐独立发现小卡：私人推荐、新鲜探索、热歌熟悉、AI DJ */
@Composable
internal fun HomeBodianModeCard(
    mode: BodianDiscoveryMode,
    coverUrl: String?,
    busy: Boolean,
    active: Boolean,
    playing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (glyph, accent, secondaryAccent, tag) = when (mode) {
        BodianDiscoveryMode.PRIVATE_RECOMMEND -> QuadStyle(
            SoftLiquidGlyph.NETEASE_HEARTBEAT,
            Color(0xFFFF6D5A),
            Color(0xFFFFA585),
            "home_bodian_private_card",
        )
        BodianDiscoveryMode.FRESH_EXPLORE -> QuadStyle(
            SoftLiquidGlyph.NETEASE_ROAM,
            Color(0xFF4F8DFF),
            Color(0xFF8AB8FF),
            "home_bodian_fresh_card",
        )
        BodianDiscoveryMode.HOT_FAMILIAR -> QuadStyle(
            SoftLiquidGlyph.ALBUM,
            Color(0xFFF5A623),
            Color(0xFFFFCF75),
            "home_bodian_familiar_card",
        )
        BodianDiscoveryMode.AI_DJ -> QuadStyle(
            SoftLiquidGlyph.BODIAN_AI_DJ,
            Color(0xFF9E6BFF),
            Color(0xFFC59BFF),
            "home_bodian_aidj_card",
        )
    }
    PlatformModeGlassCard(
        title = mode.title,
        coverUrl = coverUrl,
        glyph = glyph,
        accent = accent,
        secondaryAccent = secondaryAccent,
        active = active,
        playing = playing,
        busy = busy,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag(tag),
    )
}

private data class QuadStyle(
    val glyph: SoftLiquidGlyph,
    val accent: Color,
    val secondaryAccent: Color,
    val tag: String,
)

@Composable
internal fun KugouBrushPickerDialog(
    selection: KugouBrushSelection,
    scenes: List<KugouBrushScene>,
    accentColor: Color,
    onSelectMode: (KugouBrushMode) -> Unit,
    onSelectScene: (KugouBrushScene) -> Unit,
    onDismiss: () -> Unit,
) {
    DiscoveryGlassPickerDialog(
        title = "模式选择",
        subtitle = "酷狗刷歌 · 切换后轻点卡片播放",
        accentColor = accentColor,
        onDismiss = onDismiss,
    ) {
        PickerSectionHeading("切换音乐模式")
        PickerSegmentedModeBar(
            items = KugouBrushMode.entries.map { mode ->
                BrushModeSegment(
                    label = mode.label,
                    icon = kugouModeIcon(mode),
                    selected = selection.sceneId == null && selection.mode == mode,
                    onClick = { onSelectMode(mode) },
                )
            },
            accentColor = accentColor,
        )
        PickerSectionHeading("切换场景")
        PickerIconTileGrid(
            items = scenes.map { scene ->
                BrushGridTile(
                    label = scene.name,
                    icon = discoverySceneIcon(scene.id, scene.name),
                    selected = selection.sceneId == scene.id,
                    onClick = { onSelectScene(scene) },
                )
            },
            accentColor = accentColor,
        )
    }
}

@Composable
internal fun QqBrushPickerDialog(
    selection: QqBrushSelection,
    options: List<QqBrushOption>,
    accentColor: Color,
    onSelectOption: (QqBrushOption) -> Unit,
    onDismiss: () -> Unit,
) {
    DiscoveryGlassPickerDialog(
        title = "模式选择",
        subtitle = "QQ 音乐刷歌 · 切换后轻点卡片播放",
        accentColor = accentColor,
        onDismiss = onDismiss,
    ) {
        QqBrushCategory.entries.forEach { category ->
            val items = options.filter { it.category == category }
            if (items.isNotEmpty()) {
                PickerSectionHeading(category.title)
                if (category == QqBrushCategory.MODE) {
                    PickerSegmentedModeBar(
                        items = items.map { option ->
                            BrushModeSegment(
                                label = option.label,
                                icon = qqModeIcon(option),
                                selected = selection.optionId == option.id,
                                onClick = { onSelectOption(option) },
                            )
                        },
                        accentColor = accentColor,
                    )
                } else {
                    PickerIconTileGrid(
                        items = items.map { option ->
                            BrushGridTile(
                                label = option.label,
                                icon = discoverySceneIcon(option.id, option.label),
                                selected = selection.optionId == option.id,
                                onClick = { onSelectOption(option) },
                            )
                        },
                        accentColor = accentColor,
                    )
                }
            }
        }
    }
}

private data class BrushModeSegment(
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val onClick: () -> Unit,
)

private data class BrushGridTile(
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val onClick: () -> Unit,
)

@Composable
private fun DiscoveryGlassPickerDialog(
    title: String,
    subtitle: String,
    accentColor: Color,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val motion = LocalSongMotion.current
    val shape = RoundedCornerShape(28.dp)
    val surfaceBg = remember(accentColor) {
        Brush.verticalGradient(
            listOf(
                accentColor.copy(alpha = 0.22f),
                Color(0xFF141820).copy(alpha = 0.78f),
                Color(0xFF10131A).copy(alpha = 0.86f),
            ),
        )
    }
    val borderBrush = remember {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.44f),
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.22f),
            ),
        )
    }
    val closeInteraction = remember { MutableInteractionSource() }
    val closePressed by closeInteraction.collectIsPressedAsState()
    val closeScale by animateFloatAsState(
        targetValue = if (closePressed) 0.90f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.56f, stiffness = 560f),
        label = "brushPickerCloseScale",
    )
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .clip(shape)
                .clearLiquidGlass(shape, role = GlassRenderRole.LIFTED)
                .background(surfaceBg)
                .border(0.9.dp, borderBrush, shape)
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                            color = Color.White.copy(alpha = 0.62f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = closeScale
                                scaleY = closeScale
                            }
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f))
                            .border(0.7.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                            .clickable(
                                interactionSource = closeInteraction,
                                indication = null,
                                role = Role.Button,
                                onClick = onDismiss,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = Color.White.copy(alpha = 0.90f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun PickerSectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
        fontWeight = FontWeight.Medium,
        color = Color.White.copy(alpha = 0.66f),
        modifier = Modifier.padding(start = 2.dp, top = 2.dp),
    )
}

@Composable
private fun PickerSegmentedModeBar(
    items: List<BrushModeSegment>,
    accentColor: Color,
) {
    val trayShape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(trayShape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(0.65.dp, Color.White.copy(alpha = 0.16f), trayShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        items.forEach { item ->
            PickerModeSegmentItem(
                item = item,
                accentColor = accentColor,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PickerModeSegmentItem(
    item: BrushModeSegment,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.55f, stiffness = 560f),
        label = "modeSegmentScale",
    )
    val bg by animateColorAsState(
        targetValue = if (item.selected) accentColor.copy(alpha = 0.42f) else Color.Transparent,
        animationSpec = motion.color(),
        label = "modeSegmentBg",
    )
    val border by animateColorAsState(
        targetValue = if (item.selected) Color.White.copy(alpha = 0.56f) else Color.Transparent,
        animationSpec = motion.color(),
        label = "modeSegmentBorder",
    )
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bg)
            .border(0.75.dp, border, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
            ) {
                if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                item.onClick()
            }
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = item.icon,
            contentDescription = null,
            tint = if (item.selected) Color.White else Color.White.copy(alpha = 0.72f),
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = item.label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
            fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (item.selected) Color.White else Color.White.copy(alpha = 0.80f),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PickerIconTileGrid(
    items: List<BrushGridTile>,
    accentColor: Color,
    columns: Int = 4,
) {
    val trayShape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(trayShape)
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.65.dp, Color.White.copy(alpha = 0.14f), trayShape)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.chunked(columns).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowItems.forEach { tile ->
                    PickerIconTile(
                        tile = tile,
                        accentColor = accentColor,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PickerIconTile(
    tile: BrushGridTile,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.93f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.56f, stiffness = 580f),
        label = "brushTileScale",
    )
    val bg by animateColorAsState(
        targetValue = if (tile.selected) accentColor.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.04f),
        animationSpec = motion.color(),
        label = "brushTileBg",
    )
    val border by animateColorAsState(
        targetValue = if (tile.selected) Color.White.copy(alpha = 0.54f) else Color.White.copy(alpha = 0.08f),
        animationSpec = motion.color(),
        label = "brushTileBorder",
    )
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bg)
            .border(0.75.dp, border, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
            ) {
                if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                tile.onClick()
            }
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = tile.icon,
            contentDescription = null,
            tint = if (tile.selected) Color.White else Color.White.copy(alpha = 0.84f),
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = tile.label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
            fontWeight = if (tile.selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (tile.selected) Color.White else Color.White.copy(alpha = 0.82f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun kugouModeIcon(mode: KugouBrushMode): ImageVector = when (mode) {
    KugouBrushMode.DEFAULT -> Icons.Rounded.GraphicEq
    KugouBrushMode.FRESH -> Icons.Rounded.AutoAwesome
    KugouBrushMode.FAMILIAR -> Icons.Rounded.Favorite
}

private fun qqModeIcon(option: QqBrushOption): ImageVector = when (option.id) {
    "mode_explore" -> Icons.Rounded.Explore
    "mode_familiar" -> Icons.Rounded.Favorite
    else -> Icons.Rounded.GraphicEq
}

private fun discoverySceneIcon(id: String, label: String): ImageVector = when {
    id.contains("hot") || label.contains("热") -> Icons.Rounded.LocalFireDepartment
    id.contains("commute") || label.contains("通勤") -> Icons.Rounded.DirectionsSubway
    id.contains("drive") || label.contains("驾车") -> Icons.Rounded.DirectionsCar
    id.contains("workout") || label.contains("运动") || label.contains("暴汗") -> Icons.Rounded.DirectionsRun
    id.contains("sleep") || label.contains("助眠") -> Icons.Rounded.Bedtime
    id.contains("dj") || label.contains("DJ") -> Icons.Rounded.Equalizer
    id.contains("chill") || id.contains("relax") || label.contains("放松") || label.contains("慵懒") -> Icons.Rounded.Weekend
    id.contains("emo") || label.contains("深夜") -> Icons.Rounded.NightsStay
    id.contains("cantonese") || label.contains("粤语") -> Icons.Rounded.Translate
    id.contains("ai") || label.contains("AI") -> Icons.Rounded.AutoAwesome
    id.contains("classic") || id.contains("remake") || label.contains("经典") || label.contains("年代") -> Icons.Rounded.Album
    id.contains("healing") || label.contains("疗愈") -> Icons.Rounded.Spa
    id.contains("gaming") || label.contains("游戏") -> Icons.Rounded.SportsEsports
    id.contains("happy") || id.contains("holiday") || label.contains("快乐") || label.contains("放假") -> Icons.Rounded.WbSunny
    id.contains("rap") || label.contains("说唱") -> Icons.Rounded.Mic
    id.contains("rock") || label.contains("摇滚") -> Icons.Rounded.Bolt
    id.contains("kpop") || label.contains("K-pop") || label.contains("Kpop") -> Icons.Rounded.Star
    id.contains("guofeng") || label.contains("国风") -> Icons.Rounded.FilterVintage
    id.contains("focus") || label.contains("专注") -> Icons.Rounded.CenterFocusStrong
    id.contains("new") || label.contains("新歌") -> Icons.Rounded.NewReleases
    id.contains("lofi") || label.contains("Lo-fi") -> Icons.Rounded.Headphones
    id.contains("indie") || label.contains("宝藏") -> Icons.Rounded.Explore
    id.contains("walk") || label.contains("散步") -> Icons.Rounded.DirectionsWalk
    id.contains("travel") || label.contains("旅行") -> Icons.Rounded.Flight
    id.contains("home") || label.contains("宅家") -> Icons.Rounded.Home
    id.contains("wakeup") || label.contains("起床") -> Icons.Rounded.Alarm
    id.contains("boost") || label.contains("提神") -> Icons.Rounded.LocalCafe
    else -> Icons.Rounded.MusicNote
}
