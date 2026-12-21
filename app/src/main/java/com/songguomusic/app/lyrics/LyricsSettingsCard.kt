package com.songguomusic.app.lyrics

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.lyrics.alignment.AlignmentResources
import com.songguomusic.app.player.DesktopLyricsPermissions
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.LyricMatchCandidate
import com.songguomusic.app.ui.components.MusicSourceMark
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.data.prefs.LYRICS_OFFSET_LIMIT_MS
import com.songguomusic.app.data.prefs.MAX_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.data.prefs.MIN_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.ui.components.AccountCardFusion
import com.songguomusic.app.ui.components.ButtonGlassExpansion
import com.songguomusic.app.ui.components.ButtonGlassExpansionProfile
import com.songguomusic.app.ui.components.ButtonGlassPose
import com.songguomusic.app.ui.components.FluidAnchorGlassCardState
import com.songguomusic.app.ui.components.FluidAnchorGlassOverlayHost
import com.songguomusic.app.ui.components.GlassDialogSiblingOverlay
import com.songguomusic.app.ui.components.GlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.GlassSwitch
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalGlassReveal
import com.songguomusic.app.ui.components.LocalModalSheetBackWindow
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.ModalSheetBackInterceptor
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.ProvideFloatingGlassBackdrop
import com.songguomusic.app.ui.components.SettingsCardPlacement
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SoftLiquidSettingsIcon
import com.songguomusic.app.ui.components.SourceSurfaceReopenTarget
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.connectedDisc
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.sharedTravelContentBlur
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SourceReturnHandoff
import com.songguomusic.app.ui.motion.SourceReturnReceipt
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.cardBackPreviewProgress
import com.songguomusic.app.ui.motion.motionFrameRate
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.motion.rememberFloatingButtonCardBackdrop
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private const val LyricsSettingsSource = "lyrics_settings_button"
private const val LyricsSettingsBody = "lyrics_settings_card"
private const val LyricsSettingsReturn = "lyrics_settings_reopen"
private const val LyricsSettingsCardCornerDp = 28f
private const val LyricsSettingsElevationDp = 12f

internal data class LyricsSettingsFluidPose(
    val glassPose: ButtonGlassPose,
    val overshootScaleX: Float,
    val overshootScaleY: Float,
    val contentScale: Float,
    val contentBlur: Float,
    val glyphAlpha: Float,
    val glyphScale: Float,
    val glyphRotationDeg: Float,
    val glyphBlur: Float,
    val glyphCenter: Offset,
)

/**
 * Pure continuous source-anchored liquid morph between the lyrics header gear button and its glass
 * settings card. Combines coupled Q-弹 springs `(morphX, morphY)` with corner-anchored pouring
 * geometry and a live GPU SDF smooth-union liquid neck ([AccountCardFusion]) so the card pours
 * directly out of and streams back into the gear button as one continuous liquid surface:
 * - At rest (`morphX = morphY = 0`): `bounds == source`, `shellAlpha == 0`, `glyphAlpha == 1`,
 *   `glyphScale == 1`, `glyphRotationDeg == 0`, `glyphBlur == 0`, `glyphCenter == source.center`.
 * - Mid-flight: the glass stays 100% solid down into a circular pearl tightly hugging the gear
 *   icon (`optical <= 0.12`), connected by a smooth-union SDF neck while the gear icon glides and
 *   softly dissolves into / crystallizes out of the same liquid volume.
 */
