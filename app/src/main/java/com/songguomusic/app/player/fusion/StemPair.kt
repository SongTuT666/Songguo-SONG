package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemSignal
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

/**
 * Shrink strictly silent outer margins (< -80 dBFS) inward while retaining a 120 ms safety guard
 * on both sides, so leading/trailing digital silence never forces an extra 7.8 s SCNet inference block.
 */
internal fun trimSilentStemBounds(src: FloatArray, lo: Int, hi: Int): Pair<Int, Int> {
    if (lo < 0 || hi <= lo || hi * 2 + 1 >= src.size) return lo to hi
    val guard = 5_760 // 120 ms at 48 kHz
    val threshold = 1e-4f // -80 dBFS digital silence
    if (hi - lo <= guard * 2 + 1) return lo to hi
    var first = lo
    while (first <= hi && abs(src[first * 2]) < threshold && abs(src[first * 2 + 1]) < threshold) {
        first++
    }
    if (first > hi) return lo to hi // Completely silent span: preserve original bounds.
    var last = hi
    while (last > first && abs(src[last * 2]) < threshold && abs(src[last * 2 + 1]) < threshold) {
        last--
    }
    val activeLo = max(lo, first - guard)
    val activeHi = min(hi, max(activeLo + 1, last + guard))
    return activeLo to activeHi
}

/** Exact wet interval in the rendered 48 kHz clock, independent of Media3 read-ahead. */
internal class StemSpan(val enter: Int, val leave: Int, val pivot: Int, val warp: Boolean, val harmony: Double,
                        val cycle: Boolean = false, val replies: Int = 0,
                        val releaseRoom: Boolean = false)

/** Store the WSOLA edit list, not three extra arrays per output frame. Each hop
 * contributes a straight run and, at a join, two complementary pieces of the same
 * window. Both decks keep their original direction (the intro is built backwards). */
internal class StemTrace(private val start: Int, val count: Int) {
    private class Run(val dst: Int, val src: Int, val dir: Int, val length: Int,
                      val fade: FloatArray?, val phase: Int, val outgoing: Boolean)
    private val runs = ArrayList<Run>()
    private var previous = -1
    private var lo = Int.MAX_VALUE
    private var hi = -1
    private var covered = 0

    fun block(at: Int, from: Int, dir: Int, length: Int, fade: FloatArray?) {
        val first = max(0, if (dir > 0) start-at else at-start-count+1)
        val end = min(length, if (dir > 0) start+count-at else at-start+1)
        if (end > first) {
            fun add(begin: Int, stop: Int, origin: Int, envelope: FloatArray?, outgoing: Boolean) {
                if (begin >= stop) return
                val a = origin+dir*begin
                val b = origin+dir*(stop-1)
                lo = min(lo,min(a,b))
                hi = max(hi,max(a,b))
                runs += Run(at+dir*begin-start,a,dir,stop-begin,envelope,begin,outgoing)
            }
            val join = min(end,fade?.size ?: 0)
            if (first < join) {
                add(first,join,previous,fade,true)
                add(first,join,from,fade,false)
            }
            add(max(first,join),end,from,null,false)
            covered += end-first
        }
        previous = from+dir*length
    }

    fun direct(origin: Int) = block(start,origin+start,1,count,null)

    fun deck(src: FloatArray): StemDeck? {
        if (covered != count || src.size/2 < StemSignal.INPUT || lo < 0 || hi >= src.size/2) return null
        val srcFrames = src.size/2
        val (activeLo, activeHi) = trimSilentStemBounds(src, lo, hi)
        val starts = StemWindows.plan(activeLo, activeHi + 1, srcFrames)
        if (starts.size > StemWindows.MAX_PER_SIDE) return null
        // Retain only the slice actually read by StemSignal (with 32-frame FIR margin)
        // and StemTrace.project so the full 38-62s decoded clips are released before inference.
        val cropLo = max(0, min(lo, starts.first()) - 32)
        val cropHi = min(srcFrames, max(hi + 1, starts.last() + StemSignal.INPUT) + 32)
        val trimmed = if (cropHi - cropLo < srcFrames - 48_000) src.copyOfRange(cropLo * 2, cropHi * 2) else null
        return StemDeck(this, trimmed ?: src, starts, if (trimmed != null) cropLo else 0)
    }

