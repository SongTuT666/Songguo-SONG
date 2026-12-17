package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.motion.RegisterRootArchiveReadiness
import com.songguomusic.app.ui.motion.RootArchiveRetentionSlot

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.musicarchive.MusicArchiveCalendarDay
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationLens
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class ArchiveListeningMetric(val label: String, val unit: String) {
    MINUTES("分钟", "分钟"),
    SONGS("首数", "首");

    fun value(day: MusicArchiveCalendarDay): Float = when (this) {
        MINUTES -> day.listenedMs.coerceAtLeast(0L).toFloat() / 60_000f
        SONGS -> day.songCount.coerceAtLeast(0).toFloat()
    }

    fun format(value: Float): String {
        val safe = value.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        return when (this) {
            MINUTES -> String.format(Locale.ROOT, "%.1f", safe).removeSuffix(".0")
            SONGS -> safe.roundToInt().toString()
        }
    }
}

/** Covered zeroes and unread days stay distinct when the independent curve read moves. */
private data class ArchiveCurveCache(
    val days: Map<LocalDate, MusicArchiveCalendarDay> = emptyMap(),
    val coveredDays: Set<LocalDate> = emptySet(),
) {
    fun merge(window: Pair<LocalDate, LocalDate>, payload: List<MusicArchiveCalendarDay>,
        firstDay: LocalDate, today: LocalDate): ArchiveCurveCache {
        val from = maxOf(window.first, firstDay)
        val through = minOf(window.second, today)
        val nextDays = days.toMutableMap()
        val nextCovered = coveredDays.toMutableSet()
        var value = from
        while (value <= through) {
            nextDays.remove(value)
            nextCovered.add(value)
            value = value.plusDays(1)
        }
        payload.forEach { if (it.date in from..through) nextDays[it.date] = it }
        return ArchiveCurveCache(nextDays, nextCovered)
    }
}

private data class ArchiveCurveViewport(
    val dates: List<LocalDate> = emptyList(),
    val maximumMinutes: Float = 0f,
    val maximumSongs: Float = 0f,
    val unread: Boolean = true,
)

