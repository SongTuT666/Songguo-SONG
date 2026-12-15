package com.songguomusic.app.player.fusion

import kotlin.math.*

/** All times here refer to the original decoded windows, before any tempo ramp. */
internal class PairHarmony(a: FloatArray, b: FloatArray) {
    private val first by lazy(LazyThreadSafetyMode.NONE) { HarmonicMix.analyze(a) }
    private val second by lazy(LazyThreadSafetyMode.NONE) { HarmonicMix.analyze(b) }

    // Use the notes that actually meet. The first chord of the track may be
    // quite different from the pickup, especially for a later phrase.
    fun match(x: Double, y: Double, pa: Double, pb: Double): Double {
        val center = first.match(second,x,y)
        val before = first.match(second,x-2*pa,y-2*pb)
        val after = first.match(second,x+2*pa,y+2*pb)
        return .5*center + .25*(before+after)
    }

    val tailProfile: HarmonicProfile get() = first
    val headProfile: HarmonicProfile get() = second
    fun keys(x: Double, y: Double) = first.label(x) + "-" + second.label(y)
}

internal enum class Arrangement { BALANCED, RHYTHM, MELODY, LEAD }

/** A score is comparable only within this pair. Do not treat it as a probability. */
internal class MixChoice(
    val style: String, val score: Double, val count: Int, val keys: String, val harmony: Double,
    val bars: Double = 0.0, val meterA: Int = 0, val meterB: Int = 0,
) {
    fun describe(others: Int = 0) =
        "$style/${count+others}/${(score*100).roundToInt()}/$keys/${(harmony*100).roundToInt()}"
}

internal object MixScoring {
    // Compare *different arrangements* at each shortlisted placement. A clear
    // melody may share several bars. A chord clash favours the percussion.
    // Uncertain key estimates are neutral and never disqualify a transition.
    fun adjustment(
        style: Arrangement, harmony: Double, conflict: Double,
        fit: Double, bed: Double, boundary: Double,
    ): Double = when (style) {
        Arrangement.BALANCED -> .06 + .27*harmony - .15*conflict - .15*boundary
        // Prefer percussion over a clashing shared bed, without rewarding
        // the clash itself over a nearby consonant placement.
        Arrangement.RHYTHM -> -.23 + .31*fit + .03*harmony - .19*conflict
        Arrangement.MELODY -> -.20 + .77*harmony + .14*bed - .42*conflict - .24*boundary
        Arrangement.LEAD -> -.12 + .50*conflict + .19*boundary + .11*harmony
    }

    // Shared scale for all metered routes. Missing evidence contributes a
    // neutral value. Rhythm fit and grid reliability are separate signals.
    fun quality(
        confidence: Double, fit: Double, structure: Double, bars: Double,
        harmony: Double, support: Double, conflict: Double, boundary: Double,
        ratio: Double, skipped: Double,
    ): Double {
        val continuity = 1 - .56*conflict - .44*boundary
        val evidence = .18*confidence + .18*fit + .19*structure +
            .12*(.5+.5*bars) + .11*(.5+.5*harmony) + .08*support + .14*continuity
        val stretch = min(1.0,abs(ln(ratio))/.23)
        return (evidence - .092*stretch - .055*min(1.0,skipped/24)).coerceIn(0.0,1.0)
    }

    fun phrase(p: Plan, harmony: PairHarmony, pair: MixEdges? = null): MixChoice {
        val cycle = !p.pickup && !p.decay && !p.short
        val x = p.cueSec
        val pa = 60.0/p.bpmA
        val pb = if (cycle && p.loopFrames > 0) p.loopFrames/(8.0*48000) else 60.0/p.bpmB
        val entry = p.firstFrame/48000.0
        // The split is two beats into a short pickup, eight into a cycle
        // or a decaying outro. The first sample is not the handoff.
        val y = entry + when { p.pickup -> .008; p.short -> 2*pb; else -> 8*pb }
        val h = harmony.match(x,y,pa,pb)
        val name = when {
            p.pickup -> "pickup"
            p.decay -> "decay"
            p.short -> "short"
            else -> "cycle"
        }
        val a = pair?.tail
        val b = pair?.head
        val first = a?.let { BarPhrases.analyze(it,x,pa) }
        val second = b?.let { BarPhrases.analyze(it,y,pb) }
        val bars = if (first != null && second != null) first.alignment(second,x,y) else 0.0
        var cross = 0.0
        var norm = 0.0
        var bed = 0.0
        var clash = 0.0
        var count = 0
        if (a != null && b != null) {
            for (k in -8..7) {
                val i = ((x+k*pa)*100).roundToInt()
                val j = ((y+k*pb)*100).roundToInt()
                if (i !in 0 until a.count || j !in 0 until b.count) continue
                val l = GrooveMix.accent(a,x+k*pa)
                val r = GrooveMix.accent(b,y+k*pb)
                cross += 2*l*r
                norm += l*l+r*r
                bed += min(a.strength(i),b.strength(j))
                clash += a.mean(a.lead,i,min(i+22,a.count))*b.mean(b.lead,j,min(j+22,b.count))
                count++
            }
        }
        val fit = if (norm > .01) cross/norm else .5
        val confidence = if (cycle) p.correlation.coerceIn(0.0,1.0) else .5
        val boundary = if (a != null && b != null) {
            val i = (x*100).toInt().coerceIn(0,a.count-1)
            val j = (y*100).toInt().coerceIn(0,b.count-1)
            a.mean(a.lead,max(0,i-14),i+1)*b.mean(b.lead,j,min(j+14,b.count))
        } else 0.0
        val structure = if (cycle) .5+.5*confidence else .56
        val score = quality(confidence,fit,structure,bars,h,
            if (count > 0) bed/count else .5,min(1.0,2.2*clash/max(1,count)),boundary,
            pb/pa,entry)
        return MixChoice(name,score,1,harmony.keys(x,y),h,bars,first?.meter ?: 0,second?.meter ?: 0)
    }
}

/** Decode and measure stereo edges once, across every candidate. */
internal class MixEdges private constructor(val tail: AdaptiveMix.Edge, val head: AdaptiveMix.Edge) {
    companion object {
        fun read(a: FloatArray, b: FloatArray): MixEdges? {
            if (a.size%2 != 0 || b.size%2 != 0 || min(a.size,b.size) < 8*48000*2) return null
            val tail = AdaptiveMix.Edge(a)
            val head = AdaptiveMix.Edge(b)
            if (!tail.analyze() || !head.analyze()) return null
            return MixEdges(tail,head)
        }
    }
}
