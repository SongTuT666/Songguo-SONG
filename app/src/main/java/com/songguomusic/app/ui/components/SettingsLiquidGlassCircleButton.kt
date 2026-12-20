package com.songguomusic.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.visibleSurfaceAnchor
import com.songguomusic.app.update.UpdateLiquidGlassButtonBackdrop

/**
 * Shared 48dp hit-target / 44dp optical circular Liquid Glass button used across Settings & Update rows.
 * Uses raw [UpdateLiquidGlassButtonBackdrop] without extra FBO wrappers, with optional surface-anchor
 * registration and atomic concealment lease for GPU SDF fluid card transitions.
 */
@Composable
internal fun SettingsLiquidGlassCircleButton(
    ink: Color,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    clickableEnabled: Boolean = enabled,
    stateDescription: String? = null,
    anchorSourceKey: String? = null,
    useAtomicVisualConcealment: Boolean = false,
    pressDampingRatio: Float = 0.58f,
    content: @Composable BoxScope.() -> Unit,
) {
    val motion = LocalSongMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val indication = rememberGlassIconIndication(GlassPressKind.Icon)
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.90f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = pressDampingRatio, stiffness = 700f),
        label = "settingsGlassCircleScale",
    )

    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val visual = if (anchorSourceKey != null && useAtomicVisualConcealment) {
        rememberSurfaceVisual(recordOnDemand = true)
    } else null
    if (anchorSourceKey != null) {
        val surfaceSource = LocalSurfaceSource.current
        val density = LocalDensity.current
        val anchorToken = remember { Any() }
        val radiusPx = with(density) { 22.dp.toPx() }
        DisposableEffect(surfaceSource, anchorSourceKey, visual, radiusPx) {
            surfaceSource.registerAnchorTarget(anchorToken, anchorSourceKey) {
                val base = coordinates[0]?.visibleSurfaceAnchor(radiusPx) ?: return@registerAnchorTarget null
                if (visual != null) base.copy(visual = visual, embeddedIcon = false) else base
            }
            onDispose { surfaceSource.unregisterReturnTarget(anchorToken) }
        }
    }

    Box(
        modifier = modifier
            .size(48.dp)
            .semantics {
                this.contentDescription = contentDescription
                if (stateDescription != null) this.stateDescription = stateDescription
            }
            .testTag(testTag)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = clickableEnabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .then(
                    if (anchorSourceKey != null) Modifier.onGloballyPositioned { coordinates[0] = it }
                    else Modifier,
                )
                .then(
                    if (visual != null) {
                        Modifier.drawWithContent {
                            drawContent()
                            if (!visual.replaced()) visual.markVisibleDraw()
                        }
                    } else Modifier,
                )
                .graphicsLayer {
                    if (visual != null) alpha = if (visual.replaced()) 0f else 1f
                    scaleX = scale
                    scaleY = scale
                },
            contentAlignment = Alignment.Center,
        ) {
            UpdateLiquidGlassButtonBackdrop(
                shape = CircleShape,
                ink = ink,
                modifier = Modifier.matchParentSize(),
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(CircleShape)
                    .indication(interactionSource, indication),
                contentAlignment = Alignment.Center,
                content = content,
            )
        }
    }
}