internal fun computeLyricsSettingsFluidPose(
    source: Rect,
    target: Rect,
    morphX: Float,
    morphY: Float,
    velocityX: Float,
    velocityY: Float,
    closing: Boolean,
    previewExit: Float,
    density: Float,
): LyricsSettingsFluidPose {
    val preview = previewExit.coerceIn(0f, 1f)
    val previewFactor = 1f - 0.26f * preview
    val gx = (morphX * previewFactor).coerceAtLeast(0f)
    val gy = (morphY * previewFactor).coerceAtLeast(0f)
    val clampedX = gx.coerceAtMost(1f)
    val clampedY = gy.coerceAtMost(1f)
    val optical = ((clampedX + clampedY) * 0.5f).coerceIn(0f, 1f)
    val velocity = (velocityX + velocityY) * 0.5f

    // Non-linear pouring growth keeps the liquid compact around the gear button early in travel
    // while preserving symmetric Q-弹 breathing during spring overshoot (> 1f).
    val sizeTx = clampedX.pow(1.18f)
    val sizeTy = clampedY.pow(1.24f)
    val baseWidth = (source.width + (target.width - source.width) * sizeTx).coerceAtLeast(source.width)
    val baseHeight = (source.height + (target.height - source.height) * sizeTy).coerceAtLeast(source.height)
    val attachedRight = source.center.x >= target.center.x
    val opensUp = source.center.y >= target.center.y
    val edgeX = if (attachedRight) {
        source.right + (target.right - source.right) * clampedX
    } else {
        source.left + (target.left - source.left) * clampedX
    }
    val edgeY = if (opensUp) {
        source.bottom + (target.bottom - source.bottom) * clampedY
    } else {
        source.top + (target.top - source.top) * clampedY
    }
    val baseLeft = if (attachedRight) edgeX - baseWidth else edgeX
    val baseTop = if (opensUp) edgeY - baseHeight else edgeY
    // Keep bounds strictly within targetBounds so the carrier layer never clips rounded corners;
    // apply spring overshoot (> 1f) cleanly via outer unclipped scaleX/scaleY breathing.
    val bounds = Rect(
        left = baseLeft,
        top = baseTop,
        right = baseLeft + baseWidth,
        bottom = baseTop + baseHeight,
    )
    val overshootScaleX = 1f + (gx - 1f).coerceAtLeast(0f).coerceAtMost(0.05f) * 0.85f
    val overshootScaleY = 1f + (gy - 1f).coerceAtLeast(0f).coerceAtMost(0.05f) * 0.85f

    val capsuleRadius = minOf(bounds.width, bounds.height) * 0.5f
    val dstRadius = (LyricsSettingsCardCornerDp * density).coerceAtMost(target.size.minDimension * 0.5f)
    val cornerRadiusPx = (capsuleRadius + (dstRadius - capsuleRadius) * referenceCardSmoothPhase(optical, 0.14f, 0.80f))
        .coerceIn(0f, capsuleRadius)

    // Real GPU SDF liquid bridge tying the gear-icon pearl continuously into the pouring card.
    val sourceRadius = source.size.minDimension * 0.5f
    val lobePresence = 1f - referenceCardSmoothPhase(optical, 0.52f, 0.84f)
    val discRadius = (sourceRadius * (0.28f + 0.72f * lobePresence) * lobePresence).coerceAtLeast(0f)
    val neckEnvelope = referenceCardSmoothPhase(optical, 0.03f, 0.20f) *
        (1f - referenceCardSmoothPhase(optical, 0.56f, 0.84f))
    val smoothness = source.width * 0.78f * neckEnvelope
    val shoulderAnchor = Offset(
        x = (if (attachedRight) bounds.right - cornerRadiusPx else bounds.left + cornerRadiusPx)
            .coerceIn(bounds.left, bounds.right),
        y = (if (opensUp) bounds.bottom - cornerRadiusPx else bounds.top + cornerRadiusPx)
            .coerceIn(bounds.top, bounds.bottom),
    )
    val discDrift = 0.28f * referenceCardSmoothPhase(optical, 0.05f, 0.65f)
    val desiredDisc = Offset(
        x = source.center.x + (shoulderAnchor.x - source.center.x) * discDrift,
        y = source.center.y + (shoulderAnchor.y - source.center.y) * discDrift,
    )
    val joinedDisc = if (discRadius > 0.5f) {
        connectedDisc(bounds, cornerRadiusPx, desiredDisc, discRadius, outsideFraction = 0.72f)
    } else {
        source.center
    }
    val fusion = if (discRadius > 0.5f && smoothness > 0.5f) {
        AccountCardFusion(
            body = bounds,
            cornerRadius = cornerRadiusPx,
            sourceCenter = joinedDisc,
            sourceRadius = discRadius,
            smoothness = smoothness,
        )
    } else {
        null
    }

    // Glass stays 100% solid all the way down into the compact circular pearl hugging the gear icon.
    val shellAlpha = if (closing) {
        referenceCardSmoothPhase(optical, 0.015f, 0.12f)
    } else {
        referenceCardSmoothPhase(optical, 0.01f, 0.10f)
    }
    val elevationPx = LyricsSettingsElevationDp * density * referenceCardSmoothPhase(optical, 0.06f, 0.62f)

    val contentAlpha = if (closing) {
        referenceCardSmoothPhase(optical, 0.28f, 0.76f)
    } else {
        referenceCardSmoothPhase(optical, 0.16f, 0.56f)
    }
    val contentScale = minOf(
        bounds.width / target.width.coerceAtLeast(1f),
        bounds.height / target.height.coerceAtLeast(1f),
    ).coerceIn(0.01f, 1.03f)
    val contentBlur = (1f - referenceCardSmoothPhase(optical, 0.26f, 0.78f)).coerceIn(0f, 1f)

    // Gear icon rides inside the connected liquid pearl, softening into frosted light as it flows.
    val glyphPhase = referenceCardSmoothPhase(optical, 0f, 0.36f)
    val glyphAlpha = if (closing) {
        1f - referenceCardSmoothPhase(optical, 0.04f, 0.38f)
    } else {
        1f - referenceCardSmoothPhase(optical, 0.03f, 0.30f)
    }
    val glyphScale = 1f - 0.22f * glyphPhase
    val glyphRotationDeg = 42f * glyphPhase
    val glyphBlur = referenceCardSmoothPhase(optical, 0.04f, 0.34f)
    val glyphCenter = Offset(
        x = source.center.x + (joinedDisc.x - source.center.x) * glyphPhase,
        y = source.center.y + (joinedDisc.y - source.center.y) * glyphPhase,
    )

    val glassPose = ButtonGlassPose(
        bounds = bounds,
        cornerRadiusPx = cornerRadiusPx,
        elevationPx = elevationPx,
        opticalProgress = optical,
        opticalVelocity = velocity,
        shellAlpha = shellAlpha,
        contentAlpha = contentAlpha,
        accountFusion = fusion,
    )
    return LyricsSettingsFluidPose(
        glassPose = glassPose,
        overshootScaleX = overshootScaleX,
        overshootScaleY = overshootScaleY,
        contentScale = contentScale,
        contentBlur = contentBlur,
        glyphAlpha = glyphAlpha,
        glyphScale = glyphScale,
        glyphRotationDeg = glyphRotationDeg,
        glyphBlur = glyphBlur,
        glyphCenter = glyphCenter,
    )
}

@Stable
internal class LyricMatchControls(
    val songKey: String = "",
    val modeLabel: String,
    val activeSource: MusicSource? = null,
    val onSearch: suspend (String?) -> List<LyricMatchCandidate>,
    val onSelect: (String, LyricMatchCandidate?) -> Unit,
    val onImportLyrics: (suspend (rawText: String, fileName: String?) -> String?)? = null,
    val onBuildExportTtml: (() -> Pair<String, String>?)? = null,
    val onBuildExportLrc: (() -> Pair<String, String>?)? = null,
)

