package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Refine the selected bridge without moving either seam or changing Media3's clock. */
internal object StemMixer {
    private const val FRAME = 480 // 10 ms, always stereo
    private const val RATE = 48_000
    private const val DRUM=0
    private const val BASS=1
    private const val BED=2
    private const val LEAD=3
    private fun smooth(v: Double): Double = v.coerceIn(0.0,1.0).let { it*it*(3-2*it) }

    class Result(val offer: FusionOffer, val voiceAt: Int, val drumAt: Int,
                 val bassAt: Int, val changedMs: Int, val dualMs: Int, val score: Double, val baseline: Double,
                 val arrangement: String = "classic", val evidence: EnsembleReview.Evidence? = null)

    private fun energy(x: FloatArray, from: Int, to: Int): Double {
        var sum=0.0
        for (k in 2*from until 2*to) sum+=x[k]*x[k]
        return sum/max(1,2*(to-from))
    }

    internal class Deck(val pcm: Array<FloatArray>, val rms: Double) {
        val n=pcm[0].size/2
        // A sparse pickup (e.g. percussion and plucked notes without a lead or bass)
        // needs the outgoing bed under the rests, even after the kit has changed hands.
        val sparse=1-smooth((sqrt(energy(pcm[BASS],0,n)+energy(pcm[LEAD],0,n))/max(.001,rms)-.025)/.27)
        private val size=(n+FRAME-1)/FRAME
        val voice=DoubleArray(size)
        val hits=DoubleArray(size)
        val phrase=DoubleArray(size)
        init {
            for (k in 0 until size) {
                val at=k*FRAME
                val scale=max(.001,rms)
                val vocal=sqrt(energy(pcm[LEAD],max(0,at-2*FRAME),min(n,at+3*FRAME)))/scale
                voice[k]=smooth((vocal-.045)/.30)
                // Keep a singer in the foreground through word boundaries.
                // Open space for a consonant before its first energy peak, then
                // release more slowly so the other voice cannot leak into rests.
                val active = smooth((vocal-.024)/.14)
                if (active>0) {
                    for (j in max(0,k-16)..min(size-1,k+30)) {
                        val hold = if (j<k) smooth((j-k+16)/12.0) else smooth((k+30-j)/21.0)
                        phrase[j] = max(phrase[j],active*hold)
                    }
                }
                val hit=sqrt(energy(pcm[DRUM],at,min(n,at+FRAME)))/scale
                val before=sqrt(energy(pcm[DRUM],max(0,at-3*FRAME),at))/scale
                val strength=smooth((hit-before-.08)/.48)
                if (strength > 0) {
                    for (j in max(0,k-2)..min(size-1,k+7)) {
                        val w=if (j<k) (j-k+3)/3.0 else (k+8-j)/8.0
                        hits[j]=max(hits[j],strength*w)
                    }
                }
            }
        }
        fun at(x: DoubleArray, frame: Int): Double {
            val k=(frame/FRAME).coerceIn(0,size-1)
            return x[k]+(x[min(k+1,size-1)]-x[k])*(frame%FRAME)/FRAME
        }
    }

    // Prefer a quiet breath over cutting a vowel. The backing can switch earlier.
    private fun release(a: Deck, b: Deck, p: StemPair): Int {
        val range=min(p.beat*2,p.count/3)
        var at=p.pivot
        var best=Double.MAX_VALUE
        val margin = min(p.count/6,p.beat)
        val lo=max(margin,p.pivot-range)
        val hi=min(p.count-margin,p.pivot+range)
        for (i in lo..hi step FRAME) {
            val left=a.at(a.voice,i)
            val right=b.at(b.voice,i)
            val after=a.at(a.voice,min(i+FRAME*12,p.count-1))
            val before=b.at(b.voice,max(0,i-FRAME*12))
            val cost=.35*(left+right)+.35*max(after,before)+
                .28*abs(i-p.pivot)/range+.18*(left*right)
            if (cost < best) { best=cost;at=i }
        }
        return at
    }

    // Clamp the centre first. Clamping each option to the same percentage
    // collapses three drum changes to a single instant on late handovers.
    internal fun kitTurns(count: Int, pivot: Int, beat: Int): IntArray {
        val step = min(beat,count/4)
        val edge = min(count/8,beat/2)
        val at = pivot.coerceIn(edge+step,count-edge-step)
        return intArrayOf(at,at-step,at+step)
    }

