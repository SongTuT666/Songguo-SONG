package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Source offsets are relative to the decoded windows. B[endSecB] follows the final sample. */
internal class AdaptiveBridge(
    val samples: FloatArray,
    val startSecA: Double,
    val endSecB: Double,
    val splitUs: Long,
    val choice: String,
    val span: StemSpan? = null,
)

/**
 * Original-speed route for pairs without a reliable phrase match. Slide the two real
 * edges against one another, then switch the bass, body and air at different times.
 * Neither a beat grid nor a silent gap is required. Never stretch or loop a syllable.
 */
internal object AdaptiveMix {
    private const val RATE = TransitionEngine.RATE
    private const val HOP = RATE / 100
    private const val HALF_PI = PI / 2.0
    private const val EPS = 1e-9
    private val bassCoeff = 1.0 - exp(-2.0 * PI * 165.0 / RATE)
    private val bodyCoeff = 1.0 - exp(-2.0 * PI * 2350.0 / RATE)

    private fun unit(x: Double) = x.coerceIn(0.0, 1.0)
    private fun ease(x: Double): Double {
        val u = unit(x)
        return u * u * (3.0 - 2.0 * u)
    }

    // 100 measurements per second. Keep stereo energy even for a phase-inverted
    // recording. Centre-weighted midrange is a masking risk, not a vocal stem.
    internal class Edge(val pcm: FloatArray) {
        val frames = pcm.size / 2
        val count = (frames + HOP - 1) / HOP
        val level = DoubleArray(count)
        val bass = DoubleArray(count)
        val body = DoubleArray(count)
        val air = DoubleArray(count)
        val lead = DoubleArray(count)
        val hit = DoubleArray(count)
        val accent = DoubleArray(count)
        var first = 0
        var end = count
        var ref = 0.0

        fun analyze(): Boolean {
            var lowL = 0.0
            var lowR = 0.0
            var topL = 0.0
            var topR = 0.0
            for (i in 0 until count) {
                if (i % 32 == 0) ensureFusionActive()
                val from = i * HOP
                val to = min(frames, from + HOP)
                var side = 0.0
                var lo = 0.0
                var mid = 0.0
                var hi = 0.0
                var power = 0.0
                for (j in from until to) {
                    val l = pcm[j * 2].toDouble()
                    val r = pcm[j * 2 + 1].toDouble()
                    lowL += bassCoeff * (l - lowL)
                    lowR += bassCoeff * (r - lowR)
                    topL += bodyCoeff * (l - topL)
                    topR += bodyCoeff * (r - topR)
                    val ml = topL - lowL
                    val mr = topR - lowR
                    lo += lowL * lowL + lowR * lowR
                    mid += ml * ml + mr * mr
                    side += (ml - mr) * (ml - mr)
                    hi += (l - topL) * (l - topL) + (r - topR) * (r - topR)
                    power += l * l + r * r
                }
                val n = 2.0 * (to - from)
                if (!power.isFinite()) return false
                level[i] = sqrt(power / n)
                bass[i] = sqrt(lo / n)
                body[i] = sqrt(mid / n)
                air[i] = sqrt(hi / n)
                lead[i] = unit(1.0 - .5 * side / (mid + EPS)) *
                    unit(1.7 * mid / (lo + mid + hi + EPS) - .25)
            }
            val sorted = level.copyOf().apply { sort() }
            ref = max(sorted[count * 85 / 100], sorted.last() * .10)
            val gate = max(.00003, ref * .014)
            first = level.indexOfFirst { it > gate }
            if (first < 0) return false
            end = level.indexOfLast { it > gate } + 1
            // Include a soft consonant or a reverb edge in the overlap.
            first = max(0, first - 3)
            end = min(count, end + 3)
            for (i in first until end) {
                fun rise(band: DoubleArray, floor: Double): Double {
                    val now = band[i]
                    val before = if (i == 0) 0.0 else
                        (band[i - 1] + band[max(0, i - 2)] + band[max(0, i - 3)]) / 3.0
                    return unit((now - before * 1.14) / (now + floor * ref + EPS))
                }
                val kick = rise(bass, .22)
                val attack = .40 * kick + .25 * rise(body, .16) + .58 * rise(air, .05)
                hit[i] = unit((attack - .11) * 1.55)
                accent[i] = .5 * hit[i] + .5 * kick
                lead[i] *= unit(level[i] / ref * 2.0) * (1.0 - .75 * hit[i])
            }
            return true
        }

