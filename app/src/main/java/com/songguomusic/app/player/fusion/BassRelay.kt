package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Signed, stereo low-band correlation around the bass change. Preserve power
 * for unrelated notes, compensate coherent sums, and shorten the ambiguous
 * centre of an opposed-phase exchange rather than boosting a null.
 */
internal class BassRelay(left: FloatArray, right: FloatArray) {
    private val stride = KitExchange.HOP
    private val n = (left.size/2+stride-1)/stride
    private val correlation = DoubleArray(n+1)

    init {
        require(left.size==right.size && left.size%2==0)
        val x = DoubleArray(n+1)
        val y = DoubleArray(n+1)
        val xy = DoubleArray(n+1)
        val coeff = 1-exp(-2*PI*165/48000)
        for (c in 0..1) {
            var a = 0.0
            var b = 0.0
            for (k in 0 until n) {
                if (k%120==0) ensureFusionActive()
                val end = min(left.size,(k+1)*2*stride)
                var j = k*2*stride+c
                var l = 0.0
                var r = 0.0
                var cross = 0.0
                while (j<end) {
                    a += coeff*(left[j]-a)
                    b += coeff*(right[j]-b)
                    l += a*a
                    r += b*b
                    cross += a*b
                    j+=2
                }
                x[k+1] += l
                y[k+1] += r
                xy[k+1] += cross
            }
        }
        for (i in 1..n) {
            x[i]+=x[i-1]
            y[i]+=y[i-1]
            xy[i]+=xy[i-1]
        }
        for (k in 0..n) {
            val first=max(0,k-5)
            val last=min(k+5,n)
            val floor=(last-first)*stride*.000018
            val product=(x[last]-x[first]+floor)*(y[last]-y[first]+floor)
            if (product>1e-14) correlation[k]=((xy[last]-xy[first])/sqrt(product)).coerceIn(-1.0,1.0)
        }
    }

    /** Write the two matched gains. A rest on the arriving part keeps the
     * existing bass alive. No polarity reversal, delay or extra low synth. */
    fun write(i: Int, turn: Double, availableA: Double, availableB: Double,
              gainA: Double, gainB: Double, dest: FloatArray) {
        val agree = correlation[(i/stride).coerceIn(0,n)]
        val reliable = min(availableA,availableB)
        val hurry = PartScore.ease((-agree-.22)/.57)*reliable
        val t = ((turn-.5)*(1.0+4.5*hurry)+.5).coerceIn(0.0,1.0)
        val a = cos(.5*PI*t)
        val b = sin(.5*PI*t)
        val attenuation = 1/sqrt(1+2*max(0.0,agree)*a*b)
        val dryA = 1-turn*(.10+.90*availableB)
        val dryB = 1-(1-turn)*availableA
        dest[3] = (gainA*(dryA+(a*attenuation-dryA)*reliable)).toFloat()
        dest[10] = (gainB*(dryB+(b*attenuation-dryB)*reliable)).toFloat()
    }
}
