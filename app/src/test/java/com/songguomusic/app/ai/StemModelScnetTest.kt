package com.songguomusic.app.ai

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class StemModelScnetTest {

    @Test fun dualModelSelectionPrefersScnetAndFallsBackToLegacyH2() {
        val dir = Files.createTempDirectory("song-stem-model-dual").toFile()
        try {
            // Empty directory defaults to legacy revision name.
            assertEquals(StemModel.REVISION, StemModel.activeRevision(dir))
            assertEquals(StemModel.file(dir), StemModel.activeFile(dir))

            // Legacy h2 installed alone -> active is h2.
            val h2 = StemModel.file(dir)
            h2.outputStream().use { it.write(ByteArray(16)) }
            assertEquals(StemModel.REVISION, StemModel.activeRevision(dir))
            assertEquals(StemModel.CORE_BYTES, StemModel.expectedBytes(h2))

            // SCNet source size classifier.
            assertTrue(StemModel.isScnetSource(StemModel.SCNET_CKPT_BYTES))
            assertTrue(StemModel.isScnetSource(StemModel.SCNET_BYTES))
            assertTrue(StemModel.isScnetSource(StemModel.SCNET_PACK_BYTES))
            assertFalse(StemModel.isScnetSource(StemModel.CORE_BYTES))
            assertFalse(StemModel.isScnetSource(StemModel.PACK_BYTES))
            assertFalse(StemModel.isScnetSource(StemModel.RANGE))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun scnetRecipeReconstructsPinnedOrtByteForByteWhenCheckpointPresent() {
        val recipeFile = File("src/main/assets/stems/scnet.recipe")
        assertTrue("Missing scnet.recipe asset", recipeFile.isFile && recipeFile.length() in 10_000L..600_000L)
        assertTrue("Missing SCNet-LICENSE.txt", File("src/main/assets/stems/SCNet-LICENSE.txt").isFile)

        val ckpt = File("../.codex-work/cache/scnet-lab/scnet_checkpoint_musdb18.ckpt")
        if (!ckpt.isFile || ckpt.length() != StemModel.SCNET_CKPT_BYTES) return

        val dir = Files.createTempDirectory("song-scnet-expand").toFile()
        try {
            var lastPct = -1
            val installed = StemModel.installScnet(dir, ckpt, { recipeFile.inputStream() }) { pct ->
                assertTrue(pct in 0..100)
                lastPct = pct
            }
            assertEquals(StemModel.scnetFile(dir), installed)
            assertEquals(StemModel.SCNET_BYTES, installed.length())
            assertTrue(StemModel.scnetValid(installed))
            assertTrue(StemModel.validAny(installed))
            assertEquals(StemModel.SCNET_REVISION, StemModel.activeRevision(dir))
            assertEquals(installed, StemModel.activeFile(dir))
            assertEquals(StemModel.SCNET_BYTES, StemModel.expectedBytes(installed))
            assertTrue("Expected expansion progress updates", lastPct >= 95)
        } finally {
            dir.deleteRecursively()
        }
    }
}
