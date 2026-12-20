package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Velocity
import com.songguomusic.app.ui.components.paintOnlyRetiringScene
import com.songguomusic.app.ui.motion.LocalSongMotion
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlinx.coroutines.flow.collect

private fun archiveSwipeWeekStart(value: LocalDate): LocalDate =
    value.minusDays((value.dayOfWeek.value - 1).toLong())

private data class ArchiveWeekSwipePage(val index: Int, val week: LocalDate, val offset: Float)

/** Native page placement and the presentation frozen for a cover return are separate clocks. */
@Stable
internal class ArchiveWeekSwipeState internal constructor(
    internal val pager: PagerState,
    firstWeek: LocalDate,
    lastWeek: LocalDate,
    selectedWeek: LocalDate,
    expanded: Boolean,
    active: Boolean,
) {
    internal var firstWeek by mutableStateOf(firstWeek)
        private set
    internal var lastWeek by mutableStateOf(lastWeek)
        private set
    internal var selectedWeek by mutableStateOf(selectedWeek)
        private set
    internal var expanded by mutableStateOf(expanded)
        private set
    internal var active by mutableStateOf(active)
        private set
    internal val enabled: Boolean get() = expanded && active

    private var frozenPages by mutableStateOf<List<ArchiveWeekSwipePage>?>(null)
    private var viewportAttached by mutableStateOf(false)
    private val nativeCovers = mutableStateMapOf<Pair<Int, LocalDate>, Set<Any>>()
    private val nativePages = mutableStateMapOf<Int, Set<Any>>()
    internal var alignmentEpoch by mutableIntStateOf(0)
        private set
    internal var aligning by mutableStateOf(false)
        private set
    internal var animateAlignment by mutableStateOf(false)
        private set
    private var lastNotifiedWeek = selectedWeek
    private var initialAlignment = true

    // All covers share one live-page snapshot per native layout, or the same frozen return.
    // Attachment is observable because a not-yet-measured viewport uses the fallback below.
    private val presentation by derivedStateOf(structuralEqualityPolicy()) { frozenPages ?: livePages() }
    private val presentedPageIndices by derivedStateOf(structuralEqualityPolicy()) {
        presentationPages().map { it.index }.toSet()
    }

    private fun indexOf(week: LocalDate): Int =
        ChronoUnit.WEEKS.between(firstWeek, week).toInt()
            .coerceIn(0, ChronoUnit.WEEKS.between(firstWeek, lastWeek).toInt())

    private fun livePages(): List<ArchiveWeekSwipePage> {
        val info = pager.layoutInfo
        val visible = info.visiblePagesInfo.filter {
            it.index in 0 until pager.pageCount &&
                it.offset < info.viewportEndOffset && it.offset + info.pageSize > info.viewportStartOffset
        }
        // requestScrollToPage updates the position before the next measure. Do not let that
        // short interval expose the previous, unrelated week during an initial opening.
        if (aligning && !animateAlignment && visible.none { it.index == indexOf(selectedWeek) }) {
            return listOf(ArchiveWeekSwipePage(indexOf(selectedWeek), selectedWeek, 0f))
        }
        if (visible.isNotEmpty()) return visible.map {
            ArchiveWeekSwipePage(it.index, firstWeek.plusWeeks(it.index.toLong()), it.offset.toFloat())
        }
        return if (enabled || viewportAttached) {
            val index = pager.currentPage.coerceIn(0, pager.pageCount - 1)
            listOf(ArchiveWeekSwipePage(index, firstWeek.plusWeeks(index.toLong()), 0f))
        } else emptyList()
    }

    private fun presentationPages(): List<ArchiveWeekSwipePage> = presentation

    /** Called before the closing composition can disable/cancel the native gesture. */
    internal fun synchronize(first: LocalDate, last: LocalDate, selected: LocalDate,
        isExpanded: Boolean, isActive: Boolean) {
        val wasEnabled = enabled
        val willEnable = isExpanded && isActive
        val rangeChanged = firstWeek != first || lastWeek != last
        val selectionChanged = selectedWeek != selected
        if (wasEnabled && !willEnable) {
            frozenPages = livePages().ifEmpty {
                listOf(ArchiveWeekSwipePage(indexOf(selectedWeek), selectedWeek, 0f))
            }
            aligning = false
            alignmentEpoch++
        }
        firstWeek = first
        lastWeek = last
        selectedWeek = selected
        expanded = isExpanded
        active = isActive
        if (willEnable && (initialAlignment || !wasEnabled || selectionChanged || rangeChanged)) {
            val reopening = viewportAttached && frozenPages != null
            frozenPages = null
            lastNotifiedWeek = selected
            val target = indexOf(selected)
            val needsAlignment = pager.currentPage != target || abs(pager.currentPageOffsetFraction) > .0001f
            if (needsAlignment) {
                aligning = true
                animateAlignment = reopening || (wasEnabled && viewportAttached)
                alignmentEpoch++
                if (!animateAlignment) pager.requestScrollToPage(target)
            }
        }
        initialAlignment = false
    }

    internal fun attachViewport() { viewportAttached = true }

    internal fun detachViewport() {
        viewportAttached = false
        nativeCovers.clear()
        nativePages.clear()
        if (!enabled) frozenPages = null
    }

    /** Registration belongs to the actual cover-content branch, never a prefetched empty page. */
    internal fun attachNativeCover(page: Int, date: LocalDate): Any {
        val key = page to date
        val token = Any()
        nativeCovers[key] = nativeCovers[key].orEmpty() + token
        return token
    }

    internal fun detachNativeCover(page: Int, date: LocalDate, token: Any) {
        val key = page to date
        val current = nativeCovers[key] ?: return
        val remaining = current - token
        if (remaining.isEmpty()) nativeCovers.remove(key) else nativeCovers[key] = remaining
    }

    internal fun attachNativePage(page: Int): Any {
        val token = Any()
        nativePages[page] = nativePages[page].orEmpty() + token
        return token
    }

    internal fun detachNativePage(page: Int, token: Any) {
        val current = nativePages[page] ?: return
        val remaining = current - token
        if (remaining.isEmpty()) nativePages.remove(page) else nativePages[page] = remaining
    }

    /** Both paint scenes read this owner in draw/layer, including a page leaving native layout. */
    internal fun nativeOwnsCover(page: Int, date: LocalDate): Boolean =
        (nativePages[page].orEmpty().isNotEmpty() || nativeCovers[page to date].orEmpty().isNotEmpty()) &&
            isPagePresented(page)

    internal fun isPagePresented(page: Int): Boolean = page in presentedPageIndices

    internal fun targetPage(): Int = indexOf(selectedWeek)

    internal fun locateWeek(week: LocalDate) {
        if (!enabled) return
        selectedWeek = week.coerceIn(firstWeek, lastWeek)
        lastNotifiedWeek = selectedWeek
        // The stored date can already be today while an unfinished swipe is still moving away.
        if (!aligning && !pager.isScrollInProgress && pager.currentPage == targetPage() &&
            abs(pager.currentPageOffsetFraction) <= .0001f) return
        aligning = true
        animateAlignment = viewportAttached
        alignmentEpoch++
    }

    internal fun finishAlignment(epoch: Int) {
        if (epoch == alignmentEpoch) aligning = false
    }

    internal fun presentationOffset(page: Int): Float? =
        presentationPages().firstOrNull { it.index == page }?.offset

    internal fun flowOffset(page: Int, fallbackPageSize: Int): Float {
        val anchor = presentationPages().firstOrNull() ?: return layoutOffset(page, fallbackPageSize)
        val info = pager.layoutInfo
        val stride = (info.pageSize.takeIf { it > 0 } ?: fallbackPageSize) + info.pageSpacing
        return anchor.offset + (page - anchor.index) * stride
    }

    internal fun layoutOffset(page: Int, fallbackPageSize: Int): Float {
        pager.layoutInfo.visiblePagesInfo.firstOrNull { it.index == page }?.let { return it.offset.toFloat() }
        val stride = (pager.layoutInfo.pageSize.takeIf { it > 0 } ?: fallbackPageSize) + pager.layoutInfo.pageSpacing
        return ((page - pager.currentPage) - pager.currentPageOffsetFraction) * stride
    }

    internal fun ownsInput(page: Int): Boolean =
        enabled && frozenPages == null && !aligning && !pager.isScrollInProgress &&
            page == pager.settledPage && page == pager.currentPage &&
            abs(pager.currentPageOffsetFraction) <= .0001f

    internal fun settledWeekForDispatch(): LocalDate? {
        if (!enabled || frozenPages != null || aligning || pager.isScrollInProgress ||
            abs(pager.currentPageOffsetFraction) > .0001f) return null
        val week = firstWeek.plusWeeks(pager.settledPage.toLong()).coerceIn(firstWeek, lastWeek)
        return week.takeIf { it != selectedWeek }
    }

    internal fun nextSettledWeek(): LocalDate? {
        val week = settledWeekForDispatch() ?: return null
        if (week == lastNotifiedWeek) return null
        lastNotifiedWeek = week
        return week
    }
}