        fun mean(values: DoubleArray, from: Int, to: Int): Double {
            var sum = 0.0
            for (i in from until to) sum += values[i]
            return sum / (to - from).coerceAtLeast(1)
        }

        fun strength(i: Int) = unit(level[i] / ref * 1.35)
    }

    private class PulseHint(val period: Int, val confidence: Double)

    // Use autocorrelation of local attacks only to choose a useful length. Actual
    // alignment below compares individual events, including pickups and offbeats.
    private fun pulse(edge: Edge, from: Int, to: Int): PulseHint {
        val x = edge.hit
        var norm = 0.0
        for (i in from until to) norm += x[i] * x[i]
        if (norm < .85) return PulseHint(0, 0.0)
        fun corr(lag: Int): Double {
            var sum = 0.0
            for (i in from + lag until to) sum += x[i] * x[i - lag]
            return sum / norm
        }
        var best = 0.0
        var period = 0
        for (lag in 33..88) {
            val score = corr(lag) + .55 * max(corr(lag * 2), max(corr(lag * 2 - 1), corr(lag * 2 + 1)))
            if (score > best) {
                period = lag
                best = score
            }
        }
        return PulseHint(period, unit((best - .20) / .78))
    }

    private class Plan(
        val overlap: Int, val pivot: Int, val conflict: Double, val brightness: Double,
        val locked: Double, val impact: Double, val beat: Double, val choice: MixChoice,
        val end: Int = 0, val early: Boolean = false,
    )

    /**
     * A strong final stop can leave a bed of room sound for several
     * seconds. There are many plausible hits in applause. Align to
     * the level change instead of maximising an accidental hit match.
     * Units are 10 ms RMS hops. No cue is inferred from the track tag.
     */
    internal fun roomRelease(a: Edge): Pair<Int,Int>? {
        if (a.end<240 || a.ref<=0) return null
        val end=(a.end-5 downTo a.end-40).firstOrNull {
            a.mean(a.level,it-5,it+5)>.018*a.ref
        } ?: return null
        if ((end+5 until a.end).any { a.level[it]>.08*a.ref }) return null
        var best=.0
        var stop=-1
        for (i in max(40,end-650)..end-145) {
            val live=a.mean(a.level,i-34,i)/a.ref
            val quiet=a.mean(a.level,i+5,i+53)/a.ref
            val fall=live-1.6*quiet
            if (live<.62 || quiet>.35*live || fall<=best) continue
            val room=a.mean(a.level,i+55,end-35)/a.ref
            if (room !in .065..0.45 || (i+55 until end).any { a.level[it]>.85*a.ref }) continue
            best=fall
            stop=i
        }
        return if (stop<0) null else stop to end
    }

    // A long mastered fade can cross below the measured tail gate
    // before Media3 starts priming the next period. Only allow the
    // early clock if the end of the recording also reaches a low
    // absolute floor. Edge.end is AFTER the last audible stereo block.
    internal fun hasQuietTail(a: Edge): Boolean {
        if (a.ref <= 0 || a.count - a.end !in 720..2500) return false
        val floor = min(.00080, .006*a.ref)
        return (a.count-80 until a.count).all { a.level[it] <= floor }
    }

