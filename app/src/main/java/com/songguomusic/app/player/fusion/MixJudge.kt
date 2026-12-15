package com.songguomusic.app.player.fusion

import kotlin.math.*

internal class MixCandidate(
    val choice: MixChoice,
    val origin: String,
    val grid: String,
    val render: () -> FusionOffer?,
)

/** Only the current winner survives between renders. No alternate PCM enters the cache. */
internal class ReviewBudget(
    val count: Int = 3,
    val deadlineNs: Long = Long.MAX_VALUE,
) {
    fun canContinue(attempts: Int, slowestNs: Long): Boolean {
        if (attempts == 0) return true
        return attempts < count && System.nanoTime() + slowestNs*3/2 < deadlineNs
    }

    companion object {
        fun candidates(freeBytes: Long, remainingMs: Long): Int = when {
            freeBytes < 128L*1024*1024 || remainingMs < 36_000 -> 1
            freeBytes < 160L*1024*1024 || remainingMs < 52_000 -> 2
            else -> 3
        }
        fun forPlayback(freeBytes: Long, remainingMs: Long, local: Boolean): ReviewBudget {
            val count = candidates(freeBytes, remainingMs)
            // Includes source reads. Leave time for arming the winning offer.
            val allowedMs = min(if (local) 11_000L else 19_000L, max(0L,remainingMs-28_000))
            return ReviewBudget(count,System.nanoTime()+allowedMs*1_000_000)
        }
    }
}

/** Accumulate overlap of the two estimated leads *after* their individual gains. */
internal class LeadMeter {
    private var a = 0.0
    private var b = 0.0
    private var active = 0.0
    private var simultaneous = 0.0

    fun sample(left: Double, right: Double, frame: Int) {
        a += left*left
        b += right*right
        commit(frame)
    }

    fun sampleStereo(aL: Double, aR: Double, bL: Double, bR: Double, frame: Int) {
        a += .5*(aL*aL+aR*aR)
        b += .5*(bL*bL+bR*bR)
        commit(frame)
    }

    private fun commit(frame: Int) {
        if ((frame+1)%2400 != 0) return
        val loud = max(a,b)
        if (loud > 2400*.000025) {
            simultaneous += min(a,b)
            active += loud
        }
        a = 0.0
        b = 0.0
    }

    fun overlap() = sqrt(simultaneous/(active+1e-10))
}

internal class RenderGrade(
    val score: Double, val gap: Double, val jump: Double, val flams: Double,
    val treble: Double = 0.0, val stress: Double = 0.0,
)

/** Evaluate the actual post-limiter stereo PCM, including the dry handles. */
internal object MixJudge {
    private const val HOP = 480 // 10 ms
    private fun unit(v: Double) = v.coerceIn(0.0,1.0)
    private fun db(power: Double) = 10*log10(power+1e-12)

    /** Repeated short, unequal gaps indicate two superimposed clocks. Do
     * not penalize a regular fast subdivision or a single grace note. */
    internal fun restless(hits: FloatArray, from: Int, to: Int): Double {
        val gaps = IntArray(16)
        var score = 0.0
        var previous = -100
        var count = 0
        var before = 0
        for (i in from until min(hits.size,to)) {
            val now = hits[i]
            if (now < .23f) continue
            val gap = i-previous
            if (gap in 4..13 && before>gap*1.65) {
                gaps[gap]++
                if (gap<=9) score += .65*min(now,hits[previous])
            }
            count++
            previous = i
            before = gap
        }
        if (count<5) return 0.0
        var peak = 0
        for (j in 4..13) peak = max(peak,gaps[j-1]+gaps[j]+gaps[j+1])
        if (peak<3) return 0.0
        return unit((peak-2+score)*3.0/count)
    }

