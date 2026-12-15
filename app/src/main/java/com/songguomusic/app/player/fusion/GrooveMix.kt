package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * A shared, continuous beat clock for two different recordings. No repeated phrase
 * or preselected cue is required. Only the decoded tail and pickup are inspected.
 */
internal object GrooveMix {
    private const val RATE = TransitionEngine.RATE
    private fun frame(t: Double) = (t * RATE).roundToInt()
    private fun unit(t: Double) = t.coerceIn(0.0, 1.0)
    private fun ease(t: Double) = unit(t).let { it * it * (3.0 - 2.0 * it) }
    private fun hop(t: Double) = (t * 100).roundToInt()

    internal data class Route(
        val first: Int, val resume: Int, val frames: Int, val enter: Int, val leave: Int,
        val split: Int, val clock: PhraseMix.Clock, val conflict: Double, val score: Double,
        val fit: Double, val bed: Double, val boundary: Double, val at: Double, val bt: Double,
        val alignment: Double, val structure: Double, val skip: Double, val early: Boolean = false,
        val section: Boolean = false, val answerBeats: Double = 0.0, val replies: Int = 0, val coda: Boolean = false,
        val refrain: Boolean = false, val runway: Boolean = false, val opening: Boolean = false,
        val cadence: Boolean = false, val sentence: Boolean = false, val releaseTail: Boolean = false,
        val pickupMeter: Int = 0, val shortPickup: Boolean = false, val directMeter: Int = 0,
    )

    private class Ranked(
        val route: Route, val arrangement: Arrangement, val score: Double,
        val harmony: Double, val meterA: Int, val meterB: Int, val grid: String,
    )

    internal fun grid(edge: AdaptiveMix.Edge, tail: Boolean): Groove? {
        val lo = edge.first / 100.0
        val hi = min(edge.end / 100.0, edge.frames.toDouble() / RATE)
        val range = min(27.0, hi - lo)
        if (range < 7.0) return null
        fun detect(n: Double) = if (tail) GrooveGrid.detect(edge.pcm, hi-n, hi)
            else GrooveGrid.detect(edge.pcm, lo, lo+n)
        val span = detect(range)
        if (span != null && span.confidence >= .55) return span
        val near = if (range >= 17) detect(14.0) else null
        val winner = if (near != null && (span == null || near.confidence > span.confidence)) near else span
        return winner?.takeIf { it.confidence >= .30 && it.matchedBeats >= 6 }
    }

    // Match the accent pattern as well as tempo. Moving a pickup by one beat
    // changes which kicks and backbeats meet, even with perfect BPM estimates.
    internal fun accent(e: AdaptiveMix.Edge, sec: Double): Double {
        val i = hop(sec)
        var score = 0.0
        for (k in max(0,i-3)..min(e.count-1,i+5)) {
            score = max(score, e.accent[k] + .25 * min(1.0, e.bass[k] / e.ref))
        }
        return score
    }

    internal class Landing(val time: Double, val strength: Double)

    /**
     * Find a sustained entry of percussion and bass. Look one four-bar
     * phrase back for a lighter bed that can carry the end of the first
     * record. A single loud snare, or silence, is not a section change.
     */
    internal fun landing(edge: AdaptiveMix.Edge, anchor: Double, beat: Double, meter: Int = 4): Landing? {
        val prefix = DoubleArray(edge.count+1)
        for (i in 0 until edge.count) {
            prefix[i+1] = prefix[i] + .65*unit(edge.level[i]/edge.ref) + .35*unit(1.15*edge.bass[i]/edge.ref)
        }
        fun level(start: Double, end: Double): Double {
            val i = hop(start).coerceIn(0,edge.count)
            val j = hop(end).coerceIn(i,edge.count)
            return (prefix[j]-prefix[i])/max(1,j-i)
        }
        var lift = .17
        var result: Landing? = null
        val bar = meter*beat
        var t = anchor+ceil((max(8.0,4*bar)-anchor)/beat)*beat
        while (t+4*bar <= edge.end*.01) {
            val before = level(t-3*bar,t)
            val after = level(t,t+3*bar)
            val held = level(t+3*bar,t+4*bar)
            val near = level(t-2*beat,t)
            val change = (.70*(after-before)+.25*(after-near)+.05*(held-before))*unit(after/.60)
            if (change > lift && before > .09 && held > before+.055 && after > before+.13) {
                lift = change
                result = Landing(t-4*bar,unit((change-.14)/.115))
            }
            t += beat
        }
        return result
    }

