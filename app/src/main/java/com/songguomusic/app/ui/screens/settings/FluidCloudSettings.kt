package com.songguomusic.app.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.data.prefs.DesktopLyricsConfig
import com.songguomusic.app.data.prefs.FluidLiveUpdatesFeatureConfig
import com.songguomusic.app.data.prefs.MAX_DESKTOP_LYRICS_FONT_SP
import com.songguomusic.app.data.prefs.MIN_DESKTOP_LYRICS_FONT_SP
import com.songguomusic.app.data.prefs.SystemLiveLyricsChannelsConfig
import com.songguomusic.app.player.DESKTOP_LYRICS_COLOR_PRESETS
import com.songguomusic.app.player.DesktopLyricsPermissions
import com.songguomusic.app.player.FluidLiveUpdatePublisher
import com.songguomusic.app.player.SuperLyricBridge
import com.songguomusic.app.player.SuperLyricServerStatus
import com.songguomusic.app.player.SystemIslandCapabilities
import com.songguomusic.app.player.SystemLyricChannelKind
import com.songguomusic.app.ui.components.GlassSwitch as Switch
import com.songguomusic.app.ui.components.LiquidGlassLensSlider
import com.songguomusic.app.ui.components.LiquidGlassLensSliderStyle
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.roundToInt

/**
 * Cross-app floating Desktop Lyrics settings card:
 * Level 1: Master switch (automatically guides through Android overlay permission if not yet granted)
 * Level 2: Lock touch-through, translation toggle, liquid-glass font size slider & 6 color presets
 */
