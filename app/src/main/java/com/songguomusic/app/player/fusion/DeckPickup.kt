package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * A different sample rate or a decoder trim makes it unsafe to splice two
 * Media3 periods. Keep A playing on its own clock. Prepare just the attack
 * of B, to be used by the already existing, pre-armed second deck. The
 * number of frames and the timestamps on each deck stay unchanged.
 *
 * No secondary player, URLs or access tokens are retained by this object.
 * The short dry prefix is used only to confirm the actual decoder signal.
 */
internal class DeckPickup(
    val windowMs: Long, val rate: Int, val pcm: FloatArray, val verify: FloatArray,
    val bpmA: Double, val bpmB: Double, val shift: Double, val transferMs: Long,
    val overlapGain: OverlapHeadroom? = null,
) {
    val frames = pcm.size/2
    val outputGain = PlaybackHeadroom.prepare(pcm)
    val description = if (bpmA==.0 && bpmB==.0) "release-"+windowMs else "pickup-"+(bpmA*10).roundToInt()+"-"+(bpmB*10).roundToInt()+
        "-"+transferMs+"-"+(shift*1000).roundToInt()
    val print = (0..96).fold(1) { code,k ->
        31*code+pcm[((k+.5)*pcm.size/97).toInt()].toRawBits()
    }.let { if(it==0) 1 else it }

    companion object {
        private const val RATE = 48000
        // Integrated speed delta. The derivative begins at A/B - 1 and
        // reaches zero at the dry join, with no sample debt. Peak displacement
        // is 4/27 * length * delta. Bound it for lyric sync.
        fun drift(frame: Double, length: Int, delta: Double): Double {
            val rest = (1.0-frame/length).coerceIn(.0,1.0)
            return frame*delta*rest*rest
        }

        /** Select the grid phase at the *handover*, not at frame zero.
         * The outgoing player includes any real trailing silence. */
        fun prepare(a: TrackClip, b: TrackClip, durationUs: Long, fallback: Long): DeckPickup? {
            if (b.hasGaplessTrim || b.startSec !in .0..0.0001 || b.sourceRate !in 32000..192000 ||
                abs(a.durationSec*1e6-durationUs)>115_000L || durationUs<30_000_000 ||
                min(a.pcm.size,b.pcm.size)<RATE*16) return null
            val edge = MixEdges.read(a.pcm,b.pcm) ?: return null
            val l = edge.tail
            val r = edge.head
            return aligned(a,b,l,r,fallback) ?: release(a,b,edge,fallback)
        }

        /**
         * An unmetered release across different sample rates. A and B still
         * run on their own clocks and keep the measured overlap. Never invent
         * a tempo or trim a frame. At the end of a long recorded fade the
         * incoming deck would otherwise still be attenuated after A fell
         * silent. Recover that part of its equal-power gain progressively.
         * Keep bass attacks and bright percussion clear of the active tail.
         */
        internal fun release(a: TrackClip, b: TrackClip, edge: MixEdges, ms: Long): DeckPickup? {
            if (a.sourceRate == b.sourceRate || b.hasGaplessTrim || ms !in 2200L..9000L) return null
            val left = edge.tail
            val right = edge.head
            val n = ms.toInt()*48
            val offset = left.frames-n
            val head = right.first*480
            val stop = left.end*480-offset
            val quiet = n-stop
            // A leading rest is part of the timing. Keep enough prefix
            // for the sink to match the first real samples, up to 2.5 s
            // of rest. There must still be 900 ms of audible overlap.
            if (offset<0 || head>120000 || quiet !in 24000..168000 || stop-head<43200 ||
                n+12000>right.frames || right.end*480<n || stop<n*.38) return null
            // Do not lift near-silence, clip a cold opening or introduce
            // artificial movement underneath continuous ambience.
            val late = left.mean(left.level,left.end,left.count)/left.ref
            val presence = right.mean(right.level,stop/480,n/480)/right.ref
            if (late>.008 || presence<.055 || right.ref<.0005 || left.ref<.0005) return null
            val from = offset/480
            val active = stop/480
            val start = right.first
            fun collision(x: DoubleArray, y: DoubleArray, weight: Double): Double {
                var total = .0
                for (i in start until active) {
                    total += min(x[from+i]/left.ref, y[i]/right.ref)
                }
                return (total*weight/(active-start)).coerceIn(.0,1.0)
            }
            val bass = collision(left.bass,right.bass,4.0)
            val air = collision(left.air,right.air,12.0)
            val out = b.pcm.copyOf((n+12000)*2)
            val filter = AdaptiveMix.Filter()
            val span = (stop-head).toDouble()
            // Compensate at most 2.6 dB. The original player still controls
            // both deck volumes. This gain returns to unity before handoff.
            val ceiling = min(1.34, .98/max(.001,right.ref))
            var previousLow = 1.0
            var previousMid = 1.0
            var previousAir = 1.0
            for (k in 0 until n step 240) {
                if (k%9600==0) ensureFusionActive()
                val end = min(n,k+240)
                val u = (end-head)/span
                val cover = 1-PartScore.ease((u-.22)/.67)
                val ready = PartScore.ease((u-.35)/.65)
                val dry = PartScore.ease((n-end)/12000.0)
                val recover = (1/sin(PI*.5*end/n)).coerceIn(1.0,max(1.0,ceiling))
                val lift = 1.0+(recover-1.0)*ready*dry
                val low = lift*(1-.67*bass*cover)
                val high = lift*(1-.36*air*cover)
                for (i in k until end) {
                    val blend = (i+1-k).toDouble()/(end-k)
                    for (ch in 0..1) {
                        val pos=2*i+ch
                        out[pos]=filter.sample(out[pos],ch,previousLow+(low-previousLow)*blend,
                            previousMid+(lift-previousMid)*blend,previousAir+(high-previousAir)*blend).toFloat()
                    }
                }
                previousLow=low
                previousMid=lift
                previousAir=high
            }
            PhraseMix.protectPeaks(out)
            return DeckPickup(ms,b.sourceRate,out,b.pcm.copyOf((head+47040)*2),
                .0,.0,.0,ms/2,OverlapHeadroom.prepare(a.pcm,out,ms))
        }

        private fun aligned(a: TrackClip, b: TrackClip, l: AdaptiveMix.Edge, r: AdaptiveMix.Edge,
                            fallback: Long): DeckPickup? {
            val x = GrooveMix.grid(l,true) ?: return null
            val y = GrooveMix.grid(r,false) ?: return null
            if (min(x.confidence,y.confidence)<.34 || max(x.jitterSec,y.jitterSec)>.045) return null
            val (ta,tb) = PulseRelation.normal(x.bpm,y.bpm) ?: return null
            val pa=60/ta
            val pb=60/tb
            if (abs(ln(ta/tb))>.14) return null
            val end = l.frames.toDouble()/RATE
            val quiet = max(.0,end-l.end*.01)
            val head = r.first*.01
            if (head>1.15 || quiet>3.5) return null
            val minWindow = max(3.0,head+quiet+3.9*pa)
            // Instrumental exits can carry a whole phrase, and a lightly
            // scored B opening needs time to establish itself under A.
            val left = a.phrases.align(a.startSec,end,pa) { s ->
                l.lead[(s*100).roundToInt().coerceIn(0,l.count-1)]
            }
            val space = left.tailGap(end)-quiet
            val soft = r.mean(r.level,r.first,min(r.count,r.first+(pb*8*100).toInt()))/
                max(.001,l.mean(l.level,max(0,l.end-(pa*8*100).toInt()),l.end)) < .84
            val bars = if (space>=3*4*pa && soft && min(x.confidence,y.confidence)>.39)
                min(7,floor(space/(4*pa)).toInt()) else 0
            val long = bars>=3
            val maxWindow = minOf(if (long) min(16.5,quiet+space) else 9.0,
                end-.25,r.frames.toDouble()/RATE-.50)
            if (maxWindow<minWindow) return null
            val wanted = (if (long) quiet+head+4*pa*bars else
                .55*fallback*.001+.45*(quiet+head+10*pa)).coerceIn(minWindow,maxWindow)
            val span = min(maxWindow+.38,wanted+pb*4)
            val frames = (span*RATE).roundToInt()
            val curve = min(span,9.1)
            val warpFrames = (curve*RATE).roundToInt()
            val delta = (ta/tb-1).coerceIn(-.57/curve,.57/curve)
            fun timeB(secs: Double) = secs+drift(secs*RATE,warpFrames,delta)/RATE
            fun output(t: Double): Double {
                var u=t
                repeat(4) { u+=t-timeB(u) }
                return u
            }
            val primary = y.anchorSec+round((head+.55*(wanted-head-quiet)-y.anchorSec)/pb)*pb
            val cue = output(primary)
            var quality = Double.NEGATIVE_INFINITY
            var window = .0
            var turn = .0
            val harmony = if (long) PairHarmony(a.pcm,b.pcm) else null
            val anchor = end+cue-x.anchorSec
            val searchMax = min(maxWindow, span - 0.002)
            if (searchMax < minWindow) return null
            val from = ceil((anchor-searchMax)/pa).toInt()
            val to = floor((anchor-minWindow)/pa).toInt()
            for (place in from..to) {
                val w=anchor-place*pa
                val cross=head+.55*(w-quiet-head)
                var strikes = .0
                var energy = .05
                var conflict = .0
                var weight = .01
                var phase = .0
                for (j in -12..12) {
                    val onset=primary+j*pb
                    val offset=output(onset)
                    if (offset<head-.06 || offset>w-quiet+.06) continue
                    val t=end-w+offset
                    val e=GrooveMix.accent(l,t)
                    val f=GrooveMix.accent(r,onset)
                    val u=exp(-abs(offset-cross)/(pa*2.5))
                    strikes+=min(e,f)*2*u
                    energy+=(e+f)*u
                    fun present(edge: AdaptiveMix.Edge,time: Double): Double {
                        val k=(time*100).roundToInt().coerceIn(0,edge.count-1)
                        return edge.lead[k]*edge.strength(k)
                    }
                    conflict+=present(l,t)*present(r,onset)*u
                    val error=(t-x.anchorSec)/pa
                    phase+=u*min(1.0,abs(error-round(error))/.20)
                    weight+=u
                }
                if (weight<1.5) continue
                val key = harmony?.match(end-w+cross,timeB(cross),pa,pb) ?: .0
                if (long && w>9.0 && key<-.24) continue
                val score=.40*strikes/energy-.23*conflict/weight-.25*phase/weight+
                    .12*key-.27*abs(w-wanted)/max(2.0,4*pa)
                if (score>quality) {
                    quality=score
                    window=w
                    turn=cross
                }
            }
            if (window<2.5 || !quality.isFinite()) return null
            // Render backwards from the exact decoder sample so a phase
            // search cannot leave a displacement at the dry end.
            val out=BeatWarp.stretch(b.pcm,frames,frames,.0,backwards=true,
                displacement={-drift(frames-it,warpFrames,delta)})
            val filter=AdaptiveMix.Filter()
            val endFrame=(window*RATE).roundToInt()
            val beat=(pa+pb)*.5
            // Keep a single low attack during the exchange. A steady bed
            // enters sooner, then the new kick and the dry source.
            val scale = (l.ref/max(.0001,r.ref)).pow(.38).coerceIn(.86,1.23)
            var lowGain=.0
            var bedGain=.0
            var topGain=.0
            // Link stereo channels and interpolate every sample. Fade the
            // last gains into unity even if A has no trailing silence.
            val limit=endFrame.coerceAtMost(frames)
            for (at in 0 until limit step 240) {
                if (at%9600==0) ensureFusionActive()
                val next=min(at+240,limit)
                val time=next.toDouble()/RATE
                val low=PartScore.ease((time-turn)/(beat*1.75)+.57)
                val body=PartScore.ease((time-turn)/(beat*2.6)+.8)
                val air=PartScore.ease((time-turn)/(beat*2.85)+1.21)
                val dry=PartScore.ease((time-(window-quiet))/(beat*1.75)+1.0)
                val pickup = if (soft) 1+.47*(1-dry)*PartScore.ease((window-time)/(beat*5)) else 1.0
                val lift=(1+(scale-1)*(1-dry))*pickup
                val bass=(.09+.91*low)*lift
                val middle=(.96+.17*body-.13*dry)*lift
                val top=(.63+.54*air-.17*dry)*lift
                if (at==0) {
                    lowGain=bass
                    bedGain=middle
                    topGain=top
                }
                val dl=(bass-lowGain)/(next-at)
                val dm=(middle-bedGain)/(next-at)
                val dh=(top-topGain)/(next-at)
                for (i in at until next) {
                    lowGain+=dl
                    bedGain+=dm
                    topGain+=dh
                    for (ch in 0..1) {
                        val pos=2*i+ch
                        out[pos]=filter.sample(out[pos],ch,lowGain,bedGain,topGain).toFloat()
                    }
                }
            }
            PhraseMix.protectPeaks(out)
            // Never keep a decoder window alive just to validate the intro.
            val check = minOf(b.pcm.size, ((head+.98)*RATE).roundToInt()*2)
            val ms = (window*1000).roundToLong()
            return DeckPickup(ms,b.sourceRate,out,b.pcm.copyOf(check),
                ta,tb,delta,(turn*1000).roundToLong(),OverlapHeadroom.prepare(a.pcm,out,ms))
        }
    }
}

