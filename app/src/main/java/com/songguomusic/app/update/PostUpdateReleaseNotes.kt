package com.songguomusic.app.update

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.artworkSelectedQualityAccent
import com.songguomusic.app.ui.components.glassDismissAction
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val PostUpdateReleaseNotesDialogKey = "post_update_release_notes_dialog"

/**
 * Bundled release notes shown strictly once on the first launch after upgrading to this version.
 * Keep [VERSION_CODE] and [VERSION_NAME] synchronized with `app/build.gradle.kts` on each release.
 */
internal object CurrentVersionReleaseNotes {
    const val VERSION_CODE = 50
    const val VERSION_NAME = "1.0.46"

    val MARKDOWN = """
        ### 新功能
        - **跨音源智能换源播**：灰歌与 30 秒试听支持自动跨源补全完整版，播放页「更多」及页内胶囊支持评论区同款全宽液态玻璃换源抽屉，可手动搜源、记住本曲与一键恢复原源，完整保留原歌单与聆听记录。
        - **按设备自动记忆声学方案与 AutoEQ**：外放、有线、USB DAC、蓝牙与车载热插拔自动切换独立 EQ 与直通方案；播放页「真实信号链」新增蓝牙编码实况（LDAC / LHDC / aptX / AAC / SBC / LC3）；支持导入导出 EqualizerAPO / AutoEQ 与 Wavelet 声学曲线。
        - **边听边存与离线音频缓存**：支持动态调节缓存上限（256 MB ～ 4 GB / 不限）与仅 Wi-Fi 缓存，断网零流量离线回退播放；新增「边听边存与离线缓存」分项清理及「已缓存歌曲」独立列表页。
        - **三风格高清歌词海报**：新增液态玻璃、相纸歌片与黑胶规格三款原图分享海报，支持日语振假名、三行副标题与真实信号链水印，支持实时预览、保存相册与分享。
        - **全新品牌图标**：桌面图标与账号卡「本地音乐」头像同步焕新为黑白松鼠黑胶设计，支持 Android 13+ 主题图标取色。

        ### 体验优化
        - **中段拖进度条与逐字歌词加固**：对齐高精解码缓冲水线并在拖动跳转时让出后台抢占，消除中段拉进度条卡顿与逐字歌词反复倒退。
        - **核心架构拆分与流畅度优化**：拆分播放页、根导航、播放核、多平台账号与搜索等超大模块并收紧 Compose 重组边界，降低日常滑切与播放开销。

        ### 问题修复
        - 修复部分 Android 15+ 机型高刷触摸切模式导致页面内容滑不动，以及全新安装短内容页拖动无边缘回弹反馈的问题。
        - 修复 EQ 滑杆拖动回弹与 384 kHz 低频 AutoEQ 异常静音、缓存冷启误清与清理封面损坏缓存、清空队列状态残留、锁屏桌面歌词空跑、海报导出崩溃、网易云会员徽章丢失及定时关闭流体云无法取消等 70 余项细节缺陷。

        ### 实验性功能说明
        - **USB DAC 独占直通 / 独立歌词胶囊 / AI 混音增强 / AI 沉浸舞台 / 普通话逐字对齐**默认保持关闭，按需在设置中手动开启体验。
    """.trimIndent()
}

internal const val POST_UPDATE_NOTES_SETTLE_DELAY_MS = 180L

internal fun shouldShowPostUpdateReleaseNotes(
    statementAcknowledged: Boolean?,
    lastSeenVersionCode: Int?,
    currentVersionCode: Int,
    notesVersionCode: Int,
    notesBody: String,
    dismissedInProcess: Boolean = false,
): Boolean =
    !dismissedInProcess &&
        statementAcknowledged == true &&
        lastSeenVersionCode != null &&
        lastSeenVersionCode < currentVersionCode &&
        notesVersionCode == currentVersionCode &&
        notesBody.isNotBlank()

/**
 * Keeps an already-presented post-update dialog mounted even if cold-start readiness signals
 * (`startupReady` / `homeContentReady` / `settledMiniArtwork`) transiently flip false while
 * home playlists or artwork hydrate, preventing a flash-open -> vanish -> reopen bounce.
 */