@Composable
internal fun DesktopLyricsHierarchyCard(
    config: DesktopLyricsConfig,
    palette: ListeningCardPalette,
    previewActive: Boolean = true,
    onPreviewActiveChanged: (Boolean) -> Unit = {},
    onToggleEnabled: (Boolean) -> Unit,
    onToggleLocked: (Boolean) -> Unit,
    onToggleTranslation: (Boolean) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onColorPresetChange: (Int) -> Unit,
    onPermissionRechecked: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    var canDrawOverlays by remember(context) { mutableStateOf(DesktopLyricsPermissions.canDrawOverlays(context)) }
    var pendingEnableAfterGrant by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(previewActive) {
        onPreviewActiveChanged(previewActive)
        onDispose { onPreviewActiveChanged(false) }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = DesktopLyricsPermissions.canDrawOverlays(context)
                canDrawOverlays = granted
                if (granted && pendingEnableAfterGrant) {
                    pendingEnableAfterGrant = false
                    onToggleEnabled(true)
                }
                onPermissionRechecked()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openOverlaySettings: () -> Unit = {
        try {
            context.startActivity(DesktopLyricsPermissions.createOverlayPermissionIntent(context))
        } catch (_: Exception) {
            runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = android.net.Uri.fromParts("package", context.packageName, null)
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
        }
    }

    val effectiveChecked = config.enabled && canDrawOverlays
    val subtitle = when {
        !canDrawOverlays && config.enabled -> "悬浮窗权限未授予，点击重新授权"
        !canDrawOverlays -> "需开启悬浮窗权限"
        !config.enabled -> "切到桌面或其他应用时自动悬浮显示"
        config.locked -> "已锁定防误触 · 应用内自动隐藏"
        else -> "应用内自动隐藏 · 切至桌面/游戏悬浮显示"
    }

    MasterHierarchyGlassCard(
        title = "桌面歌词",
        subtitle = subtitle,
        checked = effectiveChecked,
        masterTag = "settings_desktop_lyrics",
        onToggleMaster = { wantEnable ->
            if (wantEnable && !canDrawOverlays) {
                pendingEnableAfterGrant = true
                openOverlaySettings()
            } else {
                pendingEnableAfterGrant = false
                onToggleEnabled(wantEnable)
            }
        },
    ) {
        HierarchySubSwitchRow(
            title = "锁定歌词位置",
            description = "触摸穿透防误触，通知栏可解锁",
            badge = if (config.locked) "已锁定" else null,
            checked = config.locked,
            enabled = effectiveChecked,
            indentStart = 22.dp,
            tag = "settings_desktop_lyrics_lock",
            onChange = onToggleLocked,
        )

        SettingsInnerDivider(startIndent = 22.dp)
        HierarchySubSwitchRow(
            title = "显示翻译",
            description = "下方同步展示副行翻译",
            badge = null,
            checked = config.showTranslation,
            enabled = effectiveChecked,
            indentStart = 22.dp,
            tag = "settings_desktop_lyrics_translation",
            onChange = onToggleTranslation,
        )

        SettingsInnerDivider(startIndent = 22.dp)
        // Compact single-row liquid-glass font size slider (14–32 sp)
        var dragFraction by remember { mutableStateOf<Float?>(null) }
        val fontSpan = (MAX_DESKTOP_LYRICS_FONT_SP - MIN_DESKTOP_LYRICS_FONT_SP).coerceAtLeast(1f)
        val liveFraction = dragFraction ?: ((config.fontSizeSp - MIN_DESKTOP_LYRICS_FONT_SP) / fontSpan).coerceIn(0f, 1f)
        val liveSp = (MIN_DESKTOP_LYRICS_FONT_SP + liveFraction * fontSpan).roundToInt()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_desktop_lyrics_font_size")
                .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "字号",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            LiquidGlassLensSlider(
                value = { liveFraction },
                onValueChange = { logical ->
                    dragFraction = logical
                    val sp = (MIN_DESKTOP_LYRICS_FONT_SP + logical * fontSpan).roundToInt().toFloat()
                    onFontSizeChange(sp)
                },
                modifier = Modifier.weight(1f),
                tint = MaterialTheme.colorScheme.onSurface,
                trackAlpha = 0.18f,
                fillAlpha = 0.85f,
                enabled = effectiveChecked,
                style = LiquidGlassLensSliderStyle.PearlCapsule,
                onHorizontalDragChange = { dragging -> if (!dragging) dragFraction = null },
                onValueStepHaptic = { logical, lastLogical ->
                    val prev = (MIN_DESKTOP_LYRICS_FONT_SP + lastLogical * fontSpan).roundToInt()
                    val next = (MIN_DESKTOP_LYRICS_FONT_SP + logical * fontSpan).roundToInt()
                    if (prev != next) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
            )
            Text(
                text = "${liveSp} sp",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }

        SettingsInnerDivider(startIndent = 22.dp)
        // Compact single-row 6-preset color selector
        val activePreset = DESKTOP_LYRICS_COLOR_PRESETS.getOrElse(config.colorPreset) { DESKTOP_LYRICS_COLOR_PRESETS[0] }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_desktop_lyrics_color")
                .padding(start = 22.dp, end = 18.dp, top = 11.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "配色",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = activePreset.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DESKTOP_LYRICS_COLOR_PRESETS.forEach { preset ->
                    val selected = config.colorPreset == preset.index
                    val ringColor = if (selected) {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
                    }
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .testTag("settings_desktop_lyrics_color_${preset.index}")
                            .clip(CircleShape)
                            .border(if (selected) 2.dp else 1.dp, ringColor, CircleShape)
                            .clickable(
                                enabled = effectiveChecked,
                                role = Role.RadioButton,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onColorPresetChange(preset.index)
                            }
                            .padding(3.dp)
                            .clip(CircleShape)
                            .then(
                                if (preset.index == 0) {
                                    Modifier.background(
                                        Brush.sweepGradient(
                                            listOf(
                                                Color(0xFFFFD86B),
                                                Color(0xFFFF9EC4),
                                                Color(0xFF7DD3FC),
                                                Color(0xFF5CF2D6),
                                                Color(0xFFFFD86B),
                                            ),
                                        ),
                                    )
                                } else {
                                    Modifier.background(Color(preset.previewArgb))
                                },
                            )
                            .semantics { contentDescription = "桌面歌词配色 ${preset.label}" },
                    )
                }
            }
        }
    }
}

/** Orders system lyric channels so the current device's native ROM always appears first. */
internal fun orderedSystemLyricChannels(primary: SystemLyricChannelKind): List<SystemLyricChannelKind> {
    val all = listOf(
        SystemLyricChannelKind.COLOROS,
        SystemLyricChannelKind.STANDARD,
        SystemLyricChannelKind.VIVO,
        SystemLyricChannelKind.FLYME,
        SystemLyricChannelKind.CARWITH,
        SystemLyricChannelKind.SUPER_LYRIC,
    )
    return listOf(primary) + all.filterNot { it == primary }
}

/**
 * Clean 3-tier System Lyrics settings card:
 * Level 1: Master switch
 * Level 2: Current ROM primary lyric switch (immediately visible when master is ON)
 * Level 3: Collapsible drawer for other ROMs, CarWith & SuperLyric protocol
 */
