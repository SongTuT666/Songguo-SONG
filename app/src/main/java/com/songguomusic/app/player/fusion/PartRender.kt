package com.songguomusic.app.player.fusion

import kotlin.math.*
import com.songguomusic.app.player.fusion.PartScore.ArrangementFamily
import com.songguomusic.app.player.fusion.PartScore.BedCurve
import com.songguomusic.app.player.fusion.PartScore.Companion.ease
import com.songguomusic.app.player.fusion.PartScore.VocalMode

/** Re-orchestrate the time-aligned original lanes. Only two stereo renders are
 * live at a time (current winner and scratch), never four full alternate decks. */
internal class PartRender(private val score: PartScore, tail: FusionOffer? = null) {
    private val p = score.pair
    private val a = score.a
    private val b = score.b
    private val n = p.count
    private val beat = p.beat.toDouble()
    private val base = score.base.samples
    private val sweepPrint = if (score.cycle && score.sparse) tail?.samples ?: base else base
    private val start = p.first*2
    private val block = 2400
    private val groups = (n+block-1)/block
    private val reference = energies(base)
    private val lowEnd = BassRelay(a.pcm[1],b.pcm[1])
    private val scale = sqrt(a.rms/b.rms).coerceIn(.76,1.24)
    private val shine = (1-exp(-2*PI*3200/48000)).toFloat()
    private val presence = (1-exp(-2*PI*2100/48000)).toFloat()
    private val zpBands = ZeroPhaseBands(block)
    private val cutKick = ZeroPhaseBands.coeff(190.0)
    private val cutBedLow = ZeroPhaseBands.coeff(260.0)
    private val cutPocketLo = ZeroPhaseBands.coeff(850.0)
    private val cutAir = ZeroPhaseBands.coeff(3200.0)
    private val scAttack = (1.0 - exp(-1.0 / (0.008 * 48000.0))).toFloat()
    private val scRelease = (1.0 - exp(-1.0 / (0.085 * 48000.0))).toFloat()
    private val dALow = FloatArray(block * 2)
    private val dACut = FloatArray(block * 2)
    private val dBLow = FloatArray(block * 2)
    private val dBCut = FloatArray(block * 2)
    private val cALow = FloatArray(block * 2)
    private val cAWarm = FloatArray(block * 2)
    private val cACut = FloatArray(block * 2)
    private val cBLow = FloatArray(block * 2)
    private val cBWarm = FloatArray(block * 2)
    private val cBCut = FloatArray(block * 2)

    private fun energies(pcm: FloatArray) = DoubleArray(groups) { g ->
        val end = start+min(n,(g+1)*block)*2
        var e = 0.0
        for (j in start+2*g*block until end) e += pcm[j]*pcm[j]
        e/(end-start-2*g*block)
    }

    /** Borrow just the noise attack of a coming bar when the pickup lacks a
     * kit. Use its actual swung phase, not an evenly spaced train of clicks.
     * No copied lead, kick, pitched body or complete time window. */
    private fun pickup(plan: PartScore.Plan, fader: Faders): FloatArray? {
        if (!plan.pickup || p.pivot<beat*3.8) return null
        val clock = score.pulse
        val source = score.right
        val old = score.left
        val anticipation = min(8, floor(-clock.phase(0)+.1).toInt()/4*4)
        if (anticipation<4) return null
        val pickup = FloatArray(2*p.pivot)
        val swaps = ArrayList<Pair<KitExchange.Event,Double>>()
        var made = 0
        var previous = -4800
        for (e in source.events) {
            if (e.band!=2 || e.power<.235 || e.subdivision<0 || e.subdivision>=anticipation) continue
            val from = e.tick*KitExchange.HOP
            val forecast = clock.frame(e.subdivision-anticipation)
            val match = if (plan.style.profile.motifHatInherit) KitExchange.inherit(old.events,
                (forecast/240.0).roundToInt(),beat/240) else null
            val to = match?.let { it.tick*KitExchange.HOP } ?: forecast
            if (to<beat || to-previous<3800 || to+3840>=p.pivot || from<720 || from+3840>=n) continue
            if (score.incoming.active(3,from)>.18 || score.incoming.active(3,to)>.18) continue
            val tick = to/KitExchange.HOP
            if ((tick-5..tick+5).any { it in source.air.indices &&
                    source.air[it]>.7*source.air[e.tick] }) continue
            if (old.events.any { it.band==2 && abs(it.tick-tick) in 4..10 && it.power>.50 }) continue
            val air = max(source.air[e.tick],source.air[min(e.tick+1,source.air.lastIndex)])
            if (air<.005) continue
            // A coincident hat can give its time and accent to B. Unmatched
            // offbeats are quieter than this composite strike. The shaping
            // only takes effect when the whole pattern is actually usable.
            val gain = if (plan.style.profile.motifHatInherit) {
                val weight = if (match!=null) {
                    val energy = max(old.air[tick],old.air[min(old.air.lastIndex,tick+1)])
                    val taper = ease((to-.24*beat)/(beat*1.32))
                    val colour = min(.044, .009+.36*energy)*taper
                    swaps += match to (.78*taper*ease(air/.055))
                    min(.91,colour/air)
                } else min(.48,.019/air)*ease(to/(beat*2.05))
                weight
            } else min(.27,.015/air)*ease(to/(beat*2.3))
            for (ch in 0..1) {
                var s1 = 0f
                var s2 = 0f
                for (j in -720 until 3840) {
                    val k = 2*(from+j)+ch
                    val v = b.pcm[0][k]+b.pcm[2][k]
                    s1 += shine*(v-s1)
                    s2 += shine*(s1-s2)
                    val env = ease((j+720)/610.0)*ease((3840-j)/2760.0)
                    pickup[2*(to+j)+ch] += ((v-2*s1+s2)*gain*env).toFloat()
                }
            }
            previous = to
            made++
        }
        if (made<2) return null
        for ((hit,depth) in swaps) if (depth>.05) fader.replace(hit,depth)
        return pickup
    }

