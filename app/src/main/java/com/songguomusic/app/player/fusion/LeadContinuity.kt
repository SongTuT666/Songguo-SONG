package com.songguomusic.app.player.fusion

import kotlin.math.*

/** The title may change between words. The singers need not change there.
 * Work on the already warped real vocal stems at 10 ms, with no edits to
 * the source clock. Also used without network lyrics and for local tracks. */
internal object LeadContinuity {
    private fun unit(x: Double) = x.coerceIn(0.0,1.0)

    /**
     * If B opens with instruments, follow the outgoing line through to its
     * release. Conversely a clear incoming pickup may precede the title
     * over an instrumental tail. Require a sustained, unopposed singer.
     */
    fun extend(a: DoubleArray,b: DoubleArray, at: Int, beat: Int): Int {
        val n = min(a.size,b.size)
        val pivot = at/480
        if (pivot !in 1 until n-1) return at
        val steps = max(1,beat/480)
        val edge = min(n/5,max(14,steps))
        val maxDistance = min(n/3,5*steps)
        val hold = (steps*.54).roundToInt().coerceIn(18,34)
        fun active(x: DoubleArray, start: Int, end: Int): Double {
            var sum=0.0
            val first = max(0,start)
            val last = min(n,end)
            for (i in first until last) sum+=x[i]
            return sum/max(1,last-first)
        }
        fun follow(x: DoubleArray,y: DoubleArray,reverse: Boolean): Int? {
            val dir = if (reverse) -1 else 1
            val near = active(x,pivot-hold,pivot+hold)
            if (near<.19 || active(y,pivot-hold,pivot+hold)>.12) return null
            var run = 0.0
            var other = 0.0
            var rest = 0
            for (j in 0..maxDistance) {
                val i = pivot+dir*j
                if (i !in edge until n-edge) break
                run+=x[i]
                other+=y[i]
                if (other>max(2.4,run*.12) || y[i]>.48) break
                rest = if(x[i]<.07) rest+1 else 0
                if (rest>=hold) {
                    if (run>=max(5.5,j*.17) && j>hold+8)
                        return ((i-dir*rest/3)*480).coerceIn(edge*480,(n-edge)*480)
                    return null
                }
            }
            return null
        }
        return follow(a,b,false) ?: follow(b,a,true) ?: at
    }

    /**
     * A protected entry may be just a fraction of a beat. A good grade
     * for an entire phrase can hide the loss of this first syllable.
     * Compare three 50 ms projections of the *same* aligned lead after
     * all gain shaping. A single unreliable measurement cannot veto a mix.
     */
    class FirstWord(private val lead: FloatArray, private val block: Int,
                    private val first: Int, standard: FloatArray) {
        private val baseline=DoubleArray(3) { transfer(standard,it) }
        private fun transfer(pcm: FloatArray, k: Int): Double {
            val pos=(block+k)*4800
            var power=.0
            var dot=.0
            for (i in pos until pos+4800) {
                power+=lead[i]*lead[i]
                dot+=lead[i]*pcm[first*2+i]
            }
            return if (power>.012) dot/power else .0
        }
        fun lostIn(pcm: FloatArray): Boolean {
            if (first !in 0..pcm.size/2-(block+3)*2400) return false
            return baseline.indices.count { k ->
                val printed=baseline[k]
                printed in .50..1.45 && transfer(pcm,k)<min(printed*.70,printed-.19)
            }>=2
        }
    }

    fun firstWord(a: FloatArray, b: FloatArray, first: Int, standard: FloatArray): FirstWord? {
        if (first !in 0 until standard.size/2) return null
        // Compare the actual aligned lead powers. Normalising A by its
        // own fading tail can turn faint leakage into a competing singer.
        val blocks=min(35,min(min(a.size,b.size),standard.size-first*2)/4800)
        if (blocks<8) return null
        fun power(x: FloatArray,k: Int): Double {
            var sum=.0
            for (i in k*4800 until (k+1)*4800) sum+=x[i]*x[i]
            return sum/4800
        }
        val incoming=DoubleArray(blocks) { power(b,it) }
        for (k in 3..blocks-5) {
            val sustain=(k until k+5).sumOf { incoming[it] }/5
            if (sustain<.004*.004 || incoming[k]<sustain*.20 ||
                (k-3 until k).any { incoming[it]>sustain*.12 } ||
                (k until k+5).count { incoming[it]>sustain*.21 }<4) continue
            if ((k until k+3).sumOf { power(a,it) }*4 >
                (k until k+3).sumOf { incoming[it] }) return null
            return FirstWord(b,k,first,standard)
        }
        return null
    }

    /** An exposed first syllable must not be faded in twice. The lead
     * must persist beyond a brief cymbal leak. Both arrays use 10 ms hops. */
    fun exposedPickup(a: DoubleArray, b: DoubleArray, sourceUs: Long): Boolean {
        if (sourceUs !in 0L..150_000L || min(a.size,b.size)<120) return false
        val onset=(0..48).firstOrNull { b[it]>.32 } ?: return false
        if ((max(0,onset-9)..onset+60).any { a[it] !in .0..0.20 }) return false
        return (onset until onset+26).count { b[it]>.28 }>=9 &&
            (onset+26 until onset+70).count { b[it]>.30 }>=15
    }

