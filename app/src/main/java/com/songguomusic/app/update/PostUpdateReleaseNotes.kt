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
    const val VERSION_CODE = 49
    const val VERSION_NAME = "1.0.45"

    val MARKDOWN = """
        ### 新功能
        - **高精浮点音质与发烧声学**：默认解锁 32-bit 浮点 / 24-bit 高精直出，在「设置 → 解码与音质」新增 Android 14+ USB DAC 独占直通、纯净防空间染音、10 段液态玻璃参量均衡器（PEQ）及响度均衡，完整支持配置备份。
        - **120Hz 桌面悬浮歌词**：跨应用高清逐字悬浮显示，配备珠光液态玻璃快捷工具栏、触摸穿透锁定、应用内自动隐藏与游戏横屏独立避让适配。
        - **逐字歌词多维进阶**：AMLL 音节级词库拓展至酷狗、汽水、波点与本地曲目并接入 LRCLIB 兜底；新增日语振假名同频点亮、离线日/韩音译与「翻译 / 音译 / 双显」三行同显、分段校时与零遮挡实时预览、多格式歌词导入及 TTML / LRC 导出，以及已装干声模型时的干声增强校时。
        - **全平台会员分级与酷狗概念 VIP 自动领**：账号卡片昵称旁展示各音源对应会员分级称呼；酷狗概念版每日签到后自动接力升级领取概念 VIP。

        ### 体验优化
        - **播放页音质调节卡重设计**：顶部新增多行分色「真实信号链」直显解码与输出规格，本地与插件曲目同步提供规格徽章；全列左对齐搭配随封面动态取色的微光选中胶囊，展开 Q 弹、收起顺滑零回弹。
        - **多音源高阶品质与声学细节**：解锁波点 Hi-Res 及更多 QQ / 酷狗高阶音质候选，升级 AI 混音高精抗混叠重采样与交叉淡化防削波，默认关闭弱网自动降档。
        - **歌词观感、账号卡与更新弹窗精修**：升级长音微缩放、长词波纹浮升与背景和声呼吸展收；账号卡改以头像同心流光彩环标识当前音源、展开退出按钮 Q 弹弹出；重绘更新说明弹窗与丝缎磨砂底部按钮，并支持在「设置 → 软件更新」随时点击当前版本回看。
        - **相纸歌片交互与酷狗跳转提速**：日推相纸歌片长歌词改为单行平滑横滚并常驻底部译文，小图滑行停稳前可直点放大；大幅提升酷狗「查看歌手」进入速度。

        ### 问题修复
        - 修复切换音质后原本无权益或不可用档位误亮的问题。
        - 修复 iQOO 等 Android 16+ 机型开启定时关闭可能闪退的问题，并修复非 ColorOS 实况歌词、魅族状态栏歌词串扰及多处防崩溃边界（ColorOS 流体云体验保持不变）。
        - 修复每日推荐下拉刷新歌曲不变时背景跳闪、相纸歌片英文混排字形裁切，以及账号卡长昵称与徽章偶发重叠的问题。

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