    fun grade(pcm: FloatArray, splitUs: Long, layers: FusionLayers?): RenderGrade? {
        ensureFusionActive()
        val frames = pcm.size/2
        if (frames < 20*HOP || pcm.size%2 != 0) return null
        val split = (splitUs/10_000).toInt()
        val n = frames/HOP
        if (split !in 0 until n) return null
        val from = max(0,(layers?.firstMs?.div(10) ?: (split-350))-30)
        val to = min(n,(layers?.lastMs?.div(10) ?: (split+350))+30)
        if (to-from < 20) return null
        val power = DoubleArray(n+1)
        var clipped = 0
        for (i in 0 until frames) {
            if (i%16384 == 0) ensureFusionActive()
            val l = pcm[2*i]
            val r = pcm[2*i+1]
            if (l !in -1f..1f || r !in -1f..1f) return null
            if (max(abs(l),abs(r)) > .998f) clipped++
            power[i/HOP] += .5*(l*l+r*r)/HOP
        }
        val ref = power.copyOfRange(from,to).apply { sort() }[(to-from)*3/4]
        if (ref < 1e-10) return null
        for (i in 1 until n) power[i] += power[i-1]
        fun level(lo: Int, hi: Int) = db(max(0.0,(power[hi-1]-(if (lo == 0) 0.0 else power[lo-1]))/(hi-lo)))
        var valley = 0.0
        var jump = 0.0
        var jumps = 0
        var samples = 0
        var overload = 0.0
        // Compare short regions to nearby musical context. A gradual outro is
        // expected. An abrupt hole between two active regions is different.
        for (i in max(16,from) until min(n-16,to) step 4) {
            val before = level(i-16,i-5)
            val after = level(i+5,i+16)
            val center = level(i-5,i+5)
            val focus = if (abs(i-split) <= 45) 1.0 else .65
            val gap = min(before,after)-center
            if (min(before,after) > db(ref)-24) valley = max(valley,focus*unit((gap-7)/15))
            val delta = abs(before-after)
            if (delta > 9 && max(before,after) > db(ref)-16) {
                jump = max(jump,focus*unit((delta-9)/13))
                jumps++
            }
            overload = max(overload,unit((center-db(ref)-6)/7))
            samples++
        }
        jump = .60*jump + .40*unit(6.0*jumps/max(1,samples))
        // A double kick or snare is counted only on the actual rendered
        // waveform. Use tight NMS (20 ms) so 25–55 ms double-kick and 25–35 ms
        // double-snare flams are not erased before inspection.
        val attacks = DrumFusion.analyze(pcm, resolveFlams = true)
        var pairs = 0.0
        var hits = 0
        for (k in 0..1) {
            val band = attacks.hits[k]
            var last = -100
            for (i in from*2 until min(to*2,band.size)) {
                if (band[i] < .29f) continue
                if (i-last in 5..(if (k == 0) 17 else 11)) {
                    pairs += min(band[i],band[last])*(if (k == 0) 1.0 else .65)
                }
                last = i
                hits++
            }
        }
        val flams = unit(7*pairs/max(5,hits))
        val vocal = unit((layers?.leadOverlap ?: 0.0)*2.4)
        val thin = if (layers == null) 0.0 else
            1 - unit(layers.dualMs/min(8500.0,max(1.0,(layers.lastMs-layers.firstMs)*.68)))
        val harsh = unit(150.0*clipped/frames)
        val treble = restless(attacks.hits[2],from*2,to*2)
        // A resonant hit can mask the loss of the entire next bar.
        // Inspect a longer, stereo energy window as well as local jumps.
        // A softer chorus, or one quiet pickup, is still allowed.
        val landing = if (split>=145 && split+145<=n) {
            val before=level(max(0,split-240),split-35)
            val after=level(split+45,min(n,split+240))
            val sustained=level(split+90,min(n,split+205))
            val drop=before-max(after,sustained-1)
            unit((drop-10)/9)*unit((before-db(ref)+14)/8)
        } else .0
        val stress = .13*harsh+.12*overload+.14*landing
        val score = unit(1-.40*valley-.24*jump-.20*flams-.20*vocal-.14*thin-stress-.055*treble)
        return RenderGrade(score,valley,jump,flams,treble,stress)
    }