    /**
     * Build a deck that reuses an already-planned [sharedStarts] window grid with ZERO extra
     * stem inference blocks, provided every sample read by this trace lies safely inside the
     * partition-of-unity span of [sharedStarts] with boundary margin.
     */
    fun deckSharing(src: FloatArray, sharedStarts: IntArray): StemDeck? {
        if (covered != count || sharedStarts.isEmpty() || src.size / 2 < StemSignal.INPUT ||
            lo < 0 || hi >= src.size / 2) return null
        val srcFrames = src.size / 2
        val (activeLo, activeHi) = trimSilentStemBounds(src, lo, hi)
        val firstStart = sharedStarts.first()
        val lastEnd = sharedStarts.last() + StemSignal.INPUT
        val margin = 6_000 // 125 ms Demucs edge guard unless anchored to clip start/end
        val loOk = activeLo >= firstStart + margin || (firstStart == 0 && activeLo >= 0)
        val hiOk = activeHi + 1 <= lastEnd - margin || (lastEnd == srcFrames && activeHi < srcFrames)
        if (!loOk || !hiOk) return null
        val cropLo = max(0, lo - 32)
        val cropHi = min(srcFrames, hi + 1 + 32)
        val trimmed = if (cropHi - cropLo < srcFrames - 48_000) src.copyOfRange(cropLo * 2, cropHi * 2) else null
        return StemDeck(this, trimmed ?: src, sharedStarts, if (trimmed != null) cropLo else 0)
    }

    /** Add the contribution of one source interval. In a WSOLA overlap either
     * source address can fall in a different model window. No output-time crop. */
    fun project(input: FloatArray, base: Int, out: FloatArray = FloatArray(2*count)): FloatArray {
        for (run in runs) {
            val delta = run.src-base
            val lo = max(0,if (run.dir>0) -delta else delta-input.size/2+1)
            val hi = min(run.length,if (run.dir>0) input.size/2-delta else delta+1)
            if (hi <= lo) continue
            var from = 2*(delta+lo*run.dir)
            var to = 2*(run.dst+lo*run.dir)
            for (i in lo until hi) {
                val w = run.fade?.let { if (run.outgoing) 1f-it[run.phase+i] else it[run.phase+i] } ?: 1f
                out[to] += input[from]*w
                out[to+1] += input[from+1]*w
                to += 2*run.dir
                from += 2*run.dir
            }
        }
        return out
    }
}

/** Plan the fewest 7.8 s inferences covering the actual source reads. The
 * middle of each overlap uses complementary raised-cosine weights. Each
 * window is resampled on the original clock, before any WSOLA projection. */
internal object StemWindows {
    const val MAX_PER_SIDE = 5
    const val MAX_FRAMES = 28*48_000+24_000 // full metered overlap, up to 28.5 s
    private const val RATE = 48_000

    /** Both decks, four stereo float lanes, two candidate buffers, and
     * headroom for a model response, resampling, UI and decoder buffers.
     * Pick a smaller integral-second window before allocating long lanes. */
    fun budget(freeBytes: Long, baseSamples: Int): Int {
        val bytes = freeBytes-8L*baseSamples-46L*1024*1024
        if (bytes>=64L*MAX_FRAMES) return MAX_FRAMES
        val seconds = bytes/(64L*RATE)
        return if (seconds<6) 0 else seconds.toInt()*RATE
    }
    private const val LENGTH = StemSignal.INPUT
    private const val PAD = 12_000
    private const val FADE = 57_600
    private const val STEP = LENGTH - FADE
    // Save a full inference only near a window boundary. Keep both
    // analysis handles and a substantial complementary overlap.
    private const val CLOSE_FADE = 38_400
    private const val CLOSE_STEP = LENGTH - CLOSE_FADE
    private const val CLOSE_PAD = 9_600

