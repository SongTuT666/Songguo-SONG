package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * A second search, anchored to changes in the *music* instead of distance
 * from the end of A. Work in beats; only a few non-duplicate finalists will
 * request a stereo render. No additional audio reads or beat detection.
 */
internal object SectionSearch {
    private const val RATE = 48000
    private fun frame(sec: Double) = (sec*RATE).roundToInt()
    private fun unit(x: Double) = x.coerceIn(0.0,1.0)
    private class Boundary(val time: Double, val strength: Double, val lift: Double)
    private class Track(
        val edge: AdaptiveMix.Edge, val vocal: PhraseActivity, val bars: BarProfile,
        val beat: Double, val origin: Double, val meter: Int, pitches: HarmonicProfile,
        val lines: SungPhrases.Landmarks,
    ) {
        val chorus = Refrain(edge,vocal,pitches,origin,beat,meter)
        private val n = edge.count
        val last = min(edge.end*.01,edge.frames.toDouble()/RATE)
        val first = edge.first*.01
        val length = edge.frames.toDouble()/RATE
        private val energy = DoubleArray(n+1)
        private val low = DoubleArray(n+1)
        private val high = DoubleArray(n+1)
        private val lead = DoubleArray(n+1)
        init {
            for (k in 0 until n) {
                energy[k+1] = energy[k]+unit(edge.level[k]/edge.ref)
                low[k+1] = low[k]+unit(1.8*edge.bass[k]/edge.ref)
                high[k+1] = high[k]+unit(5.5*edge.air[k]/edge.ref)
                lead[k+1] = lead[k]+vocal.voice(.01*k)
            }
        }
        private fun mean(x: DoubleArray, a: Double, b: Double): Double {
            val from = (a*100).roundToInt().coerceIn(0,n)
            val to = (b*100).roundToInt().coerceIn(from,n)
            return (x[to]-x[from])/max(1,to-from)
        }
        fun singing(a: Double,b: Double) = mean(lead,a,b)
        fun bed(a: Double,b: Double) = mean(energy,a,b)
        fun body(a: Double,b: Double) = mean(low,a,b)

        fun anchor(from: Double,to: Double,incoming: Boolean): List<Boundary> {
            val result = ArrayList<Boundary>()
            val bar = meter*beat
            val start = ceil((max(from,first)-origin)/beat).toInt()
            val end = floor((min(to,last)-origin)/beat).toInt()
            for (i in start..end) {
                val at = origin+i*beat
                fun shift(x: DoubleArray) = mean(x,at,at+bar*1.75)-mean(x,at-bar*1.75,at)
                val levels = shift(energy)
                val bass = shift(low)
                val leadIn = shift(lead)
                val clarity = shift(high)
                val change = unit(.90*abs(levels)+.84*abs(bass)+.79*abs(leadIn)+.55*abs(clarity))
                val attack = if (incoming) vocal.entrance(at,beat) else vocal.release(at,beat)
                val lift = unit(if (incoming) 1.65*levels+bass+.76*leadIn
                    else -.78*levels-.65*bass-1.7*leadIn)
                val cut = min(vocal.voice(at-.16),vocal.voice(at+.10))
                val strength = .25*change+.28*attack+.18*lift+.17*bars.boundary(at)+
                    .12*unit(1.8*GrooveMix.accent(edge,at))-.15*cut
                val phrase = if (incoming) .0 else chorus.at(at)
                val text = if (incoming) .17*lines.entrance(at)+.07*lines.closeTo(at,beat)
                    else .14*lines.closure(at)
                result.add(Boundary(at,strength+.24*phrase+text-.07*lines.cut(at),lift))
            }
            val shortlist = ArrayList<Boundary>()
            for (x in result.sortedByDescending { it.strength }) {
                if (shortlist.none { abs(it.time-x.time)<bar*.72 }) shortlist.add(x)
                if (shortlist.size>=8) break
            }
            // Also check an exposed first word on a quiet opening, and a
            // distinct late entry. Loud hooks must not crowd both out.
            fun add(point: Boundary?) {
                if (point!=null && shortlist.none { abs(it.time-point.time)<beat*.55 }) shortlist.add(point)
            }
            if (incoming) {
                lines.first?.let { phrase ->
                    add(result.minByOrNull { abs(it.time-phrase+.18*beat) })
                }
                add(result.filter { it.time>=first+bar*9 }.maxByOrNull { it.strength })
            }
            // Adjacent beats can exchange order after a small crop or
            // encode. Keep close alternatives for the complete phrase test
            // without expanding the more expensive PCM audition budget.
            if (!incoming || lines.first==null) {
                val extra=result.filter { p ->
                    shortlist.none { abs(it.time-p.time)<beat*.55 } &&
                    shortlist.any { abs(it.time-p.time)<bar*.72 && abs(it.strength-p.strength)<.022 }
                }.sortedByDescending { it.strength }.take(2)
                shortlist.addAll(extra)
            }
            return shortlist
        }

        /** First sustained section after a sparser opening. The pickup may
         * contain a count-in, so do not rely on a perfectly silent intro. */
        fun lift(at: Double): Double {
            val window = meter*beat
            val before = max(first,at-1.45*window)
            if (at-first<window || last-at<1.4*window) return 0.0
            val previous = singing(before,at)
            val next = singing(at,at+window)
            val lead = unit((next-previous-.045)*4.6)*unit((next-.17)*4.2)
            val music = bed(before,at)
            val rise = unit((min(bed(at,at+window),bed(at+window,at+1.45*window))-music-.06)*3.4)
            val continuing = unit(1.4*music)
            return (lead*.52+rise*.48)*continuing
        }

        fun pickup(): Boundary? {
            // An opening hit can follow the grid by a few frames. Keep
            // that pickup instead of discarding one whole beat.
            val start = origin+ceil((max(0.0,first-beat*.25)-origin)/beat)*beat
            var best: Boundary? = null
            for (i in meter*2..meter*8) {
                val at = start+i*beat
                val strength = lift(at)
                if (strength<.30 || strength<=(best?.lift ?: .0)) continue
                best = Boundary(at, .25+.32*strength+.10*bars.boundary(at),strength)
            }
            val sustained = best ?: return null
            // A lift peaks *after* the initial consonant. Include the pickup
            // itself when the preceding beat already carries the new line.
            val prior = sustained.time-beat
            val lift = lift(prior)
            return if (prior>=start+meter*2*beat-.0001 && lift>=.58*sustained.lift)
                Boundary(prior,sustained.strength,sustained.lift) else sustained
        }

        // A distinctive exposed entrance after an instrumental pickup must
        // not disappear under the other singer. Score the complete approach,
        // including any part of B that would have been audible before split.
        fun exposedBefore(at: Double): Double {
            if (at-first<meter*beat) return 0.0
            var t = first+beat*1.5
            var strongest = .0
            while (t<at-beat*.60) {
                val earlier = singing(t-beat*1.8,t)
                val recent = singing(t,min(at,t+beat*2.5))
                val rest = unit((.18-earlier)*6)
                val attack = unit((recent-earlier-.08)*3.25)
                val carried = unit((at-t)/beat-1)
                strongest = max(strongest,rest*attack*carried)
                t+=beat*.5
            }
            return strongest
        }

        /** Count the substantial instrumental bars that still lead into
         * the first vocal. A long silence is cheap. A repeating bass
         * figure deserves at least one audible statement. */
        private val openingBass by lazy {
            val bar = meter*beat
            val start = lines.first ?: return@lazy null
            if (start-first<8*bar || start>last) return@lazy null
            val before=start-6*bar
            val earlier=body(max(first,before-3*bar),before)
            val approach=body(before,start)
            val level=bed(before,start)
            val weight=unit(min(earlier,approach)*3)*unit(level*2.4)
            if (weight<.08) null else start to weight
        }

        fun lostIntro(at: Double): Double {
            val (lead,weight)=openingBass ?: return 0.0
            val bar=meter*beat
            return weight*unit((at-first)/(3*bar))*unit(2-(lead-at)/(4*bar))
        }

        fun lossBefore(at: Double): Double {
            val gap = at-first
            if (gap<=beat) return 0.0
            // Repeated instrumental pickups are much cheaper to omit than
            // several unique sung lines or a complete opening hook.
            val busy = singing(first,at)
            val strong = bed(first,at)
            val cost = unit((gap-beat)/(beat*meter*4))
            val cut = min(vocal.voice(at-.16),vocal.voice(at+.12))
            return cost*(.12+.55*busy+.23*strong)+.10*cut
        }
    }

