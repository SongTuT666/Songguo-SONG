package com.songguomusic.app.player.fusion

import kotlin.math.abs

/** Interleaved 48 kHz L/R and positions in the original track. */
internal class TrackClip(
    val pcm: FloatArray,
    val startSec: Double,
    val durationSec: Double,
    val sourceRate: Int,
    val hasGaplessTrim: Boolean,
    val phrases: SungPhrases = SungPhrases.NONE,
    val containerDurationUs: Long = 0L,
) {
    fun withPhrases(sheet: SungPhrases) = if (sheet.present) TrackClip(
        pcm, startSec, durationSec, sourceRate, hasGaplessTrim, sheet, containerDurationUs) else this
}

/** Bridge-relative interval [firstMs, lastMs) and time with energy from both sources. */
// reducedHits is a fresh render diagnostic only. Cached PCM needs no transient map.
internal data class FusionLayers(val firstMs: Int, val lastMs: Int, val dualMs: Int, val reducedHits: Int = -1, val leadOverlap: Double = 0.0)

internal class FusionOffer(
    val time: FusionTimeline,
    val samples: FloatArray,
    val layers: FusionLayers? = null,
    val span: StemSpan? = null,
    val trace: StageTrace? = null,
    // Exact winning stem mix. Standard and older unlabelled AI prints both use null.
    val aiArrangement: String? = null,
) {
    // Materialize once per selected print, never on an AudioSink callback.
    var outputGain: PlaybackHeadroom? = null
        private set
    fun prepareOutput() {
        outputGain = PlaybackHeadroom.prepare(samples)
    }

    fun reviewedStandard(): FusionOffer = FusionOffer(time,samples,layers,trace=trace).also {
        it.outputGain = outputGain
    }

    // Display-only correlation between a prepared print, a replay and the
    // buffers actually accepted downstream. Never used as a cache identity,
    // authorization token or integrity check. Computed before arming.
    val printId: Int = run {
        var code = samples.size
        if (samples.isNotEmpty()) {
            // Sample the whole file. A disk AI hit does not keep a StemSpan.
            for (i in 0 until 193) {
                val at = ((i+.5)*samples.size/193).toInt().coerceAtMost(samples.lastIndex)
                code = 31*code+samples[at].toRawBits()
            }
        }
        if (code==0) 1 else code
    }
}

internal class PreparedFusion(
    val offer: FusionOffer?,
    val origin: String,
    // A rate/trim mismatch cannot share a PCM clock. Schedule the normal two
    // decoders using the overlap found in the measured windows instead.
    val windowMs: Long = 0L,
    val grid: String = "none",
    val choice: String = "none",
    val enhanced: Boolean = false,
    val pickup: DeckPickup? = null,
    // Transient runner-up cut-point kept only in memory for zero-extra-block post-stem comparison.
    var alternate: FusionOffer? = null,
) {
    // Fresh decodes and replayed standard bridges can schedule a refinement.
    // Original windows and addresses never belong to a cached offer.
    var refinement: StemJob? = null
    var aiNote = ""
    var parallelWindows = false
    var capacity = "na"
    var readMs = 0L
}

internal class StemJob(
    val key: String?, val revision: Long, val baseKey: String?,
    val recheckHeadroom: Boolean = false,
    val cacheRevision: Long = 0L,
    private var alternate: FusionOffer? = null,
    private var edges: (suspend () -> Pair<TrackClip, TrackClip>)?,
) {
    // A replay arms the exact standard bridge before any additional range
    // request. Load original windows only if the player actually starts AI.
    suspend fun takeEdges(): Pair<TrackClip, TrackClip>? {
        val load = edges ?: return null
        edges = null
        return load()
    }

    fun takeAlternate(): FusionOffer? {
        val alt = alternate ?: return null
        alternate = null
        return alt
    }

    fun rekey(newKey: String?, newBaseKey: String?): StemJob {
        val alt = alternate
        val load = edges
        alternate = null
        edges = null
        return StemJob(newKey, revision, newBaseKey, recheckHeadroom, cacheRevision, alt, load)
    }
}