@Composable
internal fun SystemLiveLyricsHierarchyCard(
    config: SystemLiveLyricsChannelsConfig,
    palette: ListeningCardPalette,
    onToggleMaster: (Boolean) -> Unit,
    onToggleColorOs: (Boolean) -> Unit,
    onToggleStandard: (Boolean) -> Unit,
    onToggleVivo: (Boolean) -> Unit,
    onToggleFlyme: (Boolean) -> Unit,
    onToggleCarWith: (Boolean) -> Unit,
    onToggleSuperLyric: (Boolean) -> Unit,
) {
    val romLabel = remember { SystemIslandCapabilities.detectedRomDisplayLabel() }
    val primaryChannel = remember { SystemIslandCapabilities.detectedPrimaryChannel() }
    val orderedChannels = remember(primaryChannel) { orderedSystemLyricChannels(primaryChannel) }
    val otherChannels = remember(orderedChannels) { orderedChannels.drop(1) }
    var otherExpanded by rememberSaveable { mutableStateOf(false) }
    var superLyricStatus by remember { mutableStateOf<SuperLyricServerStatus?>(null) }

    LaunchedEffect(otherExpanded) {
        if (otherExpanded && superLyricStatus == null) {
            superLyricStatus = SuperLyricBridge.queryStatus()
        }
    }

    val otherEnabledCount = otherChannels.count { kind ->
        when (kind) {
            SystemLyricChannelKind.COLOROS -> config.colorOs
            SystemLyricChannelKind.STANDARD -> config.standard
            SystemLyricChannelKind.VIVO -> config.vivo
            SystemLyricChannelKind.FLYME -> config.flyme
            SystemLyricChannelKind.CARWITH -> config.carWith
            SystemLyricChannelKind.SUPER_LYRIC -> config.superLyric
        }
    }

    val subtitle = if (config.masterEnabled) {
        "$romLabel · 已开 ${config.activeChannelCount} 项"
    } else {
        "已关闭"
    }

    MasterHierarchyGlassCard(
        title = "系统歌词",
        subtitle = subtitle,
        checked = config.masterEnabled,
        masterTag = "settings_system_live_lyrics",
        onToggleMaster = onToggleMaster,
    ) {
        // Level 2: Current ROM primary channel immediately visible
        SystemLyricChannelRow(
            kind = primaryChannel,
            isCurrentRom = true,
            config = config,
            superLyricStatus = superLyricStatus,
            indentStart = 22.dp,
            onToggleColorOs = onToggleColorOs,
            onToggleStandard = onToggleStandard,
            onToggleVivo = onToggleVivo,
            onToggleFlyme = onToggleFlyme,
            onToggleCarWith = onToggleCarWith,
            onToggleSuperLyric = onToggleSuperLyric,
        )

        SettingsInnerDivider(startIndent = 22.dp)

        // Level 3: Other ROMs & protocols neatly folded
        val chevronRotation by animateFloatAsState(
            targetValue = if (otherExpanded) 180f else 0f,
            label = "otherChannelsChevron",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_system_live_lyrics_expand")
                .clickable(role = Role.Button) { otherExpanded = !otherExpanded }
                .heightIn(min = 48.dp)
                .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "其他系统与协议",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "已开 $otherEnabledCount/${otherChannels.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = if (otherExpanded) "收起" else "展开",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }

        AnimatedVisibility(
            visible = otherExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                otherChannels.forEach { kind ->
                    SettingsInnerDivider(startIndent = 32.dp)
                    SystemLyricChannelRow(
                        kind = kind,
                        isCurrentRom = false,
                        config = config,
                        superLyricStatus = superLyricStatus,
                        indentStart = 32.dp,
                        onToggleColorOs = onToggleColorOs,
                        onToggleStandard = onToggleStandard,
                        onToggleVivo = onToggleVivo,
                        onToggleFlyme = onToggleFlyme,
                        onToggleCarWith = onToggleCarWith,
                        onToggleSuperLyric = onToggleSuperLyric,
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemLyricChannelRow(
    kind: SystemLyricChannelKind,
    isCurrentRom: Boolean,
    config: SystemLiveLyricsChannelsConfig,
    superLyricStatus: SuperLyricServerStatus?,
    indentStart: androidx.compose.ui.unit.Dp,
    onToggleColorOs: (Boolean) -> Unit,
    onToggleStandard: (Boolean) -> Unit,
    onToggleVivo: (Boolean) -> Unit,
    onToggleFlyme: (Boolean) -> Unit,
    onToggleCarWith: (Boolean) -> Unit,
    onToggleSuperLyric: (Boolean) -> Unit,
) {
    when (kind) {
        SystemLyricChannelKind.COLOROS -> HierarchySubSwitchRow(
            title = "ColorOS 原生媒体卡歌词",
            description = "媒体控制卡与锁屏实时歌词",
            badge = if (isCurrentRom) "当前系统" else null,
            checked = config.colorOs,
            enabled = config.masterEnabled,
            indentStart = indentStart,
            tag = "settings_live_lyrics_coloros",
            onChange = onToggleColorOs,
        )
        SystemLyricChannelKind.STANDARD -> HierarchySubSwitchRow(
            title = remember { SystemIslandCapabilities.standardChannelDisplayTitle() },
            description = "标准媒体会话歌词元数据",
            badge = if (isCurrentRom) "当前系统" else null,
            checked = config.standard,
            enabled = config.masterEnabled,
            indentStart = indentStart,
            tag = "settings_live_lyrics_standard",
            onChange = onToggleStandard,
        )
        SystemLyricChannelKind.VIVO -> HierarchySubSwitchRow(
            title = "vivo OriginOS 原子岛",
            description = "原子随身听控制联动",
            badge = if (isCurrentRom) "当前系统" else null,
            checked = config.vivo,
            enabled = config.masterEnabled,
            indentStart = indentStart,
            tag = "settings_live_lyrics_vivo",
            onChange = onToggleVivo,
        )
        SystemLyricChannelKind.FLYME -> HierarchySubSwitchRow(
            title = "Flyme 状态栏歌词",
            description = "状态栏实时歌词通道",
            badge = if (isCurrentRom) "当前系统" else null,
            checked = config.flyme,
            enabled = config.masterEnabled,
            indentStart = indentStart,
            tag = "settings_live_lyrics_flyme",
            onChange = onToggleFlyme,
        )
        SystemLyricChannelKind.CARWITH -> HierarchySubSwitchRow(
            title = "CarWith 车载歌词",
            description = "连接车机投屏时推送",
            badge = null,
            checked = config.carWith,
            enabled = config.masterEnabled,
            indentStart = indentStart,
            tag = "settings_live_lyrics_carwith",
            onChange = onToggleCarWith,
        )
        SystemLyricChannelKind.SUPER_LYRIC -> {
            val shortStatus = when {
                superLyricStatus == null -> "开源逐字歌词协议"
                !superLyricStatus.available -> "未检测到本机服务端"
                superLyricStatus.serverApiVersion >= 40 -> "已连接 V${superLyricStatus.serverApiVersion / 10} 服务端"
                else -> "已连接兼容服务端"
            }
            HierarchySubSwitchRow(
                title = "SuperLyric 协议",
                description = shortStatus,
                badge = "开源",
                checked = config.superLyric,
                enabled = config.masterEnabled,
                indentStart = indentStart,
                tag = "settings_super_lyric_protocol",
                onChange = onToggleSuperLyric,
            )
        }
    }
}

/**
 * Clean 2-tier Android 16+ / ColorOS 16+ Live Updates capsule settings card:
 * Level 1: Master switch
 * Level 2: Permission shortcut + 4 crisp per-feature toggles (immediately visible when master is ON)
 */
@Composable
internal fun FluidLiveUpdatesHierarchyCard(
    config: FluidLiveUpdatesFeatureConfig,
    liveLyricsMasterEnabled: Boolean,
    palette: ListeningCardPalette,
    onToggleMaster: (Boolean) -> Unit,
    onToggleSleepTimer: (Boolean) -> Unit,
    onToggleModelDownload: (Boolean) -> Unit,
    onToggleUpdateDownload: (Boolean) -> Unit,
    onToggleExperimentalLyric: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var status by remember(context) { mutableStateOf(FluidLiveUpdatePublisher.inspectStatus(context)) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                status = FluidLiveUpdatePublisher.inspectStatus(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (!status.platformSupported) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .settingsDetailSurface(RoundedCornerShape(22.dp))
                .testTag("settings_fluid_live_updates_unsupported")
                .heightIn(min = 56.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "原生实况胶囊",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                )
                Text(
                    text = "需 Android 16 及以上系统支持",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val permSummary = when {
        !status.notificationsEnabled -> "通知未授权"
        status.canPostPromoted -> "已授权"
        else -> "待开启权限"
    }
    val subtitle = if (config.masterEnabled) {
        "$permSummary · 已开 ${config.activeFeatureCount}/4 项"
    } else {
        "已关闭"
    }

    MasterHierarchyGlassCard(
        title = "原生实况胶囊",
        subtitle = subtitle,
        checked = config.masterEnabled,
        masterTag = "settings_fluid_live_updates",
        onToggleMaster = onToggleMaster,
    ) {
        val permTitle = if (status.isColorOsOrOplus) "流体云实况权限" else "系统实况通知权限"
        val hasPermission = status.notificationsEnabled && status.canPostPromoted
        val permDetail = when {
            !status.notificationsEnabled -> "需开启应用通知权限"
            status.canPostPromoted -> "已开启"
            else -> "前往开启实时活动权限"
        }
        val permInteraction = remember { MutableInteractionSource() }
        val permHaptic = LocalHapticFeedback.current
        val openPermissionSettings: (Boolean) -> Unit = {
            permHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            FluidLiveUpdatePublisher.openPromotionSettings(context)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_fluid_live_updates_permission")
                .toggleable(
                    value = hasPermission,
                    interactionSource = permInteraction,
                    indication = null,
                    role = Role.Switch,
                    onValueChange = openPermissionSettings,
                )
                .heightIn(min = 52.dp)
                .padding(start = 22.dp, end = 18.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = permTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = permDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = hasPermission,
                enabled = true,
                visuallyEnabled = true,
                onCheckedChange = null,
                interactionSource = permInteraction,
                settingsStyle = true,
                onDragToggle = openPermissionSettings,
            )
        }

        SettingsInnerDivider(startIndent = 22.dp)
        HierarchySubSwitchRow(
            title = "定时关闭胶囊",
            description = "顶栏倒计时与快捷延时",
            badge = null,
            checked = config.sleepTimer,
            enabled = config.masterEnabled,
            indentStart = 22.dp,
            tag = "settings_fluid_feature_sleep_timer",
            onChange = onToggleSleepTimer,
        )

        SettingsInnerDivider(startIndent = 22.dp)
        HierarchySubSwitchRow(
            title = "AI 模型下载胶囊",
            description = "后台下载与校验进度",
            badge = null,
            checked = config.modelDownload,
            enabled = config.masterEnabled,
            indentStart = 22.dp,
            tag = "settings_fluid_feature_model_download",
            onChange = onToggleModelDownload,
        )

        SettingsInnerDivider(startIndent = 22.dp)
        HierarchySubSwitchRow(
            title = "应用更新胶囊",
            description = "安装包下载与直达安装",
            badge = null,
            checked = config.updateDownload,
            enabled = config.masterEnabled,
            indentStart = 22.dp,
            tag = "settings_fluid_feature_update_download",
            onChange = onToggleUpdateDownload,
        )

        SettingsInnerDivider(startIndent = 22.dp)
        HierarchySubSwitchRow(
            title = "独立歌词胶囊",
            description = "顶栏胶囊与独立歌词卡",
            badge = "实验",
            checked = config.experimentalLyric,
            enabled = config.masterEnabled,
            indentStart = 22.dp,
            tag = "settings_experimental_live_lyric_capsule",
            onChange = onToggleExperimentalLyric,
        )
    }
}

@Composable
private fun MasterHierarchyGlassCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    masterTag: String,
    onToggleMaster: (Boolean) -> Unit,
    children: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val toggleMasterWithHaptic: (Boolean) -> Unit = { next ->
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onToggleMaster(next)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsDetailSurface(RoundedCornerShape(22.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(masterTag)
                .toggleable(
                    value = checked,
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Switch,
                    onValueChange = toggleMasterWithHaptic,
                )
                .padding(horizontal = 18.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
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
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = checked,
                enabled = true,
                visuallyEnabled = true,
                onCheckedChange = null,
                interactionSource = interaction,
                settingsStyle = true,
                onDragToggle = toggleMasterWithHaptic,
            )
        }
        AnimatedVisibility(
            visible = checked,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    thickness = 0.6.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                )
                children()
            }
        }
    }
}

@Composable
private fun HierarchySubSwitchRow(
    title: String,
    description: String,
    badge: String?,
    checked: Boolean,
    enabled: Boolean,
    indentStart: androidx.compose.ui.unit.Dp,
    tag: String,
    onChange: (Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val toggleWithFeedback: (Boolean) -> Unit = { next ->
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onChange(next)
    }
    val textAlpha = if (enabled) 1f else 0.48f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .toggleable(
                value = checked,
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = toggleWithFeedback,
            )
            .padding(start = indentStart, end = 18.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha),
                    maxLines = 1,
                )
                if (!badge.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.12f else 0.06f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha * 0.88f),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = textAlpha),
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            visuallyEnabled = enabled,
            onCheckedChange = null,
            interactionSource = interaction,
            settingsStyle = true,
            onDragToggle = toggleWithFeedback,
        )
    }
}

@Composable
private fun SettingsInnerDivider(startIndent: androidx.compose.ui.unit.Dp = 22.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startIndent, end = 18.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
    )
}