@Stable
internal class DesktopLyricsQuickControls(
    val enabled: Boolean,
    val locked: Boolean,
    val onToggleEnabled: (Boolean) -> Unit,
    val onUnlock: () -> Unit,
    val onPermissionRechecked: () -> Unit,
)

@Composable
internal fun LyricsSettingsAction(
    enabled: Boolean,
    showTranslation: Boolean,
    offsetMs: Long,
    fontSizeSp: Float,
    glassColor: Color,
    onShowTranslationChange: (Boolean) -> Unit,
    timing: PlayerTimingControls,
    pronunciation: PronunciationControls,
    onFontSizeChange: (Float) -> Unit,
    slotSize: Dp,
    matchControls: LyricMatchControls? = null,
    desktopLyricsControls: DesktopLyricsQuickControls? = null,
) {
    val title = stringResource(R.string.lyrics_settings)
    val context = LocalContext.current.applicationContext
    val resources = remember(context) { AlignmentResources.get(context) }
    var pickerFailed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { resources.importDocument(it) }
    }
    val importModel = {
        pickerFailed = false
        try {
            picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                type = "*/*"
            })
        } catch (_: android.content.ActivityNotFoundException) {
            pickerFailed = true
        }
    }
    val surfaceSource = LocalSurfaceSource.current
    val anchor = { surfaceSource.returnAnchor(LyricsSettingsSource) }
    val hostCandidate = if (Build.VERSION.SDK_INT >= 33) rememberGlassDialogSiblingOverlayHost() else null
    val host = remember(hostCandidate) { hostCandidate?.takeIf { it.canAttach() } }
    val card = remember { FluidAnchorGlassCardState(Unit) }
    var fallbackOpen by remember { mutableStateOf(false) }
    val visual = rememberSurfaceVisual()
    val glyph = rememberSurfaceVisual()
    val dark = LocalSongChromeDark.current
    SideEffect {
        visual.foreground = glyph
        visual.fixedGlassDark = dark
    }
    val sourceSize = 38.dp
    Box(Modifier.size(slotSize), contentAlignment = Alignment.Center) {
        Box(
            Modifier.offset(x = (slotSize - sourceSize) / 2)
                .size(sourceSize)
                .surfaceControlSource(visual, listOf(LyricsSettingsSource), sourceSize / 2, embeddedIcon = true),
            contentAlignment = Alignment.Center,
        ) {
            SoftLiquidSettingsIcon(
                contentDescription = null,
                tint = SoftLiquidPearlWhite,
                modifier = Modifier.size(24.dp).recordSurfaceVisual(glyph),
            )
        }
        GlassIconButton(
            onClick = {
                val resolvedAnchor = anchor()
                if (host != null && resolvedAnchor != null) card.open(Unit, resolvedAnchor)
                else fallbackOpen = true
            },
            enabled = enabled && !card.present && !fallbackOpen,
            modifier = Modifier.matchParentSize().testTag(LyricsSettingsSource)
                .semantics { contentDescription = title },
            trackSource = false,
            elasticTap = true,
        ) {}
    }

    val fields: @Composable () -> Unit = {
        LyricsSettingsFields(
            showTranslation, offsetMs, fontSizeSp,
            onShowTranslationChange, timing, pronunciation, onFontSizeChange,
            resources, importModel, pickerFailed, matchControls, desktopLyricsControls,
        )
    }
    if (host != null && card.present) {
        val backdrop = rememberFloatingButtonCardBackdrop(
            retained = null,
            allowRootCapture = true,
            inherited = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current,
        )
        CompositionLocalProvider(LocalPopupCoverBackdrop provides backdrop) {
            GlassDialogSiblingOverlay(
                host,
                onHostLost = card::finishImmediately,
                overlayTag = "lyrics_settings_overlay",
            ) {
                LyricsSettingsFluidOverlayHost(
                    state = card,
                    host = host,
                    title = title,
                    glassColor = glassColor,
                    sourceAnchor = anchor,
                    fields = fields,
                )
            }
        }
    }
    if (fallbackOpen) {
        // API 26–30 transmits sharp glyphs beneath the fallback dialog. Tint just its
        // existing header and scroll surface inside the frame's rounded clip.
        val legibility = if (Build.VERSION.SDK_INT < 31) {
            val tint = androidx.compose.ui.graphics.lerp(Color(0xFF15191D), glassColor.copy(alpha = 1f), .28f)
            Modifier.background(tint.copy(alpha = .84f))
        } else Modifier
        LiquidGlassDialogFrame(
            title = title, song = null, glassColor = glassColor, onDismiss = { fallbackOpen = false },
            buttonGlassExpansion = true, motionSourceKey = LyricsSettingsSource,
            keepCardOpenerVisible = true,
            cardHorizontalPadding = PageCardMetrics.HorizontalPadding,
            reopenContentDescription = "重新展开歌词设置", reopenTestTag = LyricsSettingsReturn,
            headerContent = { dismiss, canDismiss -> LyricsSettingsHeader(title, dismiss, canDismiss, legibility) },
        ) {
            Box(legibility.testTag(LyricsSettingsBody).verticalScroll(rememberScrollState())) { fields() }
        }
    }
}

