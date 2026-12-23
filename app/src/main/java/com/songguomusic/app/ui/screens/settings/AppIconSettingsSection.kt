package com.songguomusic.app.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.util.AppIconManager
import com.songguomusic.app.util.AppIconSwitchResult
import com.songguomusic.app.util.AppLauncherIcon

/**
 * Inline Liquid Glass App Icon selector inside 设置 -> 外观与动效.
 * Renders each adaptive launcher icon with the exact 72/108 desktop safe-zone crop,
 * syncs the Local Music account card avatar immediately, and commits the desktop alias
 * seamlessly in MainActivity.onStop without interrupting active playback.
 */
@Composable
internal fun AppIconSettingsSection(
    palette: ListeningCardPalette,
    enabled: Boolean,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ink = MaterialTheme.colorScheme.onSurface
    val mutedInk = ink.copy(alpha = 0.62f)

    val activeIcon by remember(context) { AppIconManager.observeSelectedIcon(context) }.collectAsState()
    var switching by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AppIconManager.syncFromSystem(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_app_icon_section")
            .padding(top = 14.dp, bottom = 14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "应用图标",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = ink,
            )
            Text(
                text = activeIcon.title,
                modifier = Modifier.testTag("settings_app_icon_current"),
                style = MaterialTheme.typography.bodyMedium,
                color = mutedInk,
                maxLines = 1,
            )
        }
        Text(
            text = "切换后自动重启应用生效，并同步更新本地头像与通知图标",
            modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 14.dp),
            style = MaterialTheme.typography.bodySmall,
            color = ink.copy(alpha = 0.54f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            for (icon in AppLauncherIcon.entries) {
                val isSelected = icon == activeIcon
                AppIconChoiceTile(
                    icon = icon,
                    isSelected = isSelected,
                    accentColor = palette.accent,
                    ink = ink,
                    enabled = enabled && !switching,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (!enabled || switching) return@AppIconChoiceTile
                        if (icon == activeIcon) return@AppIconChoiceTile
                        switching = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        when (AppIconManager.switchIconAndRestart(context, icon)) {
                            AppIconSwitchResult.SWITCHED -> Unit
                            AppIconSwitchResult.ALREADY_ACTIVE -> {
                                switching = false
                            }
                            AppIconSwitchResult.FAILED -> {
                                switching = false
                                AppNoticeCenter.post("切换图标失败，请稍后重试", failure = true)
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun AppIconChoiceTile(
    icon: AppLauncherIcon,
    isSelected: Boolean,
    accentColor: Color,
    ink: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val motion = LocalSongMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val preview = remember(icon) { AppIconManager.cachedAdaptivePreview(context, icon.mipmapRes, sizePx = 192) }

    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.92f
            isSelected -> 1.03f
            else -> 0.97f
        },
        animationSpec = motion.spatialSpring(dampingRatio = 0.72f, stiffness = 560f),
        label = "appIconTileScale",
    )
    val ringColor by animateColorAsState(
        targetValue = if (isSelected) ink.copy(alpha = 0.88f) else Color.Transparent,
        animationSpec = motion.optical(180),
        label = "appIconRingColor",
    )
    val titleColor by animateColorAsState(
        targetValue = if (isSelected) ink else ink.copy(alpha = 0.68f),
        animationSpec = motion.optical(160),
        label = "appIconLabelColor",
    )

    val outerShape = RoundedCornerShape(19.dp)
    val iconShape = RoundedCornerShape(15.dp)

    Column(
        modifier = modifier
            .testTag("settings_app_icon_${icon.id}")
            .semantics {
                selected = isSelected
                stateDescription = if (isSelected) "当前使用" else "未选中"
            }
            .clickable(
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .size(66.dp)
                .border(width = 1.8.dp, color = ringColor, shape = outerShape)
                .padding(3.5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .shadow(
                        elevation = if (isSelected) 7.dp else 2.dp,
                        shape = iconShape,
                        ambientColor = Color.Black.copy(alpha = 0.24f),
                        spotColor = Color.Black.copy(alpha = 0.30f),
                    )
                    .clip(iconShape)
                    .border(
                        width = 0.6.dp,
                        color = ink.copy(alpha = 0.14f),
                        shape = iconShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = icon.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(Modifier.fillMaxSize().background(accentColor.copy(alpha = 0.18f)))
                }
            }

            if (isSelected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(19.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1A1D22))
                        .border(1.4.dp, Color(0xFFFAF8F4), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color(0xFFFAF8F4),
                        modifier = Modifier.size(11.5.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(7.dp))
        Text(
            text = icon.title,
            fontSize = 11.5.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
