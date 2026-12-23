package com.songguomusic.app.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.trackSurfaceSource

/** Presentation groups only: opening a category never writes a setting. */
internal enum class SettingsCategory(
    val title: String,
    val description: String,
    val sectionKeys: Set<String>,
) {
    PLAYBACK(
        title = "播放与搜索",
        description = "音频过渡、解码、缓存、换源与搜索",
        sectionKeys = setOf(
            "audio-fade", "audio-crossfade-duration", "ai-stems", "fusion-cache-limit", "fusion-cache-clear",
            "audio-decoder", "high-precision-float", "usb-bit-perfect", "pure-spatial-bypass",
            "device-acoustic-profile", "bluetooth-codec-status",
            "loudness-normalization", "parametric-eq", "auto-adapt-quality", "lyric-alignment-model",
            "auto-play-on-launch", "resume-after-interruption", "concurrent-playback", "background-playback",
            "neighbor-prefetch", "smart-source-fallback", "smart-source-fallback-trial",
            "auto-skip-unavailable-songs",
            "audio-cache-enabled", "audio-cache-wifi-only", "audio-cache-limit", "audio-cache-storage",
            "logged-in-sources", "private-playback",
        ),
    ),
    APPEARANCE(
        title = "外观与动效",
        description = "应用图标、背景配色、帧率与 AI 舞台",
        sectionKeys = setOf("app-icon", "daily-shelf-style", "home-background", "font-color", "refresh-rate", "animation-speed", "ai-stage"),
    ),
    SYSTEM_LIVE(
        title = "桌面与实况",
        description = "小组件、桌面歌词与流体云",
        sectionKeys = setOf(
            "desktop-widgets",
            "desktop-lyrics", "system-live-lyrics", "fluid-live-updates", "super-lyric-protocol",
        ),
    ),
    LISTENING(
        title = "聆听藏馆",
        description = "记录规则与统计音源",
        sectionKeys = setOf("listening-record", "archive-short-previews", "listening-calendar-sources"),
    ),
    PLUGINS(
        title = "插件管理",
        description = "插件与音源账号",
        sectionKeys = setOf("music-plugins"),
    ),
    BACKUP(
        title = "备份与恢复",
        description = "本地数据备份与恢复",
        sectionKeys = setOf("data-backup"),
    ),
    UPDATES(
        title = "软件更新",
        description = "版本更新、备用下载与使用声明",
        sectionKeys = setOf("version-update", "backup-downloads", "app-statement"),
    );

    val returnKey: String get() = "settings-category:$name"
    val testTag: String get() = "settings_group_$name"

    companion object {
        fun forSection(key: String): SettingsCategory? = entries.firstOrNull { key in it.sectionKeys }
    }
}

/** Focused child subpages inside heavier categories so every settings screen stays short and scannable. */
internal enum class SettingsSubpage(
    val parent: SettingsCategory,
    val title: String,
    val description: String,
    val glyph: SoftLiquidGlyph?,
) {
    PLAYBACK_AUDIO(
        parent = SettingsCategory.PLAYBACK,
        title = "音频过渡与解码",
        description = "过渡、高精直通、均衡器、解码与逐字模型",
        glyph = SoftLiquidGlyph.PLAYBACK_SEARCH,
    ),
    PLAYBACK_BEHAVIOR(
        parent = SettingsCategory.PLAYBACK,
        title = "播放行为与换源",
        description = "打开自动播放、智能跨源换源、打断续播与预加载",
        glyph = SoftLiquidGlyph.QUEUE,
    ),
    PLAYBACK_CACHE(
        parent = SettingsCategory.PLAYBACK,
        title = "边听边存与缓存管理",
        description = "离线音频、智能混音缓存上限、已缓存歌曲与存储清理",
        glyph = SoftLiquidGlyph.LIBRARY,
    ),
    APPEARANCE_VISUAL(
        parent = SettingsCategory.APPEARANCE,
        title = "主页背景与字体配色",
        description = "自定义壁纸裁剪模糊与全局字体取色",
        glyph = null,
    ),
    SYSTEM_DESKTOP_WIDGETS(
        parent = SettingsCategory.SYSTEM_LIVE,
        title = "桌面小组件",
        description = "松果SONG、时光藏馆与发现音乐",
        glyph = SoftLiquidGlyph.HOME,
    ),
    SYSTEM_FLUID_CLOUD(
        parent = SettingsCategory.SYSTEM_LIVE,
        title = "桌面歌词与流体云",
        description = "桌面悬浮歌词、系统歌词与实况胶囊",
        glyph = SoftLiquidGlyph.IMMERSIVE,
    ),
    UPDATES_STATEMENT(
        parent = SettingsCategory.UPDATES,
        title = "使用声明与引导",
        description = "免责说明、开源致谢与新手引导重置",
        glyph = SoftLiquidGlyph.STATEMENT,
    );

    val testTag: String get() = "settings_subpage_$name"
}

/** The caller supplies the single parent glass surface; rows add no glass layers. */
@Composable
internal fun SettingsCategoryMenu(
    onRowPositioned: (SettingsCategory, Rect) -> Unit = { _, _ -> },
    onSelect: (SettingsCategory) -> Unit,
) {
    val surfaceSource = LocalSurfaceSource.current
    Column(Modifier.fillMaxWidth()) {
        SettingsCategory.entries.forEach { category ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp)
                    .onGloballyPositioned { onRowPositioned(category, it.boundsInWindow(clipBounds = false)) }
                    .surfaceReturnTarget(category.returnKey, cornerRadius = 22.dp)
                    .trackSurfaceSource(cornerRadius = 22.dp)
                    .testTag(category.testTag)
                    .clickable(role = Role.Button) {
                        // Accessibility activation has no pointer DOWN; use the actual live row too.
                        surfaceSource.returnAnchor(category.returnKey)?.let { anchor ->
                            surfaceSource.recordAnchor(anchor) {
                                surfaceSource.returnAnchor(category.returnKey)
                            }
                        }
                        onSelect(category)
                    }
                    .padding(horizontal = 18.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SoftLiquidIcon(
                    tint = MaterialTheme.colorScheme.onSurface,
                    glyph = when (category) {
                        SettingsCategory.APPEARANCE -> SoftLiquidGlyph.APPEARANCE
                        SettingsCategory.PLAYBACK -> SoftLiquidGlyph.PLAYBACK_SEARCH
                        SettingsCategory.SYSTEM_LIVE -> SoftLiquidGlyph.IMMERSIVE
                        SettingsCategory.PLUGINS -> SoftLiquidGlyph.LIBRARY
                        SettingsCategory.LISTENING -> SoftLiquidGlyph.LISTENING_ARCHIVE
                        SettingsCategory.BACKUP -> SoftLiquidGlyph.BACKUP_RESTORE
                        SettingsCategory.UPDATES -> SoftLiquidGlyph.UPDATE_DOWNLOAD
                    },
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(category.title, style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold)
                    Text(category.description, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f),
                )
            }
        }
    }
}

/** Crisp glass navigation card used inside a parent category to enter a focused child subpage. */
@Composable
internal fun SettingsSubpageEntryRow(
    subpage: SettingsSubpage,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 66.dp)
            .testTag(subpage.testTag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        subpage.glyph?.let { glyph ->
            SoftLiquidIcon(
                tint = MaterialTheme.colorScheme.onSurface,
                glyph = glyph,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(13.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = subpage.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = subpage.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f),
        )
    }
}
