package com.songguomusic.app.update

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.glassDismissAction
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
    const val VERSION_CODE = 45
    const val VERSION_NAME = "1.0.41"

    val MARKDOWN = """
        ### 新功能与体验优化
        - **AI 沉浸舞台与 AI 智能混音大幅提速**：AI 沉浸舞台新增低码率渐进流式分析、邻曲后台预分析与本地特征缓存复用，并区分「缓存复用」与「实时分析」状态，告别进入沉浸页长时间等待；AI 混音同步支持低码率快读与缓存提速，大幅缩短双曲混音准备耗时。
        - **沉浸页混音切歌粒子封面丝滑优化**：优化切歌边深图计算并改为 GPU 纹理句柄直接交换，混音交接期提升原生采样频率并错峰节拍/冷解码与双语歌词网格预算，消除混音跳到下一首歌时粒子封面卡顿与二次重绘。
        - **下拉刷新与歌单播放动效升级**：每日推荐（CD 唱片架与列表）及推荐歌单页下拉刷新移除多余小图标，改为联动右上角液态玻璃刷新按钮 Q 弹缩放与旋转动效（无右上角刷新按钮的普通歌单仍保留小图标）；歌单正在播放的当前歌曲行取消外框、在封面展示 4 柱律动动画，且歌名与歌手名同步高亮。
        - **多音源自动续期与账号健康检查**：新增 QQ 音乐官方 `musickey` 单飞自动续期、酷狗官方 `v5/login_by_token` 自动续期（概念版/标准版双支持），并接入切源与回前台全音源登录健康检查及过期提示；精简 QQ 音乐更多菜单（移除官方链接两项）。
        - **全面性能优化与安装包瘦身**：完成五轮深度缺陷排查与性能/功耗优化，精简冗余依赖与合并打包资源并新增启动配置（`startup-prof`），进一步降低冷启动、滑动渲染及待机能耗，安装包体积更轻巧。

        ### 问题修复
        - 修复更新后首次启动「版本更新说明」弹窗因首页首屏资源刷新导致先弹出、快速消失再弹出的闪烁问题。
        - 修复 QQ 音乐《小情歌》等非 VIP 免费曲目仅播放 60 秒试听的问题，支持完整时长播放，并完善 VIP 曲目与多通道播放回退。
        - 修复 QQ 音乐及酷狗后台静默续票后误报「QQ 音乐账号已切换，请返回音乐库重新打开」导致歌单被清空的问题。
        - 修复汽水音乐已授权整曲播放、带独立文字轨 AAC 播放及旧试听误复用的问题。
        - 修复歌单内点击歌曲播放后直接返回时底部播放条跳闪的问题，改为共享封面平滑回落至迷你播放条。
        - 修复后台久回应用进入歌单首次点击歌曲偶发无反应的问题。
        - 修复每日推荐 CD 唱片暂停合盒无动画、主页底栏变高跳动，以及设置开关在返回预测/右滑按住时变灰的问题。

        ### 实验性功能说明
        - **AI 混音增强 / AI 沉浸舞台 / 端侧中文 AI 逐字对齐**均默认保持关闭，需手动开启或按需导入模型资源；其中 AI 混音效果仍处于实验打磨阶段且会额外占用性能与电量，仅供体验。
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
        preserveBackdropColor = true,
        readingSurfaceBlurDp = 10f,
        buttonGlassExpansion = false,
        refractCardContent = false,
        motionSourceKey = PostUpdateReleaseNotesDialogKey,
        overlayTag = "post_update_notes_overlay",
        reopenInputAllowed = false,
        cardCenterYFraction = 0.48f,
        cardHorizontalPadding = 20.dp,
        cardCenterAboveIme = false,
        cardOpeningBounce = true,
    ) {
        val ink = MaterialTheme.colorScheme.onSurface
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val panel = LocalGlassPanelMotion.current
        val acceptsInput = panel?.closing != true && panel?.parentBackGestureActive != true
        val dismiss = glassDismissAction(onDismiss)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .testTag("post_update_release_notes_dialog"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "版本更新说明",
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(ink.copy(alpha = 0.09f))
                        .border(0.8.dp, ink.copy(alpha = 0.16f), RoundedCornerShape(percent = 50))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "v$versionName",
                        style = MaterialTheme.typography.labelMedium,
                        color = ink,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 430.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 13.dp, bottom = 6.dp)
                    .testTag("post_update_release_notes_scroll"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReleaseNotesFormattedBody(
                    rawNotes = releaseNotes,
                    ink = ink,
                    muted = muted,
                )
            }

            Spacer(Modifier.height(14.dp))
            UpdateActionButton(
                label = "知道了",
                onClick = dismiss,
                enabled = acceptsInput,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("post_update_release_notes_confirm"),
                containerColor = ink.copy(alpha = 0.12f),
                borderColor = ink.copy(alpha = 0.22f),
                contentColor = ink,
            )
        }
    }
}
