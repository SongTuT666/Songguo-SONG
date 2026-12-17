package com.songguomusic.app.player

import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 极简迭代式 radix-2 复数 FFT（原地计算）。
 * re/im 长度必须是 2 的幂。
 */
object Fft {
    // Common analysis lengths retain at most 128 KiB of swap indices in total.
    // Larger supported transforms use the original preparation without retaining a plan.
    private const val MAX_CACHED_POWER = 14
    private val plans = AtomicReferenceArray<Plan>(MAX_CACHED_POWER + 1)

    fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        require(n == im.size && n > 1 && (n and (n - 1)) == 0) { "FFT size must be a power of two" }
        val plan = planFor(n)

        // 位反转重排
        if (plan != null) {
            var swap = 0
            while (swap < plan.swapCount) {
                val i = plan.swaps[swap]
                val j = plan.swaps[swap + 1]
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
                swap += 2
            }
        } else {
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
        }

        // 蝶形运算
        var stage = 0
        val stages = Integer.numberOfTrailingZeros(n)
        var len = 2
        if (plan != null) {
            val twRe = plan.twiddleRe
            val twIm = plan.twiddleIm
            while (stage < stages) {
                val half = len shr 1
                val base = half - 1
                var i = 0
                while (i < n) {
                    var k = 0
                    while (k < half) {
                        val twIdx = base + k
                        val curRe = twRe[twIdx]
                        val curIm = twIm[twIdx]
                        val i1 = i + k
                        val i2 = i1 + half
                        val uRe = re[i1]
                        val uIm = im[i1]
                        val vRe = re[i2] * curRe - im[i2] * curIm
                        val vIm = re[i2] * curIm + im[i2] * curRe
                        re[i1] = uRe + vRe
                        im[i1] = uIm + vIm
                        re[i2] = uRe - vRe
                        im[i2] = uIm - vIm
                        k++
                    }
                    i += len
                }
                len = len shl 1
                stage++
            }
        } else {
            while (stage < stages) {
                val ang = (2.0 * PI / len).toFloat()
                val wRe = cos(ang)
                val wIm = -sin(ang)
                var i = 0
                while (i < n) {
                    var curRe = 1f
                    var curIm = 0f
                    val half = len shr 1
                    for (k in 0 until half) {
                        val uRe = re[i + k]
                        val uIm = im[i + k]
                        val vRe = re[i + k + half] * curRe - im[i + k + half] * curIm
                        val vIm = re[i + k + half] * curIm + im[i + k + half] * curRe
                        re[i + k] = uRe + vRe
                        im[i + k] = uIm + vIm
                        re[i + k + half] = uRe - vRe
                        im[i + k + half] = uIm - vIm
                        val t = curRe * wRe - curIm * wIm
                        curIm = curRe * wIm + curIm * wRe
                        curRe = t
                    }
                    i += len
                }
                len = len shl 1
                stage++
            }
        }
    }

    private fun planFor(size: Int): Plan? {
        val power = Integer.numberOfTrailingZeros(size)
        if (power > MAX_CACHED_POWER) return null
        plans.get(power)?.let { return it }
        return synchronized(plans) {
            plans.get(power) ?: Plan(size).also { plans.set(power, it) }
        }
    }

    /** Immutable preparation with flat per-stage twiddles (at most ~128 KiB across all cached powers). */
    private class Plan(size: Int) {
        val swaps = IntArray(size)
        val swapCount: Int
        val twiddleRe = FloatArray(size - 1)
        val twiddleIm = FloatArray(size - 1)

        init {
            var count = 0
            var j = 0
            for (i in 1 until size) {
                var bit = size shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    swaps[count++] = i
                    swaps[count++] = j
                }
            }
            swapCount = count
            var len = 2
            while (len <= size) {
                val half = len shr 1
                val base = half - 1
                val step = -2.0 * PI / len
                for (k in 0 until half) {
                    val angle = step * k
                    twiddleRe[base + k] = cos(angle).toFloat()
                    twiddleIm[base + k] = sin(angle).toFloat()
                }
                len = len shl 1
            }
        }
    }
}