    private fun place(a: AdaptiveMix.Edge, b: AdaptiveMix.Edge, x: Groove, y: Groove,
                      va: PhraseActivity, vb: PhraseActivity, late: Boolean, harmony: PairHarmony,
                      grid: String, pool: MutableList<Ranked>, detailed: Boolean) {
        val aEnd = min(a.end / 100.0, a.frames.toDouble() / RATE)
        val bStart = b.first / 100.0
        val trailing = a.frames.toDouble() / RATE - aEnd
        if (trailing > 7.3 || bStart > 6.0) return
        val confidence = min(x.confidence, y.confidence)
        // A half-time snare and a double-time hi-hat may describe the same pulse.
        val (ta,tb) = PulseRelation.normal(x.bpm,y.bpm) ?: return
        val change = max(ta/tb,tb/ta) - 1.0
        if (change > .245 || (change > .16 && confidence < .46)) return
        val pa = 60 / ta
        val pb = 60 / tb
        // Halving a double-time BPM leaves a 50% chance that anchorSec sits on
        // an offbeat; compare both phases against measured beat accents + bass.
        fun alignHalfTime(edge: AdaptiveMix.Edge, anchor: Double, period: Double, halved: Boolean, lo: Double, hi: Double): Double {
            if (!halved) return anchor
            fun score(origin: Double): Double {
                var t = origin + ceil((lo - origin) / period) * period
                var sum = 0.0
                var hits = 0
                while (t < hi) {
                    sum += accent(edge, t)
                    hits++
                    t += period
                }
                return if (hits > 0) sum / hits else 0.0
            }
            return if (score(anchor + .5 * period) > score(anchor) * 1.06) anchor + .5 * period else anchor
        }
        val anchorA = alignHalfTime(a, x.anchorSec, pa, ta < x.bpm * .75, max(a.first * .01, aEnd - 24.0), aEnd)
        val anchorB = alignHalfTime(b, y.anchorSec, pb, tb < y.bpm * .75, bStart, min(b.end * .01, bStart + 24.0))
        val beat0 = anchorB + ceil((bStart-anchorB)/pb) * pb
        val barA = BarPhrases.analyze(a,anchorA,pa)
        val barB = BarPhrases.analyze(b,anchorB,pb)
        val meter = if (barB.meter == 3 && barB.confidence >= .45) 3 else 4
        val landing = landing(b,beat0,pb,meter)
        // Leave two bars for an intro when the lift points to its first beat.
        val targetBeat = if (landing == null) Double.MAX_VALUE
            else if (landing.time-bStart < 3*pb) landing.time+2*meter*pb else landing.time
        val lastA = anchorA + round((aEnd-anchorA)/pa)*pa
        val enterBeat = 3
        val firstBeat = enterBeat - (beat0-bStart)/pb
        // Stable, near-identical tempos can carry a longer instrumental
        // underlay. Sustained displacement or uncertain bar phase still limit it.
        val locked = if (detailed) unit((.055-change)/.045) *
            unit((confidence-.36)/.14) * unit((.044-max(x.jitterSec,y.jitterSec))/.022) else 0.0
        // With a sparse instrumental opening, compare four complete bars
        // against shorter lifts. A vocal entry already in progress, or a
        // full drum kit on the first beats, reduces this preference.
        val pickup = if (locked>0 && !late) {
            val n = meter*4*2
            var busy = 0.0
            for (j in 0 until n) {
                val time = beat0+(j+.33)*pb*.5
                val at = hop(time).coerceIn(0,b.count-1)
                busy += .5*vb.voice(time)+.5*unit(2.0*b.bass[at]/b.ref)
            }
            locked*unit((.70-busy/n)/.45)
        } else 0.0
        val maxSeconds = when {
            locked>.34 -> 16.0+8.0*locked
            confidence < .40 -> 10.0
            confidence < .54 || max(x.jitterSec,y.jitterSec) > .018 ->
                if (detailed && confidence>=.45 && change<.14) 20.5 else 16.0
            else -> 28.5
        }
        val headSeconds = b.frames.toDouble()/RATE
        val limit = min(39.0,headSeconds*.64)
        // One finalist per four-beat cue group, two bars of duration and
        // half-bar phase. Later pickups must justify skipping the opening.
        val lastCue = floor(limit / pb).toInt()
        val spanGroups = 72/(meter*2)+1
        val shortlist = arrayOfNulls<Route>((lastCue/meter+1)*spanGroups*2)
        val earliest = if (late) ceil(14/pb).toInt() else 0
        val latestCue = if (late) lastCue else min(lastCue,floor(15/pb).toInt())
        for (span in 8..min(72, (maxSeconds / pa).roundToInt()+2)) {
            ensureFusionActive()
            val anchorA = lastA - span*pa
            val start = anchorA - enterBeat*pa
            if (start < .09 || start < a.first / 100.0) continue
            val endBeat = (aEnd-start)/pa
            val latest = ceil((a.frames.toDouble()/RATE - 8.70 - start) / pa).toInt()
            val base = firstBeat + (endBeat-firstBeat)*.54
            val center = max(latest,(base/2).roundToInt()*2)
            val maxBeats = floor(31.9*(ta+tb)/120).toInt()
            val dryEnd = ceil(endBeat).toInt()+3
            for (shift in earliest..latestCue) {
                val skip = shift*pb
                val anchorB = beat0 + skip
                val capacity = min(floor((headSeconds-anchorB-.04)/pb).toInt()+enterBeat, maxBeats)
                if (capacity < endBeat+.45) break
                var same = 0.0
                var norm = 0.0
                var clash = 0.0
                var quiet = 0.0
                var support = 0.0
                for (k in 0 until span) {
                    val at = anchorA + k*pa
                    val bt = anchorB + k*pb
                    val l = accent(a,at)
                    val r = accent(b,bt)
                    same += 2*l*r
                    norm += l*l+r*r
                    // Sample inside beats too, where vowels outlast the drum hit.
                    val av = va.voice(at+.30*pa)
                    val bv = vb.voice(bt+.30*pb)
                    clash += av*bv
                    val la = va.bed(at+.16*pa)
                    val lb = vb.bed(bt+.16*pb)
                    quiet += 1-max(la,lb)
                    support += min(la,lb)
                }
                val conflict = (clash/span*2.2).coerceAtMost(1.0)
                val fit = same / (norm+.01)
                val entry = accent(a,anchorA) * accent(b,anchorB)
                val cut = if (shift == 0) 0.0 else vb.voice(anchorB-.16) * vb.voice(anchorB+.10)
                val alignment = 1.25*fit + .26*entry + .25*support/span - .65*quiet/span -
                    .86*conflict - .55*cut - (if (shift == 0) 0.0 else .19 + .014*skip) +
                    (if (span%meter==0) .09 else 0.0) +
                    (if (shift%meter==0) .045 else 0.0)
                for (split in max(latest,center-4)..min(center+4,88)) {
                    if (split <= firstBeat+1.75 || split >= endBeat-.45) continue
                    val at = start + split*pa
                    val bt = anchorB + (split-enterBeat)*pb
                    val line = vb.entrance(bt,pb)
                    val release = va.release(at,pa)
                    val distance = abs(bt-targetBeat)/pb
                    val phrase = if (distance < 5) (landing?.strength ?: 0.0)*exp(-.21*distance*distance) else 0.0
                    if (skip > 14 && (phrase < .4 || confidence < .38 || vb.bed(bt) < .10)) continue
                    val boundary = va.voice(at-.05)*vb.voice(bt-.08)
                    val bars = barA.alignment(barB,at,bt)
                    val edge = .5*(barA.boundary(at)+barB.boundary(bt))
                    // Media3 reads the complete original periods. Keep decoder
                    // demand bounded, even when the selected phrase starts late.
                    var total = min(capacity, max(dryEnd, split+3))
                    // On a long, asymmetric pickup a uniform ramp reaches the
                    // second tempo too early. Let the handover divide the
                    // tempo difference in half and meet with no rate jump.
                    val hinge = if (detailed && change>.14 && confidence>=.46 &&
                        span*pa>=13.0 && split*3>=total*2 && total-split>=8) split else 0
                    var clock = PhraseMix.Clock(ta,tb,total,hinge)
                    var resume = anchorB + (total-enterBeat)*pb
                    while (total < capacity && clock.length-clock.time(split.toDouble()) < resume/4.18) {
                        total++
                        clock = PhraseMix.Clock(ta,tb,total,hinge)
                        resume = anchorB + (total-enterBeat)*pb
                    }
                    if (clock.length-clock.time(split.toDouble()) < max(.95,resume/4.18)) continue
                    val enter = clock.time(firstBeat)
                    val leave = clock.time(endBeat)
                    val overlap = leave-enter
                    if (overlap !in 4.0..maxSeconds || clock.length > 31.95 || resume >= headSeconds) continue
                    val target = max(6.0,maxSeconds*(1-.36*conflict))
                    // With a stable shared pulse, let the first complete
                    // instrumental phrase land before handing the title over.
                    val intro = if (locked>0 && shift==0) {
                        val barsIn = (bt-beat0)/(meter*pb)
                        (locked+pickup)*exp(-.92*(barsIn-4.0).pow(2))*(1-.64*conflict)
                    } else 0.0
                    val score = alignment + .16*accent(b,bt) + 1.42*intro + 1.18*line + .72*release +
                        2.58*phrase + .43*bars + .12*edge -
                        .75*boundary - .035*abs(split-center) - .96*((overlap-target)/target).pow(2) +
                        .46*overlap/maxSeconds + .22*confidence
                    val slot = ((shift/meter)*spanGroups+span/(2*meter))*2+(split/2)%2
                    if (score > (shortlist[slot]?.score ?: Double.NEGATIVE_INFINITY)) {
                        shortlist[slot] = Route(frame(start),frame(resume),frame(clock.length),frame(enter),
                            frame(leave),split,clock,conflict,score,fit,support/span,boundary,at,bt,
                            bars,unit(.33+.50*phrase+.28*line+.16*release+.18*edge-.25*cut),skip)
                    }
                }
            }
        }
        for (route in shortlist) {
            if (route == null) continue
            ensureFusionActive()
            val h = harmony.match(route.at,route.bt,pa,pb)
            for (style in Arrangement.entries) {
                val score = route.score + MixScoring.adjustment(style,h,route.conflict,route.fit,
                    route.bed,route.boundary) - if (late) .09 else 0.0
                val quality = MixScoring.quality(confidence,route.fit,route.structure,route.alignment,h,
                    route.bed,route.conflict,route.boundary,ta/tb,route.skip)
                // Local placement evidence (including cue cost) is meaningful
                // within this grid only. Bound it before comparing routes.
                val seconds = (route.leave-route.enter).toDouble()/RATE
                val breathingRoom = if (detailed && change<.16) {
                    val long = unit((seconds-6.0)/10.0)
                    val barsIn = (route.bt-beat0)/(meter*pb)
                    val intro = if (route.skip==0.0) exp(-1.48*(barsIn-4.0).pow(2)) else 0.0
                    (.046*long+(.067*locked+.091*pickup)*intro)*(1-.5*route.conflict)*(.68+.32*route.bed)
                } else 0.0
                val grade = unit(.81*quality + .19*unit((score+.15)/4.8)+breathingRoom)
                pool.add(Ranked(route,style,grade,h,barA.meter,barB.meter,grid))
            }
        }
    }

    fun render(a: FloatArray, b: FloatArray, offsetSec: Double, durationUs: Long, report: (String) -> Unit = {}): FusionOffer? =
        MixEdges.read(a,b)?.let { edges ->
            prepare(edges,offsetSec,durationUs,PairHarmony(a,b),false,report=report).firstOrNull()?.render?.invoke()
        }

