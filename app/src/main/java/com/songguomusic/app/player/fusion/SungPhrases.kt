package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Optional phrase landmarks in original source time. The player strips
 * all text, credits and estimated word ends before passing timings to the
 * mixer. An absent sheet is neutral. No lookup is done on the audio thread.
 */
internal class SungPhrases private constructor(private val lines: List<Line>) {
    // In-memory equality keys only, discarded with the analysis window.
    internal class Word(val at: Double, val key: Int)
    internal class Line(val start: Double, val end: Double?, val recurrence: Int,
                        val words: List<Word> = emptyList())
    companion object {
        val NONE = SungPhrases(emptyList())
        fun from(raw: List<Line>): SungPhrases {
            val clean = raw.asSequence().filter { it.start.isFinite() && it.start>=.0 }
                .sortedBy { it.start }.distinctBy { (it.start*20).roundToLong() }.toList()
            if (clean.size<2) return NONE
            return SungPhrases(clean)
        }
    }
    val present get() = lines.isNotEmpty()

    /** A word-timed line end is strong evidence. For line-only timing,
     * protect the onset and the inside of a short sung line. A long break
     * before the next line does not imply a voice across that gap. */
    internal class Landmarks(
        private val rows: List<Line>, val beat: Double, private val active: (Double)->Double,
    ) {
        private fun unit(x: Double) = x.coerceIn(0.0,1.0)
        private val metered = rows.filterIndexed { i,l ->
            val gap = rows.getOrNull(i+1)?.let { it.start-l.start } ?: 0.0
            val reliable = l.end!=null
            val after = max(active(l.start+.15),active(l.start+.75*beat))
            reliable || (after>=.12 && (gap>=beat*.55 || gap==0.0))
        }
        val words by lazy {
            rows.asSequence().flatMap { it.words.asSequence() }.sortedBy { it.at }.take(768).toList()
        }
        private val repeated = metered.groupingBy { it.recurrence }.eachCount()
        val first = metered.firstOrNull()?.start
        private fun previous(t: Double): Int {
            val i = metered.binarySearchBy(t){it.start}
            return if(i>=0) i else -i-2
        }
        private fun end(i: Int): Double {
            val line = metered[i]
            val next = metered.getOrNull(i+1)?.start ?: Double.MAX_VALUE
            return min(next,line.end ?: min(next-.06,line.start+min(3.1,beat*5.6)))
        }
        fun cut(t: Double): Double {
            val i = previous(t)
            if (i<0) return .0
            val line = metered[i]
            val margin = min(t-line.start,end(i)-t)
            val alive = unit(active(t)*3.6)
            val certainty = if (line.end!=null) .64+.36*alive else .70*alive
            return unit((margin-.09)/min(.4,beat*.66))*certainty
        }
        fun closure(t: Double): Double {
            val i = previous(t+.10)
            if (i<0) return .0
            var best = 0.0
            for (k in max(0,i-1)..i) {
                val l = metered[k]
                val again = (repeated[l.recurrence] ?: 0) >= 2
                val near = unit(1-abs(end(k)-t)/max(.36,beat*1.05))
                val trusted = if (l.end!=null) 1.0 else if (again) .85 else .48
                best = max(best,near*trusted)
            }
            return best
        }
        fun entrance(t: Double): Double {
            val start = first ?: return 0.0
            // Leave up to two beats of pickup before the first consonant.
            val gap = (t-start)/beat
            return if (gap<0) unit(1.0+(gap+.3)/3.0) else unit(1-gap/1.1)
        }
        fun omission(t: Double): Double {
            val start = first ?: return 0.0
            val i = previous(t)
            if (i<0) return .0
            val initial = metered.first()
            val end = end(0)
            val cutFirst = if (t>start+.22 && t<end-.18) cut(t) else .0
            val returned = (repeated[initial.recurrence] ?: 0)>1
            val sung = unit((t-start-.36)/max(1.25,beat*3.0))
            return max(cutFirst,sung*(if (returned) .52 else 1.0))
        }
        /** Last foreground line supported by the recording, in source
         * seconds. A line-only sheet tells us where to look, not where
         * to fade the singer. A brief gap between syllables is still part
         * of the same line. Do not follow silent end credits. */
        fun finalCall(audibleEnd: Double, shortPickup: Boolean = true): Double? {
            if (metered.size<2 || !audibleEnd.isFinite()) return null
            for (i in metered.lastIndex downTo max(0,metered.size-3)) {
                val row=metered[i]
                val start=row.start
                if (start>=audibleEnd-.22) continue
                if (audibleEnd-start>22.0) break
                val known=row.end
                if (known!=null && known<=audibleEnd+.7 && known-start>=.35)
                    return min(audibleEnd,known)
                val step=(beat*.25).coerceIn(.075,.14)
                var last=start
                var voiced=.0
                // An untimed repeated response is often a short echo.
                // A sustained keyboard under the credits is poor evidence
                // of a further sixteen beats of singing. Bound that tail
                // using its own preceding occurrences, never a language.
                var limit=min(8.0,beat*16)
                if (shortPickup && i==metered.lastIndex && (repeated[row.recurrence] ?: 0)>1) {
                    var phrase=.0
                    for (earlier in 0 until i) if (metered[earlier].recurrence==row.recurrence)
                        phrase=max(phrase,metered[earlier+1].start-metered[earlier].start)
                    if (phrase in .24..(beat*4)) limit=min(limit,phrase+max(.38,beat*1.3))
                }
                val until=minOf(audibleEnd,start+limit,
                    metered.getOrNull(i+1)?.start ?: audibleEnd)
                var t=start
                while (t<until) {
                    if (active(t)>.12) {
                        voiced+=step
                        last=t
                    }
                    if (t-last>max(.76,beat*1.7)) break
                    t+=step
                }
                if (voiced>=.40 && last-start>.56) return min(audibleEnd,last+step)
            }
            return null
        }

        // An isolated downbeat on an untimed credit must not displace
        // an entire phrase. Confirm the onset over several short windows.
        fun firstCall(): Double? {
            val line=metered.firstOrNull() ?: return null
            // A single, much later syllable on a loose timestamp cannot
            // relocate an entire verse. The underlying beat/section plan
            // can keep the opening flourish over the outgoing refrain.
            if (line.words.size==1 && line.words[0].at-line.start>max(.90,2*beat))
                return null
            if (line.end!=null) return line.start
            val step=(beat*.25).coerceIn(.075,.14)
            return line.start.takeIf { start ->
                (0 until 12).count { active(start+it*step)>.12 }>=3
            }
        }


        /** A short opening can answer a repeated line. Only match a
         * measured run with the same phrase, never a new verse. */
        fun answerPoint(at: Double, end: Double): Double? {
            if (metered.size<4) return null
            for (j in metered.lastIndex downTo max(3,metered.lastIndex-1)) {
                val response=metered[j]
                if (end-response.start>beat*12) continue
                val bar=(response.start-metered[j-3].start)/3
                if (bar !in 1.5*beat..6.1*beat) continue
                if ((j-3 until j).all { i ->
                    metered[i].recurrence==response.recurrence &&
                        abs(metered[i+1].start-metered[i].start-bar)<beat*.6
                }) {
                    val entry=metered[j-1].start
                    if (abs(entry-at)<beat*7) return entry
                }
            }
            return null
        }

        // Short, isolated, untimed tags during a dying instrumental tail
        // must not displace a stronger, already exposed closing chord.
        fun isolatedTail(at: Double, end: Double): Boolean {
            if (metered.size<2) return false
            val tag=metered.last()
            return tag.end==null && end-tag.start in .0..3.4 &&
                tag.start-at in .5..4.0 && tag.start-metered[metered.lastIndex-1].start>max(7.0,beat*12) &&
                cut(at)<.08 && occupancy(at-2*beat,at+beat)<.08
        }
        /** Fraction actually covered by timed phrases. Markers with no
         * reliable end stop after a short line. A sustained note with
         * real word timing can occupy a much longer range. */
        fun occupancy(from: Double, to: Double): Double {
            if (to<=from || metered.isEmpty()) return 0.0
            var span=0.0
            for (i in max(0,previous(from)) until metered.size) {
                val row = metered[i]
                if (row.start>=to) break
                span+=max(0.0,min(to,end(i))-max(from,row.start))
            }
            return unit(span/(to-from))
        }

        fun spaces(at: Double, bar: Double): Double {
            if (repeatedTail(at,bar*3.0)>.0) return .0
            val prior = previous(at-.7*bar)
            if (prior<1) return 0.0
            val after = metered.getOrNull(prior+1)?.start ?: at
            val gap = min(at,after)-end(prior)
            return unit((gap/bar-1.55)/2.55)
        }
        /** Reserve the resolution of a run. Do not confuse three
         * isolated repetitions across a verse with a repeated coda. */
        // A fading refrain may drop below the centre detector between
        // identical lines. Use the original times for recurrence only,
        // never to assert that a particular word is audible.
        private val runs = (max(2,rows.size-10) until rows.size).mapNotNull { k ->
            val x=rows[k-2]
            val y=rows[k-1]
            val z=rows[k]
            if (x.recurrence!=y.recurrence || y.recurrence!=z.recurrence) return@mapNotNull null
            val gap = z.start-y.start
            if (gap !in 1.4*beat..12*beat || abs(gap-(y.start-x.start))>.48*beat) return@mapNotNull null
            if (listOf(x,y,z).none { it.end!=null ||
                    max(active(it.start+.35*beat),active(it.start+beat))>=.08 }) return@mapNotNull null
            z.start to gap
        }
        private fun repeatedTail(t: Double, lookBehind: Double): Double {
            var weight=.0
            for ((last,gap) in runs) {
                if (t<last-2*gap-4*beat || t>last+lookBehind) continue
                weight=max(weight,unit((last+lookBehind-t)/max(beat,1.75*gap)))
            }
            return weight
        }
        fun refrainLoss(t: Double) = repeatedTail(t,.0)

        /**
         * A break in the backing is a poor exit when two distinct lines
         * return after it. Require a confirmed earlier pair, real word
         * timings and a substantial closing phrase. Repeated ad-libs and
         * untimed credits must not keep a silent outro alive.
         */
        private val closingPair by lazy {
            val k=rows.size-2
            if (k<3) return@lazy null
            val x=rows[k]
            val y=rows[k+1]
            val finish=y.end ?: return@lazy null
            val join=x.end ?: return@lazy null
            if (x.recurrence==y.recurrence || min(x.words.size,y.words.size)<3 ||
                min(join-x.start,finish-y.start)<1.7*beat || finish-x.start<7*beat ||
                abs(join-y.start)>2.5*beat) return@lazy null
            val matched = (0 until k-2).reversed().firstOrNull { i ->
                val earlier=rows[i]
                val next=rows[i+1]
                earlier.recurrence==x.recurrence && next.recurrence==y.recurrence &&
                    abs((y.start-x.start)-(next.start-earlier.start))<1.75*beat
            } ?: return@lazy null
            val gap=(matched+1 until k).maxOf { j -> rows[j+1].start-(rows[j].end ?: rows[j+1].start) }
            if (gap<4.5*beat) null else x.start to finish
        }

        /** Preserve a complete vocal entrance after an instrumental
         * pickup. A pickup syllable or a tag is not a full phrase. The
         * proposed change must be a whole number of incoming bars. */
        fun openingBars(at: Double, meter: Int): Int? {
            if (meter !in 3..4) return null
            val line=rows.firstOrNull { it.words.size>=4 && it.end!=null &&
                it.end-it.start>=2.4*beat } ?: return null
            val firstWord=line.words.first().at
            val next=rows.firstOrNull { it.start>line.start && it.words.size>=3 && it.end!=null }
                ?: return null
            if (firstWord<3*meter*beat || next.start-firstWord>4*meter*beat ||
                at<next.start-.34*beat || at>next.start+meter*beat) return null
            val bars=ceil((at-firstWord+.10*beat)/(meter*beat)).toInt()
            if (bars !in 1..5) return null
            val ahead=(firstWord-at)/beat+bars*meter
            if (ahead !in .10..2.4) return null
            return bars*meter
        }

        fun lostReturn(at: Double): Double {
            val (start,finish)=closingPair ?: return 0.0
            return unit((finish-at-1.25*beat)/(finish-start-1.25*beat))
        }


        /** Does the *same part* of this refrain return once more before
         * the outro? Look for a sequence of distinct lines. A repeated word,
         * a chorus much earlier in the song, or copied credits are not enough.
         * Return the integer beat separation, never a new unquantized clock. */
        fun lastAnswer(at: Double, meter: Int): Int? {
            if (rows.size<6 || meter !in 3..4) return null
            for (q in rows.size-3 downTo max(3,rows.size-6)) {
                if (rows[q].start<=at+beat) continue
                for (p in q-3 downTo max(0,q-7)) {
                    if (at<rows[p].start-beat || at>rows[p+2].start+2*beat) continue
                    val distance = (0..2).map { j -> (rows[q+j].start-rows[p+j].start)/beat }
                    val ticks = (distance.sorted()[1]/meter).roundToInt()*meter
                    if (ticks !in 2*meter..6*meter || distance.any { abs(it-ticks)>.8 }) continue
                    if ((0..2).any { j -> rows[p+j].recurrence!=rows[q+j].recurrence } ||
                        (0..2).map { rows[p+it].recurrence }.distinct().size<2) continue
                    val supported = (0..2).count { j ->
                        val line=rows[q+j]
                        line.end!=null || max(active(line.start+.32*beat),active(line.start+beat))>=.09
                    }
                    if (supported<2 || cut(at+ticks*beat)>.55) continue
                    return ticks
                }
            }
            return null
        }

        /** A terminating ostinato can continue after the rhythm section has
         * stopped. Keep its last answer. Do not infer one more repetition
         * from earlier verses or an untimed, silent lyric sheet. */
        fun resolution(tail: Double): Double? {
            val (last,period) = runs.lastOrNull() ?: return null
            if (rows.last().start!=last || tail-last !in .70*period..1.75*period) return null
            val finish = rows.last().end?.takeIf { it>last } ?: last+.79*period
            val target = min(tail-2.3*beat,finish)
            if (target<last+.52*period || finish-target>1.45*beat) return null
            return target
        }

        /**
         * Count opening lines omitted even by the earliest use of B.
         * A later metadata change alone is harmless. A repeated chorus
         * is still musical material when several different lines precede it.
         */
        fun missedVerse(before: Double): Double {
            val first=firstCall() ?: return .0
            if (!before.isFinite() || first>2.15 || before-first<max(5.0,8*beat)) return .0
            var previous=Int.MIN_VALUE
            var phrases=0
            var delivered=.0
            for (i in metered.indices) {
                val row=metered[i]
                if (row.start>=before) break
                val span=min(before,end(i))-row.start
                if (span<max(.45,.8*beat)) continue
                delivered+=span
                if (row.recurrence!=previous) phrases++
                previous=row.recurrence
            }
            if (phrases<2) return .0
            return unit((delivered/beat-3)/9)*unit((before-first)/(16*beat))
        }

        /** Test whether the *complete* opening of this song can be sung
         * over the other record. Its position is distinct from the
         * metadata handoff. Recover a missing attack only when the entry
         * and a real run of timed material are both inside the print. */
        fun leadIn(cue: Double, title: Double, outgoing: Landmarks, at: Double): Double {
            val onset=first ?: return .0
            val beats=(title-onset)/beat
            if (beats<5.0 || cue>onset-.52*beat) return .0
            val enter=at-beats*outgoing.beat
            val support=unit((occupancy(onset,title)-.26)/.44)
            val room=unit((.35-outgoing.occupancy(enter,at))/.28)
            val cut=outgoing.cut(enter)
            val pickup=unit((onset-cue)/beat-.40)
            val sustain=unit((beats-5)/8)
            return support*room*(1-.78*cut)*pickup*sustain
        }
        // Reserve several beats for an unmeasured line. Confirm a gap
        // with the original whole sheet, not just lines surviving a local
        // level gate. A missing sheet cannot establish an instrumental tail.
        fun tailGap(duration: Double): Double {
            val row=rows.lastOrNull() ?: return .0
            if (rows.size<3 || metered.size<2) return .0
            val finish=row.end ?: (row.start+min(4.8,beat*7))
            return (duration-finish).coerceAtLeast(.0)
        }
        fun nextLine(after: Double): Double? = metered.getOrNull(previous(after)+1)?.start

        fun closeTo(t: Double, window: Double): Double {
            val i = previous(t)
            val before = metered.getOrNull(i)?.start ?: -1e6
            val after = metered.getOrNull(i+1)?.start ?: 1e6
            return unit(1-min(abs(t-before),abs(t-after))/window)
        }
    }

    fun align(offset: Double, duration: Double, beat: Double, active: (Double)->Double): Landmarks {
        val local = ArrayList<Line>()
        for (l in lines) {
            val t = l.start-offset
            if (t !in -6.0..duration) continue
            val end = l.end?.takeIf { it-l.start in .12..16.0 }?.minus(offset)
            val words = l.words.mapNotNull { x ->
                val sec=x.at-offset
                if(sec in 0.0..duration) Word(sec,x.key) else null
            }
            local.add(Line(t,end,l.recurrence,words))
        }
        return Landmarks(local,beat,active)
    }
}