    fun plan(lo: Int, end: Int, frames: Int): IntArray {
        require(lo >= 0 && lo < end && end <= frames && frames >= LENGTH)
        val first = max(0,lo-PAD)
        val last = min(end+PAD-LENGTH,frames-LENGTH)
        if (last <= first) {
            val center = (lo+end-LENGTH)/2
            val snapped = (center/24000.0).roundToInt()*24000
            val lower = max(0,last)
            val upper = min(first,frames-LENGTH)
            return intArrayOf(if (snapped in lower..upper) snapped else center.coerceIn(lower,upper))
        }
        val steps = (last-first+STEP-1)/STEP
        val left = max(0,lo-CLOSE_PAD)
        val right = min(end+CLOSE_PAD-LENGTH,frames-LENGTH)
        val close = (right-left+CLOSE_STEP-1)/CLOSE_STEP
        if (close in 0 until steps) {
            if (close==0) return intArrayOf(((lo+end-LENGTH)/2).coerceIn(max(0,right),min(left,frames-LENGTH)))
            val anchor = if (lo>frames-end) frames-LENGTH else 0
            val start = anchor+Math.floorDiv(left-anchor,CLOSE_STEP)*CLOSE_STEP
            if (start>=0 && start+close*CLOSE_STEP in right..frames-LENGTH) {
                return IntArray(close+1) { start+it*CLOSE_STEP }
            }
            return IntArray(close+1) { left+((right-left).toLong()*it/close).toInt() }
        }
        // Different partners often need most of the same intro or outro.
        // Anchor to the real clip edge if all requested samples + padding
        // fit in the same minimum number of windows. Shared input remains
        // byte-identical. Never request another model block just to align.
        val origin = if (lo>frames-end) frames-LENGTH else 0
        val start = origin+Math.floorDiv(first-origin,STEP)*STEP
        val stop = start+steps*STEP
        if (start>=0 && stop in last..frames-LENGTH) {
            return IntArray(steps+1) { start+it*STEP }
        }
        return IntArray(steps+1) { first+((last-first).toLong()*it/steps).toInt() }
    }

    private fun cosine(n: Int) = FloatArray(n) { (.5-.5*cos(PI*it/(n-1))).toFloat() }
    private val ramp by lazy { cosine(FADE) }
    private val closeRamp by lazy { cosine(CLOSE_FADE) }
    private fun envelope(hop: Int) = if (hop<=STEP) ramp else closeRamp
    internal fun warmEnvelopes() {
        ramp
        closeRamp
    }

    fun taper(stereo: FloatArray, positions: IntArray, index: Int) {
        val start = positions[index]
        if (index>0) {
            val step = start-positions[index-1]
            val fade = envelope(step)
            val at = (LENGTH-fade.size-step)/2
            stereo.fill(0f,0,2*at)
            for (i in fade.indices) {
                val p = 2*(at+i)
                stereo[p] *= fade[i]
                stereo[p+1] *= fade[i]
            }
        }
        if (index<positions.lastIndex) {
            val step = positions[index+1]-start
            val fade = envelope(step)
            val at = (LENGTH-fade.size+step)/2
            for (i in fade.indices) {
                val p = 2*(at+i)
                stereo[p] *= 1f-fade[i]
                stereo[p+1] *= 1f-fade[i]
            }
            stereo.fill(0f,2*(at+fade.size))
        }
    }
}

/** Only one inference result is live while adding a window. Preserve full float
 * precision for drums, bass and lead. The bed is dry minus those three tracks,
 * including the original high frequencies and the separator's residual. */
