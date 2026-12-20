package com.songguomusic.app.ui.screens.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.ai.StemResources
import com.songguomusic.app.lyrics.alignment.AlignmentResources
import com.songguomusic.app.player.MixDiagnostics
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.LocalPlaybackLight
import com.songguomusic.app.ui.components.glassReadabilityParameters
import com.songguomusic.app.ui.glass.GlassAppearance
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateLiquidGlassButtonBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun StemSettings(palette: ListeningCardPalette, enabled: Boolean) {
    val app = LocalContext.current.applicationContext
    val resources = remember(app) { StemResources.get(app) }
    var state by remember(resources) { mutableStateOf(resources.state) }
    DisposableEffect(resources) {
        val stop = resources.watch { state = it }
        onDispose { stop() }
    }
    OnDeviceModelSettingsSection(
        available = state.available,
        stateKey = state,
        title = "AI 混音增强",
        description = null,
        unsupportedTag = "settings_ai_stems_unsupported",
        switchTag = "settings_ai_stems",
        resourceTag = "settings_ai_resources",
        actionTagPrefix = "settings_ai_",
        promptLabel = "stemPrompt",
        checked = state.enabled,
        busy = state.busy,
        percent = state.percent,
        controlsProvider = { confirm, pickerFailed -> state.controls(confirm, pickerFailed) },
        resourceTitle = { asking ->
            when {
                !asking -> "AI 混音资源"
                state.ready -> "删除模型和缓存？"
                else -> "清除下载？"
            }
        },
        palette = palette,
        enabled = enabled,
        canRunAction = { action -> action == StemAction.PAUSE || resources.state == state },
        onSwitchChange = { wantOn ->
            if (wantOn && !state.ready) resources.download() else resources.enable(wantOn)
        },
        onDownload = resources::download,
        onImportUri = resources::importModel,
        onPause = resources::stop,
        onDelete = resources::delete,
    )
    MixDiagnosticsRow(enabled)
}

@Composable
private fun MixDiagnosticsRow(enabled: Boolean) {
    val motion = LocalSongMotion.current
    var expanded by remember { mutableStateOf(false) }
    val angle by animateFloatAsState(
        if (expanded) 180f else 0f, motion.spatialSpring(.75f, 550f), label = "mixDiagnosticsArrow",
    )
    Spacer(Modifier.height(6.dp))
    Column(Modifier.fillMaxWidth().settingsDetailSurface(RoundedCornerShape(22.dp))) {
        Row(
            Modifier.fillMaxWidth().testTag("settings_mix_diagnostics")
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .clickable(
                    remember { MutableInteractionSource() }, rememberGlassIconIndication(GlassPressKind.Row),
                    enabled, role = Role.Button,
                ) { expanded = !expanded }
                .heightIn(min = 48.dp).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("混音诊断", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(22.dp).graphicsLayer { rotationZ = angle })
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(motion.spatialSpring(.83f, 520f), Alignment.Top) + fadeIn(motion.optical(160)),
            exit = shrinkVertically(motion.spatialSpring(.88f, 580f), Alignment.Top) + fadeOut(motion.optical(100)),
        ) {
            MixDiagnosticsDetails(enabled && expanded)
        }
    }
}

