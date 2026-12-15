package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/** Synthetic, exactly known contributions. Tests do not need downloaded
 * weights, a music account, or a specific recording to exercise final PCM. */
class EnsembleReviewTest {
    private val rate = 48000
    private val frames = 6*rate
    private fun part(bin: Int) = FloatArray(2*frames) { j ->
        val i = j/2
        (.085*sin(2*PI*bin*i/1024+.26*(j%2))).toFloat()
    }
    private val a by lazy { arrayOf(part(13),part(2),part(25),part(40)) }
    private val b by lazy { arrayOf(part(18),part(5),part(31),part(52)) }
    private val source by lazy { a+b }
    private fun pair(): StemPair {
        fun deck() = StemDeck(StemTrace(0,frames),FloatArray(0),intArrayOf())
        return StemPair(0,frames,frames/2,rate/2,.48,deck(),deck())
    }
    private fun print(vararg channels: Int): FloatArray {
        val scale = sqrt(4.0/channels.size).toFloat()
        val x = FloatArray(2*frames)
        for (k in channels) for (j in x.indices) x[j] += scale*source[k][j]
        return x
    }
    private val dry by lazy { print(0,1,2,3,4,5,6,7) }
    private fun grade(pcm: FloatArray) = checkNotNull(MixJudge.grade(pcm,3_000_000L,null))

    @Test fun fullPhraseOfOneSingerOnTheOtherBackingOutranksTwoCompleteRecords() {
        val judge = EnsembleReview(pair(),a,b,dry)
        val layered = judge.measure(dry,grade(dry))
        val line = print(3,4,5,6)
        val solo = judge.measure(line,grade(line))
        val answer = print(0,1,2,7)
        val reverse = judge.measure(answer,grade(answer))
        for (v in listOf(solo,reverse)) {
            assertTrue(v.summary(),v.sungMs>=5500 && v.bars>=2)
            assertTrue(v.summary(),v.score>layered.score+.12)
            assertTrue(v.summary(),v.clash<layered.clash && v.splitKit<layered.splitKit)
        }
    }

    @Test fun losingTheSecondTrackOrFilteringAwayBothLeadsCannotBuyAScore() {
        val judge = EnsembleReview(pair(),a,b,dry)
        val line = print(3,4,5,6)
        val actual = judge.measure(line,grade(line))
        val one = print(0,1,2,3)
        val twoQuiet = FloatArray(one.size) { one[it]+b[2][it]*.01f }
        val filtered = print(0,1,4,5)
        val momentary = FloatArray(line.size) { if (it<rate/2) line[it] else one[it] }
        for (x in listOf(one,twoQuiet,filtered,momentary)) {
            val v = judge.measure(x,grade(x))
            assertTrue(v.summary(),actual.score>v.score+.10)
            assertTrue(v.summary(),v.sungMs<1000 && v.bars<2)
        }
        assertTrue(judge.measure(filtered,grade(filtered)).missing>.65)
    }

    @Test fun waveformConfirmsQuietUnisonAndDetectsARealMissingSyllable() {
        val tones=Array(8) { v -> part(11+v) }
        // The singer is in quadrature with an instrument on the same note.
        // A mono magnitude spectrum cannot tell them apart.
        for (k in tones[3].indices) {
            tones[3][k]=(.047*cos(2*PI*13*(k/2)/1024+.26*(k%2))).toFloat()
        }
        val judge = WaveProjection(tones.sliceArray(0..3),tones.sliceArray(4..7),3840,75)
        val actual = FloatArray(2*frames) { tones[2][it]+if(it in 38400..99839) .0f else tones[3][it] }
        val found=DoubleArray(75*8)
        val scale=DoubleArray(75*8) { .03 }
        val dry=DoubleArray(75*8)
        for(k in 0 until 75) {
            var power=.0
            for(j in 7680*k until 7680*(k+1))power+=actual[j]*actual[j]
            judge.observe(k,actual,0,power/7680,found,scale,dry)
        }
        assertTrue(found[3]>.00085)
        assertTrue(found[3+8*7]<.000001)
        assertTrue(LeadContinuity.interruption(dry,found,.006,3)>.4)
    }

    /** Match power after rendering. Keep the *same* singer and harmony in
     * all three prints. The long mix has an extra attack 35 ms after
     * every original hat. Its control plays that attack on the offbeat. */
    @Test fun aLongerPairOfCompetingShakersCannotBeatOneKitOrInterlockingOffbeats() {
        fun song(seconds: Int, extraMs: Int): FloatArray {
            val y = FloatArray(2*seconds*rate)
            fun shake(i: Int): Double {
                val t = i % (rate/4)
                return if (t !in 0 until 960) .0
                    else .165*sin(2*PI*t*8743/rate)*exp(-t/330.0)
            }
            for (j in y.indices) {
                val i = j/2
                val bed = .055*sin(2*PI*210*i/rate)+.034*sin(2*PI*630*i/rate)
                y[j] = (bed+shake(i)+if (extraMs>0) shake(i-48*extraMs) else .0).toFloat()
            }
            var power = .0
            for (v in y) power += v*v
            val gain = (.055/sqrt(power/y.size)).toFloat()
            for (j in y.indices) y[j] *= gain
            return y
        }
        val single = grade(song(6,0))
        val support = grade(song(12,125))
        val long = grade(song(12,35))
        assertTrue("collision="+long.treble,long.treble>.50)
        assertTrue(support.treble<.05 && single.treble<.05)
        assertTrue(long.score+.02<min(single.score,support.score))
    }