    fun prepare(edges: MixEdges, offsetSec: Double, durationUs: Long,
                harmony: PairHarmony, detailed: Boolean, allowEarly: Boolean = true,
                sungA: SungPhrases = SungPhrases.NONE, sungB: SungPhrases = SungPhrases.NONE,
                report: (String) -> Unit): List<MixCandidate> {
        val tail = edges.tail
        val head = edges.head
        val b = head.pcm
        val detected = grid(tail,true)
        val y = grid(head,false)
        fun label(g: Groove?) = g?.let { "${(it.bpm*10).roundToInt()}@${(it.confidence*100).roundToInt()}" } ?: "na"
        report("${label(detected)}-${label(y)}")
        if (detected == null) return emptyList()
        val later = if (head.count >= 4000) GrooveGrid.detect(b, 24.0, min(53.5,head.frames.toDouble()/RATE))
            ?.takeIf { it.confidence >= .38 && it.matchedBeats >= 8 } else null
        if (y == null && later == null) return emptyList()
        if ((tail.frames.toDouble()/RATE-tail.end*.01) > 7.3 || head.first > 600) return emptyList()
        val relation = if (detailed && y!=null) PulseRelation.alternate(tail,head,detected,y) else null
        val x = relation?.grid ?: detected
        val voiceA = VocalSplit.analyze(tail.pcm)
        val voiceB = VocalSplit.analyze(b)
        val va = PhraseActivity(tail,voiceA)
        val vb = PhraseActivity(head,voiceB)
        fun linesA(bpm: Double) = sungA.align(offsetSec,tail.frames.toDouble()/RATE,60/bpm,va::voice)
        fun linesB(bpm: Double) = sungB.align(0.0,head.frames.toDouble()/RATE,60/bpm,vb::voice)
        val pool = ArrayList<Ranked>()
        if (y != null) place(tail,head,x,y,va,vb,false,harmony,"${label(x)}-${label(y)}",pool,detailed)
        if (later != null) place(tail,head,x,later,va,vb,true,harmony,"${label(x)}-${label(later)}",pool,detailed)
        pool.sortByDescending { it.score }
        val alternative = pool.firstOrNull()?.let { otherHalf(it,tail,head,va,vb,harmony) }
        val offbeats = ArrayList<Ranked>(2)
        val early = if (allowEarly && detailed) (alternative ?: pool.firstOrNull())?.let {
            earlyPhrase(it,tail,head,va,vb,harmony,offbeats)
        } else null
        if (early!=null) {
            pool.add(0,early)
            // Let the render distinguish the two eighth-note phases in
            // a fast ramp, even when their transient scores are close.
            val rival = offbeats.filter { it!==early }.maxByOrNull { it.score }
            if (rival!=null && rival.score>=early.score-.12) {
                val score = early.score+.12*(rival.score-early.score)
                pool.add(1,Ranked(rival.route,rival.arrangement,score,rival.harmony,
                    rival.meterA,rival.meterB,rival.grid))
            }
        } else if (alternative!=null) pool.add(1,alternative)
        // Let an earlier resolution and a later pickup face the previous
        // finalists. Keep a successful repeated-phrase treatment intact.
        if (detailed && allowEarly) {
            val sections = listOfNotNull(y,later).mapNotNull { grid ->
                val rates = PulseRelation.normal(x.bpm,grid.bpm) ?: return@mapNotNull null
                val left = BarPhrases.analyze(tail,x.anchorSec,60/rates.first)
                val right = BarPhrases.analyze(head,grid.anchorSec,60/rates.second)
                val cue = SectionSearch.find(tail,head,va,vb,left,right,x.anchorSec,grid.anchorSec,
                    rates.first,rates.second,min(x.confidence,grid.confidence),
                    max(x.jitterSec,grid.jitterSec),harmony,linesA(rates.first),linesB(rates.second)) ?: return@mapNotNull null
                Ranked(cue.route,cue.style,cue.quality,cue.harmony,left.meter,right.meter,
                    "${label(x)}-${label(grid)}")
            }
            val section = sections.maxByOrNull { it.score }
            if (section!=null) {
                // Keep the paired early and tail clocks together. They are
                // the two versions of one cue. The judge sorts by score and
                // may choose the independent section ahead of either.
                val position = when {
                    early!=null -> 2
                    pool.isEmpty() || section.score>pool[0].score -> 0
                    else -> 1
                }
                pool.add(min(position,pool.size),section)
            }
        }
        // Compare a later statement with the same incoming cue. A subdued
        // instrumental opening can also sit under an instrumental ending
        // for a phrase before the new lead appears. Both alternatives must
        // survive the same rendered-PCM judge as the original plans.
        if (allowEarly && detailed && pool.isNotEmpty()) {
            val first = pool.first()
            val ending = if (early!=null) lastStatement(early,tail,head,va,vb,harmony,
                linesA(early.route.clock.a)) else null
            val open = if (ending==null) pool.take(3).firstNotNullOfOrNull { item ->
                runway(item,tail,head,va,vb,harmony,linesA(item.route.clock.a),linesB(item.route.clock.b))
                    ?.let { item to it }
            } else null
            val option = ending ?: open?.second
            if (option!=null) {
                pool.add(if (option.score>first.score) 0 else 1,option)
                // Keep the unshifted parent audible in the audition pool.
                // Don't let two near-identical groove variants push it out.
                val original = open?.first ?: early
                if (original!=null && pool.indexOf(original)>2) {
                    pool.remove(original)
                    pool.add(2,original)
                }
            }
        }
        // Reorder *before* truncation. Penalizing the final score alone
        // cannot recover a complete ending if all three auditions omit it.
        if (detailed && sungA.present && pool.any { it.route.early }) {
            val ending = linesA(pool.first().route.clock.a)
            if (pool.any { it.route.early && ending.lostReturn(it.route.at)>.4 }) {
                pool.sortBy { if (it.route.replies!=0) .0 else ending.lostReturn(it.route.at) }
            }
        }
        // A safe tail can still enter halfway through the next singer's
        // second line. Offer a phase-preserving earlier vocal pickup on the
        // same outgoing clock. Recheck the real harmony, drums and support.
        if (detailed && allowEarly && sungB.present && pool.isNotEmpty()) {
            val first=pool.first()
            val p=first.route
            if (!p.early && !p.section && !p.refrain && p.replies==0 && !p.clock.hinged &&
                p.answerBeats==0.0 && linesA(p.clock.a).lostReturn(p.at)==.0) {
                val lines=linesB(p.clock.b)
                val meter=if(first.meterB==3) 3 else 4
                val advance=lines.openingBars(p.bt,meter)
                if (advance!=null) {
                    val move=advance*60/p.clock.b
                    val enter=p.clock.beats(p.enter.toDouble()/RATE)
                    val pickup=p.bt-move-(p.split-enter)*60/p.clock.b
                    if (pickup>=max(.19,head.first*.01-.05)) {
                        val earlier=p.copy(bt=p.bt-move,resume=p.resume-frame(move),skip=max(.0,p.skip-move),
                            opening=true)
                        recheck(first,earlier,tail,head,va,vb,harmony)?.let { option ->
                            pool.add(if (option.score>first.score) 0 else 1,option)
                        }
                    }
                }
            }
        }
        // Use acoustic closure in the absence of timed line endings.
        // Compare the displaced and original cue using both rendered PCM buffers.
        if (detailed && allowEarly && !sungA.present) {
            val closing=pool.take(3).firstNotNullOfOrNull { item ->
                (if (item.route.section) closingBar(item,tail,head,va,vb,harmony)
                    else finalLine(item,tail,head,va,vb,harmony))?.let { item to it }
            } ?: pool.take(3).firstNotNullOfOrNull { item ->
                finalLine(item,tail,head,va,vb,harmony,pickup=true)?.let { item to it }
            }
            if (closing!=null) {
                pool.remove(closing.first)
                pool.add(0,closing.first)
                pool.add(0,closing.second)
            }
        }
        if (detailed && allowEarly && sungA.present && sungB.present &&
            pool.take(3).none { it.route.replies!=0 || it.route.opening || it.route.runway || it.route.coda }) {
            val complete=pool.take(3).mapNotNull { item ->
                sentence(item,tail,head,va,vb,harmony,linesA(item.route.clock.a),
                    linesB(item.route.clock.b))?.let { item to it }
            }.maxByOrNull { it.second.score }
            if (complete!=null && !betterReply(complete.second,pool.take(3),tail.end*.01,::linesA,::linesB)) {
                val base=pool.take(3).maxBy { it.score }
                pool.remove(base)
                pool.add(0,base)
                val section=pool.take(4).firstOrNull { it.route.section }
                if (section!=null && section!==base) {
                    pool.remove(section)
                    pool.add(1,section)
                }
                pool.add(0,complete.second)
            }
        }
        val selected = ArrayList<Ranked>(3)
        val result = ArrayList<MixCandidate>(3)
        for (pick in pool) {
            val p = pick.route
            // Keep different musical hypotheses, not four versions of a
            // nearly identical clock. Always allow a different arrangement.
            if (!p.early && pick!==alternative && selected.any { it.arrangement == pick.arrangement &&
                    abs(it.route.bt-p.bt) < 1.25 && abs(it.route.first-p.first) < 2*RATE }) continue
            val t = FusionTimeline(((offsetSec + p.first.toDouble()/RATE)*1e6).roundToLong(),durationUs,
                p.resume*1_000_000L/RATE,p.frames*1_000_000L/RATE,p.clock.a,p.clock.b,p.split,hinged=p.clock.hinged,early=p.early)
            if (!t.valid) continue
            val pulse = if (relation==null) "" else "group${relation.outgoing}x${relation.incoming}-"
            val name = pulse+(if (p.shortPickup) "pickup-" else if (p.pickupMeter>0) "anticipate-" else if (p.sentence) "sentence-" else if (p.cadence) "cadence-" else if (p.opening) "opening-" else if (p.refrain) "refrain-"
                else if (p.runway && p.coda) "lift-"
                else if (p.runway) "runway-"
                else if (p.replies!=0) "hook-" else if (p.coda) "coda-"
                else if (p.answerBeats>0) "answer-" else if (p.section) "phrase-" else "")+
                pick.arrangement.name.lowercase()
            val fit = if (detailed && allowEarly) SectionSearch.dialogue(p,tail,head,va,vb) else 0.0
            // An instrumental lead-in has a future vocal entrance. Check
            // that actual phrase, independently of the on-screen pivot.
            val vocalCue = if (p.coda && p.runway) p.bt+2*(if (pick.meterB==3) 3 else 4)*60/p.clock.b
                else p.bt-p.answerBeats*60/p.clock.b
            val lyrics = if (detailed && allowEarly && (sungA.present || sungB.present))
                SectionSearch.lineFit(p.at,vocalCue,
                    linesA(p.clock.a),linesB(p.clock.b),p.bed) else .0
            val lost=if (detailed && allowEarly && sungA.present && sungB.present &&
                !p.refrain && !p.coda && !p.runway && p.replies==0 && p.answerBeats==.0) {
                val left=linesA(p.clock.a)
                val last=left.finalCall(tail.end*.01)
                val advance=if (last!=null && last>p.at) last-p.at else .0
                if (advance>.0 && advance<=15) {
                    val exposure=left.occupancy(p.at,p.at+advance)
                    val feasible=pool.take(3).any { it.route.sentence && !it.route.shortPickup && it.route.at>=p.at+advance-.6*left.beat }
                    if (feasible) .14*unit((advance/left.beat-.7)/3)*unit(exposure/.45) else .0
                } else .0
            } else .0
            // Discount an audible collision only when another measured
            // route can keep the line AND reduce competing lead activity.
            val collision=if (!sungA.present && p.section && !p.cadence && p.conflict>.30 && !p.early &&
                pool.take(3).any { it.route.cadence && it.route.at>p.at+3*60/p.clock.a &&
                    it.route.conflict<p.conflict-.13 }) .084*unit((p.conflict-.24)/.16) else .0
            // The first use of B may precede the title change by several
            // bars. Only penalise words lost even at this earlier point.
            val missing=if (detailed && allowEarly && sungB.present && !p.refrain && p.replies==0) {
                val source=p.bt+(p.clock.beats(p.enter.toDouble()/RATE)-p.split)*60/p.clock.b
                val entry=linesB(p.clock.b)
                val first=entry.firstCall()
                val complete=first!=null && first<2.15 && source>first+.22 && pool.take(3).any {
                    val q=it.route
                    q.sentence && q.directMeter>0 &&
                        q.bt+(q.clock.beats(q.enter.toDouble()/RATE)-q.split)*60/q.clock.b<=first
                }
                max(.215*entry.missedVerse(source),if (complete) .074*entry.omission(source) else .0)
            } else .0
            val choice = MixChoice(name,unit(pick.score+fit+lyrics-lost-collision-missing),pool.size,
                harmony.keys(p.at,p.bt),pick.harmony,p.alignment,pick.meterA,pick.meterB)
            result.add(MixCandidate(choice,"groove",pick.grid) {
                render(tail,head,voiceA,voiceB,p,t,pick.arrangement,pick.harmony)
            })
            selected.add(pick)
            if (result.size==3 || (alternative!=null && offbeats.size<2 && result.size==2 &&
                    selected.none { it.route.section })) break
        }
        return result
    }

