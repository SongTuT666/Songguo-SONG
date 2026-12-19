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
    const val VERSION_CODE = 47
    const val VERSION_NAME = "1.0.43"

    val MARKDOWN = """
        ### 新功能与体验优化
        - **桌面小组件全面对齐系统圆角与时光藏馆高清重做**：全部 7 个桌面小组件接入系统原生圆角轮廓与矢量高光描边，彻底消除跨尺寸圆角不一致与双层边线；**时光藏馆**封面清晰度翻倍并按高清画布渲染，`4×2` 左侧调整为「日期 + 首数／时长」，`4×4` 顶栏精简为单行（左上今日日期、右上首数与分钟），所有日历格日期移至右下角。
        - **桌面小组件详情配置页重构**：采用 App 动态封面弥散背景与极简顶部标题，取消底部按钮改为 **轻点上方预览卡片直接添加到桌面**；下方合并为单一液态玻璃配置卡与全项单行精排——材质风格精简为 **「流光 / 清透 / 封面」**，卡片风格与发现平台换用 Soft Liquid 珍珠图标及清透液态玻璃透镜，新增 **0–100% 液态玻璃水滴透明度滑块**；左右滑切支持 3D 倾角与 Q 弹高度伸缩，`4×4` 藏馆按真实方卡比例呈现，并全面内联至主窗口统一开关动效与克制圆角预测返回，补齐 7 张高清液态玻璃系统弹窗预览图。
        - **打开应用自动播放**：在「设置 → 播放与搜索 → 播放行为与后台 → 启动与焦点」新增开关（默认关闭），仅冷启动或重新打开应用时安全续播上次歌曲，切回后台、无历史队列或手动暂停均不误播。
        - **封面高清原图一体预览与全入口「保存封面」**：歌单／专辑页长按封面改为同窗单实体一体连续起飞与原位落回，展示 **无圆角、原始比例的高清原图** 并居中提供单一液态玻璃「保存封面」按钮；歌曲列表更多菜单（歌单、专辑、歌手、日推、唱片架、音乐库、搜索与插件）与播放页更多菜单（完整／沉浸播放页）全面新增 **「保存封面」**，直拉高清原图保存至 `松果SONG/歌曲封面`；网易云「我喜欢的音乐」全链路改用首曲干净原图，去除服务端白色心拼图。
        - **播放条展开播放列表 Q 弹过渡重构**：升级为可中断、支持预测返回与真实回弹的弹簧动效，与全 App 账号卡／胶囊弹窗手感统一；全程保持 `27dp ↔ 26dp` 满宽圆角并消除中段巨型椭圆畸变与前景 1.56× 放大突跳，顶部呈现柔和 Q 弹回弹与轻柔缓冲落位。
        - **日推 3D 唱片架与界面细节精修**：日推 3D CD 唱片架提速首帧唤醒并改为整排自右侧错峰丝滑滑入；收紧歌单／歌手／专辑页顶栏更多卡片宽度消除右侧冗余留白；移除全部设置二级子页左上角返回按钮，精简「桌面小组件」与「聆听藏馆」冗余说明，并将「流体云实况权限」升级为可直达系统授权页的液态玻璃开关。

        ### 问题修复
        - 修复封面预览页保存封面时，顶部悬浮提示条错误折射底层高亮歌单墙的串色问题。
        - 修复退到后台较久后切回应用时，底栏账号头像按钮短暂跳闪平台图标的问题。
        - 修复进入「设置 → 外观与动效」时，`AI 舞台` 开关首帧先灰／关再跳绿的跳闪问题。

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
