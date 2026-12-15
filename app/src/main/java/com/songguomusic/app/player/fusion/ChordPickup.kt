package com.songguomusic.app.player.fusion

import com.songguomusic.app.player.Fft
import kotlin.math.*

/**
 * A sung introduction can have a wide pitched figure behind the lead.
 * Place two bars of just that figure under the previous line. Use the
 * outgoing part of the existing velocity curve, without changing pitch,
 * moving either singer or replaying the attack of the full band.
 */
internal object ChordPickup {
    private const val RATE=48000
    private const val BLOCK=2400
    private const val N=2048
    private val win=FloatArray(N) { sin(PI*it/N).toFloat() }
    private fun ease(x: Double) = x.coerceIn(.0,1.0).let { it*it*(3-2*it) }
    private val band=FloatArray(N/2) {
        val hz=it*RATE.toDouble()/N
        (ease((hz-115)/90)*ease((5100-hz)/1850)).toFloat()
    }

    /** Packed mid and side STFT. Remove centre-dominated bins even from
     * the difference signal. Reverb can carry the singer into both sides.
     * The square-root window pair sums to one over each hop. */
    internal fun extract(pcm: FloatArray): FloatArray {
        val dst=FloatArray(pcm.size/2)
        val re=FloatArray(N)
        val im=FloatArray(N)
        var at=0
        while (at+N<=dst.size) {
            if (at%16384==0) ensureFusionActive()
            for (i in 0 until N) {
                val x=pcm[(at+i)*2]
                val y=pcm[(at+i)*2+1]
                re[i]=(x+y)*.5f*win[i]
                im[i]=(x-y)*.5f*win[i]
            }
            Fft.fft(re,im)
            for (k in 1 until N/2) {
                val mr=(re[k]+re[N-k])*.5f
                val mi=(im[k]-im[N-k])*.5f
                val sr=(im[k]+im[N-k])*.5f
                val si=(re[N-k]-re[k])*.5f
                val side=sr*sr+si*si
                val width=side/(mr*mr+mi*mi+side+1e-10f)
                val gain=band[k]*ease((width-.02)/.24).toFloat()
                // Conjugate, then use the same forward transform.
                re[k]=sr*gain
                re[N-k]=re[k]
                im[k]=-si*gain
                im[N-k]=-im[k]
            }
            re[0]=0f
            im[0]=0f
            re[N/2]=0f
            im[N/2]=0f
            Fft.fft(re,im)
            for (i in 0 until N) dst[at+i]+=re[i]*win[i]/N
            at+=N/2
        }
        return dst
    }

    /**
     * A borrowed chord can cover a quiet first consonant even if the
     * singer's clock is correct. Only restore a sustained centre entrance
     * after a rest. Measure it against the actual warped deck, not the
     * timestamp of the lyric or an independently stretched stem.
     */
    fun retainAttack(out: FloatArray, inc: FloatArray, enter: Int, leave: Int,
                     expected: Double, beat: Double, ref: Double): Boolean {
        if (enter<0 || leave !in enter until out.size/2 || expected !in .18..1.5 ||
            beat !in .2..1.25 || !ref.isFinite() || ref<.001) return false
        val limit=min(leave-enter,inc.size/2)-RATE/16
        val hop=RATE/100
        val first=max(10,((expected-.36)*100).toInt())
        val last=min(limit/hop-46,((expected+.62)*100).toInt())
        if (last<first) return false
        val energy=DoubleArray(last+18)
        val width=DoubleArray(energy.size)
        val mixed=DoubleArray(energy.size)
        for (k in 0..energy.lastIndex) {
            if (k%32==0) ensureFusionActive()
            for (j in k*hop until (k+1)*hop) {
                val m=(inc[j*2]+inc[j*2+1])*.5
                val s=(inc[j*2]-inc[j*2+1])*.5
                val i=(enter+j)*2
                energy[k]+=m*m
                width[k]+=s*s
                mixed[k]+=m*(out[i]+out[i+1])*.5
            }
        }
        // Do not mistake a faint inhale, room noise or a tick for a note.
        val floor=ref*ref*.12*.12*hop
        val onset=(first..last).firstOrNull { k ->
            energy[k]>=floor && (k-10 until k).count { energy[it]<floor*.45 }>=7 &&
                (k until k+14).count { energy[it]>=floor*.85 && width[it]<.42*energy[it] }>=10
        } ?: return false
        val ratios=DoubleArray(3) { block ->
            val at=onset+block*6
            var sum=.0
            var dot=.0
            for (k in at until at+6) { sum+=energy[k]; dot+=mixed[k] }
            if (!sum.isFinite() || sum<floor*1.5) return false
            dot/sum
        }
        ratios.sort()
        val present=ratios[1]
        if (!present.isFinite() || present !in -.28.. .73) return false
        val amount=min(.70,(.78-present)/(1-present))
        val start=(onset-10)*hop
        val peak=onset*hop
        val end=min(limit,peak+((beat*2.35).coerceIn(1.1,1.85)*RATE).roundToInt())
        // Use the same delta on L/R, leaving the backing's stereo field
        // intact. Follow the original ramp back to the exact dry samples.
        val release=(end-peak)*.64
        for (j in start until end) {
            if (j%16384==0) ensureFusionActive()
            val i=2*(j+enter)
            val mix=amount*ease((j-start)/(10.0*hop))*ease((end-1-j)/release)
            val delta=((inc[j*2]+inc[j*2+1]-out[i]-out[i+1])*(.5*mix)).toFloat()
            out[i]+=delta
            out[i+1]+=delta
        }
        return true
    }