@Composable
internal fun rememberArchiveWeekSwipeState(
    firstWeek: LocalDate,
    lastWeek: LocalDate,
    selectedWeek: LocalDate,
    expanded: Boolean,
    active: Boolean,
    onWeekSettled: (LocalDate) -> Unit,
): ArchiveWeekSwipeState {
    val first = archiveSwipeWeekStart(firstWeek)
    val last = maxOf(first, archiveSwipeWeekStart(lastWeek))
    val selected = archiveSwipeWeekStart(selectedWeek).coerceIn(first, last)
    val count = ChronoUnit.WEEKS.between(first, last).toInt() + 1
    val pager = rememberPagerState(initialPage = ChronoUnit.WEEKS.between(first, selected).toInt()) { count }
    val state = remember(pager) { ArchiveWeekSwipeState(pager, first, last, selected, expanded, active) }
    val policy = LocalSongMotion.current
    val currentOnSettled by rememberUpdatedState(onWeekSettled)
    state.synchronize(first, last, selected, expanded, active)
    val epoch = state.alignmentEpoch
    LaunchedEffect(state, epoch, expanded, active, policy) {
        if (!expanded || !active) {
            // Keep the fractional position. In particular, do not scrollToPage(settledPage).
            pager.stopScroll()
        } else if (state.aligning) {
            try {
                if (state.animateAlignment && policy.animationsEnabled) {
                    pager.stopScroll(MutatePriority.PreventUserInput)
                    pager.animateScrollToPage(state.targetPage(), animationSpec = policy.spatialSpring())
                } else pager.scrollToPage(state.targetPage())
            } finally { state.finishAlignment(epoch) }
        }
    }
    LaunchedEffect(state) {
        // No sample of the changing pager offset is needed while a gesture is running.
        snapshotFlow { state.settledWeekForDispatch() }.collect { week ->
            if (week != null) state.nextSettledWeek()?.let(currentOnSettled)
        }
    }
    return state
}

