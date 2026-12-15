package com.songguomusic.app.ai

import java.util.concurrent.CancellationException
import kotlin.math.*

/** HT-Demucs expects exactly 7.8 s of stereo at 44.1 kHz. All input offsets are at 48 kHz. */
internal object StemSignal {
    const val RATE = 44_100
    const val FRAMES = 343_980
    const val INPUT = 374_400
    private const val RADIUS = 32
    private const val PHASES = 147
    private const val STEP = 160

    // 160/147 resampling with a shared, symmetric Blackman-windowed kernel per phase.
    private val kernels = Array(PHASES) { phase ->
        val cutoff = .88
        val taps = FloatArray(2*RADIUS+1) { index ->
            val t = index - RADIUS - phase.toDouble()/PHASES
            val w = PI*t/RADIUS
            val window = .42 + .5*cos(w) + .08*cos(2*w)
            when {
                abs(t) >= RADIUS -> 0f
                t == 0.0 -> cutoff.toFloat()
                else -> (window*sin(PI*cutoff*t)/(PI*t)).toFloat()
            }
        }
        val sum = taps.sum()
        for (i in taps.indices) taps[i] /= sum
        taps
    }

    @JvmOverloads
    fun segment(stereo: FloatArray, frame: Int,
                result: FloatArray = FloatArray(2*FRAMES)): FloatArray {
        require(stereo.size%2 == 0 && frame in 0..stereo.size/2-INPUT)
        require(result.size==2*FRAMES && result!==stereo)
        for (out in 0 until FRAMES) {
            if (out%4096 == 0 && Thread.currentThread().isInterrupted) throw CancellationException()
            var pos = 2*(frame + out*STEP/PHASES - RADIUS)
            var l = 0f
            var r = 0f
            val taps = kernels[(out*STEP)%PHASES]
            if (pos>=0 && pos+2*taps.size<=stereo.size) {
                for (coeff in taps) {
                    l += coeff * stereo[pos]
                    r += coeff * stereo[pos+1]
                    pos += 2
                }
            } else for (coeff in taps) {
                if (pos in stereo.indices) {
                    l += coeff * stereo[pos]
                    r += coeff * stereo[pos+1]
                }
                pos += 2
            }
            result[2*out] = l
            result[2*out+1] = r
        }
        return result
    }

    class Levels(val gain: Float, val rmsDb: DoubleArray, val residualDb: Double)

    /** Measure raw output, before any protective gain or preview fade, in the model's order. */
    fun levels(mix: FloatArray, stems: Array<FloatArray>): Levels {
        require(mix.size == FRAMES*2 && stems.size == 4 && stems.all { it.size == mix.size })
        val sums = DoubleArray(4)
        var signal = 0.0
        var difference = 0.0
        var peak = 0f
        for (i in mix.indices) {
            val x = mix[i]
            signal += x*x
            peak = max(peak, abs(x))
            var error = x.toDouble()
            for (j in 0..3) {
                val y = stems[j][i]
                sums[j] += y*y
                peak = max(peak, abs(y))
                error -= y
            }
            difference += error*error
        }
        require(peak.isFinite() && signal > 1e-8 && sums.all { it.isFinite() } && sums.sum() > 1e-8)
        return Levels(min(1f, .97f/peak), DoubleArray(4) { 10*log10(max(1e-15,sums[it]/mix.size)) },
            10*log10(max(1e-15,difference/signal)))
    }

    /** Same envelope for every part, preserving relative levels while soloing. */
    fun preview(samples: FloatArray, gain: Float) {
        val fade = RATE / 40
        for (i in 0 until samples.size/2) {
            val edge = min(i,samples.size/2-1-i)
            val level = if (edge >= fade) gain else gain*(.5-.5*cos(PI*edge/fade)).toFloat()
            samples[2*i] *= level
            samples[2*i+1] *= level
        }
    }
}