    /** The standard print is already playable. A longer blend must not buy
     * its way past a worse print, nor can a high overall score excuse a new
     * hole, vocal clash or second drum attack. */
    internal fun acceptable(standard: RenderGrade, candidate: RenderGrade, extraLead: Double): Boolean =
        candidate.score >= standard.score && candidate.gap <= standard.gap+.015 &&
            candidate.jump <= standard.jump+.020 && candidate.flams <= standard.flams+.015 &&
            extraLead <= .010

    fun mix(base: FusionOffer, p: StemPair): Result? = mix(base,p) { }

    fun mix(base: FusionOffer, p: StemPair, report: (String) -> Unit): Result? {
        ensureFusionActive()
        val a = Deck(p.a.aligned() ?: return null,p.a.rms)
        val b = Deck(p.b.aligned() ?: return null,p.b.rms)
        if (min(a.rms,b.rms)<.001) return null
        val grade = MixJudge.grade(base.samples,base.time.splitUs,base.layers) ?: return null
        // A pickup may have already brought B's backing into the
        // standard print before the split stems begin. Do not fade
        // its first clear word a second time when replacing that print.
        val firstWord = if (base.span?.enter==p.first && !base.span.cycle &&
            (base.layers?.firstMs ?: Int.MAX_VALUE) < p.first/48-200 &&
            base.time.incomingUs(p.first*1_000_000L/RATE) in 0L..150_000L)
            LeadContinuity.firstWord(a.pcm[LEAD],b.pcm[LEAD],p.first,base.samples) else null
        fun runClassic(): Result? = legacy(base, p, a, b, grade)?.takeUnless {
            if (firstWord?.lostIn(it.offer.samples) != true) false else {
                report("classic:attack")
                true
            }
        }
        // Very short edits have no time to establish an independent phrase.
        if (p.count < 3 * RATE || p.count < 4 * p.beat) return runClassic()
        val notes = PartScore(base, p, a, b)
        val ear = EnsembleReview(p, a.pcm, b.pcm, base.samples, notes.harmony, notes.pulse)
        val reference = ear.measure(base.samples, grade)
        report("std:" + reference.summary())
        var best = reference
        var result: Result? = null
        var arrangedWinner = false
        var scratch: FloatArray? = null
        val needsKeep = notes.sparse && notes.cycle
        fun evaluateClassic(candidate: Result?): Result? {
            if (candidate == null) return null
            val value = MixJudge.grade(candidate.offer.samples, base.time.splitUs, candidate.offer.layers) ?: return null
            val heard = ear.measure(candidate.offer.samples, value)
            report("classic:" + heard.summary())
            return if (heard.score >= best.score && value.stress <= grade.stress + .015 &&
                heard.missing <= reference.missing + .035 &&
                heard.interrupted <= reference.interrupted + .29 &&
                heard.clash <= reference.clash + .018 && value.treble <= grade.treble + .06) {
                best = heard
                Result(candidate.offer, candidate.voiceAt, candidate.drumAt, candidate.bassAt,
                    candidate.changedMs, candidate.dualMs, heard.score, reference.score, "classic", heard)
            } else null
        }
        // Only render the 3-turn legacy fallback eagerly when sparse cycle rendering
        // needs its offer as `keep`. Otherwise evaluate arranged plans first and
        // lazily fall back to legacy() only if no arranged plan passes.
        val eagerClassic = if (needsKeep) runClassic() else null
        if (eagerClassic != null) {
            result = evaluateClassic(eagerClassic)
        }
        val keep = if (needsKeep) eagerClassic?.offer else null
        val render = PartRender(notes, keep)
        if (result == null && keep == null) scratch = eagerClassic?.offer?.samples
        // At most one extra print after the first round. For competing
        // cymbals, keep the strongest otherwise eligible arrangement. In a
        // quiet opening, try carrying a chord under an exposed pickup.
        // Reuse the stems, analysis and scratch and run all checks again.
        val plans = notes.plans
        val entryFloor = best.score + .003
        var retry: PartScore.Plan? = null
        var retryScore = Double.NEGATIVE_INFINITY
        for (index in 0..plans.size) {
            val retrying = index==plans.size
            val plan = if (retrying) {
                if (arrangedWinner) break
                retry ?: notes.sustain() ?: break
            } else plans[index]
            val label = if (retrying && plan===retry) plan.label+"+kit" else plan.label
            ensureFusionActive()
            val output = scratch ?: FloatArray(base.samples.size)
            scratch = output
            val print = render.render(plan,output)
            val value = MixJudge.grade(output,base.time.splitUs,print.layers)
            if (value==null) { report(label+":invalid"); continue }
            val heard = ear.measure(output,value)
            val reason = when {
                value.gap>grade.gap+.015 -> "gap"
                value.jump>grade.jump+.020 -> "jump"
                value.flams>grade.flams+.015 -> "double"
                value.stress>grade.stress+.015 -> "peak"
                firstWord?.lostIn(output)==true -> "attack"
                heard.interrupted>reference.interrupted+.29 -> "word"
                heard.missing>reference.missing+.035 -> "lead"
                heard.clash>reference.clash+.018 -> "duet"
                heard.drift>.12 -> "tone"
                heard.jointMs<reference.jointMs*.62 &&
                    heard.arrangedMs<reference.arrangedMs*.85 -> "thin"
                heard.bars==0 && heard.arrangedMs<min(p.beat/24,p.count/192) &&
                    heard.share<.04 && heard.clash>reference.clash-.04 -> "island"
                print.changedMs<min(500,p.count/96) -> "short"
                if (arrangedWinner) heard.score<=best.score else heard.score<entryFloor -> "rank"
                value.treble>grade.treble+.06 -> "hat"
                else -> "pass"
            }
            if (!retrying && !arrangedWinner && reason=="hat" && heard.score>retryScore) {
                notes.followKit(plan)?.let { retry=it; retryScore=heard.score }
            }
            report(label+":"+heard.summary()+"-"+reason)
            if (reason!="pass") continue
            // Count joint contribution on the final samples. A portion of a
            // protected AI print may come from the previous metered tail.
            val layers = print.layers.copy(dualMs=heard.jointMs)
            val trace = print.meter.finish(output,p.first,print.confidence,keep?.trace)
            scratch = result?.offer?.takeUnless { it===keep }?.samples
            best = heard
            arrangedWinner = true
            val arrangement = label + if (print.pickup) "+air" else ""
            result = Result(FusionOffer(base.time,output,layers,base.span,trace,arrangement),
                plan.voice,plan.drum,plan.bass,print.changedMs,layers.dualMs,
                heard.score,reference.score,arrangement,heard)
        }
        if (result == null && !needsKeep) {
            result = evaluateClassic(runClassic())
        }
        return result
    }