    private fun plans(a: Edge, b: Edge, harmony: PairHarmony, detailed: Boolean,
                      pickup: Boolean = false): List<Plan> {
        val audible = max(25, min(a.end - a.first, b.end - b.first))
        // Bound the unmetered overlap by how far ahead Media3 can prime B.
        val limit = if (detailed) min(1350,2*(864-(a.count-a.end))).coerceAtLeast(560) else 560
        val maxLength = minOf(min(limit, audible), a.end - 85, b.count - b.first - 85)
        if (maxLength < 25) return emptyList()
        val extend = detailed && hasQuietTail(a)
        val a0 = max(a.first, a.end - 760)
        val b1 = min(b.end, b.first + 760)
        val pa = pulse(a, a0, a.end)
        val pb = pulse(b, b.first, b1)
        val beat = (pa.period + pb.period) * .5
        val drums = min(pa.confidence, pb.confidence)
        val locked = drums * unit(1.0 - abs(pa.period - pb.period) / max(1.0, .11 * beat))
        val voiceA = a.mean(a.lead, max(a0, a.end - 120), a.end)
        val voiceB = b.mean(b.lead, b.first, min(b1, b.first + 120))
        val conflict = sqrt(voiceA * voiceB)
        val bodyShift = (voiceA - voiceB) * .16
        val brightA = a.mean(a.air, a0, a.end) / a.ref
        val brightB = b.mean(b.air, b.first, b1) / b.ref
        val brightness = ((brightB - brightA) * 3.2).coerceIn(-1.0, 1.0)
        val decay = 1.0 - unit(a.mean(a.level, max(a0, a.end - 75), a.end) / a.ref * 2.0)
        val loose = 245.0 + 110 * decay - 116 * drums
        val normal = ((loose + locked * (beat * 6 - loose)) *
            (1.0 - .73 * conflict)).coerceIn(50.0, max(50.0, maxLength.toDouble()))

        // An unmetered overlap is long only if there is no strong competing
        // pulse. A pair with two incompatible drum grids keeps its short cut.
        val target = if (detailed) {
            val room = max(locked, (1.0-max(pa.confidence,pb.confidence))*(1-.48*conflict))
            val desired = (if (locked>.35) beat*23 else 1110.0)*(1-.24*conflict)
            (normal+(desired-normal)*room).coerceIn(normal,max(normal,maxLength.toDouble()))
        } else normal

        if (pickup && b.first+48<b.end && b.mean(b.level,b.first,b.first+48)>.14*b.ref) {
            roomRelease(a)?.let { (stop,end) ->
                val room=end-stop
                val lead=(room*2/5).coerceIn(60,215)
                val length=room+lead
                val pivot=lead+room/6
                val left=(stop+room/6)*.01
                val right=(b.first+pivot)*.01
                if (length<=maxLength && stop-lead>85 && a.count-(stop+room/6)<855) {
                    val h=harmony.match(left,right,.5,.5)
                    val supply=a.mean(a.level,stop+35,end-35)/a.ref
                    val prior=unit(.49+.13*h-.14*conflict+.11*unit(supply*4))
                    val choice=MixChoice("release",prior,1,harmony.keys(left,right),h)
                    return listOf(Plan(length,pivot,conflict,brightness,.0,.0,.5,choice,end))
                }
            }
        }

        // Keep a distinct overlap per 250 ms region, so an unmetered
        // track can also be judged on the resulting stereo audio.
        val buckets = arrayOfNulls<Plan>(maxLength/25+1)
        val ranks = DoubleArray(buckets.size) { Double.NEGATIVE_INFINITY }
        for (n in 25..maxLength) {
            if (n % 32 == 0) ensureFusionActive()
            val start = a.end - n
            var match = 0.0
            var weights = 0.0
            var masking = 0.0
            var gap = 0.0
            var pivot = n / 2
            var pivotScore = Double.NEGATIVE_INFINITY
            var impact = 0.0
            for (k in 0 until n) {
                val x = start + k
                val y = b.first + k
                val u = k.toDouble() / n
                val span = 4 * u * (1 - u)
                val near = max(a.hit[x], .60 * max(a.hit[max(0, x - 1)], a.hit[min(a.count - 1, x + 1)]))
                match += near * b.hit[y]
                weights += near * near + b.hit[y] * b.hit[y]
                masking += span * a.lead[x] * b.lead[y]
                val sa = a.strength(x)
                val sb = b.strength(y)
                gap += span * (1.0 - max(sa, sb))
                if (u < .23 || u > .77) continue
                if (detailed && !extend && a.count-a.end+n-k > 900) continue
                val accent = b.accent[y] * (.60 + .40 * a.accent[x])
                val location = u - .5 - bodyShift
                // Favour a strong incoming accent at a valley in the outgoing line.
                val score = .68 * accent + .25 * (sb - sa) - .42 * a.lead[x] * b.lead[y] -
                    4.8 * location * location
                if (score > pivotScore) {
                    pivotScore = score
                    pivot = k
                    impact = accent
                }
            }
            val distance = (n - target) / target
            val at = (start+pivot)*.01
            val bt = (b.first+pivot)*.01
            val period = if (locked > .15) beat*.01 else .5
            val h = harmony.match(at,bt,period,period)
            val score = .24*h*min(1.0,n/160.0) + (1.35 + .95 * locked) * match / (weights + .75) + .35 * pivotScore -
                .87 * distance * distance - (1.1 * masking + 1.5 * gap) / n
            val region = n/25
            if (score > ranks[region]) {
                ranks[region] = score
                buckets[region] = Plan(n, pivot, conflict, brightness, locked, impact, period,
                    MixChoice("native",unit(.50+.30*score),maxLength-24,harmony.keys(at,bt),h),
                    early = extend && a.count-start-pivot > 865)
            }
        }
        val selected = ArrayList<Plan>(3)
        for (index in buckets.indices.sortedByDescending { ranks[it] }) {
            val candidate = buckets[index] ?: continue
            if (selected.any { abs(it.overlap-candidate.overlap)<22 }) continue
            selected.add(candidate)
            if (selected.size == 3) break
        }
        return selected
    }