    /** Only a complete gap can contain an answer. Ducking off every vowel
     * lets isolated syllables poke through between words in the other line. */
    private fun response(space: DoubleArray, words: DoubleArray): FloatArray {
        val allowed = FloatArray(space.size)
        var start = 0
        while (start<space.size) {
            if (space[start]>.20) { start++; continue }
            var end = start+1
            while (end<space.size && space[end]<=.20) end++
            val whole = (start==0 || words[start]<.30) && (end==space.size || words[end-1]<.30)
            if (end-start>=max(38,(beat/480*.83).roundToInt()) && whole) {
                for (j in start until end) {
                    val open = if (start==0) 1.0 else ease((j-start)/9.0)
                    val close = if (end==space.size) 1.0 else ease((end-1-j)/9.0)
                    allowed[j] = (open*close).toFloat()
                }
            }
            start = end
        }
        return allowed
    }
    private val aAnswer = response(b.phrase,a.voice)
    private val bAnswer = response(a.phrase,b.voice)
    private val clearOpening = !score.cycle && score.base.span?.enter==p.first &&
        LeadContinuity.exposedPickup(a.voice,b.voice,score.base.time.incomingUs(p.first*1_000_000L/48000))

    private inner class Faders(val plan: PartScore.Plan) {
        val profile = plan.style.profile
        private val inBreath = profile.isRepeatedHook && max(score.outgoing.at(3,plan.voice),score.incoming.at(3,plan.voice)) < .08
        // Compare the active part of the last few answers with B's first
        // full phrase. Apply one level offset for the whole entrance.
        private val entryTrim = if (!profile.isRepeatedHook) .0 else {
            val call = (0..24).maxOf { score.outgoing.at(3,plan.voice-it*p.beat/8) }*a.rms
            val response = (0..24).maxOf { score.incoming.at(3,plan.voice+it*p.beat/8) }*b.rms
            SharedHook.entryTrim(call,response)
        }
        private val dialogue = if (profile.usesDialogueMask) score.base.span?.replies ?: 0 else 0
        val pitchedPickup = profile.motifPickupShape && plan.pattern>0 && score.cycle && score.sparse &&
            p.pivot>0 && score.incoming.active(3,p.pivot)<.15
        // Only colour a sustained, exposed last line. Check the *whole*
        // incoming bar for a new singer, including pickups before beat one.
        val retreat = profile.motifPickupShape && !score.cycle && score.sparse && n-p.pivot>=6*beat &&
            (0..10).count { score.outgoing.at(3,score.pulse.frame(it*.5))>.10 }>=7 &&
            (-2..11).all { score.incoming.at(3,score.pulse.frame(it*.5))<.065 }
        private val c = score.harmonic
        private val gates = KitExchange.duck(score.collisions,n/240+1,plan.top,plan.drum,plan.drum)
        val edits get() = gates.first.edits+gates.second.edits
        fun replace(hit: KitExchange.Event, depth: Double) = gates.first.yield(hit,depth)
        private fun change(i: Int, at: Int, beats: Double, bias: Double=.5) =
            ease((i-at)/(beats*beat)+bias)

        fun at(i: Int, dst: FloatArray) {
            val head = ease(i/min(beat*1.3,n*.14))
            val tail = ease((n-1-i)/min(beat*1.45,n*.14))
            val x = score.outgoing
            val y = score.incoming
            val aa = a.at(a.phrase,i)
            val bb = b.at(b.phrase,i)
            val conflict = min(aa,bb)
            val lead = change(i,plan.voice,.78-.67*conflict)
            val slot = i/480
            val carry = if (aAnswer[slot]>0 && score.incoming.active(3,plan.voice)<.15) .94 else plan.answer
            val kitB = y.active(0,i)
            val kitA = x.active(0,i)
            val bassB = y.active(1,i)
            val bassA = x.active(1,i)
            val bedB = y.active(2,i)
            val bedA = x.active(2,i)
            val exit = change(i,p.pivot,profile.exitBeats)
            val advance = if (score.sparse) ease(i/min(beat*3.0,n*.33)) else 0.0
            // Close the old kick just ahead of the new hit. The bass note
            // continues independently until a supported low-frequency landing.
            val low = change(i,plan.drum,.32,.91)
            val mid = change(i,plan.drum,profile.midBeats,.73)
            val top = change(i,plan.top,profile.topBeats,.57)
            // Separate the arriving melody's overtones from the old
            // hi-hat. Keeping A's kit must not suppress the new riff.
            val sheen = if (profile.sheenFollowsBed) change(i,plan.bed,2.35) else top
            val bass = change(i,plan.bass,profile.bassBeats,.76)
            val bed = change(i,plan.bed,profile.bedBeats)
            val match = score.harmony.melody(i)
            val compatible = ease((match+.32)/.72)
            val reach = (.13+.13*c)*(.55+.64*compatible)
            val ga = tail*(1+.63*(1/scale-1)*head)
            val gb = head*(1+.63*(scale-1)*tail)
            val take = if (score.sparse) kitB*exit else kitB+(1-kitB)*(.14+.70*exit)
            val give = kitA+(1-kitA)*.28
            val high = max(kitB,bedB*.82)
            val index = i/240
            val l = gates.first
            val r = gates.second
            val anchorKick = if (profile.anchorKickBoost > 0.0) 1+profile.anchorKickBoost*top*(1-exit)*(1-kitB)*kitA else 1.0
            dst[0] = (ga*(1-low*take)*l.low[index]*anchorKick).toFloat()
            val upper = if (profile.motifUpperMix) max(take,.47*high) else take
            dst[1] = (ga*(1-mid*upper)*l.body[index]).toFloat()
            dst[2] = (ga*(1-top*high*.95)*l.kit[index]).toFloat()
            lowEnd.write(i,bass,bassA,bassB,ga,gb,dst)
            // Reserve space for the answering motif. When harmonic support
            // is weak, transfer the pitched middle later and more quickly.
            val melody = if (profile.bedCurve == BedCurve.GROOVE) .66*change(i,plan.bed,1.2)+.34*bed else bed
            val bodyB = (profile.bodyBase + profile.bodyHarmonicGain * c) * (.70 + .3 * kitB)
            val note = when (profile.bedCurve) {
                BedCurve.RELAY -> change(i,plan.bed,.66+1.1*compatible,.63)
                BedCurve.OVERDUB -> change(i,plan.bed,1.45+1.20*compatible,.38)
                else -> melody
            }
            val crossing = if (!profile.allowHarmonicClashDuck) 0.0 else aa*(1-lead)*ease(-score.harmony.lineA(i)/.29)
            val returning = if (!profile.allowHarmonicClashDuck) 0.0 else bb*lead*ease(-score.harmony.lineB(i)/.29)
            val shareA = when {
                profile.usesFocusedBedTransfer -> 1 - note * (profile.bedCutBase - profile.bedCutCompatReduction * compatible) * bedB
                profile.family == ArrangementFamily.MOTIF_FIGURE -> 1 - melody * (.64 + .26 * c) * bedB
                else -> 1 - melody * bodyB * bedB * (if (score.sparse) .68 else 1.0)
            } * (1 - .40 * returning)
            val shareB = (if (profile.usesFocusedBedTransfer) .022 + .978 * note else reach + (1 - reach) * melody) * when {
                profile.bedCurve == BedCurve.OVERDUB -> 1.0
                profile.family == ArrangementFamily.MOTIF_FIGURE -> .75 + .25 * exit
                score.sparse -> .55 + .45 * exit
                else -> 1.0
            } * (1 - .44 * crossing)
            val retained = (1-bassB)*(1-kitB)*.22
            dst[4] = (ga*max(shareA,retained)*(1-.12*bb*lead)).toFloat()
            val firstAir = if (profile.usesFocusedBedTransfer) max(.0,1-.91*max(sheen*high,note*bedB))
                else 1-.93*top*high
            dst[5] = (ga*firstAir*l.bed[index]).toFloat()
            // Keep complete phrases. A response is possible only when the
            // other vocalist has finished, including their held word envelope.
            dst[6] = (ga*(1-lead+lead*(1-bb)*aAnswer[slot]*carry)*
                (1+aa*profile.leadPresenceBoost)).toFloat()
            dst[7] = (gb*(1-(1-low)*give)*r.low[index]).toFloat()
            dst[8] = (gb*(1-(1-mid)*give)*r.body[index]).toFloat()
            dst[9] = (gb*(.07+.93*top)*r.kit[index]).toFloat()
            // A quiet plucked response can be masked by a loud synthetic
            // bass. Bring out the measured note, never broadband silence.
            val riff = if (profile.riffLift) 1+.29*note*bedB*ease((.57-y.at(2,i))/.33) else 1.0
            dst[11] = (gb*riff*(1-bedA*(1-shareB))*(1-.12*aa*(1-lead))).toFloat()
            dst[16] = if (profile.restoreFoundation) {
                // On a piano or a sustained synth there need not be a
                // separate bass track. Restore some of the incoming root
                // under the first words without doubling its upper chord.
                val foundation = change(i,plan.voice+beat.toInt(),4.8)
                (max(0.0,gb-dst[11])*.73*foundation).toFloat()
            } else 0f
            dst[12] = (gb*(.14+.86*sheen)*r.bed[index]).toFloat()
            dst[13] = (gb*(lead+(1-lead)*(1-aa)*bAnswer[slot]*plan.answer)).toFloat()
            if (clearOpening) {
                // The whole phrase owns the clear lane. An arbitrary
                // two-beat timeout would swallow a word before the handover.
                // The other singer's measured phrase still closes this gate.
                val clean=ease(i/4800.0)*(1-aa)*(.98+.25*(scale-1))
                dst[13]=max(dst[13],(clean*bAnswer[slot]).toFloat())
            }
            if (profile.isRepeatedHook) {
                val answer = if (inBreath) change(i,plan.voice,.28) else change(i,plan.voice,.65,.60)
                dst[6] = (ga*(1-answer)).toFloat()
                dst[13] = (gb*answer).toFloat()
                if (profile.vocalMode == VocalMode.REPRISE && answer<1.0) {
                    SharedHook.support(score.base.span?.replies ?: 0,score.pulse.phase(i),answer,
                        x.at(3,i),y.at(3,i),dst)
                }
                if (profile.vocalMode == VocalMode.UNISON && dialogue!=0 && answer<1.0) {
                    // A sampled response in A may sit far behind its soloist.
                    // Reinforce only the onsets confirmed on *both* recordings,
                    // leaving the solo replies and their consonants intact.
                    val phase = score.pulse.phase(i)
                    val shared = (1-SharedHook.reply(dialogue,phase))*ease((phase+.12)/.25)
                    val support = shared*ease((y.at(3,i)-.065)/.29)
                    val weight = support*min(.28,.18/max(.12,y.at(3,i)))
                    val gap = ease((.72-x.at(3,i))/.54)
                    dst[6] *= (1+.30*gap*shared*(1-answer)).toFloat()
                    dst[13] += (gb*(1-answer)*weight).toFloat()
                    dst[9] *= (1-.36*support*(1-answer)).toFloat()
                }
                val before = 1-change(i,p.pivot,1.3,.95)
                // The incoming solo can bleed into the other-instruments
                // stem, especially shouted pickups. Keep the low pulse.
                val clash = before*ease((y.at(3,i)-.075)/.31)
                val cover = clash*bedA
                dst[4] += ((ga-dst[4])*.40*cover).toFloat()
                dst[11] *= (1-.43*cover).toFloat()
                dst[12] *= (1-.28*clash).toFloat()
                dst[8] *= (1-.26*clash).toFloat()
                dst[9] *= (1-.33*clash).toFloat()
                val recover = ease((i-plan.voice)/max(1.0,min(6.0*beat,(n-plan.voice)*.92)))
                dst[13] *= (1-entryTrim*(1-recover)).toFloat()
            }
            if (dialogue!=0 && profile.vocalMode == VocalMode.DIALOGUE) {
                val call = SharedHook.reply(dialogue,score.pulse.phase(i))
                dst[6] = (ga*call).toFloat()
                dst[13] = (gb*(1-call)).toFloat()
            }
            if (pitchedPickup) {
                val rise = ease((i.toDouble()/p.pivot-.22)/.81)
                // Let the pitch of a repeated pickup emerge underneath the
                // old singer, then open the body independently of the hats.
                val cover = (.51+.43*rise)*(1-.15*aa)
                dst[11] *= cover.toFloat()
                dst[12] *= (.72+.28*rise).toFloat()
                val room = (1-.22*bedB*ease(i/(beat*1.2))).toFloat()
                dst[0] *= room
                dst[3] *= room
            }
            // A narrow colour sweep on the departing phrase, never a low-pass
            // on the other deck's shaker or the arriving consonant.
            dst[14] = (if (score.cycle) advance*profile.cycleColorScale
                else if (profile.ambientSend) exit*.32 else 0.0).toFloat()
            dst[15] = (if (profile.ambientSend || score.cycle) .13*exit*tail else .0).toFloat()
            // The arriving texture owns the upper kit first. Leave A's
            // low pulse under the singer until B actually supplies one.
            if (plan.pattern>0 && i<p.pivot) {
                val phase=score.pulse.phase(i)
                val enter=ease((phase+plan.pattern-.45)/min(3.0,.63*plan.pattern))*ease(-phase/.45)
                dst[0]*=(1-0.1*enter).toFloat()
                dst[1]*=(1-0.6*enter).toFloat()
                dst[2]*=(1-0.78*enter).toFloat()
                dst[3]*=(1+.13*enter).toFloat()
                dst[4]*=(1-0.3*enter).toFloat()
                dst[5]*=(1-0.32*enter).toFloat()
                dst[6]*=(1+0.03*enter).toFloat()
                dst[11]*=(1+(0.28-.13*aa)*enter).toFloat()
                dst[12]*=(1+0.12*enter).toFloat()
            }
            if (retreat) {
                val away = change(i,p.pivot+(beat*4).roundToInt(),6.3,.47)
                val dry = 1-ease((bb-.04)/.24)
                dst[14] = (.90*away*dry).toFloat()
                dst[6] *= (1-.23*away*dry).toFloat()
                dst[15] = (.235*away*tail*dry).toFloat()
            }
            if (profile.vocalMode == VocalMode.CODA) {
                // Keep the answer intelligible as it recedes. The arriving
                // accompaniment, not the other singer, owns the opening.
                val end = change(i,plan.voice,1.60,.53)
                val back = change(i,plan.voice-4*p.beat,6.8,.50)
                // If the new bed enters close to full level leave breathing
                // room for the last repeated phrase before the final handoff.
                val entrance = ease((y.at(2,i)-.38)/.49)*aa*(1-end)
                dst[11] *= (1-.27*entrance).toFloat()
                dst[12] *= (1-.13*entrance).toFloat()
                dst[6] = (ga*(1-.38*back)*(1-end)).toFloat()
                dst[13] = (gb*(end+(1-end)*.22*back)).toFloat()
                dst[14] = (.62*back).toFloat()
                dst[15] = (.18*back*tail).toFloat()
            }
            // Phase 2 DJ EQ & spatial glue controls:
            // [17] Departing bedA gentle HPF low-mid sweep (<260 Hz) as B takes foundation.
            val hpfSweepA = ease((0.78 - shareA) / 0.58) * ease((bedB - 0.10) / 0.35) *
                (if (score.sparse) 0.24 else 0.40)
            dst[17] = (hpfSweepA * head).toFloat()
            // [18] Vocal-presence pocket (850-3200 Hz) on bedA for arriving singer B,
            // plus universal muted-side vocal bleed suppression in bedA.
            val pocketA = 0.26 * bb * lead * ease((dst[4].toDouble() - 0.08) / 0.35)
            val mutedLeadA = ease((0.26 * ga - dst[6].toDouble()) / max(0.08, 0.26 * ga))
            val bleedA = if (!profile.isRepeatedHook) 0.34 * mutedLeadA * ease((x.at(3, i) - 0.075) / 0.28) *
                ease((bb - 0.15) / 0.35) else 0.0
            dst[18] = min(0.45, pocketA + bleedA).toFloat()
            // [19] Vocal-presence pocket (850-3200 Hz) on bedB for departing singer A,
            // plus universal muted-side vocal bleed suppression in bedB across all styles.
            val pocketB = 0.26 * aa * (1.0 - lead) * ease((dst[11].toDouble() - 0.08) / 0.35)
            val mutedLeadB = ease((0.26 * gb - dst[13].toDouble()) / max(0.08, 0.26 * gb))
            val bleedB = if (!profile.isRepeatedHook) 0.34 * mutedLeadB * ease((y.at(3, i) - 0.075) / 0.28) *
                ease((aa - 0.15) / 0.35) else 0.0
            dst[19] = min(0.45, pocketB + bleedB).toFloat()
            // [20] Gentle upper-air warmth on arriving bedB (>3200 Hz) while emerging under A.
            val airWarmB = ease((0.72 - shareB) / 0.52) * max(aa * (1.0 - lead), bedA * (1.0 - exit)) * 0.24
            dst[20] = (airWarmB * tail).toFloat()
            // Subtle pre-fader diffuse glue tail as departing A dissolves into arriving B's room.
            val dissolve = ease((0.80 - shareA) / 0.55) * ease((shareA - 0.04) / 0.25) *
                ease((bedB - 0.12) / 0.35) * tail
            val glueSend = (0.095 * dissolve).toFloat()
            if (glueSend > dst[15]) dst[15] = glueSend
        }
    }

