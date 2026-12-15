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
    const val VERSION_CODE = 43
    const val VERSION_NAME = "1.0.39"

    val MARKDOWN = """
        ### 实验性功能（需手动开启）
        - **AI 混音增强（实验性）**：默认关闭，需在「设置 → 播放与搜索 → 音频与过渡」切换为「智能」后手动开启并下载或导入四声部模型（新增轻量 SCNet 模型、独立分轨进程、DJ EQ 频段交接、双切点编排、异采样率支持、闲时预热与缓存清理）。当前混音效果还不太理想，且会明显占用手机性能、内存与电量，仅供体验；默认过渡仍保持「交叉」。
        - **AI 沉浸舞台（实验性）**：默认关闭，可在「设置 → 外观与动效」或「沉浸舞台调参」中手动开启，提供 AI 声部驱动、段落编排与舞台/粒子/律动/歌词调参。

        ### 新功能
        - **主页网易云「私人漫游」与「心动模式」**：新增双卡同行入口，支持高清晰真实封面、点击留在主页直接起播/暂停与动态音波状态图标；私人漫游接近队列末尾自动无限续载下一批曲目。
        - **主页「推荐歌单」与独立推荐歌单页**：原最近播放卡升级为推荐歌单横向轮播，点击进入独立推荐歌单页，支持上方横滑切歌单、随曲目自适应长度的液态玻璃歌曲卡、下拉刷新联动右上角刷新图标、合并红心/多选液态玻璃胶囊及平滑封面取色背景过渡。
        - **网易云与酷狗歌单搜索**：搜索页新增「歌单」分类与公开歌单详情，支持浏览、播放、收藏与加入歌单。
        - **沉浸体验与系统能力增强**：新增沉浸页切歌平滑背景过渡、混音双路独立歌词与配色、自动跳过无法播放歌曲开关扩展，以及更新后首次启动更新说明弹窗。

        ### 问题修复
        - 修复每日推荐 CD 唱片架「播放这首」未切换为「播放中」状态与动效，以及上滑未松手提前露出右上角唱片按钮和背景/按钮黑闪问题。
        - 修复聆听墙每日封面未优先选取当日播放次数最多歌曲的问题。
        - 修复搜索卡片弹出时账号彩环消失、评论区一/二级玻璃卡片在浅白背景下辨识度偏低，以及 AI 混音资源行显示冗余模型名称的问题。
        - 修复混音交接期间沉浸页卡顿、部分场景混音声音跳变、网易云歌单/搜索异常、点新歌进沉浸页首帧白粒子闪烁、主页顶部下拉闪烁及 QQ 音乐后台连播中断等问题。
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
