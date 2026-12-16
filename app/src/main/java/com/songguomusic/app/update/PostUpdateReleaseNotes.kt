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
    const val VERSION_CODE = 44
    const val VERSION_NAME = "1.0.40"

    val MARKDOWN = """
        ### 新功能
        - **下一代播放页逐字歌词**：支持多行独立逐字演唱、长尾跨句延音与多声部同时起唱，Android 13+ 启用 AGSL 原位逐字高光渲染（低版本优化 Canvas 降级），新增逐字微浮起、长句折行优化与封面页单行逐字显示，动态/全高帧率模式支持 120Hz 歌词渲染。
        - **原生 AI 人声强弱调光与结构化歌词**：内置原生 50Hz 人声曲线分析与缓存复用，歌词点亮强度随真实歌声起伏；支持网易云罗马音、跨源补全逐字/翻译/罗马音、TTML 多角色对唱与背景和声、按曲 50ms 细调（长按 500ms）及 AI 混音双曲同时显示。
        - **多平台主页发现卡片与自由排版**：网易云主页升级为「雷达歌单」与可刷新 6 组的「专属歌单」；酷狗、QQ 音乐新增「刷歌」（全新液态玻璃模式/场景弹窗，切换后轻点卡片播放）、「猜你喜欢」与「推荐歌单」独立歌单页；波点音乐新增「私人推荐」「新鲜探索」「热歌熟悉」「AI DJ」（定制图标）四张小卡；全音源移除「最近播放」，全部发现小卡支持独立开关、二维拖拽与单卡半宽左置留空。
        - **系统级流体云 / 灵动岛歌词**：在「设置 → 播放与搜索」新增「流体云与灵动岛歌词」开关，适配 ColorOS 15–17 流体云逐字/逐句歌词与双语翻译切换、HyperOS / 车机歌词、vivo 原子岛及 Flyme 状态栏歌词。
        - **歌词交互精修**：简化长按多选歌词液态玻璃操作条（复制/分享/关闭），优化手动浏览时间胶囊与歌词匹配源图标 Q 弹展开动效，对齐「专属歌单 / 推荐歌单」刷新按钮与横滑视差焦点动效。

        ### 问题修复
        - 修复 v1.0.39 更新后 QQ 音乐 VIP 曲目无法播放的问题（修正完整流与 30 秒试听同文件名误判、QQ/微信登录类型反转、多字段 UIN 校验及 Web VIP 回退）。
        - 修复 QQ 音乐后台连续播放偶发触发「后台播放启动受限」自动停止播放的问题。
        - 修复普通播放页切歌播放数秒后进入沉浸页，AI 舞台卡在「等待本曲音频」或未生效的问题，以及沉浸页播放中卡住无声、切下一首停在 0:00 无声的问题。
        - 修复音乐库「近期」及歌手列表中部分歌手头像缺失的问题。
        - 修复偶发账号按钮彩环消失、封面页单行逐字歌词偏暗与唱完跳亮、评论区与设置卡片异常阴影等问题。

        ### 实验性功能说明
        - **AI 混音增强 / AI 沉浸舞台 / 端侧中文 AI 逐字对齐**均默认保持关闭，需手动开启或导入模型资源，仅作实验体验，不覆盖音源自带的真实逐字歌词。
    """.trimIndent()
}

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
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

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