    /**
     * Shared gain for a short dip introduced by the exchange itself. Use the
     * surviving band, never add back a competing singer or a muted kit. Leave
     * original rhythmic rests and genuine silence untouched for final review.
     */
    private fun support(out: FloatArray) {
        val hop = 480
        val cells = n/hop
        fun power(y: FloatArray): DoubleArray {
            val values = DoubleArray(cells+1)
            for (k in 0 until cells) {
                if (k%64==0) ensureFusionActive()
                var sum = 0.0
                val at = start+2*k*hop
                for (i in at until at+2*hop) sum += y[i]*y[i]
                values[k+1] = values[k]+sum/(2*hop)
            }
            return values
        }
        fun gap(x: DoubleArray,k: Int): Double {
            val l=(x[k-5]-x[k-16])/11
            val r=(x[k+16]-x[k+5])/11
            val m=(x[k+5]-x[k-5])/10
            return if (m<.000018) 0.0 else 10*log10(min(l,r)/m+1e-10)
        }
        val pending = DoubleArray(cells+1)
        val wet = power(out)
        var dry: DoubleArray?=null
        for (k in 17 until cells-17 step 2) {
            val valley = gap(wet,k)
            if (valley<5.6) continue
            val old = dry ?: power(base).also { dry=it }
            val lost = valley-max(5.4,gap(old,k))
            if (lost<=0) continue
            val amount = (10.0.pow(min(lost*1.15,2.3)/20)-1.0)
            for (v in k-10..k+10) pending[v]=max(pending[v],amount*ease((10-abs(k-v))*.16))
        }
        if (dry==null) return
        for (k in 0 until cells) {
            if (pending[k]+pending[k+1]==0.0) continue
            val step=(pending[k+1]-pending[k])/hop
            val at=start+2*k*hop
            for (f in 0 until hop) {
                val g=(1.0+pending[k]+step*f).toFloat()
                out[at+2*f]*=g
                out[at+2*f+1]*=g
            }
        }
    }