@Composable
private fun LyricsSettingsFluidOverlayHost(
    state: FluidAnchorGlassCardState<Unit>,
    host: GlassDialogSiblingOverlayHost,
    title: String,
    glassColor: Color,
    sourceAnchor: () -> SurfaceAnchor?,
    fields: @Composable () -> Unit,
) {
    FluidAnchorGlassOverlayHost(
        state = state,
        host = host,
        title = title,
        cardTag = LyricsSettingsBody,
        glassColor = glassColor,
        sourceAnchor = sourceAnchor,
        cardCornerDp = LyricsSettingsCardCornerDp,
        cardElevationDp = LyricsSettingsElevationDp,
        cardMaxHeight = 500.dp,
        reopenContentDescription = "重新展开歌词设置",
        reopenTestTag = LyricsSettingsReturn,
        animateContentSize = true,
        anchorSettledTopLeft = true,
        requestInitialFocus = true,
        outsideDismissOnDown = true,
        reopenOutsideMotionScope = true,
        glyphBoxSize = 48.dp,
        rotateGlyph = true,
        glyphContent = { livePose ->
            Canvas(Modifier.fillMaxSize()) {
                if (state.returnHandoff.sourceOwnsPixels) return@Canvas
                val pose = livePose() ?: return@Canvas
                if (pose.glyphAlpha <= 0.001f) return@Canvas
                val foreground = state.sourceAnchor?.visual?.foreground
                if (foreground == null || !foreground.available || foreground.layer.isReleased) {
                    return@Canvas
                }
                val left = (size.width - foreground.layer.size.width) * 0.5f
                val top = (size.height - foreground.layer.size.height) * 0.5f
                translate(left, top) { drawLayer(foreground.layer) }
            }
        },
        cardContent = { canEdit, requestClose ->
            LyricsSettingsHeader(
                title = title,
                onClose = { requestClose(null) },
                enabled = canEdit,
            )
            HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
            Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                fields()
            }
        },
    )
}

