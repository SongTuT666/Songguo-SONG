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
    const val VERSION_CODE = 46
    const val VERSION_NAME = "1.0.42"

    val MARKDOWN = """
        ### 新功能与体验优化
        - **全新原生液态玻璃桌面小组件体系**：新增三大桌面组件并统一精简命名——**「松果SONG」**（`2×2` 纯封面方卡、`4×1` 播放条、`4×2` 卡片）、**「时光藏馆」**（`4×2` 紧凑墙、`4×4` 五周聆听日历墙）与 **「发现音乐」**（`2×2` / `4×2` 多平台每日推荐、漫游刷歌与心动/猜喜直达）。零新增框架依赖，完整复刻 App 内 3D Soft Liquid 图标与三种玻璃/纯封面材质，支持单行实时歌词零跳动、长标题顺滑平推回正及 `4×2 ↔ 4×1` / `n×2 / n×1` 等比缩放（彻底阻断 `3×2` 与 `3×1` 异常比例）；全部组件均支持在设置页内选尺寸、1:1 实时预览并一键「添加到桌面」。
        - **Android 16+ / ColorOS 16+ 原生流体云实况胶囊**：免 Root 接入系统原生实况通知，新增 **定时关闭胶囊**（「松果SONG定时进行中」顶栏倒计时及 `+15 分钟` / `取消定时`）、**AI 模型下载与校验胶囊**、**应用更新下载与直装胶囊**，以及实验性 **独立歌词胶囊**（顶栏右翼防裁切短句 + 独立圆角封面双语歌词卡）。
        - **系统歌词协议增强与 SuperLyric 4.0**：接入开源 SuperLyric 4.0 整曲逐字歌词协议（无服务端静默零开销）；强化 ColorOS / HyperOS 歌词载荷清洗（词曲署名过滤、多声部 TTML 单轨去重、ELRC 单调与 UTF-16 代理对边界保护、译文去噪）。
        - **设置页子母层级与极简分级重构**：顶级设置保持 7 项一屏全览，新增 **「桌面与实况」** 独立大类并将冗长分类拆分为 6 个聚焦二级子页，配液态玻璃返回按钮与逐级返回；精简「桌面小组件」为三行清爽入口，将「流体云与系统歌词」重构为 **「系统歌词」**（本机主通道置顶，其余系统/车机/协议收归三级抽屉）与 **「实况胶囊」** 两大清晰分级。

        ### 问题修复
        - 修复 ColorOS 原生媒体卡歌词开关关闭后仍显示歌词的问题，切断 `android.media.metadata.LYRICS` 经由车机通道的泄漏并加入同曲中途即时清词机制，支持与上方独立歌词胶囊完全独立开关。
        - 修复桌面 `4×1` 播放条圆角过大、缺少上一首按键以及 `4×2` 缩放出现 `3×2` 或无法调成 `4×1` 的问题，现 `4×1` 采用均衡圆角与「上一首 · 播放/暂停 · 下一首」三键布局。
        - 修复独立歌词胶囊与定时胶囊视觉细节（顶栏右翼防半字裁切、进度珠点居中校准与文案统一）。

        ### 实验性功能说明
        - **独立歌词胶囊 / AI 混音增强 / AI 沉浸舞台 / 端侧中文 AI 逐字对齐**默认保持关闭，按需在设置中手动开启体验。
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
