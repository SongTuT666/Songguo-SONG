package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Times are relative to the original PCM window. No PCM is retained by this profile. */
internal class BarProfile(
    val meter: Int,
    val confidence: Double,
    private val origin: Double,
    private val period: Double,
    private val duration: Double,
    private val downbeat: Int,
    private val support: DoubleArray,
    private val boundaries: DoubleArray,
) {
    private fun pulse(index: Int, beat: Double): Double {
        if (index !in support.indices) return 0.0
        return confidence * support[index] * (1 - 3 * abs(beat-index)).coerceAtLeast(0.0)
    }

    fun boundary(sec: Double): Double {
        if (meter == 0 || !(sec >= 0.0 && sec < duration)) return 0.0
        val beat = (sec-origin)/period
        val i = beat.roundToInt()
        return if (i in boundaries.indices) boundaries[i]*pulse(i,beat) else 0.0
    }

    /** Compare beat numbers *within* bars, irrespective of the index chosen by the beat tracker.
     * Shared phrase starts outrank ordinary downbeats. A pickup off the grid is neutral. */
    fun alignment(other: BarProfile, at: Double, bt: Double): Double {
        if (meter == 0 || other.meter == 0 ||
            !(at >= 0.0 && at < duration && bt >= 0.0 && bt < other.duration)) return 0.0
        val x = (at-origin)/period
        val y = (bt-other.origin)/other.period
        val i = x.roundToInt()
        val j = y.roundToInt()
        val w = min(pulse(i,x),other.pulse(j,y))
        if (w <= 0.0) return 0.0
        if (meter != other.meter) return -.16*w
        val a = (i+meter-downbeat)%meter
        val b = (j+meter-other.downbeat)%meter
        if (a != b) return w * if (abs(a-b) == 2 && meter == 4) -.46 else -.78
        if (a != 0) return .35*w
        val left = boundaries[i]
        val right = other.boundaries[j]
        return w * (min(left,right) - .25*abs(left-right))
    }
}

/** Estimate a recurring strong beat and the larger groupings of those beats from
 * the same stereo energy measurements used by the adaptive overlap planner. */
internal object BarPhrases {
    private val unknown = BarProfile(0,0.0,0.0,1.0,0.0,0,DoubleArray(0),DoubleArray(0))
    private class Pattern(val length: Int, val phase: Int, val strength: Double)

    // Contrast within each cycle removes slow gain changes. Discount the most
    // outstanding cycle so one drum fill cannot determine a track's bar phase.
    private fun pattern(values: DoubleArray, length: Int): Pattern {
        val cycles = values.size / length
        if (cycles < 3) return Pattern(length,0,0.0)
        // Mean pairwise cosine of the centred bar shapes. A random sequence
        // can have a loudest phase by chance, especially in a short excerpt.
        val means = DoubleArray(cycles)
        val shape = DoubleArray(length)
        var count = 0
        for (bar in 0 until cycles) {
            val start = bar*length
            for (i in start until start+length) means[bar] += values[i]/length
            var energy = 0.0
            for (i in start until start+length) {
                val v = values[i]-means[bar]
                energy += v*v
            }
            if (energy < .001) continue
            count++
            val norm = sqrt(energy)
            for (i in 0 until length) shape[i] += (values[start+i]-means[bar])/norm
        }
        if (count < 3) return Pattern(length,0,0.0)
        val similarity = (shape.sumOf { it*it } - count)/(count*(count-1))
        val stability = ((similarity-.10)/.40).coerceIn(0.0,1.0)
        var phase = 0
        var best = 0.0
        var runner = 0.0
        for (offset in 0 until length) {
            var sum = 0.0
            var square = 0.0
            var peak = 0.0
            var marked = 0
            for (bar in 0 until cycles) {
                val contrast = (values[bar*length+offset] - means[bar]).coerceIn(-.45,.45)
                sum += contrast
                square += contrast*contrast
                peak = max(peak,contrast)
                if (contrast > .012) marked++
            }
            val average = sum/cycles
            val error = sqrt(max(0.0,square/cycles-average*average)/cycles)
            val repeated = (marked.toDouble()/cycles*1.65).coerceAtMost(1.0)
            val score = ((sum-peak)/(cycles-1) - .60*error)*repeated
            if (score > best) {
                runner = best
                best = score
                phase = offset
            } else runner = max(runner,score)
        }
        // Alternating identical kicks establish a pulse but do not identify
        // which kick starts the bar.
        val margin = best-runner
        return Pattern(length,phase,min(best,1.8*margin)*stability)
    }