    fun add(out: FloatArray, head: FloatArray, enter: Int, clock: PhraseMix.Clock, meter: Int,
            sourceStart: Double, refA: Double, refB: Double, layers: FusionLayers): FusionLayers? {
        if (meter !in 3..4 || enter !in 1 until out.size/2 || sourceStart !in 0.0..0.10 ||
            !refA.isFinite() || !refB.isFinite() || min(refA,refB)<.001) return null
        val phase=clock.beats(enter.toDouble()/RATE)
        val start=phase-2*meter
        if (start<.5) return null
        val offset=(clock.time(start)*RATE).roundToInt()
        val frames=enter-offset
        val beat=60/clock.b
        val origin=(sourceStart*RATE).roundToInt()
        if (frames !in 2*RATE..8*RATE || origin+(2*meter*beat*RATE).roundToInt()+4096>head.size/2) return null
        // Ask WSOLA for original B frames at the beat of the earlier A
        // bar. A constant time offset would drift on a continuous ramp.
        val warped=BeatWarp.stretch(head,origin,frames,.0,displacement={ k ->
            (clock.beats((offset+k)/RATE)-start)*beat*RATE-k
        })
        val chord=extract(warped)
        val levels=DoubleArray(frames/BLOCK) { k ->
            var energy=.0
            for (i in k*BLOCK until (k+1)*BLOCK) energy+=chord[i]*chord[i]
            sqrt(energy/BLOCK)
        }
        val peak=levels.maxOrNull() ?: return null
        if (!peak.isFinite() || peak<refB*.12) return null
        val floor=max(refB*.048,peak*.145)
        // Look for a sustained instrumental entrance after the dry lead.
        // An isolated consonant, a cymbal or a constant wide wash is not one.
        val i0=(8..levels.size-32).firstOrNull { k ->
            levels[k]>=floor && (k-6 until k).count { levels[it]<floor*.84 }>=4 &&
                (k until k+10).count { levels[it]>=floor*.82 }>=8
        } ?: return null
        if ((i0 until levels.size).count { levels[it]>=floor }<26 ||
            (0 until i0).count { levels[it]>=floor }*4>i0) return null
        val first=(i0-1)*BLOCK
        val gain=min(2.2,.57*refA/peak)
        val end=levels.size*BLOCK
        val guide=FloatArray(end-first)
        var dual=0
        for (k in i0-1 until levels.size) {
            var a=.0
            var b=.0
            for (j in k*BLOCK until (k+1)*BLOCK) {
                val y=chord[j]*gain*ease((j-first)/(.075*RATE))*ease((end-1-j)/(.28*RATE))
                val at=2*(offset+j)
                a+=out[at]*out[at]+out[at+1]*out[at+1]
                val l=.86*y
                val r=1.12*y
                b+=l*l+r*r
                guide[j-first]=y.toFloat()
            }
            if (min(a,b)>=max(a,b)*.003981 && a>=refA*refA*.000631*BLOCK &&
                b>=refB*refB*.000631*BLOCK) dual+=50
        }
        if (dual<1050) return null
        // A rejected chord must never leak into a valid natural overlap.
        for (i in guide.indices) {
            val at=2*(offset+first+i)
            out[at]+=(.86*guide[i]).toFloat()
            out[at+1]+=(1.12*guide[i]).toFloat()
        }
        val period=((clock.time(phase+1)-clock.time(phase))*RATE).roundToInt()
        AnswerPickup.ring(out,offset+first,guide,period,min(enter+period*3,layers.lastMs*48-2*BLOCK),
            sustain=true)
        return layers.copy(firstMs=(offset+first)*1000/RATE,dualMs=layers.dualMs+dual)
    }
}