/**
 * A hardware clock may report identical samples for an entire output burst.
 * Use only two or more matching, real advances on an uninterrupted 1x deck.
 * This is a trigger estimate, never a position reported to playback or UI.
 */
internal class PickupClock {
    private var lastPosition = -1L
    private var lastCheck = -1L
    private var boundary = -1L
    private var origin = -1L
    private var period = 0L
    private var matches = 0

    fun lead(position: Long, now: Long, running: Boolean): Long {
        val elapsed = now - lastCheck
        val step = position - lastPosition
        lastCheck = now
        lastPosition = position
        if (!running || elapsed !in 0L..82L || step !in 0L..320L) {
            boundary = -1L
            matches = 0
            return 0L
        }
        // Some renderers publish a large step and then a second 1-10 ms
        // correction in the same burst. Treat the pair as one observation.
        // Account for already reported time exactly once.
        val correction = step > 0 && boundary >= 0 && now-boundary<=42L && position-origin<=28L
        if (step > 0L && !correction) {
            val advance = position-origin
            // The clock changed somewhere between these two polls.
            val stamp = now - elapsed / 2
            val interval = stamp - boundary
            if (boundary >= 0 && advance in 72L..320L && abs(interval-advance) <= 39L &&
                (matches == 0 || abs(advance-period) <= 39L)) {
                period = if (matches == 0) advance else (period*2+advance)/3
                matches = min(matches+1,3)
            } else matches = 0
            boundary = stamp
            origin = position
        }
        if (matches < 2 || now-boundary !in 0L..period+12L) return 0L
        // Bound the initial AudioTrack allowance to a fraction of a
        // measured burst. Continuous clocks use the raw trigger.
        val age = (now-boundary-(position-origin)).coerceIn(0L,period)
        return age + min(70L,period*7/25)
    }
}
