package com.songguomusic.app.player.fusion

import com.songguomusic.app.player.Fft
import kotlin.math.*
import com.songguomusic.app.player.fusion.PartScore.Companion.ease

/** Compare what survived the limiter and any protection, not fader positions.
 * Fit a nonnegative combination of eight spectra at identical musical times.
 * This tolerates phase shifts in the standard print's filters. Attribution is
 * an estimate, with an absolute floor for quiet/leaking or correlated stems. */
internal class EnsembleReview(
    private val p: StemPair, a: Array<FloatArray>, b: Array<FloatArray>,
    private val reference: FloatArray,
    private val harmony: LaneHarmony? = null,
    private val pulse: MixPulse? = null,
) {
    private companion object {
        const val HOP = 3840 // 80 ms
        const val N = 1024
        const val BINS = 144
        // Cover the entire 80 ms hop across four overlapping sub-windows instead
        // of leaving 58.7 ms unobserved around one centered 21.3 ms window.
        val SUB_STARTS = intArrayOf(0, 938, 1877, 2816)
        private val window = FloatArray(N) { (.5-.5*cos(2*PI*it/N)).toFloat() }
        private fun unit(x: Double) = x.coerceIn(0.0,1.0)
        private fun db(x: Double) = 10*log10(x+1e-11)
    }
    private val frames = p.count/HOP
    private val coherent = WaveProjection(a,b,HOP,frames)
    private val real = FloatArray(N)
    private val imag = FloatArray(N)
    private val acc = FloatArray(BINS)
    private val bins = FloatArray(BINS)
    private val templates = FloatArray(frames*8*BINS)
    private val gram = FloatArray(frames*64)
    private val clean = DoubleArray(frames*8)
    private val level = DoubleArray(frames)
    private val light = DoubleArray(frames)
    private val sub = DoubleArray(frames)
    private var typical = 0.0

    private fun spectrum(x: FloatArray, hopStart: Int, output: FloatArray, first: Int) {
        // Mid and side in quadrature. Retain out-of-phase left/right energy
        // while averaging spectral power across the whole 80 ms hop.
        acc.fill(0f)
        for (sub in SUB_STARTS) {
            var j = (hopStart + sub) * 2
            for (k in 0 until N) {
                real[k] = x[j]*window[k]
                imag[k] = x[j+1]*window[k]
                j+=2
            }
            Fft.fft(real,imag)
            fun power(i: Int) = real[i]*real[i]+imag[i]*imag[i]
            var sum = 0f
            for (i in 1..384) {
                sum += power(i)+power(N-i)
                if (i<=96 || i%6==0) {
                    val k = if (i<=96) i-1 else 95+(i-96)/6
                    acc[k] += sum
                    sum = 0f
                }
            }
        }
        val norm = 1f / (N * .8660254f)
        val invSubs = 1f / SUB_STARTS.size
        for (k in 0 until BINS) {
            output[first+k] = sqrt(acc[k] * invSubs) * norm
        }
    }

    private fun power(x: FloatArray, k: Int): Double {
        var sum = 0.0
        var i = 2*(p.first+k*HOP)
        val stop = i+2*HOP
        while (i<stop) {
            sum += x[i]*x[i]+x[i+1]*x[i+1]
            i+=6
        }
        return sum*(1.5/HOP)
    }

    private fun dot(u: FloatArray, i: Int, v: FloatArray, j: Int, size: Int = BINS): Float {
        var s = 0f
        for (q in 0 until size) s += u[i+q]*v[j+q]
        return s
    }

    init {
        for (k in 0 until frames) {
            if (k%8==0) ensureFusionActive()
            val hopStart = k*HOP
            for (v in 0..7) {
                val pos = (8*k+v)*BINS
                spectrum(if (v<4) a[v] else b[v-4],hopStart,templates,pos)
                val rms = sqrt(dot(templates,pos,templates,pos)+1e-10f)
                clean[k*8+v] = rms.toDouble()
                for (i in pos until pos+BINS) templates[i] /= rms
                for (u in 0..v) {
                    val f = dot(templates,pos,templates,(8*k+u)*BINS)
                    gram[64*k+u*8+v] = f
                    gram[64*k+v*8+u] = f
                }
            }
            level[k] = power(reference,k)
            typical += level[k]
            spectrum(reference,p.first+hopStart,bins,0)
            light[k] = dot(bins,72,bins,72,BINS-72).toDouble()
            sub[k] = dot(bins,0,bins,0,4).toDouble()
        }
        typical = max(.000001,typical/max(1,frames))
    }

    class Evidence(val score: Double, val jointMs: Int, val arrangedMs: Int, val sungMs: Int,
                   val share: Double, val clash: Double, val splitKit: Double, val missing: Double,
                   val drift: Double, val bars: Int, val first: Int, val last: Int,
                   val continuousMs: Int, val interrupted: Double) {
        fun summary(): String {
            fun q(x: Double) = (x*1000).roundToInt()
            return "q"+q(score)+"-x"+arrangedMs+"-v"+sungMs+"-j"+jointMs+
                "-r"+q(share)+"-k"+q(splitKit)+"-c"+q(clash)+"-m"+q(missing)+"-t"+q(drift)+"-b"+bars+
                "-h"+continuousMs+"-u"+q(interrupted)
        }
    }

    /** Use nearby windows for the attribution test. A hi-hat in the gap
     * between two syllables should still count under the same held phrase. */
    fun measure(pcm: FloatArray, grade: RenderGrade): Evidence {
        var damp = 0.0
        var holes = 0.0
        var levelError = 0.0
        var colorStep = 0.0
        var lastColor = 0.0
        var lastError = 0.0
        val found = DoubleArray(frames*8)
        val sourceLevels = DoubleArray(frames*8)
        val dot = FloatArray(8)
        val delivered = DoubleArray(frames)
        for (k in 0 until frames) {
            if (k%16==0) ensureFusionActive()
            spectrum(pcm,p.first+k*HOP,bins,0)
            val pos = k*8
            val e = power(pcm,k)
            delivered[k] = e
            val floor = typical*.002
            val error = db(e+floor)-db(level[k]+floor)
            val h = dot(bins,72,bins,72,BINS-72).toDouble()
            val low = dot(bins,0,bins,0,4).toDouble()
            val color = db(h+floor*.06)-db(light[k]+floor*.06)-error
            val bass = db(low+floor)-db(sub[k]+floor)-error
            holes += ease((-error-3.0)/6.0)
            levelError += ease((abs(error)-1.5)/6.0)
            damp += .6*ease((-color-5.0)/12)+.4*ease((-bass-6.0)/11)
            if (k>0) colorStep += .6*ease((abs(color-lastColor)-5.0)/11)+
                .4*ease((abs(error-lastError)-3.0)/6)
            lastError = error
            lastColor = color
            for (v in 0..7) dot[v] = dot(templates,(pos+v)*BINS,bins,0)
            // Symmetric Jacobi initialization + converged projected coordinate
            // descent on the strictly convex ridge QP prevents order-dependent
            // attribution inversion on correlated A/B stems.
            for (v in 0..7) {
                val row = 64*k+v*8
                var rowSum = 0.035
                for (j in 0..7) {
                    val g = gram[row+j].toDouble()
                    if (g > 0.0) rowSum += g
                }
                found[pos+v] = (dot[v].toDouble()/rowSum).coerceIn(0.0,clean[pos+v]*1.52)
            }
            for (iter in 0 until 48) {
                var maxDelta = 0.0
                for (v in 0..7) {
                    val row = 64*k+v*8
                    var r = dot[v].toDouble()
                    for (j in 0..7) if (j!=v) r -= gram[row+j]*found[pos+j]
                    val next = (r/1.035).coerceIn(0.0,clean[pos+v]*1.52)
                    val delta = abs(next - found[pos+v])
                    if (delta > maxDelta) maxDelta = delta
                    found[pos+v] = next
                }
                if (maxDelta < 1e-5) break
            }
            for (j in pos..pos+7) found[j] *= found[j]
            coherent.observe(k,pcm,p.first,e,found,clean,sourceLevels)
        }
        val span = max(2,(p.beat*.5/HOP).roundToInt())
        val lanes = DoubleArray(8)
        val source = DoubleArray(8)
        var share = 0.0
        var clash = 0.0
        var kits = 0.0
        var competing = 0.0
        var loss = 0.0
        var basis = 0.0
        var shared = 0
        var arranged = 0
        var sing = 0
        var lastPart = -2*span
        var streak = 0
        var longest = 0
        var first = -1
        var last = -1
        var bars = 0
        var bar = -1
        var strength = 0.0
        for (at in 0 until frames step span) {
            val until = min(frames,at+span)
            val width = until-at
            lanes.fill(0.0)
            source.fill(0.0)
            var actual = 0.0
            var ref = 0.0
            for (k in at until until) {
                actual += delivered[k]
                ref += level[k]
                for (v in 0..7) {
                    lanes[v] += found[k*8+v]
                    source[v] += sourceLevels[k*8+v]*sourceLevels[k*8+v]
                }
            }
            val sample = (at+until)*HOP/2
            val scale = max(max(actual,ref*.74),typical*width*.12)
            val f = scale*.0016
            fun presence(v: Int) = ease((lanes[v]/scale-.003)/.064)
            fun mix(u: Double,v: Double) = 2*min(u,v)/(u+v+f)
            fun fraction(u: Double,v: Double) = u/(u+v+f)
            val a = lanes[0]+lanes[1]+lanes[2]+lanes[3]
            val b = lanes[4]+lanes[5]+lanes[6]+lanes[7]
            val left = if (sample<p.pivot) 3 else 7
            val support = ease(((a+b)/scale-.08)/.42)
            val both = ease((min(a,b)/scale-.004)/.07)*support
            val wordA = presence(3)*ease((source[3]/scale-.015)/.075)
            val wordB = presence(7)*ease((source[7]/scale-.015)/.075)
            val line = mix(lanes[3],lanes[7])*max(wordA,wordB)
            val kit = mix(lanes[0],lanes[4])*max(presence(0),presence(4))
            val bass = mix(lanes[1],lanes[5])*max(presence(1),presence(5))
            val bed = mix(lanes[2],lanes[6])*max(presence(2),presence(6))
            val suit = (.75+.42*p.harmony).coerceIn(.30,1.0)
            fun band(v: Int, other: Int): Double {
                val drum = presence(v)*fraction(lanes[v],lanes[other])
                val notes = presence(v+2)*fraction(lanes[v+2],lanes[other+2])
                val low = presence(v+1)*fraction(lanes[v+1],lanes[other+1])
                return max(drum,max(notes,low)*suit)*.70+.30*(drum+notes*suit+low)/3
            }
            val baseA = band(4,0)
            val baseB = band(0,4)
            val vocal = max(wordA*baseA,wordB*baseB)*(1-line)
            if (harmony!=null) {
                val clashA = ease(-harmony.lineA(sample)/.28)*wordA*baseA*presence(6)
                val clashB = ease(-harmony.lineB(sample)/.28)*wordB*baseB*presence(2)
                val melodies = bed*(if (harmony.instrumental) .65 else .12)*
                    (1-ease((harmony.melody(sample)-.02)/.35))
                competing += width*both*max(melodies,max(clashA,clashB))
            }
            val motif = max(presence(2)*band(4,0),presence(6)*band(0,4))*(1-.75*bed)
            val distinct = max(vocal,.72*motif)
            val conflict = .58*kit+.25*bass+.17*bed*(1.25-.65*suit)
            val value = both*distinct*(1-.65*conflict)*(1-.58*line)
            val contiguous = at-lastPart<=span
            val barNumber = if (pulse != null) floor(pulse.phase(sample) / 4.0).toInt()
                else sample/(p.beat*4)
            if (barNumber!=bar) {
                if (strength>.85) bars++
                bar=barNumber
                strength=0.0
            }
            if (both>.18) shared += width
            if (value>.19) {
                arranged += width
                if (vocal>.20) sing += width
                if (first<0) first=at*80
                last=until*80
                streak = if(contiguous) streak+width else width
                longest = max(longest,streak)
                lastPart=at
                strength+=value
            }
            share += width*value*(if (contiguous) 1.0 else .80)
            clash += width*line
            kits += width*conflict
            // Require a real lead where the recording has one. An answering
            // singer can take its place; dropping both does not earn clarity.
            val vocalRef = source[left]
            val need = ease((vocalRef/scale-.012)/.13)
            val shortage = 1-ease((max(lanes[3],lanes[7])/(vocalRef+f)-.035)/.29)
            loss += need*shortage*width
            basis += need*width
        }
        if (strength>.85) bars++
        val cells = max(1,frames)
        share /= cells
        clash /= cells
        kits /= cells
        loss /= max(basis,.20*cells)
        val drift = (holes*.5+levelError*.2+damp*.15+colorStep*.15)/cells
        val safety = 1-.40*grade.gap-.24*grade.jump-.20*grade.flams-grade.stress-.10*grade.treble
        // A couple of coincident transients cannot substitute for a
        // sustained musical contribution. Saturate after two active bars,
        // without giving extra credit to a longer file or quiet doubles.
        val phrase = unit(bars/2.0)*ease(share/.16)
        val cut = max(LeadContinuity.interruption(sourceLevels,found,typical,3),
            LeadContinuity.interruption(sourceLevels,found,typical,7))
        val cohesion = unit(longest.toDouble()/max(2,span*7))
        val exposed = unit((.21-shared.toDouble()/cells)/.21)
        val rank = .65*safety+.25*share+.05*unit(arranged.toDouble()/cells)+.033*phrase+
            .06*unit(sing.toDouble()/cells)-.18*kits-.24*clash-.21*loss-.23*drift-.065*exposed-
            .14*competing/cells-.070*cut+.017*cohesion
        return Evidence(rank,shared*80,arranged*80,sing*80,share,clash,kits,loss,drift,bars,first,last,
            longest*80,cut)
    }
}
