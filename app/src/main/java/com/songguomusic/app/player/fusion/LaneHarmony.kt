package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Compare the notes that might actually share a bar in the warped clock.
 * A lead over B accompaniment can work even if two full chords would not.
 * Unknown, noisy or unpitched passages contribute no evidence either way. */
internal class LaneHarmony(a: Array<FloatArray>, b: Array<FloatArray>) {
    val instrumental: Boolean
    private val frames = a[0].size/2
    private val hop = 6000
    private val steps = (frames+hop-1)/hop+1
    private val tune = DoubleArray(steps)
    private val singerA = DoubleArray(steps)
    private val singerB = DoubleArray(steps)

    /** Only queried on a long, bass-led instrumental pickup. Reuse the
     * outgoing melody profiles and avoid a fifth analysis for other edits.
     * Weight poor local matches twice so a good final bar cannot hide
     * a clashing singer at the start of the phrase. */
    private val incomingBass by lazy { HarmonicMix.analyze(b[1], minBin = HarmonicMix.BASS_FIRST) }
    private val leftBed: HarmonicProfile
    private val leftSinger: HarmonicProfile?
    fun bassFit(from: Int, to: Int): Double {
        var sum=0.0
        var count=0
        for (i in from until to step hop) {
            val t=i.toDouble()/48000
            val chord=incomingBass.matchLine(leftBed,t,t)
            val voice=leftSinger?.let { incomingBass.match(it,t,t).takeIf { v -> v != 0.0 } ?: it.matchLine(incomingBass,t,t) } ?: 0.0
            val relation=if (voice==.0) chord else .60*voice+.40*chord
            sum+=relation+min(.0,relation)
            count++
        }
        return sum/max(1,count)
    }


    init {
        fun sung(pcm: Array<FloatArray>): Boolean {
            var active = 0
            var total = 0
            for (k in 0 until frames step hop) {
                var energy = 1e-6
                var voice = 0.0
                val last = min(k+hop,frames)*2
                for (j in k*2 until last step 22) {
                    val v = pcm[3][j]
                    val mix = v+pcm[0][j]+pcm[1][j]+pcm[2][j]
                    energy += mix*mix
                    voice += v*v
                }
                if (voice>.064*energy) active++
                total++
            }
            return active>=max(3,total/14)
        }
        val x = sung(a)
        val y = sung(b)
        instrumental = !x && !y
        val l = HarmonicMix.analyze(a[2])
        val r = HarmonicMix.analyze(b[2])
        val leadA = if (x) HarmonicMix.analyze(a[3]) else null
        val leadB = if (y) HarmonicMix.analyze(b[3]) else null
        leftBed=l
        leftSinger=leadA
        for (k in 0 until steps) {
            val sec = k*.125
            fun fit(left: HarmonicProfile, right: HarmonicProfile): Double {
                val before = left.match(right,sec-.25,sec-.25)
                val after = left.match(right,sec+.25,sec+.25)
                return .50*left.match(right,sec,sec)+.25*(before+after)
            }
            fun fitLine(line: HarmonicProfile, bed: HarmonicProfile): Double {
                val before = line.matchLine(bed,sec-.25,sec-.25)
                val after = line.matchLine(bed,sec+.25,sec+.25)
                return .50*line.matchLine(bed,sec,sec)+.25*(before+after)
            }
            tune[k] = fit(l,r)
            singerA[k] = if (leadA!=null) fitLine(leadA,r) else 0.0
            singerB[k] = if (leadB!=null) fitLine(leadB,l) else 0.0
        }
    }

    private fun at(x: DoubleArray, i: Int): Double {
        val j=i.coerceIn(0,frames-1)
        val k=j/hop
        return x[k]+(x[k+1]-x[k])*(j%hop)/hop
    }
    fun melody(i: Int) = at(tune,i)
    fun lineA(i: Int) = at(singerA,i)
    fun lineB(i: Int) = at(singerB,i)
}