internal fun shouldKeepPostUpdateReleaseNotesVisible(
    alreadyPresented: Boolean,
    shouldShowNotes: Boolean,
    statementDialogVisible: Boolean,
): Boolean = alreadyPresented && shouldShowNotes && !statementDialogVisible

@HiltViewModel
class PostUpdateReleaseNotesViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    private val dismissedInProcess = MutableStateFlow(false)

    // Null until DataStore emits its initial snapshot, avoiding any flash on normal launches.
    val lastSeenVersionCode: StateFlow<Int?> = combine(
        settingsRepository.lastSeenReleaseNotesVersionCode.map<Int, Int?> { it },
        dismissedInProcess,
    ) { stored, dismissed ->
        if (dismissed) maxOf(stored ?: 0, BuildConfig.VERSION_CODE) else stored
    }.stateIn(viewModelScope, SharingStarted.Lazily, null)

    fun markSeen(versionCode: Int = BuildConfig.VERSION_CODE) {
        dismissedInProcess.value = true
        viewModelScope.launch {
            settingsRepository.markReleaseNotesSeen(versionCode)
        }
    }
}

@Composable
internal fun PostUpdateReleaseNotesDialog(
    versionName: String,
    releaseNotes: String,
    glassColor: Color,
    onDismiss: () -> Unit,
) {
    LiquidGlassDialogFrame(
        title = "版本更新说明",
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = false,
        dismissEnabled = true,
        dimBackdrop = true,
        preserveBackdropColor = true,
        readingSurfaceBlurDp = 16f,
        buttonGlassExpansion = false,
        refractCardContent = false,
        motionSourceKey = PostUpdateReleaseNotesDialogKey,
        overlayTag = "post_update_notes_overlay",
        reopenInputAllowed = false,
        cardCenterYFraction = 0.49f,
        cardHorizontalPadding = 22.dp,
        cardCenterAboveIme = false,
        cardOpeningBounce = true,
    ) {
        val ink = MaterialTheme.colorScheme.onSurface
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val darkGlass = ink.luminance() > 0.5f
        val accent = remember(glassColor, darkGlass) { artworkSelectedQualityAccent(glassColor, darkGlass) }
        val panel = LocalGlassPanelMotion.current
        val acceptsInput = panel?.closing != true && panel?.parentBackGestureActive != true
        val dismiss = glassDismissAction(onDismiss)
        val scrollState = rememberScrollState()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 18.dp)
                .testTag("post_update_release_notes_dialog"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "版本更新说明",
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (darkGlass) accent.copy(alpha = 0.20f) else accent.copy(alpha = 0.12f),
                        )
                        .border(
                            0.8.dp,
                            if (darkGlass) accent.copy(alpha = 0.42f) else accent.copy(alpha = 0.28f),
                            CircleShape,
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "v$versionName",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (darkGlass) Color.White.copy(alpha = 0.96f) else accent,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(0.6.dp)
                    .background(ink.copy(alpha = if (darkGlass) 0.12f else 0.08f)),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 420.dp)
                    .releaseNotesVerticalEdgeFade(
                        fadeTop = scrollState.canScrollBackward,
                        fadeBottom = scrollState.canScrollForward,
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(top = 14.dp, bottom = 14.dp)
                        .testTag("post_update_release_notes_scroll"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ReleaseNotesFormattedBody(
                        rawNotes = releaseNotes,
                        ink = ink,
                        muted = muted,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            ReleaseNotesDialogButton(
                label = "知道了",
                onClick = dismiss,
                enabled = acceptsInput,
                glassColor = glassColor,
                primary = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("post_update_release_notes_confirm"),
            )
        }
    }
}

/** Smooth top/bottom vertical feather so scrollable release notes never clip sharply above buttons. */
internal fun Modifier.releaseNotesVerticalEdgeFade(
    fadeTop: Boolean,
    fadeBottom: Boolean,
): Modifier = if (!fadeTop && !fadeBottom) this else this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val topFadePx = 12.dp.toPx().coerceAtMost(size.height * 0.25f)
        val bottomFadePx = 22.dp.toPx().coerceAtMost(size.height * 0.30f)
        if (fadeTop && topFadePx > 0f) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startY = 0f,
                    endY = topFadePx,
                ),
                topLeft = Offset.Zero,
                size = Size(size.width, topFadePx),
                blendMode = BlendMode.DstOut,
            )
        }
        if (fadeBottom && bottomFadePx > 0f) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color.Black),
                    startY = size.height - bottomFadePx,
                    endY = size.height,
                ),
                topLeft = Offset(0f, size.height - bottomFadePx),
                size = Size(size.width, bottomFadePx),
                blendMode = BlendMode.DstOut,
            )
        }
    }

