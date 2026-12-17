package com.songguomusic.app.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Source-timed timbre estimates, not separated drum/voice stems or a predicted beat grid.
 * sourceFrame/sampleTimeUs retain the hop decision sample. onsetFrame/onsetTimeUs
 * separately estimate the observed power-rise edge from already received PCM;
 * they are not a claimed exact acoustic onset or fixed latency subtraction. Confidence
 * is a bounded gate-margin heuristic, not a calibrated classification probability.
 */
internal data class RhythmTransientFrame(
    val sourceFrame: Long,
    val sampleTimeUs: Long,
    val lowImpact: Float,
    val wideImpact: Float,
    val highImpact: Float,
    val sustainedLow: Float,
    val confidence: Float,
    /** Observed power-rise estimate; absent for continuous-only frames. */
    val onsetFrame: Long = -1L,
    val onsetTimeUs: Long = Long.MIN_VALUE,
    /** Same raw power-rise episode across frequency bands, scoped by the outer PCM epoch. */
    val attackId: Long = 0L,
    /** Fresh causal spectral evidence; shares are textures, never instrument probabilities. */
    val separationReady: Boolean = false,
    val separationApplied: Boolean = false,
    val separationTimeUs: Long = Long.MIN_VALUE,
    val percussiveRatio: Float = 0f,
    val harmonicRatio: Float = 0f,
    val residualRatio: Float = 1f,
    val separationConfidence: Float = 0f,
) {
    val decisionFrame: Long get() = sourceFrame
    val decisionTimeUs: Long get() = sampleTimeUs
}

/**
 * Bounded streaming analysis of the worker's real PCM. Each channel is filtered
 * before its power is averaged, so opposite phases cannot cancel an observed hit.
 * No wall clock or synthetic tempo is used. Queued future PCM is analyzed immediately;
 * Both decision and observed-onset timestamps stay on the PCM's original sink timeline.
 * Same attackId across bands denotes one observed raw rise within this PCM epoch;
 * distinct IDs require a fresh power rise, not merely elapsed wall/media time.
 *
 * Feed the actual completed interleaved frame index (also across partial packets)
 * and its original PTS. Recreate for a sample-rate change, reset for a source epoch.
 * Discontinuous frame/PTS input resets automatically; unknown PTS cannot emit hits.
 */
