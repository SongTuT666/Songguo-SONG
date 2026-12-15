package com.songguomusic.app.player.fusion

import android.content.Context
import android.os.SystemClock
import android.system.Os
import com.songguomusic.app.ai.StemResources
import com.songguomusic.app.ai.StemModel
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.network.SongHttpClients
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Orchestrated on the main thread. All filesystem, codec and DSP work runs off it. */
internal class FusionPreparation(
    private val context: Context, private val clients: SongHttpClients,
    private val persistScope: CoroutineScope? = null,
    private val phrases: suspend (Song)->SungPhrases = { SungPhrases.NONE },
) {
    private val disk = playbackFusionCache(context.cacheDir)
    private val memory = FusionReuse()
    private val reviewedStandardKeys = LinkedHashSet<String>()
    private val worker = Mutex()
    private val resources = StemResources.get(context)
    @Volatile private var generation = 0L
    @Volatile private var enabled = false
    private var configuredLimitMb = -1
    private var clearing = false

    // Called on the player thread. Let current plans finish for playback, but
    // discard their cache writes, including retries and slowly returning reads.
    suspend fun clearCache(): Long? {
        if (clearing) return null
        clearing = true
        memory.clear()
        synchronized(reviewedStandardKeys) { reviewedStandardKeys.clear() }
        StemClient.releaseWarm()
        try {
            return withContext(Dispatchers.IO + NonCancellable) { disk.clear() }
        } finally {
            clearing = false
        }
    }

    fun observeAI(onChange: () -> Unit, onRemoval: () -> Unit) {
        var previous = resources.state
        resources.watch { state ->
            if (previous.enabled != state.enabled) {
                forget()
                if (!state.enabled) StemClient.releaseWarm()
                onChange()
            }
            if (previous.ready && !state.ready) onRemoval()
            previous = state
        }
    }

    fun releaseWarmWorker() {
        StemClient.releaseWarm()
    }

    suspend fun clearAI() {
        synchronized(reviewedStandardKeys) { reviewedStandardKeys.clear() }
        StemClient.releaseWarm()
        withContext(Dispatchers.IO) { disk.clearAI() }
    }

    fun current(job: StemJob) = resources.state.enabled && generation == job.revision

    val aiEnabled: Boolean get() = enabled && !clearing && resources.state.enabled

    /**
     * Idle 1-hop lookahead prewarm for B -> C while A is playing with A -> B already armed.
     * Reuses the warm :stems session and writes both .stem blocks and final AI mix to disk
     * so switching to B hits ai_disk / ai_memory in < 150 ms.
     */
    suspend fun prewarm(
        a: Song, b: Song, durationUs: Long, onlineKey: String?, active: () -> Boolean,
    ): String {
        if (!aiEnabled || durationUs < 43_000_000L || !active()) return "ineligible"
        if (freeBytes() < 192L * 1024 * 1024) return "headroom"
        val blocked = withContext(Dispatchers.IO) { StemClient.unavailableReason(context) }
        if (blocked != null) return "resource"
        val revision = generation
        val cacheRevision = disk.revision
        val key = if (a.isLocal || b.isLocal) localKey(a, b, durationUs, onlineKey) else onlineKey
        val modelRevision = StemModel.activeRevision(context.noBackupFilesDir)
        val keys = key?.let { FusionKeys(it, modelRevision) } ?: return "no_key"
        if (memory.get(keys.enhanced, SystemClock.elapsedRealtime()) != null) return "already_memory"
        val alreadyOnDisk = runInterruptible(Dispatchers.IO) {
            disk.hasCachedEntry(keys.enhanced, ai = true) || disk.isReviewedStandard(keys.enhanced, cacheRevision)
        }
        if (alreadyOnDisk) return "already_disk"
        if (!active() || revision != generation || cacheRevision != disk.revision) return "stale"
        val prepared = prepare(
            a = a, b = b, durationUs = durationUs, onlineKey = onlineKey,
            attempt = 0, remainingMs = durationUs / 1000L, pcm = true, forceCompact = false,
        )
        val offer = prepared.offer ?: return "unplanned"
        if (prepared.enhanced) return "ai_cached"
        val job = prepared.refinement ?: return "standard_only"
        prepared.refinement = null
        if (!active() || !current(job)) return "cancelled"
        val result = try {
            refine(job, offer) { active() && current(job) }
        } catch (_: java.io.IOException) {
            return "read_error"
        }
        if (result != null && active() && current(job)) {
            saveReview(job, offer, result)
            return "ai_${result.label}"
        }
        return "cancelled"
    }

    fun retryJob(previous: StemJob, a: Song, b: Song) =
        StemJob(previous.key, previous.revision, previous.baseKey, recheckHeadroom = true, cacheRevision = previous.cacheRevision) {
            readEdgePair(a, b)
        }

    private suspend fun readEdgePair(a: Song, b: Song): Pair<TrackClip, TrackClip> {
        val parallel = Runtime.getRuntime().availableProcessors() >= 6 && freeBytes() >= 160L * 1024 * 1024
        return readFusionWindows(parallel) { tail -> edge(if (tail) a else b, tail, false) }
    }

    suspend fun refine(job: StemJob, base: FusionOffer, canRetry: () -> Boolean): StemResult? {
        if (!current(job)) return null
        val blocked = withContext(Dispatchers.IO) { StemClient.unavailableReason(context) }
        if (blocked != null) return StemResult(null, "resource", note = blocked)
        if (job.recheckHeadroom && !FusionCapacity.awaitCachedHeadroom({ current(job) }, ::freeBytes))
            return if (current(job)) StemResult(null, "headroom") else null
        return prepareStems(context, disk, job, base, canRetry) { current(job) }?.takeIf { current(job) }
    }

    // Arm the selected print first. Slow storage must not lose a race to the decoder.
    suspend fun saveReview(job: StemJob, base: FusionOffer, result: StemResult) {
        if (!enabled || !current(job) || job.key == null) return
        val upgraded = result.offer
        if (upgraded != null) {
            remember(job.key, upgraded, job.revision, job.cacheRevision, ai = true)
        } else if (result.reviewedStandard) {
            // Bind standard-winning decisions strictly to keys.enhanced (e.g. stems-31)
            // instead of stripping StemSpan from edit-27, so future stems-* upgrades
            // and clearAI() can cleanly re-evaluate the cached standard bridge.
            rememberReviewedStandard(job.key, job.revision, job.cacheRevision)
        }
    }

    private suspend fun isReviewedStandard(enhancedKey: String, cacheRevision: Long): Boolean {
        if (synchronized(reviewedStandardKeys) { enhancedKey in reviewedStandardKeys }) return true
        val hit = runInterruptible(Dispatchers.IO) { disk.isReviewedStandard(enhancedKey, cacheRevision) }
        if (hit) {
            synchronized(reviewedStandardKeys) {
                if (reviewedStandardKeys.size >= 64) {
                    reviewedStandardKeys.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
                }
                reviewedStandardKeys.add(enhancedKey)
            }
        }
        return hit
    }

    private suspend fun rememberReviewedStandard(key: String, revision: Long, cacheRevision: Long) {
        if (!enabled || clearing || generation != revision || disk.revision != cacheRevision) return
        synchronized(reviewedStandardKeys) {
            reviewedStandardKeys.remove(key)
            if (reviewedStandardKeys.size >= 64) {
                reviewedStandardKeys.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
            }
            reviewedStandardKeys.add(key)
        }
        withContext(Dispatchers.IO) {
            synchronized(disk) {
                if (generation == revision) disk.writeReviewedStandard(key, cacheRevision)
            }
        }
    }

    private suspend fun remember(
        key: String, offer: FusionOffer, revision: Long, cacheRevision: Long,
        ai: Boolean = false, asyncDisk: Boolean = false,
    ) {
        if (!enabled || clearing || generation != revision || disk.revision != cacheRevision) return
        memory.put(key, offer, SystemClock.elapsedRealtime())
        val writeTask = suspend {
            synchronized(disk) {
                if (generation == revision) disk.write(key, offer, ai, cacheRevision)
            }
        }
        val bg = persistScope
        if (asyncDisk && bg != null) {
            bg.launch(Dispatchers.IO) { writeTask() }
        } else {
            withContext(Dispatchers.IO) { writeTask() }
        }
    }

    suspend fun setLimit(mb: Int) = worker.withLock {
        val clamped = mb.coerceIn(0, 512)
        if (configuredLimitMb == clamped && enabled == (clamped > 0)) return@withLock
        val disabling = enabled && clamped == 0
        enabled = false
        if (disabling) forget()
        withContext(Dispatchers.IO) {
            clearPreviousFusionCache(context.cacheDir)
            disk.setLimitMb(clamped)
        }
        configuredLimitMb = clamped
        enabled = clamped > 0
    }

    fun forget() {
        generation++
        memory.clear()
        synchronized(reviewedStandardKeys) { reviewedStandardKeys.clear() }
    }

    // A content ID can be reused. Require actual access and a version of both
    // files, even on memory hits. Never persist filesystem paths or MediaStore IDs.
    private fun localIdentity(song: Song): String? = try {
        context.contentResolver.openFileDescriptor(song.contentUri, "r")?.use {
            val s = Os.fstat(it.fileDescriptor)
            if (s.st_size <= 0 || s.st_mtime <= 0L) null else
                "${song.id}:${song.durationMs}:${s.st_dev}:${s.st_ino}:${s.st_size}:${s.st_mtime}:${s.st_ctime}"
        }
    } catch (_: Exception) {
        null
    }

    private suspend fun localKey(a: Song, b: Song, durationUs: Long, remote: String?): String? = withContext(Dispatchers.IO) {
        val x = if (a.isLocal) localIdentity(a) ?: return@withContext null else null
        val y = if (b.isLocal) localIdentity(b) ?: return@withContext null else null
        fusionFileKey(durationUs, x, y, remote)
    }

    private fun freeBytes(): Long = Runtime.getRuntime().run { maxMemory() - (totalMemory() - freeMemory()) }

    suspend fun prepare(
        a: Song, b: Song, durationUs: Long, onlineKey: String?,
        attempt: Int, remainingMs: Long, pcm: Boolean, forceCompact: Boolean, bufferedMs: Long = 0L,
    ): PreparedFusion = worker.withLock {
        val revision = generation
        val cacheRevision = disk.revision
        val key = if (!enabled || clearing) null else if (a.isLocal || b.isLocal) localKey(a,b,durationUs,onlineKey) else onlineKey
        val modelRevision = StemModel.activeRevision(context.noBackupFilesDir)
        val keys = key?.let { FusionKeys(it, modelRevision) }
        fun reusable() = key != null && enabled && !clearing && revision == generation && cacheRevision == disk.revision
        val ai = resources.state.enabled && pcm
        // A late seek may still have time for a normal tail. Never let an
        // early cached render that cannot be entered mask the shorter route.
        var preserveEarly = false
        fun reachable(t: FusionTimeline): Boolean {
            if (t.durationUs != durationUs) return false
            if (t.canEnter(durationUs-remainingMs.coerceIn(0L,durationUs/1000)*1000)) return true
            preserveEarly = true
            return false
        }
        suspend fun cached(id: String, enhanced: Boolean): PreparedFusion? {
            if (!reusable()) return null
            val prefix = if (enhanced) "ai_" else ""
            val hit = memory.get(id, SystemClock.elapsedRealtime())
            if (hit?.offer != null && !reachable(hit.offer.time)) return null
            if (hit != null) return PreparedFusion(hit.offer, prefix+"memory", choice = prefix+"cached", enhanced = enhanced)
            val cached = runInterruptible(Dispatchers.IO) {
                disk.read(id, enhanced)?.also { it.prepareOutput() }
            }
            if (cached == null || !reachable(cached.time) || !reusable()) return null
            memory.put(id, cached, SystemClock.elapsedRealtime())
            return PreparedFusion(cached, prefix+"disk", choice = prefix+"cached", enhanced = enhanced)
        }
        if (ai && keys != null) cached(keys.enhanced, true)?.let { return@withLock it }
        // A ready standard bridge can be armed without another model pass or
        // decoder. If enhancement was interrupted, the player can resume it
        // after arming, using only this request's fresh authorization.
        val standard = if (pcm && keys != null) cached(keys.standard, false) else null
        fun modelNote() = when {
            !resources.state.available -> "设备架构不支持分轨"
            !resources.state.ready -> "模型未就绪"
            !resources.state.enabled -> "AI 增强未启用"
            !pcm -> "当前解码输出不支持整段替换"
            else -> ""
        }
        if (standard != null && (!ai || standard.offer?.span == null)) {
            standard.aiNote = modelNote().ifEmpty { "已缓存的标准成品无待处理分轨" }
            return@withLock standard
        }
        if (standard != null && keys != null && reusable() && isReviewedStandard(keys.enhanced, cacheRevision)) {
            standard.aiNote = "当前 AI 版本复评已保留标准智能"
            return@withLock standard
        }
        // Decoded windows, time-stretched stereo buffers and decoder scratch
        // coexist briefly. Leave room for the actual player on small heaps.
        val heap = Runtime.getRuntime()
        val free = freeBytes()
        val budget = fusionBudget(free, attempt, remainingMs)
        // AI may reuse a complete render above even when seeking close to the seam.
        // A new inference needs both original windows, headroom and enough lead time.
        val compact = forceCompact || (!pcm && (remainingMs < 40_000L || free < 140L*1024*1024)) ||
            budget == FusionBudget.COMPACT || durationUs < 43_000_000L
        val capacity = FusionCapacity(free, heap.maxMemory(), remainingMs, !compact && budget == FusionBudget.FULL)
        val eligible = ai && !compact && remainingMs >= 24_000L && (capacity.sufficient || capacity.canRecover) &&
            !preserveEarly
        fun skipReason() = modelNote().ifEmpty {
            when {
                preserveEarly -> "原过渡入口已过"
                durationUs < 43_000_000L -> "前曲时长不足 43 秒"
                remainingMs < 24_000L -> "剩余不足 24 秒"
                forceCompact -> "重试剩余时间或资源有限"
                compact || !eligible -> "应用堆余量不足（${free shr 20} MiB）"
                else -> "选段没有可供分轨的区间"
            }
        }
        if (standard != null) {
            if (eligible && reusable()) {
                standard.refinement = StemJob(keys?.enhanced, revision, keys?.standard, !capacity.sufficient, cacheRevision) {
                    readEdgePair(a, b)
                }
            }
            if (standard.refinement == null) standard.aiNote = skipReason()
            return@withLock standard
        }

        if (budget == FusionBudget.WAIT) {
            memory.clear()
            return@withLock PreparedFusion(null, "memory_limit")
        }
        val parallel = parallelFusionWindows(free, heap.availableProcessors(), remainingMs, bufferedMs,
            attempt, !a.isLocal && !b.isLocal, pcm && !compact) ||
            (a.isLocal && b.isLocal && pcm && !compact && attempt == 0 &&
                heap.availableProcessors() >= 6 && free >= 192L * 1024 * 1024)
        var reusableEdit = false
        val analysis = try {
            analyze(a, b, durationUs, compact = compact, pcm = pcm, parallel = parallel,
                review = ReviewBudget.forPlayback(free,remainingMs,a.isLocal && b.isLocal), capacity = capacity) { tail, head, plan, afterRead ->
                reusableEdit = capacity.reusable(afterRead)
                if (eligible && plan.offer?.span != null && revision == generation && resources.state.enabled) {
                    val alternate = plan.alternate
                    plan.alternate = null
                    plan.refinement = StemJob(keys?.enhanced, revision, keys?.standard?.takeIf { reusableEdit },
                        !capacity.sufficient && !capacity.recovered(afterRead), cacheRevision, alternate) { tail to head }
                } else {
                    plan.alternate = null
                }
            }
        } catch (_: OutOfMemoryError) {
            memory.clear()
            // Never reload a pre-arrangement or unversioned print after a
            // failed allocation. The current standard key was checked above.
            return@withLock PreparedFusion(null, "allocation")
        }
        if (analysis.refinement == null && analysis.aiNote.isBlank()) analysis.aiNote = skipReason()
        // Save the selected full PCM even while AI is pending. Write the disk copy
        // asynchronously when persistScope is available so enhanceFusion starts immediately.
        if (reusableEdit && analysis.offer != null && keys != null && reusable() && analysis.origin != "compact" && !preserveEarly) {
            remember(keys.standard, analysis.offer, revision, cacheRevision, asyncDisk = analysis.refinement != null)
        }
        analysis
    }

    private suspend fun edge(song: Song, tail: Boolean, compact: Boolean): TrackClip =
        if (song.isLocal) runInterruptible(Dispatchers.IO) { LocalAudio.decode(context, song.contentUri, tail, compact) }
        else decodeFusionClip(clients, song, tail, compact)

    private suspend fun analyze(
        current: Song, next: Song, durationUs: Long, compact: Boolean, pcm: Boolean, review: ReviewBudget, capacity: FusionCapacity, parallel: Boolean,
        onPlanned: (TrackClip, TrackClip, PreparedFusion, Long) -> Unit,
    ): PreparedFusion {
        // Use the same account-scoped lyric cache as the UI. Do not look
        // up words on PCM cache hits, live overlaps or critical late seeks.
        // Playback never waits on a lyric request.
        val readStart = SystemClock.elapsedRealtime()
        val (a,b) = coroutineScope {
            val guides = capacity.readHints
            val left = if (guides) async(Dispatchers.IO) { phrases(current) } else null
            val right = if (guides) async(Dispatchers.IO) { phrases(next) } else null
            try {
                val (x,y) = readFusionWindows(parallel) { tail ->
                    edge(if (tail) current else next, tail, compact)
                }
                // Fast range reads on a new device can beat the first lyric request.
                // Give both running requests ONE shared grace period, never a new lookup.
                if (left != null && right != null && (!left.isCompleted || !right.isCompleted)) {
                    withTimeoutOrNull(750L) { left.join(); right.join() }
                }
                val i = if (left?.isCompleted==true) x.withPhrases(left.await()) else x
                val j = if (right?.isCompleted==true) y.withPhrases(right.await()) else y
                i to j
            } finally {
                left?.cancel()
                right?.cancel()
            }
        }
        val readMs = SystemClock.elapsedRealtime() - readStart
        val afterRead = freeBytes()
        val options = capacity.review(review, afterRead)
        val detailed = capacity.detailed(afterRead)
        return runInterruptible(Dispatchers.Default) {
            // Scan peaks on the same worker as the render. The caller resumes
            // on the player thread for publication and must never walk the PCM.
            planFusion(a, b, durationUs, compact, pcm, options, detailed).also { it.offer?.prepareOutput() }
        }.also {
            if (it.offer == null) it.aiNote = when {
                !pcm -> "当前解码输出不支持整段替换"
                a.sourceRate !in 32_000..192_000 || b.sourceRate !in 32_000..192_000 ->
                    "采样率超出支持范围（${a.sourceRate} / ${b.sourceRate} Hz）"
                a.hasGaplessTrim || b.hasGaplessTrim -> "音频带有首尾裁切标记"
                kotlin.math.abs(a.durationSec * 1e6 - durationUs) > 100_000 -> "前曲解码时长不匹配"
                b.startSec > .05 -> "后曲起始时间偏移"
                else -> "未找到可合成的过渡区间"
            }
            it.readMs = readMs
            it.parallelWindows = parallel
            it.capacity = "${capacity.initial shr 20}/${afterRead shr 20}/${if (detailed) options.count else 0}"
            onPlanned(a, b, it, afterRead)
        }
    }
}

/** Pure policy gate for idle 1-hop B -> C lookahead prewarming. */
internal fun shouldRunFusionLookahead(
    aiEnabled: Boolean,
    isPlaying: Boolean,
    isMixing: Boolean,
    preparingPrimaryAi: Boolean,
    remainingMs: Long,
    nextDurationMs: Long,
    playMode: com.songguomusic.app.player.PlayMode,
    powerSaveMode: Boolean,
    thermalThrottled: Boolean,
    sameTrack: Boolean,
    eitherTrial: Boolean,
    sleepWaitingForTrackEnd: Boolean,
): Boolean {
    if (!aiEnabled || !isPlaying || isMixing || preparingPrimaryAi) return false
    if (remainingMs < 55_000L || nextDurationMs < 43_000L) return false
    if (playMode == com.songguomusic.app.player.PlayMode.REPEAT_ONE ||
        playMode == com.songguomusic.app.player.PlayMode.SHUFFLE) return false
    if (powerSaveMode || thermalThrottled || sameTrack || eitherTrial || sleepWaitingForTrackEnd) return false
    return true
}