/** Select from real decoded edges. A rejected beat grid still has dynamics and onsets. */
@JvmOverloads
internal fun planFusion(
    a: TrackClip, b: TrackClip, durationUs: Long, compact: Boolean, pcm: Boolean,
    review: ReviewBudget = ReviewBudget(), detailed: Boolean = false,
): PreparedFusion {
    val supportedRates = a.sourceRate in 32_000..192_000 && b.sourceRate in 32_000..192_000
    val spliceable = pcm && supportedRates && !a.hasGaplessTrim && !b.hasGaplessTrim &&
        abs(a.durationSec * 1e6 - durationUs) <= 100_000 && b.startSec <= .05
    fun measuredWindow(): PreparedFusion {
        val ms = AdaptiveMix.overlapMs(a.pcm, b.pcm) ?: return PreparedFusion(null, "silent")
        val pickup = if (!spliceable && detailed &&
                (!supportedRates || a.hasGaplessTrim))
            DeckPickup.prepare(a,b,durationUs,ms) else null
        return PreparedFusion(null, "adaptive_window", pickup?.windowMs ?: ms.coerceIn(1_000L, 9_000L),
            choice=pickup?.description ?: "none", pickup=pickup)
    }
    if (!spliceable) return measuredWindow()
    var grid = "none"
    val harmony = PairHarmony(a.pcm,b.pcm)
    if (!compact) {
        val edges = MixEdges.read(a.pcm,b.pcm)
        if (edges != null) {
            val plan = TransitionEngine.analyze(a.pcm,b.pcm)
            val hasPhrase = PhraseMix.available(a.pcm,b.pcm,plan)
            // A marginally matching cycle may compete. Only a strong
            // recurrence may exclude an earlier, full-bar alternative.
            val reserve = hasPhrase && PhraseMix.reserveOpening(plan)
            val options = GrooveMix.prepare(edges,a.startSec,durationUs,harmony,detailed,!reserve,a.phrases,b.phrases) { grid = it }.toMutableList()
            var total = options.firstOrNull()?.choice?.count ?: 0
            if (hasPhrase) {
                // An isolated cutoff is safe, but can leave a perceptible
                // hole after a fading chord. Let a measured overlap compete
                // in the same final PCM review, respecting the normal budget.
                if (detailed && options.isEmpty() && PickupMix.compareOverlap(plan,edges)) {
                    val native=AdaptiveMix.prepare(a,b,durationUs,harmony,false,grid,true,edges)
                    options.addAll(native.take(2))
                    total+=native.firstOrNull()?.choice?.count ?: 0
                }
                fun addPhrase(candidate: Plan, overRing: Boolean) {
                    val phrase = MixScoring.phrase(candidate,harmony,edges)
                    val choice=if (!overRing) phrase else MixChoice("ring",phrase.score,phrase.count,
                        phrase.keys,phrase.harmony,phrase.bars,phrase.meterA,phrase.meterB)
                    total++
                    options.add(MixCandidate(choice,"computed","none") {
                        val bridge = if (overRing) PickupMix.render(a.pcm,b.pcm,candidate,plan.cueSec-candidate.cueSec)
                            else PhraseMix.render(a.pcm,b.pcm,candidate,phrase.harmony)
                        val timeline = FusionTimeline(
                            ((a.startSec+bridge.startSecA)*1e6).toLong(),durationUs,
                            ((b.startSec+bridge.endSecB)*1e6).toLong(),bridge.samples.size*1_000_000L/96_000L,
                            bridge.bpmA,bridge.bpmB,bridge.splitBeat,
                        )
                        val totalFrames = bridge.samples.size/2
                        val pivot = (timeline.splitUs*.048).toInt()
                        val span = if (candidate.pickup) null else StemSpan(
                            (bridge.overlapSec*48_000+.5).toInt(),
                            if (candidate.short && !candidate.decay) pivot else totalFrames,
                            pivot, !candidate.decay, phrase.harmony, cycle = !candidate.short && !candidate.decay)
                        if (timeline.valid) FusionOffer(timeline,bridge.samples,bridge.layers,span) else null
                    })
                }
                if (detailed && plan.pickup && options.none { it.origin=="groove" }) {
                    val ringing=PickupMix.overRing(plan,edges.tail)
                    if (ringing!=null) {
                        val lines=a.phrases.align(a.startSec,edges.tail.frames/48000.0,60/plan.bpmA) { 1.0 }
                        if (lines.occupancy(ringing.cueSec,plan.cueSec)==.0) {
                            // Leave room for the original pickup in a three-print review.
                            if (options.size>1) options.removeAt(options.lastIndex)
                            addPhrase(ringing,true)
                        }
                    }
                }
                addPhrase(plan,false)
            }
            MixJudge.select(options,total,review)?.let { return it }
        }
    }
    ensureFusionActive()
    val native = AdaptiveMix.prepare(a,b,durationUs,harmony,compact,grid,detailed && !compact)
    return MixJudge.select(native,native.firstOrNull()?.choice?.count ?: 0,review) ?: measuredWindow()
}
