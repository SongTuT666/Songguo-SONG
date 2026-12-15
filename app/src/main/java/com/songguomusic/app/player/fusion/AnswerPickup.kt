package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * An immediate, dry answer can have a strong instrumental entrance a bar
 * later. Bring only that wide figure forward under the outgoing solo.
 * Never borrow the centre, duplicate a lyric or replace the full-band
 * attack. A weak side, one isolated hit or excessive drift is a refusal.
 */
internal object AnswerPickup {
    private const val RATE = 48000
    private const val HOP = RATE / 20

    // Let the borrowed chord ring through the breath. Feed only the
    // measured wide component to the taps. The subsequent lead never
    // enters this delay line. Stop during the first beat of the reply.
    internal fun ring(out: FloatArray, at: Int, chord: FloatArray, beat: Int, limit: Int,
                      sustain: Boolean = false) {
        val start=at+chord.size
        val length=minOf(if (sustain) beat*3 else beat*3/2,limit-start,out.size/2-start)
        if (length<4800 || beat<9600 || chord.size<2*beat || at<0) return
        val pre=min(beat/2,chord.size-2*beat)
        fun sample(i: Int, delay: Int): Float = if (i-delay in chord.indices) chord[i-delay] else 0f
        var l=.0
        var r=.0
        for (j in -pre until length) {
            val i=chord.size+j
            // Diffuse the previous chord with short, damped reflections
            // following the rhythm. No feedback loop.
            val first=sample(i,beat*3/2)
            val second=sample(i,beat*5/4)
            val left=.58*first+.31*second+.22*sample(i,beat-887)
            val right=.58*first+.31*second+.22*sample(i,beat+717)
            // A very short pre-roll can leave an exposed rest in the
            // answering phrase. Carry only the struck chord across that
            // breath, ending before B returns to unprocessed playback.
            val tail=if (sustain && j>0) {
                val u=(j.toDouble()/beat).coerceAtMost(1.0)
                u*u*(3-2*u)*(.67*sample(i,beat*5/2)+.39*sample(i,beat*3))
            } else .0
            l+=.18*(left+tail-l)
            r+=.18*(right+tail-r)
            val f=if (j<0) (pre+j).toDouble()/max(1,pre) else (length-1-j).toDouble()/length
            val env=f*f*(3-2*f)
            val k=2*(start+j)
            out[k]+=(env*l/sqrt(1+83*l*l)).toFloat()
            out[k+1]+=(env*r/sqrt(1+83*r*r)).toFloat()
        }
    }

    fun add(
        out: FloatArray, intro: FloatArray, enter: Int, clock: PhraseMix.Clock, meter: Int,
        refA: Double, refB: Double, layers: FusionLayers,
    ): FusionLayers? {
        if (!refA.isFinite() || !refB.isFinite() || meter !in 3..4 || enter !in 1..out.size/2 || min(refA,refB)<.001) return null
        val phase=clock.beats(enter.toDouble()/RATE)
        val cycle=2.0*meter
        // Use the existing continuous ramp, then retain the original sound
        // of the attack. Only a very small phase error across the figure is safe.
        val span=clock.time(phase+cycle)-clock.time(phase)
        val before=clock.time(phase+meter)-clock.time(phase-meter)
        if (abs(before-span)>.014) return null
        val offset=(span*RATE).roundToInt()
        val n=min(offset,intro.size/2)
        val groups=n/HOP
        if (groups<34 || enter<offset+HOP) return null
        val side=DoubleArray(groups)
        val width=DoubleArray(groups)
        var peak=.0
        for (k in 0 until groups) {
            var s=.0
            var m=.0
            for (i in k*2*HOP until (k+1)*2*HOP step 4) {
                val x=(intro[i]-intro[i+1])*.5
                val y=(intro[i]+intro[i+1])*.5
                s+=x*x
                m+=y*y
            }
            side[k]=sqrt(2*s/HOP)
            width[k]=s/max(1e-12,s+m)
            peak=max(peak,side[k])
        }
        if (peak<refB*.22) return null
        // Require an initial narrower phrase, then a sustained wide part.
        val floor=max(.12*refB,.18*peak)
        val attack=(max(5,groups/4)..groups-31).firstOrNull { i ->
            side[i]>=floor && width[i]>.145 &&
                (i-5 until i).count { side[it]<floor || width[it]<.095 }>=3 &&
                (i until i+8).count { side[it]>=floor && width[it]>.15 }>=6
        } ?: return null
        if ((attack until groups).count { side[it]>=floor && width[it]>.11 }<26) return null
        val target=enter-offset
        val first=(attack-1)*HOP
        val tone=1-exp(-2*PI*165/RATE)
        val gain=min(.88,.33*refA/peak)
        val smooth=1-exp(-1.0/(.015*RATE))
        var bass=.0
        var gate=.0
        var dual=0
        val chord=FloatArray(groups*HOP-first)
        // The dry singer remains in both channels. A smooth, mono-compatible
        // image carries the new part. Count only actual two-source energy, using the regular 50 ms thresholds.
        for (k in attack-1 until groups) {
            var a=.0
            var b=.0
            val open=((width[k]-.055)/.12).coerceIn(.0,1.0)
            for (j in k*HOP until (k+1)*HOP) {
                val x=(intro[2*j]-intro[2*j+1])*.5
                bass+=tone*(x-bass)
                gate+=smooth*(open-gate)
                val release=((groups*HOP-j-1)/(RATE*.32)).coerceIn(.0,1.0)
                val rise=((j-first)/(RATE*.065)).coerceIn(.0,1.0)
                val y=(x-bass)*gain*gate*rise*rise*(3-2*rise)*release*release*(3-2*release)
                chord[j-first]=y.toFloat()
                val at=2*(target+j)
                a+=out[at]*out[at]+out[at+1]*out[at+1]
                val l=y*.86
                val r=y*1.12
                b+=l*l+r*r
                out[at]+=l.toFloat()
                out[at+1]+=r.toFloat()
            }
            if (min(a,b)>=max(a,b)*.003981 && a>=refA*refA*.000631*HOP &&
                b>=refB*refB*.000631*HOP) dual+=50
        }
        if (dual<1050) return null
        val beat=((clock.time(phase+1)-clock.time(phase))*RATE).roundToInt()
        ring(out,target+first,chord,beat,min(enter+beat*3/2,layers.lastMs*48-2*HOP))
        return layers.copy(firstMs=(target+first)*1000/RATE,dualMs=layers.dualMs+dual)
    }
}
