package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Consider the nearest bar and nearby integral-beat pickups. A short
 * instrumental introduction may fit a half-bar but not a whole bar. */
internal object LineHandover {
    /**
     * Timed word lengths sometimes include the reverb. Move at most a
     * few beats into that tail, and only when the centre has already
     * dropped for an entire run. Keep a late consonant or a new attack.
     */
    fun release(end: Double, beat: Double, voice: (Double) -> Double, level: (Double) -> Double): Double {
        if (!end.isFinite() || !beat.isFinite() || beat<=.0) return end
        val step=(beat/6).coerceIn(.06,.115)
        val n=floor(min(1.95,beat*3.25)/step).toInt()
        val quiet=max(.38,beat*.9)
        var start=end
        for (i in 0..n) {
            val t=end-i*step
            if (voice(t)>.32) break
            start=t
        }
        if (end-start<quiet || start<.25) return end
        val before=(1..5).maxOf { voice(start-it*step) }
        val body=(1..5).maxOf { level(start-it*step) }
        if (before<.52 || body<.24 || level(end)>.65*body) return end
        return start+.08
    }

    // The rendered pickup starts no earlier than 35 ms into B and
    // requires 300 ms of real material before the first consonant.
    // Count that lead-in once, including for songs sung on the first beat.
    fun canLead(onset: Double, missedBeats: Double, remainingSeconds: Double) =
        onset in .335..2.15 && missedBeats>=3 && remainingSeconds in -7.5..10.5

    // Some tracks start singing inside the normal pre-roll. A smaller
    // envelope may only use actual quiet tape in front of that consonant.
    // Check the measured attack independently of the supplied timestamp.
    fun shortPickup(first: Double, missedBeats: Double, remaining: Double,
                    release: Double, level: (Int) -> Double): Boolean {
        if (!first.isFinite() || first<.215 || first>=.335 || !missedBeats.isFinite() || missedBeats<6 ||
            remaining !in -2.0..10.5 || release !in 1.25..9.0) return false
        val early=(0 until 14).maxOf(level)
        val body=(21 until 62).count { level(it)>.10 }
        return early<.075 && body>=12
    }

    /** When the outgoing record ends on a held syllable, the nearest
     * beat can put the first consonant of the reply *inside* the vowel.
     * A small delay is possible only after the final rhythmic attack.
     * Do not bend a continuing pulse or move the two stems apart. */
    fun afterHold(onset: Double, beat: Double, left: Double, untilSilence: Double,
                  attack: (Double) -> Double): Double {
        if (beat !in .35..1.0 || onset !in .335..min(.70,.90*beat) ||
            untilSilence !in -.08..min(.40,beat*.60) || left !in .0..(.44*beat)) return .0
        val delay=left+.055
        if (delay>.49*beat || (0..5).any { attack(it*delay/5)>.46 }) return .0
        return delay
    }

    /** With no backing under the last a cappella syllable, a test for
     * simultaneous instrumental energy necessarily fails. Verify the two
     * edges of the reply itself, including the recorded pause. */
    fun dryReply(delay: Double, missedBeats: Double, before: Double, after: Double,
                 supply: Double, empty: Double, clash: Double) =
        delay>.0 && missedBeats>=4 && before>=.12 && after<.07 &&
            supply>=.25 && empty<=.12 && clash<=.05

    // A timed line can end before an unmarked held note. Require
    // sustained decay on the recording itself before exposing a new lead.
    fun fadingBar(beat: Double, power: (Double)->Double): Boolean {
        if (beat !in .35..1.0) return false
        fun avg(offset: Int)=(offset until offset+8).sumOf { power(it*beat/4) }/8
        val body=avg(-10)
        val shoulder=avg(1)
        val tail=avg(9)
        return body>.30 && shoulder in .09..body*.82 && tail<shoulder*.78
    }

    /** No reliable line near the cut. Only a live, fading instrumental
     * bed with a clear lead lane may stand in for the end of a sentence. */
    fun instrumentalEnd(beat: Double, room: Double, voice: (Double)->Double, bed: (Double)->Double): Boolean {
        if (beat !in .35..1.0 || room !in 1.85..9.0) return false
        val n=minOf(20,(room*4/beat).toInt())
        if (n<9 || (-8 until n).any { voice(it*beat/4) !in .0..0.16 }) return false
        val start=(-3..2).sumOf { bed(it*beat/4) }/6
        val release=(n-6 until n).sumOf { bed(it*beat/4) }/6
        return start>=.14 && release in .0..start*.60 &&
            (0..5).count { bed(it*beat/4)>=.09 }>=5
    }

    fun longIntro(wait: Double, beat: Double) = wait>max(4.0,beat*8)

    fun answers(afterRelease: Double, beatA: Double, beforeEntry: Double, beatB: Double): Boolean {
        if (beatA<=0 || beatB<=0) return false
        val left=afterRelease/beatA
        val right=beforeEntry/beatB
        return left in -.6..1.4 && right in -.45..1.6 && left+right in -.3..2.25
    }

    fun ticks(target: Double, meter: Int): IntArray {
        if (meter !in 3..4 || !target.isFinite() || target<=.0) return intArrayOf(0)
        val t=target.coerceIn(.0,8.0*meter)
        val bar=ceil(t/meter).toInt()*meter
        val next=ceil(t).toInt()
        return intArrayOf(bar, next, next-1, next+1).distinct().toIntArray()
    }

    fun fit(remaining: Double, wait: Double, exit: Int, barA: Int, intro: Int, barB: Int): Double {
        // A fraction of a beat after a release is usually a better answer
        // than a whole empty bar. Keep the downbeat in a close decision.
        fun phase(ticks: Int, bar: Int) = when {
            ticks%bar==0 -> .0
            (ticks*2)%bar==0 -> .012
            else -> .023
        }
        val space=wait-remaining
        val rest=(space-.65).coerceIn(.0,6.0)
        return phase(exit,barA)+phase(intro,barB)+.022*rest+
            .085*max(.0,remaining)+.073*max(.0,-wait)
    }
}