    class Print(val samples: FloatArray, val layers: FusionLayers, val meter: StageMeter,
                val changedMs: Int, val pickup: Boolean, val confidence: DoubleArray)

    fun render(plan: PartScore.Plan, out: FloatArray): Print {
        base.copyInto(out)
        val fader = Faders(plan)
        val brush = if (plan.pattern>0) PatternPickup.audio(score,plan.pattern) else pickup(plan,fader)
        // When a bare, repeated figure takes over a sung line, use the last
        // bar to gather the bright attacks into the downbeat. Restore the
        // consonants and the arriving attack before the new bar. A full
        // rhythm section, or an answering singer, never gets this sweep.
        val figure = score.cycle && score.sparse && fader.profile.motifPickupShape &&
            score.incoming.active(3,p.pivot)<.15
        val dusk = FloatArray(2)
        val duskCut = (1-exp(-2*PI*2280/48000)).toFloat()
        val meter = StageMeter(n)
        val leads = LeadMeter()
        val left = DoubleArray(groups)
        val right = DoubleArray(groups)
        val g = FloatArray(21)
        val step = FloatArray(g.size)
        val singer = FloatArray(2)
        val reflections = VoiceRoom(p.beat)
        val av = a.pcm
        val bv = b.pcm
        val stride = KitExchange.HOP
        val rmsA = max(0.01f, a.rms.toFloat())
        val rmsB = max(0.01f, b.rms.toFloat())
        var envKickA = 0f
        var envKickB = 0f
        var chunkBase = -1
        fader.at(0,g)
        for (k in 0 until n step stride) {
            if (k%9600==0) ensureFusionActive()
            val end = min(n,k+stride)
            val group = k/block
            val wantedBase = group * block
            if (wantedBase != chunkBase) {
                chunkBase = wantedBase
                val chunkLen = min(block, n - chunkBase)
                zpBands.lowpassChunk(av[0], n, chunkBase, chunkLen, cutKick, dALow)
                zpBands.lowpassChunk(av[0], n, chunkBase, chunkLen, cutAir, dACut)
                zpBands.lowpassChunk(bv[0], n, chunkBase, chunkLen, cutKick, dBLow)
                zpBands.lowpassChunk(bv[0], n, chunkBase, chunkLen, cutAir, dBCut)
                zpBands.lowpassChunk(av[2], n, chunkBase, chunkLen, cutBedLow, cALow)
                zpBands.lowpassChunk(av[2], n, chunkBase, chunkLen, cutPocketLo, cAWarm)
                zpBands.lowpassChunk(av[2], n, chunkBase, chunkLen, cutAir, cACut)
                zpBands.lowpassChunk(bv[2], n, chunkBase, chunkLen, cutBedLow, cBLow)
                zpBands.lowpassChunk(bv[2], n, chunkBase, chunkLen, cutPocketLo, cBWarm)
                zpBands.lowpassChunk(bv[2], n, chunkBase, chunkLen, cutAir, cBCut)
            }
            fader.at(min(n-1,end),step)
            for (j in step.indices) step[j] = (step[j]-g[j])/(end-k)
            fun curve(at: Int): Float {
                if (!figure) return 0f
                val remaining = (p.pivot-at)/beat
                return (.91*ease((4.7-remaining)/3.9)*ease(remaining/1.0)).toFloat()
            }
            var dark = curve(k)
            val turn = (curve(end)-dark)/(end-k)
            for (i in k until end) {
                val localBase = (i - chunkBase) * 2
                // Stereo-linked kick envelopes (<190 Hz zero-phase LR2) for clean Kick-vs-Bass sidechain.
                val kMagA = 0.5f * (abs(dALow[localBase]) + abs(dALow[localBase + 1])) * g[0]
                val kMagB = 0.5f * (abs(dBLow[localBase]) + abs(dBLow[localBase + 1])) * g[7]
                envKickA += (if (kMagA > envKickA) scAttack else scRelease) * (kMagA - envKickA)
                envKickB += (if (kMagB > envKickB) scAttack else scRelease) * (kMagB - envKickB)
                val scDuckA = if (g[7] > 0.12f && g[3] > 0.05f) {
                    val drive = ((envKickB / rmsB - 0.14f) / 0.45f).coerceIn(0f, 1f)
                    val s = drive * drive * (3f - 2f * drive)
                    1f - 0.30f * s * min(1f, g[7])
                } else 1f
                val scDuckB = if (g[0] > 0.12f && g[10] > 0.05f) {
                    val drive = ((envKickA / rmsA - 0.14f) / 0.45f).coerceIn(0f, 1f)
                    val s = drive * drive * (3f - 2f * drive)
                    1f - 0.30f * s * min(1f, g[0])
                } else 1f
                var leadAL = 0.0
                var leadAR = 0.0
                var leadBL = 0.0
                var leadBR = 0.0
                for (ch in 0..1) {
                    val j = 2*i+ch
                    val li = localBase + ch
                    val da = av[0][j]
                    val db = bv[0][j]
                    singer[ch] += presence*(av[3][j]-singer[ch])
                    // Zero-phase 12 dB/oct Linkwitz-Riley 3-band drum crossover (exact flat sum).
                    val drumA = dALow[li]*g[0]+(dACut[li]-dALow[li])*g[1]+(da-dACut[li])*g[2]
                    val drumB = dBLow[li]*g[7]+(dBCut[li]-dBLow[li])*g[8]+(db-dBCut[li])*g[9]+
                        (if (brush!=null && j<brush.size) brush[j] else 0f)
                    val bassA = av[1][j]*g[3]*scDuckA
                    val bassB = bv[1][j]*g[10]*scDuckB
                    // Zero-phase 4-band DJ EQ on accompaniments (low <260, warm 260-850, vocal pocket 850-3200, air >3200).
                    val bALow = cALow[li]
                    val bAWarm = cAWarm[li] - bALow
                    val bAPocket = cACut[li] - cAWarm[li]
                    val bAAir = av[2][j] - cACut[li]
                    val bedA = (bALow*(1f-g[17]) + bAWarm + bAPocket*(1f-g[18]))*g[4] + bAAir*g[5]
                    val bBLow = cBLow[li]
                    val bBWarm = cBWarm[li] - bBLow
                    val bBPocket = cBCut[li] - cBWarm[li]
                    val bBAir = bv[2][j] - cBCut[li]
                    var bedB = (bBLow + bBWarm + bBPocket*(1f-g[19]))*g[11] + bBAir*(g[12]*(1f-g[20]))
                    if (g[16] > 0f) bedB += bBLow*g[16]
                    val leadA = (av[3][j]+(singer[ch]-av[3][j])*g[14])*g[6]
                    val leadB = bv[3][j]*g[13]
                    if (ch==0) {
                        leadAL = leadA.toDouble()
                        leadBL = leadB.toDouble()
                    } else {
                        leadAR = leadA.toDouble()
                        leadBR = leadB.toDouble()
                    }
                    // Beat-synced damped diffuse reflections (pre-fader vocal + warm bed) for shared room glue.
                    val tailInput = if (fader.retreat) singer[ch]*g[6] else (leadA + 0.35f*bedA)
                    val tail = g[15]*reflections.process(ch, tailInput)
                    val x = drumA+bassA+bedA+leadA+tail
                    val y = drumB+bassB+bedB+leadB
                    val dry = x+y
                    if (figure) {
                        dusk[ch] += duskCut*(dry-dusk[ch])
                        out[start+j] = dry+dark*(dusk[ch]-dry)
                    } else out[start+j] = dry
                    left[group] += x*x
                    right[group] += y*y
                    if (i%8==0) {
                        meter.sample(i,ch,0,drumA,bassA,bedA+tail,leadA)
                        meter.sample(i,ch,1,drumB,bassB,bedB,leadB)
                        meter.balance(i,x.toDouble(),y.toDouble())
                    }
                }
                leads.sampleStereo(leadAL,leadAR,leadBL,leadBR,i)
                dark += turn
                for (j in g.indices) g[j] += step[j]
            }
        }

        // Correct the *level* of a musical phrase, without remixing the old
        // bass, lead and drums into each change of tone. A genuine missing
        // passage still returns to the reference. Never fill a silent passage
        // with amplified separator noise.
        val actual = energies(out)
        val shared = fader.profile.isRepeatedHook
        val gain = DoubleArray(groups+1)
        val weight = DoubleArray(groups+1)
        val amount = DoubleArray(groups)
        val width = (beat*.40/block).roundToInt().coerceIn(3,7)
        for (k in 0..groups) {
            var l = 0.0
            var r = 0.0
            for (j in max(0,k-width)..min(groups-1,k+width)) {
                l += reference[j]
                r += actual[j]
            }
            val target = sqrt((l+.000005)/(r+.000005))
            val fix = target.pow(.79).coerceIn(.57,1.54)
            gain[k] = if (k==0) fix else gain[k-1]+.41*(fix-gain[k-1])
            val dry = reference[min(k,groups-1)]
            val wet = actual[min(k,groups-1)]
            val local = sqrt((wet+.000008)/(dry+.000008))
            // Keep sparse/intentional AI openings 100% pure stems instead of pulling
            // muted vocals/drums back from `base.samples`, while still guarding dropouts.
            weight[k] = min(ease((local-.07)/.18),ease((4.2-local)/1.8))*
                ease((3.75-target)/1.4)*ease((r-.000004)/.00008)
        }
        // Near a sudden unmasked accent use a tighter, stereo-linked
        // correction. No lane is muted to compensate for a loud syllable.
        fun local(x: DoubleArray, k: Int) =
            x[k]*.5 + .25*(x[max(0,k-1)]+x[min(groups-1,k+1)])+.000006
        val correct = DoubleArray(groups+1)
        for (k in 1 until groups-1) {
            val left = local(actual,max(0,k-2))
            val right = local(actual,min(groups-1,k+2))
            val db = abs(10*log10(left/right))
            val risk = ease((db-4.4)/3.8)
            if (risk>0) for (j in max(0,k-3)..min(groups,k+3)) correct[j]=max(correct[j],risk)
        }
        for (k in 1 until groups) {
            val fix = sqrt((local(reference,k-1)+local(reference,k))/
                (local(actual,k-1)+local(actual,k)))
            gain[k] += correct[k]*.83*(fix.coerceIn(.69*gain[k],1.60*gain[k])-gain[k])
        }
        // If a solo note loses the support it had on the record, soften just
        // the excessive change in the 100 ms envelope. Compare the same two
        // pockets on the record so intended stops and accents stay intact.
        val control = DoubleArray(groups+1)
        for (k in 4 until groups-3) {
            fun contrast(x: DoubleArray, shifted: Boolean): Double {
                fun sample(pos: Int): Double {
                    val g = if (shifted) .5*(gain[pos]+gain[pos+1]) else 1.0
                    return x[pos]*g*g
                }
                return 10*log10((sample(k-3)+sample(k-2)+.000008)/
                    (sample(k+1)+sample(k+2)+.000008))
            }
            val delta = contrast(actual,true)
            val recorded = contrast(reference,false)
            val extra = min(abs(delta)-6.4,abs(delta)-abs(recorded))
            if (extra<=0) continue
            val db = min(2.65,extra*.59)*sign(delta)
            fun adjust(i: Int,d: Double) {
                if (abs(d)>abs(control[i])) control[i]=d
            }
            for (j in -2..2) {
                val taper = 1-.23*abs(j)
                adjust(k-2+j,-db*taper)
                adjust(k+2+j,db*taper)
            }
        }
        for (k in gain.indices) gain[k] *= 10.0.pow(control[k]/20.0)
        if (shared) {
            // A local loudness mismatch can come from the very shout we
            // removed. Do not mix it back at each rest of the other singer.
            for (k in 0 until groups) {
                val i=k*block
                val before=1-ease((i-p.pivot)/beat+.9)
                val competing=before*ease((score.incoming.at(3,i)-.06)/.29)
                if (competing>.0) {
                    val present=ease((actual[k]-.0004)/.003)
                    weight[k]=max(weight[k],competing*present)
                    gain[k]+=competing*(min(gain[k],1.12)-gain[k])
                }
            }
        }
        if (fader.pitchedPickup) for (k in 0..groups) {
            val ramp=ease(k*block/(beat*1.4))
            gain[k] += ramp*(min(gain[k],1.04)-gain[k])
        }
        for (k in groups-1 downTo 0) weight[k] = min(weight[k],weight[k+1]+.36)
        for (k in 1..groups) weight[k] = min(weight[k],weight[k-1]+.32)
        // The second half of a repeated pickup already has an intentional
        // stereo sweep carrying the low tail through the rests. Finish the
        // edit at the phrase resolution instead of rebuilding that tail.
        val edge = min(n/6,min(beat*.66,17760.0).toInt())
        val wood = if (fader.pitchedPickup) FloatArray(2) else null
        val woodCut = (1-exp(-2*PI*2200/48000)).toFloat()
        var changed = 0
        var dual = 0
        for (k in 0 until groups) {
            if (k%8==0) ensureFusionActive()
            val frames = min(block,n-k*block)
            var delta = 0.0
            for (m in 0 until frames) {
                val i = k*block+m
                val t = ease(m.toDouble()/block)
                val level = gain[k]+t*(gain[k+1]-gain[k])
                val fade = ease(min(i,n-1-i).toDouble()/edge)
                val sweep = if (score.cycle && score.sparse)
                    1-ease((i-p.pivot)/beat/.94+.96) else 1.0
                val w = fade*sweep*(weight[k]+t*(weight[k+1]-weight[k]))
                amount[k] += w
                val restore = if (wood==null) .0 else
                    PatternPickup.bodySupport((i-p.pivot)/beat,(n-1-i)/beat)*fade
                for (j in start+2*i..start+2*i+1) {
                    var change = w*(level*out[j]-sweepPrint[j])
                    if (wood!=null) {
                        val ch=j and 1
                        val note=bv[2][i*2+ch]
                        wood[ch]+=woodCut*(note-wood[ch])
                        val woodSupport = (restore*wood[ch]).toFloat()
                        change += woodSupport
                        if (i % 8 == 0 && restore > 0.0) meter.addBedSupport(i, woodSupport)
                    }
                    out[j] = (sweepPrint[j]+change).toFloat()
                    delta += change*change
                }
            }
            if (amount[k]<frames*.10 || delta<max(2e-10,reference[k]*.00001)*2*frames) continue
            changed += frames
            if (min(left[k],right[k])>=max(left[k],right[k])*.003981 &&
                left[k]>a.rms*a.rms*.000631*2*frames &&
                right[k]>b.rms*b.rms*.000631*2*frames) dual += frames
        }
        support(out)
        PhraseMix.protectPeaks(out)
        base.copyInto(out,0,0,start)
        base.copyInto(out,start+n*2,start+n*2)
        val layers = FusionLayers(p.first/48,(p.first+n+47)/48,dual/48,fader.edits,leads.overlap())
        return Print(out,layers,meter,changed/48,brush!=null,amount)
    }
}