    private fun legacy(base: FusionOffer,p: StemPair,a: Deck,b: Deck,grade: RenderGrade): Result? {
        val voice = release(a,b,p)
        // Only a fresh render has the original lead and hit measurements.
        val measured = base.layers?.takeIf { it.reducedHits >= 0 }
        val t = base.time
        val locked = if (t.native) 0.0 else smooth(1-abs(t.bpmA-t.bpmB)/(.055*max(t.bpmA,t.bpmB)))
        // A long tempo change can smear the separated hats even at the
        // right loudness. Give the dry attacks more weight around the turn.
        val protection = max(locked, if (t.early && p.count>20*RATE) .62 else 0.0)
        val contour = Contour(base.samples,p.first,p.count)
        var best: Result? = null
        var bestChoice = Double.NEGATIVE_INFINITY
        var scratch: FloatArray? = null
        val kit = if (t.early && t.hinged) p.pivot+2*p.beat else p.pivot
        val turns = kitTurns(p.count,kit,p.beat)
        val pickup = if (base.span?.cycle==true && p.first==base.span.enter && p.first+p.count==base.span.leave)
            FloatArray(2*p.count) else null
        for (drum in turns) {
            ensureFusionActive()
            val bar = drum.compareTo(turns[0])
            val bass = if (bar<0) turns[0] else turns[2]
            val output = scratch ?: FloatArray(base.samples.size)
            base.samples.copyInto(output)
            scratch = output
            val mix = if (pickup!=null) cycle(base,p,a,b,drum,bass,voice,output,pickup)
            else render(base.samples,p,a,b,drum,bass,voice,output,contour,protection,t.early,t.early && t.hinged)
            val pcm = mix.pcm
            PhraseMix.protectPeaks(pcm)
            // The blend may be nested in a longer bridge. Do not change the dry handles.
            base.samples.copyInto(pcm,0,0,2*p.first)
            val after = 2*(p.first+p.count)
            base.samples.copyInto(pcm,after,after)
            // Where a protected break uses the standard print, credit only
            // the improved fraction. Keep the full penalty for regressions.
            val overlap = if (measured==null) 0.0 else {
                val covered = (mix.changedMs*48.0/p.count).coerceIn(0.0,1.0)
                val change = mix.leads-measured.leadOverlap
                measured.leadOverlap+max(change,covered*change)
            }
            val layers = base.layers?.copy(dualMs=mix.dualMs,leadOverlap=overlap)
            val candidate = MixJudge.grade(pcm,base.time.splitUs,layers) ?: continue
            if (!acceptable(grade,candidate,measured?.let { mix.leads-it.leadOverlap } ?: 0.0) ||
                mix.changedMs < min(500,p.count/96)) continue
            // A drum change on the phrase boundary wins a near-tie.
            val rank = candidate.score - .002*abs(bar) + .012*mix.dualMs/(p.count/48.0)
            if (rank > bestChoice) {
                scratch = best?.offer?.samples
                bestChoice = rank
                best = Result(FusionOffer(base.time,pcm,layers,base.span,
                    mix.meter.finish(pcm,p.first,mix.wet),aiArrangement="classic"),voice,drum,bass,
                    mix.changedMs,mix.dualMs,candidate.score,grade.score)
            }
        }
        return best
    }