    // Give the last complete phrase a chance against the short tail. The
    // outgoing pulse is projected back from the detected grid, then checked
    // against the actual earlier audio. The incoming downbeat stays anchored.
    /** Remeasure the actual two records after shifting a phrase. Sharing a
     * lyric or a nominal tempo never excuses a different chord or a new
     * foreground collision. */
    private fun recheck(original: Ranked, p: Route, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                        va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony): Ranked? {
        val pa=60/p.clock.a
        val pb=60/p.clock.b
        val first=ceil(p.clock.beats(p.enter.toDouble()/RATE)-p.split-.001).toInt()
        // Score only the shared music. One beat of recorded decay
        // after an exposed final word can be present in the printed mix.
        val audible=if (p.sentence || p.cadence && !p.section) (a.end*.01-p.at-.12)/pa else Double.POSITIVE_INFINITY
        val last=floor(min(audible,p.clock.beats(p.leave.toDouble()/RATE)-p.split+.001)).toInt()
        if (last-first<(if (p.sentence) 5 else 7) || p.at+last*pa+.10>=a.end*.01 || p.bt+first*pb<-.001) return null
        var total=.01
        var shared=.0
        var clash=.0
        var weight=.0
        for (k in first..last) {
            val x=p.at+k*pa
            val y=p.bt+k*pb
            val s=accent(a,x)
            val t=accent(b,y)
            shared+=2*s*t
            total+=s*s+t*t
            clash+=va.voice(x+.3*pa)*vb.voice(y+.3*pb)
            weight+=min(va.bed(x+.18*pa),vb.bed(y+.18*pb))
        }
        val fit=shared/total
        val bed=weight/(last-first+1)
        val conflict=unit(2.2*clash/(last-first+1))
        val key=harmony.match(p.at,p.bt,pa,pb)
        if (fit<max(.21,p.fit-.34) || bed<.085 || conflict>p.conflict+.25 || key<-.46) return null
        val boundary=va.voice(p.at-.05)*vb.voice(p.bt-.08)
        val alignment=BarPhrases.analyze(a,p.at,pa).alignment(
            BarPhrases.analyze(b,p.bt,pb),p.at,p.bt)
        val quality=.11*(fit-p.fit)+.075*(bed-p.bed)+.066*(key-original.harmony)+
            .05*(alignment-p.alignment)-.10*(conflict-p.conflict)-.066*(boundary-p.boundary)
        val route=p.copy(fit=fit,bed=bed,boundary=boundary,conflict=conflict,alignment=alignment)
        val retained=if (p.sentence) {
            .063*unit(bed/.25)*unit((fit-.19)/.26)
        } else if (p.opening) {
            .172*unit(bed/.22)*unit((fit-.16)/.31)*(1-.54*conflict)
        } else if (p.refrain || p.cadence) {
            // A confirmed final sung line over a quiet pickup is worth
            // preserving when the PCM grades are very close. Reward only
            // the measured reduction in competing foreground, not length.
            val clear=if (p.cadence && !p.section)
                .039*unit((p.conflict-conflict-.035)/.18)*unit((fit-.31)/.3) else .0
            (.113+clear)*unit(bed/.25)
        } else if (p.coda) {
            val bridge = (0..5).sumOf { vb.bed(p.bt+(it+.3)*pb) }/6
            .11*unit((bridge-.10)/.31)*unit((fit-.15)/.23)*(1-.56*conflict)
        } else {
            // B's first line is still played in full. Value the low and
            // mid support that A can supply during the sparse opening.
            val layer=(0..3).sumOf { min(va.bed(p.at+it*pa),vb.bed(p.bt+it*pb)) }/4
            .15*unit(layer/.22)*unit((fit-.19)/.24)*(1-.58*conflict)
        }
        return Ranked(route,if (p.runway) Arrangement.RHYTHM else original.arrangement,
            unit(original.score+retained+quality),key,original.meterA,original.meterB,original.grid)
    }


    // Keep a long instrumental opening if it lets the singer finish.
    // Only prefer the closer pickup when a full, on-beat answer is
    // already available for both records.
    private fun betterReply(proposed: Ranked, options: List<Ranked>, end: Double,
                            left: (Double)->SungPhrases.Landmarks,
                            right: (Double)->SungPhrases.Landmarks): Boolean {
        val route=proposed.route
        val b=right(route.clock.b)
        val first=b.firstCall() ?: return false
        if (!LineHandover.longIntro(first-route.bt,b.beat)) return false
        return options.any { other ->
            val p=other.route
            val l=left(p.clock.a)
            val r=right(p.clock.b)
            val exit=l.finalCall(end,false) ?: return@any false
            val entry=r.firstCall() ?: return@any false
            LineHandover.answers(p.at-exit,l.beat,entry-p.bt,r.beat) &&
                other.score>=proposed.score-.14 && p.conflict<=route.conflict+.14
        }
    }

    /**
     * Align the handover to a delivered final line and an audible new
     * pickup. Both changes are integral beats on the original ramp. A
     * singer is never shifted independently of their own accompaniment.
     * The unedited clock competes in the same post-render review.
     */
    private fun sentence(original: Ranked, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                         va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony,
                         left: SungPhrases.Landmarks, right: SungPhrases.Landmarks): Ranked? {
        val p=original.route
        if (p.replies!=0 || p.coda || p.opening || p.refrain || p.runway || p.answerBeats>0 ||
            p.cadence || left.lostReturn(p.at)>.1) return null
        val pa=left.beat
        val pb=right.beat
        val first=right.firstCall() ?: return null
        val last=left.finalCall(a.end*.01,first<2.15)
        if (last==null) {
            // Some recordings close with a long, uncaptioned guitar tail.
            // The sheet cannot tell us when it is safe for a new lead to enter.
            if (first !in .215..2.15 || left.occupancy(p.at-3*pa,a.end*.01)>.04 ||
                !LineHandover.instrumentalEnd(pa,a.end*.01-p.at,{va.voice(p.at+it)},{va.bed(p.at+it)}))
                return null
            return directEntry(original,a,b,va,vb,harmony,p.at,first,false,true)
        }
        if (first<2.15) {
            val prev=p.bt+(p.clock.beats(p.enter.toDouble()/RATE)-p.split)*pb
            if (p.at-last>7.5 && prev>first+.15 && first>=.335) {
                val falling=LineHandover.fadingBar(pa) { t ->
                    val i=hop(p.at+t).coerceIn(0,a.count-1)
                    a.level[i]/max(.001,a.ref)
                }
                if (falling) return directEntry(original,a,b,va,vb,harmony,p.at+.65*pa,first,false,true)
                return overOutro(original,a,b,va,vb,harmony,left,right,last,first)
            }
            val response=left.answerPoint(p.at,a.end*.01)
            val tag=left.isolatedTail(p.at,a.end*.01) && va.bed(p.at)<.62 &&
                va.bed(p.at+2*pa)<.58*max(va.bed(p.at-3*pa),va.bed(p.at-2*pa))
            val release=response ?: if (tag) p.at
                else LineHandover.release(last,pa,va::voice,va::bed)
            return directEntry(original,a,b,va,vb,harmony,release,first,response!=null,tag)
        }
        if (first !in .65..32.0) return null
        val outgoing=(last-p.at)/pa
        val incoming=(p.bt-first)/pb
        val active=left.occupancy(p.at-3*pa,p.at+pa)
        val lost=outgoing>1.65 && outgoing*pa<15.0 && left.occupancy(p.at,last)>.16
        val late=incoming>1.15 && incoming*pb<=16.0 && (active>.14 || outgoing*pa in -5.0..9.0)
        if (!lost && !late) return null
        val barA=if (original.meterA==3) 3 else 4
        val barB=if (original.meterB==3) 3 else 4
        val beatsIn=p.split-p.clock.beats(p.enter.toDouble()/RATE)
        val beatsOut=p.clock.beats(p.leave.toDouble()/RATE)-p.split
        val depart=LineHandover.ticks(if (lost || late && outgoing>1) outgoing else .0,barA)
        val arrive=LineHandover.ticks(if (late || lost && incoming>.6) incoming else .0,barB)
        var best: Ranked?=null
        for (exit in depart) {
            val at=p.at+exit*pa
            val remaining=(last-at)/pa
            if ((exit>0 && at-last>.62 && va.bed(at-.12)<.12) || remaining>.57 || at+.25>=a.frames.toDouble()/RATE ||
                (exit>0 && remaining< -barA.toDouble())) continue
            val tail=min(beatsOut,(a.frames.toDouble()/RATE-at-.14)/pa)
            if (tail<.4) continue
            for (intro in arrive) {
                if (exit==0 && intro==0) continue
                val shift=intro*pb
                val bt=p.bt-shift
                val wait=(first-bt)/pb
                if (late && wait< -.6 || wait-remaining< -.38) continue
                val room=min(beatsIn,(bt-.055)/pb)
                if (room<.85 || room+wait<.75) continue
                val enter=max(p.enter,frame(p.clock.time(p.split-room)))
                val leave=min(p.leave,frame(p.clock.time(p.split+tail)))
                if (leave-enter<2.1*RATE) continue
                val next=p.copy(at=at,bt=bt,first=frame(at-p.split*pa),resume=p.resume-frame(shift),
                    enter=enter,leave=leave,skip=max(.0,bt-room*pb-b.first*.01),sentence=true)
                val candidate=recheck(original,next,a,b,va,vb,harmony) ?: continue
                val route=candidate.route
                if (route.conflict>p.conflict+.20 || route.fit<p.fit-.25 || route.bed<p.bed-.20 ||
                    candidate.harmony<original.harmony-.28) continue
                val benefit=unit(max(outgoing-remaining,incoming+wait)/barA)
                val shape=LineHandover.fit(remaining,wait,exit,barA,intro,barB)
                val quality=unit(candidate.score+.120*benefit*unit(route.bed/.25)-shape)
                if (best==null || best.score<quality)
                    best=Ranked(route,original.arrangement,quality,candidate.harmony,
                        original.meterA,original.meterB,original.grid)
            }
        }
        return best
    }