internal class RhythmTransientAnalyzer(
    private val sampleRate: Int,
    private val separationEnabled: Boolean = true,
) {
    init { require(sampleRate in 8_000..384_000) }

    private val hopFrames = max(1, sampleRate / 200) // ~5 ms; independent of UI/packet cadence.
    private val low = Band(sampleRate, 32.0, 180.0, .008, .105, .075)
    private val wide = Band(sampleRate, 180.0, 2_500.0, .004, .075, .050)
    private val high = Band(sampleRate, 2_500.0, minOf(12_000.0, sampleRate * .46), .002, .055, .030)
    private val rawAttacks = RawAttackHistory(sampleRate)
    private var expectedFrame = Long.MIN_VALUE
    private var previousTimeUs = Long.MIN_VALUE
    private var sinceReset = 0L
    private var hop = 0
    private var inputChannels = 0
    private val channelInput = DoubleArray(32)
    private val monoInput = FloatArray(1)
    private var separator: RhythmPercussiveSeparator? = null

    fun reset() {
        low.reset(); wide.reset(); high.reset(); rawAttacks.reset()
        separator?.reset()
        expectedFrame = Long.MIN_VALUE; previousTimeUs = Long.MIN_VALUE
        sinceReset = 0L; hop = 0
    }

    fun addSample(sample: Float, sourceFrame: Long, sampleTimeUs: Long = Long.MIN_VALUE): RhythmTransientFrame? {
        val priming = beginFrame(sourceFrame, sampleTimeUs, 1)
        val input = finiteInput(sample)
        monoInput[0] = input.toFloat()
        separator?.addFrame(monoInput, sourceFrame, sampleTimeUs)
        rawAttacks.accept(input, sourceFrame, sampleTimeUs, priming)
        low.accept(input, priming); wide.accept(input, priming); high.accept(input, priming)
        return finishFrame(sourceFrame, sampleTimeUs)
    }

    /** A completed interleaved frame; the decoder reuses samples after this call. */
    fun addFrame(samples: FloatArray, sourceFrame: Long, sampleTimeUs: Long = Long.MIN_VALUE): RhythmTransientFrame? {
        require(samples.size in 1..32)
        if (samples.size == 1) return addSample(samples[0], sourceFrame, sampleTimeUs)
        val priming = beginFrame(sourceFrame, sampleTimeUs, samples.size)
        separator?.addFrame(samples, sourceFrame, sampleTimeUs)
        var power = 0.0
        for (channel in samples.indices) {
            val input = finiteInput(samples[channel])
            channelInput[channel] = input
            power += input * input
        }
        rawAttacks.acceptPower(power / samples.size, sourceFrame, sampleTimeUs, priming)
        low.acceptChannels(channelInput, samples.size, priming)
        wide.acceptChannels(channelInput, samples.size, priming)
        high.acceptChannels(channelInput, samples.size, priming)
        return finishFrame(sourceFrame, sampleTimeUs)
    }

    private fun finiteInput(sample: Float): Double =
        if (sample.isFinite()) sample.toDouble().coerceIn(-1.0, 1.0) else 0.0

    private val frameDurationUs = 1_000_000L / sampleRate
    private val clockToleranceUs = max(4L, 2_000_000L / sampleRate)
    private val primeFrames = sampleRate * 30L / 1_000L

    private fun beginFrame(sourceFrame: Long, sampleTimeUs: Long, channels: Int): Boolean {
        require(sourceFrame >= 0L)
        if (inputChannels != 0 && inputChannels != channels) reset()
        inputChannels = channels
        if (separationEnabled && channels <= 2) {
            if (separator?.channels != channels) separator = RhythmPercussiveSeparator(sampleRate, channels)
        } else separator = null
        val clockBroken = sampleTimeUs != Long.MIN_VALUE && previousTimeUs != Long.MIN_VALUE &&
            kotlin.math.abs(sampleTimeUs - previousTimeUs - frameDurationUs) > clockToleranceUs
        if (expectedFrame != Long.MIN_VALUE && (sourceFrame != expectedFrame || clockBroken)) reset()
        // Gaining/losing the source clock is a boundary; do not publish a warmed
        // envelope as a newly synchronized attack when a timestamp first appears.
        if (expectedFrame != Long.MIN_VALUE && (sampleTimeUs == Long.MIN_VALUE) != (previousTimeUs == Long.MIN_VALUE)) reset()
        expectedFrame = sourceFrame + 1L
        previousTimeUs = sampleTimeUs
        sinceReset++
        return sinceReset <= primeFrames
    }

    private fun finishFrame(sourceFrame: Long, sampleTimeUs: Long): RhythmTransientFrame? {
        if (++hop < hopFrames) return null
        hop = 0
        val l = low.fastRms(); val w = wide.fastRms(); val h = high.fastRms()
        val ready = sampleTimeUs != Long.MIN_VALUE && sinceReset > primeFrames
        val attack = rawAttacks.current(sourceFrame)
        val attackId = attack?.id ?: 0L
        // A sustained accompaniment can mask the total-power rise of a real
        // band attack. Raw identity is optional evidence, not a global veto.
        val lowHit = low.impact(sourceFrame, ready && l >= w * .55 && l >= h * .5, attackId)
        val wideHit = wide.impact(sourceFrame, ready && w >= l * .32 && w >= h * .18, attackId)
        val highHit = high.impact(sourceFrame, ready && h >= (l + w) * .35, attackId)
        val lowShare = l / max(.0001, l + w + h)
        val continuity = (low.slowRms() / max(.0001, l)).coerceIn(0.0, 1.0)
        val sustain = (low.slowRms() * 3.0).coerceIn(0.0, 1.0) * continuity * lowShare
        val strongest = max(lowHit, max(wideHit, highHit))
        val spectral = separator?.latest
        val separationReady = spectral?.ready == true && spectral.sourceFrame <= sourceFrame &&
            sampleTimeUs != Long.MIN_VALUE && spectral.sampleTimeUs != Long.MIN_VALUE &&
            sampleTimeUs >= spectral.sampleTimeUs && sampleTimeUs - spectral.sampleTimeUs <= 32_000L
        val separationApplied = separationReady && spectral!!.confidence >= .15f
        val support = if (separationApplied) spectral!!.percussiveRatio * spectral.confidence else 0f
        val baseConfidence = if (strongest > 0.0) .45 + strongest * .55 else 0.0
        // This evidence never creates/removes a hit or moves an onset. Give a
        // supported transient at most10% of the remaining confidence headroom;
        // remove at most20% percussion leakage from the continuous low texture.
        val confidence = if (strongest > 0.0) baseConfidence + (1.0 - baseConfidence) * .10 * support else 0.0
        val sustained = sustain * (1.0 - .20 * support)
        val observed = strongest > 0.0 && attack != null &&
            (lowHit <= 0.0 || low.acceptedAttackId == attackId) &&
            (wideHit <= 0.0 || wide.acceptedAttackId == attackId) &&
            (highHit <= 0.0 || high.acceptedAttackId == attackId)
        return RhythmTransientFrame(sourceFrame, sampleTimeUs, lowHit.toFloat(), wideHit.toFloat(),
            highHit.toFloat(), sustained.toFloat(), confidence.toFloat(),
            if (observed) attack.frame else -1L,
            if (observed) attack.timeUs else Long.MIN_VALUE,
            if (observed) attackId else 0L,
            separationReady, separationApplied, if (separationReady) spectral!!.sampleTimeUs else Long.MIN_VALUE,
            if (separationReady) spectral!!.percussiveRatio else 0f,
            if (separationReady) spectral!!.harmonicRatio else 0f,
            if (separationReady) spectral!!.residualRatio else 1f,
            if (separationReady) spectral!!.confidence else 0f)
    }

    private class Band(private val rate: Int, private val lowHz: Double, private val highHz: Double, fastSeconds: Double,
                       slowSeconds: Double, refractorySeconds: Double) {
        private val highPass = Biquad(rate, lowHz, false)
        private val lowPass = Biquad(rate, max(lowHz * 1.1, highHz), true)
        private val fastAlpha = 1.0 - exp(-1.0 / (rate * fastSeconds))
        private val slowAlpha = 1.0 - exp(-1.0 / (rate * slowSeconds))
        private val floorAlpha = 1.0 - exp(-1.0 / (rate * .65))
        private val peakDecay = exp(-2.0 / (rate * .75))
        private val refractory = (rate * refractorySeconds).toLong()
        private val evidenceMinimumGap = (rate * .022).toLong()
        private var fast = 0.0; private var slow = 0.0; private var floor = 0.0; private var peak = .000025
        private var armed = true; private var lastHit = Long.MIN_VALUE
        private var lastAttackId = 0L
        var acceptedAttackId = 0L; private set
        private var impactPeak = 0.0; private var impactValley = Double.POSITIVE_INFINITY
        private var dipped = false
        private var channelFilters = emptyArray<ChannelFilter>()
        private class ChannelFilter(rate: Int, lowHz: Double, highHz: Double) {
            private val highPass = Biquad(rate, lowHz, false)
            private val lowPass = Biquad(rate, max(lowHz * 1.1, highHz), true)
            fun power(input: Double): Double {
                val value = lowPass.step(highPass.step(input))
                return value * value
            }
            fun reset() { highPass.reset(); lowPass.reset() }
        }
        fun reset() {
            highPass.reset(); lowPass.reset(); fast = 0.0; slow = 0.0; floor = 0.0; peak = .000025
            channelFilters.forEach { it.reset() }
            armed = true; lastHit = Long.MIN_VALUE; lastAttackId = 0L; acceptedAttackId = 0L
            impactPeak = 0.0; impactValley = Double.POSITIVE_INFINITY; dipped = false
        }
        fun accept(input: Double, priming: Boolean) {
            val value = lowPass.step(highPass.step(input)); val power = value * value
            acceptPower(power, priming)
        }
        fun acceptChannels(samples: DoubleArray, count: Int, priming: Boolean) {
            if (channelFilters.size != count) channelFilters = Array(count) { ChannelFilter(rate, lowHz, highHz) }
            var power = 0.0
            for (channel in 0 until count) power += channelFilters[channel].power(samples[channel])
            acceptPower(power / count, priming)
        }
        private fun acceptPower(power: Double, priming: Boolean) {
            fast += (power - fast) * fastAlpha; slow += (power - slow) * slowAlpha
            floor += (power - floor) * floorAlpha; peak = max(peak * peakDecay, fast)
            if (priming) { slow = fast; floor = fast }
        }
        fun fastRms() = sqrt(max(0.0, fast))
        fun slowRms() = sqrt(max(0.0, slow))
        fun impact(frame: Long, allowed: Boolean, attackId: Long): Double {
            acceptedAttackId = 0L
            val fastRms = fastRms(); val slowRms = slowRms()
            val rise = max(0.0, fastRms - slowRms * 1.25 - sqrt(max(0.0, floor)) * .12)
            var strength = (rise / max(.008, sqrt(peak) * .72)).coerceIn(0.0, 1.0)
            if (strength < .07 || fastRms < .0025) armed = true
            if (lastHit != Long.MIN_VALUE) {
                impactPeak = max(impactPeak, fastRms)
                if (fastRms < impactPeak * .85) dipped = true
                if (dipped) impactValley = minOf(impactValley, fastRms)
            }
            val freshEpisode = attackId != 0L && attackId != lastAttackId
            // A shorter gap is allowed only after a real common raw-power episode
            // AND this band's own fall/re-rise. Merely weakening a refractory is not enough.
            val shortEvidence = freshEpisode && lastHit != Long.MIN_VALUE &&
                frame - lastHit >= evidenceMinimumGap && dipped &&
                fastRms > impactValley * 1.22 && fastRms - impactValley > max(.004, sqrt(peak) * .055)
            if (shortEvidence) strength = max(strength,
                ((fastRms - impactValley) / max(.008, sqrt(peak) * .72)).coerceIn(0.0, 1.0))
            val cooled = lastHit == Long.MIN_VALUE || frame - lastHit >= refractory
            if (!allowed || !(armed && cooled || shortEvidence) || strength < .16 || fastRms < .004) return 0.0
            // Without a fresh shared episode this is exactly the old armed +
            // refractory path. Keep its decision time and publish unknown onset.
            acceptedAttackId = if (freshEpisode) attackId else 0L
            lastHit = frame
            if (freshEpisode) lastAttackId = attackId
            armed = false
            impactPeak = fastRms; impactValley = Double.POSITIVE_INFINITY; dipped = false
            return strength
        }
    }

    private data class RawAttack(val frame: Long, val timeUs: Long, val id: Long)

    /** ~0.5ms bins of observed causal power, bounded to60ms, shared by all bands. */
    private class RawAttackHistory(private val rate: Int) {
        private val binFrames = max(1, rate / 2_000)
        private val capacity = (rate * .060 / binFrames).toInt() + 3
        private val powers = DoubleArray(capacity)
        private val frames = LongArray(capacity)
        private val times = LongArray(capacity)
        private val fastAlpha = 1.0 - exp(-1.0 / (rate * .006))
        private val slowAlpha = 1.0 - exp(-1.0 / (rate * .045))
        private val minimumGap = (rate * .022).toLong()
        private var fast = 0.0; private var slow = 0.0; private var primingPeak = 0.0
        private var bin = 0; private var head = 0; private var count = 0
        private var binStart = 0L; private var binTime = Long.MIN_VALUE
        private var firstEnergyFrame = -1L; private var firstEnergyTimeUs = Long.MIN_VALUE
        private var armed = true; private var lastDecision = Long.MIN_VALUE
        private var attack: RawAttack? = null
        private var episodePeak = 0.0; private var valley = Double.POSITIVE_INFINITY
        private var belowSince = Long.MIN_VALUE; private var dipReady = false
        fun reset() {
            fast = 0.0; slow = 0.0; primingPeak = 0.0; bin = 0; head = 0; count = 0
            armed = true; lastDecision = Long.MIN_VALUE; attack = null
            episodePeak = 0.0; valley = Double.POSITIVE_INFINITY; belowSince = Long.MIN_VALUE; dipReady = false
        }
        fun accept(input: Double, frame: Long, timeUs: Long, priming: Boolean) {
            acceptPower(input * input, frame, timeUs, priming)
        }
        fun acceptPower(power: Double, frame: Long, timeUs: Long, priming: Boolean) {
            fast += (power - fast) * fastAlpha; slow += (power - slow) * slowAlpha
            if (priming) {
                // A low sine can end priming at a phase trough. Learn the observed
                // envelope peak rather than mistaking its next cycle for a new attack.
                primingPeak = max(primingPeak, fast); slow = primingPeak
                bin = 0; head = 0; count = 0; attack = null; return
            }
            if (bin == 0) { binStart = frame; binTime = timeUs; firstEnergyFrame = -1L; firstEnergyTimeUs = Long.MIN_VALUE }
            if (firstEnergyFrame < 0 && power > .000001) { firstEnergyFrame = frame; firstEnergyTimeUs = timeUs }
            if (++bin < binFrames) return
            bin = 0
            powers[head] = fast
            // Do not label known leading silence at the start of a straddling bin as an onset.
            frames[head] = if (firstEnergyFrame >= 0) firstEnergyFrame else binStart
            times[head] = if (firstEnergyFrame >= 0) firstEnergyTimeUs else binTime
            head = (head + 1) % capacity; count = minOf(capacity, count + 1)
            if (fast < slow * 1.15 || fast < .000006) armed = true
            if (lastDecision != Long.MIN_VALUE) {
                episodePeak = max(episodePeak, fast)
                if (fast < episodePeak * .65) {
                    if (belowSince == Long.MIN_VALUE) belowSince = frame
                    valley = minOf(valley, fast)
                    if (frame - belowSince >= rate * 12L / 1000L) dipReady = true
                } else belowSince = Long.MIN_VALUE
            }
            val recoveredRise = dipReady && fast > valley * 2.0 && fast - valley > max(.00003, slow * .28)
            val cooled = lastDecision == Long.MIN_VALUE || frame - lastDecision >= minimumGap
            if (!armed || !cooled || timeUs == Long.MIN_VALUE || fast < .00003 || !(if (lastDecision == Long.MIN_VALUE) fast >= slow * 1.70 else recoveredRise)) return
            val onset = findRise()
            attack = RawAttack(frames[onset], times[onset], frames[onset] + 1L)
            lastDecision = frame; armed = false
            episodePeak = fast; valley = Double.POSITIVE_INFINITY; belowSince = Long.MIN_VALUE; dipReady = false
        }
        fun current(frame: Long): RawAttack? = attack?.takeIf { frame >= it.frame && frame - it.frame <= rate * 60L / 1000L }
        private fun previous(index: Int) = if (index == 0) capacity - 1 else index - 1
        private fun findRise(): Int {
            val latest = previous(head)
            var valley = latest; var inspected = 1
            while (inspected < count) {
                val before = previous(valley)
                if (powers[before] > powers[valley] * 1.02 + .0000001) break
                valley = before; inspected++
            }
            val threshold = powers[valley] + max(.0000005, (powers[latest] - powers[valley]) * .10)
            var cursor = valley
            while (cursor != latest && powers[cursor] < threshold) cursor = (cursor + 1) % capacity
            return cursor
        }
    }

    /** Two-pole Butterworth sections, coefficient work only at construction. */
    private class Biquad(rate: Int, frequency: Double, lowPass: Boolean) {
        private val omega = 2.0 * PI * frequency.coerceIn(5.0, rate * .47) / rate
        private val c = cos(omega)
        private val alpha = sin(omega) / sqrt(2.0)
        private val a0 = 1.0 + alpha
        private val b0 = (if (lowPass) (1.0 - c) else (1.0 + c)) / (2.0 * a0)
        private val b1 = (if (lowPass) 1.0 - c else -(1.0 + c)) / a0
        private val b2 = b0
        private val a1 = -2.0 * c / a0
        private val a2 = (1.0 - alpha) / a0
        private var z1 = 0.0; private var z2 = 0.0
        fun reset() { z1 = 0.0; z2 = 0.0 }
        fun step(x: Double): Double {
            val y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y
            return y
        }
    }
}
