package com.songguomusic.app.lyrics.alignment

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong

/** One signed-off vocabulary, raw logits in [time, CTC + dense phones + two edge heads] order. */
internal const val PHONE_CLASSES = 52
internal const val FRAME_WIDTH = 2 * PHONE_CLASSES + 2
internal const val HOP_MS = 20L

internal data class AlignedSyllable(val startMs: Long, val endMs: Long, val spikeEndMs: Long)

internal data class AlignmentEvidence(
    val pathScore: Float,
    val tokenSupport: Float,
    val firstDeltaMs: Long,
    val vocalCoverage: Float?,
    val score: Float,
    val rejection: String?,
)

internal data class AlignedPhrase(val syllables: List<AlignedSyllable>, val evidence: AlignmentEvidence)

/**
 * No audio decoder, HTTP, Android UI or mutable playback state here. Call from a worker.
 * One CTC label path per line. A blank is mandatory between identical adjacent phones.
 * A separate 50 Hz vocal estimate may extend the end of a tapering release, never create an onset.
 */
internal object SingingCtc {
    private const val MAX_FRAMES = 1_000
    private const val MAX_SYLLABLES = 64
    private const val LEAD_BIAS_MS = 18L

    private fun sigmoid(logit: Float) = 1f / (1f + exp(-logit.coerceIn(-40f, 40f)))

    private class Features(val n: Int, val logits: FloatArray) {
        val ctc = FloatArray(n * PHONE_CLASSES)
        val onset = FloatArray(n)
        val offset = FloatArray(n)
        val silence = FloatArray(n)
        val dominant = IntArray(n)
        val peak = FloatArray(n)

        init {
            for (frame in 0 until n) {
                val row = frame * FRAME_WIDTH
                val base = frame * PHONE_CLASSES
                var high = Float.NEGATIVE_INFINITY
                var lead = 0
                for (i in 0 until PHONE_CLASSES) {
                    high = maxOf(high, logits[row + i])
                    if (logits[row + PHONE_CLASSES + i] > logits[row + PHONE_CLASSES + lead]) lead = i
                }
                var sum = 0.0
                for (i in 0 until PHONE_CLASSES) sum += exp((logits[row + i] - high).toDouble())
                val norm = ln(sum).toFloat()
                for (i in 0 until PHONE_CLASSES) ctc[base + i] = logits[row + i] - high - norm
                peak[frame] = -norm
                dominant[frame] = lead
                val dense = row + PHONE_CLASSES
                var competitor = Float.NEGATIVE_INFINITY
                for (i in 1 until PHONE_CLASSES) competitor = maxOf(competitor, logits[dense + i])
                silence[frame] = sigmoid(logits[dense] - competitor)
                onset[frame] = sigmoid(logits[row + 2 * PHONE_CLASSES])
                offset[frame] = sigmoid(logits[row + 2 * PHONE_CLASSES + 1])
            }
        }
    }

    private class Path(val peaks: IntArray, val relativeScore: Float, val support: Float)

    private fun viterbi(
        f: Features, target: IntArray, expectedMs: Long, cancelled: () -> Boolean,
    ): Path? {
        val states = target.size * 2 + 1
        val labels = IntArray(states) { if (it % 2 == 0) 0 else target[it / 2] }
        val skip = BooleanArray(states) { it >= 3 && it % 2 == 1 && labels[it] != labels[it-2] }
        val history = ByteArray(f.n * states)
        var prev = FloatArray(states) { Float.NEGATIVE_INFINITY }
        var next = prev.copyOf()
        prev[0] = 0f
        var bestAny = 0f
        for (t in 0 until f.n) {
            if (t % 16 == 0 && cancelled()) return null
            val base = t * PHONE_CLASSES
            bestAny += f.peak[t]
            next.fill(Float.NEGATIVE_INFINITY)
            val lo = (states - 2 - 2 * (f.n-1-t)).coerceAtLeast(0)
            val hi = minOf(2*t+1, states-1)
            for (s in lo..hi) {
                var value = prev[s]
                var jump = 0
                if (s > 0 && prev[s-1] > value) {
                    value = prev[s-1]
                    jump = 1
                }
                if (skip[s] && prev[s-2] > value) {
                    value = prev[s-2]
                    jump = 2
                }
                if (s == 1 && jump == 1) {
                    // A weak line prior can disambiguate a repeated refrain. It cannot invent a match.
                    val outside = (abs(t * HOP_MS - LEAD_BIAS_MS - expectedMs) - 180L).coerceAtLeast(0L)
                    value -= outside / 100f
                }
                next[s] = value + f.ctc[base + labels[s]]
                history[t*states+s] = jump.toByte()
            }
            val swap = prev
            prev = next
            next = swap
        }
        var s = if (prev[states-1] > prev[states-2]) states-1 else states-2
        if (!prev[s].isFinite()) return null
        val relative = exp(((prev[s] - bestAny) / target.size).coerceIn(-40f, 0f))
        val indices = IntArray(target.size) { -1 }
        val values = FloatArray(target.size) { Float.NEGATIVE_INFINITY }
        for (t in f.n-1 downTo 0) {
            if (s % 2 != 0) {
                val k = s / 2
                val logp = f.ctc[t * PHONE_CLASSES + target[k]]
                if (logp >= values[k]) {
                    values[k] = logp
                    indices[k] = t
                }
            }
            s -= history[t * states + s].toInt()
        }
        if (s != 0 || indices.any { it < 0 }) return null
        return Path(indices, relative, values.count { it > -2.7f }.toFloat() / target.size)
    }