/**
 * Refined satin-frosted pill button designed specifically for Liquid Glass dialogs:
 * avoids nested Backdrop refraction punch-through so background artwork never bleeds raw
 * images through the button, while softly echoing the active cover hue.
 */
@Composable
internal fun ReleaseNotesDialogButton(
    label: String,
    onClick: () -> Unit,
    glassColor: Color,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val darkGlass = ink.luminance() > 0.5f
    val accent = remember(glassColor, darkGlass) { artworkSelectedQualityAccent(glassColor, darkGlass) }
    val motion = LocalSongMotion.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.968f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.65f, stiffness = 680f),
        label = "releaseNotesButtonScale",
    )
    val pressLift = if (pressed && enabled) 0.06f else 0f
    val alphaScale = if (enabled) 1f else 0.44f

    val pillBrush = remember(darkGlass, accent, primary, pressLift, alphaScale) {
        if (darkGlass) {
            if (primary) {
                val topTint = lerp(Color.White, accent, 0.24f)
                val bottomTint = lerp(Color.White, accent, 0.16f)
                Brush.verticalGradient(
                    listOf(
                        topTint.copy(alpha = (0.26f + pressLift) * alphaScale),
                        bottomTint.copy(alpha = (0.16f + pressLift * 0.7f) * alphaScale),
                    ),
                )
            } else {
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = (0.11f + pressLift) * alphaScale),
                        Color.White.copy(alpha = (0.06f + pressLift * 0.6f) * alphaScale),
                    ),
                )
            }
        } else {
            if (primary) {
                val base = lerp(ink, accent, 0.28f)
                Brush.verticalGradient(
                    listOf(
                        base.copy(alpha = (0.14f + pressLift) * alphaScale),
                        base.copy(alpha = (0.08f + pressLift * 0.7f) * alphaScale),
                    ),
                )
            } else {
                Brush.verticalGradient(
                    listOf(
                        ink.copy(alpha = (0.07f + pressLift) * alphaScale),
                        ink.copy(alpha = (0.04f + pressLift * 0.6f) * alphaScale),
                    ),
                )
            }
        }
    }
    val borderBrush = remember(darkGlass, accent, primary, alphaScale) {
        if (darkGlass) {
            val rimTint = if (primary) lerp(Color.White, accent, 0.30f) else Color.White
            Brush.verticalGradient(
                listOf(
                    rimTint.copy(alpha = (if (primary) 0.44f else 0.22f) * alphaScale),
                    rimTint.copy(alpha = (if (primary) 0.16f else 0.08f) * alphaScale),
                ),
            )
        } else {
            val rimTint = if (primary) lerp(ink, accent, 0.30f) else ink
            Brush.verticalGradient(
                listOf(
                    rimTint.copy(alpha = (if (primary) 0.24f else 0.14f) * alphaScale),
                    rimTint.copy(alpha = (if (primary) 0.12f else 0.07f) * alphaScale),
                ),
            )
        }
    }
    val textColor = when {
        darkGlass && primary -> Color.White.copy(alpha = 0.96f * alphaScale)
        darkGlass -> Color.White.copy(alpha = 0.84f * alphaScale)
        primary -> ink.copy(alpha = 0.94f * alphaScale)
        else -> ink.copy(alpha = 0.78f * alphaScale)
    }

    Box(
        modifier = modifier
            .height(46.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(pillBrush, CircleShape)
            .border(0.85.dp, borderBrush, CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
        )
    }
}
