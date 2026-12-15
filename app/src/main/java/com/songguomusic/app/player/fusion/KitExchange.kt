package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Common clock for the warped PCM and its accents. Keep the player's integrated
 * tempo ramp, including the hinge. Never retime a lead to follow a drum edit. */
internal class MixPulse(private val time: FusionTimeline, private val pair: StemPair) {
    val beat = pair.beat
    val pivot = pair.pivot
    val count = pair.count
    private val input = source(pivot)
    private fun source(i: Int) = time.incomingUs(((pair.first+i)*1000L+24)/48)
    fun phase(i: Int): Double = if (time.native) (i-pivot).toDouble()/beat
        else (source(i)-input)*time.bpmB/60e6

    fun frame(phase: Double): Int {
        var lo = 0
        var hi = count-1
        while (lo < hi) {
            val mid = (lo+hi) ushr 1
            if (phase(mid)<phase) lo = mid+1 else hi = mid
        }
        return lo
    }
}

/** An attack label describes its treatment, not a new separated instrument.
 * Some shakers, rim clicks and pitched percussion live in the residual bed. */
internal enum class Strike { KICK, SNARE, CLAP, HAT, SHAKER, PERCUSSION, FILL }

internal class KitExchange private constructor(
    val events: List<Event>, val air: FloatArray, val weight: FloatArray,
) {
    class Event(val tick: Int, val role: Strike, val power: Double, val residual: Boolean,
                val subdivision: Double, val recurrent: Boolean) {
        val band get() = when(role) {
            Strike.KICK -> 0
            Strike.SNARE,Strike.CLAP,Strike.FILL -> 1
            else -> 2
        }
    }
    /** Gain per five milliseconds, separately for body, kit tops and bed tops. */
    class Gates(val cells: Int) {
        val low = FloatArray(cells) { 1f }
        val kit = FloatArray(cells) { 1f }
        val body = FloatArray(cells) { 1f }
        val bed = FloatArray(cells) { 1f }
        var edits = 0
        fun yield(hit: Event, depth: Double) {
            val g = when (hit.band) {
                0 -> low
                1 -> body
                else -> if (hit.residual) bed else kit
            }
            val release = when (hit.role) {
                Strike.KICK -> 20
                Strike.SNARE, Strike.CLAP -> 14
                Strike.SHAKER, Strike.FILL -> 11
                else -> 8
            }
            for (i in max(0,hit.tick-4)..min(g.lastIndex,hit.tick+release)) {
                val x = i-hit.tick
                val t = if (x<0) (x+4)/3.0 else (release-x)/(release-2.0)
                val reduction = depth*shape(t)
                g[i] = min(g[i],(1-reduction).toFloat())
                // Leave space for a coincident backbeat when changing kicks.
                // Its attack shares some energy with the low band, not all.
                if (hit.band==0) body[i] = min(body[i],(1-.39*reduction).toFloat())
                if (hit.band==1) low[i] = min(low[i],(1-.22*reduction).toFloat())
            }
            edits++
        }
    }

    companion object {
        const val HOP = 240
        private fun shape(x: Double) = x.coerceIn(0.0,1.0).let { it*it*(3-2*it) }

        fun read(kit: FloatArray, bed: FloatArray, clock: MixPulse): KitExchange {
            val main = DrumFusion.analyze(kit)
            val other = DrumFusion.analyze(bed)
            val n = clock.count/HOP
            val color = FloatArray(n)
            val weight = FloatArray(n)
            val beats = FloatArray(n)
            val peaks = Array(3) { FloatArray(n) }
            for (i in 0 until n) {
                if (i%128==0) ensureFusionActive()
                beats[i] = clock.phase(i*HOP).toFloat()
                var hf = 0f
                var e = 0f
                val end = 2*(i+1)*HOP
                var j = 2*i*HOP+2
                while (j < end) {
                    val h = (kit[j]-kit[j-2])+(bed[j]-bed[j-2])
                    hf += h*h
                    e += kit[j]*kit[j]
                    j+=2
                }
                color[i] = sqrt(hf/HOP)
                weight[i] = sqrt(e/HOP)
                for (k in 0..2) peaks[k][i] = main.hits[k].getOrElse(i){0f}
                peaks[2][i] = max(peaks[2][i],other.hits[2].getOrElse(i){0f})
            }
            val events = ArrayList<Event>()
            for (i in 0 until n) for (k in 0..2) {
                val strength = peaks[k][i].toDouble()
                if (strength<.19 || (k==2 && color[i]<.0007f && color[min(i+1,n-1)]<.0007f)) continue
                val residual = k==2 && other.hits[2].getOrElse(i){0f} > main.hits[2].getOrElse(i){0f}
                // Look for the same subdivision on surrounding beats, including a
                // consistent laid-back or ahead-of-the-beat placement.
                val phase = beats[i].toDouble()
                var repetitions = 0
                for (delta in -4..4) {
                    if (delta==0) continue
                    val target = phase+delta
                    val at = clock.frame(target)/HOP
                    for (j in max(0,at-5)..min(n-1,at+5)) {
                        if (abs(beats[j]-target)<.046 && peaks[k][j]>.19f) {
                            repetitions++
                            break
                        }
                    }
                }
                val count = (max(0,i-34)..min(n-1,i+34)).count { peaks[k][it]>.23f }
                val edge = max(color[i],color[min(n-1,i+1)])
                val ring = color[min(n-1,i+4)] + color[min(n-1,i+6)]
                val role = when {
                    k==0 -> Strike.KICK
                    k==1 && repetitions==0 && count>=4 -> Strike.FILL
                    k==1 && edge>weight[i]*.55 && ring>.25*edge -> Strike.CLAP
                    k==1 -> Strike.SNARE
                    ring>.42*edge && (residual || count>=3) -> Strike.SHAKER
                    residual && repetitions==0 -> Strike.PERCUSSION
                    else -> Strike.HAT
                }
                events += Event(i,role,strength,residual,phase,repetitions>=2)
            }
            return KitExchange(events,color,weight)
        }

        // A repeated displaced subdivision is evidence for swing. Two whole
        // trains offset by the same small amount are competing clocks, however.
        /** The pickup inherits a nearby accent already played by A. One
         * slot, one timbre. Don't move genuine offbeats or catch a second
         * hat from a fast run. Return a tick, never a grid subdivision. */
        fun inherit(hits: List<Event>, predicted: Int, beatTicks: Double): Event? {
            val limit = (beatTicks*.060).roundToInt().coerceIn(3,8)
            var found: Event? = null
            for (h in hits) {
                if (h.band!=2 || h.residual || h.power<.26 || abs(h.tick-predicted)>limit) continue
                val previous=found
                if (previous==null || abs(h.tick-predicted)<abs(previous.tick-predicted) ||
                    abs(h.tick-predicted)==abs(previous.tick-predicted) && h.power>previous.power) found=h
            }
            return found
        }

        fun conflicts(a: Event, b: Event, beatTicks: Double, repeatedOffset: Boolean): Boolean {
            if (a.band!=b.band) return false
            val ticks = abs(a.tick-b.tick)
            val beatDistance = abs(a.subdivision-b.subdivision)
            if (a.band==0) return ticks<=min(17.0,.16*beatTicks)
            if (a.band==1) return ticks<=min(11.0,.105*beatTicks) &&
                (a.role!=Strike.FILL && b.role!=Strike.FILL || ticks<=4)
            if (ticks<=3) return true
            if (beatDistance>=.112 || ticks>13) return false
            if (repeatedOffset) return true
            if (a.recurrent || b.recurrent || beatDistance>.082) return false
            return min(a.power,b.power)>.28
        }

        class Clash(val left: Event, val right: Event, val repeated: Boolean)

        fun clashes(a: List<Event>, b: List<Event>, beatTicks: Double): List<Clash> {
            var lo = 0
            val pairs = ArrayList<Clash>()
            val offsets = IntArray(35)
            for (x in a) {
                while (lo<b.size && b[lo].tick<x.tick-17) lo++
                var best: Event? = null
                var diff = 18
                for (k in lo until b.size) {
                    val y = b[k]
                    if (y.tick-x.tick>17) break
                    if (x.band!=y.band || abs(y.tick-x.tick)>=diff) continue
                    diff = abs(y.tick-x.tick)
                    best = y
                }
                if (best==null) continue
                if (x.band==2 && diff in 4..13) offsets[best.tick-x.tick+17]++
                pairs += Clash(x,best,false)
            }
            return pairs.mapNotNull { c ->
                val i = c.right.tick-c.left.tick+17
                val repeated = c.left.band==2 && i in 4..30 && abs(i-17)>=4 &&
                    offsets[i-1]+offsets[i]+offsets[i+1]>=3
                if (conflicts(c.left,c.right,beatTicks,repeated)) Clash(c.left,c.right,repeated) else null
            }
        }

        fun duck(collisions: List<Clash>, size: Int, top: Int, body: Int, low: Int): Pair<Gates,Gates> {
            val a = Gates(size)
            val b = Gates(size)
            for (c in collisions) {
                val x = c.left
                val y = c.right
                val turn = when(x.band) { 2 -> top; 1 -> body; else -> low }
                val incoming = (x.tick+y.tick)*HOP/2 >= turn
                val depth = when(x.band) { 0 -> .95; 1 -> .87; else -> if (c.repeated) .89 else .72 }
                if (incoming) a.yield(x,depth*min(1.0,y.power*3.3))
                else b.yield(y,depth*min(1.0,x.power*3.3))
            }
            return a to b
        }
    }
}
