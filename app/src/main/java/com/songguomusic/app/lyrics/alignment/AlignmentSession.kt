package com.songguomusic.app.lyrics.alignment

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.songguomusic.app.data.model.LyricDocument
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One ordinary player screen, one authorization-bound curve, one model activation.
 * Keep decisions (including rejections and late work), never the PCM, graph or a file handle.
 * The screen may stop observing while on the cover or while a document picker is open.
 */
internal class AlignmentSession(
    private val original: LyricDocument,
    private val curve: Any,
    private val activation: Any,
    private val durationMs: Long,
) {
    private val lock = Mutex()
    private val queue by lazy(LazyThreadSafetyMode.NONE) { AlignmentQueue(original, durationMs) }
    private var displayed by mutableStateOf<AlignedPage?>(null)

    fun matches(document: LyricDocument, recording: Any, token: Any, duration: Long): Boolean =
        curve === recording && activation === token && durationMs == duration && original == document

    /** Called off main. A cancelled inference must unwind before another visit uses the queue. */
    suspend fun runExclusive(block: suspend (AlignmentQueue) -> Unit) = lock.withLock { block(queue) }

    /** Called on main from inside runExclusive, after checking media ownership and activation. */
    fun commit(proposal: AlignedPage, now: Long): Boolean {
        if (!queue.accept(proposal, now)) return false
        displayed = proposal
        return true
    }

    /** Publishes an already-verified disk-cached alignment snapshot immediately on Main. */
    fun publishRestored(page: AlignedPage) {
        if (page.original === original) displayed = page
    }

    /** A reloaded but identical sheet can own the same display-only overlay. */
    fun displayFor(document: LyricDocument): AlignedPage? {
        val page = displayed ?: return null
        if (page.original === document) return page
        if (original != document) return null
        return AlignedPage(document, page.display, page.timeline, page.commitBeforeMs, page.changed)
    }
}
