package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Some openings repeat an instrumental figure, adding a shaker or a rim
 * on the reply. Play that subdivision under the call, leaving its bass,
 * pitched body, lead and main attack intact. Use the actual tempo ramp.
 */
internal object PatternPickup {
    private const val CELLS=12
    private const val GUARD=4 // Do not borrow the last third of a beat before a possible vocal entrance.

    /** Carry the pitch across the percussion handoff and release it before
     * the unmodified recording returns. Both arguments are in local beats. */
    fun bodySupport(phase: Double, remaining: Double) =
        .53*PartScore.ease(phase/1.65+.64)*PartScore.ease(remaining/1.9)

    fun detect(score: PartScore): Int {
        if (!score.sparse || score.ambient || score.harmonic<.42) return 0
        val clock=score.pulse
        val b=score.b.pcm
        for (beats in intArrayOf(8,6,4,3)) {
            if (clock.phase(0)>-beats+.04 || clock.phase(score.n-1)<beats-.06) continue
            if (repeats(b[0],b[2],b[3],beats,clock::frame)) return beats
        }
        return 0
    }

    // Compare the motion of the accompaniment in beat time. An empty
    // introduction, two steady pads or an already established kit do not
    // establish a repeat. Require a real new high-frequency pulse as well.
    internal fun repeats(kit: FloatArray, bed: FloatArray, vocal: FloatArray,
                         beats: Int, frame: (Double)->Int): Boolean {
        val count=beats*CELLS
        val levels=Array(2){DoubleArray(count)}
        val drums=DoubleArray(2)
        val backing=DoubleArray(2)
        var peak=.0
        var high=.0
        val attacks=DoubleArray(count-GUARD)
        for (lane in 0..1) {
            ensureFusionActive()
            for (i in 0 until count) {
                val at=(lane-1)*beats+i.toDouble()/CELLS
                val lo=frame(at)
                val hi=frame(at+1.0/CELLS)
                if (hi<=lo+2) return false
                var e=.0
                var h=.0
                var air=.0
                var v=.0
                for (j in 2*lo+2 until 2*hi step 8) {
                    for (p in j..j+1) {
                        val x=bed[p]
                        val y=kit[p]
                        e+=x*x
                        h+=y*y
                        val z=x+y-bed[p-2]-kit[p-2]
                        air+=z*z
                        v+=vocal[p]*vocal[p]
                    }
                }
                val scale=2.0/(hi-lo)
                levels[lane][i]=sqrt(scale*e)
                drums[lane]+=scale*h
                backing[lane]+=scale*e
                if (lane==0 || i<attacks.size) peak=max(peak,scale*v)
                if (lane==1 && i<attacks.size) {
                    high=max(high,scale*air)
                    attacks[i]=scale*air
                }
            }
        }
        val norm=backing.sum()
        if (norm<.000025*count || min(backing[0],backing[1])<.18*norm) return false
        val typical=norm/(2*count)
        if (drums[0]>=norm*.04 || drums[1]<=norm*.045 || peak>.022*typical ||
            high<.016*typical || attacks.count { it>.005*typical }<beats) return false
        val a=levels[0]
        val b=levels[1]
        val x=a.average()
        val y=b.average()
        var p=.0
        var q=.0
        var cross=.0
        for (i in a.indices) {
            p+=(a[i]-x)*(a[i]-x)
            q+=(b[i]-y)*(b[i]-y)
            cross+=(a[i]-x)*(b[i]-y)
        }
        return min(p,q)>.008*norm && cross>.79*sqrt(p*q)
    }

    // Two stored-energy values per channel and section (Butterworth).
    private class HighPass(hz: Double) {
        private val k=tan(PI*hz/48000.0)
        private val a=1/(1+sqrt(2.0)*k+k*k)
        private val b=2*(k*k-1)*a
        private val c=(1-sqrt(2.0)*k+k*k)*a
        private var s=.0
        private var t=.0
        fun apply(x: Double): Double {
            val y=a*x+s
            s=t-2*a*x-b*y
            t=a*x-c*y
            return y
        }
    }