    private class Render(val pcm: FloatArray, val dualMs: Int, val changedMs: Int, val leads: Double,
                         val meter: StageMeter, val wet: DoubleArray? = null)

    /** Compare stereo power in 50 ms cells. Never EQ the output with these
     * filters. They only tell us how far we can move away from the existing
     * mix without hollowing out the bass or pushing the hats to the front. */
    internal class Contour(pcm: FloatArray, first: Int, count: Int) {
        val size = (count+2399)/2400
        private val full = DoubleArray(size)
        private val low = DoubleArray(size)
        private val body = DoubleArray(size)
        private val air = DoubleArray(size)
        init {
            val bass = 1-exp(-2*PI*175/RATE)
            val top = 1-exp(-2*PI*3200/RATE)
            for (ch in 0..1) {
                var l1 = 0.0
                var l2 = 0.0
                var h1 = 0.0
                var h2 = 0.0
                for (k in full.indices) {
                    if (k%16==0) ensureFusionActive()
                    var i = 2*(first+k*2400)+ch
                    val end = 2*(first+min(count,(k+1)*2400))
                    while (i<end) {
                        val x = pcm[i].toDouble()
                        l1 += bass*(x-l1)
                        l2 += bass*(l1-l2)
                        h1 += top*(x-h1)
                        h2 += top*(h1-h2)
                        val high = x-2*h1+h2
                        val mid = h2-l2
                        full[k] += x*x
                        low[k] += l2*l2
                        body[k] += mid*mid
                        air[k] += high*high
                        i += 2
                    }
                }
            }
        }

        // A shared pulse leaves little room for an independent bass envelope.
        // Keep the singer and percussion automation where both prints agree.
        // Relative floors keep nearly silent bands from steering the fader.
        private fun weights(wet: Contour, locked: Double): DoubleArray {
            require(size==wet.size)
            val limits = DoubleArray(size)
            for (k in limits.indices) {
                val floor = .001*max(full[k],wet.full[k]) + .00015
                fun db(dry: Double, next: Double) = 10*log10((next+floor)/(dry+floor))
                val level = abs(db(full[k],wet.full[k]))
                val bass = db(low[k],wet.low[k])
                val mid = abs(db(body[k],wet.body[k]))
                val high = abs(db(air[k],wet.air[k]))
                val weight = maxOf(
                    level / (1.4-.8*locked),
                    abs(bass) / ((if (bass<0) 1.8 else 3.2)*(1-.72*locked)),
                    mid / (2.5-1.55*locked),
                    high / (3.5-2.15*locked)
                )
                // Preserve a real rest and do not try to fix missing notes
                // with a large positive gain. Return to the standard print.
                limits[k] = (1-smooth((level-4)/4)) / max(1.0,weight)
            }
            // Anticipate the next cell and release over at least a tenth
            // of a second. A single bad edit should not become a zipper.
            for (k in limits.lastIndex-1 downTo 0) limits[k] = min(limits[k],limits[k+1]+.48)
            for (k in 1 until size) limits[k] = min(limits[k],limits[k-1]+.36)
            return limits
        }