@Composable
private fun MixDiagnosticsDetails(enabled: Boolean) {
    val lines by MixDiagnostics.lines.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val report = remember(lines) { lines.joinToString("\n") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Text(
            report.ifBlank { "请从曲首开始播放，等两首歌过渡后再回来查看。" },
            modifier = Modifier.testTag("settings_mix_diagnostics_report")
                .padding(bottom = if (report.isBlank()) 14.dp else 0.dp),
            style = MaterialTheme.typography.bodySmall, color = ink,
        )
        if (report.isNotBlank()) {
            var feedback by remember(report) { mutableStateOf<String?>(null) }
            if (feedback != null) LaunchedEffect(feedback) {
                delay(2_000L)
                feedback = null
            }
            Row(
                Modifier.align(Alignment.End).testTag("settings_mix_diagnostics_copy")
                    .clickable(
                        remember { MutableInteractionSource() }, rememberGlassIconIndication(GlassPressKind.Capsule),
                        enabled, role = Role.Button,
                    ) {
                        val copied = try {
                            context.getSystemService(ClipboardManager::class.java)?.let {
                                it.setPrimaryClip(ClipData.newPlainText("混音诊断", report))
                                true
                            } == true
                        } catch (_: RuntimeException) { false }
                        feedback = if (copied) "已复制" else "复制失败，请重试"
                    }
                    .heightIn(min = 48.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(17.dp))
                Text(feedback ?: "复制诊断", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun ClearMixCacheRow(enabled: Boolean, clear: suspend () -> Long?) {
    val scope = rememberCoroutineScope()
    val motion = LocalSongMotion.current
    val context = LocalContext.current
    val accessibility = LocalAccessibilityManager.current
    var confirm by remember(enabled) { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    BackHandler(confirm) { confirm = false }
    LaunchedEffect(confirm, result) {
        if (confirm || result != null) {
            val millis = if (confirm) 6_000L else 2_500L
            delay(accessibility?.calculateRecommendedTimeoutMillis(millis, true, true, true) ?: millis)
            confirm = false
            result = null
        }
    }
    val controls = when {
        clearing -> StemControls(StemAction.CHECKING)
        confirm -> StemControls(StemAction.CANCEL, StemAction.CONFIRM)
        else -> StemControls(StemAction.REMOVE)
    }
    val title = when {
        clearing -> "正在清除混音缓存"
        confirm -> "清除混音缓存？"
        else -> result ?: "清除混音缓存"
    }
    Row(
        Modifier.fillMaxWidth().settingsDetailSurface(RoundedCornerShape(22.dp))
            .testTag("settings_fusion_cache_clear")
            .heightIn(min = 52.dp).padding(start = 18.dp, end = 14.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            targetState = title,
            modifier = Modifier.weight(1f).padding(end = 6.dp),
            contentAlignment = Alignment.CenterStart,
            transitionSpec = {
                (fadeIn(motion.optical(135, delayMillis = 65)) + slideInVertically(motion.spatialSpring(.72f, 540f)) { it / 3 })
                    .togetherWith(fadeOut(motion.optical(85)) + slideOutVertically(motion.optical(110)) { -it / 3 })
            },
            label = "mixCachePrompt",
        ) {
            Text(it, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        }
        StemActions(controls, -1, enabled && !clearing, cache = true) { action ->
            if (!enabled || clearing) return@StemActions
            when (action) {
                StemAction.REMOVE -> { result = null; confirm = true }
                StemAction.CANCEL -> confirm = false
                StemAction.CONFIRM -> if (confirm) {
                    confirm = false
                    clearing = true
                    scope.launch {
                        try {
                            val bytes = try {
                                clear()
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            result = when (bytes) {
                                null -> "清除未完成，请重试"
                                0L -> "混音缓存已清空"
                                else -> "已清除 " + android.text.format.Formatter.formatShortFileSize(context, bytes)
                            }
                        } finally {
                            clearing = false
                        }
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
internal fun MandarinAlignmentSettings(palette: ListeningCardPalette, enabled: Boolean) {
    val app = LocalContext.current.applicationContext
    val resources = remember(app) { AlignmentResources.get(app) }
    val state by resources.state.collectAsStateWithLifecycle()
    val progress by resources.downloadProgress.collectAsStateWithLifecycle()
    val errorDetail by resources.errorDetail.collectAsStateWithLifecycle()
    val ready = state == AlignmentResources.State.READY || state == AlignmentResources.State.ACTIVE
    val busy = state == AlignmentResources.State.COPYING || state == AlignmentResources.State.CHECKING
    OnDeviceModelSettingsSection(
        available = state != AlignmentResources.State.UNSUPPORTED,
        stateKey = state,
        title = "普通话逐字对齐",
        description = "无逐字词源时在本地按音节对齐普通话歌词",
        unsupportedTag = "settings_lyric_alignment_unsupported",
        switchTag = "settings_lyric_alignment_enabled",
        resourceTag = "settings_lyric_alignment_resources",
        actionTagPrefix = "settings_lyric_align_",
        promptLabel = "lyricAlignPrompt",
        checked = state == AlignmentResources.State.ACTIVE,
        busy = busy,
        percent = if (state == AlignmentResources.State.COPYING) progress else -1,
        controlsProvider = { confirm, pickerFailed ->
            when {
                state == AlignmentResources.State.COPYING -> StemControls(
                    primary = StemAction.PAUSE,
                    detail = if (progress in 0..100) "下载中 · $progress%" else "正在连接资源服务器",
                )
                state == AlignmentResources.State.CHECKING -> StemControls(
                    primary = StemAction.CHECKING,
                    detail = "校验中",
                )
                confirm && ready -> StemControls(
                    primary = StemAction.CANCEL,
                    secondary = StemAction.CONFIRM,
                    detail = "${resources.modelSizeLabel} · 已就绪",
                )
                ready -> StemControls(
                    primary = StemAction.REMOVE,
                    detail = "${resources.modelSizeLabel} · 已就绪",
                )
                else -> StemControls(
                    primary = if (state == AlignmentResources.State.FAILED) StemAction.RETRY else StemAction.DOWNLOAD,
                    secondary = StemAction.IMPORT,
                    detail = when {
                        pickerFailed -> "无法打开文件选择器"
                        state == AlignmentResources.State.FAILED -> errorDetail ?: "下载失败，请重试或导入 .sgal"
                        else -> "约 ${resources.modelSizeLabel} · 支持在线下载或导入 .sgal"
                    },
                )
            }
        },
        resourceTitle = { asking -> if (asking) "删除普通话逐字模型？" else "普通话逐字模型" },
        palette = palette,
        enabled = enabled,
        onSwitchChange = { wantOn ->
            if (wantOn && !ready) resources.download(autoEnable = true) else if (ready) resources.enable(wantOn)
        },
        onDownload = { resources.download(autoEnable = true) },
        onImportUri = { uri -> resources.importDocument(uri, autoEnable = true) },
        onPause = resources::cancelDownload,
        onDelete = resources::remove,
    )
}

@Composable
private fun OnDeviceModelSettingsSection(
    available: Boolean,
    stateKey: Any,
    title: String,
    description: String?,
    unsupportedTag: String,
    switchTag: String,
    resourceTag: String,
    actionTagPrefix: String,
    promptLabel: String,
    checked: Boolean,
    busy: Boolean,
    percent: Int,
    controlsProvider: (confirm: Boolean, pickerFailed: Boolean) -> StemControls,
    resourceTitle: (askingConfirm: Boolean) -> String,
    palette: ListeningCardPalette,
    enabled: Boolean,
    canRunAction: (StemAction) -> Boolean = { true },
    onSwitchChange: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onImportUri: (android.net.Uri) -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
) {
    if (!available) {
        Row(
            Modifier.fillMaxWidth().settingsDetailSurface(RoundedCornerShape(22.dp))
                .testTag(unsupportedTag)
                .heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "需 64 位 ARM 设备支持",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    var confirm by remember(stateKey, enabled) { mutableStateOf(false) }
    var pickerFailed by remember(stateKey) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) it.data?.data?.let(onImportUri)
    }
    val accessibility = LocalAccessibilityManager.current
    BackHandler(confirm) { confirm = false }
    if (confirm) LaunchedEffect(Unit) {
        delay(accessibility?.calculateRecommendedTimeoutMillis(6_000, true, true, true) ?: 6_000L)
        confirm = false
    }
    PlaybackSettingSwitch(
        title = title,
        description = description,
        checked = checked,
        tag = switchTag,
        palette = palette,
        enabled = enabled && !busy,
        visuallyEnabled = !busy,
        onChange = { wantOn ->
            confirm = false
            pickerFailed = false
            onSwitchChange(wantOn)
        },
    )
    Spacer(Modifier.height(6.dp))
    val controls = controlsProvider(confirm, pickerFailed)
    val motion = LocalSongMotion.current
    Row(
        Modifier.fillMaxWidth().settingsDetailSurface(RoundedCornerShape(22.dp))
            .testTag(resourceTag)
            .heightIn(min = 52.dp).padding(start = 18.dp, end = 14.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 6.dp).animateContentSize(motion.spatialSpring(.85f, 550f))) {
            AnimatedContent(
                targetState = confirm,
                transitionSpec = {
                    (fadeIn(motion.optical(135, delayMillis = 65)) + slideInVertically(motion.spatialSpring(.72f, 540f)) { it / 3 })
                        .togetherWith(fadeOut(motion.optical(85)) + slideOutVertically(motion.optical(110)) { -it / 3 })
                        .using(null)
                },
                label = promptLabel,
            ) { asking ->
                Text(
                    resourceTitle(asking),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (controls.detail.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    controls.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        StemActions(controls, percent, enabled, tagPrefix = actionTagPrefix) { action ->
            if (!enabled || !canRunAction(action)) return@StemActions
            pickerFailed = false
            when (action) {
                StemAction.DOWNLOAD, StemAction.RESUME, StemAction.RETRY -> onDownload()
                StemAction.IMPORT -> try {
                    picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                        type = "*/*"
                    })
                } catch (_: Exception) { pickerFailed = true }
                StemAction.PAUSE -> onPause()
                StemAction.REMOVE, StemAction.DISCARD -> confirm = true
                StemAction.CANCEL -> confirm = false
                StemAction.CONFIRM -> if (confirm) {
                    confirm = false
                    onDelete()
                }
                StemAction.CHECKING -> Unit
            }
        }
    }
}

@Composable
private fun StemActions(
    controls: StemControls,
    percent: Int,
    enabled: Boolean,
    cache: Boolean = false,
    tagPrefix: String = if (cache) "settings_fusion_cache_" else "settings_ai_",
    onClick: (StemAction) -> Unit,
) {
    val motion = LocalSongMotion.current
    val shape = RoundedCornerShape(50)
    Box(contentAlignment = Alignment.CenterEnd) {
        // Keep the same glass layer through all stages. Only its left edge moves.
        UpdateLiquidGlassButtonBackdrop(shape, MaterialTheme.colorScheme.onSurface,
            Modifier.matchParentSize().padding(4.dp))
        Row(Modifier.clip(shape), verticalAlignment = Alignment.CenterVertically) {
            for (slot in listOf(controls.extra, controls.secondary)) {
                AnimatedVisibility(
                    visible = slot != null,
                    enter = expandHorizontally(motion.spatialSpring(.62f, 510f), Alignment.End) + fadeIn(motion.optical(140)),
                    exit = shrinkHorizontally(motion.spatialSpring(.78f, 580f), Alignment.End) + fadeOut(motion.optical(110)),
                ) {
                    // Keep the retiring glyph for the exit, with its hit target disabled.
                    val previous = remember { mutableStateOf(slot) }
                    if (slot != null) SideEffect { previous.value = slot }
                    val action = slot ?: previous.value ?: return@AnimatedVisibility
                    StemButton(action, percent, enabled && slot != null, cache, tagPrefix, onClick)
                }
            }
            StemButton(controls.primary, percent, enabled, cache, tagPrefix, onClick)
        }
    }
}

// Keep the operation recognizable as the cover changes. Only a small part of
// its hue comes from the current artwork, and press feedback follows the glass.
internal fun StemAction.iconColor(lightGlass: Boolean, cover: Color, pressed: Boolean): Color {
    val base = when (this) {
        StemAction.IMPORT -> if (lightGlass) Color(0xFF975000) else Color(0xFFFFCE59)
        StemAction.DOWNLOAD -> if (lightGlass) Color(0xFF0055AC) else Color(0xFF56C5FF)
        StemAction.RESUME, StemAction.CHECKING -> if (lightGlass) Color(0xFF006649) else Color(0xFF58F2AD)
        StemAction.PAUSE -> if (lightGlass) Color(0xFF006475) else Color(0xFF52E2F3)
        StemAction.RETRY -> if (lightGlass) Color(0xFF9B3F00) else Color(0xFFFFA25A)
        StemAction.DISCARD, StemAction.REMOVE -> if (lightGlass) Color(0xFFB3113A) else Color(0xFFFF758D)
        StemAction.CONFIRM -> if (lightGlass) Color(0xFFA0001C) else Color(0xFFFF526C)
        StemAction.CANCEL -> if (lightGlass) Color(0xFF264570) else Color(0xFFB4D5FF)
    }
    val rested = lerp(base, cover, if (lightGlass) .08f else .16f)
    return if (pressed) lerp(rested, if (lightGlass) Color.Black else Color.White, .52f) else rested
}

@Composable
private fun StemButton(
    action: StemAction,
    percent: Int,
    enabled: Boolean,
    cache: Boolean,
    tagPrefix: String,
    onClick: (StemAction) -> Unit,
) {
    val prefix = tagPrefix
    val description = if (!cache) action.description else when (action) {
        StemAction.REMOVE -> "清除混音缓存"
        StemAction.CONFIRM -> "确认清除混音缓存"
        StemAction.CANCEL -> "取消清除混音缓存"
        else -> "正在清除混音缓存"
    }
    val motion = LocalSongMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && enabled) .83f else 1f, motion.spatialSpring(.56f, 740f), label = "stemPress",
    )
    val lightGlass = glassReadabilityParameters()?.appearance == GlassAppearance.LIGHT
    val tint by animateColorAsState(
        action.iconColor(lightGlass, LocalPlaybackLight.current, pressed && enabled),
        motion.optical(if (pressed) 75 else 185), label = "stemInk",
    )
    val indication = rememberGlassIconIndication(GlassPressKind.Capsule)
    Box(
        Modifier.size(48.dp).testTag(prefix + action.name.lowercase())
            .semantics { contentDescription = description }
            .clickable(interaction, indication, enabled && action != StemAction.CHECKING, role = Role.Button) {
                onClick(action)
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = action,
            modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale },
            transitionSpec = {
                (fadeIn(motion.optical(145)) + scaleIn(motion.spatialSpring(.52f, 520f), .56f)) togetherWith
                    (fadeOut(motion.optical(110)) + scaleOut(motion.optical(125), .7f))
            },
            contentAlignment = Alignment.Center,
            label = "stemGlyph",
        ) { stage ->
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                when (stage) {
                    StemAction.REMOVE, StemAction.DISCARD ->
                        Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(23.dp), tint)
                    StemAction.CANCEL -> Icon(Icons.Rounded.Close, null, Modifier.size(22.dp), tint)
                    StemAction.CONFIRM -> Icon(Icons.Rounded.Check, null, Modifier.size(24.dp), tint)
                    StemAction.PAUSE, StemAction.CHECKING -> {
                        val ring = Modifier.size(29.dp)
                        if (percent >= 0 || !motion.animationsEnabled) {
                            val fraction by animateFloatAsState(percent.coerceIn(0, 100) / 100f,
                                motion.optical(140), label = "stemProgress")
                            CircularProgressIndicator({ fraction }, ring, tint, 2.dp, tint.copy(alpha = .22f))
                        } else CircularProgressIndicator(ring, tint, 2.dp)
                        if (stage == StemAction.PAUSE) SoftLiquidIcon(SoftLiquidGlyph.PAUSE, tint = tint, modifier = Modifier.size(15.dp))
                    }
                    else -> SoftLiquidIcon(
                        when (stage) {
                            StemAction.IMPORT -> SoftLiquidGlyph.LOCAL_FOLDER
                            StemAction.RESUME -> SoftLiquidGlyph.PLAY
                            StemAction.RETRY -> SoftLiquidGlyph.UPDATE_REFRESH
                            else -> SoftLiquidGlyph.CLOUD_DOWNLOAD
                        },
                        tint = tint,
                        modifier = Modifier.size(if (stage == StemAction.RESUME) 18.dp else 25.dp),
                    )
                }
            }
        }
    }
}
