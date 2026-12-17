package com.songguomusic.app.lyrics

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import com.songguomusic.app.lyrics.alignment.AlignmentResources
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
import com.songguomusic.app.ui.components.GlassDialogBackLease
import com.songguomusic.app.ui.components.GlassDialogBackTarget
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
private class LyricsSettingsMorphState {
    var present by mutableStateOf(false)
        private set
    var closing by mutableStateOf(false)
        private set
    var session by mutableIntStateOf(0)
        private set
    var revision by mutableIntStateOf(0)
        private set
    var sourceAnchor by mutableStateOf<SurfaceAnchor?>(null)
        private set
    var targetBounds by mutableStateOf<Rect?>(null)
        private set
    var previewExit by mutableFloatStateOf(0f)
        private set
    var backGestureActive by mutableStateOf(false)
    private var needsReset = false

    val morphX = Animatable(0f)
    val morphY = Animatable(0f)
    val returnHandoff = SourceReturnHandoff()

    val motionActive: Boolean
        get() = present && (morphX.isRunning || morphY.isRunning || previewExit > 0f)

    fun consumeReset(): Boolean {
        if (!needsReset) return false
        needsReset = false
        return true
    }

    fun open(anchor: SurfaceAnchor?) {
        if (anchor == null) return
        sourceAnchor = anchor
        returnHandoff.reclaim()
        previewExit = 0f
        backGestureActive = false
        closing = false
        revision++
        if (!present) {
            session++
            needsReset = true
            targetBounds = null
            present = true
        }
    }

    fun reopen(anchor: SurfaceAnchor?) {
        if (anchor != null) sourceAnchor = anchor
        returnHandoff.reclaim()
        previewExit = 0f
        backGestureActive = false
        closing = false
        revision++
    }

    fun updateAnchor(anchor: SurfaceAnchor?) {
        if (anchor != null) sourceAnchor = anchor
    }

    fun reportTarget(bounds: Rect) {
        if (bounds.width > 0f && bounds.height > 0f && targetBounds != bounds) {
            targetBounds = bounds
        }
    }

    fun close() {
        if (!present || closing) return
        backGestureActive = false
        closing = true
        revision++
    }

    fun beginPreview() {
        if (!present || closing) return
        backGestureActive = true
    }

    fun setPreview(progress: Float) {
        if (!present || closing) return
        previewExit = progress.coerceIn(0f, 1f)
    }

    fun cancelPreview() {
        backGestureActive = false
        previewExit = 0f
    }

    fun commitPreview() {
        backGestureActive = false
        close()
    }

    suspend fun finishClosed() {
        if (!closing) return
        returnHandoff.handBack()
        if (!closing) return
        present = false
        closing = false
        previewExit = 0f
        targetBounds = null
    }

    fun finishImmediately() {
        present = false
        closing = false
        previewExit = 0f
        backGestureActive = false
        targetBounds = null
    }
}