    class Choice(val route: GrooveMix.Route, val style: Arrangement, val quality: Double,
                 val harmony: Double)

    /** A cue is valuable when a phrase on one side can be accompanied by
     * the other. Silence and an extra eight beats of stacked leads do not
     * provide that opportunity. Apply the same test to the earlier search. */
    fun dialogue(p: GrooveMix.Route, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                 va: PhraseActivity, vb: PhraseActivity): Double {
        val pa = 60.0/p.clock.a
        val pb = 60.0/p.clock.b
        // Enter and leave are on the rendered clock. A single source BPM
        // misplaces the score window when there is a long speed sweep.
        val first = p.clock.beats(p.enter.toDouble()/RATE)-p.split
        val after = minOf((a.end*.01-p.at)/pa,(b.end*.01-p.bt)/pb,
            p.clock.beats(p.leave.toDouble()/RATE)-p.split)
        var words = 0.0
        var beds = 0.0
        var fought = 0.0
        var lost = 0.0
        var beats = 0
        var i = ceil(first*2)*.5
        while (i<after) {
            val ta = p.at+i*pa
            val tb = p.bt+i*pb
            val v = va.voice(ta)
            val w = vb.voice(tb)
            val la = va.bed(ta)
            val lb = vb.bed(tb)
            val active = unit(min(la,lb)*1.7)
            val role = if (i< -p.answerBeats) v*(1-.6*w) else w*(1-.6*v)
            val kit = unit(min(GrooveMix.accent(a,ta),GrooveMix.accent(b,tb))*2)
            words += role*active
            beds += active*(.42+.58*kit)
            fought += v*w
            if (i< -1-p.answerBeats) lost += w
            beats++
            i+=.5
        }
        val cost = unit((p.bt-15)/24)*unit((p.skip+.12*p.bt)/12)
        val exposure = unit((max(0.0,after)-1.5)/3)*unit((-first-1.5)/3)
        // Do not let matched drum attacks buy the right to skip a final
        // verse. A long silent tail is free, an active multi-bar coda is not.
        var remainder = 0.0
        var t = p.at+pa*(if(p.replies!=0) min(12.0,after) else 1.0)
        while (t < a.end*.01) {
            remainder += unit(va.bed(t)*1.9)*(.36+.64*unit(va.voice(t)*3))
            t += pa
        }
        val dropped = unit((remainder-5.0)/15.0)
        val delivery = unit(words/5.0)
        val colliding = unit(fought*4/max(1,beats))
        val pickup = unit(beds/15.0)
        val space = unit(beds*1.8/max(1,beats))
        return .075*(delivery-.45)+.062*(pickup-.56)+.040*(space-.55)-
            .085*(1-exposure)-.065*cost-.036*colliding-.046*unit(lost/12)-.095*dropped
    }

