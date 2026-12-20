package com.songguomusic.app.lyrics.alignment

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.visual.emily.SongVocalCurve
import com.songguomusic.app.visual.emily.SongVocalCurveService
import com.songguomusic.app.visual.emily.VocalCurveEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "SongLyricAlign"

private class PlayerHistory { var session: AlignmentSession? = null }

/** Player screen lifetime only. The overlay never enters the repository, lock screen, queue or immersive stage. */
@Composable
internal fun rememberAlignedPage(
    song: Song?, document: LyricDocument?, curve: SongVocalCurve?,
    positionMs: () -> Long, eligible: Boolean, allowNewWork: Boolean,
): AlignedPage? {
    // Keep the last decisions across horizontal paging, but no active collector or worker.
    val history = remember(song) { PlayerHistory() }
    if (!eligible || song == null || document == null || curve == null) return null
    val context = LocalContext.current.applicationContext
    val resources = remember(context) { AlignmentResources.get(context) }
    val state by resources.state.collectAsState()
    if (state != AlignmentResources.State.ACTIVE) {
        SideEffect { history.session = null }
        return null
    }
    val token = resources.generation.collectAsState().value
    val service = remember(context) {
        EntryPointAccessors.fromApplication(context, VocalCurveEntryPoint::class.java).songVocalCurveService()
    }
    val diskCache = remember(context) {
        AlignmentResultDiskCache(java.io.File(context.cacheDir, "lyric-alignment-cache-v1"))
    }
    val clock by rememberUpdatedState(positionMs)
    val session = remember(history, document, curve, token) {
        history.session?.takeIf { it.matches(document, curve, token, song.durationMs) }
            ?: AlignmentSession(document, curve, token, song.durationMs)
    }
    SideEffect { history.session = session }
    val page by remember(session, document) { derivedStateOf { session.displayFor(document) } }
    LaunchedEffect(session, service, allowNewWork) {
        // Keep the accepted display page during a duet, but release decoder and inference.
        if (!allowNewWork) return@LaunchedEffect
        try {
            if (!resources.isActive(token) || !service.ownsCurve(song, curve)) return@LaunchedEffect
            if (session.displayFor(document) != null) Log.i(TAG, "resume=page")
            withContext(Dispatchers.Default) {
                session.runExclusive { queue ->
                    val cacheKey = diskCache.cacheKey(song.stableKey, document, song.durationMs)
                    if (session.displayFor(document) == null) {
                        val cachedRows = withContext(Dispatchers.IO) { diskCache.read(cacheKey, document) }
                        if (cachedRows.isNotEmpty()) {
                            val restored = queue.restoreCached(cachedRows)
                            if (restored != null) {
                                withContext(Dispatchers.Main.immediate) {
                                    if (resources.isActive(token) && service.ownsCurve(song, curve)) {
                                        session.publishRestored(restored)
                                    }
                                }
                                Log.i(TAG, "cacheHit=${restored.changed.size}")
                            }
                        }
                    }
                    service.alignUpcoming(song, curve, resources, token, session, queue, diskCache, cacheKey) { clock() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "fallback=" + e.javaClass.simpleName)
        } catch (_: LinkageError) {
            Log.i(TAG, "runtime unavailable")
        }
    }
    return page?.takeIf { resources.isActive(token) }
}

/** UI observes only a complete immutable result. Input, model, inference, score and timeline
 * compilation all run on the existing low-priority analysis executor. */
private suspend fun SongVocalCurveService.alignUpcoming(
    song: Song, curve: SongVocalCurve, resources: AlignmentResources, token: Any,
    overlay: AlignmentSession, queue: AlignmentQueue,
    diskCache: AlignmentResultDiskCache, cacheKey: String, positionMs: () -> Long,
) {
    if (!queue.hasEligibleRows()) return
    val job = currentCoroutineContext()
    var accepted = 0
    var savedCount = queue.acceptedLinesSnapshot().size
    suspend fun persistIfGrown() {
        val snapshot = queue.acceptedLinesSnapshot()
        if (snapshot.size > savedCount) {
            savedCount = snapshot.size
            withContext(Dispatchers.IO) { diskCache.write(cacheKey, snapshot) }
        }
    }
    suspend fun commit(position: Long) {
        val proposal = queue.prepare(position) ?: return
        var committed = false
        withContext(Dispatchers.Main.immediate) {
            if (resources.isActive(token) && ownsCurve(song, curve) && overlay.commit(proposal, positionMs())) {
                accepted += proposal.changed.size
                committed = true
            }
        }
        if (committed) persistIfGrown()
    }
    suspend fun waitForClock(position: Long) {
        snapshotFlow { positionMs() / 320L }.first { it != position / 320L }
    }
    while (job.isActive && resources.isActive(token)) {
        // A revisit during an admitted line must not decode the file or open ONNX
        // just to discover that the next four rows have already been checked.
        val position = positionMs()
        commit(position)
        if (queue.next(position) == null) {
            waitForClock(position)
            continue
        }
        val start = SystemClock.elapsedRealtime()
        var idle = false
        withContext(Dispatchers.Main.immediate) {
            withAlignmentAudio(song, curve) { recording, valid, decoder ->
                val bundle = resources.readActive() ?: return@withAlignmentAudio
                val context = currentCoroutineContext()
                fun active() = context.isActive && resources.isActive(token) && valid()
                if (!active()) return@withAlignmentAudio
                val session = AcousticKernel.open(bundle.graph) ?: return@withAlignmentAudio
                session.use {
                    var count = 0
                    var reader = decoder
                    while (active()) {
                        val now = positionMs()
                        commit(now)
                        val window = queue.next(now)
                        if (window == null) {
                            // Finish once and release the codec before suspending. Retain only the
                            // bounded mono buffer, never a codec across a long pause.
                            val remaining = reader
                            if (remaining != null) {
                                runInterruptible { remaining.drain() }
                                reader = null
                                continue
                            }
                            // Free decoded audio and the native session after a long pause.
                            if (withTimeoutOrNull(30_000L) { waitForClock(now) } == null) {
                                idle = true
                                break
                            }
                            continue
                        }
                        val syllables = bundle.dictionary.pronounce(window.line.text)
                        if (syllables != null && syllables.size >= 2) {
                            reader?.let { runInterruptible { it.readThrough(window.limitMs) } }
                            if (!active()) break
                            // A seek or a slow decode can move the admission window while waiting for PCM.
                            if (queue.next(positionMs()) !== window) continue
                        }
                        val result = if (syllables == null || syllables.size < 2) null else try {
                            val frames = session.predict(recording, window, ::active)
                            if (frames == null || !active()) null else {
                                val phones = syllables.map { it.phones }
                                val level = { ms: Long -> curve.level(ms.toDouble()) }
                                SingingCtc.align(
                                    frames, phones, window.audioStartMs, window.line.timeMs,
                                    window.limitMs, level, cancelled = { !active() },
                                )?.checkVocalReentry(frames, phones, window.audioStartMs, level)
                                    ?.checkSyllableSequence(frames, phones, window.audioStartMs)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        context.ensureActive()
                        if (!active()) break
                        queue.finish(window, syllables, result)
                        val admitted = result != null && result.evidence.rejection == null
                        val elapsed = SystemClock.elapsedRealtime() - start
                        if (++count <= 4) Log.i(TAG, "line=$count admitted=$admitted shown=$accepted elapsedMs=$elapsed")
                    }
                }
            }
        }
        if (!idle) return
    }
}
