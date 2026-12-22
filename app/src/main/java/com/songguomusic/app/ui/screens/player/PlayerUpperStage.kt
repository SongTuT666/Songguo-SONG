package com.songguomusic.app.ui.screens.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Transition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.entitlementDeniedPlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.data.model.playbackQualityCap
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.supportsPlaybackQuality
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.lyrics.AcousticLyricTimingRefiner
import com.songguomusic.app.lyrics.AcousticRefinementSummary
import com.songguomusic.app.lyrics.BridgeSong
import com.songguomusic.app.lyrics.CoverSingleLineLyricPreview
import com.songguomusic.app.lyrics.DesktopLyricsQuickControls
import com.songguomusic.app.lyrics.LyricFileCodec
import com.songguomusic.app.lyrics.LyricOffsetSegment
import com.songguomusic.app.lyrics.LyricMatchControls
import com.songguomusic.app.lyrics.LyricRest
import com.songguomusic.app.lyrics.LyricTimeline
import com.songguomusic.app.lyrics.LyricsStage
import com.songguomusic.app.lyrics.PlayerLyricBridge
import com.songguomusic.app.lyrics.PlayerLyricScore
import com.songguomusic.app.lyrics.PlayerTimingControls
import com.songguomusic.app.lyrics.SmoothLyricClock
import com.songguomusic.app.lyrics.VocalGuidedWordTiming
import com.songguomusic.app.lyrics.alignment.AlignedPage
import com.songguomusic.app.lyrics.alignment.DryVocalStemEnhancer
import com.songguomusic.app.lyrics.alignment.rememberAlignedPage
import com.songguomusic.app.player.MutableLyricPlaybackClockSample
import com.songguomusic.app.player.RealAudioStreamInfo
import com.songguomusic.app.ui.components.AudioStreamSpecChip
import com.songguomusic.app.ui.components.CommentListIcon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import com.songguomusic.app.ui.components.NowPlayingQueueStage
import com.songguomusic.app.ui.components.PlaybackMetadataLabel
import com.songguomusic.app.ui.components.PlaybackMusicSourceMark
import com.songguomusic.app.ui.components.PlaybackQualityChip
import com.songguomusic.app.ui.components.PlaybackQualityMenu
import com.songguomusic.app.ui.components.QueueListIcon
import com.songguomusic.app.ui.components.QueuePlayerDragHorizontalOutset
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.clipReorderViewport
import com.songguomusic.app.ui.components.localOrPluginStreamBadge
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.PlaybackMetadataValue
import com.songguomusic.app.ui.motion.PlayerCoverPresentation
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.motionFrameRate
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.motion.rememberPlaybackMetadata
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.screens.catalog.catalogArtistLink
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.visual.emily.DryVocalStemCurveStore
import com.songguomusic.app.visual.emily.PlayerVocalLight
import com.songguomusic.app.visual.emily.VocalCurveEntryPoint
import com.songguomusic.app.visual.emily.rememberSongVocalCurve
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Both player modes use the same sheet. The outgoing list never reads the next song's clock. */
internal data class PlayerLyricSheet(val songKey: String?, val score: PlayerLyricScore?, val loading: Boolean) {
    val document get() = score?.source
    // Presentation-only values, read on exit. Never observe the per-word clock in composition.
    var lastIndex = -1
    var lastPositionMs = 0.0
    var lastCoverLine: LyricLine? = null
}

internal class PlayerLyricHandoff(initial: PlayerLyricSheet) {
    var shown by mutableStateOf(initial)
    val travel = Animatable(0f)

    val readTravel = { travel.value }
    fun layer(distance: Dp) = Modifier.graphicsLayer {
        val phase = travel.value.coerceIn(-1f, 1f)
        alpha = 1f - phase * phase
        translationY = distance.toPx() * phase
    }
}

@Composable
internal fun rememberPlayerLyricHandoff(
    request: PlayerLyricSheet, alreadyAudible: Boolean, singleIncoming: Boolean,
): PlayerLyricHandoff {
    val motion = LocalSongMotion.current
    val handoff = remember { PlayerLyricHandoff(request) }
    LaunchedEffect(request, motion, alreadyAudible, singleIncoming) {
        val travel = handoff.travel
        if (alreadyAudible || !motion.animationsEnabled || request.songKey == null || handoff.shown.songKey == null) {
            handoff.shown = request
            travel.snapTo(0f)
            return@LaunchedEffect
        }
        if (handoff.shown != request) {
            // In-place timing upgrade (e.g. cross-source KRC/QRC enrichment) keeps identical rows:
            // swap directly without fading out or sliding the sheet.
            val sameBrowseLayout = request.songKey == handoff.shown.songKey &&
                !request.loading &&
                !handoff.shown.loading &&
                request.score != null &&
                request.score.browseKey == handoff.shown.score?.browseKey
            if (sameBrowseLayout) {
                handoff.shown = request
                if (travel.value != 0f) travel.animateTo(0f, motion.optical(365))
                return@LaunchedEffect
            }
            // The mixed audio continues across a title change even when it lacks separate
            // meters. Wait briefly for the real B sheet, then hand off one readable list
            // at a time. Never guess its position or keep stale text over a loading label.
            val atSplit = singleIncoming && request.songKey != handoff.shown.songKey
            if (atSplit && request.loading) delay(motion.delayMillis(65).toLong())
            val seamless = atSplit && !request.loading && !request.document?.lines.isNullOrEmpty() &&
                !handoff.shown.document?.lines.isNullOrEmpty() && abs(travel.value) < .64f
            val edge = if (seamless) .64f else 1f
            // A fast skip interrupts at the current opacity, without stacking extra lists.
            val remaining = edge - abs(travel.value)
            if (remaining > 0f) {
                travel.animateTo(if (travel.value > 0f) edge else -edge, motion.optical((165 * remaining).toInt()))
            }
            // A cache hit can arrive a frame after the song. Suppress transient "loading" labels.
            if (request.loading) delay(motion.delayMillis(145).toLong())
            handoff.shown = request
            travel.snapTo(edge)
        }
        if (travel.value != 0f) travel.animateTo(0f, motion.optical(365))
    }
    return handoff
}

internal fun actualPlaybackQualityForUi(song: Song?): PlaybackQuality? =
    song?.resolvedPlaybackQuality

/**
 * Isolated upper-stage host owning lyrics clock, acoustic/stem alignment, queue stage,
 * full-screen lyrics stage, and artwork song info row so lyric/alignment/stream updates
 * never recompose the outer `NowPlayingScreen` backdrop, gesture layer, or transport footer.
 */