    // A timestamp alone never forces a cut. These costs are applied to
    // *all* shortlisted clocks, not just to newly generated sections.
    fun lineFit(at: Double, bt: Double, a: SungPhrases.Landmarks,
                b: SungPhrases.Landmarks, carry: Double): Double {
        val pickup = b.entrance(bt)
        val resync = b.closeTo(bt,b.beat*1.30)
        val lost = b.omission(bt)
        val close = a.closure(at)
        val bend = max(a.cut(at),b.cut(bt))
        val covered = unit((carry-.15)*1.8)
        return .045*close+.070*pickup+.023*resync-.079*bend-.122*a.refrainLoss(at)-
            .090*lost*(1-.42*resync*covered)-.31*a.lostReturn(at)
    }

    fun find(
        source: AdaptiveMix.Edge, target: AdaptiveMix.Edge,
        va: PhraseActivity, vb: PhraseActivity, ba: BarProfile, bb: BarProfile,
        anchorA: Double, anchorB: Double, ta: Double, tb: Double,
        confidence: Double, jitter: Double, harmony: PairHarmony,
        l: SungPhrases.Landmarks, r: SungPhrases.Landmarks,
    ): Choice? {
        val pa = 60.0/ta
        val pb = 60.0/tb
        val shift = abs(ln(ta/tb))
        if (confidence<.30 || shift>(if (confidence>=.50 && jitter<=.032) .221 else .165) || jitter>.066 || source.count<3000 || target.count<2400) return null
        val meter = if (bb.meter==3 && bb.confidence>=.45) 3 else 4
        val a = Track(source,va,ba,pa,anchorA,meter,harmony.tailProfile,l)
        val b = Track(target,vb,bb,pb,anchorB,meter,harmony.headProfile,r)
        val shared = SharedHook.find(l,r,a.length-30.5,a.last-6*pa)
        val call = shared?.let { Boundary(it.left,.91,.8) }
        val reply = shared?.let { Boundary(it.right,.91,.8) }
        val coda = l.resolution(a.last)?.let { t ->
            val hit = anchorA+round((t-anchorA)/pa)*pa
            if (hit<a.length-30.5 || hit>a.last-1.6*pa || a.bed(hit-4*pa,hit)<.12) null
            else Boundary(hit,.70,.62)
        }
        val turns = a.anchor(a.length-30.5,a.last-2*pa,false)+listOfNotNull(call,coda)
        val entries = b.anchor(b.first+2*meter*pb,min(46.0,b.last-meter*pb),true)+
            listOfNotNull(b.pickup(),reply)
        val entrances = entries.associateWith { b.exposedBefore(it.time) }
        var best: Choice? = null
        val barChoices = intArrayOf(2,4,6,8,10)
        for (change in turns) {
            ensureFusionActive()
            val at = change.time
            val exit = a.length-at
            val early = exit>8.9
            val left = (a.last-at)/pa
            val lostLines = a.singing(at,a.last)
            val refrain = a.chorus.at(at)
            val skipped = a.chorus.lost(at)
            val remaining = a.last-at
            // A strong downbeat just *before* the last repetition otherwise
            // wins because the onset groups are louder there. Keep that cost
            // only while the recording still has a supported final response.
            val unfinished = if (coda==null || change===coda || change===call) .0
                else unit((coda.time-at)/max(1.0,meter*pa))*unit(a.bed(coda.time-4*pa,coda.time)*3.2)
            val runway = l.spaces(at,meter*pa)*unit((a.bed(at-4*meter*pa,at)-.25)*2.1)
            val omitted = unit((remaining-2*meter*pa)/(meter*pa*5))*
                unit(a.bed(at,a.last)*1.75)*(.32+.68*unit(lostLines*3.6))
            val lossA = unit((exit-7)/(meter*pa*6))*(.32+.44*lostLines+.24*a.bed(at,a.last))
            for (entry in entries) {
                // A shared refrain only makes sense as a pair, at this tempo.
                if ((change===call)!=(entry===reply)) continue
                val link = if (change===call) shared else null
                val bt = entry.time
                val lift = .42*change.strength+.58*entry.strength
                if (lift<.065) continue
                val alignment = ba.alignment(bb,at,bt)
                val boundary = va.voice(at-.05)*vb.voice(bt-.06)
                val h = harmony.match(at,bt,pa,pb)
                if (h<-.55) continue
                // A long B pre-roll also needs a long enough delivery interval.
                // Increase only the B-only handle, not the time voices overlap.
                var after = if (link!=null) max(2*meter,ceil(link.extent+1.75).toInt()) else 2*meter
                while (after*min(pa,pb)-(if (early) .50 else .0)<(bt+after*pb)/4.28) after++
                val resume = bt+after*pb
                if (resume>=b.length-.08) continue
                for (bars in barChoices) {
                    val beats = meter*bars
                    val split = 2+beats
                    val first = at-split*pa
                    // A fractional pickup may precede the source by a few
                    // milliseconds after gapless trimming. Keep the downbeat
                    // and resume exactly where they were, opening the input
                    // only once its first real sample has arrived.
                    val rawCue = bt-beats*pb
                    val cue = max(.0,rawCue)
                    if (first<max(.10,a.first) || rawCue< -min(.024,.05*pb) || cue<b.first-.25*pb) continue
                    val total = split+after
                    val hinge = if (shift>.08 && split>total*.61) split else 0
                    val clock = PhraseMix.Clock(ta,tb,total,hinge)
                    if (clock.length>31.94) continue
                    val enter = clock.time(2.0+(cue-rawCue)/pb)
                    val leaveBeat = minOf(after-1.0,left-.18,if (link!=null) 16.0 else 3.0*meter)
                    val leave = clock.time(split+leaveBeat)
                    val seconds = leave-enter
                    // An isolated pickup under a long departing verse is still
                    // a fade if the two records meet for just the final word.
                    // A final sung repeat has a known phrase ending. It
                    // needs a short release, not another full bar of A in B.
                    val closing = change===coda && r.entrance(bt)>.50 && beats>=2*meter
                    val release = if (closing) 1.45 else max(2.0,beats*.16)
                    if (seconds !in 5.5..28.45 || leaveBeat<release || split>88 ||
                        a.length-first>4.65*(clock.time(split.toDouble())+.30)) continue
                    val end = floor(leaveBeat).toInt()
                    var power = .015
                    var common = 0.0
                    var clash = 0.0
                    var layers = 0.0
                    var foundation = 0.0
                    var vacant = 0.0
                    for (j in -beats until end) {
                        val l = at+j*pa
                        val r = bt+j*pb
                        val x = GrooveMix.accent(source,l)
                        val y = GrooveMix.accent(target,r)
                        common += 2*x*y
                        power += x*x+y*y
                        val lv = a.singing(l,l+pa)
                        val rv = b.singing(r,r+pb)
                        val la = a.bed(l,l+pa)
                        val rb = b.bed(r,r+pb)
                        clash += lv*rv
                        layers += if (j<0) lv*rb*(1-rv) else rv*la*(1-lv)
                        foundation += min(la,rb)
                        vacant += unit((.34-max(la,rb))/.30)
                    }
                    val steps = beats+end
                    val fit = common/power
                    val bed = foundation/steps
                    if (bed<.105 || fit<.19 || vacant/steps>.15) continue
                    val conflict = unit(2.2*clash/steps)
                    val cross = unit(layers/steps*3.2)
                    val cost = b.lossBefore(cue)
                    val before = a.body(at-2*pa*meter,at)
                    val next = b.body(bt,bt+2*pb*meter)
                    val balance = 1-unit(abs(before-next)*1.8)
                    val support = unit(bed*1.8)
                    val shape = unit(.26+.85*lift+.16*entry.lift+.10*alignment)
                    val pre = harmony.match(at-beats*pa*.57,bt-beats*pb*.57,pa,pb)
                    val key = .58*h+.42*pre
                    val quality = MixScoring.quality(confidence,fit,shape,alignment,key,
                        support,conflict,boundary,ta/tb,0.0)
                    val musical = .32*shape+.24*cross+.18*balance+.16*support+.10*(1-conflict)
                    val skip = max(0.0,cue-b.first)
                    val costA = (.14*lossA*(1-.48*change.lift)+.22*skipped+.13*omitted)*
                        (if (link==null) 1.0 else .10)
                    val hiddenLead = b.singing(cue,bt)*unit((beats-meter)/(meter*4.0))
                    val lateSwitch = unit((beats/(end+beats.toDouble())-.70)/.23)
                    // Even a short omission matters when the first attack
                    // is a clean, exposed pickup. Keep quiet pre-roll cheap.
                    val firstAttack = unit(skip/pb)*b.bed(b.first,min(cue,b.first+pb))
                    val exposed = entrances.getValue(entry)
                    val answered = unit(b.singing(cue,bt)*3.2)*(1-conflict)
                    val fullLead = if (runway>.20) r.leadIn(cue,bt,l,at)*runway else .0
                    val costB = .19*cost+.018*unit(skip/30)*(1-entry.lift)+.032*firstAttack+
                        (if(r.first==null) .045 else .102)*exposed*(1-.78*answered)+
                        .18*hiddenLead*(1-fullLead)+.055*lateSwitch*(1-cross)+
                        (if (link==null) .109*b.lostIntro(cue) else .0)
                    val exchange = unit((left-1.0)/(if (closing) 1.6 else 4.0))*unit((beats-3.0)/7.0)
                    val block = unit(1-skip/(2.0*pb))
                    val onset = max(b.lift(bt),min(b.lift(bt+pb),b.lift(bt)*1.60))
                    val firstLine = onset*block*(1-.63*conflict)*exchange
                    val pickup = r.first
                    val response = if (fullLead>.42 && pickup!=null) (bt-pickup)/pb else .0
                    val lyric = lineFit(at,bt-response*pb,l,r,cross)
                    // Prefer a sustained complementary part to inferred
                    // centre-channel activity. A bright keyboard or pluck
                    // can score as a voice, particularly on a quiet intro.
                    val overlap = (min(.69,cross)-.40)*(.075+.067*unit(.5+key))
                    // If A leaves several bars of accompaniment free, a
                    // sung section of B can take the foreground *before*
                    // the title turns. Reward the material presented, not
                    // distance into B. Charge missing openings separately.
                    val space = if (runway>0 && pickup!=null && beats>=meter*3) {
                        val front = r.occupancy(max(cue,bt-4*meter*pb),bt)
                        val loss = unit((cue-pickup)/(4*meter*pb))
                        val breath = 1-r.occupancy(bt-.5*pb,bt+1.5*pb)
                        val holes = 1-l.occupancy(at-3*meter*pa,at)
                        val breakIn = unit((bt-pickup)/(4*meter*pb))
                        val pulse = unit((fit-.20)*2.1)*(.75+.25*max(.0,key))
                        runway*unit(holes*1.45)*unit(front*1.32)*breakIn*
                            (.78+.22*breath)*(.75+.25*pulse)*(1-.73*loss)
                    } else .0
                    val hook = min(1.0,refrain)*(.56+.44*unit(.85-refrain))
                    val grade = unit(.65*quality+.35*musical +.068*unit((seconds-5)/9)-.08*(1-exchange)+
                        .175*firstLine+.18*hook*(.55+.45*support)+overlap-
                        costA-costB-.118*unfinished-.09*vacant/steps-.08*unit((jitter-.018)/.032)+
                        .66*lyric-.035*unit((shift-.155)/.06)+.27*space+.135*fullLead+
                        .21*(link?.trust ?: .0)+(if (closing) .175*support*r.entrance(bt) else .0))
                    if (best!=null && best.quality>=grade) continue
                    val style = when {
                        response>0.0 -> Arrangement.LEAD
                        conflict>.35 || cross>.46 -> Arrangement.LEAD
                        key<-.12 || (balance>.7 && fit>.59) -> Arrangement.RHYTHM
                        key>.29 -> Arrangement.MELODY
                        else -> Arrangement.BALANCED
                    }
                    val route = GrooveMix.Route(frame(first),frame(resume),frame(clock.length),frame(enter),
                        frame(leave),split,clock,conflict,grade,fit,bed,boundary,at,bt,
                        alignment,shape,skip,early,section=true,answerBeats=response,replies=link?.replies ?: 0,coda=closing)
                    best = Choice(route,style,grade,key)
                }
            }
        }
        return best
    }
}
