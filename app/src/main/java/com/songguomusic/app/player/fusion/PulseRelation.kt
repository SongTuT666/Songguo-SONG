package com.songguomusic.app.player.fusion

import kotlin.math.*

/** The measured quarter notes can meet on a longer pulse. Preserve B's
 * natural metre. Test the *actual* repeated downbeats of A before using
 * a 3:2 or 4:3 relation; never speed up a vocal by the metre ratio. */
internal object PulseRelation {
    class Match(val grid: Groove, val outgoing: Int, val incoming: Int)

    fun normal(x: Double,y: Double) = listOf(x to y,x*2 to y,x to y*2,x*.5 to y,x to y*.5)
        .filter { (l,r) -> l in 60.0..170.0 && r in 60.0..170.0 }
        .minByOrNull { (l,r) -> abs(ln(l/r)) }

    fun alternate(a: AdaptiveMix.Edge, b: AdaptiveMix.Edge, x: Groove, y: Groove): Match? {
        val (l,r) = normal(x.bpm,y.bpm) ?: return null
        if (max(l/r,r/l)<1.245 || min(x.confidence,y.confidence)<.46 ||
            min(x.matchedBeats,y.matchedBeats)<9 || max(x.jitterSec,y.jitterSec)>.024) return null
        val ratios = arrayOf(3 to 2,2 to 3,4 to 3,3 to 4)
        val (m,n) = ratios.minBy { abs(ln(x.bpm/y.bpm*it.second/it.first)) }
        val bpm = x.bpm*n/m
        if (bpm !in 60.0..170.0 || abs(ln(bpm/y.bpm))>.040) return null

        fun repeat(edge: AdaptiveMix.Edge, grid: Groove, group: Int, phase: Int, tail: Boolean): Double {
            val step = 60.0/grid.bpm
            val period = step*group
            val origin = grid.anchorSec+phase*step
            val lo = if (tail) max(edge.first*.01,edge.end*.01-24) else edge.first*.01
            val hi = if (tail) edge.end*.01 else min(edge.end*.01,lo+24)
            var t = origin+ceil((lo-origin)/period)*period
            var strong = 0
            var sum = 0.0
            var beats = 0
            while (t<hi) {
                val hit = GrooveMix.accent(edge,t)
                if (hit>.22) strong++
                sum += hit
                beats++
                t+=period
            }
            if (beats<5 || strong*3<beats) return 0.0
            return sum/beats
        }
        // Shift by whole original beats only. No transient or syllable is
        // quantized. The next stable common accent recurs every m:n beats.
        val support = DoubleArray(m) { repeat(a,x,m,it,true) }
        val phase = support.indices.maxBy { support[it] }
        val shared = (0 until n).maxOf { repeat(b,y,n,it,false) }
        if (min(support[phase],shared)<.18) return null
        val projected = x.copy(bpm=bpm,anchorSec=x.anchorSec+phase*60.0/x.bpm,
            confidence=x.confidence*(.76+.17*min(support[phase],shared).coerceAtMost(1.0)))
        return Match(projected,m,n)
    }
}