@Stable
internal class LyricMatchControls(
    val songKey: String = "",
    val modeLabel: String,
    val activeSource: MusicSource? = null,
    val onSearch: suspend (String?) -> List<LyricMatchCandidate>,
    val onSelect: (String, LyricMatchCandidate?) -> Unit,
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
    val card = remember { LyricsSettingsMorphState() }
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
                if (host != null && resolvedAnchor != null) card.open(resolvedAnchor)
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
            resources, importModel, pickerFailed, matchControls,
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

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun LyricsSettingsFluidOverlayHost(
    state: LyricsSettingsMorphState,
    host: GlassDialogSiblingOverlayHost,
    title: String,
    glassColor: Color,
    sourceAnchor: () -> SurfaceAnchor?,
    fields: @Composable () -> Unit,
) {
    val latestSource by rememberUpdatedState(sourceAnchor)
    val latestMotion by rememberUpdatedState(LocalSongMotion.current)
    val density = LocalDensity.current
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val backLease = remember(state) { GlassDialogBackLease() }

    SideEffect { state.updateAnchor(latestSource()) }
    DisposableEffect(state) {
        onDispose {
            backLease.dispose()
            state.backGestureActive = false
        }
    }
    LaunchedEffect(state.present, state.closing) {
        if (state.present && !state.closing) focus.requestFocus()
        else if (state.closing) {
            focusManager.clearFocus(force = true)
            host.ownerView.requestFocus()
        }
    }

    val targetReady = state.targetBounds != null
    LaunchedEffect(state.session, state.closing, targetReady, latestMotion.animationsEnabled) {
        if (!state.present) return@LaunchedEffect
        if (state.consumeReset()) {
            state.morphX.snapTo(0f)
            state.morphY.snapTo(0f)
        }
        if (!state.closing) {
            if (!targetReady) return@LaunchedEffect
            if (!latestMotion.animationsEnabled) {
                state.morphX.snapTo(1f)
                state.morphY.snapTo(1f)
            } else {
                // Coupled liquid springs: width opens slightly ahead of height with a lush Q-弹 settle.
                coroutineScope {
                    launch {
                        state.morphX.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = 0.68f,
                                stiffness = 360f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                    launch {
                        state.morphY.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = 0.72f,
                                stiffness = 290f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                }
            }
        } else {
            // Absorb any active predictive-back pull into the live spring coordinates before collapsing.
            val preview = state.previewExit
            if (preview > 0f) {
                val factor = 1f - 0.26f * preview
                state.morphX.snapTo((state.morphX.value * factor).coerceAtLeast(0f))
                state.morphY.snapTo((state.morphY.value * factor).coerceAtLeast(0f))
                state.cancelPreview()
            }
            if (!latestMotion.animationsEnabled || !targetReady) {
                state.morphX.snapTo(0f)
                state.morphY.snapTo(0f)
            } else {
                // Height tucks up slightly ahead of width so the card flows seamlessly back into the gear drop.
                coroutineScope {
                    launch {
                        state.morphY.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = 0.82f,
                                stiffness = 460f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                    launch {
                        state.morphX.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = 0.80f,
                                stiffness = 390f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                }
            }
            if (state.closing && abs(state.morphX.value) <= 0.01f && abs(state.morphY.value) <= 0.01f) {
                state.finishClosed()
            }
        }
    }

    val livePose by remember(state, density.density) {
        derivedStateOf {
            val source = state.sourceAnchor?.bounds ?: return@derivedStateOf null
            val target = state.targetBounds ?: source
            computeLyricsSettingsFluidPose(
                source = source,
                target = target,
                morphX = state.morphX.value,
                morphY = state.morphY.value,
                velocityX = state.morphX.velocity,
                velocityY = state.morphY.velocity,
                closing = state.closing,
                previewExit = state.previewExit,
                density = density.density,
            )
        }
    }

    // Conceal the header gear icon while the overlay owns its pixels, then hand back atomically.
    val fullSource = state.sourceAnchor?.visual
    val sourceToken = remember { Any() }
    DisposableEffect(fullSource, state) {
        val conceal = {
            fullSource?.consumers?.set(sourceToken) { if (state.present) 1f else 0f }
            Unit
        }
        conceal()
        if (fullSource != null) {
            state.returnHandoff.bind(
                token = sourceToken,
                release = {
                    val painted = fullSource.awaitVisibleDraw(sourceToken)
                    fullSource.consumers.remove(sourceToken)
                    if (!fullSource.available || fullSource.replaced()) {
                        fullSource.cancelVisibleDraw(sourceToken, painted)
                        SourceReturnReceipt(null)
                    } else {
                        SourceReturnReceipt(painted) { fullSource.cancelVisibleDraw(sourceToken, painted) }
                    }
                },
                conceal = conceal,
            )
        }
        onDispose {
            state.returnHandoff.unbind(sourceToken)
            fullSource?.cancelVisibleDraw(sourceToken)
            fullSource?.consumers?.remove(sourceToken)
        }
    }

    val resolveBack = {
        val revision = state.revision
        GlassDialogBackTarget(
            onStarted = { state.beginPreview() },
            onProgressed = {
                if (state.revision == revision && latestMotion.animationsEnabled) {
                    state.setPreview(cardBackPreviewProgress(it))
                }
            },
            onCancelled = { if (state.revision == revision) state.cancelPreview() },
            onCommitted = { if (state.revision == revision) state.commitPreview() },
            onCommitWithoutPreview = { if (state.revision == revision) state.close() },
        )
    }
    val latestResolve by rememberUpdatedState(resolveBack)

    Box(
        Modifier.fillMaxSize().zIndex(105f).then(
            if (state.present && !state.closing) {
                Modifier.focusProperties { exit = { FocusRequester.Cancel } }
                    .focusGroup()
                    .focusRequester(focus)
                    .focusable()
            } else Modifier,
        ),
    ) {
        key(state.session) {
            val bodyLayer = rememberGraphicsLayer()
            var recordedSize by remember { mutableStateOf(IntSize.Zero) }
            var overlayOrigin by remember { mutableStateOf(Offset.Zero) }

            CompositionLocalProvider(
                LocalModalSheetBackWindow provides host.window,
                LocalGlassComponent provides GlassComponent.OTHER,
                LocalPlaybackGlassOptics provides false,
                LocalGlassReveal provides { livePose?.glassPose?.opticalProgress ?: 0f },
            ) {
                ModalSheetBackInterceptor(
                    onBack = { backLease.commit { latestResolve() } },
                    onStarted = { backLease.start { latestResolve() } },
                    onProgressed = { backLease.progress(it) },
                    onCancelled = { backLease.cancel() },
                )

                ProvideFloatingGlassBackdrop {
                    Box(
                        Modifier.fillMaxSize()
                            .motionFrameRate { state.motionActive }
                            .onGloballyPositioned { overlayOrigin = it.localToScreen(Offset.Zero) },
                    ) {
                        // 1. Outside tap shield (active while open)
                        if (!state.closing) {
                            LyricsSettingsOutsideShield(
                                cardBounds = { livePose?.glassPose?.bounds },
                                onOutsideTap = state::close,
                            )
                        }

                        // 2. Real Backdrop liquid glass carrier + scaled/blurred recorded card body
                        val glassAnchorProvider = remember(state) {
                            { state.sourceAnchor?.copy(embeddedIcon = false) }
                        }
                        val expansion = remember(state, density.density) {
                            ButtonGlassExpansion(
                                progress = { livePose?.glassPose?.opticalProgress ?: 0f },
                                anchor = glassAnchorProvider,
                                markDrawn = {},
                                radius = with(density) { LyricsSettingsCardCornerDp.dp.toPx() },
                                density = density.density,
                                profile = ButtonGlassExpansionProfile.POPOVER,
                                expandedElevationDp = LyricsSettingsElevationDp,
                                velocity = { livePose?.glassPose?.opticalVelocity ?: 0f },
                                returnHandoff = state.returnHandoff,
                                poseProvider = { livePose?.glassPose },
                                sourceIdentityEnabled = false,
                                alignCarrierToOutline = true,
                                accountFusionEnabled = true,
                            )
                        }
                        val contentPaint = remember { Paint() }
                        val aperturePath = remember { Path() }
                        val contentBlur = remember(density.density) { sharedTravelContentBlur(density.density) }

                        Layout(
                            modifier = Modifier.fillMaxSize(),
                            content = {
                                Box(
                                    Modifier.graphicsLayer {
                                        val pose = livePose
                                        scaleX = pose?.overshootScaleX ?: 1f
                                        scaleY = pose?.overshootScaleY ?: 1f
                                        clip = false
                                    }.then(expansion.motionModifier(trackSource = false)).drawWithContent {
                                        drawContent()
                                        val pose = livePose ?: return@drawWithContent
                                        val glass = pose.glassPose
                                        val alpha = glass.contentAlpha
                                        if (!bodyLayer.isReleased && recordedSize.width > 0 &&
                                            recordedSize.height > 0 && alpha > 0.001f
                                        ) {
                                            val aperture = glass.bounds.translate(center - glass.shellBounds.center)
                                            aperturePath.reset()
                                            aperturePath.addRoundRect(
                                                RoundRect(aperture, CornerRadius(glass.cornerRadiusPx)),
                                            )
                                            val blurIdx = (pose.contentBlur * (contentBlur.lastIndex.coerceAtMost(5)))
                                                .roundToInt().coerceIn(0, contentBlur.lastIndex)
                                            val blurEffect = contentBlur[blurIdx]
                                            if (bodyLayer.renderEffect !== blurEffect) {
                                                bodyLayer.renderEffect = blurEffect
                                            }
                                            clipPath(aperturePath) {
                                                // Pure liquid glass without dark tint wash. While open and
                                                // dynamically resizing (e.g. expanding the match picker),
                                                // anchor bodyLayer to aperture.topLeft at 1:1 scale so the
                                                // upper rows stay stationary with zero jump or flash.
                                                val settledOpen = !state.closing && abs(glass.opticalProgress - 1f) < 0.015f
                                                val scaleFactor = if (settledOpen) 1f else pose.contentScale.coerceAtLeast(0.01f)
                                                val topLeft = if (settledOpen) {
                                                    aperture.topLeft
                                                } else {
                                                    aperture.center - Offset(
                                                        bodyLayer.size.width * scaleFactor * 0.5f,
                                                        bodyLayer.size.height * scaleFactor * 0.5f,
                                                    )
                                                }
                                                if (alpha < 0.999f) {
                                                    contentPaint.alpha = alpha
                                                    drawContext.canvas.saveLayer(aperture, contentPaint)
                                                }
                                                translate(topLeft.x, topLeft.y) {
                                                    if (scaleFactor == 1f) drawLayer(bodyLayer)
                                                    else scale(scaleFactor, scaleFactor, Offset.Zero) {
                                                        drawLayer(bodyLayer)
                                                    }
                                                }
                                                if (alpha < 0.999f) drawContext.canvas.restore()
                                            }
                                        }
                                    },
                                ) {
                                    SettingsReferenceGlassBackground(
                                        shape = RoundedCornerShape(LyricsSettingsCardCornerDp.dp),
                                        modifier = Modifier.matchParentSize().then(expansion.carrierModifier()),
                                        glassColor = glassColor,
                                        expansion = expansion,
                                        playbackMaterial = true,
                                        settingsTransmission = true,
                                    )
                                }
                            },
                        ) { measurables, constraints ->
                            val target = state.targetBounds ?: livePose?.glassPose?.bounds
                            val w = target?.width?.roundToInt()?.coerceAtLeast(1) ?: 1
                            val h = target?.height?.roundToInt()?.coerceAtLeast(1) ?: 1
                            val child = measurables.single().measure(Constraints.fixed(w, h))
                            if (target != null) expansion.updateDestination(target)
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                if (target != null) {
                                    child.place(
                                        (target.left - overlayOrigin.x).roundToInt(),
                                        (target.top - overlayOrigin.y).roundToInt(),
                                    )
                                }
                            }
                        }

                        // 3. Interactive business body (records into bodyLayer; zero duplicate paint)
                        CompositionLocalProvider(
                            LocalGlassDarkInk provides true,
                            LocalModalSheetBackWindow provides null,
                        ) {
                            GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                                SettingsCardPlacement(
                                    anchor = { state.sourceAnchor },
                                    onPlaced = state::reportTarget,
                                    placeContent = { !state.closing },
                                    horizontalPadding = PageCardMetrics.HorizontalPadding,
                                ) {
                                    val morphClipShape = remember(state) {
                                        object : Shape {
                                            override fun createOutline(
                                                size: Size,
                                                layoutDirection: LayoutDirection,
                                                density: Density,
                                            ): Outline {
                                                val live = livePose?.glassPose
                                                    ?: return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
                                                val left = (size.width - live.bounds.width) * 0.5f
                                                val top = (size.height - live.bounds.height) * 0.5f
                                                return Outline.Rounded(
                                                    RoundRect(
                                                        Rect(left, top, left + live.bounds.width, top + live.bounds.height),
                                                        CornerRadius(live.cornerRadiusPx),
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .heightIn(max = 500.dp)
                                            .animateContentSize(
                                                animationSpec = spring(
                                                    dampingRatio = 0.68f,
                                                    stiffness = 340f,
                                                ),
                                            )
                                            .graphicsLayer {
                                                val live = livePose?.glassPose
                                                val native = state.targetBounds
                                                if (live == null || native == null) {
                                                    alpha = 0f
                                                } else {
                                                    val offset = live.bounds.center - native.center
                                                    translationX = offset.x
                                                    translationY = offset.y
                                                    alpha = 1f
                                                    shape = morphClipShape
                                                    clip = true
                                                }
                                            }
                                            .pointerInput(state) {
                                                awaitEachGesture {
                                                    val down = awaitFirstDown(
                                                        requireUnconsumed = false,
                                                        pass = PointerEventPass.Initial,
                                                    )
                                                    val interactive = !state.closing &&
                                                        (livePose?.glassPose?.contentAlpha ?: 0f) >= 0.45f
                                                    if (!interactive) {
                                                        down.consume()
                                                        do {
                                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                                            event.changes.forEach { it.consume() }
                                                        } while (event.changes.any { it.pressed })
                                                    }
                                                }
                                            }
                                            .drawWithContent {
                                                bodyLayer.record { this@drawWithContent.drawContent() }
                                                if (recordedSize != bodyLayer.size) recordedSize = bodyLayer.size
                                            }
                                            .then(if (!state.closing) Modifier else Modifier.clearAndSetSemantics {})
                                            .testTag(LyricsSettingsBody)
                                            .semantics { paneTitle = title },
                                    ) {
                                        LyricsSettingsHeader(
                                            title = title,
                                            onClose = state::close,
                                            enabled = !state.closing && !state.backGestureActive,
                                        )
                                        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
                                        Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                                            fields()
                                        }
                                    }
                                }
                            }
                        }

                        // 4. Independent gear glyph overlay (glides & softly diffuses inside the liquid pearl!)
                        Box(
                            Modifier.size(48.dp)
                                .zIndex(110f)
                                .graphicsLayer {
                                    val pose = livePose
                                    if (state.returnHandoff.sourceOwnsPixels || pose == null || pose.glyphAlpha <= 0.001f) {
                                        alpha = 0f
                                        renderEffect = null
                                    } else {
                                        val localCenter = pose.glyphCenter - overlayOrigin
                                        translationX = localCenter.x - size.width * 0.5f
                                        translationY = localCenter.y - size.height * 0.5f
                                        scaleX = pose.glyphScale.coerceAtLeast(0.01f)
                                        scaleY = pose.glyphScale.coerceAtLeast(0.01f)
                                        rotationZ = pose.glyphRotationDeg
                                        alpha = pose.glyphAlpha
                                        val blurIdx = (pose.glyphBlur * (contentBlur.lastIndex.coerceAtMost(4)))
                                            .roundToInt().coerceIn(0, contentBlur.lastIndex)
                                        renderEffect = contentBlur[blurIdx]
                                    }
                                },
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                if (state.returnHandoff.sourceOwnsPixels) return@Canvas
                                val pose = livePose ?: return@Canvas
                                if (pose.glyphAlpha <= 0.001f) return@Canvas
                                val foreground = state.sourceAnchor?.visual?.foreground
                                if (foreground == null || !foreground.available || foreground.layer.isReleased) {
                                    return@Canvas
                                }
                                val left = (size.width - foreground.layer.size.width) * 0.5f
                                val top = (size.height - foreground.layer.size.height) * 0.5f
                                translate(left, top) { drawLayer(foreground.layer) }
                            }
                        }
                    }
                }
            }
        }

        // 5. Mid-close reopen target on the gear button (reverses collapse seamlessly in mid-air)
        Box(Modifier.fillMaxSize().zIndex(120f)) {
            SourceSurfaceReopenTarget(
                enabled = state.closing,
                sourceAnchor = { latestSource() },
                movingCardBounds = { Rect.Zero },
                keyboardSelectable = state.present,
                onReopen = { state.reopen(latestSource()) },
                sharedReopenOwner = true,
                contentDescription = "重新展开歌词设置",
                testTag = LyricsSettingsReturn,
            )
        }
    }
}

@Composable
private fun LyricsSettingsOutsideShield(
    cardBounds: () -> Rect?,
    onOutsideTap: () -> Unit,
) {
    val latestBounds by rememberUpdatedState(cardBounds)
    val latestDismiss by rememberUpdatedState(onOutsideTap)
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { coordinates[0] = it }
            .clearAndSetSemantics {}
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                    val screenPoint = coordinates[0]?.takeIf { it.isAttached }?.localToScreen(down.position)
                    val bounds = latestBounds()
                    val inside = screenPoint != null && bounds != null && bounds.contains(screenPoint)
                    down.consume()
                    if (!inside) latestDismiss()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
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
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val translationAction = stringResource(
            if (showTranslation) R.string.lyrics_translation_disable else R.string.lyrics_translation_enable,
        )
        LyricsSettingsRow(if (pronunciation.available) "副行" else "歌词翻译") {
            if (pronunciation.available) {
                for (roman in listOf(false, true)) {
                    if (!roman && !pronunciation.hasTranslation) continue
                    Text(if (roman) "音译" else "翻译",
                        Modifier.clickable {
                            pronunciation.select(roman)
                            if (!showTranslation) onShowTranslationChange(true)
                        }.padding(horizontal = 8.dp, vertical = 12.dp),
                        color = SettingsReferenceGlassInk.copy(
                            alpha = if (roman == pronunciation.selected && showTranslation) 1f else .52f),
                        fontWeight = if (roman == pronunciation.selected) FontWeight.Bold else FontWeight.Normal,
                        style = MaterialTheme.typography.bodyMedium)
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
        var global by remember { mutableStateOf(false) }
        val adjustment = if (global) timing.globalMs else offsetMs
        val timingValue = when {
            adjustment > 0L -> stringResource(R.string.lyrics_timing_fast_compact, adjustment / 1_000f)
            adjustment < 0L -> stringResource(R.string.lyrics_timing_slow_compact, -adjustment / 1_000f)
            else -> stringResource(R.string.lyrics_timing_zero_compact)
        }
        LyricsSettingsRow(if (global) "全局 ⇄" else "本曲 ⇄", toggle = { global = !global }) {
            LyricsControlButton(
                stringResource(R.string.minus_symbol), stringResource(R.string.lyrics_timing_decrease),
                "lyrics_timing_decrease", adjustment > -LYRICS_OFFSET_LIMIT_MS,
                onHold = { timing.adjust(global, -500L) },
            ) { timing.adjust(global, -50L) }
            LyricsSettingsValue(timingValue, "lyrics_timing_value")
            LyricsControlButton(
                stringResource(R.string.plus_symbol), stringResource(R.string.lyrics_timing_increase),
                "lyrics_timing_increase", adjustment < LYRICS_OFFSET_LIMIT_MS,
                onHold = { timing.adjust(global, 500L) },
            ) { timing.adjust(global, 50L) }
            LyricsControlButton(
                stringResource(R.string.reset), stringResource(R.string.lyrics_timing_reset),
                "lyrics_timing_reset", adjustment != 0L, width = 44.dp,
            ) { timing.adjust(global, null) }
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
        LyricMatchField(matchControls)
        LyricAlignmentField(timing.canAlign, resources, importModel, pickerFailed)
    }
}

@Composable
private fun LyricMatchField(matchControls: LyricMatchControls?) {
    if (matchControls == null) return
    val scope = rememberCoroutineScope()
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
                            cand.platformSource?.let { platform ->
                                MusicSourceMark(
                                    selection = musicSourceMarkSelection(platform),
                                    modifier = Modifier.size(20.dp),
                                    transparentBackground = true,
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
                                    if (cand.durationMs > 0L) add(formatLyricDurationCompact(cand.durationMs))
                                    if (cand.hasWords) add("逐字")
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
    val ready = state == AlignmentResources.State.READY || state == AlignmentResources.State.ACTIVE
    if (state == AlignmentResources.State.UNSUPPORTED || (!eligible && !ready &&
        state != AlignmentResources.State.FAILED)) return
    var confirm by remember(state) { mutableStateOf(false) }
    HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
    LyricsSettingsRow("普通话逐字实验") {
        when (state) {
            AlignmentResources.State.CHECKING, AlignmentResources.State.COPYING ->
                Text("校验中", color = SettingsReferenceGlassInk, style = MaterialTheme.typography.bodySmall)
            AlignmentResources.State.ABSENT, AlignmentResources.State.FAILED -> {
                if (resources.downloadable) {
                    Text("下载", Modifier.clickable { resources.download() }.padding(8.dp),
                        color = SettingsReferenceGlassInk, style = MaterialTheme.typography.bodyMedium)
                }
                Text("导入 .sgal", Modifier.clickable(onClick = importModel)
                    .padding(horizontal = 8.dp, vertical = 12.dp).testTag("lyrics_alignment_import"),
                    color = SettingsReferenceGlassInk, style = MaterialTheme.typography.bodyMedium)
            }
            AlignmentResources.State.ACTIVE, AlignmentResources.State.READY -> {
                if (state == AlignmentResources.State.READY) {
                    Text(if (confirm) "确认移除" else "移除", Modifier.clickable {
                        if (confirm) resources.remove() else confirm = true
                    }.padding(horizontal = 8.dp, vertical = 12.dp),
                        color = SettingsReferenceGlassInk, style = MaterialTheme.typography.bodySmall)
                }
                GlassSwitch(checked = state == AlignmentResources.State.ACTIVE, settingsStyle = true,
                    onCheckedChange = resources::enable, modifier = Modifier.testTag("lyrics_alignment_enable")
                        .semantics { contentDescription = "启用本地普通话逐字实验" })
            }
            AlignmentResources.State.UNSUPPORTED -> Unit
        }
    }
    val explanation = when {
        pickerFailed -> "未找到系统文件选择器"
        state == AlignmentResources.State.FAILED -> "模型校验失败，请选择完整的松果中文模型包"
        !eligible -> "本曲保留音源原有歌词"
        ready -> "仅在本机分析可用音频。把握不足时保留整行歌词。"
        else -> "需单独导入松果中文模型。导入后由你开启。"
    }
    val shadowPx = with(LocalDensity.current) { 2.dp.toPx() }
    Text(explanation, Modifier.padding(bottom = 10.dp), style = MaterialTheme.typography.bodySmall.copy(
        shadow = Shadow(Color.Black.copy(alpha = .58f), Offset(0f, shadowPx * .24f), shadowPx)),
        color = SettingsReferenceGlassInk.copy(alpha = .88f))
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