/** Native continuous scrolling; selecting a reading has no calendar navigation side effect. */
@Composable
internal fun ArchiveListeningCurve(
    month: YearMonth,
    today: LocalDate,
    date: LocalDate,
    days: List<MusicArchiveCalendarDay>,
    metric: ArchiveListeningMetric,
    metricMix: () -> Float,
    onMetric: (ArchiveListeningMetric) -> Unit,
    onDate: (LocalDate) -> Unit,
    active: Boolean,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    weekStart: LocalDate,
    onWeekChange: (LocalDate) -> Unit,
    snapshotMonth: YearMonth?,
    snapshotToday: LocalDate? = null,
    onRequestMonth: (YearMonth) -> Unit = {},
    includeShortListening: Boolean = false,
    excludedSources: Set<String> = emptySet(),
    locateRequest: Int = 0,
) {
    val policy = LocalSongMotion.current
    val firstMonth = earliestBrowsableJournalMonth(today)
    val lastMonth = YearMonth.from(today)
    val firstWeek = startOfWeek(firstMonth.atDay(1))
    val lastWeek = startOfWeek(today)
    val weekCount = ChronoUnit.WEEKS.between(firstWeek, lastWeek).toInt() + 1
    val requestedWeek = startOfWeek(weekStart).coerceIn(firstWeek, lastWeek)
    val list = rememberLazyListState(initialFirstVisibleItemIndex =
        ChronoUnit.WEEKS.between(firstWeek, requestedWeek).toInt().coerceIn(0, weekCount - 1))
    var cache by remember(includeShortListening, excludedSources) { mutableStateOf(ArchiveCurveCache()) }
    val currentCache by rememberUpdatedState(cache)
    val currentActive by rememberUpdatedState(active)
    val currentOnRequest by rememberUpdatedState(onRequestMonth)
    var pendingMonth by remember { mutableStateOf(snapshotMonth ?: month.coerceIn(firstMonth, lastMonth)) }
    fun requestMonth(value: YearMonth) {
        val target = value.coerceIn(firstMonth, lastMonth)
        if (pendingMonth != target) { pendingMonth = target; currentOnRequest(target) }
    }
    LaunchedEffect(snapshotMonth, snapshotToday, days, includeShortListening, excludedSources) {
        val effectiveToday = snapshotToday ?: today
        val window = archiveListeningSnapshotWindow(snapshotMonth, effectiveToday) ?: return@LaunchedEffect
        cache = cache.merge(window, days, firstWeek, effectiveToday)
    }
    var selectedDateText by rememberSaveable { mutableStateOf(date.toString()) }
    var hostDateText by rememberSaveable { mutableStateOf(date.toString()) }
    if (hostDateText != date.toString()) {
        hostDateText = date.toString()
        selectedDateText = date.toString()
    }
    val selectedDateState = remember(date) {
        derivedStateOf { runCatching { LocalDate.parse(selectedDateText) }.getOrDefault(date) }
    }
    val viewportState = remember(list, firstWeek, today, cache) {
        derivedStateOf {
            val info = list.layoutInfo
            var maxMinutes = 0f
            var maxSongs = 0f
            var unread = false
            val visibleDates = buildList {
                info.visibleItemsInfo.forEach { item ->
                    val week = firstWeek.plusWeeks(item.index.toLong())
                    repeat(7) { day ->
                        val left = item.offset + day * item.size / 7f
                        val right = item.offset + (day + 1f) * item.size / 7f
                        val value = week.plusDays(day.toLong())
                        if (right > info.viewportStartOffset && left < info.viewportEndOffset && value <= today) {
                            add(value)
                            if (value !in cache.coveredDays) unread = true
                            cache.days[value]?.let { record ->
                                val minutes = ArchiveListeningMetric.MINUTES.value(record)
                                val songs = ArchiveListeningMetric.SONGS.value(record)
                                if (minutes > maxMinutes) maxMinutes = minutes
                                if (songs > maxSongs) maxSongs = songs
                            }
                        }
                    }
                }
            }
            ArchiveCurveViewport(visibleDates, maxMinutes, maxSongs, visibleDates.isEmpty() || unread)
        }
    }
    val readDateState = remember(viewportState, selectedDateState) {
        derivedStateOf {
            val currentSelected = selectedDateState.value
            val dates = viewportState.value.dates
            currentSelected.takeIf { it in dates } ?: dates.lastOrNull()
        }
    }
    val currentPolicy by rememberUpdatedState(policy)
    val maximumMinutes = remember { Animatable(0f) }
    val maximumSongs = remember { Animatable(0f) }
    val marker = remember { Animatable(selectedDateState.value.toEpochDay().toFloat()) }
    LaunchedEffect(maximumMinutes, viewportState) {
        snapshotFlow { viewportState.value.maximumMinutes }.distinctUntilChanged().collectLatest { target ->
            maximumMinutes.animateTo(target, currentPolicy.spatialSpring())
        }
    }
    LaunchedEffect(maximumSongs, viewportState) {
        snapshotFlow { viewportState.value.maximumSongs }.distinctUntilChanged().collectLatest { target ->
            maximumSongs.animateTo(target, currentPolicy.spatialSpring())
        }
    }
    LaunchedEffect(marker, readDateState, selectedDateState) {
        snapshotFlow { (readDateState.value ?: selectedDateState.value).toEpochDay().toFloat() }
            .distinctUntilChanged()
            .collectLatest { target ->
                marker.animateTo(target, currentPolicy.spatialSpring(visibilityThreshold = .001f))
            }
    }
    val mix = rememberUpdatedState(metricMix)
    val readMix = remember { { mix.value().coerceIn(0f, 1f) } }
    val readMinuteScale = remember { { maximumMinutes.value } }
    val readSongScale = remember { { maximumSongs.value } }
    val readMarker = remember { { marker.value } }
    val containScroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = Offset(available.x, 0f)
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = Velocity(available.x, 0f)
        }
    }
    fun select(value: LocalDate) {
        if (!active || value > today) return
        selectedDateText = value.toString()
        onDate(value)
        if (value !in cache.coveredDays) requestMonth(YearMonth.from(value))
    }
    // Read while the finger and the native fling are still moving, with two weeks of margin.
    // Null in-flight snapshots cannot clear pendingMonth and restart the same request.
    LaunchedEffect(list, firstWeek, lastWeek, includeShortListening, excludedSources) {
        var previousAnchor = pendingMonth
        snapshotFlow {
            val info = list.layoutInfo
            val visible = info.visibleItemsInfo.filter {
                it.offset < info.viewportEndOffset && it.offset + it.size > info.viewportStartOffset
            }
            Triple(visible.firstOrNull()?.index, visible.lastOrNull()?.index, currentActive)
        }.collect { (left, right, enabled) ->
            if (!enabled || left == null || right == null) return@collect
            val from = maxOf(firstWeek, firstWeek.plusWeeks(left.toLong() - 2))
            val through = minOf(today, firstWeek.plusWeeks(right.toLong() + 2).plusDays(6))
            val anchor = YearMonth.from(through).coerceIn(firstMonth, lastMonth)
            var value = from
            var missing = false
            while (value <= through && !missing) {
                missing = value !in currentCache.coveredDays
                value = value.plusDays(1)
            }
            val enteredAnchor = anchor != previousAnchor
            previousAnchor = anchor
            if ((enteredAnchor || missing) && anchor != pendingMonth) requestMonth(anchor)
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp).testTag("archive_listening_curve")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("聆听曲线", Modifier.weight(1f).padding(end = 8.dp),
                style = MaterialTheme.typography.titleSmall, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold)
            ArchiveListeningMetricSwitch(metric, onMetric, active)
        }
        ArchiveCurveReadingHeader(
            readDateState = readDateState,
            viewportState = viewportState,
            cache = cache,
            metric = metric,
            today = today,
            active = active,
            loading = loading,
            error = error,
            onRetry = onRetry,
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val itemWidth = constraints.maxWidth
            var alignedWeekText by rememberSaveable { mutableStateOf(requestedWeek.toString()) }
            var handledLocateRequest by remember { mutableIntStateOf(locateRequest) }
            RegisterRootArchiveReadiness(RootArchiveRetentionSlot.Readiness.Curve) {
                !list.isScrollInProgress && list.layoutInfo.visibleItemsInfo.isNotEmpty() &&
                    requestedWeek == lastWeek && !list.canScrollForward && list.firstVisibleItemScrollOffset == 0 &&
                    selectedDateText == date.toString() && alignedWeekText == requestedWeek.toString() &&
                    handledLocateRequest == locateRequest && maximumMinutes.value == viewportState.value.maximumMinutes &&
                    maximumSongs.value == viewportState.value.maximumSongs &&
                    marker.value == (readDateState.value ?: selectedDateState.value).toEpochDay().toFloat()
            }
            LaunchedEffect(requestedWeek, firstWeek, itemWidth, locateRequest) {
                val explicitLocate = locateRequest != handledLocateRequest
                if (!explicitLocate && alignedWeekText == requestedWeek.toString()) return@LaunchedEffect
                handledLocateRequest = locateRequest
                alignedWeekText = requestedWeek.toString()
                val target = ChronoUnit.WEEKS.between(firstWeek, requestedWeek).toInt().coerceIn(0, weekCount - 1)
                if (policy.animationsEnabled) {
                    val distance = (target - list.firstVisibleItemIndex) * itemWidth - list.firstVisibleItemScrollOffset
                    if (kotlin.math.abs(distance) < itemWidth * 2) {
                        list.animateScrollBy(distance.toFloat(), animationSpec = policy.spatialSpring())
                    } else {
                        list.scrollToItem(target)
                    }
                } else list.scrollToItem(target)
            }
            LazyRow(state = list, userScrollEnabled = active,
                modifier = Modifier.fillMaxWidth().nestedScroll(containScroll).testTag("archive_curve_days")) {
                items(weekCount, key = { firstWeek.plusWeeks(it.toLong()).toEpochDay() }, contentType = { "curve_week" }) { index ->
                    val week = firstWeek.plusWeeks(index.toLong())
                    val samples = remember(week, today, cache) {
                        List(11) { dayIndex ->
                            val value = week.plusDays(dayIndex.toLong() - 2)
                            val day = cache.days[value]
                            ArchiveCurveSample(value, value in cache.coveredDays,
                                day?.let(ArchiveListeningMetric.MINUTES::value) ?: 0f,
                                day?.let(ArchiveListeningMetric.SONGS::value) ?: 0f)
                        }
                    }
                    ArchiveCurveWeekItem(
                        week = week,
                        today = today,
                        readDateState = readDateState,
                        samples = samples,
                        metric = metric,
                        readMix = readMix,
                        readMinuteScale = readMinuteScale,
                        readSongScale = readSongScale,
                        readMarker = readMarker,
                        active = active,
                        onSelect = ::select,
                        modifier = Modifier.width(maxWidth),
                    )
                }
            }

        }
    }
}

