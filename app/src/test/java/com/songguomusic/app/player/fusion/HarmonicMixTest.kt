package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class HarmonicMixTest {
    private fun tones(vararg bars: IntArray, invert: Boolean = false): FloatArray {
        val frames = 24_000
        val out = FloatArray(bars.size * frames * 2)
        bars.forEachIndexed { bar, pitches ->
            for (pitch in pitches) {
                val omega = 2 * PI * 440.0 * 2.0.pow((pitch - 69) / 12.0) / 48_000
                for (i in 0 until frames) {
                    val phase = omega * i
                    val gain = min(1.0, min(i, frames - i) / 480.0)
                    val tone = (.12 * gain * (sin(phase) + .19 * sin(2 * phase) + .12 * sin(3 * phase))).toFloat()
                    val pos = 2 * (bar * frames + i)
                    out[pos] += tone
                    out[pos+1] += if (invert) -tone else tone
                }
            }
        }
        return out
    }

    private fun triad(root: Int, minor: Boolean = false) = intArrayOf(root, root + (if (minor) 3 else 4), root + 7)
    private fun chord(root: Int, minor: Boolean = false) =
        HarmonicMix.analyze(tones(*Array(6) { triad(root, minor) }))

    @Test fun differentMelodiesCanShareAKeyWithoutSharingPitchesOnEveryBeat() {
        fun melody(vararg pitches: Int) = HarmonicMix.analyze(tones(*pitches.map { intArrayOf(it) }.toTypedArray()))
        val a = melody(60, 64, 67, 60, 65, 64, 62, 60)
        val b = melody(72, 74, 76, 79, 72, 77, 76, 72)
        assertEquals("Cmaj", a.label(2.0))
        assertEquals("Cmaj", b.label(2.0))
        assertTrue(a.match(b, 2.0, 2.0) > .1)
    }

    @Test fun modeTonicAndSimultaneousChordClashesAffectTheScore() {
        val c = chord(60)
        val minor = chord(60, true)
        val fifth = chord(55)
        val conflict = chord(61)
        val tritone = chord(66)
        assertEquals("Cmaj", c.label(1.0))
        assertEquals("Cmin", minor.label(1.0))
        assertEquals("F#maj", tritone.label(1.0))
        assertTrue(c.match(c, 1.0, 1.0) > .6)
        assertTrue(c.match(fifth, 1.0, 1.0) > c.match(minor, 1.0, 1.0))
        assertTrue(c.match(conflict, 1.0, 1.0) < -.3)
        assertTrue(c.match(tritone, 1.0, 1.0) < -.3)
        assertEquals(c.match(fifth, .5, 1.0), fifth.match(c, 1.0, .5), 1e-12)
    }

    @Test fun everyRootAndModeSurvivesAnOctaveChangeAndAChordInversion() {
        val roots = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        for (root in roots.indices) for (minor in listOf(false, true)) {
            val expected = roots[root] + if (minor) "min" else "maj"
            val low = triad(48 + root, minor)
            val high = intArrayOf(low[1] + 12, low[2] + 12, low[0] + 24)
            val profile = HarmonicMix.analyze(tones(low, low, high, high))
            assertEquals(expected, profile.label(.5))
            assertEquals(expected, profile.label(1.5))
            assertTrue(profile.match(profile, .5, 1.5) > .6)
        }
    }

    @Test fun aLocalModulationChangesTheDecisionEvenInOppositePhaseStereo() {
        val source = tones(*Array(20) { if (it < 10) triad(60) else triad(66, true) }, invert = true)
        val profile = HarmonicMix.analyze(source)
        val reference = chord(60)
        assertEquals("Cmaj", profile.label(2.0))
        assertEquals("F#min", profile.label(8.0))
        assertTrue(profile.match(reference, 2.0, 1.0) > .5)
        assertTrue(profile.match(reference, 8.0, 1.0) < 0.0)
        assertEquals(0.0, profile.match(reference, -1.0, 1.0), 0.0)
        assertEquals(0.0, profile.match(reference, 1.0, Double.NaN), 0.0)
        assertEquals(0.0, profile.match(reference, 10.0, 1.0), 0.0)
    }

    @Test fun noiseDrumsSilenceAndAnIsolatedPitchDoNotInventAKey() {
        val random = java.util.Random(47)
        val drums = FloatArray(4 * 96_000) { i ->
            val s = (i / 2 % 24_000) / 48_000.0
            (.52 * exp(-s * 31) * sin(2 * PI * (51 * s - .62 * exp(-s * 70))) +
                .27 * exp(-s * 43) * (random.nextDouble() - .5)).toFloat()
        }
        val reference = chord(60)
        for (data in listOf(FloatArray(0), FloatArray(drums.size), drums, tones(*Array(8) { intArrayOf(60) }))) {
            val profile = HarmonicMix.analyze(data)
            for (i in 0 until 32) {
                val at = i / 8.0
                assertEquals("unknown", profile.label(at))
                assertEquals(0.0, profile.match(reference, at, 1.0), 0.0)
            }
        }
    }

    @Test fun maskedBeatUsesTheSurroundingScaleButAnActualSilentGapRemainsNeutral() {
        val data = tones(*Array(16) { triad(60) })
        val first = 96_000 * 3
        val after = 96_000 * 5
        val random = java.util.Random(581)
        // Two seconds of broadband percussion obscure the notes in a short window.
        for (i in first until after) data[i] = random.nextFloat() * .46f - .23f
        val masked = HarmonicMix.analyze(data)
        val relative = chord(57, true)
        assertEquals("Cmaj", masked.label(4.0))
        assertTrue(masked.match(relative, 4.0, 1.0) > .15)
        assertTrue(masked.match(chord(61), 4.0, 1.0) < -.12)
        data.fill(0f, first, after)
        val silent = HarmonicMix.analyze(data)
        assertEquals("unknown", silent.label(4.0))
        assertEquals(0.0, silent.match(relative, 4.0, 1.0), 0.0)
    }

    @Test fun alternatingRelativeChordsPreserveScaleCompatibilityDespiteAnAmbiguousTonic() {
        val music = tones(*Array(16) { if (it % 2 == 0) triad(60) else triad(57, true) })
        val mixed = HarmonicMix.analyze(music)
        val major = chord(60)
        val minor = chord(57, true)
        for (time in listOf(2.0, 3.0, 4.0, 5.0)) {
            assertTrue(mixed.label(time) in setOf("Cmaj", "Amin"))
            assertTrue(mixed.match(major, time, 1.0) > .2)
            assertTrue(mixed.match(minor, time, 1.0) > .2)
        }
    }

    @Test fun cancelledWorkerStopsBeforeReadingPcm() {
        try {
            Thread.currentThread().interrupt()
            HarmonicMix.analyze(FloatArray(1))
            fail("expected interruption")
        } catch (_: InterruptedException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun monophonicVocalAndSub64HzBassDetectConsonanceAndClashes() {
        val cMajBed = chord(60)
        // Single held C5 (1 pitch class: keyWeight == 0, chordWeight == 0) vs C#5 semitone clash.
        val vocalC = HarmonicMix.analyze(tones(*Array(6) { intArrayOf(72) }))
        val vocalCSharp = HarmonicMix.analyze(tones(*Array(6) { intArrayOf(73) }))
        assertTrue("consonant vocal=${vocalC.matchLine(cMajBed, 1.0, 1.0)}", vocalC.matchLine(cMajBed, 1.0, 1.0) > .35)
        assertTrue("clashing vocal=${vocalCSharp.matchLine(cMajBed, 1.0, 1.0)}", vocalCSharp.matchLine(cMajBed, 1.0, 1.0) < -.25)

        // Isolated E1 bass (41.2 Hz, MIDI 28, below default 64.5 Hz cutoff!) with BASS_FIRST.
        val e1Bass = HarmonicMix.analyze(tones(*Array(6) { intArrayOf(28) }), minBin = HarmonicMix.BASS_FIRST)
        val eMajBed = chord(64)
        val ebMajBed = chord(63) // E is outside Eb major AND a semitone above tonic Eb
        assertTrue("E1 over Emaj=${e1Bass.matchLine(eMajBed, 1.0, 1.0)}", e1Bass.matchLine(eMajBed, 1.0, 1.0) > .35)
        assertTrue("E1 over Ebmaj clash=${e1Bass.matchLine(ebMajBed, 1.0, 1.0)}", e1Bass.matchLine(ebMajBed, 1.0, 1.0) < -.35)

        // Silence remains neutral.
        val silent = HarmonicMix.analyze(FloatArray(6 * 24_000 * 2))
        assertEquals(0.0, silent.matchLine(cMajBed, 1.0, 1.0), 0.0)
        assertEquals(0.0, vocalC.matchLine(silent, 1.0, 1.0), 0.0)
    }
}
