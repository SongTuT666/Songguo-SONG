package com.songguomusic.app.ui.screens.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.player.AudioOutputCategory
import com.songguomusic.app.player.AudioOutputDeviceInfo
import com.songguomusic.app.player.AutoEqParser
import com.songguomusic.app.player.DeviceAcousticProfile
import com.songguomusic.app.player.EqPreset
import com.songguomusic.app.player.PARAMETRIC_EQ_BAND_FREQUENCIES_HZ
import com.songguomusic.app.player.PARAMETRIC_EQ_BAND_LABELS
import com.songguomusic.app.player.PARAMETRIC_EQ_MAX_DB
import com.songguomusic.app.player.PARAMETRIC_EQ_MIN_DB
import com.songguomusic.app.player.ParametricEqConfig
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.GlassSwitch as Switch
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Per-output-device acoustic profile controller & live Bluetooth codec telemetry card.
 * Automatically remembers and recalls PEQ / AutoEQ, ReplayGain, and Pure Spatial settings
 * separately for Speaker, each Bluetooth headset, Wired headphones, USB DAC, and Car audio.
 */
@Composable
internal fun DeviceAcousticProfileCard(
    activeDevice: AudioOutputDeviceInfo,
    autoProfileEnabled: Boolean,
    savedProfiles: Map<String, DeviceAcousticProfile>,
    palette: ListeningCardPalette,
    enabled: Boolean,
    onToggleAutoProfile: (Boolean) -> Unit,
    onApplyProfile: (DeviceAcousticProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onRefreshOutputDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val mutedInk = MaterialTheme.colorScheme.onSurfaceVariant
    val isDark = LocalSongChromeDark.current
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(24.dp)

    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        onRefreshOutputDevice()
        if (granted) {
            AppNoticeCenter.post("已授权读取实时蓝牙编码")
        }
    }

    val deviceIcon = when (activeDevice.category) {
        AudioOutputCategory.SPEAKER -> Icons.Rounded.Speaker
        AudioOutputCategory.WIRED -> Icons.Rounded.Headphones
        AudioOutputCategory.USB_DAC -> Icons.Rounded.Usb
        AudioOutputCategory.BLUETOOTH_HEADSET -> Icons.Rounded.BluetoothAudio
        AudioOutputCategory.BLUETOOTH_CAR -> Icons.Rounded.DirectionsCar
        AudioOutputCategory.OTHER -> Icons.Rounded.Headphones
    }
    val hasSavedForActive = activeDevice.profileKey in savedProfiles
    val sortedProfiles = remember(savedProfiles) {
        savedProfiles.values.sortedByDescending { it.updatedAtMs }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .settingsDetailSurface(shape)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("settings_device_acoustic_profile_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val toggleInteraction = remember { MutableInteractionSource() }
        val toggleAuto: (Boolean) -> Unit = { checked ->
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onToggleAutoProfile(checked)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = autoProfileEnabled,
                    interactionSource = toggleInteraction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = toggleAuto,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "按输出设备自动记忆声学方案",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = ink,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "为外放、蓝牙耳机、USB DAC 与车载分别记住 PEQ、响度与纯净直通",
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedInk,
                )
            }
            Switch(
                checked = autoProfileEnabled,
                enabled = enabled,
                visuallyEnabled = enabled,
                onCheckedChange = null,
                interactionSource = toggleInteraction,
                settingsStyle = true,
                onDragToggle = toggleAuto,
                modifier = Modifier.testTag("settings_device_auto_profile_switch"),
            )
        }

        // Live active output device & Bluetooth codec status strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(ink.copy(alpha = if (isDark) 0.08f else 0.055f))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = deviceIcon,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = activeDevice.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val tagText = when {
                        hasSavedForActive && autoProfileEnabled -> "已独立记忆"
                        activeDevice.displayName == activeDevice.category.label -> "当前输出"
                        else -> activeDevice.category.label
                    }
                    Text(
                        text = tagText,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.accent.copy(alpha = 0.16f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                val btCodecText = activeDevice.bluetoothCodec?.formatCompact()
                val subtitle = when {
                    btCodecText != null -> "蓝牙实况：$btCodecText"
                    activeDevice.bluetoothPermissionMissing -> "已连蓝牙音频，授权后可显示 LDAC / LHDC / aptX 实时编码"
                    activeDevice.isBluetooth -> "蓝牙音频已连接，播放时自动同步实时编码"
                    else -> "当前路由：${activeDevice.category.label}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (activeDevice.bluetoothPermissionMissing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.accent.copy(alpha = 0.22f))
                        .border(0.8.dp, palette.accent.copy(alpha = 0.52f), CircleShape)
                        .clickable(enabled = enabled) {
                            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("settings_bt_codec_permission_btn"),
                ) {
                    Text(
                        text = "授权编码",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                    )
                }
            }
        }

        // Saved per-device profiles chips
        if (sortedProfiles.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "已记忆设备方案（${sortedProfiles.size}）",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedInk,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (profile in sortedProfiles) {
                        val isCurrent = profile.profileKey == activeDevice.profileKey
                        val eqDesc = if (profile.eqConfig.enabled) profile.eqConfig.displayName else "EQ关"
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (isCurrent) palette.accent.copy(alpha = 0.24f)
                                    else ink.copy(alpha = 0.07f),
                                )
                                .border(
                                    width = 0.8.dp,
                                    color = if (isCurrent) palette.accent.copy(alpha = 0.54f) else ink.copy(alpha = 0.12f),
                                    shape = CircleShape,
                                )
                                .clickable(enabled = enabled) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onApplyProfile(profile)
                                    AppNoticeCenter.post("已应用「${profile.displayName}」声学方案")
                                }
                                .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = "${profile.displayName} · $eqDesc",
                                fontSize = 11.sp,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isCurrent) ink else mutedInk,
                                maxLines = 1,
                            )
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "删除设备方案",
                                tint = mutedInk.copy(alpha = 0.72f),
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = enabled) {
                                        onDeleteProfile(profile.profileKey)
                                    },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Song-native Liquid Glass 10-Band Float32 Parametric Equalizer control card.
 * Features preset glass pills, smooth vertical interactive faders (31 Hz - 16 kHz),
 * full AutoEQ ParametricEQ / GraphicEQ import & export, automatic anti-clipping preamp headroom,
 * and instant zero-stutter audio updates.
 */
