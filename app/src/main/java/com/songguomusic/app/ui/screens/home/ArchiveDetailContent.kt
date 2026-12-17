package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.musicarchive.sameSong
import java.time.LocalDate

internal fun archiveDetailTitle(target: ArchiveDetail): String = when (target) {
    is ArchiveDetail.Day -> "当天记录"
    is ArchiveDetail.Track -> "歌曲历程"
    is ArchiveDetail.Record -> "聆听记录"
}

internal data class ArchiveDetailRenderSnapshot(val key: String, val state: MusicArchiveState)

/** A source card owns its last matching facts while the shared reader serves a child. */
private fun archiveDetailRenderState(
    target: ArchiveDetail,
    live: MusicArchiveState,
    previous: MusicArchiveState?,
): MusicArchiveState {
    if (target !is ArchiveDetail.Track) return live
    val own = live.trackHistory?.takeIf { it.reference.sameSong(target.reference) }
    return if (own != null || previous == null) live else live.copy(
        trackHistory = previous.trackHistory,
        trackHistoryLoading = previous.trackHistoryLoading,
        trackHistoryError = previous.trackHistoryError,
    )
}

@Composable
internal fun ArchiveDetailContent(
    session: ArchiveDetailSession,
    state: MusicArchiveState,
    actions: MusicArchiveActions,
    historyActions: ArchiveHistoryActions,
    isPageActive: Boolean,
    recordActionsEnabled: Boolean,
    onDay: (LocalDate) -> Unit,
    daySections: (ArchivePageItems) -> Unit,
) {
    val target = session.target
    val renderKey = session.sourceKey
    val retained = session.renderSnapshot?.takeIf {
        it.key == renderKey && it.state.excludedSources == state.excludedSources &&
            it.state.includeShortListening == state.includeShortListening
    }?.state
    val renderState = if ((!isPageActive || session.panel.closing) && retained != null) retained
        else archiveDetailRenderState(target, state, retained)
    SideEffect {
        if (isPageActive && !session.panel.closing) {
            session.renderSnapshot = ArchiveDetailRenderSnapshot(renderKey, renderState)
        }
    }
    val sections = ArchivePageItems()
    when (target) {
        is ArchiveDetail.Track -> sections.trackHistorySections(session, target, renderState, actions)
        is ArchiveDetail.Day -> daySections(sections)
        is ArchiveDetail.Record -> sections.item("record-detail") {
            ArchiveRecordDetails(
                target.entry,
                recordActionsEnabled && state.operation == null && isPageActive && !session.panel.closing,
                historyActions,
            ) {
                onDay(target.entry.date)
                historyActions.locate(target.entry)
            }
        }
    }
    LazyColumn(
        state = session.scroll,
        modifier = Modifier.fillMaxSize().testTag("archive_detail_content"),
        contentPadding = PaddingValues(bottom = 24.dp),
        userScrollEnabled = isPageActive && !session.panel.closing,
    ) {
        items(sections.entries, key = { it.key }, contentType = { it.key }) { section -> section.content() }
    }
}