    private class Shell {
        val first=HighPass(350.0)
        val second=HighPass(350.0)
        val rim=HighPass(930.0)
        val click=HighPass(930.0)
        val air=HighPass(4300.0)
    }

    // Give the common attack to the first figure. Keep the brushed
    // texture around it without quantizing any recorded onset.
    internal fun shadow(begin: Int, end: Int, beat: Int, events: List<KitExchange.Event>): FloatArray {
        val hop=KitExchange.HOP
        val v=FloatArray(end/hop+2){1f}
        val guard=(beat*.097/hop).roundToInt().coerceIn(6,13)
        for (e in events) {
            if (e.tick*hop !in begin until end || e.band!=2 || e.power<.22) continue
            for (i in max(0,e.tick-guard-4)..min(v.lastIndex,e.tick+guard+4)) {
                val weight=PartScore.ease((guard+4-abs(i-e.tick))/5.0)
                v[i]=min(v[i],(1-.72*weight).toFloat())
            }
        }
        return v
    }

    fun audio(score: PartScore, beats: Int): FloatArray {
        val n=score.pivot
        val clock=score.pulse
        val begin=clock.frame(-beats.toDouble())
        val end=clock.frame(-GUARD.toDouble()/CELLS).coerceIn(begin,n)
        val kit=score.b.pcm[0]
        val bed=score.b.pcm[2]
        val dest=FloatArray(2*end)
        val filtering=Array(2){Shell()}
        val step=KitExchange.HOP
        var lookup=clock.frame(clock.phase(begin)+beats)
        val shade=shadow(begin,n,score.beat,score.right.events)
        val rim=DoubleArray(step*2)
        var energy=.0
        for (k in begin until end step step) {
            if ((k-begin)%9600==0) ensureFusionActive()
            val stop=min(k+step,end)
            val target=clock.frame(clock.phase(stop)+beats)
            val ratio=(target-lookup).toDouble()/(stop-k)
            var mid=.0
            var air=.0
            for (i in k until stop) {
                val u=lookup+(i-k)*ratio
                val j=min(u.toInt(),score.n-2)
                val w=(u-j).coerceAtMost(1.0)
                for (ch in 0..1) {
                    val h=filtering[ch]
                    val z=j*2+ch
                    val drum=kit[z]+w*(kit[z+2]-kit[z])
                    val extra=bed[z]+w*(bed[z+2]-bed[z])
                    val y=h.rim.apply(h.click.apply(extra))
                    val hi=h.air.apply(y)
                    mid+=y*y
                    air+=hi*hi
                    rim[(i-k)*2+ch]=y
                    dest[i*2+ch]=h.first.apply(h.second.apply(drum)).toFloat()
                }
            }
            val scale=1.0/(2*(stop-k))
            val top=((sqrt(air*scale)+.0002)/(.44*sqrt(mid*scale)+.004)).coerceIn(.02,1.0)
            val to=max(top,energy*.72)
            for (i in k until stop) {
                val ix=i/step
                val duck=shade[ix]+(shade[ix+1]-shade[ix])*(i%step)/step
                val mask=energy+(to-energy)*(i-k)/(stop-k)
                val fade=PartScore.ease((i-begin)/(score.beat*2.15))*
                    PartScore.ease((end-i)/(score.beat*.35))
                val gain=fade*duck*1.05*(0.6+.4*PartScore.ease(((n-i)/score.beat.toDouble()-1.6)/1.9))
                for (ch in 0..1) {
                    val pos=2*i+ch
                    dest[pos]=((dest[pos]+rim[(i-k)*2+ch]*mask*0.85)*gain).toFloat()
                }
            }
            energy=to
            lookup=target
        }
        return dest
    }
}
