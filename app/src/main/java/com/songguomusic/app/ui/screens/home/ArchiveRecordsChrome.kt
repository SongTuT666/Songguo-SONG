package com.songguomusic.app.ui.screens.home

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.ReferenceCardMorphGeometry
import com.songguomusic.app.ui.motion.elasticSearchSurfaceAt
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.screens.playlist.NavigationSearchCapsuleGlyphs
import com.songguomusic.app.ui.screens.playlist.navigationSearchCapsuleTextAlpha
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.ui.theme.songTextColor
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

private val ArchiveChromeCapsule = RoundedCornerShape(percent = 50)
private val ArchiveHeaderHeight = 52.dp
private val ArchiveHeaderInset = 24.dp
private val ArchiveTitleSearchGap = 12.dp
private val ArchiveSearchTextStart = (PageHeaderMetrics.TouchSize + PageHeaderMetrics.IconSize) / 2 +
    PageHeaderMetrics.ButtonContentGap
private const val ArchiveSearchFocusProgress = .98f

internal class ArchiveSearchMotion(initial: Float) {
    val progress = Animatable(initial)
    // Animatable resets its derivative when a cancelled job exits.
    var velocity = 0f
}

/** The archive keeps the native field in the same toolbar row as its collapsed search action. */
@Composable
internal fun ArchiveRecordsHeader(
    active: Boolean,
    searchOpen: Boolean,
    keyword: String,
    onKeyword: (String) -> Unit,
    onSearchOpen: () -> Unit,
    onSearchClose: () -> Unit,
    animation: ArchiveSearchMotion,
) {
    val motion = LocalSongMotion.current
    // The first opening prepares the field. Later closing and reopening can reuse its recording.
    var searchWasOpened by remember { mutableStateOf(searchOpen) }
    if (searchOpen && !searchWasOpened) SideEffect { searchWasOpened = true }
    val mountSearchInput = searchOpen || searchWasOpened
    val inputActive = remember { mutableStateOf(active && searchOpen) }
    SideEffect { inputActive.value = active && searchOpen }
    val rawProgress = { animation.progress.value }
    val exposeTitle by remember(animation) {
        derivedStateOf { !inputActive.value && animation.progress.value <= .18f }
    }
    val currentActive by rememberUpdatedState(active)
    val currentSearchOpen by rememberUpdatedState(searchOpen)
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var fieldFocused by remember { mutableStateOf(false) }
    val closeSearch: () -> Unit = {
        // Revoke native input before the parent switches its list back to records.
        inputActive.value = false
        focusManager.clearFocus()
        keyboard?.hide()
        onSearchClose()
    }
    LaunchedEffect(searchOpen, motion) {
        animation.progress.animateTo(if (searchOpen) 1f else 0f,
            motion.capsuleSurface(searchOpen), initialVelocity = animation.velocity) {
            animation.velocity = velocity
        }
        animation.velocity = 0f
    }
    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            // The native field is measured at full width and can extend into the
            // next Root Pager page until the lens is almost at its destination.
            snapshotFlow { animation.progress.value >= ArchiveSearchFocusProgress }.first { it }
            withFrameNanos { }
            if (currentActive && currentSearchOpen && inputActive.value) focus.requestFocus()
        }
    }
    LaunchedEffect(active) {
        if (!active && fieldFocused) {
            // Do not clear a different surface's focus when this page is covered.
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        ProvideSongChromePlaybackMaterial(
            source = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current,
            dark = !LocalGlassDarkInk.current,
            reducedMotion = !motion.spatialMotionEnabled,
        ) {
            val materialAvailable = rememberSongChromeNavigationMaterial() != null
            val iconInk = if (LocalGlassDarkInk.current) Color(0xFF24272D) else Color.White
            val textStyle = MaterialTheme.typography.bodyLarge.copy(
                fontSize = PageHeaderMetrics.ButtonLabelSize,
                lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                color = songTextColor(MaterialTheme.colorScheme.onSurface),
            )
            val placeholderInk = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val density = LocalDensity.current
                val width = with(density) { maxWidth.toPx() }
                val touchInset = ArchiveHeaderInset - PageHeaderMetrics.ButtonSurfaceInset
                val inset = with(density) { touchInset.toPx() }
                val diameter = with(density) { PageHeaderMetrics.TouchSize.toPx() }
                val glyphInsetPx = with(density) {
                    (PageHeaderMetrics.ButtonSurfaceSize - PageHeaderMetrics.IconSize).toPx() / 2f
                }
                val headerHeight = with(density) { ArchiveHeaderHeight.roundToPx() }
                val top = (headerHeight - diameter) / 2f
                val right = width - inset
                val targetWidth = (right - inset).roundToInt().coerceAtLeast(1)
                val geometry = remember(inset, diameter, top, right) {
                    ReferenceCardMorphGeometry(
                        Rect(right - diameter, top, right, top + diameter),
                        Rect(inset, top, right, top + diameter),
                        opensUp = false,
                        attachedRight = true,
                    )
                }
                val liveCapsule = remember(geometry, animation, density.density) {
                    derivedStateOf { geometry.elasticSearchSurfaceAt(animation.progress.value, density.density) }
                }
                Layout(modifier = Modifier.fillMaxWidth(), content = {
                    Box(
                        Modifier.fillMaxSize()
                            .drawWithContent {
                                // Keep the traveling title outside the live glass edge, even if the
                                // window is narrow or the search spring reverses mid-flight.
                                val titleLimit = (liveCapsule.value.left + PageHeaderMetrics.ButtonSurfaceInset.toPx() -
                                    ArchiveTitleSearchGap.toPx()).coerceIn(0f, size.width)
                                if (titleLimit > 0f) {
                                    clipRect(right = titleLimit) { this@drawWithContent.drawContent() }
                                }
                            }
                            .padding(
                                start = ArchiveHeaderInset,
                                end = ArchiveHeaderInset + PageHeaderMetrics.ButtonSurfaceSize + ArchiveTitleSearchGap,
                            ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            "时光藏馆",
                            Modifier
                                .graphicsLayer {
                                    // The old title yields on the same spring and fades as the
                                    // field text appears. A closing overshoot nudges it past rest.
                                    val progress = rawProgress()
                                    val travel = referenceCardSmoothPhase(progress, 0f, .68f)
                                    val rebound = (-progress * 172.dp.toPx()).coerceIn(0f, 4.dp.toPx())
                                    translationX = -16.dp.toPx() * travel + rebound
                                    scaleX = 1f - .06f * travel
                                    scaleY = scaleX
                                    transformOrigin = TransformOrigin(0f, .5f)
                                    alpha = 1f - navigationSearchCapsuleTextAlpha(progress)
                                }
                                .then(
                                    if (exposeTitle) Modifier.testTag("archive_home").semantics { heading() }
                                    else Modifier.clearAndSetSemantics { },
                                ),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = PageHeaderMetrics.PageTitleSize,
                                lineHeight = PageHeaderMetrics.PageTitleLineHeight,
                                fontWeight = PageHeaderMetrics.TitleWeight,
                            ),
                            textAlign = TextAlign.Start,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box {
                        Box(Modifier.matchParentSize().padding(PageHeaderMetrics.ButtonSurfaceInset)) {
                            Box(Modifier.fillMaxSize()) {
                                ArchiveChromeGlass(materialAvailable, Modifier.matchParentSize())
                                CompositionLocalProvider(LocalContentColor provides iconInk) {
                                    NavigationSearchCapsuleGlyphs(
                                        rawProgress, showSearch = true, showMore = false,
                                        glyphInsetPx = glyphInsetPx, modifier = Modifier.matchParentSize(),
                                    )
                                }
                            }
                        }
                    }
                    if (!mountSearchInput) Spacer(Modifier)
                    else ArchiveRetainedSearchInput(
                        inputActive, targetWidth,
                        Modifier.graphicsLayer { alpha = navigationSearchCapsuleTextAlpha(rawProgress()) },
                    ) {
                        Box(Modifier.fillMaxSize().padding(start = ArchiveSearchTextStart, end = PageHeaderMetrics.TouchSize)) {
                            BasicTextField(
                                value = keyword,
                                onValueChange = { if (inputActive.value) onKeyword(it) },
                                readOnly = !inputActive.value,
                                singleLine = true,
                                textStyle = textStyle,
                                cursorBrush = SolidColor(textStyle.color),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                                modifier = Modifier.fillMaxSize().focusRequester(focus)
                                    .focusProperties {
                                        canFocus = inputActive.value && rawProgress() >= ArchiveSearchFocusProgress
                                    }
                                    .onFocusChanged { fieldFocused = it.isFocused }
                                    .testTag("archive_search_keyword"),
                                decorationBox = { field ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                                        if (keyword.isBlank()) Text(
                                            "歌名或歌手", style = textStyle, color = placeholderInk,
                                            maxLines = 1, overflow = TextOverflow.Clip,
                                        )
                                        field()
                                    }
                                },
                            )
                        }
                    }
                    ArchiveChromeInput({ currentActive && !inputActive.value }) {
                        GlassIconButton(
                            onClick = {
                                if (currentActive && !inputActive.value) {
                                    inputActive.value = true
                                    onSearchOpen()
                                }
                            },
                            trackSource = false,
                            modifier = Modifier.fillMaxSize().testTag("archive_search")
                                .semantics { contentDescription = "查找记录" },
                        ) { }
                    }
                    ArchiveChromeInput({ currentActive && inputActive.value }) {
                        GlassIconButton(
                            onClick = { if (inputActive.value) closeSearch() },
                            trackSource = false,
                            modifier = Modifier.fillMaxSize().testTag("archive_search_close")
                                .semantics { contentDescription = "收起查找" },
                        ) { }
                    }
                }) { children, constraints ->
                    // Keep the field and title on one centerline while the shell changes size.
                    val live = liveCapsule.value
                    val pageWidth = constraints.maxWidth
                    val pageHeight = constraints.constrainHeight(headerHeight)
                    val actionSize = diameter.roundToInt().coerceAtLeast(1)
                    val header = children[0].measure(Constraints.fixed(pageWidth, pageHeight))
                    val liveWidth = live.width.roundToInt().coerceAtLeast(1)
                    val lensHeight = live.height.roundToInt().coerceAtLeast(1)
                    val shell = children[1].measure(Constraints.fixed(liveWidth, lensHeight))
                    val field = children[2].measure(Constraints.fixed(liveWidth, actionSize))
                    val actionConstraints = Constraints.fixed(actionSize, actionSize)
                    val opener = children[3].measure(actionConstraints)
                    val closer = children[4].measure(actionConstraints)
                    val left = live.left.roundToInt()
                    val inputTop = top.roundToInt()
                    val actionLeft = (right - diameter).roundToInt()
                    layout(pageWidth, pageHeight) {
                        header.place(0, 0)
                        shell.place(left, live.top.roundToInt())
                        field.place(left, inputTop)
                        // The stable trailing slot accepts the next tap without waiting for the spring.
                        opener.place(actionLeft, inputTop)
                        closer.place(actionLeft, inputTop)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ArchivePageCapsuleButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillWidth: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    ProvideSongChromePlaybackMaterial(
        source = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current,
        dark = !LocalGlassDarkInk.current,
        reducedMotion = !LocalSongMotion.current.spatialMotionEnabled,
    ) {
        val materialAvailable = rememberSongChromeNavigationMaterial() != null
        TextButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = PageHeaderMetrics.TouchSize),
            enabled = enabled,
            contentPadding = PaddingValues(0.dp),
        ) {
            val width = if (fillWidth) Modifier.fillMaxWidth() else Modifier
            Box(width.heightIn(min = PageHeaderMetrics.ButtonSurfaceSize), contentAlignment = Alignment.Center) {
                ArchiveChromeGlass(materialAvailable, Modifier.matchParentSize()
                    .padding(horizontal = PageHeaderMetrics.ButtonSurfaceInset))
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(PageHeaderMetrics.ButtonContentGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    leadingIcon?.invoke()
                    Text(label, style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = PageHeaderMetrics.ButtonLabelSize,
                        lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                        fontWeight = PageHeaderMetrics.TitleWeight,
                    ), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ArchiveChromeGlass(materialAvailable: Boolean, modifier: Modifier) {
    Box(modifier.then(if (Build.VERSION.SDK_INT >= 31 && materialAvailable)
        Modifier.songChromePlaybackMaterial(ArchiveChromeCapsule)
        else Modifier.clearLiquidGlass(ArchiveChromeCapsule, role = GlassRenderRole.CONTROL))
        .clip(ArchiveChromeCapsule))
}

/** Unplaced controls keep their state but immediately leave native hit testing and semantics. */
@Composable
private fun ArchiveChromeInput(acceptsInput: () -> Boolean, content: @Composable () -> Unit) {
    val current by rememberUpdatedState(acceptsInput)
    Layout(content = content) { children, constraints ->
        val child = children.single().measure(constraints)
        layout(child.width, child.height) { if (current()) child.place(0, 0) }
    }
}

/** The retained native field always keeps its final metrics inside the moving glass. */
@Composable
private fun ArchiveRetainedSearchInput(
    active: State<Boolean>,
    finalWidth: Int,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val layer = rememberGraphicsLayer()
    Layout(modifier = modifier.clip(ArchiveChromeCapsule).drawWithContent {
        drawContent()
        val right = size.width - PageHeaderMetrics.TouchSize.toPx()
        val left = ArchiveSearchTextStart.toPx()
        if (left < right && !layer.isReleased && layer.size.width > 0 && layer.size.height > 0) {
            clipRect(left = left, right = right) { drawLayer(layer) }
        }
    }, content = {
        Box(Modifier.drawWithContent { layer.record { this@drawWithContent.drawContent() } }) { content() }
    }) { children, constraints ->
        val child = children.single().measure(Constraints.fixed(finalWidth, constraints.maxHeight))
        layout(constraints.maxWidth, constraints.maxHeight) { if (active.value) child.place(0, 0) }
    }
}