    // A narrow-band pickup can be in counterphase at exactly the best onset match.
    // In that case move the whole incoming clip a few ms, never just one channel.
    private fun phaseOffset(a: Edge, b: Edge, x: Int, y: Int, pivot: Int): Int {
        fun coherence(delta: Int): Double {
            var aa = 0.0
            var bb = 0.0
            var ab = 0.0
            for (k in pivot - 4 * HOP until pivot + 4 * HOP step 7) {
                val ai = (x + k + delta) * 2
                val bi = (y + k) * 2
                for (c in 0..1) {
                    val v = a.pcm[ai + c].toDouble()
                    val w = b.pcm[bi + c].toDouble()
                    aa += v * v
                    bb += w * w
                    ab += v * w
                }
            }
            return ab / sqrt(aa * bb + EPS)
        }
        var best = coherence(0)
        if (best >= -.3) return 0
        var shift = 0
        for (d in -288..288 step 12) {
            val score = min(.12, coherence(d)) - abs(d) * .00045
            if (score > best) {
                best = score
                shift = d
            }
        }
        return shift
    }

    // Complementary bands reconstruct the unfiltered input exactly at both ends.
    internal class Filter {
        private val low = DoubleArray(2)
        private val top = DoubleArray(2)
        fun sample(x: Float, ch: Int, bass: Double, body: Double, air: Double): Double {
            low[ch] += bassCoeff * (x - low[ch])
            top[ch] += bodyCoeff * (x - top[ch])
            return x * air + top[ch] * (body - air) + low[ch] * (bass - body)
        }
    }

    private class Gains {
        var low = 0.0
        var mid = 0.0
        var high = 0.0
        fun set(bass: Double, body: Double, air: Double, gain: Double) {
            low = bass * gain
            mid = body * gain
            high = air * gain
        }
    }

