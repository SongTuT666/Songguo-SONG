package com.songguomusic.app.player.fusion

import android.content.Context
import com.songguomusic.app.ai.StemModel
import com.songguomusic.app.ai.StemSignal
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

/** Bounded 1-thread async stem disk writer so 11 MB .stem writes never stall the inference receive loop. */
private val stemDiskWriteExecutor: ThreadPoolExecutor by lazy {
    ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread({
            runCatching { android.os.Process.setThreadPriority(5) }
            task.run()
        }, "SONG-StemDiskWrite").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
}

internal class StemResult(val offer: FusionOffer?, val label: String, private val full: Boolean = false,
                          val note: String = "") {
    val reviewedStandard: Boolean get() = offer == null && full

    // A shorter enhancement still has a complete, approved stereo print.
    // Only seal a standard result when the entire intended edit was reviewed.
    // Transient refusals leave its editable cache entry intact for next time.
    fun selectedForReplay(base: FusionOffer): FusionOffer? = when {
        offer != null -> offer
        full -> base.reviewedStandard()
        else -> null
    }
}

/**
 * The standard offer is armed before starting this pass. Process one authorized
 * fragment at a time, including cache hits. A partial pass is never offered to
 * the player, but verified fragments can be reused after a seek or cancellation.
 */
internal suspend fun prepareStems(
    context: Context, disk: FusionDiskCache, job: StemJob, base: FusionOffer,
    canRetry: () -> Boolean = { true }, current: () -> Boolean,
): StemResult? {
    val runtime = Runtime.getRuntime()
    fun budget(reserve: Long = 0L) = StemWindows.budget(
        runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())-reserve,base.samples.size)
    if (budget() == 0) return StemResult(null,"headroom")
    var clips: Pair<TrackClip, TrackClip>? = job.takeEdges() ?: return null
    if (!current()) return null
    // A small allowance for the two edit lists keeps their own allocations
    // from tipping the second headroom check below an integral-second boundary.
    val limit = budget(2L*1024*1024)
    if (limit==0) return StemResult(null,"headroom")
    val span = checkNotNull(base.span)
    val full = limit >= minOf(StemWindows.MAX_FRAMES, span.leave-span.enter)
    val altOffer = job.takeAlternate()
    val freeBeforeCapture = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    val captured = runInterruptible(Dispatchers.Default) {
        val edges = checkNotNull(clips)
        val primary = StemPair.capture(base, edges.first, edges.second, limit)
        val alternate = if (primary != null && altOffer != null && freeBeforeCapture >= 180L * 1024 * 1024) {
            StemPair.captureShared(altOffer, edges.first, edges.second, primary, limit)
        } else null
        primary to alternate
    }
    // Release wrapper clip references immediately; StemDeck releases raw PCM right after aligned().
    clips = null
    val pair = captured.first ?: return StemResult(null, "span", full = false)
    val altPair = captured.second
    if (!current()) return null
    if (budget()<pair.count) return StemResult(null,"headroom")
    class Missing(val piece: StemPair.Piece, var id: String?, var precomputedInput: FloatArray? = null)
    // Calls to accept() are sequential, including cache hits. Reuse one
    // restore buffer across the entire job, never across concurrent pairs.
    val modelRevision = runInterruptible(Dispatchers.IO) { StemModel.activeRevision(context.noBackupFilesDir) }
    val resampled = runInterruptible(Dispatchers.Default) { FloatArray(2*StemSignal.INPUT) }
    val freeNow = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    var parallelRestoreBuffers: Array<FloatArray>? = if (
        runtime.availableProcessors() >= 4 && freeNow >= 120L * 1024 * 1024
    ) {
        runInterruptible(Dispatchers.Default) {
            arrayOf(resampled, FloatArray(2 * StemSignal.INPUT), FloatArray(2 * StemSignal.INPUT))
        }
    } else null
    val missing = ArrayList<Missing>()
    val canHitDiskStems = job.key != null && job.cacheRevision == disk.revision &&
        runInterruptible(Dispatchers.IO) { disk.hasCachedStems() }
    val slots = arrayOfNulls<FloatArray>(2)
    fun vacant(i: Int) = slots[i] ?: FloatArray(StemBlocks.COUNT).also { slots[i] = it }
    var restored: Array<FloatArray>? = null
    var retainedInputs = 0
    val maxRetained = if (freeNow >= 160L * 1024 * 1024) 4 else 2
    if (!canHitDiskStems) {
        for (piece in pair.pieces) {
            currentCoroutineContext().ensureActive()
            if (!current()) return null
            missing += Missing(piece, null)
        }
    } else {
        // Probe in bounded parallel micro-batches so 65-tap resampling + SHA-256
        // utilize multiple cores while piece.accept() remains strictly sequential.
        val batchWidth = if (maxRetained >= 4 && pair.pieces.size >= 3) 3 else minOf(2, pair.pieces.size)
        val probePool = ArrayDeque<FloatArray>(batchWidth)
        val digestPool = Array(batchWidth) { ByteArray(StemBlocks.BLOCK) }
        var baseIdx = 0
        while (baseIdx < pair.pieces.size) {
            currentCoroutineContext().ensureActive()
            if (!current()) return null
            val endIdx = minOf(baseIdx + batchWidth, pair.pieces.size)
            val batchCount = endIdx - baseIdx
            val batchBufs = Array(batchCount) {
                if (probePool.isNotEmpty()) probePool.removeFirst() else FloatArray(StemBlocks.COUNT)
            }
            val hashed = coroutineScope {
                List(batchCount) { j ->
                    async(Dispatchers.Default) {
                        val piece = pair.pieces[baseIdx + j]
                        val input = piece.input(batchBufs[j])
                        val id = StemBlocks.digest(input, modelRevision, digestPool[j])
                        input to id
                    }
                }.map { it.await() }
            }
            for (j in 0 until batchCount) {
                currentCoroutineContext().ensureActive()
                if (!current()) return null
                val piece = pair.pieces[baseIdx + j]
                val (input, id) = hashed[j]
                val accepted = runInterruptible(Dispatchers.IO) {
                    val cached = disk.readStems(id, restored, job.cacheRevision)?.also { restored = it }
                    cached != null && piece.accept(
                        input, cached, resampled, altPair,
                        alreadyVerified = false,
                        parallelBuffers = parallelRestoreBuffers,
                    )
                }
                if (accepted) {
                    probePool.addLast(input)
                } else {
                    val keep = if (retainedInputs < maxRetained) {
                        retainedInputs++
                        input
                    } else {
                        probePool.addLast(input)
                        null
                    }
                    missing += Missing(piece, id, keep)
                }
            }
            baseIdx = endIdx
        }
        // Seed the ping-pong slots with any spare probe buffers to avoid re-allocating during split().
        var slotIdx = 0
        while (slotIdx < 2 && probePool.isNotEmpty()) {
            slots[slotIdx++] = probePool.removeFirst()
        }
        probePool.clear()
    }
    if (!current()) return null
    // A cache hit overwrites every lane before use. Release its scratch
    // before the service supplies the first live response.
    restored = null
    val digestScratch = ByteArray(StemBlocks.BLOCK)
    var resumed = 0
    if (missing.isNotEmpty()) {
        var rejected = false
        var failure = ""
        var failureStatus = StemStatus.UNKNOWN
        var received = 0
        val canCacheStems = job.key != null && job.cacheRevision == disk.revision
        val freeForWrite = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        var asyncWriteParts: Array<FloatArray>? = if (canCacheStems && freeForWrite >= 160L * 1024 * 1024) {
            Array(4) { FloatArray(StemBlocks.COUNT) }
        } else null
        var asyncWritePcm: FloatArray? = if (asyncWriteParts != null) FloatArray(StemBlocks.COUNT) else null
        val ok = try {
            finishStemBatch(missing.size, { !rejected && current() && canRetry() }) { first, accepted ->
                if (first > 0) resumed = first
                coroutineScope {
                    var prefetch: Deferred<FloatArray>? = null
                    var prefetchIndex = -1
                    var pendingWrite: Future<*>? = null
                    fun awaitPendingWrite(cancelIfStale: Boolean) {
                        val running = pendingWrite ?: return
                        pendingWrite = null
                        if (cancelIfStale && !current()) {
                            running.cancel(true)
                        }
                        runCatching { running.get() }
                    }
                    fun schedulePrefetch(target: Int) {
                        if (target >= missing.size || !current()) return
                        if (missing[target].precomputedInput != null) return
                        val slot = vacant(target % 2)
                        prefetchIndex = target
                        prefetch = async(Dispatchers.Default) {
                            missing[target].piece.input(slot)
                        }
                    }
                    try {
                        StemClient.split(context, missing.size - first, { offset ->
                            val i = first + offset
                            val item = missing[i]
                            val precomputed = item.precomputedInput
                            item.precomputedInput = null
                            val pcm = when {
                                precomputed != null -> precomputed
                                prefetchIndex == i && prefetch != null -> {
                                    val nextJob = prefetch!!
                                    prefetch = null
                                    prefetchIndex = -1
                                    nextJob.await()
                                }
                                else -> item.piece.input(vacant(i % 2))
                            }
                            if (offset == 0) schedulePrefetch(i + 1)
                            pcm
                        }, current = current, onStatus = { failureStatus = it }, failed = { failure = it }) { offset, pcm, parts ->
                            val i = first + offset
                            val item = missing[i]
                            if (!current()) return@split false
                            if (!item.piece.accept(
                                    pcm, parts, resampled, altPair,
                                    alreadyVerified = true,
                                    parallelBuffers = parallelRestoreBuffers,
                                )
                            ) {
                                rejected = true
                                return@split false
                            }
                            accepted()
                            received++
                            if (job.key != null && job.cacheRevision == disk.revision) {
                                val writeParts = asyncWriteParts
                                val writePcm = asyncWritePcm
                                if (writeParts != null && writePcm != null) {
                                    awaitPendingWrite(cancelIfStale = true)
                                    if (!current()) return@split false
                                    val knownId = item.id
                                    for (lane in 0 until 4) {
                                        System.arraycopy(parts[lane], 0, writeParts[lane], 0, StemBlocks.COUNT)
                                    }
                                    if (knownId == null) {
                                        System.arraycopy(pcm, 0, writePcm, 0, StemBlocks.COUNT)
                                    }
                                    pendingWrite = stemDiskWriteExecutor.submit {
                                        runCatching {
                                            if (!current() || job.cacheRevision != disk.revision) return@runCatching
                                            val id = knownId ?: StemBlocks.digest(writePcm, modelRevision, digestScratch)
                                            synchronized(disk) {
                                                if (current() && job.cacheRevision == disk.revision) {
                                                    disk.writeStems(id, writeParts, job.cacheRevision)
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    val id = item.id ?: StemBlocks.digest(pcm, modelRevision, digestScratch)
                                    synchronized(disk) {
                                        if (current()) disk.writeStems(id, parts, job.cacheRevision)
                                    }
                                }
                            }
                            if (!current()) return@split false
                            // Schedule prefetch for (i + 2) only AFTER `pcm` (slot `i % 2`) has been
                            // copied/digested above, because `(i + 2) % 2 == i % 2` reuses the same slot.
                            schedulePrefetch(i + 2)
                            true
                        }
                    } finally {
                        prefetch?.cancel()
                        awaitPendingWrite(cancelIfStale = true)
                    }
                }
            }
        } finally {
            asyncWriteParts = null
            asyncWritePcm = null
        }
        if (!ok) {
            val transientResource = !rejected && failureStatus in setOf(
                StemStatus.MEMORY, StemStatus.THERMAL, StemStatus.BIND_TIMEOUT,
                StemStatus.DISCONNECTED, StemStatus.RESOURCE,
            )
            val label = when {
                rejected -> "invalid"
                transientResource -> "resource"
                else -> "worker"
            }
            val why = if (rejected) "分轨结果未通过校验" else failure.ifBlank { "分轨服务中断" }
            return StemResult(null, label, note = "$why（$received/${missing.size} 块）")
        }
    }
    parallelRestoreBuffers = null
    if (!current()) return null
    val total = pair.pieces.size
    var primaryPair: StemPair? = pair
    val reasons = StringBuilder()
    val primaryResult = runInterruptible(fusionBackgroundDispatcher) {
        StemMixer.mix(base, checkNotNull(primaryPair)) { note ->
            val candidate = note.substringBefore(':')
            if (candidate != "std" && candidate != "classic") {
                reasons.append('-').append(candidate).append('-').append(note.substringAfterLast('-'))
            }
        }
    }
    // Release primary's ~65 MB stem lanes before evaluating altPair to avoid dual peak-RAM retention.
    primaryPair = null
    val altResult = if (altOffer != null && altPair != null && current()) {
        runInterruptible(fusionBackgroundDispatcher) {
            StemMixer.mix(altOffer, altPair)
        }
    } else null
    val choseAlt = altResult != null && (primaryResult == null || altResult.score >= primaryResult.score + 0.012)
    val result = (if (choseAlt) altResult else primaryResult)
        ?: return StemResult(null, "review$reasons", full, "分轨 $total 块，成品复评保留标准智能")
    runInterruptible(fusionBackgroundDispatcher) { result.offer.prepareOutput() }
    val expected = if (choseAlt) checkNotNull(altOffer) else base
    check(result.offer.time === expected.time && result.offer.samples.size == expected.samples.size)
    val roles = result.evidence?.let { "-x${it.arrangedMs}-v${it.sungMs}" }.orEmpty()
    val detail = "${result.changedMs}ms-w$total-c${total-missing.size}-d${result.dualMs}" +
        (if (resumed > 0) "-resumed$resumed" else "") +
        (if (choseAlt) "-altcut" else "")
    return StemResult(result.offer, "$detail-${result.arrangement}$roles", full,
        "分轨 $total 块，复用 ${total - missing.size} 块" +
            (if (resumed > 0) "，从第 ${resumed + 1} 块续算" else "") +
            (if (choseAlt) "，已择优切换备选切点" else ""))
}