    /**
     * The lead of A has already ended, but the band is still playing.
     * Put the complete first line of B over those bars before the pivot.
     * Only whole bars move. The original downbeat stays in the audition.
     */
    private fun overOutro(original: Ranked, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                          va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony,
                          left: SungPhrases.Landmarks, right: SungPhrases.Landmarks,
                          last: Double, first: Double): Ranked? {
        val p=original.route
        val pa=left.beat
        val pb=right.beat
        val meter=if (original.meterB==3) 3 else 4
        val room=p.split-p.clock.beats(p.enter.toDouble()/RATE)
        for (bars in 1..4) {
            val shift=meter*bars*pb
            val bt=p.bt-shift
            val ahead=(bt-first)/pb
            val at=p.at-ahead*pa
            if (ahead<5 || at-last>4*pa) break
            if (at-last<.1*pa || left.occupancy(at,p.at)>.07) continue
            val beats=minOf(room+1,p.split-1.0,(bt-.035)/pb)
            val start=bt-beats*pb
            if (first-start<.30 || right.leadIn(start,bt,left,p.at)<.26) continue
            val enter=frame(p.clock.time(p.split-beats))
            if (enter<frame(.18) || p.leave-enter>frame(29.0)) continue
            val route=p.copy(bt=bt,enter=enter,resume=p.resume-frame(shift),answerBeats=ahead,
                skip=max(.0,start-b.first*.01),sentence=true)
            val heard=recheck(original,route,a,b,va,vb,harmony) ?: continue
            if (heard.route.bed<p.bed-.16 || heard.harmony<original.harmony-.25 ||
                heard.route.conflict>p.conflict+.10 || harmony.match(at,first,pa,pb)<-.44) continue
            return Ranked(heard.route,Arrangement.LEAD,heard.score,heard.harmony,
                original.meterA,original.meterB,original.grid)
        }
        return null
    }

    /**
     * On a dry vocal pickup there may be no instrumental bar before the
     * singer. Let the first words cross the *release* of A instead of
     * seeking to a later verse. This is an alternate clock, not a loop.
     */
    private fun directEntry(original: Ranked,a: AdaptiveMix.Edge,b: AdaptiveMix.Edge,
                            va: PhraseActivity,vb: PhraseActivity,harmony: PairHarmony,
                            last: Double,first: Double,repeat: Boolean,dying: Boolean): Ranked? {
        val p=original.route
        val pa=60/p.clock.a
        val pb=60/p.clock.b
        val previous=(last-p.at)/pa
        val skipped=(p.bt-first)/pb
        val short=LineHandover.shortPickup(first,skipped,last-p.at,a.end*.01-last,b::strength)
        if (!short && !LineHandover.canLead(first,skipped,previous*pa)) return null
        val base=round(skipped).toInt()
        val head=p.split-p.clock.beats(p.enter.toDouble()/RATE)
        val maxAfter=p.clock.beats(p.frames.toDouble()/RATE)-p.split-.65
        var best: Ranked?=null
        // When a guitar tail supplies the backing, give the next voice
        // room to sing a few beats before handing over the band.
        for (extra in intArrayOf(0,1,2,4,6)) {
            val intro=base-extra
            if (intro<=0) continue
            val bt=p.bt-intro*pb
            val ahead=(bt-first)/pb
            val beats=min(head,(bt-.035)/pb)
            if (beats<.85 || (beats-ahead)*pb<(if (short) .175 else .30)) continue
            val offset=max(-6.0,previous+ahead)
            if (offset>25) continue
            val firstTick=round(offset+if (repeat) .0 else .12)
            // An undated last note can outlive the original bar. Try
            // the following beats as long as the release is audible.
            for (step in 0..(if (dying) 4 else 0)) {
                val tick=firstTick+step
                val nominal=p.at+pa*tick
                val onset=nominal-ahead*pa
                val delay=if (!dying && !repeat && step==0)
                    LineHandover.afterHold(first,pa,last-onset,a.end*.01-last) { accent(a,onset+it) }
                    else .0
                val at=nominal+delay
                val gap=(at-last)/pa-ahead
                if (short && gap*pa !in -.11..0.60) continue
                if (dying && gap*pa>1.65) continue
                if (gap< -.43 || at+.28>=a.frames.toDouble()/RATE || at>a.end*.01+.17 ||
                    at-p.split*pa<.0) continue
                val exposed=at-ahead*pa
                // A held vowel before the breath should never be amputated.
                if (!repeat && va.voice(exposed+.14)>.40 && va.voice(exposed-.16)>.40 &&
                    (!dying || va.bed(exposed)>.38 || gap<.35)) continue
                val tail=min(maxAfter,(a.frames.toDouble()/RATE-at-.12)/pa)
                if (tail<.44) continue
                val enter=max(p.enter,frame(p.clock.time(p.split-beats)))
                val leave=frame(p.clock.time(p.split+tail))
                if (leave-enter<1.85*RATE) continue
                // Use the exposed entry itself, not the abandoned later verse,
                // to assess accompaniment, collision and tonal compatibility.
                var backing=.0
                var both=.0
                var empty=.0
                var clash=.0
                var supply=.0
                var n=0
                val stop=min(tail,5.0)
                var t= -beats+.12
                while (t<stop) {
                    val x=at+t*pa
                    val y=bt+t*pb
                    val l=va.bed(x)
                    val r=vb.bed(y)
                    val voice=vb.voice(y)
                    backing+=min(l,r)
                    both+=unit(l*3)*unit(voice*3)
                    supply+=r
                    empty+=unit((.16-max(l,r))/.14)
                    clash+=va.voice(x)*voice
                    n++
                    t+=.25
                }
                if (n<6 || supply/n<.12 || empty/n>.28 || clash/n>.24) continue
                val dry=backing/n<.024
                if (dry && !LineHandover.dryReply(delay,skipped,max(va.voice(last-.18),va.voice(last-.38)),
                        va.voice(exposed+.14),supply/n,empty/n,clash/n)) continue
                val key=harmony.match(exposed,first,pa,pb)
                if (key<-.52) continue
                val next=p.copy(first=frame(at-p.split*pa),resume=p.resume-frame(intro*pb),
                    at=at,bt=bt,enter=enter,leave=leave,answerBeats=max(.0,ahead),
                    skip=max(.0,bt-beats*pb-b.first*.01),bed=backing/n,
                    conflict=unit(clash*2.2/n),sentence=true,releaseTail=dying || dry,shortPickup=short,
                    pickupMeter=if (dry || short) (if (original.meterB==3) 3 else 4) else 0,
                    directMeter=if (original.meterB==3) 3 else 4)
                // Value preserving a skipped vocal phrase separately from
                // simultaneous accompaniment. Never count it as extra overlap.
                val intact=if (dry || short) .115*unit((skipped-4)/8)*unit(supply/n*3) else .0
                val quality=unit(.68*original.score+.28+intact+.14*unit(both/n*2.5)+
                    .05*unit(backing/n*3)+.07*key-.22*next.conflict-.12*empty/n-
                    .07*unit(abs(gap-.33)/3)-.024*(intro%2)-if (dying) .04*step else .0)
                if (best==null || best.score<quality)
                    best=Ranked(next,Arrangement.LEAD,quality,key,original.meterA,original.meterB,original.grid)
            }
        }
        return best
    }

    /** A measured drop in the backing one bar after a competing vocal
     * entrance is a chance to keep the full call before the response.
     * Move only A. Keep the pickup, duration and exact return to B intact. */
    private fun closingBar(original: Ranked, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                           va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony): Ranked? {
        val p=original.route
        if (!p.early || !p.section || p.replies!=0 || p.coda || p.runway ||
            p.answerBeats>0 || p.clock.hinged) return null
        val pa=60/p.clock.a
        val pb=60/p.clock.b
        val meter=if (original.meterA==3) 3 else 4
        val later=p.at+meter*pa
        if (later+2.5*pa>=a.end*.01 || p.bt<2*pb ||
            later+(p.clock.beats(p.leave.toDouble()/RATE)-p.split)*pa+.04>=a.frames.toDouble()/RATE ||
            !ClosingBar.supports(meter, { va.voice(p.at+it*pa) },
                { va.bed(p.at+it*pa) }, { vb.voice(p.bt+it*pb) })) return null
        val next=p.copy(at=later,first=frame(later-p.split*pa),cadence=true)
        val option=recheck(original,next,a,b,va,vb,harmony) ?: return null
        if (option.route.fit<p.fit-.17 || option.route.conflict>p.conflict+.055 ||
            option.harmony<original.harmony-.14 || option.route.bed<p.bed-.10) return null
        return option
    }

