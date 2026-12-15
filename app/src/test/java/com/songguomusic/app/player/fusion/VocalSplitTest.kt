package com.songguomusic.app.player.fusion

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class VocalSplitTest {
    private val rate = TransitionEngine.RATE

    private fun lead(t: Double, pitch: Int = 213, vibrato: Double = 0.0): Double {
        val a = 2 * PI * pitch * t + vibrato * sin(2 * PI * 5.1 * t)
        return .26 * sin(a) + .17 * sin(2 * a + .4) + .12 * sin(3 * a + .77) +
            .065 * sin(4 * a + 2.1) + .063 * sin(7 * a + .8) + .06 * sin(10 * a)
    }

    private fun mono(signal: (Double) -> Double): FloatArray {
        val pcm = FloatArray(4 * rate)
        for (i in 0 until pcm.size / 2) {
            val x = signal(i.toDouble() / rate).toFloat()
            pcm[2 * i] = x
            pcm[2 * i + 1] = x
        }
        return pcm
    }

    @Test fun repeatedBrightPlucksKeepTheirHarmonicsInTheBacking() {
        // Same partials as the sustained lead. Only the attack and decay differ.
        for (decay in listOf(7.0, 15.0)) {
            val pcm = mono { t ->
                val dt = t % .375
                lead(dt, 287) * exp(-decay * dt)
            }
            val profile = VocalSplit.analyze(pcm)
            val leakage = (0 until 2 * rate).sumOf { profile.sample(it).toDouble().pow(2) }
            val power = (0 until 2 * rate).sumOf { pcm[2 * it].toDouble().pow(2) }
            assertTrue("pluck leakage = ${leakage / power}", leakage / power < .025)
            assertTrue((1..19).map { profile.presence(it * .10) }.average() < .12)
        }
    }

    @Test fun harmonyIsRecoveredWithoutReplacingTheStrongerLead() {
        fun first(t: Double) = lead(t, 213, .60)
        fun second(t: Double) = .68 * lead(t, 287, .72)
        val pcm = mono { first(it) + second(it) }
        val profile = VocalSplit.analyze(pcm)
        var reference = 0.0
        var error = 0.0
        var recovered = 0.0
        var harmony = 0.0
        for (i in 0 until 2 * rate) {
            val t = i.toDouble() / rate
            val sample = profile.sample(i)
            val b = second(t)
            reference += pcm[2 * i].toDouble().pow(2)
            error += (sample - pcm[2 * i]).toDouble().pow(2)
            recovered += (sample - first(t)) * b
            harmony += b * b
        }
        assertTrue("two-voice error = ${error / reference}", error / reference < .08)
        assertTrue("harmony gain = ${recovered / harmony}", recovered / harmony in .68..1.1)
    }

    @Test fun suppressingAPluckDoesNotPunchAHoleInASimultaneousVowel() {
        val pcm = mono { t ->
            val dt = t % .375
            lead(t, 213, .60) + lead(dt, 287) * exp(-15 * dt)
        }
        val profile = VocalSplit.analyze(pcm)
        var error = 0.0
        var reference = 0.0
        var spill = 0.0
        var power = 0.0
        for (i in 0 until 2 * rate) {
            val wanted = lead(i.toDouble() / rate, 213, .60)
            val residual = profile.sample(i) - wanted
            val pluck = pcm[2 * i] - wanted
            error += residual * residual
            reference += wanted * wanted
            spill += residual * pluck
            power += pluck * pluck
        }
        assertTrue("lead error = ${error / reference}", error / reference < .05)
        assertTrue("pluck gain = ${spill / power}", abs(spill / power) < .13)
    }

    @Test fun presenceFollowsMeasuredPhraseBoundariesWithinFiftyMilliseconds() {
        val profile = VocalSplit.analyze(mono { if (it in .6..1.4) lead(it) else 0.0 })
        assertTrue(profile.presence(.55) < .10)
        assertTrue(profile.presence(.65) > .80)
        assertTrue(profile.presence(1.35) > .80)
        assertTrue(profile.presence(1.45) < .10)
    }

    private fun drums(t: Double, noise: Random): Double {
        val beat = t % .5
        return .56 * sin(2 * PI * 77 * beat) * exp(-beat * 17) +
            noise.nextDouble(-.34, .34) * exp(-((t + .031) % .5) * 80)
    }

    @Test fun centredLeadIsAlignedOnAllFourPhasesAndLeavesStereoWidthIntact() {
        val random = Random(43)
        val pcm = FloatArray(4 * rate)
        for (i in 0 until pcm.size / 2) {
            val t = i.toDouble() / rate
            val mid = lead(t) + .4 * sin(2 * PI * 65 * t) + drums(t, random)
            val side = .22 * sin(2 * PI * 386 * t)
            pcm[2 * i] = (mid + side).toFloat()
            pcm[2 * i + 1] = (mid - side).toFloat()
        }
        val original = pcm.copyOf()
        val profile = VocalSplit.analyze(pcm)
        assertArrayEquals(original, pcm, 0f)
        assertTrue(profile.presence(1.3) in .6..1.0)
        for (phase in 0..3) {
            var energy = 0.0
            var error = 0.0
            for (i in rate / 5 + phase until rate * 9 / 5 step 4) {
                val sample = profile.sample(i)
                val wanted = lead(i.toDouble() / rate)
                energy += wanted * wanted
                error += (sample - wanted).pow(2)
                val l = pcm[i * 2]
                val r = pcm[i * 2 + 1]
                assertEquals(l - r, (l - sample) - (r - sample), 1e-6f)
            }
            assertTrue("phase $phase residual = ${error / energy}", error / energy < .08)
        }
    }

    @Test fun duplicatedMonoFollowsTheVoiceAndIsQuietOutsideItsPhrase() {
        val frames = 2 * rate + 3
        val pcm = FloatArray(2 * frames) {
            val t = (it / 2).toDouble() / rate
            if (t in .6..1.4) lead(t).toFloat() else 0f
        }
        val profile = VocalSplit.analyze(pcm)
        assertTrue(profile.presence(.18) < .03)
        assertTrue(profile.presence(1.0) > .85)
        assertTrue(profile.presence(1.9) < .03)
        assertEquals(0f, profile.sample(-1), 0f)
        assertEquals(0f, profile.sample(frames - 1), 0f)
        assertEquals(0f, profile.sample(frames), 0f)
        for (t in listOf(-.1, 2.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(0.0, profile.presence(t), 0.0)
        }
    }

    @Test fun hardPannedOrSideOnlyHarmonyDoesNotBecomeLead() {
        for (right in listOf(-1f, 0f)) {
            val pcm = FloatArray(2 * rate) {
                lead((it / 2).toDouble() / rate).toFloat() * if (it % 2 == 0) 1f else right
            }
            val profile = VocalSplit.analyze(pcm)
            assertTrue(profile.presence(.5) < .05)
            assertTrue((0 until rate).all { abs(profile.sample(it)) < .005f })
        }
    }

    @Test fun rejectsBassDrumsHissAndHighFrequencyAliases() {
        val random = Random(23)
        val sources = listOf<(Double) -> Double>(
            { t -> .4 * sin(2 * PI * 65 * t) + drums(t, random) },
            { random.nextDouble(-.3, .3) },
            { t -> lead(t) * cos(2 * PI * 12000 * t) },
        )
        for (source in sources) {
            val pcm = FloatArray(2 * rate)
            for (i in 0 until rate) {
                val x = source(i.toDouble() / rate).toFloat()
                pcm[2 * i] = x
                pcm[2 * i + 1] = x
            }
            val profile = VocalSplit.analyze(pcm)
            val extracted = (0 until rate).sumOf { profile.sample(it).toDouble().pow(2) }
            val original = (0 until rate).sumOf { pcm[2 * it].toDouble().pow(2) }
            assertTrue(extracted / original < .01)
            assertTrue((1..9).all { profile.presence(it * .1) < .2 })
        }
    }

    @Test fun malformedOrSilentBuffersYieldNoEstimate() {
        val invalid = FloatArray(8192) { lead((it / 2).toDouble() / rate).toFloat() }
        invalid[6000] = Float.NaN
        for (pcm in listOf(FloatArray(0), FloatArray(8191), FloatArray(8192), invalid)) {
            val profile = VocalSplit.analyze(pcm)
            assertEquals(0.0, profile.presence(.04), 0.0)
            assertEquals(0f, profile.sample(1920), 0f)
        }
    }

    @Test fun interruptedWorkerStopsBeforeProcessing() {
        Thread.currentThread().interrupt()
        try {
            VocalSplit.analyze(FloatArray(8192))
            fail("interruption should abort separation")
        } catch (_: InterruptedException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