internal class StemDeck(private val trace: StemTrace, source: FloatArray,
                        val starts: IntArray, private val sourceBase: Int = 0) {
    private var source: FloatArray? = source
    private val received = BooleanArray(starts.size)
    // Reconstruct the residual after inference has released its session.
    // Two 28.5 s residuals need ~21 MiB and need not overlap the worker.
    private val lanes by lazy { Array(4) { FloatArray(if (it==2) 0 else trace.count*2) } }
    private var sealed = false
    var rms = 0.0
        private set

    fun input(index: Int, into: FloatArray = FloatArray(2*StemSignal.FRAMES)) =
        StemSignal.segment(checkNotNull(source), starts[index] - sourceBase, into)

    fun accept(
        index: Int,
        samples: FloatArray,
        parts: Array<FloatArray>,
        buffer: FloatArray = FloatArray(2 * StemSignal.INPUT),
        mirror: StemDeck? = null,
        alreadyVerified: Boolean = false,
        parallelBuffers: Array<FloatArray>? = null,
    ): Boolean {
        require(!sealed && !received[index])
        if (!alreadyVerified) {
            val levels = StemSignal.levels(samples, parts)
            if (levels.residualDb > -9 || !levels.residualDb.isFinite()) return false
        }
        require(buffer.size == 2 * StemSignal.INPUT)
        val multi = parallelBuffers?.takeIf {
            it.size == 3 &&
                it[0].size == 2 * StemSignal.INPUT &&
                it[1].size == 2 * StemSignal.INPUT &&
                it[2].size == 2 * StemSignal.INPUT
        }
        if (multi != null) {
            // Materialize lazy backing arrays & FIR/taper tables before parallel lane writes.
            val dstLanes = lanes
            mirror?.prepareForParallelAccept(index)
            taps
            StemWindows.warmEnvelopes()
            val laneIds = intArrayOf(0, 1, 3)
            fun processLane(slot: Int) {
                val lane = laneIds[slot]
                val scratch = multi[slot]
                ensureFusionActive()
                restore(parts[lane], scratch)
                StemWindows.taper(scratch, starts, index)
                trace.project(scratch, starts[index], dstLanes[lane])
                mirror?.projectPrepared(index, lane, scratch)
            }
            val f1 = stemRestorePool.submit { processLane(1) }
            val f2 = stemRestorePool.submit { processLane(2) }
            try {
                processLane(0)
                f1.get()
                f2.get()
            } catch (e: InterruptedException) {
                f1.cancel(true)
                f2.cancel(true)
                Thread.currentThread().interrupt()
                throw e
            } catch (e: ExecutionException) {
                f1.cancel(true)
                f2.cancel(true)
                val cause = e.cause
                if (cause is Error) throw cause
                if (cause is Exception) throw cause
                throw e
            } catch (t: Throwable) {
                f1.cancel(true)
                f2.cancel(true)
                throw t
            }
        } else {
            for (lane in intArrayOf(0, 1, 3)) {
                ensureFusionActive()
                restore(parts[lane], buffer)
                StemWindows.taper(buffer, starts, index)
                trace.project(buffer, starts[index], lanes[lane])
                mirror?.projectPrepared(index, lane, buffer)
            }
        }
        received[index] = true
        mirror?.markReceived(index)
        return true
    }

    internal fun prepareForParallelAccept(index: Int) {
        require(!sealed && !received[index])
        lanes
    }

    internal fun projectPrepared(index: Int, lane: Int, tapered: FloatArray) {
        require(!sealed && !received[index])
        trace.project(tapered, starts[index], lanes[lane])
    }

    internal fun markReceived(index: Int) {
        received[index] = true
    }

    fun dry(): FloatArray {
        val raw = source
        if (raw != null) return trace.project(raw, sourceBase)
        val out = FloatArray(lanes[2].size)
        for (i in out.indices) out[i] = lanes[0][i] + lanes[1][i] + lanes[2][i] + lanes[3][i]
        return out
    }

    fun aligned(): Array<FloatArray>? {
        if (!received.all { it }) return null
        if (!sealed) {
            val raw = checkNotNull(source)
            val bed = trace.project(raw, sourceBase)
            lanes[2] = bed
            var sum = 0.0
            for (i in bed.indices) {
                sum += bed[i]*bed[i]
                bed[i] -= lanes[0][i]+lanes[1][i]+lanes[3][i]
            }
            rms = sqrt(sum/bed.size)
            sealed = true
            // Release the 48 kHz source PCM now that all 4 aligned lanes are materialized.
            source = null
        }
        return lanes
    }

    companion object {
        private val restoreThreadIds = AtomicInteger(1)
        // Bounded 2-thread helper pool for parallel 3-lane (drum/bass/lead) 29-tap upsampling.
        // Threads time out after 15 s idle so resting memory footprint stays zero.
        private val stemRestorePool: ThreadPoolExecutor by lazy {
            ThreadPoolExecutor(2, 2, 15L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
                Thread({
                    runCatching { android.os.Process.setThreadPriority(5) }
                    task.run()
                }, "SONG-StemRestore-${restoreThreadIds.getAndIncrement()}").apply { isDaemon = true }
            }.apply { allowCoreThreadTimeOut(true) }
        }

        // Phase-coherent 44.1 -> 48 kHz upsampling, same kernel for every lane.
        private const val R=14
        private val taps by lazy {
            Array(160) { phase ->
                val kernel=FloatArray(2*R+1) { k ->
                    val t=k-R-phase/160.0
                    val w=PI*t/R
                    when {
                        abs(t)>=R -> 0f
                        t==0.0 -> 1f
                        else -> (sin(PI*t)/(PI*t)*(.42+.5*cos(w)+.08*cos(2*w))).toFloat()
                    }
                }
                val sum=kernel.sum()
                for (k in kernel.indices) kernel[k]/=sum
                kernel
            }
        }
        private fun restore(input: FloatArray, out: FloatArray) {
            require(input.size==2*StemSignal.FRAMES)
            val bank=taps
            for (i in 0 until StemSignal.INPUT) {
                if (i%8192==0) ensureFusionActive()
                var pos=2*(i*147/160-R)
                var l=0f
                var r=0f
                val taps = bank[i*147%160]
                if (pos>=0 && pos+2*taps.size<=input.size) {
                    for (coeff in taps) {
                        l+=coeff*input[pos]
                        r+=coeff*input[pos+1]
                        pos+=2
                    }
                } else for (coeff in taps) {
                    if (pos in input.indices) {
                        l+=coeff*input[pos]
                        r+=coeff*input[pos+1]
                    }
                    pos+=2
                }
                out[2*i]=l
                out[2*i+1]=r
            }
        }
    }
}