    // Favor whole bars. Where the only remaining line actually closes
    // on a neighboring beat, retain its release and try a nearby pickup.
    private fun finalLine(original: Ranked, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                          va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony,
                          pickup: Boolean = false): Ranked? {
        val p=original.route
        if (p.early || (!pickup && p.section) || p.replies!=0 || p.coda || p.runway || p.opening ||
            p.answerBeats>0 || p.clock.hinged || p.conflict<.15) return null
        val pa=60/p.clock.a
        val pb=60/p.clock.b
        val meter=if (original.meterA==3) 3 else 4
        val end=(a.end*.01-p.at)/pa
        val available=(a.frames.toDouble()/RATE-p.at)/pa
        val approach=p.split-p.clock.beats(p.enter.toDouble()/RATE)
        val phases=when {
            !pickup -> 0..0
            !p.section -> 0..1
            p.bt-approach*pb>=b.first*.01+.98*pb -> -2..0 step 2
            else -> 0..0
        }
        var best: Ranked?=null
        for (step in phases) {
            val shift=step*.5*pb
            val bt=p.bt+shift
            val resume=p.resume+frame(shift)
            if (pickup && resume+RATE/2>=b.frames) continue
            val move=if (pickup) ClosingBar.pickup(meter,end,available,approach,
                { va.voice(p.at+it*pa) }, { vb.bed(bt+it*pb) }, { vb.voice(bt+it*pb) })
                else ClosingBar.ending(meter,end,available,approach,
                    { va.voice(p.at+it*pa) }, { vb.bed(bt+it*pb) }, { vb.voice(bt+it*pb) })
            if (move==null) continue
            val at=p.at+move*pa
            val tail=min(1.2,max(.28,end-move+1))
            val leave=min(p.leave,frame(p.clock.time(p.split+tail)))
            // Allow for the recorded decay and the WSOLA window.
            val limit=if (pickup) 4.5 else 5.5
            if ((available-move-tail)*pa<.12 || leave<=p.enter+limit*RATE ||
                leave<frame(p.clock.time(p.split+.25))) continue
            val next=p.copy(at=at,bt=bt,first=frame(at-p.split*pa),leave=leave,cadence=true,
                section=false,resume=resume,skip=max(.0,p.skip+shift))
            val option=recheck(original,next,a,b,va,vb,harmony) ?: continue
            val r=option.route
            if (r.conflict>p.conflict-.035) continue
            if (pickup) {
                if (r.fit<p.fit-.22 || r.bed<p.bed-.18 || (option.harmony<original.harmony-.24 &&
                        (option.harmony<-.025 || r.conflict>p.conflict-.12))) continue
            } else if (r.fit<p.fit-.17 || option.harmony<original.harmony-.14 || r.bed<p.bed-.13) continue
            if (best==null || option.score>best.score+.018) best=option
        }
        return best
    }

    private fun lastStatement(winner: Ranked, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                              va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony,
                              lines: SungPhrases.Landmarks): Ranked? {
        val p=winner.route
        if (!p.early || p.clock.hinged || p.replies!=0) return null
        val move=lines.lastAnswer(p.at,if (winner.meterA==3) 3 else 4) ?: return null
        val pa=60/p.clock.a
        val at=p.at+move*pa
        if (at+2.5*pa>=a.end*.01) return null
        val next=p.copy(at=at,first=frame(at-p.split*pa),refrain=true)
        return recheck(winner,next,a,b,va,vb,harmony)
    }

    /** Preserve an audible but restrained instrumental pickup in B. Move
     * the title towards the middle of the two instrumental phrases, with
     * B entering at the very same source position and no missing words. */
    private fun runway(winner: Ranked, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                       va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony,
                       l: SungPhrases.Landmarks, r: SungPhrases.Landmarks): Ranked? {
        val p=winner.route
        if (!p.section || p.clock.hinged || p.replies!=0 || p.answerBeats>0) return null
        val pa=60/p.clock.a
        val pb=60/p.clock.b
        val meter=if (winner.meterB==3) 3 else 4
        val pickup=r.first ?: return null
        val move=2*meter
        if (p.coda) {
            // When a repeated ending is left exposed by the old kit, let
            // the incoming instrumental rise *between* the two leads.
            // Preserve the entry and resume samples in B and keep the
            // closing beat in A. The two bars come from the overlap, not
            // extra output or a repeated loop.
            val prior = p.bt-move*pb
            val split = p.split-move
            val available = split-p.clock.beats(p.enter.toDouble()/RATE)
            if (abs(p.bt-pickup)>1.55*pb || available<3*meter-.05 ||
                p.at<move*pa || prior<move*pb || r.occupancy(prior,pickup-.18*pb)>.04) return null
            val quiet = (1..meter).sumOf { va.bed(p.at-(it-.24)*pa) }/meter
            val band = (0 until move).map { vb.bed(prior+(it+.24)*pb) }
            if (band.average()<.20 || band.count { it<.10 }>1 || quiet>band.average()*1.3) return null
            val leave = frame(p.clock.time(p.clock.beats(p.leave.toDouble()/RATE)-move))
            if (leave-p.enter<5.5*RATE || leave<frame(p.clock.time(split+1.10))) return null
            val first = frame(p.at-split*pa)
            val option = p.copy(first=first,split=split,bt=prior,leave=leave,runway=true)
            return recheck(winner,option,a,b,va,vb,harmony)
        }
        if (abs(p.bt-pickup)>pb || l.tailGap(p.at)<1.6*meter*pa ||
            p.split-p.clock.beats(p.enter.toDouble()/RATE)<2*move-.05 ||
            p.at+(move+2.0)*pa>=a.end*.01) return null
        val intro=(1..move).sumOf { vb.bed(p.bt-it*pb+.1*pb) }/move
        val later=(0 until meter).sumOf { vb.bed(pickup+(it+.2)*pb) }/meter
        val foundation=(0 until meter).sumOf { va.bed(p.at+it*pa) }/meter
        if (intro<.085 || intro>.68*later || foundation<.23) return null
        val split=p.split-move
        val end=min(p.leave,frame(p.clock.time(split+move+1.0)))
        val next=p.copy(first=frame(p.at-split*pa),split=split,bt=p.bt-move*pb,leave=end,runway=true)
        return recheck(winner,next,a,b,va,vb,harmony)
    }

    private fun earlyPhrase(winner: Ranked, a: AdaptiveMix.Edge, b: AdaptiveMix.Edge,
                            va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony, offbeats: MutableList<Ranked>): Ranked? {
        val p = winner.route
        val pa = 60/p.clock.a
        val pb = 60/p.clock.b
        val end = a.frames.toDouble()/RATE
        val locked = abs(pa/pb-1)<.035 && p.skip<.1
        if (end < 42 || p.bt < 4.0 || winner.score < .54 || (!locked && p.fit < .28)) return null
        val meter = if (winner.meterA==3) 3 else 4
        val wide = p.clock.hinged && p.bt >= 8*meter*pb
        val bars = when {
            wide -> 12
            8*meter*pa > 24 -> 4
            else -> 8
        }
        val split = if (wide) 8*meter else p.split
        val total = if (wide) 2*split-1 else p.clock.beats(p.clock.length).roundToInt()
        val clock = if (wide) PhraseMix.Clock(p.clock.a,p.clock.b,total,split) else p.clock
        val resume = p.bt+(total-split)*pb
        val enter = if (wide) clock.time(3.0) else p.enter.toDouble()/RATE
        val leave = minOf(enter+28.45,clock.length-.65,clock.time(min(total-1.0,split+5.0*meter)))
        if (clock.length > 31.95 || resume+.04 >= b.frames.toDouble()/RATE ||
            clock.length-clock.time(split.toDouble())-.50 < resume/4.70 ||
            leave-clock.time(split.toDouble()) < 2.2 || split*pb-p.bt > enter*1.3) return null
        val barA = BarPhrases.analyze(a,p.at,pa)
        val barB = BarPhrases.analyze(b,p.bt,pb)
        // For matching, stable tempos retain the original bar phase. For a
        // late arrival, discount quiet decay by at most one bar. Counting
        // every silent frame moves the singer too far into the last line.
        val late = p.skip>14 && !wide
        val release = if (late) end-min(meter*pa,max(0.0,end-a.end*.01)*.5) else end
        val anchor = if (locked) -4*meter else ((release-p.at)/pa).roundToInt()-bars*meter
        val lo = ceil(clock.beats(enter)).toInt()-split
        val hi = floor(clock.beats(leave)).toInt()-split
        val n = hi-lo+1
        if (n < 8) return null
        var best: Ranked? = null
        // Large ramps often have competing offbeat and on-beat accents.
        // Re-check the low attacks over the actual shared region before
        // projecting a late hi-hat pulse through an earlier verse.
        val offsets = if (wide) (-2*meter..2*meter) else (-meter..meter)
        for (delta in offsets) {
            val distance = if (wide) delta*.5 else delta.toDouble()
            val shift = anchor+distance
            val at = p.at+shift*pa
            // For a long tempo ramp use the first supported pulse inside
            // the phrase. Do not move into the preceding bar for one hit.
            if (wide && (end-at)/pa !in (bars*meter-1.0)..(bars*meter+.025)) continue
            val start = at-split*pa
            if (start < max(.10,a.first*.01) || end-at !in 10.5..31.5 ||
                at+hi*pa+.10 >= a.end*.01 || p.bt+lo*pb < -.01) continue
            var same = 0.0
            var norm = .01
            var clash = 0.0
            var support = 0.0
            var pulse = 0.0
            for (k in lo..hi) {
                val ta = at+k*pa
                val tb = p.bt+k*pb
                val l = accent(a,ta)
                val r = accent(b,tb)
                same += 2*l*r
                norm += l*l+r*r
                clash += va.voice(ta+.3*pa)*vb.voice(tb+.3*pb)
                support += min(va.bed(ta+.18*pa),vb.bed(tb+.18*pb))
                if (wide) {
                    val i = hop(ta)
                    val now = a.bass[i]+a.bass[i+1]+a.bass[i+2]
                    val before = a.bass[i-3]+a.bass[i-2]+a.bass[i-1]
                    pulse += unit((now-before)/(.01*a.ref+now))*(.4+.6*r)
                }
            }
            val fit = same/norm
            val bed = support/n
            val conflict = unit(2.2*clash/n)
            val h = harmony.match(at,p.bt,pa,pb)
            if (locked) {
                if (bed<.035 || fit<p.fit-.32 || h<-.55 || conflict>.78) continue
            } else if (fit < max(.22,p.fit-.31) || bed<.12 || conflict>p.conflict+.38 || h < -.55) continue
            val alignment = barA.alignment(barB,at,p.bt)
            val boundary = va.voice(at-.05)*vb.voice(p.bt-.08)
            val continuity = when {
                wide -> .46*pulse/n
                late && distance==0.0 -> .054
                locked && distance==0.0 -> .045
                shift%meter==0.0 -> .024
                shift%2==0.0 -> .011
                else -> 0.0
            }
            val adjustment = .105*(fit-p.fit)+.05*(bed-p.bed)+.055*(h-winner.harmony)+
                .06*(alignment-p.alignment)-.10*(conflict-p.conflict)-.06*(boundary-p.boundary)+
                .035*va.release(at,pa)+.04*barA.boundary(at)+continuity-.021*abs(distance)
            val score = unit(winner.score+.065*unit(bed/.5)+adjustment+(if (locked) .035 else 0.0))
            if (!wide && best!=null && best.score>=score) continue
            val route = p.copy(at=at,first=frame(start),frames=frame(clock.length),clock=clock,
                enter=frame(enter),leave=frame(leave),split=split,resume=frame(resume),early=true,
                conflict=conflict,fit=fit,boundary=boundary,alignment=alignment,bed=bed)
            val ranked = Ranked(route,winner.arrangement,score,h,winner.meterA,winner.meterB,winner.grid)
            if (wide) offbeats.add(ranked)
            if (best==null || score>best.score) best = ranked
        }
        return best
    }