@Composable
internal fun PlayerUpperStageHost(
    song: Song?,
    palette: List<Color>,
    playerGlassColor: Color,
    upperStage: PlayerUpperStage,
    upperStageTransition: Transition<PlayerUpperStage>,
    homeBackgroundProgress: State<Float>,
    overlayBlocksLyrics: Boolean,
    qualityMenuOpen: Boolean,
    onQualityMenuChange: (Boolean) -> Unit,
    onUpperStageChange: (PlayerUpperStage) -> Unit,
    onOpenCommentsFromButton: () -> Unit,
    commentsButtonSourceKey: String,
    playerCoordinates: Array<LayoutCoordinates?>,
    coverPresentation: PlayerCoverPresentation?,
    lyricsFooter: LyricsFooterGeometry?,
    nativeTopInPlayer: (LayoutCoordinates) -> Float,
    lyricsFooterOffset: () -> Offset,
    onSongInformationTopChanged: (Float) -> Unit,
    viewModel: NowPlayingViewModel,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    val queueTransitionOffsetPx = with(LocalDensity.current) { 12.dp.roundToPx() }
    val showLyrics = upperStage == PlayerUpperStage.LYRICS

    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val positionState = viewModel.positionMs.collectAsStateWithLifecycle()
    val durationMs by viewModel.durationMs.collectAsStateWithLifecycle()
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
    val lyricsSongKey = song?.stableKey
    val lyricsMatchSong = lyricsState.songKey == lyricsSongKey
    val score = lyricsState.score.takeIf { lyricsMatchSong }
    val lyrics = score?.source
    val lyricsLoading = lyricsSongKey != null && (!lyricsMatchSong || lyricsState.loading)
    val lyricsEnrichmentPending = lyricsMatchSong && lyricsState.enrichmentPending
    val acousticLyricRefinementEnabled by viewModel.acousticLyricRefinementEnabled.collectAsStateWithLifecycle()
    val dryVocalEnhancementEnabled by viewModel.dryVocalLyricEnhancementEnabled.collectAsStateWithLifecycle()
    val dryVocalRev by DryVocalStemCurveStore.revision.collectAsStateWithLifecycle()
    val appContext = LocalContext.current.applicationContext
    val globalOffset by viewModel.lyricsOffsetMs.collectAsStateWithLifecycle()
    val trackTiming by viewModel.playerTiming.collectAsStateWithLifecycle()
    val trackSegmentsPair by viewModel.playerTimingSegments.collectAsStateWithLifecycle()
    val trackOffset = if (trackTiming.first == lyricsSongKey) trackTiming.second else 0L
    val trackSegments = if (trackSegmentsPair.first == lyricsSongKey) trackSegmentsPair.second else emptyList()
    val lyricOffsetMs = globalOffset + trackOffset
    val realAudioStreamInfo by viewModel.realAudioStreamInfo.collectAsStateWithLifecycle()
    val activeStreamInfo = realAudioStreamInfo?.takeIf { it.songKey == song?.stableKey }

    val lyricsLifecycle = LocalLifecycleOwner.current.lifecycle
    val lyricsLifecycleState by lyricsLifecycle.currentStateAsState()
    // Gate on Activity RESUMED lifecycle rather than transient LocalWindowInfo.isWindowFocused:
    // system overlays like ColorOS screenshot preview, volume HUD, or notification pills steal
    // window focus for 3-5 s while the lyrics page remains fully visible — previously dropping
    // the 120 Hz lyric clock to 2 fps and resetting SongVocalCurve mid-song.
    val lyricsResumed = lyricsLifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val visibleLyrics = showLyrics && lyricsResumed && !overlayBlocksLyrics
    val visibleCoverLyric = upperStage == PlayerUpperStage.ARTWORK && lyricsResumed &&
        !overlayBlocksLyrics && !lyrics?.lines.isNullOrEmpty() && !lyricsLoading
    val bridgeScope = rememberCoroutineScope()
    val bridge = remember(viewModel) { PlayerLyricBridge(bridgeScope, viewModel::loadBridgeSong) }
    val readLyricFrames = visibleLyrics && isPlaying &&
        bridge.needsClock(lyricsSongKey, !lyrics?.lines.isNullOrEmpty(), lyricsLoading)
    val readCoverLyricFrames = visibleCoverLyric && isPlaying
    val readClockFrames = readLyricFrames || readCoverLyricFrames
    val canAlign = showLyrics && score?.canAlign == true
    val lighting = rememberSongVocalCurve(
        song,
        (visibleLyrics || visibleCoverLyric) && !lyrics?.lines.isNullOrEmpty(),
        canAlign,
        illumination = motion.spatialMotionEnabled || acousticLyricRefinementEnabled,
    )
    val curveBlend = remember(lyricsSongKey) { Animatable(0f) }
    LaunchedEffect(lighting, curveBlend) {
        curveBlend.snapTo(0f)
        if (lighting != null) curveBlend.animateTo(1f, motion.optical(320))
    }
    val latestGlobal by rememberUpdatedState(globalOffset)
    LaunchedEffect(readLyricFrames, bridge, lyricsSongKey) {
        if (!readLyricFrames) bridge.clear()
    }
    DisposableEffect(viewModel, readClockFrames) {
        if (readClockFrames) {
            viewModel.acquireWordTimedLyricsClock()
            onDispose { viewModel.releaseWordTimedLyricsClock() }
        } else {
            onDispose {}
        }
    }
    val lyricClock = remember(lyricsSongKey, readClockFrames) { SmoothLyricClock() }
    val lyricFramePositionExact = remember(lyricsSongKey, readClockFrames) {
        mutableDoubleStateOf(viewModel.positionMs.value.toDouble())
    }
    // Discrete boundary-driven clock for composition/timeline consumers (focus, active row set,
    // cover lyric index, interlude): stays silent between lyric boundaries so 120 Hz singing frames
    // invalidate ONLY draw-phase word illumination, not the Recomposer.
    val lyricFramePositionDiscrete = remember(lyricsSongKey, readClockFrames) {
        mutableLongStateOf(viewModel.positionMs.value)
    }
    val lyricPositionExactMs = remember(readClockFrames, lyricFramePositionExact, lyricOffsetMs, positionState) {
        {
            val position = if (readClockFrames) lyricFramePositionExact.doubleValue else positionState.value.toDouble()
            (position + lyricOffsetMs.toDouble()).coerceAtLeast(0.0)
        }
    }
    val lyricPositionMs = remember(readClockFrames, lyricFramePositionDiscrete, lyricOffsetMs, positionState) {
        {
            val position = if (readClockFrames) lyricFramePositionDiscrete.longValue else positionState.value
            (position + lyricOffsetMs).coerceAtLeast(0L)
        }
    }
    val alignment = rememberAlignedPage(
        song, score?.document, lighting?.curve, lyricPositionMs,
        canAlign && visibleLyrics && lyricsSongKey == song?.stableKey,
        allowNewWork = bridge.rows == null,
    )
    val stemModelInstalled = remember(appContext, showLyrics) {
        DryVocalStemEnhancer.isStemModelInstalled(appContext)
    }
    LaunchedEffect(
        song?.stableKey,
        score?.document,
        lighting?.curve,
        visibleLyrics,
        acousticLyricRefinementEnabled,
        dryVocalEnhancementEnabled,
        stemModelInstalled,
    ) {
        val activeSong = song ?: return@LaunchedEffect
        val doc = score?.document ?: return@LaunchedEffect
        val baseCurve = lighting?.curve ?: return@LaunchedEffect
        if (!visibleLyrics || !acousticLyricRefinementEnabled || !dryVocalEnhancementEnabled || !stemModelInstalled) {
            return@LaunchedEffect
        }
        val vocalCurveService = runCatching {
            EntryPointAccessors.fromApplication(
                appContext,
                VocalCurveEntryPoint::class.java,
            ).songVocalCurveService()
        }.getOrNull() ?: return@LaunchedEffect
        delay(2_500L)
        DryVocalStemEnhancer.enhanceIfEligible(
            context = appContext,
            song = activeSong,
            document = doc,
            curve = baseCurve,
            vocalCurveService = vocalCurveService,
        )
    }
    // Layer 2 (50 Hz Acoustic Refiner for native/CTC lyrics) + Layer 3 (Onset + Sustain DP fallback
    // for remaining line-only / estimated lines), computed off the Main thread on Dispatchers.Default
    // so 120 Hz singing frames never stutter when vocal telemetry arrives.
    val acousticAndFallback by produceState<
        Pair<AlignedPage?, Pair<AlignedPage, AcousticRefinementSummary>?>
    >(
        initialValue = alignment to null,
        keys = arrayOf(
            score, alignment, lighting?.curve, durationMs, song?.durationMs,
            lyricsEnrichmentPending, acousticLyricRefinementEnabled,
            dryVocalEnhancementEnabled, dryVocalRev, trackSegments,
        ),
    ) {
        val doc = score?.document
        if (doc == null || lyricsEnrichmentPending) {
            value = alignment to null
            return@produceState
        }
        if (value.first?.original !== doc) {
            value = alignment to null
        }
        val trackDur = durationMs.takeIf { it > 0L } ?: song?.durationMs ?: 0L
        val curve = if (dryVocalEnhancementEnabled) {
            DryVocalStemCurveStore.enhance(song?.stableKey, lighting?.curve)
        } else {
            lighting?.curve
        }
        val baseDisplay = alignment?.takeIf { it.original === doc }?.display ?: doc
        val computed = withContext(Dispatchers.Default) {
            val refinedPair = if (acousticLyricRefinementEnabled && curve != null) {
                AcousticLyricTimingRefiner.buildOverlay(
                    original = doc,
                    baseDisplay = baseDisplay,
                    curve = curve,
                    trackDurationMs = trackDur,
                )
            } else null
            val afterRefinePage = refinedPair?.first ?: alignment
            val afterRefineDisplay = afterRefinePage?.takeIf { it.original === doc }?.display ?: doc
            val fallbackPage = VocalGuidedWordTiming.buildOverlay(
                original = doc,
                baseDisplay = afterRefineDisplay,
                curve = curve,
                trackDurationMs = trackDur,
            )
            val preSegmentPage = fallbackPage ?: afterRefinePage
            val finalPage = if (trackSegments.isNotEmpty()) {
                val srcDisplay = preSegmentPage?.takeIf { it.original === doc }?.display ?: doc
                val shiftedDoc = LyricFileCodec.applyTimingSegments(srcDisplay, trackSegments)
                if (shiftedDoc !== srcDisplay) {
                    AlignedPage(
                        original = doc,
                        display = shiftedDoc,
                        timeline = LyricTimeline(shiftedDoc),
                        commitBeforeMs = Long.MAX_VALUE,
                        changed = IntArray(shiftedDoc.lines.size) { it },
                    )
                } else preSegmentPage
            } else preSegmentPage
            finalPage to refinedPair
        }
        value = computed
    }
    val effectiveAlignment = acousticAndFallback.first?.takeIf { it.original === score?.document } ?: alignment
    val acousticRefinementPair = acousticAndFallback.second?.takeIf { it.first.original === score?.document }
    val acousticSummaryBadge = acousticRefinementPair?.second?.compactBadge()
    var publishedRefinedForSong by remember(lyricsSongKey) { mutableStateOf(false) }
    LaunchedEffect(lyricsSongKey, acousticRefinementPair, trackSegments, effectiveAlignment) {
        val key = lyricsSongKey ?: return@LaunchedEffect
        val effectiveDoc = effectiveAlignment?.takeIf { it.original === score?.document }?.display
            ?: score?.document
            ?: return@LaunchedEffect
        val hasAcousticChange = acousticRefinementPair?.second?.changed == true
        if (hasAcousticChange || trackSegments.isNotEmpty()) {
            viewModel.publishRefinedSystemLyrics(key, effectiveDoc)
            publishedRefinedForSong = true
        } else if (publishedRefinedForSong) {
            viewModel.publishRefinedSystemLyrics(key, effectiveDoc)
            publishedRefinedForSong = false
        }
    }
    val bridgeSong = remember(score, trackOffset, trackTiming.first, lyricsSongKey, showLyrics, effectiveAlignment) {
        if (showLyrics && score != null && trackTiming.first == lyricsSongKey) {
            BridgeSong(score, trackOffset, effectiveAlignment)
        } else null
    }
    val coverLyricDoc = remember(score, effectiveAlignment) {
        effectiveAlignment?.takeIf { it.original === score?.document }?.display ?: score?.document ?: score?.source
    }
    val coverLyricTimeline = remember(score, effectiveAlignment) {
        effectiveAlignment?.takeIf { it.original === score?.document }?.timeline ?: score?.timeline
    }
    val latestTimeline by rememberUpdatedState(coverLyricTimeline)
    val latestLyricOffsetMs by rememberUpdatedState(lyricOffsetMs)
    val latestSong by rememberUpdatedState(bridgeSong)
    val latestSampleBridge by rememberUpdatedState(readLyricFrames)
    LaunchedEffect(viewModel, lyricsLifecycle, lyricsSongKey, readClockFrames) {
        if (readClockFrames && lyricsSongKey != null) {
            lyricsLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                lyricClock.reset()
                val sample = MutableLyricPlaybackClockSample()
                var lastTimeline: LyricTimeline? = null
                var lastOffset = Long.MIN_VALUE
                var boundStart = Long.MAX_VALUE
                var boundEnd = Long.MIN_VALUE
                while (true) {
                    withFrameNanos { frameNanos ->
                        if (viewModel.readLyricPlaybackClockSample(lyricsSongKey, sample)) {
                            if (latestSampleBridge && viewModel.shouldSampleBridge(bridge)) {
                                viewModel.sampleBridge(
                                    bridge,
                                    lyricsSongKey,
                                    latestSong,
                                    latestGlobal,
                                    sample.isActuallyPlaying,
                                )
                            }
                            val exact = lyricClock.sample(
                                frameNanos = frameNanos,
                                rawPositionMs = sample.positionMs,
                                isPlaying = sample.isActuallyPlaying,
                                playbackSpeed = sample.playbackSpeed,
                                isBuffering = sample.isBuffering,
                                seekRevision = sample.seekRevision,
                            )
                            lyricFramePositionExact.doubleValue = exact
                            val tl = latestTimeline
                            val off = latestLyricOffsetMs
                            val shifted = (exact + off.toDouble()).toLong().coerceAtLeast(0L)
                            if (tl == null) {
                                val rawMs = exact.toLong()
                                if (abs(rawMs - lyricFramePositionDiscrete.longValue) >= 120L) {
                                    lyricFramePositionDiscrete.longValue = rawMs
                                }
                            } else if (tl !== lastTimeline || off != lastOffset || shifted < boundStart || shifted >= boundEnd) {
                                lastTimeline = tl
                                lastOffset = off
                                val idx = tl.intervalIndexAt(shifted)
                                boundStart = tl.intervalStartMs(idx)
                                var nextEnd = tl.intervalEndMs(idx)
                                val rest = tl.stateAtIndex(idx).interludeState
                                if (rest != null && rest.kind != LyricRest.END) {
                                    val preEntryAt = (rest.endMs - 1_550L).coerceAtLeast(0L)
                                    if (shifted < preEntryAt && preEntryAt < nextEnd) nextEnd = preEntryAt
                                    val dotStep = if ((rest.endMs - 900L) - shifted in 0L..650L || shifted - rest.startMs <= 460L) 16L else 33L
                                    if (shifted + dotStep < nextEnd) nextEnd = shifted + dotStep
                                }
                                boundEnd = nextEnd
                                lyricFramePositionDiscrete.longValue = exact.toLong()
                            }
                        }
                    }
                }
            }
        }
    }
    val currentLyricIndexState = remember(coverLyricDoc, coverLyricTimeline, lyricPositionMs) {
        derivedStateOf(structuralEqualityPolicy()) {
            val pos = lyricPositionMs()
            val tl = coverLyricTimeline
            if (tl != null) {
                val st = tl.at(pos)
                st.voiceIndex ?: st.activeLineIndices.firstOrNull { idx ->
                    coverLyricDoc?.lines?.getOrNull(idx)?.let { !it.isBackground && it.text.isNotBlank() } == true
                } ?: st.focusIndex.takeIf { it >= 0 } ?: -1
            } else {
                coverLyricDoc?.indexAt(pos) ?: -1
            }
        }
    }
    val lyricsLoadingLabel = stringResource(R.string.lyrics_loading)
    val noLyricsLabel = stringResource(R.string.no_lyrics)
    val lyricRequest = remember(lyricsSongKey, score, lyricsLoading) {
        PlayerLyricSheet(lyricsSongKey, score, lyricsLoading).apply {
            lastPositionMs = Snapshot.withoutReadObservation { lyricPositionExactMs() }
        }
    }
    // Capture once at the ownership change, before the audible bridge is released.
    // B may have been singing for several seconds. Never fade A back in over that voice.
    val alreadyAudible = remember(lyricsSongKey, bridge) { bridge.heardIncoming(lyricsSongKey) }
    val singleIncoming = remember(lyricsSongKey, bridge) { bridge.singleIncoming(lyricsSongKey) }
    val lyricHandoff = rememberPlayerLyricHandoff(lyricRequest, alreadyAudible, singleIncoming)

    upperStageTransition.AnimatedContent(
        transitionSpec = {
            when {
                !initialState.isQueue && targetState.isQueue -> {
                    val enter = fadeIn(
                        animationSpec = motion.fade(),
                    ) + if (motion.spatialMotionEnabled) {
                        slideInVertically(
                            animationSpec = motion.surface(),
                            initialOffsetY = { queueTransitionOffsetPx },
                        )
                    } else {
                        EnterTransition.None
                    }
                    val exit = fadeOut(
                        animationSpec = motion.fade(),
                    )
                    (enter togetherWith exit).using(null)
                }

                initialState.isQueue && !targetState.isQueue -> {
                    val enter = fadeIn(
                        animationSpec = motion.fade(),
                    )
                    val exit = fadeOut(
                        animationSpec = motion.fade(),
                    ) + if (motion.spatialMotionEnabled) {
                        slideOutVertically(
                            animationSpec = motion.surface(),
                            targetOffsetY = { queueTransitionOffsetPx },
                        )
                    } else {
                        ExitTransition.None
                    }
                    (enter togetherWith exit).using(null)
                }

                // Keep only one readable text plane on the way back. The
                // diffuse artwork holds until the large lyrics leave.
                initialState == PlayerUpperStage.LYRICS && targetState == PlayerUpperStage.ARTWORK -> (
                    fadeIn(motion.optical(ArtworkReturnMillis, delayMillis = LyricsExitMillis)) togetherWith
                        fadeOut(motion.optical(LyricsExitMillis))
                    ).using(null)

                !initialState.isQueue && !targetState.isQueue && initialState != targetState -> (
                    fadeIn(motion.optical(LyricsArtworkBlendMillis)) togetherWith
                        fadeOut(motion.optical(LyricsArtworkBlendMillis))
                    ).using(null)

                else -> (EnterTransition.None togetherWith ExitTransition.None).using(null)
            }
        },
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (upperStageTransition.currentState.isQueue || upperStageTransition.targetState.isQueue) {
                    Modifier.clipReorderViewport(QueuePlayerDragHorizontalOutset)
                } else Modifier.clipToBounds(),
            ),
    ) { targetStage ->
        val sheet = if (alreadyAudible) lyricRequest else lyricHandoff.shown
        val live = sheet == lyricRequest
        when {
            targetStage.isQueue -> {
                val queue by viewModel.queue.collectAsStateWithLifecycle()
                val favoriteFrame = viewModel.favoriteFrame.collectAsStateWithLifecycle().value
                val currentIndex by viewModel.currentQueuePosition.collectAsStateWithLifecycle()
                val playbackControlShowsPause = viewModel.playbackControlShowsPause.collectAsStateWithLifecycle()
                NowPlayingQueueStage(
                    queue = queue,
                    currentIndex = currentIndex,
                    isPlaying = isPlaying,
                    playbackControlShowsPause = playbackControlShowsPause.value,
                    barColor = playerGlassColor,
                    favoriteKeys = favoriteFrame.known,
                    onPauseToggle = viewModel::togglePlayAt,
                    onToggleFavorite = { track -> favoriteFrame[track]?.let { viewModel.toggleQueueFavorite(track, it) } },
                    onRemove = { viewModel.removeAt(it) },
                    onMove = viewModel::moveAt,
                    onDismiss = {
                        onUpperStageChange(
                            when (targetStage) {
                                PlayerUpperStage.QUEUE_FROM_LYRICS -> PlayerUpperStage.LYRICS
                                else -> PlayerUpperStage.ARTWORK
                            },
                        )
                    },
                    modifier = Modifier.fillMaxSize().testTag("player_queue_stage"),
                )
            }

            targetStage == PlayerUpperStage.LYRICS -> {
                PlayerLyricsStageContent(
                    song = song,
                    palette = palette,
                    playerGlassColor = playerGlassColor,
                    activeStreamInfo = activeStreamInfo,
                    showLyrics = showLyrics,
                    visibleLyrics = visibleLyrics,
                    isPlaying = isPlaying,
                    readLyricFrames = readLyricFrames,
                    upperStageTransitionRunning = { upperStageTransition.isRunning },
                    homeBackgroundProgress = homeBackgroundProgress,
                    lyricsFooter = lyricsFooter,
                    nativeTopInPlayer = nativeTopInPlayer,
                    lyricsFooterOffset = lyricsFooterOffset,
                    sheet = sheet,
                    lyricRequest = lyricRequest,
                    live = live,
                    singleIncoming = singleIncoming,
                    lyricHandoff = lyricHandoff,
                    lyricsSongKey = lyricsSongKey,
                    canAlign = canAlign,
                    globalOffset = globalOffset,
                    trackOffset = trackOffset,
                    lyricOffsetMs = lyricOffsetMs,
                    trackSegments = trackSegments,
                    acousticLyricRefinementEnabled = acousticLyricRefinementEnabled,
                    acousticSummaryBadge = acousticSummaryBadge,
                    stemModelInstalled = stemModelInstalled,
                    dryVocalEnhancementEnabled = dryVocalEnhancementEnabled,
                    dryVocalRev = dryVocalRev,
                    effectiveAlignment = effectiveAlignment,
                    coverLyricDoc = coverLyricDoc,
                    coverLyricTimeline = coverLyricTimeline,
                    bridge = bridge,
                    lighting = lighting,
                    curveBlend = curveBlend,
                    lyricClock = lyricClock,
                    lyricFramePositionExact = lyricFramePositionExact,
                    lyricFramePositionDiscrete = lyricFramePositionDiscrete,
                    lyricPositionMs = lyricPositionMs,
                    lyricPositionExactMs = lyricPositionExactMs,
                    onUpperStageChange = onUpperStageChange,
                    viewModel = viewModel,
                )
            }

            else -> {
                PlayerArtworkInfoBranch(
                    song = song,
                    playerGlassColor = playerGlassColor,
                    activeStreamInfo = activeStreamInfo,
                    sheet = sheet,
                    live = live,
                    lyricHandoff = lyricHandoff,
                    coverLyricDoc = coverLyricDoc,
                    currentLyricIndexState = currentLyricIndexState,
                    lyricPositionExactMs = lyricPositionExactMs,
                    lyricsLoadingLabel = lyricsLoadingLabel,
                    noLyricsLabel = noLyricsLabel,
                    qualityMenuOpen = qualityMenuOpen,
                    onQualityMenuChange = onQualityMenuChange,
                    onOpenCommentsFromButton = onOpenCommentsFromButton,
                    commentsButtonSourceKey = commentsButtonSourceKey,
                    onOpenQueue = {
                        onQualityMenuChange(false)
                        onUpperStageChange(PlayerUpperStage.QUEUE_FROM_ARTWORK)
                    },
                    playerCoordinates = playerCoordinates,
                    coverPresentation = coverPresentation,
                    onSongInformationTopChanged = onSongInformationTopChanged,
                    viewModel = viewModel,
                )
            }
        }
    }
}