    // Compare two placements of the *same* incoming pickup. Local
    // valley detection misses a long decay with near silence on one
    // side. Measure stereo power on the actual printed bridge, excluding
    // the first transient. A deliberate soft entrance pays no penalty.
    internal fun pickupGap(pcm: FloatArray, splitUs: Long): Double {
        val at = (splitUs*.048).roundToInt()
        if (at < 43*HOP || at > pcm.size/2-43*HOP) return .0
        fun level(low: Int, high: Int): Double {
            var sum = .0
            for (i in (at+low*HOP)*2 until (at+high*HOP)*2) {
                val x = pcm[i].toDouble()
                sum += x*x
            }
            return db(sum/(2*HOP*(high-low)))
        }
        val before = level(-43,-4)
        val after = level(4,43)
        return unit((after-before-22)/12)*unit((-36-before)/12)
    }

    fun select(options: List<MixCandidate>, total: Int, budget: ReviewBudget): PreparedFusion? {
        if (options.isEmpty()) return null
        val hasRelease = options.any { it.choice.style == "ring" }
        val ordered = options.sortedByDescending { it.choice.score }.toMutableList()
        // Let structurally different routes face each other even when two
        // nearby beat-grid placements occupy the first two slots.
        val rival = ordered.indexOfFirst { it.origin != ordered.first().origin }
        if (rival > 1) ordered.add(1,ordered.removeAt(rival))
        var winner: FusionOffer? = null
        var pick: MixCandidate? = null
        var best = Double.NEGATIVE_INFINITY
        var quality = 0.0
        var runnerUp: FusionOffer? = null
        var runnerUpScore = Double.NEGATIVE_INFINITY
        var reviewed = 0
        var slowest = 0L
        fun distinctCut(x: FusionOffer, y: FusionOffer): Boolean {
            val sx = x.span ?: return false
            val sy = y.span ?: return false
            return abs(x.time.startUs - y.time.startUs) >= 1_500_000L ||
                abs(x.time.resumeUs - y.time.resumeUs) >= 1_500_000L ||
                abs((sx.leave - sx.enter) - (sy.leave - sy.enter)) >= 96_000
        }
        for (candidate in ordered) {
            ensureFusionActive()
            if (winner != null && !budget.canContinue(reviewed,slowest)) break
            val start = System.nanoTime()
            val offer = candidate.render() ?: continue
            if (!offer.time.valid) continue
            val grade = grade(offer.samples,offer.time.splitUs,offer.layers) ?: continue
            slowest = max(slowest,System.nanoTime()-start)
            reviewed++
            val pickup = candidate.choice.style == "pickup" || candidate.choice.style == "ring"
            val gap = if (hasRelease && pickup) pickupGap(offer.samples,offer.time.splitUs) else .0
            val combined = .56*candidate.choice.score + .44*grade.score - .12*gap
            // Small PCM fluctuations must not discard the strongest
            // phrase hypothesis for a distant, otherwise equivalent one.
            // A confirmed defect or a meaningful improvement still wins.
            val previous=winner
            val margin=if (previous!=null && quality>=.85 && grade.score-quality<.05 &&
                candidate.choice.score<(pick?.choice?.score ?: .0) &&
                (abs(offer.time.exitUs-previous.time.exitUs)>2_000_000 ||
                    abs(offer.time.resumeUs-previous.time.resumeUs)>2_000_000)) .008 else .0
            if (combined > best+margin) {
                if (previous != null && previous.span != null && quality >= .72 && best > runnerUpScore) {
                    runnerUp = previous
                    runnerUpScore = best
                }
                winner = offer
                pick = candidate
                best = combined
                quality = grade.score
            } else if (offer.span != null && grade.score >= .72 && combined > runnerUpScore) {
                runnerUp = offer
                runnerUpScore = combined
            }
        }
        val selected = pick ?: return null
        val chosen = winner ?: return null
        val alternate = runnerUp?.takeIf {
            runnerUpScore >= best - .11 && distinctCut(chosen, it)
        }
        val c = selected.choice
        val rank = 1+options.count { it.choice.score > c.score }
        val info = c.describe(total-c.count) + "/b${c.meterA}x${c.meterB}@${(c.bars*100).roundToInt()}" +
            "/r$rank-of-$reviewed/q${(quality*100).roundToInt()}/f${(best*100).roundToInt()}"
        return PreparedFusion(chosen,selected.origin,grid=selected.grid,choice=info,alternate=alternate)
    }
}