    // A strong backbeat can make two opposite halves of a 4/4 bar look
    // identical to an onset detector. For an ambiguous, long pickup let
    // an earlier answer compete without changing the incoming cue or BPM.
    private fun otherHalf(winner: Ranked, tail: AdaptiveMix.Edge, head: AdaptiveMix.Edge,
                          va: PhraseActivity, vb: PhraseActivity, harmony: PairHarmony): Ranked? {
        val p = winner.route
        if (!p.clock.hinged || winner.meterA!=4 || winner.meterB!=4 || p.alignment>.48) return null
        val pa = 60/p.clock.a
        val pb = 60/p.clock.b
        val at = p.at-2*pa
        val first = p.first-frame(2*pa)
        val end = p.clock.beats(p.leave.toDouble()/RATE)+2
        val leave = frame(p.clock.time(end))
        if (first<max(frame(.1),tail.first*480) || tail.frames.toDouble()/RATE-at>8.70 ||
            p.frames-leave<frame(.48)) return null
        var clash = 0.0
        var correlation = 0.0
        var norm = .01
        val from = ceil(p.clock.beats(p.enter.toDouble()/RATE)).toInt()-p.split
        val to = floor(end).toInt()-p.split
        for (i in from..to) {
            val a = at+i*pa
            val b = p.bt+i*pb
            clash += va.voice(a+.30*pa)*vb.voice(b+.30*pb)
            val l = accent(tail,a)
            val r = accent(head,b)
            correlation += 2*l*r
            norm += l*l+r*r
        }
        val conflict = unit(2.2*clash/(to-from+1))
        val fit = correlation/norm
        val h = harmony.match(at,p.bt,pa,pb)
        if (conflict>p.conflict+.20 || fit<p.fit-.18 || h<winner.harmony-.35) return null
        val boundary = va.voice(at-.05)*vb.voice(p.bt-.08)
        val bars = BarPhrases.analyze(tail,p.at,pa).alignment(BarPhrases.analyze(head,p.bt,pb),at,p.bt)
        val adjustment = .04*(bars-p.alignment)+.10*(fit-p.fit)-.08*(conflict-p.conflict)+
            .05*(h-winner.harmony)-.04*(boundary-p.boundary)
        val route = p.copy(at=at,first=first,leave=leave,fit=fit,conflict=conflict,
            boundary=boundary,alignment=bars)
        return Ranked(route,winner.arrangement,unit(winner.score+adjustment),h,4,4,winner.grid)
    }

    private fun render(tail: AdaptiveMix.Edge, head: AdaptiveMix.Edge, voiceA: VocalProfile,
                       voiceB: VocalProfile, p: Route, t: FusionTimeline,
                       style: Arrangement, harmony: Double): FusionOffer? {
        val a = tail.pcm
        val b = head.pcm
        // Both ramps are anchored at the original PCM boundaries. Rendering the
        // incoming deck backwards preserves the sample immediately before resume.
        val lineA = WarpedVoice(voiceA,p.frames)
        val lineB = WarpedVoice(voiceB,p.frames-p.enter)
        val out = BeatWarp.stretch(a,p.first,p.frames,p.clock.up,voice=lineA,ramp=t)
        val inc = BeatWarp.stretch(b,p.resume,p.frames-p.enter,p.clock.down,backwards=true,voice=lineB,ramp=t)
        val main = blend(out,inc,p,tail.ref,head.ref,lineA.stem,lineB.stem,style,harmony)
        val layers = if (p.shortPickup || (p.directMeter>0 && p.pickupMeter==0 && main.dualMs<1400)) {
            val source=p.bt+(p.clock.beats(p.enter.toDouble()/RATE)-p.split)*60/p.clock.b
            // Some tails already supply backing below the entire pickup.
            // Keep that genuine overlap even if no extra chord is usable.
            ChordPickup.add(out,b,p.enter,p.clock,p.directMeter,source,tail.ref,head.ref,main)
                ?: main
        } else if (p.pickupMeter>0) AnswerPickup.add(out,inc,p.enter,p.clock,p.pickupMeter,
            tail.ref,head.ref,main) ?: return null else main
        if (layers.dualMs < 1400) return null
        if (p.directMeter>0 && p.pickupMeter==0 && p.answerBeats>0 && layers!==main) {
            val expected=p.clock.time(p.split-p.answerBeats)-p.enter.toDouble()/RATE
            ChordPickup.retainAttack(out,inc,p.enter,p.leave,expected,60/p.clock.b,head.ref)
        }
        PhraseMix.protectPeaks(out)
        return FusionOffer(t,out,layers,StemSpan(p.enter,p.leave,(t.splitUs*.048).roundToInt(),true,harmony,
            replies=p.replies,releaseRoom=p.coda && p.runway))
    }

