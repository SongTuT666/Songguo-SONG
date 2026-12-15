package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Self-similarity of short, rhythmically aligned phrases. The signal here
 * is a *changing* pattern returning after two or four bars. A constant
 * drone, a side-chain pulse on every beat and a quiet tail are not hooks.
 * Reuse the eight chroma frames per second and the decoded edge features.
 */
internal class Refrain(
    edge: AdaptiveMix.Edge, voice: PhraseActivity, pitches: HarmonicProfile,
    anchor: Double, val beat: Double, val meter: Int,
) {
    private val origin = anchor-floor(anchor/beat)*beat
    private val size = max(0,((edge.end*.01-origin)/beat).toInt())
    private val strengths = DoubleArray(size+1)
    val bar = beat*meter

    private companion object {
        const val DIM = 18
        const val STEP = 4
        fun unit(x: Double) = x.coerceIn(.0,1.0)
    }

    init {
        if (size >= 4*meter && edge.ref>.000001) {
            val features = DoubleArray(size*STEP*DIM)
            val voiceSum = DoubleArray(size*STEP+1)
            val gates = DoubleArray(size*STEP+1)
            for (i in 0 until size*STEP) {
                val sec = origin+(i+.5)*beat/STEP
                val lo = ((sec-beat/STEP*.46)*100).roundToInt().coerceIn(0,edge.count-1)
                val end = ((sec+beat/STEP*.46)*100).roundToInt().coerceIn(lo+1,edge.count)
                val at = i*DIM
                val song = voice.voice(sec)
                features[at] = .78*song
                features[at+1] = .48*edge.mean(edge.lead,lo,end)
                features[at+2] = .40*unit(edge.mean(edge.body,lo,end)/edge.ref*1.8)
                features[at+3] = .46*unit(edge.mean(edge.air,lo,end)/edge.ref*6)
                features[at+4] = .24*unit(edge.mean(edge.bass,lo,end)/edge.ref*2)
                features[at+5] = .25*GrooveMix.accent(edge,sec)
                pitches.pattern(sec,features,at+6)
                voiceSum[i+1] = voiceSum[i]+song
                gates[i+1] = gates[i]+voice.bed(sec)
            }
            val stats = DoubleArray(3*(size*STEP+1))
            val local = DoubleArray(size+1)
            for (period in intArrayOf(meter,2*meter,4*meter)) {
                if (size<2*period) break
                ensureFusionActive()
                val lag = period*STEP
                val count = size*STEP
                // Measure adjacent repetitions with per-bin means removed.
                // Prefix sums avoid a fresh correlation for every cue.
                stats.fill(0.0)
                for (k in 0 until DIM) {
                    var sx = .0
                    var sy = .0
                    var xx = .0
                    var yy = .0
                    var xy = .0
                    for (j in lag until count) {
                        val x = features[(j-lag)*DIM+k]
                        val y = features[j*DIM+k]
                        sx+=x; sy+=y; xx+=x*x; yy+=y*y; xy+=x*y
                        if (j>=lag*2) {
                            val u = features[(j-2*lag)*DIM+k]
                            val v = features[(j-lag)*DIM+k]
                            sx-=u; sy-=v; xx-=u*u; yy-=v*v; xy-=u*v
                        }
                        if (j>=2*lag-1 && (j+1)%STEP==0) {
                            val at = (j+1)*3
                            stats[at] += xx-sx*sx/lag
                            stats[at+1] += yy-sy*sy/lag
                            stats[at+2] += xy-sx*sy/lag
                        }
                    }
                }
                for (n in period*2..size) {
                    val at = n*STEP
                    val z = 3*at
                    val denom = sqrt(max(.0,stats[z]*stats[z+1]))+.004*lag
                    val r = unit(stats[z+2]/denom)
                    val line = (voiceSum[at]-voiceSum[at-2*lag])/(2*lag)
                    val bed = (gates[at]-gates[at-2*lag])/(2*lag)
                    if (period==meter) local[n]=r
                    val active = unit((bed-.17)*3.3)
                    val sung = unit((line-.05)*4.7)
                    val history = if (period==meter) .38 else .66+.34*unit((r-local[n]+.04)*4)
                    val shape = unit((r-.31)/.46)*unit(denom/lag*19.0)
                    strengths[n] = max(strengths[n],shape*history*active*(.45+.55*sung))
                }
            }
        }
    }

    /** A complete return has just been heard at this beat. */
    fun at(seconds: Double): Double {
        val i = ((seconds-origin)/beat).roundToInt()
        return max(strengths.getOrElse(i){.0}, .90*strengths.getOrElse(i-1){.0})
    }

    /** Resist omitting an entire refrain that has not been heard even once. */
    fun lost(seconds: Double): Double {
        val i = ((seconds-origin)/beat).roundToInt().coerceIn(0,size)
        var best = 0.0
        for (n in (i+meter)..size) {
            val left = unit((n-i-meter*.65)/(2*meter))
            best = max(best,left*strengths[n])
        }
        return max(0.0,best-.74*at(seconds))
    }
}