package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Detect a repeated, word-timed call interleaved with an answering vocal
 * on the other record. Require agreement in sequence AND in musical time.
 * No text, artist, song ID or audio fingerprints are stored in the plan.
 * The small bit field describes gaps in B that A can sing into.
 */
internal class SharedHook(val left: Double, val right: Double, val replies: Int,
                          val extent: Double, val trust: Double) {
    companion object {
        const val SLOTS=28
        fun find(a: SungPhrases.Landmarks, b: SungPhrases.Landmarks,
                 earliest: Double, latest: Double): SharedHook? {
            val left=a.words
            val right=b.words
            val onset=b.first ?: return null
            if (left.size<12 || right.size<6) return null
            var result: SharedHook?=null
            for (j in right.indices) {
                val lead=right[j]
                // A later token of a matching line is not a new pickup.
                // Permit leading punctuation and very short grace notes.
                if (lead.at>onset+.70*b.beat) break
                if (lead.at<6*b.beat) continue
                for (k in left.indices) {
                    val line=left[k]
                    if(line.at !in earliest..latest || line.key!=lead.key) continue
                    var last=k-1
                    var lastB=j-1
                    var beats=.0
                    var replies=0
                    val unique=HashSet<Int>()
                    var score=.0
                    var hits=0
                    var missing=0
                    for (q in j until right.size) {
                        val v=right[q]
                        val pos=(v.at-lead.at)/b.beat
                        if (pos>15.6) break
                        var best=.32
                        var index=-1
                        for (i in last+1 until left.size) {
                            val offset=(left[i].at-line.at)/a.beat-pos
                            if (offset>.32) break
                            if (left[i].key==v.key && abs(offset)<best) {
                                best=abs(offset)
                                index=i
                            }
                        }
                        if (index<0) {
                            if (++missing>2) break
                            continue
                        }
                        if (last>=k && lastB+1==q && index>last+1 && pos-beats>=.92) {
                            // Leave the matched attack intact. A's part starts
                            // on an actual intervening syllable.
                            val extra=(left[last+1].at-line.at)/a.beat
                            val from=max(1,(4*max(beats+.48,extra-.08)).roundToInt())
                            val until=min(SLOTS,((pos-.04)*4).roundToInt())
                            for (slot in from until until) replies=replies or (1 shl slot)
                        }
                        hits++
                        score+=1-best*best/.1024
                        unique.add(v.key)
                        last=index
                        lastB=q
                        beats=pos
                    }
                    if (hits<6 || score/hits<.64 || unique.size<5 || beats<7.0 ||
                        Integer.bitCount(replies)<2 || missing>hits/3) continue
                    // An early exit needs a preceding presentation of the
                    // same phrase. Never throw away an unheard final verse.
                    var earlier=0
                    for (i in 0 until k) {
                        if(left[i].key!=line.key || line.at-left[i].at<6*a.beat) continue
                        val take=minOf(10,k-i,left.size-k)
                        var count=0
                        for (r in 0 until take) {
                            val u=left[i+r]
                            val v=left[k+r]
                            if (u.key==v.key && abs((v.at-line.at)-(u.at-left[i].at))<.39*a.beat) count++
                        }
                        earlier=max(earlier,count)
                    }
                    if (earlier<5) continue
                    val confidence=.43*score/hits+.30*min(1.0,hits/9.0)+.27*min(1.0,earlier/8.0)
                    if (confidence>(result?.trust ?: .0)) result=SharedHook(
                        line.at,lead.at,replies,beats,confidence)
                }
            }
            return result
        }

        /**
         * The sampled answer may sit much farther back in A than it does
         * in B. Use B as a timing/level reference only. Raising A's actual
         * take avoids a second consonant, flanging and abrupt singer swaps.
         * These are short-window RMS values relative to each recording.
         */
        fun support(mask: Int, phase: Double, cross: Double, a: Double, b: Double, gains: FloatArray) {
            if (mask==0 || cross>=1.0 || phase<-.16 || phase>SLOTS*.25) return
            val gate=(1-reply(mask,phase))*PartScore.ease((phase+.16)/.30)
            val sung=PartScore.ease((a-.033)/.18)
            val weight=gate*(1-cross)*sung
            val found=PartScore.ease((b-.055)/.25)
            val room=PartScore.ease((.64-a)/.39)
            val extra=1.25*(1-cross)*gate*found*room*sung
            gains[6] *= (1+extra).toFloat()
            // Make space at the loud attack in the new accompaniment.
            // Don't duck the bass or change the timing of the backbeat.
            val relief=weight*.21
            gains[9] *= (1-relief).toFloat()
            gains[11] *= (1-relief*.77).toFloat()
        }

        fun entryTrim(call: Double, response: Double): Double =
            if (call<.01 || response<.01) .0 else (1-1.10*call/response).coerceIn(.0,.30)

        // A word grid can run out during the very last reply. Look ahead only
        // to the next incoming attack and require a real break on BOTH stems.
        fun breath(nominal: Int, limit: Int, beat: Int,
                   outgoing: (Int) -> Double, incoming: (Int) -> Double): Int {
            if (beat <= 0 || nominal >= limit || outgoing(nominal) < .12 || incoming(nominal) > .10) return nominal
            val step = (beat/48).coerceIn(240, 720)
            val end = min(limit, nominal + beat)
            var quiet = 0
            var best = nominal
            var minimum = Double.MAX_VALUE
            for (at in nominal..end step step) {
                val right = incoming(at)
                if (right > .13) break
                val left = outgoing(at)
                if (max(left,right) < .080) {
                    quiet++
                    val cost = left + right
                    if (cost < minimum) { minimum = cost; best = at }
                } else if (quiet*step >= 2400) break
                else { quiet = 0; minimum = Double.MAX_VALUE }
            }
            return if (quiet*step >= 2400) best else nominal
        }

        /** Smooth a quarter-beat grid on the continuous tempo clock. */
        fun reply(mask: Int, phase: Double): Double {
            if (phase<-.25) return 1.0
            if (phase>=SLOTS*.25+.25) return .0
            fun value(i: Int) = if (i<0 || (i<SLOTS && mask and (1 shl i)!=0)) 1.0 else .0
            val x=phase*4+.80
            val i=floor(x).toInt()
            val s=PartScore.ease((x-i-.5)*1.45+.5)
            return value(i-1)*(1-s)+value(i)*s
        }
    }
}