@Composable
internal fun ParametricEqSettingsCard(
    config: ParametricEqConfig,
    palette: ListeningCardPalette,
    enabled: Boolean,
    onConfigChange: (ParametricEqConfig) -> Unit,
    modifier: Modifier = Modifier,
    activeDeviceName: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onSurface
    val mutedInk = MaterialTheme.colorScheme.onSurfaceVariant
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(24.dp)
    val gains = config.sanitizedGains

    var showAutoEqImportDialog by remember { mutableStateOf(false) }

    val openAutoEqFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                try {
                    val loaded = context.contentResolver.openInputStream(uri)?.use { stream ->
                        val maxBytes = 256 * 1024
                        val buf = ByteArray(maxBytes + 1)
                        var offset = 0
                        while (offset < buf.size) {
                            val read = stream.read(buf, offset, buf.size - offset)
                            if (read <= 0) break
                            offset += read
                        }
                        if (offset > maxBytes) null else String(buf, 0, offset, Charsets.UTF_8)
                    }
                    loaded?.let { AutoEqParser.parse(it) }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }
            if (parsed != null) {
                onConfigChange(parsed.config)
                showAutoEqImportDialog = false
                AppNoticeCenter.post("已导入 ${parsed.formatLabel}（${parsed.filterCount} 段）")
            } else {
                AppNoticeCenter.post("未能识别 AutoEQ 参数格式，支持 ParametricEQ 与 GraphicEQ", failure = true)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .settingsDetailSurface(shape)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("settings_parametric_eq_card"),
    ) {
        val toggleInteraction = remember { MutableInteractionSource() }
        val toggleEq: (Boolean) -> Unit = { checked ->
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onConfigChange(config.copy(enabled = checked))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = config.enabled,
                    interactionSource = toggleInteraction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = toggleEq,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "参量均衡器 (10 段 / AutoEQ)",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = ink,
                )
                Spacer(Modifier.height(2.dp))
                val summary = if (!config.enabled) {
                    "全程 Float32 运算 · 支持 AutoEQ 导入导出与防削波前置"
                } else {
                    val preamp = config.autoPreampDb
                    val preampText = if (preamp < -0.05f) String.format(Locale.US, " · 前置 %.1f dB", preamp) else " · 0 dB 直通"
                    val modeTag = if (config.usesAutoEqParametricBands) {
                        "AutoEQ ${config.effectiveParametricBands.size}段"
                    } else {
                        config.displayName
                    }
                    "当前：$modeTag$preampText"
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedInk,
                )
            }
            Switch(
                checked = config.enabled,
                enabled = enabled,
                visuallyEnabled = enabled,
                onCheckedChange = null,
                interactionSource = toggleInteraction,
                settingsStyle = true,
                onDragToggle = toggleEq,
                modifier = Modifier.testTag("settings_parametric_eq_switch"),
            )
        }

        AnimatedVisibility(
            visible = config.enabled,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = ink.copy(alpha = 0.08f))
                Spacer(Modifier.height(10.dp))

                // Keep a local working copy + pending submitted snapshot queue so finger lift,
                // rapid multi-band drags/taps, and preset/reset clicks never snap back to stale DataStore echoes.
                val workingGains = remember { androidx.compose.runtime.mutableStateListOf<Float>().apply { addAll(gains) } }
                val pendingLocalGains = remember { ArrayDeque<List<Float>>() }
                var lastSyncedExternalGains by remember { mutableStateOf(gains) }
                var activeDragCount by remember { mutableIntStateOf(0) }
                fun submitLocalGains(nextConfig: ParametricEqConfig) {
                    val snapshot = nextConfig.sanitizedGains
                    for (i in snapshot.indices) {
                        if (i < workingGains.size && workingGains[i] != snapshot[i]) {
                            workingGains[i] = snapshot[i]
                        }
                    }
                    if (pendingLocalGains.size >= 32) pendingLocalGains.removeFirst()
                    pendingLocalGains.addLast(snapshot)
                    onConfigChange(nextConfig)
                }
                androidx.compose.runtime.LaunchedEffect(gains) {
                    if (gains == lastSyncedExternalGains) return@LaunchedEffect
                    lastSyncedExternalGains = gains
                    val matchedIdx = pendingLocalGains.indexOf(gains)
                    if (matchedIdx >= 0) {
                        repeat(matchedIdx + 1) {
                            if (pendingLocalGains.isNotEmpty()) pendingLocalGains.removeFirst()
                        }
                        return@LaunchedEffect
                    }
                    // Genuine external change (device profile switch, AutoEQ import, etc.).
                    pendingLocalGains.clear()
                    if (activeDragCount == 0) {
                        for (i in gains.indices) {
                            if (i < workingGains.size && workingGains[i] != gains[i]) {
                                workingGains[i] = gains[i]
                            }
                        }
                    }
                }
                val latestSubmitLocalGains by androidx.compose.runtime.rememberUpdatedState(::submitLocalGains)

                // Preset pills + Reset action
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (preset in EqPreset.entries) {
                            if (preset == EqPreset.CUSTOM && config.preset != EqPreset.CUSTOM) continue
                            val selected = config.preset == preset
                            Box(
                                modifier = Modifier
                                    .height(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) palette.accent.copy(alpha = 0.28f)
                                        else ink.copy(alpha = 0.07f),
                                    )
                                    .border(
                                        width = 0.85.dp,
                                        color = if (selected) palette.accent.copy(alpha = 0.58f) else ink.copy(alpha = 0.12f),
                                        shape = CircleShape,
                                    )
                                    .clickable(enabled = enabled) {
                                        if (selected) return@clickable
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        submitLocalGains(
                                            ParametricEqConfig(
                                                enabled = true,
                                                preset = preset,
                                                bandGainsDb = preset.defaultGainsDb,
                                            ),
                                        )
                                    }
                                    .padding(horizontal = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (preset == EqPreset.CUSTOM && !config.profileLabel.isNullOrBlank()) {
                                        config.profileLabel
                                    } else {
                                        preset.label
                                    },
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) ink else mutedInk,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    if (config.hasNonZeroGain) {
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(CircleShape)
                                .background(ink.copy(alpha = 0.08f))
                                .border(0.85.dp, ink.copy(alpha = 0.14f), CircleShape)
                                .clickable(enabled = enabled) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    submitLocalGains(
                                        ParametricEqConfig(
                                            enabled = true,
                                            preset = EqPreset.FLAT,
                                            bandGainsDb = EqPreset.FLAT.defaultGainsDb,
                                        ),
                                    )
                                }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("归零", fontSize = 11.5.sp, color = mutedInk, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                if (config.usesAutoEqParametricBands) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "当前正运行 AutoEQ 精准参量滤波（${config.effectiveParametricBands.size} 段 PK/LSC/HSC）；拖动下方任意推子可切换为手动 10 段微调",
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        color = palette.accent.copy(alpha = 0.90f),
                    )
                }

                Spacer(Modifier.height(14.dp))

                // 10-Band Vertical Interactive Faders
                Row(
                    modifier = Modifier.fillMaxWidth().height(166.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (index in PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.indices) {
                        val bandGain = workingGains.getOrElse(index) { gains[index] }
                        EqVerticalBandFader(
                            label = PARAMETRIC_EQ_BAND_LABELS[index],
                            gainDb = bandGain,
                            accent = palette.accent,
                            ink = ink,
                            mutedInk = mutedInk,
                            enabled = enabled,
                            onDragStateChange = { dragging ->
                                activeDragCount = (activeDragCount + if (dragging) 1 else -1).coerceAtLeast(0)
                            },
                            onGainChange = { newGain ->
                                if (index < workingGains.size) {
                                    workingGains[index] = newGain
                                }
                                latestSubmitLocalGains(
                                    ParametricEqConfig(
                                        enabled = true,
                                        preset = EqPreset.CUSTOM,
                                        bandGainsDb = workingGains.toList(),
                                    ),
                                )
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = ink.copy(alpha = 0.08f))
                Spacer(Modifier.height(10.dp))

                // AutoEQ Import & Export controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .clip(CircleShape)
                            .background(ink.copy(alpha = 0.075f))
                            .border(0.85.dp, ink.copy(alpha = 0.14f), CircleShape)
                            .clickable(enabled = enabled) { showAutoEqImportDialog = true }
                            .padding(horizontal = 12.dp)
                            .testTag("settings_autoeq_import_btn"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = null,
                            tint = ink.copy(alpha = 0.85f),
                            modifier = Modifier.size(14.dp),
                        )
                        Text("导入 AutoEQ", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = ink)
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .clip(CircleShape)
                            .background(ink.copy(alpha = 0.075f))
                            .border(0.85.dp, ink.copy(alpha = 0.14f), CircleShape)
                            .clickable(enabled = enabled) {
                                val exported = AutoEqParser.exportParametricText(config, activeDeviceName)
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("SongAutoEQ", exported))
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                AppNoticeCenter.post("已复制 AutoEQ 参数到剪贴板")
                            }
                            .padding(horizontal = 12.dp)
                            .testTag("settings_autoeq_export_btn"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = ink.copy(alpha = 0.85f),
                            modifier = Modifier.size(14.dp),
                        )
                        Text("导出 AutoEQ", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = ink)
                    }
                }
            }
        }
    }

    if (showAutoEqImportDialog) {
        AutoEqImportDialog(
            palette = palette,
            onPickFile = { openAutoEqFileLauncher.launch(arrayOf("text/*", "*/*")) },
            onImportText = { rawText ->
                scope.launch {
                    val parsed = withContext(Dispatchers.Default) {
                        AutoEqParser.parse(rawText)
                    }
                    if (parsed != null) {
                        onConfigChange(parsed.config)
                        showAutoEqImportDialog = false
                        AppNoticeCenter.post("已导入 ${parsed.formatLabel}（${parsed.filterCount} 段）")
                    } else {
                        AppNoticeCenter.post("格式无法识别：请粘贴 AutoEQ ParametricEQ 或 GraphicEQ 文本", failure = true)
                    }
                }
            },
            onDismiss = { showAutoEqImportDialog = false },
        )
    }
}