internal class StemPair(val first: Int, val count: Int, val pivot: Int, val beat: Int,
                        val harmony: Double, val a: StemDeck, val b: StemDeck) {
    class Piece(val deck: StemDeck, val index: Int, val isLeft: Boolean = true) {
        fun input(into: FloatArray) = deck.input(index,into)
        fun input() = input(FloatArray(2*StemSignal.FRAMES))
        fun accept(
            samples: FloatArray,
            parts: Array<FloatArray>,
            scratch: FloatArray = FloatArray(2 * StemSignal.INPUT),
            mirrorPair: StemPair? = null,
            alreadyVerified: Boolean = false,
            parallelBuffers: Array<FloatArray>? = null,
        ) = deck.accept(
            index, samples, parts, scratch,
            mirrorPair?.let { if (isLeft) it.a else it.b },
            alreadyVerified = alreadyVerified,
            parallelBuffers = parallelBuffers,
        )
    }

    val pieces = (a.starts.indices.map { Piece(a,it,true) } + b.starts.indices.map { Piece(b,it,false) })

    companion object {
        private data class BuiltTraces(
            val first: Int, val count: Int, val pivot: Int, val beat: Int,
            val harmony: Double, val left: StemTrace, val right: StemTrace,
        )

        private fun buildTraces(base: FusionOffer, tail: TrackClip, head: TrackClip, limit: Int): BuiltTraces? {
            val span=base.span ?: return null
            val time=base.time
            val end=base.samples.size/2
            if (span.enter<0 || span.leave>end || span.leave-span.enter<48_000) return null
            val count = min(min(limit,StemWindows.MAX_FRAMES),span.leave-span.enter)
            if (count<48_000 || (span.cycle && count<span.leave-span.enter)) return null
            val first=(span.pivot-count/2).coerceIn(span.enter,span.leave-count)
            val at=((time.startUs/1e6-tail.startSec)*48000).roundToInt()
            val bt=((time.resumeUs/1e6-head.startSec)*48000).roundToInt()
            if (at !in 0 until tail.pcm.size/2 || bt !in 1..head.pcm.size/2) return null
            val left=StemTrace(first,count)
            val right=StemTrace(first-span.enter,count)
            if (span.warp) {
                val slope=(time.bpmB-time.bpmA)/end
                BeatWarp.stretch(tail.pcm,at,end,slope/(2*time.bpmA),trace=left,ramp=time,traceOnly=true)
                BeatWarp.stretch(head.pcm,bt,end-span.enter,-slope/(2*time.bpmB),backwards=true,trace=right,ramp=time,traceOnly=true)
            } else {
                left.direct(at)
                right.direct(bt-end+span.enter)
            }
            val beat=if (time.native) 24000 else (120.0*48000/(time.bpmA+time.bpmB)).roundToInt()
            // A long asymmetric intro can end very close to the last vocal.
            // Keep the actual downbeat instead of moving it by a fraction of
            // the whole song overlap. Retain headroom for release envelopes.
            val margin = min(count/6,beat*3/2)
            val pivot = (span.pivot-first).coerceIn(margin,count-margin)
            return BuiltTraces(first,count,pivot,beat,span.harmony,left,right)
        }

        @JvmOverloads
        fun capture(base: FusionOffer, tail: TrackClip, head: TrackClip,
                    limit: Int = StemWindows.MAX_FRAMES): StemPair? {
            val built = buildTraces(base, tail, head, limit) ?: return null
            return StemPair(built.first,built.count,built.pivot,built.beat,built.harmony,
                built.left.deck(tail.pcm) ?: return null,
                built.right.deck(head.pcm) ?: return null)
        }

        /** Capture an alternate cut-point reusing [primary]'s exact stem window grid (0 extra blocks). */
        fun captureShared(
            alternate: FusionOffer, tail: TrackClip, head: TrackClip,
            primary: StemPair, limit: Int = StemWindows.MAX_FRAMES,
        ): StemPair? {
            val built = buildTraces(alternate, tail, head, limit) ?: return null
            val leftDeck = built.left.deckSharing(tail.pcm, primary.a.starts) ?: return null
            val rightDeck = built.right.deckSharing(head.pcm, primary.b.starts) ?: return null
            return StemPair(built.first, built.count, built.pivot, built.beat, built.harmony, leftDeck, rightDeck)
        }
    }
}