@Composable
private fun PlayerLyricsStageContent(
    song: Song?,
    palette: List<Color>,
    playerGlassColor: Color,
    activeStreamInfo: RealAudioStreamInfo?,
    showLyrics: Boolean,
    visibleLyrics: Boolean,
    isPlaying: Boolean,
    readLyricFrames: Boolean,
    upperStageTransitionRunning: () -> Boolean,
    homeBackgroundProgress: State<Float>,
    lyricsFooter: LyricsFooterGeometry?,
    nativeTopInPlayer: (LayoutCoordinates) -> Float,
    lyricsFooterOffset: () -> Offset,
    sheet: PlayerLyricSheet,
    lyricRequest: PlayerLyricSheet,
    live: Boolean,
    singleIncoming: Boolean,
    lyricHandoff: PlayerLyricHandoff,
    lyricsSongKey: String?,
    canAlign: Boolean,
    globalOffset: Long,
    trackOffset: Long,
    lyricOffsetMs: Long,
    trackSegments: List<LyricOffsetSegment>,
    acousticLyricRefinementEnabled: Boolean,
    acousticSummaryBadge: String?,
    stemModelInstalled: Boolean,
    dryVocalEnhancementEnabled: Boolean,
    dryVocalRev: Long,
    effectiveAlignment: AlignedPage?,
    coverLyricDoc: LyricDocument?,
    coverLyricTimeline: LyricTimeline?,
    bridge: PlayerLyricBridge,
    lighting: PlayerVocalLight?,
    curveBlend: Animatable<Float, *>,
    lyricClock: SmoothLyricClock,
    lyricFramePositionExact: androidx.compose.runtime.MutableDoubleState,
    lyricFramePositionDiscrete: androidx.compose.runtime.MutableLongState,
    lyricPositionMs: () -> Long,
    lyricPositionExactMs: () -> Double,
    onUpperStageChange: (PlayerUpperStage) -> Unit,
    viewModel: NowPlayingViewModel,
) {
    val motion = LocalSongMotion.current
    val showLyricsTranslation by viewModel.showLyricsTranslation.collectAsStateWithLifecycle()
    val lyricsSubtitleMode by viewModel.lyricsSubtitleMode.collectAsStateWithLifecycle()
    val lyricFontSizeSp by viewModel.lyricsFontSizeSp.collectAsStateWithLifecycle()

    val lyricsCrop = if (lyricsFooter == null) Modifier else Modifier
        .onGloballyPositioned { lyricsFooter.lyricStageTopPx = nativeTopInPlayer(it) }
        .drawWithContent {
            val offset = lyricsFooterOffset().y
            if (offset == 0f) {
                drawContent()
            } else {
                // Keep title and artwork above the protected floor.
                val limit = lyricsFooter.footerTopPx + offset - lyricsFooter.lyricStageTopPx
                clipRect(bottom = limit.coerceIn(0f, size.height)) {
                    this@drawWithContent.drawContent()
                }
            }
        }
    Box(
        Modifier
            .fillMaxSize()
            .motionFrameRate { (readLyricFrames && motion.animationsEnabled) || upperStageTransitionRunning() }
            .then(lyricsCrop),
    ) {
        val sheetPosition = remember(sheet, live, lyricPositionExactMs) {
            {
                if (live) sheet.lastPositionMs = lyricPositionExactMs()
                sheet.lastPositionMs
            }
        }
        val sheetPositionMs = remember(sheet, live, lyricPositionMs) {
            {
                if (live) lyricPositionMs() else sheet.lastPositionMs.toLong()
            }
        }
        val dryVocalBadge = remember(lyricsSongKey, dryVocalRev, live) {
            if (!live || lyricsSongKey == null) null
            else DryVocalStemCurveStore.publishedCount(lyricsSongKey)
                .takeIf { it > 0 }
                ?.let { "已融合 SCNet 人声干声（$it 段）" }
        }
        val timingControls = remember(
            globalOffset, live, canAlign, lyricsSongKey, viewModel,
            acousticLyricRefinementEnabled, acousticSummaryBadge,
            stemModelInstalled, dryVocalEnhancementEnabled, dryVocalBadge,
            trackSegments, sheet, coverLyricDoc, coverLyricTimeline,
            lyricPositionMs, lyricPositionExactMs,
        ) {
            PlayerTimingControls(
                globalMs = globalOffset,
                canAlign = live && canAlign,
                acousticRefinementEnabled = acousticLyricRefinementEnabled,
                acousticSummaryBadge = if (live) acousticSummaryBadge else null,
                onAcousticRefinementChange = viewModel::setAcousticLyricRefinementEnabled,
                dryVocalStemAvailable = stemModelInstalled,
                dryVocalEnhancementEnabled = dryVocalEnhancementEnabled,
                dryVocalActiveBadge = dryVocalBadge,
                onDryVocalEnhancementChange = viewModel::setDryVocalLyricEnhancementEnabled,
                segments = if (live) trackSegments else emptyList(),
                currentLineAnchorMs = {
                    val nowMs = lyricPositionMs()
                    val baseDoc = sheet.score?.document
                    val baseTimeline = sheet.score?.timeline
                    if (baseDoc != null && baseTimeline != null && baseDoc.lines.isNotEmpty()) {
                        val focusIdx = baseTimeline.at(nowMs).focusIndex.coerceIn(baseDoc.lines.indices)
                        baseDoc.lines[focusIdx].sungStartMs
                    } else nowMs
                },
                adjustSegment = if (live && lyricsSongKey != null) {
                    { fromTimeMs, delta ->
                        viewModel.adjustTrackLyricSegment(lyricsSongKey, fromTimeMs, delta)
                    }
                } else null,
                clearSegments = if (live && lyricsSongKey != null) {
                    { viewModel.clearTrackLyricSegments(lyricsSongKey) }
                } else null,
                livePreviewLine = if (live) {
                    {
                        val now = lyricPositionMs()
                        val doc = coverLyricDoc
                        val tl = coverLyricTimeline
                        if (doc != null && tl != null && doc.lines.isNotEmpty()) {
                            val st = tl.at(now)
                            doc.lines.getOrNull(st.voiceIndex ?: st.focusIndex)
                        } else null
                    }
                } else null,
                livePreviewPositionExactMs = if (live) lyricPositionExactMs else null,
            ) { global, delta ->
                if (global) viewModel.adjustPlayerTiming(null, delta)
                else if (live && lyricsSongKey != null) viewModel.adjustPlayerTiming(lyricsSongKey, delta)
            }
        }
        // Lightweight real-time PCM vocal-energy breathing fallback while the separated
        // 50 Hz SongVocalCurve is still warming up; automatically unsubscribes once curve is ready.
        val livePcmVocalGain = remember(lyricsSongKey) { floatArrayOf(1f) }
        LaunchedEffect(visibleLyrics, isPlaying, lighting == null, lyricsSongKey) {
            if (!visibleLyrics || !isPlaying || lighting != null) {
                livePcmVocalGain[0] = 1f
                return@LaunchedEffect
            }
            viewModel.audioEnergyFeatures.collect { features ->
                val e = features.energy.coerceIn(0f, 1f)
                val target = 0.88f + 0.36f * e
                livePcmVocalGain[0] += (target - livePcmVocalGain[0]) * 0.22f
            }
        }
        val vocalGainReader = remember(lighting, curveBlend, live, lyricOffsetMs, livePcmVocalGain) {
            { positionMs: Double ->
                if (!live) {
                    1f
                } else if (lighting == null) {
                    livePcmVocalGain[0]
                } else {
                    val blend = curveBlend.value.coerceIn(0f, 1f)
                    val fallback = livePcmVocalGain[0]
                    val stem = lighting.light(positionMs - lyricOffsetMs)
                    fallback + (stem - fallback) * blend
                }
            }
        }
        val onLyricSeek = remember(sheet, lyricRequest, viewModel, lyricFramePositionExact, lyricFramePositionDiscrete, lyricClock) {
            { targetMs: Long ->
                if (sheet == lyricRequest && sheet.songKey == viewModel.currentSong.value?.stableKey) {
                    // Snap the lyric clock immediately so browse-tap exit never jumps back 1 frame.
                    lyricClock.reset()
                    lyricFramePositionExact.doubleValue = targetMs.toDouble()
                    lyricFramePositionDiscrete.longValue = targetMs
                    viewModel.seekTo(targetMs)
                }
            }
        }
        val lyricMatchMode by viewModel.lyricMatchModeLabel.collectAsStateWithLifecycle()
        val lyricMatchSource by viewModel.lyricMatchActiveSource.collectAsStateWithLifecycle()
        val matchControls = remember(
            song?.stableKey, song?.title, song?.displayArtist,
            lyricMatchMode, lyricMatchSource, viewModel, coverLyricDoc, lyricOffsetMs,
        ) {
            val boundKey = song?.stableKey
            val exportTitle = song?.title.orEmpty()
            val exportArtist = song?.displayArtist.orEmpty()
            LyricMatchControls(
                songKey = boundKey.orEmpty(),
                modeLabel = lyricMatchMode,
                activeSource = lyricMatchSource,
                onSearch = { query -> viewModel.searchLyricMatchCandidates(boundKey, query) },
                onSelect = { id, cand -> viewModel.selectLyricMatchCandidate(boundKey, id, cand) },
                onImportLyrics = { rawText, fileName ->
                    viewModel.importExternalLyrics(boundKey, rawText, fileName)
                },
                onBuildExportTtml = {
                    val exportDoc = coverLyricDoc?.takeIf { it.lines.isNotEmpty() }
                    if (exportDoc == null) null else {
                        val safeName = exportTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "lyrics" }
                        "$safeName.ttml" to LyricFileCodec.exportDocumentAsTtml(
                            document = exportDoc,
                            title = exportTitle,
                            artist = exportArtist,
                            netOffsetMs = lyricOffsetMs,
                        )
                    }
                },
                onBuildExportLrc = {
                    val exportDoc = coverLyricDoc?.takeIf { it.lines.isNotEmpty() }
                    if (exportDoc == null) null else {
                        val safeName = exportTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "lyrics" }
                        "$safeName.lrc" to LyricFileCodec.exportDocumentAsLrc(
                            document = exportDoc,
                            title = exportTitle,
                            artist = exportArtist,
                            netOffsetMs = lyricOffsetMs,
                        )
                    }
                },
            )
        }
        val desktopLyricsCfg by viewModel.desktopLyricsConfig.collectAsStateWithLifecycle()
        val desktopLyricsControls = remember(desktopLyricsCfg.enabled, desktopLyricsCfg.locked, viewModel) {
            DesktopLyricsQuickControls(
                enabled = desktopLyricsCfg.enabled,
                locked = desktopLyricsCfg.locked,
                onToggleEnabled = viewModel::setDesktopLyricsEnabled,
                onUnlock = { viewModel.setDesktopLyricsLocked(false) },
                onPermissionRechecked = viewModel::onDesktopLyricsPermissionRechecked,
            )
        }
        LyricsStage(
            song = song,
            score = sheet.score,
            alignment = effectiveAlignment.takeIf { live },
            timing = timingControls,
            bridge = bridge,
            vocalGain = vocalGainReader,
            matchControls = matchControls,
            desktopLyricsControls = desktopLyricsControls,
            audioEnergyFlow = viewModel.audioEnergyFeatures,
            paletteColors = palette,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                val hidden = 1f - homeBackgroundProgress.value.coerceIn(0f, 1f)
                translationY = 18.dp.toPx() * hidden
                scaleX = 1f - .025f * hidden
                scaleY = scaleX
            },
            bodyModifier = lyricHandoff.layer(if (singleIncoming) 16.dp else 32.dp),
            trackTravel = lyricHandoff.readTravel,
            bodySongKey = sheet.songKey,
            loading = sheet.loading,
            settingsEnabled = showLyrics,
            offsetMs = trackOffset,
            fontSizeSp = lyricFontSizeSp,
            showTranslation = showLyricsTranslation,
            subtitleMode = lyricsSubtitleMode,
            glassColor = playerGlassColor,
            realStreamInfo = activeStreamInfo,
            onSeek = onLyricSeek,
            onFontSizeChange = viewModel::setLyricsFontSizeSp,
            onShowTranslationChange = viewModel::setShowLyricsTranslation,
            onSubtitleModeChange = viewModel::setLyricsSubtitleMode,
            onOpenQueue = {
                onUpperStageChange(PlayerUpperStage.QUEUE_FROM_LYRICS)
            },
            onRequestArtwork = {
                onUpperStageChange(PlayerUpperStage.ARTWORK)
            },
            isPlaying = live && isPlaying && visibleLyrics,
            lyricPositionMs = sheetPositionMs,
            lyricPositionExactMs = sheetPosition,
        )
    }
}