    // The incoming rhythm enters before the bass swap. Keep the stereo bed wide
    // but give the centre of the mix to one lead at a time. Exchange the bass
    // once at a matched beat instead of summing the two kick fundamentals.
    private fun blend(a: FloatArray, b: FloatArray, p: Route, refA: Double, refB: Double,
                      leadA: FloatArray, leadB: FloatArray, style: Arrangement,
                      harmony: Double): FusionLayers {
        val fa = AdaptiveMix.Filter()
        val fb = AdaptiveMix.Filter()
        val pivot = p.clock.time(p.split.toDouble())
        val beat = 120.0/(p.clock.a+p.clock.b)
        val startSec = p.enter.toDouble()/RATE
        val voiceTurn = if (p.shortPickup) p.clock.time(p.split-p.answerBeats)
            else if (p.answerBeats>0) max(startSec+.55*beat,
            p.clock.time(p.split-p.answerBeats)-.12*beat) else pivot
        val openAnswer = p.early && p.clock.hinged
        val rhythm = pivot + if (openAnswer) beat*2 else 0.0
        val drums = DrumFusion.arrange(DrumFusion.analyze(a),DrumFusion.analyze(b),
            startSec,0.0,(p.leave-p.enter).toDouble()/RATE,rhythm-startSec,beat)
        val dg = DoubleArray(6)
        val bodyBeats = when (style) {
            Arrangement.RHYTHM -> 2.35
            Arrangement.MELODY -> 6.8
            Arrangement.LEAD -> 3.2
            else -> 5.0
        } * (1-.56*p.conflict)
        val share = when (style) {
            Arrangement.RHYTHM -> .21
            Arrangement.MELODY -> .48
            Arrangement.LEAD -> .32
            else -> .38
        } * (1+.42*min(0.0,harmony)) * (1-.26*p.conflict)
        val ratio = (refA/refB).pow(.42).coerceIn(.58,1.85)
        val halfPi = PI*.5
        val period = RATE/200
        for (i in p.enter-3*period until p.enter) {
            fa.sample((a[i*2]+a[i*2+1])*.5f,0,1.0,1.0,1.0)
            fa.sample((a[i*2]-a[i*2+1])*.5f,1,1.0,1.0,1.0)
        }
        // A new title can appear while the preceding line is still
        // resolving. Track the incoming singer with a short look-ahead.
        val answerLead = if (p.early) DoubleArray((p.leave-p.enter)/period+2) else null
        if (answerLead!=null) {
            var carry = 0.0
            for (k in answerLead.indices) {
                var power = 0.0
                for (j in k*period until min(leadB.size,(k+1)*period)) power += leadB[j]*leadB[j]
                carry = max(carry*.981,ease(sqrt(power/period)/max(.001,refB)*4.5))
                answerLead[k] = carry
            }
            for (k in answerLead.lastIndex-1 downTo 0) answerLead[k] = max(answerLead[k],answerLead[k+1]*.94)
        }
        val gains = DoubleArray(10)
        val next = DoubleArray(10)
        fun envelope(i: Int, dst: DoubleArray) {
            val t = i.toDouble()/RATE
            val u = unit((i-p.enter).toDouble()/(p.leave-p.enter-1))
            val swap = ease((t-startSec-drums.bassPivot)/(.87*beat)+.92)
            val body = ease((t-rhythm)/(beat*bodyBeats)+.57)
            val start = ease((i-p.enter)/(RATE*(if (p.shortPickup) .094 else .38)))
            val stop = ease((p.leave-1-i)/(RATE*.48))
            val pad = 4*u*(1-u)
            val ga = 1 + (1/ratio-1)*pad
            val gb = 1 + (ratio-1)*pad
            // Let the sides, percussion and filtered accompaniment arrive over
            // two beats. The sustained middle remains behind the foreground line.
            val inBed = ease((t-p.enter.toDouble()/RATE)/(beat*2.1))
            val outBed = ease((p.leave.toDouble()/RATE-t)/(beat*2.1))
            val tops = if (style == Arrangement.RHYTHM) .34 else .25
            val air = tops*inBed + (.75-tops)*ease((u-.08)/.76) + .25*(1-outBed)
            val pan = .22*inBed + .56*u + .22*(1-outBed)
            val side = pan+(body-pan)*(.55*max(0.0,-harmony))
            val bed = share
            val low = .915*swap + .045*inBed + .04*(1-outBed)
            dst[0] = cos(low*halfPi)*ga*stop
            dst[1] = ((1-bed)*cos(body*halfPi)+bed*outBed)*ga*stop
            dst[2] = cos(air*halfPi)*ga
            dst[3] = (.81*cos(side*halfPi)+.19*cos(body*halfPi))*ga*stop
            dst[4] = sin(low*halfPi)*gb*start
            dst[5] = ((1-bed)*sin(body*halfPi)+bed*inBed)*gb*start
            dst[6] = sin(air*halfPi)*gb
            dst[7] = (.81*sin(side*halfPi)+.19*sin(body*halfPi))*gb*start
            // The outgoing line resolves just before the pickup. Do not mute
            // the backing, or double the singer when the beat clocks coincide.
            val width = beat*(1.52-.78*p.conflict)*(if (style == Arrangement.LEAD) .69 else 1.0)
            val pass = ease((t-voiceTurn)/width+.87)
            // Let a line resolve over an instrumental pickup. Keep the
            // original quick exchange if the new singer is already active.
            val answer = if (answerLead!=null) .90*(1-ease((t-pivot)/(beat*16)))*
                (1-answerLead[(i-p.enter)/period]) else 0.0
            dst[8] = (1-pass+pass*answer*outBed)*ga*stop
            dst[9] = ease((t-voiceTurn)/width+.62)*gb*start
            if (p.shortPickup) {
                // Use the recording's own attack over the released syllable.
                // Bass and accompaniment keep their existing beat clocks.
                val voice=ease((t-startSec)/.095)
                dst[8]=(1-ease((t-voiceTurn+.13)/.15))*ga*stop
                dst[9]=voice*gb
            }
            if (p.coda) {
                // Spread the new instrumental pickup across the fading
                // refrain. Leave the final unaccompanied syllable audible.
                val back = ease((t-pivot)/(7.4*beat)+1.08)
                // No singer enters during an inspected rise. Release the
                // final answer *after* the bar line rather than before it.
                val next = ease((t-pivot)/(1.8*beat)+(if (p.runway) .16 else .79))
                val wide = ease((t-pivot)/(11*beat)+1.13)
                dst[1] *= 1-.49*back
                dst[2] *= 1-.45*back
                dst[3] *= 1-.44*back
                dst[5] = max(dst[5],gb*start*.88*wide)
                dst[6] = max(dst[6],gb*start*.80*wide)
                dst[7] = max(dst[7],gb*start*.92*wide)
                dst[8] = (1-next)*(1-.28*back)*ga*stop
                dst[9] = (next+(1-next)*back*.23)*gb*start
            }
            if (p.replies!=0) {
                val call = SharedHook.reply(p.replies,p.clock.beats(t)-p.split)
                dst[8] = call*ga*stop
                dst[9] = (1-call)*gb*start
                // Mid-side isolation alone leaves a second speaker audible
                // under the call. Keep the new rhythm, reserve the middle
                // for the speaker and clear it before the first answer.
                val speech = answerLead?.get((i-p.enter)/period) ?: .0
                val reserve = speech*(1-ease((t-voiceTurn)/beat+.98))
                dst[5] *= 1-.82*reserve
                dst[7] *= 1-.54*reserve
                dst[6] *= 1-.32*reserve
            }
            // Only the backing and its stereo sides share the transient
            // envelope. An isolated lead keeps its own consonants.
            drums.gains(t-startSec,dg)
            dst[0] *= dg[0]
            dst[1] *= dg[1]
            dst[2] *= dg[2]
            dst[3] *= dg[1]
            dst[4] *= dg[3]
            dst[5] *= dg[4]
            dst[6] *= dg[5]
            dst[7] *= dg[4]
            if (p.shortPickup) {
                // A breath or fricative may not be in the singer estimate.
                // Restore the dry midrange through the first attack, but
                // leave bass and percussion under the one rhythm clock.
                val lead=start*gb*(1-ease((t-voiceTurn-1.35*beat)/(2*beat)))
                dst[5]=max(dst[5],lead)
                dst[6]=max(dst[6],lead*.88)
                dst[7]=max(dst[7],lead*.70)
                dst[9]=max(dst[9],lead)
            }
            // On an exposed decay the centre estimate contains the
            // ringing guitar/piano as well as the singer. Preserve the
            // real release underneath a dry vocal pickup. Never loop,
            // amplify or sustain it beyond the recorded tail.
            if (p.releaseTail) {
                val ring=(1-ease((t-voiceTurn-.65*beat)/(5.0*beat)))*stop*min(1.0,ga)
                dst[1]=max(dst[1],ring)
                dst[2]=max(dst[2],ring*.78)
                dst[3]=max(dst[3],ring)
                dst[8]=max(dst[8],ring)
            }
            // A short last beat can end before the mid-band swap settles.
            // Match the dry sample at both edges, including the centre estimate.
            val fromDry = ease((i-p.enter)/(RATE*.040))
            val toDry = ease((p.leave-i)/(RATE*.040))
            for (k in dst.indices) {
                val outgoing = k < 4 || k == 8
                dst[k] = dst[k]*fromDry*toDry + if (outgoing) 1-fromDry else 1-toDry
            }
        }
        var i = p.enter
        var powerA = 0.0
        var powerB = 0.0
        var blocks = 0
        var dual = 0
        val leads = LeadMeter()
        envelope(i,gains)
        while (i < p.leave) {
            if (blocks == 0) ensureFusionActive()
            val end = min(i+period,p.leave)
            envelope(end,next)
            for (k in 0..9) next[k] = (next[k]-gains[k])/(end-i)
            while (i < end) {
                val at = 2*i
                val bt = 2*(i-p.enter)
                // Split into mid and side before filtering, independently for each deck.
                val va = leadA[i]
                val vb = leadB[i-p.enter]
                leads.sample(va*gains[8],vb*gains[9],i-p.enter)
                val am = fa.sample((a[at]+a[at+1])*.5f-va,0,gains[0],gains[1],gains[2]) + va*gains[8]
                val ax = fa.sample((a[at]-a[at+1])*.5f,1,gains[0],gains[3],gains[2])
                val bm = fb.sample((b[bt]+b[bt+1])*.5f-vb,0,gains[4],gains[5],gains[6]) + vb*gains[9]
                val bx = fb.sample((b[bt]-b[bt+1])*.5f,1,gains[4],gains[7],gains[6])
                a[at] = (am+ax+bm+bx).toFloat()
                a[at+1] = (am-ax+bm-bx).toFloat()
                powerA += am*am + ax*ax
                powerB += bm*bm + bx*bx
                for (k in 0..9) gains[k] += next[k]
                i++
            }
            // Count complete 50 ms blocks only. Each deck must be within 24 dB
            // of the other and within 32 dB of its own active reference level.
            if (++blocks == 10) {
                if (i < p.leave &&
                    min(powerA,powerB) >= max(powerA,powerB)*.003981 &&
                    powerA >= refA*refA*.000631*period*10 && powerB >= refB*refB*.000631*period*10) dual += 50
                powerA = 0.0
                powerB = 0.0
                blocks = 0
            }
        }
        b.copyInto(a,p.leave*2,(p.leave-p.enter)*2)
        return FusionLayers(p.enter*1000/RATE,(p.leave*1000+RATE-1)/RATE,dual,drums.reducedHits,leads.overlap())
    }
}