private val ARCHIVE_CURVE_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)

@Composable
private fun ArchiveCurveReadingHeader(
    readDateState: State<LocalDate?>,
    viewportState: State<ArchiveCurveViewport>,
    cache: ArchiveCurveCache,
    metric: ArchiveListeningMetric,
    today: LocalDate,
    active: Boolean,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
) {
    val policy = LocalSongMotion.current
    val readDate = readDateState.value
    val unread = viewportState.value.unread
    val hasReading = readDate != null && readDate in cache.coveredDays
    val selectedValue = readDate?.let(cache.days::get)?.let(metric::value) ?: 0f
    val dateLabel = readDate?.let {
        (if (it.year != today.year) "${it.year}年" else "") + it.format(ARCHIVE_CURVE_DATE_FORMATTER)
    } ?: "每日聆听"
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 2.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Crossfade(targetState = (if (hasReading) metric.format(selectedValue) else "—") to metric.unit,
            animationSpec = policy.fade(), label = "archiveCurveReading",
            modifier = Modifier.weight(1f).padding(end = 12.dp)) { reading ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(reading.first, Modifier.weight(1f, fill = false).alignByBaseline().testTag("archive_curve_reading"),
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                    fontSize = 30.sp, lineHeight = 36.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(reading.second, Modifier.alignByBaseline().padding(start = 5.dp),
                    style = MaterialTheme.typography.labelSmall, fontSize = 11.sp,
                    color = secondary, maxLines = 1)
            }
        }
        Column(Modifier.widthIn(max = 148.dp), horizontalAlignment = Alignment.End) {
            Text(dateLabel, style = MaterialTheme.typography.labelMedium,
                color = secondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (error != null && !loading) {
                TextButton(onRetry, enabled = active,
                    modifier = Modifier.heightIn(min = 32.dp).testTag("archive_curve_retry"),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)) {
                    Text("读取失败 · 重试", style = MaterialTheme.typography.labelSmall, fontSize = 10.sp)
                }
            } else if (!hasReading || unread) {
                Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (active) CircularProgressIndicator(Modifier.size(9.dp), strokeWidth = 1.dp,
                        color = secondary.copy(alpha = .7f))
                    Text("正在读取", Modifier.padding(start = 4.dp),
                        color = secondary, style = MaterialTheme.typography.labelSmall, fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun ArchiveCurveWeekItem(
    week: LocalDate,
    today: LocalDate,
    readDateState: State<LocalDate?>,
    samples: List<ArchiveCurveSample>,
    metric: ArchiveListeningMetric,
    readMix: () -> Float,
    readMinuteScale: () -> Float,
    readSongScale: () -> Float,
    readMarker: () -> Float,
    active: Boolean,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    ArchiveListeningPlot(
        week, today, readDateState.value, samples, metric, readMix,
        readMinuteScale, readSongScale, readMarker, active, onSelect, modifier,
    )
}

/** The independent curve reader uses the repository's complete three-month daily range. */
internal fun archiveListeningSnapshotWindow(month: YearMonth?, today: LocalDate): Pair<LocalDate, LocalDate>? {
    if (month == null || month > YearMonth.from(today)) return null
    val earliest = LocalDate.of(1, 1, 1)
    val first = if (month.year == 1 && month.monthValue <= 2) earliest else month.minusMonths(2).atDay(1)
    val end = month.atEndOfMonth()
    return maxOf(earliest, startOfWeek(first)) to minOf(end.plusDays((7 - end.dayOfWeek.value).toLong()), today)
}

@Composable
private fun ArchiveListeningMetricSwitch(metric: ArchiveListeningMetric,
    onMetric: (ArchiveListeningMetric) -> Unit, active: Boolean) {
    val policy = LocalSongMotion.current
    val metrics = ArchiveListeningMetric.entries
    val items = remember { metrics.map { GlassTabItem(it.label, SoftLiquidGlyph.LIBRARY) } }
    val currentOnMetric by rememberUpdatedState(onMetric)
    ProvideSongChromePlaybackMaterial(source = LocalGlassBackgroundBackdrop.current,
        dark = !LocalGlassDarkInk.current, reducedMotion = !policy.animationsEnabled) {
        Box(Modifier.width(104.dp).height(48.dp).testTag("archive_metric_switch")
            .pointerInput(active) {
                if (!active) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val inset = 8.dp.toPx()
                    // The lens owns its central 32dp. Only the two outer strips extend its hit area.
                    if (down.position.y in inset..(size.height - inset)) return@awaitEachGesture
                    down.consume()
                    val up = waitForUpOrCancellation()
                    if (up != null && size.width > 0) {
                        up.consume()
                        currentOnMetric(metrics[(up.position.x / size.width * 2f).toInt().coerceIn(0, 1)])
                    }
                }
            }, contentAlignment = Alignment.Center) {
            SongChromeNavigationLens(selectedIndex = metric.ordinal, items = items,
                onSelect = { onMetric(metrics[it]) }, onReveal = {}, collapse = { 0f }, verticalCollapse = { 0f },
                enabled = active, modifier = Modifier.fillMaxWidth().height(32.dp),
                navigationLabel = "聆听统计指标", itemTestTag = { "archive_metric_${metrics[it].name.lowercase()}" },
                itemContent = { index, color ->
                    Text(metrics[index].label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                })
        }
    }
}