    private fun mix(a: Edge, b: Edge, p: Plan, out: FloatArray, lead: Int, x: Int, y: Int, length: Int) {
        val fa = Filter()
        val fb = Filter()
        val ga = Gains()
        val gb = Gains()
        val ta = Gains()
        val tb = Gains()
        val ratio = (a.ref / b.ref).pow(.25).coerceIn(.74, 1.35)
        val pivot = p.pivot * HOP.toDouble() / length
        // No tempo change. Decompose only the actual overlap, even on the
        // low-memory route, and leave a single lead above the two beds.
        val left = a.pcm.copyOfRange(2*x,2*(x+length))
        val right = b.pcm.copyOfRange(2*y,2*(y+length))
        val lineA = VocalSplit.analyze(left)
        val lineB = VocalSplit.analyze(right)
        val drums = DrumFusion.arrange(DrumFusion.analyze(left),DrumFusion.analyze(right),
            0.0,0.0,length.toDouble()/RATE,p.pivot*.01,p.beat)
        val dg = DoubleArray(6)
        var pullA = 0.0
        var pullB = 0.0
        val bassWidth = min(.48, (26.0 - 13 * p.locked - 8 * p.impact) / p.overlap)
        val bassCenter = drums.bassPivot * RATE / length - .45 * p.impact * bassWidth
        val bodyWidth = (.92 - .57 * p.conflict) * (1+.43*min(0.0,p.choice.harmony))
        val airCenter = pivot - .13 + .1 * p.brightness
        fun envelope(frame: Int) {
            val u = frame.toDouble() / (length - 1)
            val k = min(p.overlap - 1, frame / HOP)
            val i = (if (p.end!=0) p.end else a.end) - p.overlap + k
            val j = b.first + k
            val va = a.mean(a.level, max(0, i - 6), min(a.count, i + 7)) / a.ref
            val vb = b.mean(b.level, max(0, j - 6), min(b.count, j + 7)) / b.ref
            // A centre-heavy pickup can begin with a word rather than a beat.
            // Keep its body audible beneath the other line even on a short handoff.
            val holdA = .36 * a.mean(a.lead, max(0, i - 6), min(a.count, i + 7))
            val holdB = .36 * b.mean(b.lead, max(0, j - 6), min(b.count, j + 7))
            // Sweep through a decaying phrase earlier, wait for a quiet pickup.
            val balance = .15 * (unit(vb * 1.6) - unit(va * 1.6))
            val bass = ease((u - bassCenter) / bassWidth + .5) * HALF_PI
            val body = ease((u + balance - pivot) / bodyWidth + .5) * HALF_PI
            val air = ease((u + .5 * balance - airCenter) / 1.08 + .5) * HALF_PI
            val middle = 4 * u * (1 - u)
            val enter = ease(frame / (HOP * 2.0))
            val leave = ease((length - 1 - frame) / (HOP * 2.0))
            val gainA = 1 + (1 / ratio - 1) * middle
            val gainB = 1 + (ratio - 1) * middle
            ga.set(cos(bass) * leave, max(holdA, cos(body)) * leave, cos(air) * leave, gainA)
            gb.set(sin(bass) * enter, max(holdB, sin(body)) * enter, sin(air) * enter, gainB)
            drums.gains(frame.toDouble()/RATE,dg)
            ga.low *= dg[0]
            ga.mid *= dg[1]
            ga.high *= dg[2]
            gb.low *= dg[3]
            gb.mid *= dg[4]
            gb.high *= dg[5]
            // Even a very early accent or quiet tail must not step at the dry joins.
            if (enter < 1) {
                ga.low += (1 - ga.low) * (1 - enter)
                ga.mid += (1 - ga.mid) * (1 - enter)
                ga.high += (1 - ga.high) * (1 - enter)
            }
            if (leave < 1) {
                gb.low += (1 - gb.low) * (1 - leave)
                gb.mid += (1 - gb.mid) * (1 - leave)
                gb.high += (1 - gb.high) * (1 - leave)
            }
        }
        // Warm the crossover with the actual preceding samples. Interpolate gains
        // over 5 ms blocks instead of evaluating nonlinear curves at audio rate.
        for (f in x - min(x, 3 * HOP) until x) {
            for (c in 0..1) fa.sample(a.pcm[2 * f + c], c, 1.0, 1.0, 1.0)
        }
        var at = 0
        ta.set(1.0, 1.0, 1.0, 1.0)
        while (at < length - 1) {
            if (at % (HOP * 16) == 0) ensureFusionActive()
            val end = min(length - 1, at + HOP / 2)
            envelope(end)
            val step = 1.0 / (end - at)
            val al = (ga.low - ta.low) * step
            val am = (ga.mid - ta.mid) * step
            val ah = (ga.high - ta.high) * step
            val bl = (gb.low - tb.low) * step
            val bm = (gb.mid - tb.mid) * step
            val bh = (gb.high - tb.high) * step
            val sec = end.toDouble()/RATE
            val trade = ease((end-p.pivot*HOP)/(RATE*.43)+.62)
            val da = (.9*trade*ease(lineB.presence(sec)*1.7)-pullA)*step
            val db = (.9*(1-trade)*ease(lineA.presence(sec)*1.7)-pullB)*step
            while (at < end) {
                val reduceA = (pullA*lineA.sample(at)).toFloat()
                val reduceB = (pullB*lineB.sample(at)).toFloat()
                pullA += da
                pullB += db
                for (c in 0..1) {
                    val first = fa.sample(a.pcm[2 * (x + at) + c]-reduceA, c, ta.low, ta.mid, ta.high)
                    val second = fb.sample(b.pcm[2 * (y + at) + c]-reduceB, c, tb.low, tb.mid, tb.high)
                    out[2 * (lead + at) + c] = (first + second).toFloat()
                }
                ta.low += al
                ta.mid += am
                ta.high += ah
                tb.low += bl
                tb.mid += bm
                tb.high += bh
                at++
            }
        }
    }

    private class Alignment(
        val tail: Edge, val head: Edge, val plan: Plan,
        val x: Int, val y: Int, val length: Int,
    )

    private fun alignments(a: FloatArray, b: FloatArray, harmony: PairHarmony, detailed: Boolean = false,
                           edges: MixEdges? = null): List<Alignment> {
        ensureFusionActive()
        if (a.size % 2 != 0 || b.size % 2 != 0 || min(a.size,b.size) < RATE*5) return emptyList()
        val tail = edges?.tail ?: Edge(a)
        val head = edges?.head ?: Edge(b)
        if (edges==null && (!tail.analyze() || !head.analyze())) return emptyList()
        return plans(tail,head,harmony,detailed,pickup=edges!=null).mapNotNull { align(tail,head,it) }
    }

