package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Second, phase-sensitive view of the actual print. Spectral magnitudes
 * alone can mistake one note for a different instrument playing the same
 * pitch, or interpret a short tail under a bass note as a missing lead.
 * Fit positive gains in the time domain on BOTH channels. Trust them only
 * where the mixture is coherent and the two templates are distinguishable.
 * The small normal matrix is shared by each contender. No audio is saved.
 */
internal class WaveProjection(private val a: Array<FloatArray>, private val b: Array<FloatArray>,
                              private val hop: Int, frames: Int) {
    private val lanes = a+b
    private val norms = DoubleArray(8*frames)
    private val gram = DoubleArray(64*frames)
    private val trust = DoubleArray(8*frames)
    private val dots = DoubleArray(8)
    private val gains = DoubleArray(8)
    // Stride 5 (9.6 kHz) spans the entire 80 ms block with low high-frequency aliasing.
    private val interval = 5
    private val points = 2*((hop+interval-1)/interval)

    private fun dot(k: Int,x: FloatArray,y: FloatArray,offset: Int): Double {
        val stop = 2*(k+1)*hop
        var j = stop-2*hop
        var v = .0
        while(j<stop) {
            v+=x[j]*y[j+offset]+x[j+1]*y[j+offset+1]
            j+=2*interval
        }
        return v/points
    }

    init {
        for (k in 0 until frames) {
            if (k%8==0) ensureFusionActive()
            val base = k*8
            for (i in 0..7) {
                val x=lanes[i]
                val n=sqrt(dot(k,x,x,0)+1e-12)
                norms[base+i]=n
                for(j in 0 until i) {
                    val r=dot(k,x,lanes[j],0)/(n*norms[base+j])
                    gram[base*8+8*i+j]=r
                    gram[base*8+8*j+i]=r
                }
            }
            for(i in 0..7) {
                var common=.0
                for(j in 0..7) common=max(common,abs(gram[base*8+i*8+j]))
                trust[base+i]=PartScore.ease((.94-common)/.34)
            }
        }
    }

    /** Refine a spectral estimate for an excerpt. Preserve the spectral
     * result where a filter changes the phase or a unison is ambiguous. */
    fun observe(k: Int, pcm: FloatArray, first: Int, power: Double, found: DoubleArray,
                clean: DoubleArray, original: DoubleArray) {
        val base=k*8
        for(i in 0..7) {
            val n=norms[base+i]
            dots[i]=dot(k,lanes[i],pcm,first*2)/n
            val at=base*8+i*8
            var rowSum=1.007
            for(l in 0..7) if (l!=i) {
                val g=gram[at+l]
                if (g>.0) rowSum+=g
            }
            gains[i]=(dots[i]/rowSum).coerceIn(.0,n*1.68)
        }
        for(pass in 0 until 48) {
            var maxDelta=.0
            for(i in 0..7) {
                val at=base*8+i*8
                var v=dots[i]
                for(l in 0..7) if (l!=i) v-=gram[at+l]*gains[l]
                val next=(v/1.007).coerceIn(.0,norms[base+i]*1.68)
                val delta=abs(next-gains[i])
                if (delta>maxDelta) maxDelta=delta
                gains[i]=next
            }
            if (maxDelta<1e-5) break
        }
        // True explained power ||y||^2 - ||y - U g||^2 = 2 g^T d - g^T G g <= ||y||^2.
        var explained=.0
        for(i in 0..7) {
            val gi=gains[i]
            if (gi==.0) continue
            val at=base*8+i*8
            var quad=gi
            for(l in 0..7) if (l!=i) quad+=gram[at+l]*gains[l]
            explained+=gi*(2.0*dots[i]-quad)
        }
        val fit = PartScore.ease((explained.coerceAtLeast(.0)/(power+1e-8)-.62)/.33)
        for(i in 0..7) {
            val at=base+i
            val w=fit*trust[at]
            val n=norms[at]
            // Estimate transport of a lane as a gain. A bass transient
            // outside a short FFT window should not change this ratio.
            val v=clean[at]
            val input=(1-w)*v*v+w*n*n
            original[at]=sqrt(input)
            found[at]+=(gains[i]*gains[i]-found[at])*w
        }
    }
}