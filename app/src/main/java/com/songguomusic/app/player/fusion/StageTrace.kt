package com.songguomusic.app.player.fusion

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*

/** Tiny read-only control data associated with a single rendered bridge, never raw audio. */
internal class StageTrace(
    val firstMs: Int,
    val data: ByteArray,
    // Optional A/B lead energy at the same 20 ms cadence. The visualizer's
    // eight-byte wire format and older traces stay unchanged.
    val vocalLevels: ByteArray? = null,
) {
    val id = sequence.incrementAndGet()
    companion object {
        private val sequence = AtomicLong()
        const val MAX_BYTES = 1600 * 8
        fun valid(first: Int, size: Int, samples: Int) =
            first in 0..32000 && size in 8..MAX_BYTES && size % 8 == 0 &&
                first + size / 8 * 20 <= samples / 96 + 20
    }
}

internal class StageBridge(val trace: StageTrace?, val audibleMs: Long)

/**
 * Subsample the weighted heads of the two decks after time stretch and gain automation.
 * The isolated proportions are estimates. Total power comes from the actual protected
 * print. No extra split, PCM copy or analysis on the audio callback.
 */
internal class StageMeter(private val count: Int) {
    private val frames = (count + 959) / 960
    private val powers = DoubleArray(frames * 16)
    private val previous = DoubleArray(4)

    fun sample(i: Int, channel: Int, deck: Int, kit: Float, bass: Float, bed: Float, voice: Float) {
        val at = i / 960 * 16 + deck * 8
        val p = channel + deck * 2
        val drum = kit.toDouble()
        val delta = drum - previous[p]
        previous[p] += delta * .16
        powers[at] += drum * drum
        powers[at+1] += (bass * bass).toDouble()
        powers[at+2] += (bed * bed).toDouble()
        powers[at+3] += (voice * voice).toDouble()
        powers[at+4] += previous[p] * previous[p]
        powers[at+5] += delta * delta * .40
    }

    fun balance(i: Int, a: Double, b: Double) {
        val at = i / 960 * 16
        powers[at+6] += a*a
        powers[at+14] += b*b
    }

    /** Record post-mix B-deck bed support (e.g. pitchedPickup wood restoration) so StageTrace stays aligned. */
    fun addBedSupport(i: Int, value: Float) {
        val at = i / 960 * 16 + 8
        val p = (value * value).toDouble()
        powers[at+2] += p
        powers[at+6] += p
    }

    fun finish(pcm: FloatArray, first: Int, wet: DoubleArray?, previous: StageTrace? = null): StageTrace {
        fun db(power: Double) = (255 + 30 * log10(max(1e-12,power))).roundToInt().coerceIn(0,255).toByte()
        val raw = ByteArray(frames * 8)
        val vocals = ByteArray(frames * 2)
        for (k in 0 until frames) {
            val n = k*16
            val from = k*960
            val end = min(count,from+960)
            val a = powers[n]+powers[n+1]+powers[n+2]+powers[n+3]
            val b = powers[n+8]+powers[n+9]+powers[n+10]+powers[n+11]
            val ga = powers[n+6]/(a+1e-10)
            val gb = powers[n+14]/(b+1e-10)
            var energy = 0.0
            for (j in (first+from)*2 until (first+end)*2) energy += (pcm[j]*pcm[j]).toDouble()
            energy /= 2*(end-from)
            val factor = energy/(a*ga+b*gb+1e-10)
            for (j in 0..5) raw[k*8+j] = db(min(energy,(powers[n+j]*ga+powers[n+8+j]*gb)*factor))
            vocals[k*2] = db(min(energy,powers[n+3]*ga*factor))
            vocals[k*2+1] = db(min(energy,powers[n+11]*gb*factor))
            raw[k*8+6] = db(energy)
            val group = from / 2400
            val coverage = wet?.let { it[group] / min(2400,count-group*2400) } ?: .78
            raw[k*8+7] = if (energy<1e-9) 0 else (96+159*coverage.coerceIn(0.0,1.0)).toInt().toByte()
            // A protected phrase may return to an already metered AI tail.
            // Follow that voice and kit instead of a discarded render.
            if (previous!=null && previous.firstMs==first/48 && previous.data.size==raw.size &&
                coverage<1.0) {
                fun carry(x: Byte,y: Byte) = ((x.toInt() and 255)*(1-coverage)+
                    (y.toInt() and 255)*coverage).roundToInt().coerceIn(0,255).toByte()
                for (i in 0..7) if (i!=6) raw[k*8+i] = carry(previous.data[k*8+i],raw[k*8+i])
                val v = previous.vocalLevels
                if (v!=null && v.size==vocals.size) {
                    for (j in k*2..k*2+1) vocals[j]=carry(v[j],vocals[j])
                }
            }
        }
        return StageTrace(first/48,raw,vocals)
    }
}
