package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Plan in musical time, then render in frames. A singer owns a whole phrase,
 * independently of the player title and independently of the rhythm section. */
internal class PartScore(
    val base: FusionOffer, val pair: StemPair, val a: StemMixer.Deck, val b: StemMixer.Deck,
) {
    val pulse = MixPulse(base.time,pair)
    val beat = pair.beat
    val n = pair.count
    val pivot = pair.pivot
    val cycle = base.span?.cycle==true
    val left = KitExchange.read(a.pcm[0],a.pcm[2],pulse)
    val right = KitExchange.read(b.pcm[0],b.pcm[2],pulse)
    val collisions = KitExchange.clashes(left.events,right.events,beat/240.0)
    val harmony = LaneHarmony(a.pcm,b.pcm)
    val harmonic = ease((pair.harmony+.34)/.78)
    private val edge = min(n/6,beat)
    private val pad = min(n/4,beat*2)
    val outgoing = Parts(a)
    val incoming = Parts(b)
    val ambient = base.time.native || (left.events.size+right.events.size)*48000L < n*2L

    inner class Parts(deck: StemMixer.Deck) {
        // Per-role reference levels, with enough lookahead to carry a sparse
        // groove through a rest. One curve per lane, reused for every print.
        private val width = 2400
        private val cells = (n+width-1)/width
        private val level = Array(4) { DoubleArray(cells+1) }
        init {
            for (v in 0..3) {
                ensureFusionActive()
                val x = deck.pcm[v]
                val sum = DoubleArray(cells+1)
                for (k in 0 until cells) {
                    val end = 2*min(n,(k+1)*width)
                    var i = k*width*2
                    var e = 0.0
                    while (i<end) {
                        e += x[i]*x[i]+x[i+1]*x[i+1]
                        i+=8
                    }
                    sum[k+1] = sum[k]+e
                }
                val h = if (v==3) 2 else (beat/width).coerceIn(5,14)
                for (k in 0..cells) {
                    val l = max(0,k-h)
                    val r = min(cells,k+h)
                    val rms = sqrt(max(0.0,sum[r]-sum[l])/max(1,(min(n,r*width)-l*width)/2))
                    level[v][k] = rms/max(deck.rms,.001)
                }
            }
        }
        fun at(lane: Int, i: Int): Double {
            val t = i.coerceIn(0,n-1)
            val k = t/width
            val x = level[lane]
            return x[k]+(x[k+1]-x[k])*(t%width)/width
        }
        fun active(lane: Int, i: Int) = ease((at(lane,i)-.022)/when(lane) {
            0 -> .18; 1 -> .12; 2 -> .17; else -> .13
        })
    }

    /** Six orthogonal arrangement strategy families underlying all legacy telemetry style labels. */
    enum class ArrangementFamily {
        BAND_EXCHANGE,
        GROOVE_LOCK,
        AMBIENT_SPACE,
        MOTIF_FIGURE,
        OVERDUB_RIDE,
        PHRASE_RELAY,
    }

    enum class BedCurve { SMOOTH, GROOVE, OVERDUB, RELAY }

    enum class VocalMode { STANDARD, DIALOGUE, REPRISE, UNISON, CODA }

    /** Declarative per-style DSP envelope & routing profile (replaces scattered style booleans). */
    data class StyleProfile(
        val family: ArrangementFamily,
        val bedCurve: BedCurve = BedCurve.SMOOTH,
        val vocalMode: VocalMode = VocalMode.STANDARD,
        val exitBeats: Double = 2.0,
        val midBeats: Double = 0.78,
        val topBeats: Double = 1.55,
        val bassBeats: Double = 0.44,
        val bedBeats: Double = 2.6,
        val bodyBase: Double = 0.90,
        val bodyHarmonicGain: Double = 0.0,
        val bedCutBase: Double = 0.97,
        val bedCutCompatReduction: Double = 0.0,
        val sheenFollowsBed: Boolean = false,
        val riffLift: Boolean = false,
        val restoreFoundation: Boolean = false,
        val allowHarmonicClashDuck: Boolean = true,
        val leadPresenceBoost: Double = 0.045,
        val anchorKickBoost: Double = 0.0,
        val motifUpperMix: Boolean = false,
        val motifHatInherit: Boolean = false,
        val motifPickupShape: Boolean = false,
        val ambientSend: Boolean = false,
        val cycleColorScale: Double = 0.90,
    ) {
        val isRepeatedHook: Boolean get() = vocalMode == VocalMode.REPRISE || vocalMode == VocalMode.UNISON
        val usesDialogueMask: Boolean get() = vocalMode == VocalMode.DIALOGUE || vocalMode == VocalMode.UNISON
        val usesFocusedBedTransfer: Boolean get() = bedCurve == BedCurve.RELAY || bedCurve == BedCurve.OVERDUB
    }

    enum class Style(val profile: StyleProfile) {
        BACKING(PROFILE_BAND_SWAP),
        CARRY(PROFILE_BAND_SWAP),
        BASS(PROFILE_BAND_SWAP),
        REPLY(PROFILE_VOCAL_TURN),
        GUEST(PROFILE_VOCAL_TURN),
        GROOVE(PROFILE_GROOVE),
        SPACE(PROFILE_SPACE),
        MOTIF(PROFILE_MOTIF),
        RIDE(PROFILE_RIDE),
        WEAVE(PROFILE_WEAVE),
        RELAY(PROFILE_RELAY),
        PAD(PROFILE_RELAY.copy(restoreFoundation = true)),
        HOOK(PROFILE_RELAY.copy(vocalMode = VocalMode.DIALOGUE)),
        REPRISE(PROFILE_RELAY.copy(vocalMode = VocalMode.REPRISE)),
        UNISON(PROFILE_RELAY.copy(vocalMode = VocalMode.UNISON)),
        CODA(PROFILE_RELAY.copy(vocalMode = VocalMode.CODA)),
    }
    class Plan(val style: Style, val top: Int, val drum: Int, val bass: Int, val bed: Int,
               val voice: Int, val answer: Double, val pickup: Boolean, val pattern: Int = 0) {
        val label get() = if (pattern>0) "pattern" else style.name.lowercase()

        // A second hi-hat clock can fight the outgoing one long before
        // the kick changes. Move just the ownership envelope. Musical
        // samples, swing, fills and the other four handovers stay put.
        fun followKit(landing: Int, beat: Int, presence: Double): Plan? {
            if (beat<=0 || presence<.15 || drum-top<beat || landing<=top ||
                abs(landing-drum)>beat/4) return null
            return Plan(style,landing,drum,bass,bed,voice,answer,pickup)
        }
    }

    fun followKit(plan: Plan): Plan? {
        if (sparse || ambient) return null
        val beatAtKick = round(pulse.phase(plan.drum))
        val landing = pulse.frame(beatAtKick).coerceIn(edge,n-edge)
        return plan.followKit(landing,beat,incoming.active(0,plan.drum))
    }

    private fun turn(anchor: Int, low: Boolean): Int {
        // Use a nearby real attack. A slightly early clap must not pull the
        // bass off the downbeat, and a silent kick must not retire the old kit.
        val margin = min(beat/5,4608)
        var best = .15
        var found = anchor
        for (e in right.events) {
            if (if (low) e.band!=0 else e.band==2) continue
            val f = e.tick*KitExchange.HOP
            if (abs(f-anchor)>margin) continue
            val weight = e.power*(1-.7*abs(f-anchor)/margin)
            if (weight>best) {
                found = f
                best = weight
            }
        }
        return found.coerceIn(edge,n-edge)
    }

    /** Penalize interrupting a vowel or missing the start of an incoming
     * line more than changing titles a beat before a breath. */
    private fun breath(anchor: Int): Int {
        val range = min(n/4,beat*3)
        var choice = pivot
        var best = Double.MAX_VALUE
        for (i in max(edge,anchor-range)..min(n-edge,anchor+range) step 480) {
            val l = a.at(a.voice,i)
            val r = b.at(b.voice,i)
            val vowel = min(l,a.at(a.voice,i+5760))
            val word = min(r,b.at(b.voice,i-5760))
            val cut = max(vowel,word)
            val gap = outgoing.active(3,i)*incoming.active(3,i)
            val cost = .6*cut+.25*(l+r)+.18*gap+.31*abs(i-anchor)/range+
                .12*abs(i-pivot)/max(pivot,n-pivot)
            if (cost<best) { best=cost; choice=i }
        }
        return choice
    }

    private fun bar(offset: Int): Int = pulse.frame(offset.toDouble()).coerceIn(pad,n-pad)
    /** Locate a melodic handoff separately from the bass and title.
     * A new attack after a rest beats the middle of two sustained notes. */
    private fun cadence(): Int {
        var best = Double.NEGATIVE_INFINITY
        var at = pivot
        val half = beat/2
        for (step in -4..4) {
            val i = bar(step)
            val l = outgoing.at(2,i-half)
            val r = incoming.at(2,i+half)
            val old = outgoing.at(2,i+half)
            val next = incoming.at(2,i-half)
            val strength = min(1.0,l+r)
            val release = ((l-old)/(l+old+.05)).coerceIn(-1.0,1.0)
            val head = ((r-next)/(r+next+.05)).coerceIn(-1.0,1.0)
            val accents = if (step%4==0) .18 else if (step%2==0) .10 else .0
            val score = .35*strength+.34*release+.42*head+.25*harmony.melody(i)+
                accents-.025*abs(step)
            if (score>best) { best=score; at=i }
        }
        return at
    }
    private val lift = incoming.active(0,pivot-beat*2)+incoming.active(1,pivot-beat*2)
    val sparse = lift<.40 && incoming.active(2,pivot-beat*2)>.55
    private val choices: List<Plan> by lazy {
        // A measured release can be a whole bar beyond a tiny pause
        // between syllables. Keep the already-mapped repeating pickup.
        val anchor = if (cycle) breath(pivot) else {
            val phrase = LeadContinuity.extend(a.voice,b.voice,pivot,beat)
            if (phrase==pivot) breath(pivot) else phrase
        }
        val pre = if (pulse.phase(edge)<-12 && !sparse) -8 else -4
        val lead = bar(pre)
        val start = bar(pre-4)
        val gap = outgoing.active(3,lead)
        val reply = incoming.active(3,lead)
        val style = when {
            ambient -> Style.SPACE
            harmonic<.36 || (gap<.10 && reply<.10 && !sparse) -> Style.GROOVE
            reply>.66 && gap<.2 -> Style.REPLY
            else -> Style.BACKING
        }
        val backing = Plan(Style.BACKING,start,turn(lead,false),turn(if(sparse) pivot else bar(-2),true),
            if (sparse) lead else bar(if (harmonic>.65) pre else -2),anchor,.45,sparse && !ambient)
        val drums = Plan(Style.GROOVE,lead,turn(if (sparse) pivot else bar(-4),false),
            turn(pivot,true),bar(2),anchor,.30,false)
        val answer = Plan(Style.REPLY,bar(-2),turn(bar(2),false),turn(bar(4),true),bar(2),
            breath(bar(-2)),.95,false)
        val space = Plan(Style.SPACE,bar(-2),pivot,bar(1),bar(-1),anchor,.58,false)
        if (harmony.instrumental && !ambient) {
            val melodic = cadence()
            val relay = Plan(Style.RELAY,start,turn(lead,false),
                turn(bar(-2),true),melodic,anchor,.42,false)
            return@lazy listOf(relay,if (harmonic>.56) backing else drums)
        }
        // A repeated ostinato without a bass can replace the pitched
        // middle before the kit appears. Keep the first free consonant
        // and the low pulse of the departing voice in that bar.
        if (sparse && !ambient && harmonic>.51 && pulse.phase(edge)<-5) {
            val motif = Plan(Style.MOTIF,bar(-8),turn(lead,false),turn(pivot,true),
                bar(if (pulse.phase(edge)<-9) -8 else -6),anchor,.53,true)
            return@lazy listOf(backing,motif)
        }
        when (style) {
            Style.BACKING -> listOf(backing,if (reply>.45 && !sparse) answer else drums)
            Style.REPLY -> listOf(answer,if (harmonic>.45) backing else drums)
            Style.GROOVE -> listOf(drums,if (harmonic<.25) space else backing)
            Style.SPACE -> listOf(space,if (reply>gap) answer else backing)
            else -> listOf(backing,drums)
        }
    }
    /**
     * Where one lead steps aside, put a complete incoming figure on the
     * departing rhythm section. If a long last verse runs across the new
     * lead, swap the backing one phrase earlier and wait for a real breath.
     * Require measured support for the whole bar, not an isolated transient.
     */
    private fun overlay(): Plan? {
        if (cycle || ambient || pulse.phase(edge)>-8 || harmony.instrumental) return null
        val span = (beat/480).coerceAtLeast(1)
        val hook = pivot/480
        val release = LeadContinuity.exchange(a.voice,b.voice,hook,span)
        var best = .0
        var bedAt = -1
        var replace = false
        for (bars in 2..min(8,floor(-pulse.phase(0)/4+.25).toInt())) {
            val start = bar(-4*bars)
            val close = bar(-4*bars+4)
            if (close-start<2.45*beat) continue
            var band = .0
            var old = .0
            var new = .0
            var solo = .0
            var fresh = .0
            var fit = .0
            val count = 24
            for (j in 0 until count) {
                val i = start+(close-start)*(2*j+1)/(2*count)
                val drum = outgoing.active(0,i)
                val lead = a.at(a.voice,i)
                val reply = b.at(b.voice,i)
                val figure = incoming.active(2,i)
                band+=drum*figure
                solo+=lead*(1-reply)*figure
                fresh+=incoming.active(0,i)
                old+=lead
                new+=reply
                fit+=ease((harmony.lineA(i)+.22)/.60)
            }
            val ride = old<count*.13 && new<count*.19 && band>count*.60
            val exchange = solo>count*.26 && (fit>count*.26 || harmonic>.42) &&
                fresh>count*.28 && release!=null && release*480-start>=3*beat
            if (!ride && !exchange) continue
            val value = if (exchange) .70+solo/count+.24*fit/count
                        else .50*band/count+.18*harmonic+.15*(1-fresh/count)
            val merit = value-.025*(bars-2)
            if (merit>best) { best=merit; bedAt=start; replace=exchange }
        }
        if (bedAt<0) return null
        if (replace && release!=null) {
            val beatAt = pulse.frame(pulse.phase(bedAt)+2)
            return Plan(Style.WEAVE,bedAt,turn(beatAt,false),turn(beatAt,true),bedAt,
                release*480,.0,false)
        }
        val line = LeadContinuity.extend(a.voice,b.voice,pivot,beat)
        val pickup = if (line!=pivot) line else breath(bar(-3))
        return Plan(Style.RIDE,bar(1),turn(pivot,false),turn(bar(-2),true),bedAt,pickup,.75,false)
    }
    /** A repeated line may be the only sound after the rhythm section
     * finishes. Let the other arrangement move under the exposed vocal and
     * give the new lead the whole pickup, even with no timed words. */
    private fun coda(): Plan? {
        if (cycle || pulse.phase(0)>-9 || pulse.phase(n)>4.5 || harmony.instrumental) return null
        fun avg(lane: Parts, id: Int, first: Int, last: Int): Double {
            var sum = .0
            for (b in first..last) sum += lane.at(id,pulse.frame(b*.5))
            return sum/(last-first+1)
        }
        val before = avg(outgoing,0,-18,-13)+avg(outgoing,1,-18,-13)
        val after = avg(outgoing,0,-9,-2)+avg(outgoing,1,-9,-2)
        val voice = avg(outgoing,3,-8,-2)
        val music = avg(incoming,2,-12,-2)
        if (before<.22 || after>before*.31 || voice<.17 || music<.095) return null
        val pad = (4..16).lastOrNull { incoming.at(2,bar(-it))>music*.52 } ?: 5
        val at = min(12,pad/2*2)
        val room = base.span?.releaseRoom==true && pulse.phase(n)>1.7 &&
            avg(outgoing,3,0,1)>.11
        val release = if (room) min(1.06,pulse.phase(n)-1.14) else -.56
        return Plan(Style.CODA,bar(-at),turn(bar(-6),false),turn(bar(-3),true),bar(-at),
            pulse.frame(release),.0,false)
    }

    /** A plucked hook can arrive with its own bass but no backbeat. Give
     * the *pitched* layers to B first, leave the old snare and off-beats on
     * top, then withdraw the kit just before the new singer or downbeat.
     * A vocal intro or a second full kit must never trigger this edit. */
    private fun backbeat(): Plan? {
        if (ambient || cycle || harmony.instrumental || pulse.phase(0)>-6.5 || pulse.phase(n)<6.5) return null
        fun average(part: Parts, lane: Int, first: Int, last: Int): Double {
            var amount = .0
            for (step in first..last) amount+=part.at(lane,pulse.frame(.5*step))
            return amount/(last-first+1)
        }
        val oldKit = average(outgoing,0,-5,5)
        val newKit = average(incoming,0,-2,6)
        val solo = average(incoming,2,-8,5)
        val singer = average(incoming,3,0,7)
        val aLead = average(outgoing,3,-7,4)
        if (oldKit<.115 || newKit>min(.105,oldKit*.42) || solo<.19 || singer>.070 || aLead>.10)
            return null
        val first = (3..8).firstOrNull {
            val at = pulse.frame(it.toDouble())
            incoming.active(0,at)>.58 || incoming.active(3,at)>.54
        } ?: 8
        // Let the new metallic attack through *before* the bar. A late hat
        // exchange carries flams across the pluck even if B has no drums.
        val hold = min(4,first-1)
        val low = if (average(incoming,1,-1,3)>.14) -1 else hold
        val pickup = if (pulse.phase(0)<-7.5) -6 else -4
        return Plan(Style.RIDE,bar(-2),turn(bar(hold),false),turn(bar(low),true),
            bar(pickup),breath(bar(-3)),.74,false)
    }

    /**
     * In a long instrumental pickup the incoming bass can be the hook.
     * Measure consecutive bars on the warped clock: let the new kit play
     * under A's riff first, then give B a complete bass phrase of its own.
     * Keep A's singer and midrange independent until the original cadence.
     */
    private fun bassPhrase(parent: Plan): Plan? {
        if (ambient || cycle || sparse || pulse.phase(edge)>-17 ||
            parent.voice < pivot-2*beat || base.span?.releaseRoom==true) return null
        val bars=min(8,(-pulse.phase(edge)/4).toInt()-1)
        if (bars<3) return null
        var best=0.0
        var entry=0
        var ostinato=0
        val ticks=8
        for (measure in 1..bars) {
            var contour=0.0
            var backing=0.0
            var singer=0.0
            var fill=0.0
            var body=0.0
            var power=0.0
            for (k in 0 until ticks) {
                val i=pulse.frame(-measure*4+(k+.5)*.5)
                val bed=outgoing.at(2,i)
                val voice=outgoing.at(3,i)
                val kit=incoming.active(0,i)
                val bass=incoming.at(1,i)
                power+=bass
                backing+=min(kit,incoming.active(1,i))
                contour+=max(voice,bed)
                singer+=incoming.at(3,i)
                fill+=outgoing.active(0,i)
                body+=incoming.at(2,i)
            }
            // Don't count a kick leaking into the bass lane, an entrance
            // with words, or a second pitched accompaniment as a bass hook.
            if (power<.24*ticks || backing<.70*ticks || singer>.07*ticks ||
                fill<.35*ticks || body>max(.26*ticks,.77*power)) break
            if (body<.39*power) ostinato++
            if (measure<3 || ostinato<2 || contour<.14*ticks) continue
            val anchor=bar(-4*measure)
            // Recheck the singer and old chords against the *bass*, since
            // the rest of B may be entirely silent during this bar.
            val fit=harmony.bassFit(anchor,pivot)
            if (fit<-.17) continue
            val support=ease((contour/ticks-.12)/.29)
            val lift=ease((power/ticks-.23)/.30)
            val merit=.32*support+.16*lift+.24*ease((measure-2)/4.0)+
                .28*ease((fit+.19)/.46)+if (measure%2==0) .065 else .0
            if (merit>best) { best=merit; entry=measure }
        }
        if (entry<3 || best<.42) return null
        val low=-4*entry
        return Plan(Style.BASS,bar(low-8),turn(bar(low-4),false),turn(bar(low),true),
            parent.bed,parent.voice,parent.answer,false)
    }

    /**
     * A new solo voice can start over a sustained chord before the title
     * changes. Listen to its fit against that chord (not B's entire mix).
     * Exchange the accompaniment where A actually releases it. Do not
     * invent this overlap in a drum groove or during a second vocal line.
     */
    fun sustain(): Plan? {
        if (cycle || harmony.instrumental || pulse.phase(n-1)<2.0) return null
        val first = LeadContinuity.pickup(a.voice,b.voice,pivot,beat) ?: return null
        val start = pulse.phase(first)
        if (start> -2.0) return null
        val from = floor(start).toInt()
        val ticks = -4*from
        val end = min(8,floor(pulse.phase(n-1)-1).toInt())
        var power = 0.0
        var support = 0
        var sung = 0.0
        var fit = 0.0
        // Four samples per beat. Read the existing envelopes; no new FFT.
        for (j in 4*from..4*end) {
            val i = pulse.frame(j*.25)
            val rhythm = max(max(outgoing.at(0,i),incoming.at(0,i)),
                max(outgoing.at(1,i),incoming.at(1,i)))
            if (rhythm>.13 || outgoing.at(3,i)>.15) return null
            val chord = outgoing.at(2,i)
            val lead = incoming.active(3,i)
            if (j<0) {
                power += chord
                if (chord>.32) support++
            }
            sung += lead
            fit += lead*harmony.lineB(i)
            if (j<4 || j%4!=0) continue
            val level = power/ticks
            if (support<.70*ticks || level<.40) return null
            // The chord curve uses a centred two-beat RMS window. Even
            // half a beat after a clean stop it reports half the old level.
            if (chord>.52*level) continue
            if (chord>.34*level && outgoing.at(2,pulse.frame(j*.25+.5))>.20*level) continue
            // A short rest in the piano figure must not sever the phrase.
            val rest = (1..4).all {
                val f = pulse.frame(j*.25+it*.25)
                outgoing.at(2,f)<.52*level && incoming.at(2,f)>.20
            }
            if (!rest) continue
            if (sung<6.0 || fit/sung< -.09) return null
            return Plan(Style.PAD,bar(from-1),bar(-1),pivot,i,first,.80,false)
        }
        return null
    }

    val plans: List<Plan> by lazy {
        if ((base.span?.replies ?: 0)!=0 && pulse.phase(edge)<-2 && pulse.phase(n-edge)>3) {
            // If the repeated phrase is intact on A, there is a second way
            // to tell the story: let it play all the way to its final answer
            // over B's rhythm section, then hand over at the next breath.
            val last = (32-Integer.numberOfLeadingZeros(checkNotNull(base.span).replies))*.25
            val nominal = pulse.frame(last-.12).coerceIn(pivot,n-edge)
            val release = SharedHook.breath(nominal,n-edge,beat,{ outgoing.at(3,it) },{ incoming.at(3,it) })
            fun bank(top: Int, kick: Int, bed: Int, voice: Int, style: Style) =
                Plan(style,bar(top),turn(bar(kick),false),turn(pivot,true),bar(bed),voice,.0,false)
            return@lazy listOf(
                bank(-20,-16,-8,release,Style.REPRISE),
                bank(-16,-8,-16,release,Style.REPRISE),
                bank(-16,-8,-16,release,Style.UNISON),
                bank(-20,-16,-8,pivot,Style.HOOK)
            )
        }
        val primary = vocalChoices()
        val other = backbeat() ?: overlay()
        val bass=primary.firstOrNull { it.style==Style.BACKING }?.let(::bassPhrase)
        val figure=primary.firstOrNull { it.style==Style.MOTIF }
            ?: primary.firstOrNull { it.style==Style.BACKING }
        val repeat=if (figure!=null) PatternPickup.detect(this) else 0
        val pickup=if (repeat>0 && figure!=null) with(figure) {
            Plan(style,top,drum,this.bass,bed,voice,answer,true,repeat)
        } else null
        primary+listOfNotNull(other,coda(),bass,pickup)
    }
    private fun vocalChoices(): List<Plan> {
        val keep = choices
        if (ambient || cycle || harmony.instrumental) return keep
        val first = LeadContinuity.pickup(a.voice,b.voice,pivot,beat)
        if (first!=null && keep.none { abs(it.voice-first)<beat }) {
            val answer = Plan(Style.GUEST,bar(-2),turn(bar(2),false),
                turn(pivot,true),bar(-1),first,.8,false)
            return keep+answer
        }
        val end = LeadContinuity.carry(a.voice,b.voice,pivot,beat) ?: return keep
        if (keep.any { abs(it.voice-end)<beat }) return keep
        // While A sings into the B section, keep only a single drum and
        // bass owner. The same PCM tests apply as to other arrangements.
        val backing = Plan(Style.CARRY,bar(-8),turn(bar(-4),false),turn(bar(-2),true),
            bar(if (harmonic>.50) -4 else -1),end,.24,false)
        return keep+backing
    }
    companion object {
        private val PROFILE_BAND_SWAP = StyleProfile(
            family = ArrangementFamily.BAND_EXCHANGE,
            bedBeats = 3.2,
            bodyBase = 0.68,
            bodyHarmonicGain = 0.28,
        )
        private val PROFILE_VOCAL_TURN = StyleProfile(
            family = ArrangementFamily.BAND_EXCHANGE,
            bedBeats = 2.6,
            bodyBase = 0.90,
        )
        private val PROFILE_GROOVE = StyleProfile(
            family = ArrangementFamily.GROOVE_LOCK,
            bedCurve = BedCurve.GROOVE,
            bedBeats = 2.6,
            bodyBase = 0.84,
        )
        private val PROFILE_SPACE = StyleProfile(
            family = ArrangementFamily.AMBIENT_SPACE,
            exitBeats = 4.0,
            midBeats = 1.8,
            topBeats = 2.2,
            bassBeats = 1.8,
            bedBeats = 5.0,
            allowHarmonicClashDuck = false,
            ambientSend = true,
        )
        private val PROFILE_MOTIF = StyleProfile(
            family = ArrangementFamily.MOTIF_FIGURE,
            midBeats = 1.8,
            bedBeats = 3.85,
            bodyBase = 0.68,
            bodyHarmonicGain = 0.28,
            leadPresenceBoost = 0.135,
            anchorKickBoost = 0.082,
            motifUpperMix = true,
            motifHatInherit = true,
            motifPickupShape = true,
            cycleColorScale = 0.61,
        )
        private val PROFILE_RIDE = StyleProfile(
            family = ArrangementFamily.OVERDUB_RIDE,
            bedCurve = BedCurve.OVERDUB,
            bedCutBase = 0.95,
            bedCutCompatReduction = 0.16,
            sheenFollowsBed = true,
            riffLift = true,
        )
        private val PROFILE_WEAVE = StyleProfile(
            family = ArrangementFamily.OVERDUB_RIDE,
            bedCurve = BedCurve.OVERDUB,
            bedCutBase = 0.96,
        )
        private val PROFILE_RELAY = StyleProfile(
            family = ArrangementFamily.PHRASE_RELAY,
            bedCurve = BedCurve.RELAY,
            bedCutBase = 0.97,
        )

        fun ease(x: Double) = x.coerceIn(0.0,1.0).let { it*it*(3-2*it) }
    }
}