        fun protect(base: FloatArray, pcm: FloatArray, first: Int, count: Int, locked: Double,
                    amount: DoubleArray, preserveBreaks: Boolean = false) {
            val wet = Contour(pcm,first,count)
            val limits = weights(wet,locked)
            // A large tempo ramp can put a syncopated break between two
            // loud beats. Do not deepen it, even if the average level agrees.
            // Protect the attack and release together with the short rest.
            if (preserveBreaks) {
                fun db(v: Double) = 10*log10(v+1e-8)
                for (k in 3 until size-3) {
                    fun risk(x: DoubleArray): Double {
                        val left = db((x[k-3]+x[k-2])*.5)
                        val right = db((x[k+2]+x[k+3])*.5)
                        return max(abs(right-left)-7,min(left,right)-db(x[k])-5)
                    }
                    val before = risk(full)
                    val after = risk(wet.full)
                    if (after<0 || after<=before) continue
                    for (j in max(0,k-6)..min(size-1,k+6)) {
                        val keep = smooth((abs(j-k)-3)/3.0)
                        limits[j] = min(limits[j],keep)
                    }
                }
            }
            for (k in limits.indices) {
                if (k%16==0) ensureFusionActive()
                val left = min(limits[k],limits[max(0,k-1)])
                val right = min(limits[k],limits[min(k+1,limits.lastIndex)])
                if (left==1.0 && right==1.0) continue
                val n = min(2400,count-k*2400)
                var share = 0.0
                for (i in 0 until n) {
                    val w = left+(right-left)*smooth(i.toDouble()/n)
                    share += w
                    val index = 2*(first+k*2400+i)
                    for (j in index..index+1)
                        pcm[j] = (base[j]+w*(pcm[j]-base[j])).toFloat()
                }
                amount[k] *= share/n
            }
        }
    }

    /** The repeated-phrase route has an intentional spectral sweep and localized
     * pickup alignment. Shape the sources *before* that pass so the isolated lanes
     * follow those edits too. Replacing the final sweep with a broadband blend
     * would bring back the two independent kits and erase the outgoing bass. */
    private fun cycle(base: FusionOffer, p: StemPair, a: Deck, b: Deck,
                      drum: Int, bass: Int, voice: Int, out: FloatArray, intro: FloatArray): Render {
        val beat = p.beat.toDouble()
        val old = FloatArray(9)
        val next = FloatArray(9)
        val drumBody = FloatArray(2)
        val shelf = (1-exp(-2*PI*4400/RATE)).toFloat()
        fun gains(i: Int, g: FloatArray) {
            val fade = smooth(i/(.48*beat))*smooth((p.count-1-i)/(.48*beat))
            val early = smooth(i/(beat*2.0))
            val turn = smooth((i-drum)/(.84*beat)+.58)
            val under = smooth((i-bass)/(.83*beat)+1)
            val release = smooth((i-voice)/(.49*beat)+.5)
            val left = a.at(a.voice,i)
            val right = b.at(b.voice,i)
            val hit = a.at(a.hits,i)
            val response = b.at(b.hits,i)
            val hold = b.sparse*under
            val finish = smooth((i-p.pivot)/beat/4.0)
            g[DRUM] = (1+fade*(.09*early*(1-turn)-turn*(.07+.39*response))).toFloat()
            g[DRUM+4] = (1-fade*(.40*hit*(1-turn)+.065*turn)).toFloat()
            // If the next phrase has no bass of its own, leave room under
            // the vocal pickup and carry the bass note across the kit swap.
            val pickup = b.sparse*early*(1-turn)
            g[BASS] = (1+fade*(.11*hold+.26*hold*finish-.65*under*(1-b.sparse)-.072*pickup)).toFloat()
            g[BASS+4] = (1-.88*fade*(1-under)).toFloat()
            // Backing vocals and processed doubles can be classified as
            // accompaniment. Once the phrase resolves, let a sparse pickup
            // own the midrange without removing the outgoing kit or bass.
            val answer = b.sparse*smooth((i-p.pivot)/beat/.86+.10)
            g[BED] = (1+fade*(.14*early*(1-turn)-.56*answer*(1-.82*finish))).toFloat()
            g[BED+4] = (1+fade*(.064*early*(1-turn)-.055*turn+.12*finish)).toFloat()
            g[LEAD] = ((1+fade*.136*early*(1-release))*(1-.96*fade*right*release)).toFloat()
            g[LEAD+4] = (1-.96*fade*left*(1-release)).toFloat()
            // Keep the shaker's high edge when backing off the second kick.
            g[8] = (.43*fade*b.sparse*smooth((i-p.pivot)/(.45*beat)+.92)*
                (1-smooth((i-p.pivot)/(.80*beat)-.16))).toFloat()
        }
        val meter = StageMeter(p.count)
        gains(0,old)
        var k = 0
        while (k < p.count) {
            if (k%9600==0) ensureFusionActive()
            val end = min(k+120,p.count)
            gains(end-1,next)
            for (j in next.indices) next[j] = (next[j]-old[j])/(end-k)
            for (i in k until end) {
                for (ch in 0..1) {
                    val j = 2*i+ch
                    var l = 0f
                    var r = 0f
                    for (lane in 0..3) {
                        l += a.pcm[lane][j]*old[lane]
                        r += b.pcm[lane][j]*old[lane+4]
                    }
                    out[2*p.first+j] = l
                    val hit = b.pcm[DRUM][j]
                    drumBody[ch] += shelf*(hit-drumBody[ch])
                    intro[j] = r+(hit-drumBody[ch])*old[8]
                    if (i%8 == 0) {
                        meter.sample(i,ch,0,a.pcm[DRUM][j]*old[0],a.pcm[BASS][j]*old[1],
                            a.pcm[BED][j]*old[2],a.pcm[LEAD][j]*old[3])
                        meter.sample(i,ch,1,hit*old[4]+(hit-drumBody[ch])*old[8],b.pcm[BASS][j]*old[5],
                            b.pcm[BED][j]*old[6],b.pcm[LEAD][j]*old[7])
                    }
                }
                for (j in old.indices) old[j] += next[j]
            }
            k = end
        }
        val t = base.time
        val layers = PhraseMix.blend(out,intro,p.first,p.first+p.count,
            PhraseMix.Clock(t.bpmA,t.bpmB),p.harmony,a.pcm[LEAD],b.pcm[LEAD],meter)
        // Join the preceding unmodified ramp and the normal decoder seamlessly.
        val edge = min(4800,p.count/4)
        for (i in 0 until edge) {
            val w = smooth(i.toDouble()/edge).toFloat()
            for (ch in 0..1) {
                val l = 2*(p.first+i)+ch
                val r = 2*(p.first+p.count-1-i)+ch
                out[l] = base.samples[l]+w*(out[l]-base.samples[l])
                out[r] = base.samples[r]+w*(out[r]-base.samples[r])
            }
        }
        return Render(out,layers.dualMs,changed(out,base.samples,p),layers.leadOverlap,meter)
    }