@Composable
private fun AutoEqImportDialog(
    palette: ListeningCardPalette,
    onPickFile: () -> Unit,
    onImportText: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val isDark = LocalSongChromeDark.current
    var text by remember { mutableStateOf("") }

    LiquidGlassDialogFrame(
        title = "导入 AutoEQ 参数",
        song = null,
        glassColor = palette.accent,
        onDismiss = onDismiss,
        dimBackdrop = true,
        readingSurfaceBlurDp = 14f,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "支持标准 EqualizerAPO / AutoEQ（Preamp + Filter ON PK/LSC/HSC）与 Wavelet GraphicEQ 文本。",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(ink.copy(alpha = 0.08f))
                        .clickable {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = runCatching {
                                clipboard?.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                            }.getOrNull().orEmpty()
                            if (clip.isBlank()) {
                                AppNoticeCenter.post("剪贴板为空", failure = true)
                            } else {
                                text = clip.take(256_000)
                            }
                        }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, tint = ink, modifier = Modifier.size(15.dp))
                    Text("从剪贴板粘贴", style = MaterialTheme.typography.labelMedium, color = ink)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(ink.copy(alpha = 0.08f))
                        .clickable(onClick = onPickFile)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(Icons.Rounded.FileOpen, contentDescription = null, tint = ink, modifier = Modifier.size(15.dp))
                    Text("选择 .txt 文件", style = MaterialTheme.typography.labelMedium, color = ink)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 210.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isDark) Color.Black.copy(alpha = 0.22f) else ink.copy(alpha = 0.055f))
                    .border(0.8.dp, ink.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = "Preamp: -6.2 dB\nFilter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70\nFilter 2: ON PK Fc 240 Hz Gain -2.3 dB Q 1.41",
                        style = MaterialTheme.typography.labelSmall,
                        color = muted.copy(alpha = 0.55f),
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    textStyle = MaterialTheme.typography.labelSmall.copy(color = ink, lineHeight = 16.sp),
                    cursorBrush = SolidColor(ink),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(CircleShape)
                    .background(palette.accent.copy(alpha = if (text.isNotBlank()) 0.30f else 0.12f))
                    .border(0.85.dp, palette.accent.copy(alpha = 0.55f), CircleShape)
                    .clickable(enabled = text.isNotBlank()) { onImportText(text) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "解析并立即生效",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (text.isNotBlank()) ink else muted,
                )
            }
        }
    }
}