    private fun align(tail: Edge, head: Edge, p: Plan): Alignment? {
        val endA = min(tail.frames, (if (p.end!=0) p.end else tail.end) * HOP)
        val y = head.first * HOP
        val base = endA - p.overlap * HOP
        val pivot = p.pivot * HOP
        // The 80 ms coherence probe and its +/-6 ms adjustments must fit both
        // windows, even if their last hop is incomplete.
        if (base < HOP || pivot < 5 * HOP || p.overlap * HOP - pivot < 5 * HOP ||
            y + p.overlap * HOP > head.frames) return null
        val x = base + phaseOffset(tail, head, base, y, pivot)
        val length = endA - x
        if (x < HOP || length <= pivot || length > head.frames - y) return null
        return Alignment(tail, head, p, x, y, length)
    }

    /** Time saved by the same placement, including both silent edges. No PCM is rendered. */
    fun overlapMs(a: FloatArray, b: FloatArray): Long? {
        val aligned = alignments(a,b,PairHarmony(a,b)).firstOrNull() ?: return null
        return (aligned.tail.frames - aligned.x + aligned.y) * 1000L / RATE
    }

    fun render(a: FloatArray, b: FloatArray, harmony: PairHarmony = PairHarmony(a,b)): AdaptiveBridge? {
        val aligned = alignments(a,b,harmony).firstOrNull() ?: return null
        return render(aligned)
    }

    fun prepare(a: TrackClip, b: TrackClip, durationUs: Long, harmony: PairHarmony,
                compact: Boolean, grid: String, detailed: Boolean = false,
                 edges: MixEdges? = null): List<MixCandidate> =
        alignments(a.pcm,b.pcm,harmony,detailed,edges).map { aligned ->
            MixCandidate(aligned.plan.choice, if (compact) "compact" else "adaptive", grid) {
                render(aligned)?.let { bridge ->
                    val timeline = FusionTimeline(
                        ((a.startSec+bridge.startSecA)*1e6).toLong(),durationUs,
                        ((b.startSec+bridge.endSecB)*1e6).toLong(),bridge.samples.size*1_000_000L/96_000L,
                        bpmA=0.0,bpmB=0.0,splitBeat=0,nativeSplitUs=bridge.splitUs,early=aligned.plan.early,
                    )
                    if (timeline.valid) FusionOffer(timeline,bridge.samples,span=bridge.span) else null
                }
            }
        }

    private fun render(aligned: Alignment): AdaptiveBridge? {
        val a = aligned.tail.pcm
        val b = aligned.head.pcm
        val tail = aligned.tail
        val head = aligned.head
        val p = aligned.plan
        val x = aligned.x
        val y = aligned.y
        val length = aligned.length
        val pivot = p.pivot * HOP
        // Include dry handles for the sink's input/output clock mapping, especially
        // when either source contains seconds of digital silence. Keep the split
        // inside Media3's next-period read-ahead horizon, even after a late seek.
        val remainingA = tail.frames - x - pivot
        val lead = maxOf(55 * HOP, 125 * HOP - pivot, remainingA / 2 - pivot).coerceAtMost(x - HOP)
        val start = x - lead
        // In early mode the decoder consumes the remaining quiet tail
        // while A is still audible. The transfer and late-seek budgets
        // are checked independently for each offer by FusionTimeline.
        val split = if (p.early) lead + pivot else max(lead + pivot, tail.frames - start - 865 * HOP)
        val rest = lead + length - split
        val extra = if (p.early) 50 * HOP else 0
        val follow = maxOf(62 * HOP, 125 * HOP - rest, (y + length - rest) / 2 - rest + extra)
            .coerceAtMost(head.frames - y - length)
        val resume = y + length + follow
        val frames = lead + length + follow
        if (split < RATE || frames - split < RATE || resume <= frames - split) return null
        val samples = FloatArray(frames * 2)
        a.copyInto(samples, 0, start * 2, x * 2)
        // The final frame of the overlap is already dry B.
        b.copyInto(samples, (lead + length - 1) * 2, (y + length - 1) * 2, resume * 2)
        mix(tail, head, p, samples, lead, x, y, length)
        PhraseMix.protectPeaks(samples)
        return AdaptiveBridge(samples, start.toDouble() / RATE, resume.toDouble() / RATE,
            (split * 1_000_000L + RATE / 2) / RATE,p.choice.describe(),
            StemSpan(lead,lead+length,lead+pivot,false,p.choice.harmony))
    }
}
