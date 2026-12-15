package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Centre-line activity at 10 ms spacing. Score a phrase across several beats, not a single peak. */
internal class PhraseActivity(private val edge: AdaptiveMix.Edge, vocal: VocalProfile) {
    private val sums = DoubleArray(edge.count + 1)
    private val level = DoubleArray(edge.count + 1)
    private val pulse = DoubleArray(edge.count + 1)
    init {
        for (i in 0 until edge.count) {
            val v = vocal.presence(i * .01)
            sums[i+1] = sums[i] + v * min(1.0, edge.strength(i)*2)
            level[i+1] = level[i] + edge.strength(i)
            pulse[i+1] = pulse[i] + edge.accent[i]
        }
    }

    private fun average(sum: DoubleArray, s: Double, e: Double): Double {
        val i = (s*100).roundToInt().coerceIn(0,edge.count)
        val j = (e*100).roundToInt().coerceIn(i,edge.count)
        return (sum[j]-sum[i])/max(1,j-i)
    }

    fun voice(t: Double) = average(sums,t-.10,t+.13)
    fun bed(t: Double) = average(level,t-.10,t+.13)

    // Prefer a breathing space before a new line. A section with both a new
    // rhythm and a new lead can justify passing over a less suitable intro.
    fun entrance(t: Double, beat: Double): Double {
        val lead = average(sums,t+.06,t+beat*2.3)
        val gap = average(sums,t-beat*.85,t+.02)
        val lift = average(level,t,t+beat*2.3)-average(level,t-beat*1.8,t)
        val attack = average(pulse,t,t+beat*2)-average(pulse,t-beat*2,t)
        val line = ((lead-gap)*2.6).coerceIn(0.0,1.0)
        return .65*line + .23*(lift*2.7).coerceIn(0.0,1.0) + .12*(attack*14).coerceIn(0.0,1.0)
    }

    fun release(t: Double, beat: Double): Double {
        val before = average(sums,t-beat*2,t-.08)
        val after = average(sums,t-.04,t+beat*.75)
        return ((before-after)*2.5).coerceIn(0.0,1.0)
    }
}

/** WSOLA applies exactly the same grain offsets and fades to the centre estimate. */
internal class WarpedVoice(val profile: VocalProfile, frames: Int) {
    val stem = FloatArray(frames)
    fun write(dst: Int, source: Int, gain: Float) {
        val value = profile.sample(source)
        stem[dst] += (value-stem[dst])*gain
    }
}

/**
 * A tiny gap in a sung line can look like its ending, especially without
 * timed words. Test the next bar line for an actual release in both the
 * centre and accompaniment. Input functions take offsets in beats.
 */
internal object ClosingBar {
    private fun mean(lane: (Double) -> Double, from: Double, to: Double): Double {
        var sum = .0
        for (i in 0 until 8) sum += lane(from+(i+.5)*(to-from)/8)
        return sum/8
    }

    fun supports(
        meter: Int,
        voiceA: (Double) -> Double, bedA: (Double) -> Double,
        voiceB: (Double) -> Double,
    ): Boolean {
        if (meter !in 3..4) return false
        // A single bright new drum hit or a voice already there is not
        // the beginning of a new sentence. Test the sustained change.
        val arrival = mean(voiceB,.20,2.25)
        if (arrival<.27 || arrival-mean(voiceB,-2.0,-.20)<.135) return false
        val line = mean(voiceA,.0,meter-1.0)
        val rest = mean(voiceA,meter-.55,meter+.65)
        if (line<.125 || rest>.54*line || voiceA(meter.toDouble())>.105) return false
        val band = mean(bedA,.0,meter-1.0)
        val after = mean(bedA,meter-.30,meter+1.5)
        return band>.35 && after>=.09 && after<.71*band &&
            bedA(meter.toDouble())<.68*band && mean(voiceA,meter+.60,meter+2.0)<.83*line
    }

    /**
     * For an exposed last line, let the following downbeat belong to B.
     * This alternative needs a real instrumental lead-in under the whole
     * line and enough recorded decay after the last foreground syllable.
     * The time origin is the existing title change, measured in beats.
     */
    fun ending(
        meter: Int, end: Double, available: Double, approach: Double,
        voiceA: (Double) -> Double, bedB: (Double) -> Double, voiceB: (Double) -> Double,
    ): Int? {
        if (meter !in 3..4 || !end.isFinite() || !available.isFinite() || !approach.isFinite() ||
            end<.7*meter || end>2.05*meter || approach<2.0*meter) return null
        val beat = (end/meter).roundToInt()*meter
        if (beat-end !in -.10..1.1 || available-beat<1.4) return null
        val call = mean(voiceA,.0,end-.30)
        val response = mean(voiceB,.42,2.25)
        if (call<.30 || response<.28 || mean(voiceA,end-1.2,end-.16)<.28 ||
            response-mean(voiceB,-2.0,.0)<.16 || mean(voiceA,0.0,1.4)<.28) return null
        // Keep a pickup clear of the call. In particular do not move an
        // already active second singer over the last few beats in A.
        for (i in -meter*2..0) {
            val t = i*.5
            if (bedB(t)<.16 || voiceB(t)>min(.50,response*.86)) return null
        }
        return beat
    }

    /** A vocal pickup may finish between bar lines. Allow the adjacent
     * beat only with sustained singing, then an actual release. The next
     * lead must have a quieter approach and clear instrumental support. */
    fun pickup(
        meter: Int, end: Double, available: Double, approach: Double,
        voiceA: (Double) -> Double, bedB: (Double) -> Double, voiceB: (Double) -> Double,
    ): Int? {
        if (meter !in 3..4 || !available.isFinite() || !approach.isFinite() ||
            end !in meter*.88..meter*2.4 || approach<meter*1.88) return null
        val move=ceil(end-.10).toInt()
        if (available-move<1.4 || mean(voiceA,end-1.65,end-.20)<.44 ||
            mean(voiceA,.0,end-.30)<.30 || voiceA(end+.32)>.08) return null
        val response=mean(voiceB,.42,2.25)
        val under=max(mean(voiceB,-meter.toDouble(),-.25),mean(voiceB,-2.0,-.12))
        if (response<.33 || under>.36 || response-under<.13 ||
            mean(bedB,-meter.toDouble(),-.25)<.32) return null
        return move
    }
}