@Composable
private fun EqVerticalBandFader(
    label: String,
    gainDb: Float,
    accent: Color,
    ink: Color,
    mutedInk: Color,
    enabled: Boolean,
    onDragStateChange: (Boolean) -> Unit,
    onGainChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    var liveGain by remember { mutableFloatStateOf(gainDb) }
    var dragging by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(gainDb, dragging) {
        if (!dragging) {
            liveGain = gainDb
        }
    }
    val latestOnDragStateChange by androidx.compose.runtime.rememberUpdatedState(onDragStateChange)
    val latestOnGainChange by androidx.compose.runtime.rememberUpdatedState(onGainChange)
    DisposableEffect(Unit) {
        onDispose {
            if (dragging) {
                dragging = false
                latestOnDragStateChange(false)
            }
        }
    }
    val snappedText = remember(liveGain) {
        val rounded = (liveGain * 2f).roundToInt() / 2f
        when {
            abs(rounded) < 0.05f -> "0"
            rounded > 0f -> "+${if (rounded % 1f == 0f) rounded.toInt().toString() else "%.1f".format(rounded)}"
            else -> if (rounded % 1f == 0f) rounded.toInt().toString() else "%.1f".format(rounded)
        }
    }

    fun updateFromY(y: Float, heightPx: Float) {
        if (heightPx <= 0f) return
        val topPad = heightPx * 0.08f
        val usable = (heightPx - topPad * 2f).coerceAtLeast(1f)
        val fraction = ((y - topPad) / usable).coerceIn(0f, 1f)
        val rawDb = PARAMETRIC_EQ_MAX_DB - fraction * (PARAMETRIC_EQ_MAX_DB - PARAMETRIC_EQ_MIN_DB)
        val stepped = ((rawDb * 2f).roundToInt() / 2f).coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB)
        if (abs(stepped - liveGain) >= 0.25f) {
            if (stepped == 0f && liveGain != 0f) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            liveGain = stepped
            latestOnGainChange(stepped)
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = snappedText,
            fontSize = 9.sp,
            lineHeight = 11.sp,
            fontWeight = if (abs(liveGain) >= 0.1f) FontWeight.SemiBold else FontWeight.Normal,
            color = if (abs(liveGain) >= 0.1f) ink.copy(alpha = 0.90f) else mutedInk.copy(alpha = 0.65f),
            maxLines = 1,
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(
                        onDoubleTap = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            liveGain = 0f
                            latestOnGainChange(0f)
                        },
                        onTap = { offset ->
                            updateFromY(offset.y, size.height.toFloat())
                        },
                    )
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectVerticalDragGestures(
                        onDragStart = {
                            if (!dragging) {
                                dragging = true
                                latestOnDragStateChange(true)
                            }
                        },
                        onDragEnd = {
                            if (dragging) {
                                dragging = false
                                latestOnDragStateChange(false)
                            }
                        },
                        onDragCancel = {
                            if (dragging) {
                                dragging = false
                                latestOnDragStateChange(false)
                            }
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            updateFromY(change.position.y, size.height.toFloat())
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                val topPad = size.height * 0.08f
                val bottomPad = size.height - topPad
                val midY = (topPad + bottomPad) * 0.5f
                val trackWidth = 4.dp.toPx()
                val frac = (PARAMETRIC_EQ_MAX_DB - liveGain) / (PARAMETRIC_EQ_MAX_DB - PARAMETRIC_EQ_MIN_DB)
                val thumbY = topPad + frac.coerceIn(0f, 1f) * (bottomPad - topPad)

                // Recessed glass groove
                drawRoundRect(
                    color = ink.copy(alpha = 0.12f),
                    topLeft = Offset(cx - trackWidth / 2f, topPad),
                    size = Size(trackWidth, bottomPad - topPad),
                    cornerRadius = CornerRadius(trackWidth / 2f, trackWidth / 2f),
                )
                // 0 dB hairline detent
                drawLine(
                    color = ink.copy(alpha = 0.28f),
                    start = Offset(cx - 6.dp.toPx(), midY),
                    end = Offset(cx + 6.dp.toPx(), midY),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                // Active bipolar gain bar from 0 dB to thumb
                if (abs(thumbY - midY) > 1f) {
                    val barTop = minOf(midY, thumbY)
                    val barHeight = abs(thumbY - midY)
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(accent.copy(alpha = 0.92f), accent.copy(alpha = 0.58f)),
                            startY = barTop,
                            endY = barTop + barHeight,
                        ),
                        topLeft = Offset(cx - trackWidth / 2f, barTop),
                        size = Size(trackWidth, barHeight),
                        cornerRadius = CornerRadius(trackWidth / 2f, trackWidth / 2f),
                    )
                }
                // Frosted glass thumb bead
                val thumbR = 6.2.dp.toPx()
                drawCircle(
                    color = Color.Black.copy(alpha = 0.16f),
                    radius = thumbR + 1.dp.toPx(),
                    center = Offset(cx, thumbY + 1.dp.toPx()),
                )
                drawCircle(
                    color = if (abs(liveGain) >= 0.1f) accent else ink.copy(alpha = 0.85f),
                    radius = thumbR,
                    center = Offset(cx, thumbY),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.72f),
                    radius = thumbR * 0.44f,
                    center = Offset(cx - thumbR * 0.15f, thumbY - thumbR * 0.18f),
                )
            }
        }

        Text(
            text = label,
            fontSize = 9.5.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Medium,
            color = mutedInk.copy(alpha = 0.84f),
            maxLines = 1,
        )
    }
}