/** Only actual visible pages paint covers; precomposed neighbours stay visually empty. */
@Composable
internal fun ArchiveWeekSwipeViewport(
    state: ArchiveWeekSwipeState,
    expanded: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
    scrollContainment: NestedScrollConnection? = null,
    directPaint: Boolean = false,
    content: @Composable (week: LocalDate, ownsInput: Boolean) -> Unit,
) {
    DisposableEffect(state) {
        state.attachViewport()
        onDispose { state.detachViewport() }
    }
    val containHorizontalScroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = Offset(available.x, 0f)
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = Velocity(available.x, 0f)
        }
    }
    val inputEnabled = expanded && active
    // The Home pager has no input targets while it retires, and its covers can
    // draw into the timeline's clip without recording and replaying a separate layer.
    val viewport = if (directPaint) {
        if (inputEnabled) Modifier else Modifier.clearAndSetSemantics {}
    } else Modifier.paintOnlyRetiringScene { !expanded || !active }
    HorizontalPager(state = state.pager, key = { state.firstWeek.plusWeeks(it.toLong()).toEpochDay() },
        beyondViewportPageCount = 1, userScrollEnabled = inputEnabled,
        modifier = viewport.then(modifier).nestedScroll(scrollContainment ?: containHorizontalScroll)) { page ->
        // Page content depends on membership. Moving tiles read the offset in their layer.
        val presented = state.isPagePresented(page)
        // No page clip, background, or page-wide opacity: a returning cover can lie outside
        // this page's rectangle while still remaining inside the whole timeline viewport.
        Box(Modifier.fillMaxSize()
            .then(if (presented) Modifier else Modifier.clearAndSetSemantics {})) {
            if (presented) {
                content(state.firstWeek.plusWeeks(page.toLong()),
                    expanded && active && state.ownsInput(page))
            }
        }
    }
}
