package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test

class ArrangementProfileTest {

    @Test fun allSixteenStylesConsolidateIntoSixOrthogonalFamiliesWithValidProfiles() {
        val styles = PartScore.Style.entries
        assertEquals(16, styles.size)
        val families = styles.map { it.profile.family }.toSet()
        assertEquals(PartScore.ArrangementFamily.entries.toSet(), families)
        assertEquals(6, families.size)

        for (style in styles) {
            val p = style.profile
            assertTrue("$style exitBeats", p.exitBeats in 1.0..6.0)
            assertTrue("$style midBeats", p.midBeats in 0.2..4.0)
            assertTrue("$style topBeats", p.topBeats in 0.5..4.0)
            assertTrue("$style bassBeats", p.bassBeats in 0.2..4.0)
            assertTrue("$style bedBeats", p.bedBeats in 1.0..8.0)
            assertTrue("$style bodyBase", p.bodyBase in 0.5..1.0)
            assertTrue("$style bodyHarmonicGain", p.bodyHarmonicGain in 0.0..0.5)
            assertTrue("$style bedCutBase", p.bedCutBase in 0.5..1.0)
            assertTrue("$style cycleColorScale", p.cycleColorScale in 0.3..1.0)
        }
    }

    @Test fun redundantLegacyStylesShareIdenticalProfilesAndPreserveTelemetryLabels() {
        assertEquals(PartScore.Style.BACKING.profile, PartScore.Style.CARRY.profile)
        assertEquals(PartScore.Style.BACKING.profile, PartScore.Style.BASS.profile)
        assertEquals(PartScore.Style.REPLY.profile, PartScore.Style.GUEST.profile)

        val relayBase = PartScore.Style.RELAY.profile
        assertEquals(relayBase.copy(restoreFoundation = true), PartScore.Style.PAD.profile)
        assertEquals(relayBase.copy(vocalMode = PartScore.VocalMode.DIALOGUE), PartScore.Style.HOOK.profile)
        assertEquals(relayBase.copy(vocalMode = PartScore.VocalMode.REPRISE), PartScore.Style.REPRISE.profile)
        assertEquals(relayBase.copy(vocalMode = PartScore.VocalMode.UNISON), PartScore.Style.UNISON.profile)
        assertEquals(relayBase.copy(vocalMode = PartScore.VocalMode.CODA), PartScore.Style.CODA.profile)

        // Legacy plan.label strings must remain stable for FusionDiskCache and UI diagnostics.
        assertEquals("backing", PartScore.Plan(PartScore.Style.BACKING, 0, 0, 0, 0, 0, 0.0, false).label)
        assertEquals("carry", PartScore.Plan(PartScore.Style.CARRY, 0, 0, 0, 0, 0, 0.0, false).label)
        assertEquals("pattern", PartScore.Plan(PartScore.Style.MOTIF, 0, 0, 0, 0, 0, 0.0, true, pattern = 4).label)
    }
}