@Composable
private fun LyricsSettingsHeader(title: String, onClose: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            color = SettingsReferenceGlassInk,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        GlassIconButton(
            onClick = onClose,
            enabled = enabled,
            trackSource = false,
            modifier = Modifier.size(44.dp).testTag("lyrics_settings_close"),
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "关闭歌词设置",
                tint = SettingsReferenceGlassInk,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun LyricsSettingsFields(
    showTranslation: Boolean,
    offsetMs: Long,
    fontSizeSp: Float,
    onShowTranslationChange: (Boolean) -> Unit,
    timing: PlayerTimingControls,
    pronunciation: PronunciationControls,
    onFontSizeChange: (Float) -> Unit,
    resources: AlignmentResources,
    importModel: () -> Unit,
    pickerFailed: Boolean,
    matchControls: LyricMatchControls? = null,
    desktopLyricsControls: DesktopLyricsQuickControls? = null,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val translationAction = stringResource(
            if (showTranslation) R.string.lyrics_translation_disable else R.string.lyrics_translation_enable,
        )
        LyricsSettingsRow(if (pronunciation.available) "副行" else "歌词翻译") {
            if (pronunciation.available) {
                val options = buildList {
                    if (pronunciation.hasTranslation) add(com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION to "翻译")
                    add(com.songguomusic.app.data.model.LyricSubtitleMode.ROMANIZATION to "音译")
                    if (pronunciation.hasTranslation) add(com.songguomusic.app.data.model.LyricSubtitleMode.BOTH to "双显")
                }
                for ((modeOption, label) in options) {
                    val activeOption = modeOption == pronunciation.mode && showTranslation
                    Text(
                        text = label,
                        modifier = Modifier
                            .testTag("lyrics_subtitle_mode_${modeOption.name.lowercase()}")
                            .clickable {
                                pronunciation.onSelectMode(modeOption)
                                if (!showTranslation) onShowTranslationChange(true)
                            }
                            .padding(horizontal = 6.dp, vertical = 12.dp),
                        color = SettingsReferenceGlassInk.copy(alpha = if (activeOption) 1f else .52f),
                        fontWeight = if (modeOption == pronunciation.mode) FontWeight.Bold else FontWeight.Normal,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            GlassSwitch(
                checked = showTranslation,
                onCheckedChange = onShowTranslationChange,
                settingsStyle = true,
                modifier = Modifier.testTag("lyrics_translation_switch")
                    .semantics { contentDescription = translationAction },
            )
        }
        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
        var timingScope by remember { mutableIntStateOf(0) } // 0 = track, 1 = from current line, 2 = global
        var segmentAnchorMs by remember { mutableStateOf(0L) }
        var showTimingPreview by remember { mutableStateOf(false) }
        var timingPreviewNonce by remember { mutableIntStateOf(0) }
        val supportsPiecewise = timing.adjustSegment != null
        val effectiveScope = if (timingScope == 1 && !supportsPiecewise) 2 else timingScope
        val adjustment = when (effectiveScope) {
            2 -> timing.globalMs
            1 -> LyricFileCodec.segmentDeltaAt(timing.segments, segmentAnchorMs)
            else -> offsetMs
        }
        val timingValue = when {
            adjustment > 0L -> stringResource(R.string.lyrics_timing_fast_compact, adjustment / 1_000f)
            adjustment < 0L -> stringResource(R.string.lyrics_timing_slow_compact, -adjustment / 1_000f)
            else -> stringResource(R.string.lyrics_timing_zero_compact)
        }
        val scopeLabel = when (effectiveScope) {
            2 -> "全局 ⇄"
            1 -> "本句起 ⇄"
            else -> "本曲 ⇄"
        }
        fun applyTimingDelta(delta: Long?) {
            showTimingPreview = true
            timingPreviewNonce++
            when (effectiveScope) {
                2 -> timing.adjust(true, delta)
                1 -> timing.adjustSegment?.invoke(segmentAnchorMs, delta)
                else -> timing.adjust(false, delta)
            }
        }
        val previewOpen = (effectiveScope == 1 || showTimingPreview) &&
            timing.livePreviewLine != null && timing.livePreviewPositionExactMs != null
        LaunchedEffect(timingPreviewNonce, effectiveScope) {
            if (showTimingPreview && effectiveScope != 1) {
                kotlinx.coroutines.delay(6_500L)
                showTimingPreview = false
            }
        }
        AnimatedVisibility(
            visible = previewOpen,
            enter = fadeIn(LocalSongMotion.current.optical(160)) + expandVertically(
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 340f),
                expandFrom = Alignment.Top,
            ),
            exit = fadeOut(LocalSongMotion.current.optical(140)) + shrinkVertically(
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f),
                shrinkTowards = Alignment.Top,
            ),
        ) {
            var liveLine by remember { mutableStateOf<com.songguomusic.app.data.model.LyricLine?>(null) }
            val previewLineReader = rememberUpdatedState(timing.livePreviewLine)
            val previewClockReader = rememberUpdatedState(timing.livePreviewPositionExactMs)
            LaunchedEffect(previewOpen) {
                if (!previewOpen) return@LaunchedEffect
                while (true) {
                    val candidate = previewLineReader.value?.invoke()
                    if (candidate != liveLine) liveLine = candidate
                    kotlinx.coroutines.delay(140L)
                }
            }
            val singleLinePreview = remember(liveLine) {
                liveLine?.let { l ->
                    if ('\n' !in l.text) l else l.copy(
                        text = l.text.replace('\n', ' '),
                        words = l.words.map { w -> if ('\n' in w.text) w.copy(text = w.text.replace('\n', ' ')) else w },
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 2.dp)
                    .testTag("lyrics_timing_live_preview")
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x52121822))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "实况",
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                )
                CoverSingleLineLyricPreview(
                    fallbackText = "等待下一句歌词…",
                    line = singleLinePreview,
                    lyricPositionExactMs = { previewClockReader.value?.invoke() ?: 0.0 },
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        LyricsSettingsRow(
            scopeLabel,
            toggle = {
                val next = when {
                    effectiveScope == 0 && supportsPiecewise -> 1
                    effectiveScope == 1 -> 2
                    effectiveScope == 0 -> 2
                    else -> 0
                }
                if (next == 1) {
                    segmentAnchorMs = timing.currentLineAnchorMs().coerceAtLeast(0L)
                    showTimingPreview = true
                }
                timingScope = next
            },
        ) {
            LyricsControlButton(
                stringResource(R.string.minus_symbol), stringResource(R.string.lyrics_timing_decrease),
                "lyrics_timing_decrease", adjustment > -LYRICS_OFFSET_LIMIT_MS,
                onHold = { applyTimingDelta(-500L) },
            ) { applyTimingDelta(-50L) }
            LyricsSettingsValue(timingValue, "lyrics_timing_value")
            LyricsControlButton(
                stringResource(R.string.plus_symbol), stringResource(R.string.lyrics_timing_increase),
                "lyrics_timing_increase", adjustment < LYRICS_OFFSET_LIMIT_MS,
                onHold = { applyTimingDelta(500L) },
            ) { applyTimingDelta(50L) }
            LyricsControlButton(
                stringResource(R.string.reset), stringResource(R.string.lyrics_timing_reset),
                "lyrics_timing_reset",
                adjustment != 0L || (effectiveScope == 1 && timing.segments.isNotEmpty()),
                width = 44.dp,
            ) { applyTimingDelta(null) }
        }
        if (effectiveScope == 1 || timing.segments.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val summary = if (effectiveScope == 1) {
                    "自 ${formatLyricBrowseTime(segmentAnchorMs)} 起调偏（仅影响该句及之后）"
                } else {
                    val latest = timing.segments.last()
                    val dir = if (latest.deltaMs > 0L) "快" else "慢"
                    val sec = "%.2f".format(abs(latest.deltaMs) / 1_000f)
                    "已设 ${timing.segments.size} 段分句偏移 · ${formatLyricBrowseTime(latest.fromTimeMs)} 起 $dir ${sec}s"
                }
                Text(
                    text = summary,
                    modifier = Modifier.weight(1f).testTag("lyrics_timing_segment_badge"),
                    color = SettingsReferenceGlassInk.copy(alpha = .66f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (timing.segments.isNotEmpty() && timing.clearSegments != null) {
                    Text(
                        text = "清除分段",
                        modifier = Modifier
                            .testTag("lyrics_timing_clear_segments")
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { timing.clearSegments.invoke() }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        color = SettingsReferenceGlassInk.copy(alpha = .86f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
        LyricsSettingsRow(stringResource(R.string.lyrics_font_size)) {
            LyricsControlButton(
                stringResource(R.string.lyrics_font_decrease_glyph), stringResource(R.string.lyrics_font_decrease),
                "lyrics_font_decrease", fontSizeSp > MIN_LYRICS_FONT_SIZE_SP,
            ) { onFontSizeChange(previousLyricsFontSize(fontSizeSp)) }
            LyricsSettingsValue(fontSizeSp.roundToInt().toString(), "lyrics_font_value")
            LyricsControlButton(
                stringResource(R.string.lyrics_font_increase_glyph), stringResource(R.string.lyrics_font_increase),
                "lyrics_font_increase", fontSizeSp < MAX_LYRICS_FONT_SIZE_SP,
            ) { onFontSizeChange(nextLyricsFontSize(fontSizeSp)) }
        }
        timing.onAcousticRefinementChange?.let { onToggleRefinement ->
            HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
            LyricsSettingsRow("声学精准校时") {
                GlassSwitch(
                    checked = timing.acousticRefinementEnabled,
                    onCheckedChange = onToggleRefinement,
                    settingsStyle = true,
                    modifier = Modifier.testTag("lyrics_acoustic_refinement_switch")
                        .semantics { contentDescription = "启用声学精准校时与拖音精修" },
                )
            }
            val statusText = timing.acousticSummaryBadge?.takeIf { timing.acousticRefinementEnabled }
            if (statusText != null) {
                Text(
                    text = statusText,
                    modifier = Modifier.padding(bottom = 8.dp),
                    color = SettingsReferenceGlassInk.copy(alpha = .68f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (timing.dryVocalStemAvailable &&
                timing.onDryVocalEnhancementChange != null &&
                timing.acousticRefinementEnabled
            ) {
                LyricsSettingsRow("干声分离增强校时") {
                    GlassSwitch(
                        checked = timing.dryVocalEnhancementEnabled,
                        onCheckedChange = timing.onDryVocalEnhancementChange,
                        settingsStyle = true,
                        modifier = Modifier
                            .testTag("lyrics_dry_vocal_switch")
                            .semantics { contentDescription = "复用本地人声干声模型增强鼓点段校时" },
                    )
                }
                val dryBadge = timing.dryVocalActiveBadge?.takeIf { timing.dryVocalEnhancementEnabled }
                if (dryBadge != null) {
                    Text(
                        text = dryBadge,
                        modifier = Modifier.padding(bottom = 8.dp),
                        color = SettingsReferenceGlassInk.copy(alpha = .68f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        DesktopLyricsQuickField(desktopLyricsControls)
        LyricMatchField(matchControls)
        LyricAlignmentField(timing.canAlign, resources, importModel, pickerFailed)
    }
}

@Composable
private fun DesktopLyricsQuickField(controls: DesktopLyricsQuickControls?) {
    if (controls == null) return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    var canDrawOverlays by remember(context) { mutableStateOf(DesktopLyricsPermissions.canDrawOverlays(context)) }
    var pendingEnable by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = DesktopLyricsPermissions.canDrawOverlays(context)
                canDrawOverlays = granted
                if (granted && pendingEnable) {
                    pendingEnable = false
                    controls.onToggleEnabled(true)
                }
                controls.onPermissionRechecked()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val effectiveChecked = controls.enabled && canDrawOverlays
    HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
    LyricsSettingsRow("桌面歌词") {
        if (effectiveChecked && controls.locked) {
            Text(
                text = "解锁",
                modifier = Modifier
                    .testTag("lyrics_desktop_unlock")
                    .clip(RoundedCornerShape(10.dp))
                    .background(SettingsReferenceGlassInk.copy(alpha = .14f))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controls.onUnlock()
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                color = SettingsReferenceGlassInk,
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        GlassSwitch(
            checked = effectiveChecked,
            onCheckedChange = { wantOn ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (wantOn && !canDrawOverlays) {
                    pendingEnable = true
                    try {
                        context.startActivity(DesktopLyricsPermissions.createOverlayPermissionIntent(context))
                    } catch (_: Exception) {
                        pendingEnable = false
                    }
                } else {
                    pendingEnable = false
                    controls.onToggleEnabled(wantOn)
                }
            },
            settingsStyle = true,
            modifier = Modifier
                .testTag("lyrics_desktop_lyrics_switch")
                .semantics { contentDescription = "开关桌面悬浮歌词" },
        )
    }
}

@Composable
private fun LyricMatchField(matchControls: LyricMatchControls?) {
    if (matchControls == null) return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val songKey = matchControls.songKey
    var expanded by remember(songKey) { mutableStateOf(false) }
    var searching by remember(songKey) { mutableStateOf(false) }
    var searchedOnce by remember(songKey) { mutableStateOf(false) }
    var query by remember(songKey) { mutableStateOf("") }
    var candidates by remember(songKey) { mutableStateOf<List<LyricMatchCandidate>>(emptyList()) }
    var activeId by remember(songKey) { mutableStateOf<String?>(null) }
    var searchJob by remember(songKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var searchToken by remember(songKey) { mutableIntStateOf(0) }
    var pendingExportTtml by remember(songKey) { mutableStateOf<String?>(null) }
    var pendingExportLrc by remember(songKey) { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val importer = matchControls.onImportLyrics ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val displayName = resolver.query(
                        uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null,
                    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                        ?: uri.lastPathSegment
                    val raw = resolver.openInputStream(uri)?.use { input ->
                        val bytes = ByteArray(1_048_576)
                        var offset = 0
                        while (offset < bytes.size) {
                            val read = input.read(bytes, offset, bytes.size - offset)
                            if (read <= 0) break
                            offset += read
                        }
                        String(bytes, 0, offset, Charsets.UTF_8)
                    } ?: return@runCatching null
                    raw to displayName
                }.getOrNull()
            }
            if (result == null) {
                android.widget.Toast.makeText(context, "读取歌词文件失败", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                val badge = importer(result.first, result.second)
                if (badge != null) {
                    activeId = "imported:$songKey"
                    android.widget.Toast.makeText(context, "已导入歌词（$badge）", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(context, "未识别到有效 TTML / LRC / KRC / QRC / YRC 歌词", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/ttml+xml"),
    ) { uri ->
        val payload = pendingExportTtml
        pendingExportTtml = null
        if (uri == null || payload.isNullOrBlank()) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
            }
            android.widget.Toast.makeText(
                context,
                if (ok) "已导出 TTML 歌词" else "导出歌词失败",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val exportLrcLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val payload = pendingExportLrc
        pendingExportLrc = null
        if (uri == null || payload.isNullOrBlank()) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
            }
            android.widget.Toast.makeText(
                context,
                if (ok) "已导出 LRC 歌词" else "导出歌词失败",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    DisposableEffect(songKey) {
        onDispose { searchJob?.cancel() }
    }

    fun triggerSearch(custom: String?) {
        val token = ++searchToken
        searchJob?.cancel()
        searchJob = scope.launch {
            searching = true
            searchedOnce = true
            try {
                val result = matchControls.onSearch(custom?.trim()?.takeIf(String::isNotBlank))
                if (token == searchToken) candidates = result
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (token == searchToken) candidates = emptyList()
            } finally {
                if (token == searchToken) searching = false
            }
        }
    }

    val motion = LocalSongMotion.current
    HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
    LyricsSettingsRow("歌词匹配") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(end = 6.dp),
        ) {
            matchControls.activeSource?.let { source ->
                MusicSourceMark(
                    selection = musicSourceMarkSelection(source),
                    modifier = Modifier.size(16.dp),
                    transparentBackground = true,
                )
            }
            if (matchControls.modeLabel != "已指定") {
                Text(
                    matchControls.modeLabel,
                    color = SettingsReferenceGlassInk.copy(alpha = .72f),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }
        Text(
            if (expanded) "收起 ▴" else "切换 ▾",
            modifier = Modifier
                .testTag("lyrics_match_toggle")
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val next = !expanded
                    expanded = next
                    if (next && !searchedOnce) triggerSearch(null)
                }
                .padding(horizontal = 8.dp, vertical = 10.dp),
            color = SettingsReferenceGlassInk,
            fontWeight = FontWeight.Medium,
            style = MaterialTheme.typography.bodyMedium,
        )
    }

    AnimatedVisibility(
        visible = expanded,
        enter = fadeIn(motion.optical(180)) + expandVertically(
            animationSpec = spring(dampingRatio = 0.68f, stiffness = 340f),
            expandFrom = Alignment.Top,
        ),
        exit = fadeOut(motion.optical(110)) + shrinkVertically(
            animationSpec = spring(dampingRatio = 0.80f, stiffness = 400f),
            shrinkTowards = Alignment.Top,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f))
                .padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LyricMatchQuickChip(
                    label = "自动匹配",
                    selected = matchControls.modeLabel == "自动",
                    tag = "lyrics_match_auto",
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeId = LyricMatchCandidate.ID_AUTO
                    matchControls.onSelect(LyricMatchCandidate.ID_AUTO, null)
                }
                LyricMatchQuickChip(
                    label = "仅用原源",
                    selected = matchControls.modeLabel == "原源",
                    tag = "lyrics_match_original",
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeId = LyricMatchCandidate.ID_ORIGINAL
                    matchControls.onSelect(LyricMatchCandidate.ID_ORIGINAL, null)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    if (searching) "检索中…" else "重新检索",
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !searching) { triggerSearch(query) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    color = SettingsReferenceGlassInk.copy(alpha = if (searching) .42f else .82f),
                    style = MaterialTheme.typography.labelMedium,
                )
            }

            if (matchControls.onImportLyrics != null ||
                matchControls.onBuildExportTtml != null ||
                matchControls.onBuildExportLrc != null
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (matchControls.onImportLyrics != null) {
                        LyricMatchQuickChip(
                            label = "导入歌词",
                            selected = matchControls.modeLabel == "已导入",
                            tag = "lyrics_match_import",
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            try {
                                importLauncher.launch(
                                    arrayOf("text/*", "application/xml", "application/ttml+xml", "application/octet-stream", "*/*"),
                                )
                            } catch (_: ActivityNotFoundException) {
                                android.widget.Toast.makeText(context, "未找到系统文件选择器", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    if (matchControls.onBuildExportTtml != null) {
                        LyricMatchQuickChip(
                            label = "导出 TTML",
                            selected = false,
                            tag = "lyrics_match_export_ttml",
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val exportPair = matchControls.onBuildExportTtml.invoke()
                            if (exportPair == null) {
                                android.widget.Toast.makeText(context, "当前无可导出的歌词", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                pendingExportTtml = exportPair.second
                                try {
                                    exportLauncher.launch(exportPair.first)
                                } catch (_: ActivityNotFoundException) {
                                    pendingExportTtml = null
                                    android.widget.Toast.makeText(context, "未找到系统文件选择器", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    if (matchControls.onBuildExportLrc != null) {
                        LyricMatchQuickChip(
                            label = "导出 LRC",
                            selected = false,
                            tag = "lyrics_match_export_lrc",
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val exportPair = matchControls.onBuildExportLrc.invoke()
                            if (exportPair == null) {
                                android.widget.Toast.makeText(context, "当前无可导出的歌词", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                pendingExportLrc = exportPair.second
                                try {
                                    exportLrcLauncher.launch(exportPair.first)
                                } catch (_: ActivityNotFoundException) {
                                    pendingExportLrc = null
                                    android.widget.Toast.makeText(context, "未找到系统文件选择器", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }

            // Custom search box for Live / DJ / Cover / renamed tracks.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(SettingsReferenceGlassInk.copy(alpha = .09f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = null,
                    tint = SettingsReferenceGlassInk.copy(alpha = .58f),
                    modifier = Modifier.size(16.dp),
                )
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            "输入歌名或歌手手动搜索…",
                            color = SettingsReferenceGlassInk.copy(alpha = .44f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = SettingsReferenceGlassInk),
                        cursorBrush = SolidColor(SettingsReferenceGlassInk),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { triggerSearch(query) }),
                        modifier = Modifier.fillMaxWidth().testTag("lyrics_match_search_input"),
                    )
                }
                Text(
                    "搜索",
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !searching) { triggerSearch(query) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = SettingsReferenceGlassInk.copy(alpha = if (searching) .4f else .92f),
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelMedium,
                )
            }

            when {
                searching -> {
                    Text(
                        "正在检索逐字歌词候选…",
                        color = SettingsReferenceGlassInk.copy(alpha = .66f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                candidates.isEmpty() -> {
                    Text(
                        "暂未找到可切换候选，可缩短歌名后重试。",
                        color = SettingsReferenceGlassInk.copy(alpha = .60f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                else -> {
                    candidates.take(6).forEach { cand ->
                        val picked = activeId == cand.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(SettingsReferenceGlassInk.copy(alpha = if (picked) .16f else .06f))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    activeId = cand.id
                                    matchControls.onSelect(cand.id, cand)
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (cand.platformSource != null) {
                                MusicSourceMark(
                                    selection = musicSourceMarkSelection(cand.platformSource),
                                    modifier = Modifier.size(20.dp),
                                    transparentBackground = true,
                                )
                            } else {
                                Text(
                                    text = "TTML",
                                    color = SettingsReferenceGlassInk.copy(alpha = .92f),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(SettingsReferenceGlassInk.copy(alpha = .14f))
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = if (cand.artist.isNotBlank()) "${cand.title} · ${cand.artist}" else cand.title,
                                    color = SettingsReferenceGlassInk,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val badges = buildList {
                                    if (cand.platformSource == null && cand.sourceLabel.isNotBlank()) add(cand.sourceLabel)
                                    if (cand.durationMs > 0L) add(formatLyricDurationCompact(cand.durationMs))
                                    if (cand.hasWords) add("逐字")
                                    if (cand.hasBackingVocals) add("和声")
                                    if (cand.hasDuetAgents) add("对唱")
                                    if (cand.hasTranslation) add("译")
                                    if (cand.hasRomanization) add("音")
                                }.joinToString(" · ")
                                Text(
                                    text = badges,
                                    color = SettingsReferenceGlassInk.copy(alpha = .62f),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (picked) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = SettingsReferenceGlassInk,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricMatchQuickChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        modifier = Modifier
            .testTag(tag)
            .clip(RoundedCornerShape(10.dp))
            .background(SettingsReferenceGlassInk.copy(alpha = if (selected) .20f else .08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        color = SettingsReferenceGlassInk.copy(alpha = if (selected) 1f else .76f),
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 1,
    )
}

private fun formatLyricDurationCompact(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}

@Composable
private fun LyricAlignmentField(
    eligible: Boolean, resources: AlignmentResources, importModel: () -> Unit, pickerFailed: Boolean,
) {
    val state by resources.state.collectAsState()
    val progress by resources.downloadProgress.collectAsState()
    val ready = state == AlignmentResources.State.READY || state == AlignmentResources.State.ACTIVE
    if (state == AlignmentResources.State.UNSUPPORTED || (!eligible && !ready &&
        state != AlignmentResources.State.COPYING && state != AlignmentResources.State.FAILED)
    ) return
    HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
    LyricsSettingsRow("普通话逐字对齐") {
        when (state) {
            AlignmentResources.State.CHECKING -> {
                Text(
                    "校验中",
                    color = SettingsReferenceGlassInk.copy(alpha = .76f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            AlignmentResources.State.COPYING -> {
                Text(
                    if (progress in 0..100) "下载中 $progress%" else "下载中",
                    modifier = Modifier
                        .clickable { resources.cancelDownload() }
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    color = SettingsReferenceGlassInk.copy(alpha = .82f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            AlignmentResources.State.ABSENT, AlignmentResources.State.FAILED,
            AlignmentResources.State.READY, AlignmentResources.State.ACTIVE,
            -> {
                GlassSwitch(
                    checked = state == AlignmentResources.State.ACTIVE,
                    onCheckedChange = { wantOn ->
                        if (wantOn && !ready) {
                            resources.download(autoEnable = true)
                        } else if (ready) {
                            resources.enable(wantOn)
                        }
                    },
                    settingsStyle = true,
                    modifier = Modifier
                        .testTag("lyrics_alignment_enable")
                        .semantics { contentDescription = "启用本地普通话逐字对齐" },
                )
            }
            AlignmentResources.State.UNSUPPORTED -> Unit
        }
    }
    if (state == AlignmentResources.State.FAILED || pickerFailed) {
        val hint = if (pickerFailed) "未找到系统文件选择器" else "未下载模型，请在设置 → 音频过渡与解码中下载或导入"
        Text(
            text = hint,
            modifier = Modifier.padding(bottom = 8.dp),
            color = SettingsReferenceGlassInk.copy(alpha = .68f),
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LyricsSettingsRow(label: String, toggle: (() -> Unit)? = null, controls: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, Modifier.weight(1f).then(if (toggle == null) Modifier else Modifier
            .clickable(onClickLabel = "切换本曲或全局补偿", onClick = toggle).padding(vertical = 12.dp)),
            color = SettingsReferenceGlassInk, style = MaterialTheme.typography.bodyMedium)
        controls()
    }
}

@Composable
private fun LyricsSettingsValue(value: String, tag: String) {
    Text(
        value,
        Modifier.widthIn(min = 45.dp).testTag(tag),
        color = SettingsReferenceGlassInk.copy(alpha = .79f),
        style = MaterialTheme.typography.labelMedium,
        textAlign = TextAlign.Center,
        maxLines = 1,
    )
}

@Composable
private fun LyricsControlButton(
    text: String,
    description: String,
    tag: String,
    enabled: Boolean,
    width: Dp = 36.dp,
    onHold: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    // Observe duration without consuming a down, drag or cancel owned by the glass button.
    val held = remember { booleanArrayOf(false) }
    val timingGesture = if (onHold == null) Modifier else Modifier.pointerInput(enabled) {
        awaitEachGesture {
            val down = awaitFirstDown(false, PointerEventPass.Initial)
            held[0] = false
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    held[0] = change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                    break
                }
            }
        }
    }
    GlassIconButton(
        onClick = {
            val action = if (held[0]) onHold ?: onClick else onClick
            held[0] = false
            action()
        },
        enabled = enabled,
        trackSource = false,
        modifier = timingGesture.size(width, 44.dp).testTag(tag).semantics { contentDescription = description },
    ) {
        Text(
            text,
            color = SettingsReferenceGlassInk.copy(alpha = if (enabled) .92f else .38f),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}