    @Test fun noCreditForSilenceNaNOrCompressedPeaks() {
        assertNull(MixJudge.grade(FloatArray(2*rate),500_000L,null))
        assertNull(MixJudge.grade(dry.copyOf().apply { this[88000]=Float.NaN },3_000_000L,null))
        assertNull(MixJudge.grade(dry.copyOf().apply { this[11000]=1.02f },3_000_000L,null))
        val clipped = FloatArray(2*frames) { if (it%20<10) 1f else -1f }
        assertTrue(grade(clipped).stress>grade(dry).stress)
    }

    @Test fun anExposedHoleInTheLyricsFailsEvenIfTheRestIsLongAndClean() {
        val good = print(3,4,5,6)
        val gap = good.copyOf().apply { fill(0f,6*rate-5700,6*rate+5700) }
        val judge = EnsembleReview(pair(),a,b,good)
        val old = judge.measure(good,grade(good))
        val broken = judge.measure(gap,grade(gap))
        assertTrue(grade(gap).gap>grade(good).gap+.45)
        assertTrue(broken.score<old.score)
    }

    @Test fun correlatedSoloIncomingStemNeverInvertsAttributionOntoMutedOutgoingStem() {
        // 1. WaveProjection at r = 0.80 (inside trust > 0): must converge to solo B even from hostile A bias.
        val shared = part(14)
        val diffA = part(19)
        val diffB = part(23)
        val corrA80 = FloatArray(2 * frames) { shared[it] * .80f + diffA[it] * .60f }
        val corrB80 = FloatArray(2 * frames) { shared[it] * .80f + diffB[it] * .60f }
        val left80 = arrayOf(corrA80, part(2), part(25), part(40))
        val right80 = arrayOf(corrB80, part(5), part(31), part(52))
        val wp = WaveProjection(left80, right80, 3840, 20)
        val soloB80 = FloatArray(2 * frames) { corrB80[it] + right80[1][it] + right80[2][it] + right80[3][it] }
        val found = DoubleArray(20 * 8) { if (it % 8 == 0) .003 else .0001 }
        val clean = DoubleArray(20 * 8) { .12 }
        val orig = DoubleArray(20 * 8)
        for (k in 0 until 20) {
            var power = 0.0
            for (j in 7680 * k until 7680 * (k + 1)) power += soloB80[j] * soloB80[j]
            wp.observe(k, soloB80, 0, power / 7680, found, clean, orig)
        }
        assertTrue("r=0.80 WaveProjection mutedA=${found[0]} playingB=${found[4]}", found[4] > found[0] * 10.0)

        // 2. EnsembleReview at r = 0.95 (above WaveProjection trust cutoff): spectral QP must not invert 4x onto A.
        val corrA95 = FloatArray(2 * frames) { shared[it] * .95f + diffA[it] * .31f }
        val corrB95 = FloatArray(2 * frames) { shared[it] * .95f + diffB[it] * .31f }
        val left95 = arrayOf(corrA95, part(2), part(25), part(40))
        val right95 = arrayOf(corrB95, part(5), part(31), part(52))
        val soloB95 = FloatArray(2 * frames) { corrB95[it] + right95[1][it] + right95[2][it] + right95[3][it] }
        val judge = EnsembleReview(pair(), left95, right95, dry)
        val review = judge.measure(soloB95, grade(soloB95))
        assertTrue("r=0.95 soloB splitKit=${review.splitKit}", review.splitKit < .10)
        assertEquals("r=0.95 soloB must not fabricate jointMs", 0, review.jointMs)
    }

    @Test fun singleSidedVocalInterruptionIsNotHalvedBySilentPartner() {
        // Chop Singer A in the middle while Singer B is absent.
        val soloA = print(0, 1, 2, 3)
        val chopped = soloA.copyOf()
        val cutStart = 2 * rate * 2
        val cutEnd = 2 * (rate * 2 + 12_000) // 250 ms drop of A's vocal
        for (j in cutStart until cutEnd) chopped[j] -= a[3][j]
        val judge = EnsembleReview(pair(), a, b, soloA)
        val intact = judge.measure(soloA, grade(soloA))
        val broken = judge.measure(chopped, grade(chopped))
        assertTrue("broken=${broken.interrupted} intact=${intact.interrupted}",
            broken.interrupted > intact.interrupted + .35)
    }
}
