package com.songguomusic.app.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.player.EqPreset
import com.songguomusic.app.player.PARAMETRIC_EQ_BAND_LABELS
import com.songguomusic.app.player.PARAMETRIC_EQ_MAX_DB
import com.songguomusic.app.player.PARAMETRIC_EQ_MIN_DB
import com.songguomusic.app.player.ParametricEqConfig
import com.songguomusic.app.ui.components.GlassSwitch as Switch
import com.songguomusic.app.ui.components.settingsDetailSurface
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Song-native Liquid Glass 10-Band Float32 Parametric Equalizer control card.
 * Features preset glass pills, smooth vertical interactive faders (31 Hz - 16 kHz),
 * automatic anti-clipping preamp headroom display, and instant zero-stutter audio updates.
 */
@Composable
internal fun ParametricEqSettingsCard(
    config: ParametricEqConfig,
    palette: ListeningCardPalette,
    enabled: Boolean,
    onConfigChange: (ParametricEqConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val mutedInk = MaterialTheme.colorScheme.onSurfaceVariant
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(24.dp)
    val gains = config.sanitizedGains

    Column(
        modifier = modifier
            .fillMaxWidth()
            .settingsDetailSurface(shape)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("settings_parametric_eq_card"),
    ) {
        val toggleInteraction = remember { MutableInteractionSource() }
        val toggleEq: (Boolean) -> Unit = { checked ->
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onConfigChange(config.copy(enabled = checked))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = config.enabled,
                    interactionSource = toggleInteraction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = toggleEq,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "10 段参量均衡器 (PEQ)",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = ink,
                )
                Spacer(Modifier.height(2.dp))
                val summary = if (!config.enabled) {
                    "全程 Float32 运算 · 自动防削波前置增益"
                } else {
                    val preamp = config.autoPreampDb
                    val preampText = if (preamp < -0.05f) " · 前置 %.1f dB".format(preamp) else " · 0 dB 直通"
                    "当前：${config.preset.label}$preampText"
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedInk,
                )
            }
            Switch(
                checked = config.enabled,
                enabled = enabled,
                visuallyEnabled = enabled,
                onCheckedChange = null,
                interactionSource = toggleInteraction,
                settingsStyle = true,
                onDragToggle = toggleEq,
                modifier = Modifier.testTag("settings_parametric_eq_switch"),
            )
        }

        AnimatedVisibility(
            visible = config.enabled,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = ink.copy(alpha = 0.08f))
                Spacer(Modifier.height(10.dp))

                // Preset pills + Reset action
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (preset in EqPreset.entries) {
                            if (preset == EqPreset.CUSTOM && config.preset != EqPreset.CUSTOM) continue
                            val selected = config.preset == preset
                            Box(
                                modifier = Modifier
                                    .height(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) palette.accent.copy(alpha = 0.28f)
                                        else ink.copy(alpha = 0.07f),
                                    )
                                    .border(
                                        width = 0.85.dp,
                                        color = if (selected) palette.accent.copy(alpha = 0.58f) else ink.copy(alpha = 0.12f),
                                        shape = CircleShape,
                                    )
                                    .clickable(enabled = enabled) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onConfigChange(
                                            config.copy(
                                                enabled = true,
                                                preset = preset,
                                                bandGainsDb = preset.defaultGainsDb,
                                            ),
                                        )
                                    }
                                    .padding(horizontal = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = preset.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) ink else mutedInk,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    if (config.hasNonZeroGain) {
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(CircleShape)
                                .background(ink.copy(alpha = 0.08f))
                                .border(0.85.dp, ink.copy(alpha = 0.14f), CircleShape)
                                .clickable(enabled = enabled) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onConfigChange(
                                        config.copy(
                                            preset = EqPreset.FLAT,
                                            bandGainsDb = EqPreset.FLAT.defaultGainsDb,
                                        ),
                                    )
                                }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("归零", fontSize = 11.5.sp, color = mutedInk, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // 10-Band Vertical Interactive Faders
                Row(
                    modifier = Modifier.fillMaxWidth().height(166.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (band in gains.indices) {
                        EqVerticalBandFader(
                            label = PARAMETRIC_EQ_BAND_LABELS[band],
                            gainDb = gains[band],
                            accent = palette.accent,
                            ink = ink,
                            mutedInk = mutedInk,
                            enabled = enabled,
                            onGainChanged = { newDb ->
                                val updated = gains.toMutableList()
                                updated[band] = newDb
                                onConfigChange(
                                    config.copy(
                                        enabled = true,
                                        preset = EqPreset.CUSTOM,
                                        bandGainsDb = updated,
                                    ),
                                )
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EqVerticalBandFader(
    label: String,
    gainDb: Float,
    accent: Color,
    ink: Color,
    mutedInk: Color,
    enabled: Boolean,
    onGainChanged: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestOnGainChanged by rememberUpdatedState(onGainChanged)
    val haptics = LocalHapticFeedback.current
    val formattedGain = when {
        abs(gainDb) < 0.05f -> "0"
        gainDb > 0f -> "+${if (gainDb % 1f == 0f) gainDb.roundToInt().toString() else "%.1f".format(gainDb)}"
        else -> if (gainDb % 1f == 0f) gainDb.roundToInt().toString() else "%.1f".format(gainDb)
    }

    Column(
        modifier = modifier.semantics { contentDescription = "${label}Hz 频段 ${formattedGain}dB" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = formattedGain,
            fontSize = 9.sp,
            lineHeight = 11.sp,
            color = if (abs(gainDb) >= 0.1f) ink else mutedInk.copy(alpha = 0.65f),
            fontWeight = if (abs(gainDb) >= 0.1f) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .width(26.dp)
                .weight(1f)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var lastSnapped = Int.MIN_VALUE
                        fun updateFromY(y: Float) {
                            val pad = 8.dp.toPx()
                            val usable = (size.height - 2f * pad).coerceAtLeast(1f)
                            val fraction = (1f - (y - pad) / usable).coerceIn(0f, 1f)
                            val rawDb = PARAMETRIC_EQ_MIN_DB + fraction * (PARAMETRIC_EQ_MAX_DB - PARAMETRIC_EQ_MIN_DB)
                            // Snap to 0.5 dB steps with a gentle magnetic detent at 0 dB
                            val snappedHalf = (rawDb * 2f).roundToInt()
                            val finalDb = if (abs(snappedHalf) <= 0) 0f else snappedHalf / 2f
                            if (snappedHalf != lastSnapped) {
                                if (snappedHalf == 0 && lastSnapped != Int.MIN_VALUE) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastSnapped = snappedHalf
                                latestOnGainChanged(finalDb.coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB))
                            }
                        }
                        updateFromY(down.position.y)
                        drag(down.id) { change ->
                            change.consume()
                            updateFromY(change.position.y)
                        }
                    }
                },
        ) {
            val pad = 8.dp.toPx()
            val trackTop = pad
            val trackBottom = (size.height - pad).coerceAtLeast(trackTop + 1f)
            val trackHeight = trackBottom - trackTop
            val cx = size.width / 2f
            val centerY = trackTop + trackHeight / 2f
            val trackW = 3.5.dp.toPx()

            // Background rail
            drawRoundRect(
                color = ink.copy(alpha = 0.14f),
                topLeft = Offset(cx - trackW / 2f, trackTop),
                size = Size(trackW, trackHeight),
                cornerRadius = CornerRadius(trackW / 2f),
            )
            // Center 0 dB reference tick
            drawLine(
                color = ink.copy(alpha = 0.28f),
                start = Offset(cx - 5.dp.toPx(), centerY),
                end = Offset(cx + 5.dp.toPx(), centerY),
                strokeWidth = 0.8.dp.toPx(),
            )
            // Active fill from 0 dB to current thumb
            val norm = ((gainDb - PARAMETRIC_EQ_MIN_DB) / (PARAMETRIC_EQ_MAX_DB - PARAMETRIC_EQ_MIN_DB)).coerceIn(0f, 1f)
            val thumbY = trackBottom - norm * trackHeight
            val fillTop = minOf(centerY, thumbY)
            val fillBottom = maxOf(centerY, thumbY)
            if (fillBottom - fillTop > 1f) {
                drawRoundRect(
                    color = accent.copy(alpha = 0.90f),
                    topLeft = Offset(cx - trackW / 2f, fillTop),
                    size = Size(trackW, fillBottom - fillTop),
                    cornerRadius = CornerRadius(trackW / 2f),
                )
            }
            // Glass pearl thumb
            val thumbR = 6.dp.toPx()
            drawCircle(
                color = if (abs(gainDb) >= 0.1f) accent else ink.copy(alpha = 0.72f),
                radius = thumbR,
                center = Offset(cx, thumbY),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.82f),
                radius = thumbR * 0.48f,
                center = Offset(cx, thumbY),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            fontSize = 9.5.sp,
            lineHeight = 11.sp,
            color = mutedInk,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}