    private fun refinedOnset(f: Features, peak: Int): Long {
        val predicted = peak * HOP_MS - LEAD_BIAS_MS
        var total = .75f
        var sum = predicted * total
        for (t in maxOf(0, peak-4)..minOf(f.n-1, peak+2)) {
            val w = f.onset[t] * f.onset[t] / (1f + abs(t * HOP_MS - predicted) / 55f)
            total += w
            sum += t * HOP_MS * w
        }
        return (sum / total).roundToLong().coerceAtLeast(0)
    }

    private fun release(
        f: Features, last: Int, finalPhone: Int, endBound: Long, following: Boolean, level: FloatArray?,
    ): Long {
        // Look only between a real final-phone emission and the next aligned onset.
        var lo = maxOf(0, last-1)
        val hi = minOf(f.n-1, ((endBound+9)/HOP_MS).toInt())
        if (hi <= lo) return endBound
        // The previous syllable's closing peak can coincide with a short consonant.
        // If the final phone remains present for multiple frames, do not end it there.
        var same = 0
        for (t in last..hi) {
            if (f.dominant[t] != finalPhone) break
            same++
            if (same >= 4) lo = maxOf(lo, t - 2)
        }
        // Locate a sustained voiced-to-quiet transition over the entire final phone.
        // A brief breath, weak vibrato or transient silence is not itself a boundary.
        var activity = 0f
        var top = 0f
        var change = lo
        for (t in lo..hi) {
            val voice = 1f - f.silence[t]
            activity += voice - .43f
            if (activity > top) {
                top = activity
                change = t
            }
        }
        var best = -1f
        var at = change
        for (t in lo..hi) {
            val old = (t-2).coerceAtLeast(0)
            val new = minOf(f.n-1,t+2)
            val quiet = (f.silence[new] - f.silence[old]).coerceAtLeast(0f)
            val close = if (following && hi-t <= 3) (4-hi+t) * .10f else 0f
            val support = 1f / (1f + abs(t-change)/4f)
            val value = f.offset[t] + .4f * quiet + close + .75f*support
            if (value > best) {
                at = t
                best = value
            }
        }
        if (best < .89f || abs(at-change) > 12) at = change
        if (following && hi - at <= 2) return endBound
        val release = minOf(at * HOP_MS, endBound)
        if (level == null || release < (last+5) * HOP_MS) return release
        // The acoustic boundary owns this syllable. Only refine an audible decay
        // over adjacent frames. A distant beat or the next singer cannot extend the word.
        val before = level[maxOf(0,at-6)]
        val after = level[minOf(f.n-1,at+6)]
        if (before < .35f || after > .25f || before - after < .32f) return release
        var mass = 0f
        var shift = 0f
        for (t in maxOf(1,at-3)..minOf(hi-1,at+3)) {
            val weight = (level[t-1]-level[t+1]).coerceAtLeast(0f)
            mass += weight
            shift += (t-at)*weight
        }
        if (mass < .1f) return release
        // The steepest slope precedes the audible end. A three-quarter-frame
        // release margin is calibrated on development songs. Never clip a
        // sustained vowel early just because the envelope has begun to fall.
        val decay = ((shift / mass + .75f) * HOP_MS).roundToLong().coerceIn(0, 25)
        return minOf(release + decay, endBound)
    }