    private fun changed(pcm: FloatArray, base: FloatArray, p: StemPair): Int {
        var frames = 0
        for (first in p.first until p.first+p.count step 2400) {
            val end = min(p.first+p.count,first+2400)
            var error = 0.0
            var dry = 0.0
            for (i in 2*first until 2*end) {
                val d = pcm[i]-base[i]
                error += d*d
                dry += base[i]*base[i]
            }
            if (error > max((end-first)*2e-10,dry*.00001)) frames += end-first
        }
        return frames/48
    }

    private fun render(base: FloatArray, p: StemPair, a: Deck, b: Deck,
                       drum: Int, bass: Int, voice: Int, out: FloatArray,
                       contour: Contour, locked: Double, earlyExit: Boolean, ramp: Boolean): Render {
        val beat=p.beat.toDouble()
        val ap=(sqrt(b.rms/a.rms)).coerceIn(.78,1.18)
        val bp=(1.0/ap).coerceIn(.78,1.18)
        val stem=FloatArray(10)
        val next=FloatArray(10)
        // This clock runs once over the entire bridge, never restarting at a model seam.
        val width = min(p.pivot,p.count-p.pivot).toDouble()
        val fade = min(p.count*.19,beat*.76)
        val keyFit = smooth((p.harmony+.56)/.86)
        val handoff = min(beat*6.0,width*1.35)
        val edge = min(beat*1.95,p.count*.15)
        // On a sparse incoming pickup, hand the low end away over a phrase
        // instead of waiting for the outgoing full-band drums to drop out.
        val sparseSpan = min(p.pivot*.86,beat*13)
        // Estimate the pickup on its own. A loud downbeat just after the
        // handoff must not mask a much quieter intro in the track-wide RMS.
        val earlyEnd = max(1,p.pivot-p.beat/2)
        val earlyBed = sqrt(energy(b.pcm[BED],0,earlyEnd))
        val earlyLow = sqrt(energy(b.pcm[BASS],0,earlyEnd)+energy(b.pcm[LEAD],0,earlyEnd))
        val light = smooth((.35-earlyLow/max(.001,earlyBed))/.28)*
            smooth((p.pivot/beat-7.0)/7.0)*smooth(earlyBed/.024)
        val open = light*smooth((a.rms/max(.001,earlyBed)-1.3)/1.85)
        val support = open*smooth((a.rms/max(.001,earlyBed)-1.8)/2.7)
        // In extended compatible phrases the upper part of the incoming
        // rhythm and sustained backing can anticipate the low drum switch.
        val longBed = keyFit*smooth((p.count.toDouble()/RATE-16.0)/8.0)
        val bedShare = .14+.12*keyFit+.095*longBed
        val bodySpan = handoff + (.42+.45*keyFit)*(2*width-handoff)
        fun gains(i: Int, g: FloatArray) {
            val u = i.toDouble()/p.count
            val inStep = smooth(i/edge)
            val outStep = smooth((p.count-i)/edge)
            val drumTurn = smooth((i-drum)/(.93*beat)+.68)
            val bassTurn = smooth((i-bass)/(.68*beat)+.78)
            val body = .25*smooth(u)+.75*smooth((i-p.pivot)/bodySpan+.53)
            val av = a.at(a.voice,i)
            val bv = b.at(b.voice,i)
            val leftLead = a.at(a.phrase,i)
            val rightLead = b.at(b.phrase,i)
            val contention = min(leftLead,rightLead)
            val sing = smooth((i-voice)/min(beat*(.85-.73*contention),p.count*.24)+.5)
            val ah = a.at(a.hits,i)
            val bh = b.at(b.hits,i)
            val hit = max(ah,bh)
            val hand = smooth((i-drum+beat*.46)/(.46*beat))
            val kit = drumTurn*(1-hit)+hand*hit
            val sustain = b.sparse*smooth((i-p.pivot)/beat+1)
            val lift = open*smooth((i-p.pivot)/sparseSpan+1.14)
            val resolve = 1-.52*lift
            val intro = support*inStep*(1-smooth((i-p.pivot)/beat+1.32))
            val incomingBed = (bedShare+(1-bedShare)*sin(body*PI/2))*(1-.32*b.sparse*outStep)
            val outgoingBed = cos(body*PI/2)+(bedShare+sustain*(.72-bedShare))*(1-cos(body*PI/2))
            val early = inStep*(.22+.13*keyFit+.11*longBed)
            val late = outStep*(.20+.11*keyFit)
            // A drum is divided into weight and air at render time. One kick owns
            // the downbeat, while hats and brushes can be heard a few bars earlier.
            g[DRUM] = (resolve*(1-.96*kit)*(1-.80*bh*kit)*ap*outStep).toFloat()
            g[DRUM+4] = ((.04+.96*kit)*(1-.80*ah*(1-kit))*bp*inStep).toFloat()
            g[8] = ((1-(1-late)*kit)*(1-.75*bh*kit)*ap*outStep).toFloat()
            g[9] = ((early+(1-early)*kit)*(1-.76*ah*(1-kit))*bp*inStep).toFloat()
            g[BASS] = (resolve*(1-bassTurn+.74*sustain*bassTurn)*ap*outStep).toFloat()
            g[BASS+4] = (bassTurn*bp*inStep).toFloat()
            g[BED] = (outgoingBed*ap*(1-.14*bv*incomingBed)*outStep).toFloat()
            g[BED+4] = ((1+.115*lift+.87*intro)*incomingBed*bp*(1-.14*av*outgoingBed)*inStep).toFloat()
            // A solo word may ring over an instrumental pickup. If both leads
            // are active, keep the incoming consonant and the outgoing resolution.
            // Finish the outgoing line in gaps between the incoming answers.
            val carry = if (earlyExit) .88*(1-smooth((i-p.pivot)/beat/16.0)) else 0.0
            val response = max(carry,(.42+.47*b.sparse)*outgoingBed)
            g[LEAD] = ((1-sing+sing*(1-rightLead)*response)*ap*outStep).toFloat()
            g[LEAD+4] = ((sing+(1-sing)*(1-leftLead)*.44*incomingBed)*bp*inStep).toFloat()
        }
        val meter = StageMeter(p.count)
        gains(0,stem)
        val powerA = DoubleArray((p.count+2399)/2400)
        val powerB = DoubleArray(powerA.size)
        val drumA = FloatArray(2)
        val drumB = FloatArray(2)
        val cutoff = (1-exp(-2*PI*1250/RATE)).toFloat()
        val leads = LeadMeter()
        var k = 0
        while (k<p.count) {
            if (k%9600==0) ensureFusionActive()
            val stop = min(p.count,k+120)
            gains(stop-1,next)
            for (j in next.indices) next[j] = (next[j]-stem[j])/(stop-k)
            val group = k/2400
            for (i in k until stop) {
                var laL = 0.0
                var laR = 0.0
                var lbL = 0.0
                var lbR = 0.0
                for (ch in 0..1) {
                    val idx = i*2+ch
                    val da = a.pcm[DRUM][idx]
                    val db = b.pcm[DRUM][idx]
                    drumA[ch] += cutoff*(da-drumA[ch])
                    drumB[ch] += cutoff*(db-drumB[ch])
                    val la = a.pcm[LEAD][idx]*stem[LEAD]
                    val lb = b.pcm[LEAD][idx]*stem[LEAD+4]
                    if (ch==0) {
                        laL = la.toDouble()
                        lbL = lb.toDouble()
                    } else {
                        laR = la.toDouble()
                        lbR = lb.toDouble()
                    }
                    val x = la + a.pcm[BED][idx]*stem[BED] + a.pcm[BASS][idx]*stem[BASS] +
                        drumA[ch]*stem[DRUM] + (da-drumA[ch])*stem[8]
                    val y = lb + b.pcm[BED][idx]*stem[BED+4] + b.pcm[BASS][idx]*stem[BASS+4] +
                        drumB[ch]*stem[DRUM+4] + (db-drumB[ch])*stem[9]
                    powerA[group] += (x*x).toDouble()
                    powerB[group] += (y*y).toDouble()
                    out[2*p.first+idx] = x+y
                    if (i%8 == 0) {
                        meter.sample(i,ch,0,drumA[ch]*stem[0]+(da-drumA[ch])*stem[8],
                            a.pcm[BASS][idx]*stem[1],a.pcm[BED][idx]*stem[2],la)
                        meter.sample(i,ch,1,drumB[ch]*stem[4]+(db-drumB[ch])*stem[9],
                            b.pcm[BASS][idx]*stem[5],b.pcm[BED][idx]*stem[6],lb)
                        meter.balance(i,x.toDouble(),y.toDouble())
                    }
                }
                leads.sampleStereo(laL,laR,lbL,lbR,i)
                for (j in stem.indices) stem[j] += next[j]
            }
            k = stop
        }

        // Compute local loudness before writing any corrected sample. Interpolate
        // gain every frame to avoid a 50 Hz staircase in long quiet passages.
        val hop = 960
        val size = (p.count+hop-1)/hop+1
        val gains = DoubleArray(size)
        val safety = DoubleArray(size)
        var gain = 1.0
        var wet = 0.0
        for (j in gains.indices) {
            val lo = p.first+max(0,j*hop-8640)
            val hi = p.first+min(p.count,j*hop+8640)
            val expected = energy(base,lo,hi)
            val actual = energy(out,lo,hi)
            val quietIntro = open*smooth((j*hop-p.pivot)/sparseSpan+1.14)
            val target = sqrt((expected+.000001)/(actual+.000001)).pow(1-.42*quietIntro)
            gain += .23*(target.coerceIn(.58,1.40)-gain)
            gains[j] = gain
            val safe = smooth((actual/(expected+.000001)-.05)/.30)*
                smooth((expected/(actual+.000001)-.05)/.24)
            wet += .24*(safe-wet)
            safety[j] = wet
        }
        val amount = DoubleArray(powerA.size)
        for (group in powerA.indices) {
            val first = group*2400
            val end = min(first+2400,p.count)
            for (i in first until end) {
                val j = i/hop
                val t = (i%hop).toDouble()/hop
                val level = gains[j]+t*(gains[j+1]-gains[j])
                val safe = safety[j]+t*(safety[j+1]-safety[j])
                val pickup = b.sparse*smooth((i-p.pivot)/beat/2.5)
                val share = safe*(.94-(.51-.37*open)*pickup)*smooth(i/fade)*smooth((p.count-1-i)/fade)
                amount[group] += share
                for (ch in 0..1) {
                    val idx = 2*(p.first+i)+ch
                    val change = share*(level*out[idx]-base[idx])
                    out[idx] = (base[idx]+change).toFloat()
                }
            }
        }
        contour.protect(base,out,p.first,p.count,locked,amount,ramp)
        var dual = 0
        var changed = 0
        for (group in powerA.indices) {
            val first = group*2400
            val end = min(first+2400,p.count)
            val n = end-first
            var delta = 0.0
            var dry = 0.0
            for (idx in 2*(p.first+first) until 2*(p.first+end)) {
                val change = out[idx]-base[idx]
                delta += change*change
                dry += base[idx]*base[idx]
            }
            // Count audible, nontrivial changes and dual contributions separately.
            // For dual time use the same -24 dB relative and -32 dB reference
            // gates as the standard mixer. Dry handles never count as AI.
            if (amount[group] > n*.10 && delta > max(n*2e-10,dry*.00001)) {
                changed += n
                val l = powerA[group]
                val r = powerB[group]
                if (min(l,r) >= max(l,r)*.003981 && l > a.rms*a.rms*.000631*2*n &&
                    r > b.rms*b.rms*.000631*2*n) dual += n
            }
        }
        return Render(out,dual/48,changed/48,leads.overlap(),meter,amount)
    }
}