/**
 * Isolated Artwork info branch: reads `qualitySwitching` / `neteaseSvipActive` only here,
 * and pushes `currentLyricIndexState.value` into a dedicated single-line slot so lyric line
 * transitions never recompose title/artist/marquee/VIP/quality menu/comment button.
 */
@Composable
private fun PlayerArtworkInfoBranch(
    song: Song?,
    playerGlassColor: Color,
    activeStreamInfo: RealAudioStreamInfo?,
    sheet: PlayerLyricSheet,
    live: Boolean,
    lyricHandoff: PlayerLyricHandoff,
    coverLyricDoc: LyricDocument?,
    currentLyricIndexState: State<Int>,
    lyricPositionExactMs: () -> Double,
    lyricsLoadingLabel: String,
    noLyricsLabel: String,
    qualityMenuOpen: Boolean,
    onQualityMenuChange: (Boolean) -> Unit,
    onOpenCommentsFromButton: () -> Unit,
    commentsButtonSourceKey: String,
    onOpenQueue: () -> Unit,
    playerCoordinates: Array<LayoutCoordinates?>,
    coverPresentation: PlayerCoverPresentation?,
    onSongInformationTopChanged: (Float) -> Unit,
    viewModel: NowPlayingViewModel,
) {
    val qualitySwitching by viewModel.qualitySwitching.collectAsStateWithLifecycle()
    val neteaseSvipActive by viewModel.neteaseSvipActive.collectAsStateWithLifecycle()
    val qualitySource = song?.let { s -> s.source.takeIf { it.supportsPlaybackQuality() && !s.isUsingAlternateAudioSource } }
    // A platform preference is only the next request target. The chip and popup selection must
    // represent the stream that this song actually resolved to, falling back to its stored request
    // while paused/restored so users can still inspect or switch quality before pressing play.
    val displayedQuality = actualPlaybackQualityForUi(song) ?: song?.requestedPlaybackQuality

    val coverPositionExact: () -> Double = remember(live, lyricPositionExactMs, sheet) {
        {
            if (live) {
                lyricPositionExactMs().also { sheet.lastPositionMs = it }
            } else {
                sheet.lastPositionMs
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Spacer(Modifier.weight(1f))
        SongInformationRow(
            song = song,
            currentLyric = "",
            currentLyricLine = null,
            lyricPositionExactMs = coverPositionExact,
            lyricModifier = lyricHandoff.layer(8.dp),
            qualitySource = qualitySource,
            selectedQuality = displayedQuality,
            displayedQuality = displayedQuality,
            qualityCap = song?.playbackQualityCap,
            unavailableQualities = song?.unavailablePlaybackQualities.orEmpty() +
                song?.entitlementDeniedPlaybackQualities.orEmpty(),
            qualityAvailabilityKnown = song?.hasPlaybackQualityAvailability == true,
            neteaseSvipActive = neteaseSvipActive,
            qualitySwitching = qualitySwitching,
            qualityMenuOpen = qualityMenuOpen,
            qualityGlassColor = playerGlassColor,
            realStreamInfo = activeStreamInfo,
            onQualityMenuChange = onQualityMenuChange,
            onChangePlaybackQuality = viewModel::changePlaybackQuality,
            onOpenComments = onOpenCommentsFromButton,
            commentsSourceKey = commentsButtonSourceKey,
            onOpenQueue = onOpenQueue,
            lyricPreviewContent = { previewModifier ->
                CoverLyricPreviewSlot(
                    sheet = sheet,
                    live = live,
                    coverLyricDoc = coverLyricDoc,
                    currentLyricIndexState = currentLyricIndexState,
                    coverPositionExact = coverPositionExact,
                    lyricsLoadingLabel = lyricsLoadingLabel,
                    noLyricsLabel = noLyricsLabel,
                    modifier = previewModifier,
                )
            },
            modifier = Modifier.testTag("player_song_information").onGloballyPositioned { coordinates ->
                val root = playerCoordinates[0]
                if (root != null && root.isAttached && coordinates.isAttached) {
                    // Navigation translates the entire page. Screen coordinates
                    // would feed that translation back into the artwork layout,
                    // moving the sharp cover away and exposing its blurred base.
                    // Exclude the exact controls-only drawing translation from
                    // layout measurement to keep the artwork anchor stationary.
                    onSongInformationTopChanged(
                        root.localPositionOf(coordinates, Offset.Zero).y -
                            (coverPresentation?.controlsOffset()?.y ?: 0f),
                    )
                }
            },
        )
    }
}

/** Isolates `currentLyricIndexState.value` reads so line switches only recompose the single-line preview. */
@Composable
private fun CoverLyricPreviewSlot(
    sheet: PlayerLyricSheet,
    live: Boolean,
    coverLyricDoc: LyricDocument?,
    currentLyricIndexState: State<Int>,
    coverPositionExact: () -> Double,
    lyricsLoadingLabel: String,
    noLyricsLabel: String,
    modifier: Modifier = Modifier,
) {
    val visibleIndex = if (live) currentLyricIndexState.value else sheet.lastIndex
    val rawCoverLine = when {
        sheet.songKey == null || sheet.loading -> null
        live -> coverLyricDoc?.lines?.getOrNull(visibleIndex)
        else -> sheet.lastCoverLine ?: sheet.document?.lines?.getOrNull(visibleIndex)
    }
    if (live) SideEffect {
        sheet.lastIndex = visibleIndex
        sheet.lastCoverLine = rawCoverLine
    }
    val coverLyricLine = remember(rawCoverLine) {
        rawCoverLine?.takeIf { it.text.isNotBlank() }?.let { line ->
            if ('\n' !in line.text) line
            else line.copy(
                text = line.text.replace('\n', ' '),
                words = line.words.map { w ->
                    if ('\n' in w.text) w.copy(text = w.text.replace('\n', ' ')) else w
                },
            )
        }
    }
    val compactLyricText = when {
        sheet.songKey == null -> ""
        sheet.loading -> lyricsLoadingLabel
        else -> coverLyricLine?.text
            ?: if (sheet.document == null) noLyricsLabel else "…"
    }
    CoverSingleLineLyricPreview(
        fallbackText = compactLyricText,
        line = coverLyricLine,
        lyricPositionExactMs = coverPositionExact,
        style = MaterialTheme.typography.bodyMedium,
        modifier = modifier,
    )
}

@Composable
internal fun SongInformationRow(
    song: Song?,
    currentLyric: String,
    qualitySource: MusicSource?,
    selectedQuality: PlaybackQuality?,
    displayedQuality: PlaybackQuality?,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
    neteaseSvipActive: Boolean?,
    qualitySwitching: Boolean,
    qualityMenuOpen: Boolean,
    qualityGlassColor: Color,
    onQualityMenuChange: (Boolean) -> Unit,
    onChangePlaybackQuality: (MusicSource, PlaybackQuality) -> Unit,
    onOpenComments: () -> Unit,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier,
    showInlineActions: Boolean = true,
    compact: Boolean = false,
    titleActions: (@Composable () -> Unit)? = null,
    titleModifier: Modifier = Modifier,
    artistModifier: Modifier = Modifier,
    metadataMotionAllowed: Boolean = true,
    commentsSourceKey: String? = null,
    lyricModifier: Modifier = Modifier,
    currentLyricLine: LyricLine? = null,
    lyricPositionExactMs: () -> Double = { 0.0 },
    realStreamInfo: RealAudioStreamInfo? = null,
    lyricPreviewContent: (@Composable (Modifier) -> Unit)? = null,
) {
    val showVipBadge = song?.requiresVipBadge() == true
    val qualityMenuKey = LocalSurfaceOwner.current?.let { "playback-quality:$it:$compact" }
    val metadata = rememberPlaybackMetadata(
        PlaybackMetadataValue(
            song?.stableKey, song?.title ?: "未在播放", song?.displayArtist ?: "",
        ),
        metadataMotionAllowed,
    )
    Box(
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (showInlineActions) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val previewModifier = Modifier
                        .weight(1f)
                        .then(lyricModifier)
                        .padding(end = 8.dp)
                    if (lyricPreviewContent != null) {
                        lyricPreviewContent(previewModifier)
                    } else {
                        CoverSingleLineLyricPreview(
                            fallbackText = currentLyric,
                            line = currentLyricLine,
                            lyricPositionExactMs = lyricPositionExactMs,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = previewModifier,
                        )
                    }
                    IconButton(onClick = onOpenQueue, modifier = Modifier.size(48.dp)) {
                        QueueListIcon(
                            contentDescription = stringResource(R.string.queue_title),
                            tint = SoftLiquidPearlWhite.copy(alpha = 0.88f),
                            modifier = Modifier
                                .size(PlayerControlGlyphSize)
                                .alignToPlayerEndEdge()
                                .onboardingAnchor("player_queue_btn"),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = if (titleActions == null) 8.dp else 0.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        PlaybackMetadataLabel(
                            metadata, song?.title ?: "未在播放", { it.title },
                            Modifier.weight(1f),
                        ) { text, textModifier ->
                            Text(
                                text = text,
                                style = MaterialTheme.typography.headlineSmall,
                                fontSize = if (compact) 16.sp else 23.sp,
                                lineHeight = if (compact) 20.sp else MaterialTheme.typography.headlineSmall.lineHeight,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = textModifier.fillMaxWidth().then(titleModifier)
                                    .songMetadataMarquee(enabled = metadataMotionAllowed),
                            )
                        }
                        titleActions?.invoke()
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlaybackMetadataLabel(
                            metadata, song?.displayArtist ?: "", { it.artist },
                            Modifier.weight(1f, fill = false).catalogArtistLink(song),
                        ) { text, textModifier ->
                            Text(
                                text = text,
                                style = MaterialTheme.typography.titleMedium,
                                fontSize = if (compact) 12.sp else 16.sp,
                                lineHeight = if (compact) 16.sp else MaterialTheme.typography.titleMedium.lineHeight,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = textModifier.then(artistModifier)
                                    .songMetadataMarquee(enabled = metadataMotionAllowed),
                            )
                        }
                        if (song != null) {
                            Spacer(Modifier.width(4.dp))
                            PlaybackMusicSourceMark(
                                song = song,
                                modifier = Modifier.size(if (compact) 12.dp else 14.dp)
                                    .testTag(if (compact) "immersive_player_source_mark" else "player_source_mark"),
                            )
                        }
                        if (
                            qualitySource != null &&
                            selectedQuality != null &&
                            displayedQuality != null
                        ) {
                            Spacer(Modifier.width(if (showVipBadge) 5.dp else 2.dp))
                            Box {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (showVipBadge) {
                                        SongVipBadge(song = song)
                                        Spacer(Modifier.width(2.dp))
                                    }
                                    PlaybackQualityChip(
                                        source = qualitySource,
                                        quality = displayedQuality,
                                        switching = qualitySwitching,
                                        onClick = { onQualityMenuChange(true) },
                                        modifier = Modifier.testTag(if (compact) "immersive_playback_quality_chip" else "playback_quality_chip"),
                                        returnTargetKey = qualityMenuKey,
                                        lightweightSurface = compact,
                                    )
                                }
                                PlaybackQualityMenu(
                                    expanded = qualityMenuOpen,
                                    source = qualitySource,
                                    selectedQuality = selectedQuality,
                                    qualityCap = qualityCap,
                                    unavailableQualities = unavailableQualities,
                                    qualityAvailabilityKnown = qualityAvailabilityKnown,
                                    availableQualities = song?.availablePlaybackQualities.orEmpty() +
                                        listOfNotNull(song?.resolvedPlaybackQuality),
                                    neteaseSvipActive = neteaseSvipActive,
                                    switching = qualitySwitching,
                                    glassColor = qualityGlassColor,
                                    harmonizeWithArtwork = compact,
                                    returnTargetKey = qualityMenuKey,
                                    realStreamInfo = realStreamInfo,
                                    onDismissRequest = { onQualityMenuChange(false) },
                                    onQualitySelected = { quality ->
                                        onQualityMenuChange(false)
                                        onChangePlaybackQuality(qualitySource, quality)
                                    },
                                )
                            }
                        } else if (song != null && (song.source == MusicSource.LOCAL || song.source == MusicSource.PLUGIN)) {
                            val localBadge = remember(song, realStreamInfo) {
                                localOrPluginStreamBadge(song, realStreamInfo)
                            }
                            if (localBadge != null) {
                                Spacer(Modifier.width(if (showVipBadge) 5.dp else 2.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (showVipBadge) {
                                        SongVipBadge(song = song)
                                        Spacer(Modifier.width(2.dp))
                                    }
                                    AudioStreamSpecChip(
                                        badgeLabel = localBadge,
                                        realStreamInfo = realStreamInfo,
                                        song = song,
                                        glassColor = qualityGlassColor,
                                        expanded = qualityMenuOpen,
                                        onExpandedChange = onQualityMenuChange,
                                        modifier = Modifier.testTag(if (compact) "immersive_local_spec_chip" else "local_spec_chip"),
                                        returnTargetKey = qualityMenuKey,
                                        lightweightSurface = compact,
                                    )
                                }
                            } else if (showVipBadge) {
                                Spacer(Modifier.width(5.dp))
                                SongVipBadge(song = song)
                            }
                        } else if (showVipBadge) {
                            Spacer(Modifier.width(5.dp))
                            SongVipBadge(song = song)
                        }
                    }
                }
                if (showInlineActions && song?.supportsSongComments() == true) {
                    val commentVisual = rememberSurfaceVisual(commentGlyph = true, recordOnDemand = true)
                    IconButton(onClick = onOpenComments, modifier = Modifier.size(48.dp).armSurfaceVisualOnTouch(commentVisual), trackSource = false) {
                        Box(Modifier.size(PlayerControlGlyphSize).alignToPlayerEndEdge()) {
                            val glyphModifier = Modifier.surfaceControlSource(
                                commentVisual,
                                listOf(commentsSourceKey ?: "comments:${song.stableKey}"),
                                PlayerControlGlyphSize / 2,
                                embeddedIcon = true,
                            ).graphicsLayer {
                                val body = commentVisual.commentGlassProgress?.invoke() ?: 0f
                                alpha = 1f - referenceCardSmoothPhase(body, .025f, .14f)
                                val scale = playerCommentGlyphScale(body)
                                scaleX = scale
                                scaleY = scale
                            }
                            CommentListIcon(
                                contentDescription = "评论区",
                                tint = SoftLiquidPearlWhite.copy(alpha = 0.82f),
                                modifier = Modifier.fillMaxSize().then(glyphModifier),
                            )
                        }
                    }
                } else if (showInlineActions) {
                    Spacer(Modifier.size(48.dp))
                }
            }
        }
    }
}

/** The bubble catches the last of the glass, then follows the closing spring past rest. */
internal fun playerCommentGlyphScale(bodyProgress: Float): Float {
    val gathering = referenceCardSmoothPhase(bodyProgress, 0f, .045f) *
        (1f - referenceCardSmoothPhase(bodyProgress, .045f, .14f))
    val compression = referenceCardSmoothPhase(-bodyProgress, 0f, .019f)
    return 1f + .12f * gathering - .14f * compression
}