    fun analyze(edge: AdaptiveMix.Edge, anchor: Double, period: Double): BarProfile {
        ensureFusionActive()
        val duration = edge.frames.toDouble()/TransitionEngine.RATE
        if (period !in .30..1.10 || anchor !in -duration..duration ||
            !edge.ref.isFinite() || edge.ref <= 0 || edge.first !in 0 until edge.end) return unknown
        val origin = anchor+ceil((edge.first*.01-anchor-.04)/period)*period
        val n = ceil((edge.end*.01-origin)/period).toInt()
        if (n < 12) return unknown
        val emphasis = DoubleArray(n)
        val level = DoubleArray(n)
        val color = DoubleArray(n)
        val voice = DoubleArray(n)
        val support = DoubleArray(n)
        for (i in 0 until n) {
            if (i%16 == 0) ensureFusionActive()
            val t = origin+i*period
            val center = (t*100).roundToInt()
            val lo = max(edge.first,center-4)
            val hi = min(edge.end,center+8)
            if (hi <= lo) continue
            var hit = 0.0
            var kick = 0.0
            var peak = 0.0
            for (j in lo until hi) {
                hit = max(hit,edge.accent[j])
                kick = max(kick,edge.bass[j])
                peak = max(peak,edge.level[j])
            }
            val end = min(edge.end, (100*(t+period)).roundToInt())
            val start = max(center,edge.first)
            val avg = edge.mean(edge.level,start,end)
            val low = edge.mean(edge.bass,start,end)
            level[i] = ln(1+avg/edge.ref)
            color[i] = low/(avg+.1*edge.ref)
            voice[i] = edge.mean(edge.lead,start,end)
            support[i] = min(1.0,peak/(.19*edge.ref))
            // Low-band attacks and broad accents both matter. A louder snare
            // on beats two and four need not outweigh the downbeat kick.
            emphasis[i] = .38*hit + .40*ln(1+kick/edge.ref) + .22*ln(1+peak/edge.ref) +
                .55*level[i] + .28*voice[i]
        }
        val four = pattern(emphasis,4)
        val three = pattern(emphasis,3)
        val bar = if (three.strength > four.strength) three else four
        val margin = abs(four.strength-three.strength)
        val confidence = ((margin-.011)/.10).coerceIn(0.0,1.0) * min(1.0,n/(8.0*bar.length))
        if (confidence < .08) return unknown

        // Compare adjacent bars of sustained instrumentation and vocal activity.
        // An exceptionally strong downbeat can also mark the start of a phrase.
        val bars = (n-bar.phase)/bar.length
        val salience = DoubleArray(bars)
        val boundaries = DoubleArray(n)
        for (i in bar.phase until n step bar.length) boundaries[i] = .57
        for (k in 0 until bars) {
            val i = bar.phase+k*bar.length
            fun change(x: DoubleArray): Double {
                if (k == 0) return 0.0
                var delta = 0.0
                for (j in i until i+bar.length) delta += x[j]-x[j-bar.length]
                return abs(delta)/bar.length
            }
            val novelty = min(1.0,1.35*change(level)+.72*change(color)+.55*change(voice))
            boundaries[i] += .20*novelty
            salience[k] = .60*emphasis[i] + .40*novelty
        }
        ensureFusionActive()
        var group = pattern(salience,2)
        for (width in intArrayOf(4,8)) {
            val alternative = pattern(salience,width)
            if (alternative.strength > group.strength) group = alternative
        }
        val recurring = ((group.strength-.014)/.10).coerceIn(0.0,1.0)
        for (k in group.phase until bars step group.length) {
            val i = bar.phase+k*bar.length
            boundaries[i] += (1-boundaries[i])*recurring
        }
        return BarProfile(bar.length,confidence,origin,period,duration,bar.phase,support,boundaries)
    }
}