    fun align(
        frames: FloatArray, phones: List<IntArray>, audioStartMs: Long, lineStartMs: Long,
        lineLimitMs: Long, vocalLevel: ((Long) -> Float)?,
        cancelled: () -> Boolean = { false },
    ): AlignedPhrase? {
        val n = frames.size / FRAME_WIDTH
        if (n !in 1..MAX_FRAMES || frames.size % FRAME_WIDTH != 0 ||
            phones.size !in 1..MAX_SYLLABLES || audioStartMs !in 0..Long.MAX_VALUE-25_000L ||
            lineStartMs !in audioStartMs until lineLimitMs ||
            lineLimitMs > audioStartMs + n * HOP_MS + HOP_MS ||
            phones.any { it.size !in 1..4 || it.any { p -> p !in 1 until PHONE_CLASSES } } ||
            frames.any { !it.isFinite() || abs(it) > 1e4f } || cancelled()
        ) return null
        val features = Features(n, frames)
        val ids = IntArray(phones.sumOf { it.size })
        val first = IntArray(phones.size)
        var p = 0
        for ((i, group) in phones.withIndex()) {
            first[i] = p
            group.copyInto(ids, p)
            p += group.size
        }
        val path = viterbi(features, ids, lineStartMs - audioStartMs, cancelled) ?: return null
        val start = LongArray(first.size) { refinedOnset(features, path.peaks[first[it]]) }
        val levels = if (vocalLevel == null) null else FloatArray(n) {
            vocalLevel(audioStartMs + it * HOP_MS).let { v -> if (v.isFinite()) v.coerceIn(0f,1f) else 0f }
        }
        val aligned = ArrayList<AlignedSyllable>(start.size)
        var voices = 0
        var unsupported = false
        var uncertainOnset = false
        var ambiguousRelease = false
        for (i in start.indices) {
            val bound = start.getOrNull(i+1) ?: (lineLimitMs-audioStartMs)
            if (start[i]+20 > bound || bound > lineLimitMs-audioStartMs) return null
            val finalIndex = first[i] + phones[i].size-1
            val last = path.peaks[finalIndex]
            var localSupport = false
            for (k in first[i]..finalIndex) {
                val t = path.peaks[k]
                if (features.ctc[t * PHONE_CLASSES + ids[k]] > -3.5f) localSupport = true
                for (frame in maxOf(0, t-1)..minOf(n-1, t+3)) {
                    if (features.dominant[frame] == ids[k]) localSupport = true
                }
            }
            if (!localSupport) {
                val anchor = path.peaks[first[i]]
                if ((maxOf(0,anchor-3)..minOf(n-1,anchor+2)).none { features.onset[it] >= .59f }) {
                    unsupported = true
                }
            }
            val spike = minOf(bound, maxOf(start[i]+20, (last+1)*HOP_MS))
            val finish = release(features, last, ids[finalIndex], bound, i+1 < start.size, levels)
                .coerceIn(start[i]+20,bound)
            if (finish-start[i] < 42L) ambiguousRelease = true
            if (levels != null) {
                val begin = minOf(n-1, ((start[i]+10) / HOP_MS).toInt())
                val end = minOf(n-1, ((finish+10)/HOP_MS).toInt())
                val opening = (maxOf(0,begin-2)..minOf(n-1,begin+2)).maxOf { features.onset[it] }
                val edge = (maxOf(0,end-2)..minOf(n-1,end+2)).maxOf { features.offset[it] }
                // Matching a likely vowel does not prove a fresh attack. This
                // matters for repeated syllables and a long note with a pickup.
                val duration = finish-start[i]
                if (opening < .14f || (duration < 240L && opening < .30f) ||
                    (duration < 170L && opening < .50f)) uncertainOnset = true
                if (i == start.lastIndex && bound-finish <= 60L && edge < .35f) ambiguousRelease = true
                // A false release halfway through a long note is worse than retaining
                // line-level timing. Require stronger independent end evidence there.
                val minRelease = if (duration >= 1800L) .64f else .55f
                if ((i == start.lastIndex || bound-finish > 45L) &&
                    duration > 700L && edge < minRelease) ambiguousRelease = true
                if (bound - finish >= 340L && end+11 < n) {
                    val stillSinging = (end+4..end+11).count {
                        levels[it] > .3f || features.silence[it] < .35f
                    }
                    if ((stillSinging >= 6 && edge < .76f) ||
                        (edge < .37f && bound - finish > 680L)) ambiguousRelease = true
                }
                // A Viterbi match must not jump across a sustained acoustic
                // silence inside the same syllable (e.g. a repeated vowel).
                var silence = 0
                var covered = 0
                for (k in begin..end) {
                    if (levels[k] >= .18f) covered++
                    silence = if (levels[k] < .16f && features.silence[k] > .6f) silence+1 else 0
                    if (silence >= 7 && k >= begin+8 && k < end-3) ambiguousRelease = true
                }
                if (covered >= maxOf(1,(end-begin+1)/3)) voices++
            }
            aligned.add(AlignedSyllable(audioStartMs+start[i],audioStartMs+finish,audioStartMs+spike))
        }
        val coverage = if (levels != null) voices.toFloat() / start.size else null
        val delta = aligned.first().startMs - lineStartMs
        val prior = (1f - abs(delta)/480f).coerceIn(0f,1f)
        val score = .38f*path.relativeScore + .28f*path.support + .14f*prior + .20f*(coverage ?: 0f)
        val rejection = when {
            coverage == null -> "missing-vocal"
            phones.size == 1 -> "short-context"
            abs(delta) > 380L -> "row-offset"
            coverage < .65f -> "weak-vocal"
            unsupported -> "unsupported-syllable"
            uncertainOnset -> "uncertain-onset"
            ambiguousRelease -> "uncertain-release"
            path.support < .72f || path.relativeScore < .14f -> "uncertain-path"
            score < .66f -> "low-confidence"
            else -> null
        }
        return AlignedPhrase(aligned, AlignmentEvidence(path.relativeScore,path.support,delta,coverage,score,rejection))
    }
}