    /** Find an entrance in a sustained instrumental stretch of A.
     * A dense backing without an actual new voice is not a reply. */
    fun pickup(a: DoubleArray,b: DoubleArray, at: Int,beat: Int): Int? {
        val pivot=at/480
        val period=max(1,beat/480)
        if (pivot<6*period || min(a.size,b.size)<pivot+period) return null
        var clear=0
        var answer=0.0
        var first=-1
        var tail=-1
        for (i in period until pivot) {
            if (a[i]>.38) {
                clear=0; answer=.0; first=-1; tail=-1
                continue
            }
            clear++
            if (b[i]>.30) {
                if (first<0) first=i
                tail=i
                answer+=b[i]
            }
            if (first>=period && clear>4*period && answer>1.65*period &&
                tail-first>=2*period && pivot-first>=3*period) {
                return max(period/2,first-period/4)*480
            }
        }
        return null
    }

    /** A late rest between two competing lines. Keep the outgoing
     * sentence through its last vowel and enter before the new consonant.
     * Called only on the paired 10 ms vocal envelopes. */
    fun exchange(a: DoubleArray,b: DoubleArray,pivot: Int,period: Int): Int? {
        val n = min(a.size,b.size)
        if (period<1 || pivot<6*period || pivot>=n) return null
        var count = 0
        for (i in max(0,pivot-12*period) until pivot) {
            if (a[i]>.35 && b[i]>.35) count++
        }
        if (count<period) return null
        val width = max(3,period/7)
        var best = .51
        var found: Int?=null
        val end = min(n-period-1,pivot+period)
        for (k in max(period,pivot-period*6)..end) {
            if (a[k]>.17 || b[k]>.24) continue
            var rest = .0
            var next = .0
            var release = .0
            for (i in k-width..k+width) rest+=max(a[i],b[i])
            for(i in k until k+period) {
                release+=a[i]
                next+=b[i]
            }
            val value = .48*(1-rest/(2*width+1))+.36*(next-release)/period+
                .18*(1-abs(k-pivot)/(period*6.0))
            if (value>best) { best=value;found=k }
        }
        return found
    }

    /** A short percussive spill in the lead estimate must not steal
     * the whole last phrase. Offer a second edit only if one singer has
     * owned this bar AND can cover a new part of the accompaniment. */
    fun carry(a: DoubleArray, b: DoubleArray, at: Int, beat: Int): Int? {
        val i = at/480
        val n = min(a.size,b.size)
        val period = max(1,beat/480)
        val width = min(4*period,n-i-period)
        if (width<2*period || i<2*period) return null
        fun mean(x: DoubleArray, left: Int, right: Int): Double {
            var sum=.0
            for (k in left until right) sum+=x[k]
            return sum/max(1,right-left)
        }
        val before = mean(a,i-2*period,i)
        val sung = mean(a,i,i+width)
        val other = mean(b,i,i+width)
        if (before<.35 || sung<.40 || other>sung*.53) return null
        var best=Double.NEGATIVE_INFINITY
        var selected=i
        val border = min(n-period,i+width+period/3)
        val half = max(2,min(9,period/5))
        for(k in i+period..border) {
            if (k+half>=n) break
            val rest = 1-mean(a,k-half,k+half)
            val arrival = mean(b,k,min(n,k+period))
            val cadence = 1-abs(k-i-width).toDouble()/width
            val voice = mean(a,i,k)
            val competing = mean(b,i,k)
            val merit = .43*rest+.42*cadence+.27*voice-.38*competing+.14*arrival
            if (merit>best) { best=merit; selected=k }
        }
        return if (selected<=i+period || best<.50) null else selected*480
    }

    /**
     * Estimate an interrupted syllable in the print. For a lead in the
     * original require sustained activity on BOTH sides of the attenuation.
     * Cutting at a natural rest or omitting a complete competing line is
     * different from audibly throwing away the middle of a word.
     * Inputs are powers, one frame per 80 ms.
     */
    fun interruption(source: DoubleArray, printed: DoubleArray, scale: Double, lane: Int): Double {
        val size = min(source.size,printed.size)/8
        if (size<6) return .0
        var maximum = .0
        var window = 0
        var length = 0
        val prev = DoubleArray(6)
        val strength = DoubleArray(6)
        for (k in 0 until size) {
            val index = 8*k+lane
            val power = source[index]*source[index]
            val live = unit((power/(scale+1e-10)-.01)/.075)
            // Compare local transfer, not absolute vocal loudness.
            val transfer = unit((sqrt(printed[index]/(power+1e-10))-.08)/.64)
            prev[window] = transfer
            strength[window] = live
            window = (window+1)%6
            length++
            if(length<6) continue
            var l = .0
            var r = .0
            var x = .0
            var y = .0
            for (q in 0..2) {
                val i = (window+q)%6
                val j = (i+3)%6
                l+=prev[i]*strength[i]; r+=prev[j]*strength[j]
                x+=strength[i]; y+=strength[j]
            }
            val activity = unit((min(x,y)-.55)/1.75)
            val center = min(strength[(window+2)%6],strength[(window+3)%6])
            val sudden = abs(l/(x+1e-6)-r/(y+1e-6))
            val loss = activity*center*unit((sudden-.36)/.58)
            maximum = max(maximum,loss)
        }
        return maximum
    }
}
