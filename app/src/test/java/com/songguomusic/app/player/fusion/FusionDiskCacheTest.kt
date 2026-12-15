package com.songguomusic.app.player.fusion

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FusionDiskCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val directory get() = File(temp.root, "bridges")
    private val cache by lazy { FusionDiskCache(directory) }
    private val mix by lazy {
        FusionOffer(
            FusionTimeline(1_000_000, 17_000_000, 8_000_000, 16_000_000, 120.0, 120.0),
            FloatArray(16 * 96_000) { ((it % 997) - 500) / 509f },
        )
    }

    @Test fun aiReplayKeepsTheWinningArrangementIndependentOfStageData() {
        cache.setLimitMb(8)
        val memory = FusionReuse()
        val trace = StageTrace(20, ByteArray(80) { it.toByte() })
        for (label in listOf("classic", "reprise+kit", "pattern+air")) {
            val offer = FusionOffer(mix.time, mix.samples, trace = trace, aiArrangement = label)
            val selected = checkNotNull(StemResult(offer, "ok", full = true).selectedForReplay(mix))
            memory.put(a, selected, 0L)
            assertEquals(label, memory.get(a, 1L)?.offer?.aiArrangement)
            cache.write(a, selected, ai = true)
            val next = FusionDiskCache(directory).apply { setLimitMb(8) }
            val restored = checkNotNull(next.read(a, ai = true))
            assertEquals(label, restored.aiArrangement)
            assertEquals(mix.printId, restored.printId)
            assertArrayEquals(mix.samples, restored.samples, 0f)
            assertArrayEquals(trace.data, checkNotNull(restored.trace).data)
            assertTrue(File(directory, "$a.cues").delete())
            assertEquals(label, next.read(a, ai = true)?.aiArrangement)
        }
    }

    @Test fun unlabelledAiStaysUnknownAndStandardBytesNeverIncludeTheLabel() {
        cache.setLimitMb(16)
        val tagged = FusionOffer(mix.time, mix.samples, aiArrangement = "classic")
        cache.write(a, mix)
        val file = File(directory, "$a.mix")
        val before = file.readBytes()
        cache.write(a, tagged)
        assertArrayEquals(before, file.readBytes())
        assertNull(checkNotNull(cache.read(a)).aiArrangement)
        // The original unlabelled format had identical bytes for the two file extensions.
        file.copyTo(File(directory, "$a.aimix"))
        val old = checkNotNull(cache.read(a, ai = true))
        assertNull(old.aiArrangement)
        assertEquals(mix.printId, old.printId)
    }

    @Test fun labelCorruptionIsCoveredByTheAiChecksum() {
        cache.setLimitMb(8)
        cache.write(a, FusionOffer(mix.time, mix.samples, aiArrangement = "classic"), ai = true)
        RandomAccessFile(File(directory, "$a.aimix"), "rw").use {
            it.seek(84L)
            it.writeBytes("backing")
        }
        assertNull(cache.read(a, ai = true))
    }

    @Test fun anInstrumentalReleaseCannotAliasTheHighestResponseBit() {
        cache.setLimitMb(12)
        fun ending(mask: Int,cycle: Boolean=false) = FusionOffer(mix.time,mix.samples,
            span=StemSpan(48_000,720_000,576_000,true,.80,cycle,mask,releaseRoom=true))
        cache.write(a,ending(0))
        val bridge=checkNotNull(FusionDiskCache(directory).apply { setLimitMb(12) }.read(a)?.span)
        assertTrue(bridge.releaseRoom)
        assertEquals(0,bridge.replies)
        cache.write(b,ending(1 shl (SharedHook.SLOTS-1)))
        cache.write(c,ending(0,true))
        assertNull(cache.read(b))
        assertNull(cache.read(c))
    }

    @Test fun preserveOnlyTheReplyRhythmInARefinableBridge() {
        cache.setLimitMb(12)
        val slots=(1 shl (SharedHook.SLOTS-1)) or 0x38
        fun score(mask: Int, loop: Boolean=false) = FusionOffer(mix.time,mix.samples,
            span=StemSpan(48_000,720_000,576_000,true,.80,loop,mask))
        cache.write(a,score(slots))
        val other=FusionDiskCache(directory).apply { setLimitMb(12) }
        assertEquals(slots,checkNotNull(other.read(a)?.span).replies)
        cache.write(b,score(slots,true))
        cache.write(c,score(1 shl SharedHook.SLOTS))
        assertNull(cache.read(b))
        assertNull(cache.read(c))
    }

    @Test fun earlyNativeBridgeReopensWithTheSameSplitAndDecoderBudget() {
        cache.setLimitMb(12)
        val t=FusionTimeline(20_000_000L,38_000_000L,7_000_000L,9_500_000L,
            .0,.0,0,nativeSplitUs=6_100_000L,early=true)
        val offer=FusionOffer(t,FloatArray(912_000) { .15f },
            span=StemSpan(145_000,400_000,292_800,false,.1))
        cache.write(a,offer)
        val back=checkNotNull(FusionDiskCache(directory).apply { setLimitMb(12) }.read(a))
        assertTrue(back.time.native && back.time.early && back.time.valid)
        assertEquals(offer.printId,back.printId)
        assertEquals(t.transferUs,back.time.transferUs)
        assertEquals(t.nativeSplitUs,back.time.nativeSplitUs)
        assertEquals(292_800,back.span?.pivot)
        assertFalse(back.time.canEnter(25_400_000L))
    }

    @Test fun enhancedCacheRestoresTheTwoTempoSlopes() {
        val clock = PhraseMix.Clock(106.0,128.0,48,34)
        val frames = (clock.length*48_000).toInt()
        val t = FusionTimeline(12_000_000,38_000_000,23_000_000,frames*1_000_000L/48_000,
            clock.a,clock.b,34,hinged=true)
        assertTrue(t.valid)
        cache.setLimitMb(16)
        cache.write(a,FusionOffer(t, FloatArray(frames*2) { .025f }),ai=true)
        val read = checkNotNull(cache.read(a,ai=true)).time
        assertTrue(read.hinged)
        assertEquals(t.splitUs,read.splitUs)
        for (at in 0..t.lengthUs step 100_000L) {
            assertEquals(t.mediaUs(t.startUs+at),read.mediaUs(t.startUs+at))
        }
    }

    @Test fun standardReplayKeepsARefinableEditWithoutOriginalAudioAndReviewCanSealIt() {
        val layers = FusionLayers(1000,15000,6200,leadOverlap=.245)
        val span = StemSpan(48_000,720_000,576_000,true,.87,cycle=true)
        val pending = FusionOffer(mix.time,mix.samples,layers,span)
        cache.setLimitMb(12)
        cache.write(a,pending)
        val other = FusionDiskCache(directory).apply { setLimitMb(12) }
        val restored = checkNotNull(other.read(a))
        assertEquals(layers,restored.layers)
        assertArrayEquals(mix.samples,restored.samples,0f)
        val edit = checkNotNull(restored.span)
        assertEquals(span.enter,edit.enter)
        assertEquals(span.leave,edit.leave)
        assertEquals(span.pivot,edit.pivot)
        assertEquals(span.harmony,edit.harmony,0.0)
        assertTrue(edit.warp && edit.cycle)
        assertEquals(88+32+4L*mix.samples.size, File(directory,"$a.mix").length())
        other.write(a,FusionOffer(restored.time,restored.samples,restored.layers))
        assertNull(checkNotNull(cache.read(a)).span)
        other.write(b,pending,ai=true)
        assertNull(checkNotNull(cache.read(b,ai=true)).span)
    }

    @Test fun anInvalidResumeEditIsRejectedEvenAfterCrcRepair() {
        cache.setLimitMb(8)
        val pending = FusionOffer(mix.time,mix.samples,span=StemSpan(10,48_000,12_000,true,.3))
        cache.write(a,pending)
        val file = File(directory,"$a.mix")
        val bytes = file.readBytes()
        ByteBuffer.wrap(bytes).putInt(84, -1)
        repairCrc(bytes)
        file.writeBytes(bytes)
        assertNull(cache.read(a))
        assertFalse(file.exists())
    }

    @Test fun publishingTheSameBridgeAgainDoesNotEvictAnotherReadyPair() {
        cache.setLimitMb(12)
        cache.write(a,mix)
        cache.write(b,mix)
        cache.write(b,mix)
        assertNotNull(cache.read(a))
        assertNotNull(cache.read(b))
    }

    @Test fun replayUsesAcceptedShortEnhancementAndOnlySealsDefinitiveStandardDecisions() {
        val span = StemSpan(48_000,720_000,576_000,true,.87)
        val standard = FusionOffer(mix.time,mix.samples,span=span)
        val upgraded = FusionOffer(mix.time,FloatArray(mix.samples.size) { .125f },span=span)
        val short = StemResult(upgraded, "9600ms-w9-c2-d8500", full=false)
        assertSame(upgraded,short.selectedForReplay(standard))
        val reviewed = checkNotNull(StemResult(null,"review",full=true).selectedForReplay(standard))
        assertSame(standard.samples,reviewed.samples)
        assertNull(reviewed.span)
        for (reason in listOf("worker","headroom","span","review")) {
            assertNull(StemResult(null,reason,full=false).selectedForReplay(standard))
        }
        assertSame(span,standard.span)
    }

    @Test fun measuredDualSourceTimeSurvivesReopeningWithoutCountingDryHandles() {
        val time = FusionTimeline(155_000_000, 180_000_000, 25_000_000, 26_000_000,
            0.0, 0.0, 0, nativeSplitUs = 17_000_000)
        val layers = FusionLayers(1_000, 25_000, 21_320)
        val offer = FusionOffer(time, FloatArray(26 * 96_000) { .125f }, layers)
        cache.setLimitMb(10)
        cache.write(a, offer)
        assertEquals(88L + offer.samples.size * 4L, File(directory, "$a.mix").length())
        val restored = checkNotNull(FusionDiskCache(directory).apply { setLimitMb(10) }.read(a))
        assertEquals(layers, restored.layers)
        assertEquals(24_000_000L, restored.time.savedUs)
        assertEquals(time.lengthUs, restored.time.lengthUs)
        assertArrayEquals(offer.samples, restored.samples, 0f)
    }

    @Test fun invalidLayerTimesDoNotEvictOrOverwriteAnExistingHit() {
        cache.setLimitMb(6)
        cache.write(a, mix)
        for (invalid in listOf(
            FusionLayers(-1, -1, -1), FusionLayers(-1, 700, 20), FusionLayers(700, 700, 0),
            FusionLayers(900, 800, 0), FusionLayers(0, 16_001, 0), FusionLayers(0, 90, -1),
            FusionLayers(20, 90, 71), FusionLayers(Int.MIN_VALUE, Int.MAX_VALUE, 1),
        )) {
            cache.write(b, FusionOffer(mix.time, mix.samples, invalid))
            assertFalse(File(directory, "$b.mix").exists())
        }
        assertNull(checkNotNull(cache.read(a)).layers)
    }

    private fun repairCrc(bytes: ByteArray) {
        val crc = CRC32()
        crc.update(a.toByteArray(Charsets.US_ASCII))
        crc.update(bytes, 0, bytes.size - 4)
        ByteBuffer.wrap(bytes).putInt(bytes.size - 4, crc.value.toInt())
    }

    @Test fun crcProtectsLayerMetadataAndAnInvalidIntervalFailsEvenWithMatchingCrc() {
        val time = FusionTimeline(1_000_000, 1_800_000, 700_000, 1_000_000,
            0.0, 0.0, 0, nativeSplitUs = 500_000)
        cache.setLimitMb(1)
        cache.write(a, FusionOffer(time, FloatArray(96_000), FusionLayers(100, 900, 510)))
        val file = File(directory, "$a.mix")
        val encoded = file.readBytes()
        val header = ByteBuffer.wrap(encoded)
        assertEquals(6, header.getInt(4))
        header.putInt(80, 511)
        file.writeBytes(encoded)
        assertNull(cache.read(a))
        header.putInt(80, 801)
        repairCrc(encoded)
        file.writeBytes(encoded)
        assertNull(cache.read(a))
        assertFalse(file.exists())
    }

    @Test fun legacyTempoAndNativeEntriesDoNotInventLayerMetrics() {
        cache.setLimitMb(1)
        val file = File(directory, "$a.mix")
        for (version in listOf(4, 5)) {
            val time = if (version == 4) FusionTimeline(1_000_000, 1_800_000, 700_000, 1_000_000, 120.0, 120.0, 1)
                else FusionTimeline(1_000_000, 1_800_000, 700_000, 1_000_000, 0.0, 0.0, 0, nativeSplitUs = 510_000)
            val pcm = FloatArray(96_000) { .25f }
            cache.write(a, FusionOffer(time, pcm))
            val encoded = file.readBytes()
            val headerBytes = if (version == 4) 64 else 72
            val legacy = ByteArray(headerBytes + pcm.size * 4 + 4)
            encoded.copyInto(legacy, 0, 0, headerBytes)
            ByteBuffer.wrap(legacy).putInt(4, version)
            encoded.copyInto(legacy, headerBytes, 84, encoded.size - 4)
            repairCrc(legacy)
            file.writeBytes(legacy)
            val restored = checkNotNull(cache.read(a))
            assertNull(restored.layers)
            assertEquals(time.splitUs, restored.time.splitUs)
            assertArrayEquals(pcm, restored.samples, 0f)
        }
    }

    @Test fun nativeBridgeRestoresAnExactNonBeatSplit() {
        cache.setLimitMb(8)
        val t = FusionTimeline(60_000_000, 64_000_000, 4_000_000, 5_000_000,
            0.0, 0.0, 0, nativeSplitUs = 2_456_780)
        assertTrue(t.valid)
        val pcm = FloatArray(5 * 96_000) { .18f }
        cache.write(b, FusionOffer(t, pcm))
        val restored = checkNotNull(cache.read(b))
        assertEquals(t.splitUs, restored.time.splitUs)
        assertEquals(t.savedUs, restored.time.savedUs)
        assertArrayEquals(pcm, restored.samples, 0f)
    }

    @Test fun disabledByDefaultAndFullPrecisionAcrossInstances() {
        cache.write(a, mix)
        assertFalse(directory.exists())
        cache.setLimitMb(6)
        cache.write(a, mix)
        val next = FusionDiskCache(directory)
        next.setLimitMb(6)
        val restored = checkNotNull(next.read(a))
        assertArrayEquals(mix.samples, restored.samples, 0f)
        assertEquals(mix.time.startUs, restored.time.startUs)
        assertEquals(mix.time.durationUs, restored.time.durationUs)
        assertEquals(mix.time.resumeUs, restored.time.resumeUs)
        assertEquals(mix.time.lengthUs, restored.time.lengthUs)
        assertEquals(mix.time.bpmA, restored.time.bpmA, 0.0)
        assertEquals(mix.time.bpmB, restored.time.bpmB, 0.0)
        assertEquals(1, directory.listFiles()!!.size)
    }

    @Test fun mostRecentReadSurvivesEvictionAndReducingTheLimitTrimsImmediately() {
        cache.setLimitMb(12)
        cache.write(a, mix)
        cache.write(b, mix)
        assertNotNull(cache.read(a))
        cache.write(c, mix)
        assertNull(cache.read(b))
        assertNotNull(cache.read(a))
        cache.setLimitMb(6)
        assertNull(cache.read(c))
        assertNotNull(cache.read(a))
        assertTrue(directory.listFiles()!!.sumOf { it.length() } <= 6 * 1024 * 1024L)
        cache.setLimitMb(0)
        assertTrue(directory.listFiles()!!.isEmpty())
        cache.write(b, mix)
        assertNull(cache.read(b))
    }

    @Test fun oversizeTraversalInvalidSamplesAndInvalidDurationsAreRejected() {
        cache.setLimitMb(5)
        cache.write(a, mix)
        assertNull(cache.read(a))
        cache.setLimitMb(12)
        cache.write("../$a", mix)
        assertFalse(File(temp.root, "$a.mix").exists())
        cache.write(a, FusionOffer(mix.time, FloatArray(96)))
        mix.samples[80] = Float.NaN
        cache.write(b, mix)
        assertNull(cache.read(a))
        assertNull(cache.read(b))
    }

    @Test fun corruptVersionOversizedCountTruncationKeySwapAndCrcAreMisses() {
        cache.setLimitMb(32)
        val file = File(directory, "$a.mix")
        fun corrupt(edit: RandomAccessFile.() -> Unit) {
            cache.write(a, mix)
            RandomAccessFile(file, "rw").use { it.edit() }
            assertNull(cache.read(a))
            assertFalse(file.exists())
        }
        corrupt { seek(4L); writeInt(-1) }
        corrupt { seek(8L); writeInt(Int.MAX_VALUE) }
        corrupt { setLength(19) }
        corrupt {
            seek(108L)
            val value = readUnsignedByte()
            seek(108L)
            writeByte(value xor 1)
        }
        cache.write(a, mix)
        file.copyTo(File(directory, "$b.mix"))
        assertNull(cache.read(b))
        assertNotNull(cache.read(a))
    }

    @Test fun upgradeOnlyClearsOldHashedFilesAndKeepsNewPrintsAcrossRestarts() {
        val old = temp.newFolder("song-fusion-v2")
        val obsolete = listOf("mix", "aimix", "cues", "stem", "part").map {
            File(old, "$a.$it").apply { writeText("old") }
        }
        val unrelated = listOf(File(old, "local.mix"), File(old, "$a.onnx"),
            File(temp.root, "$a.aimix"), File(temp.newFolder("other"), "$a.stem"))
        unrelated.forEach { it.writeText("keep") }
        fun open() = playbackFusionCache(temp.root).apply { setLimitMb(8) }
        val offer = FusionOffer(mix.time, mix.samples, aiArrangement = "reprise+kit")
        open().write(a, offer, ai = true)
        assertTrue(File(temp.root, "song-fusion-v3/$a.aimix").isFile)
        assertTrue(obsolete.all { it.isFile })
        repeat(2) {
            clearPreviousFusionCache(temp.root)
            assertTrue(obsolete.none { it.exists() })
            unrelated.forEach { assertEquals("keep", it.readText()) }
            val restored = checkNotNull(open().read(a, ai = true))
            assertEquals(offer.aiArrangement, restored.aiArrangement)
            assertEquals(offer.printId, restored.printId)
        }
    }

    @Test fun manualPurgeRejectsOldWritesWithoutDisablingNewCacheOrMutatingLiveAudio() {
        cache.setLimitMb(64)
        val old = cache.revision
        cache.write(a, mix)
        cache.write(b, mix, ai = true)
        val inUse = checkNotNull(cache.read(b, ai = true))
        val samples = inUse.samples.copyOf()
        val parts = Array(4) { FloatArray(StemBlocks.COUNT) }
        cache.writeStems(c, parts)
        assertTrue(cache.hasCachedStems())
        File(directory, "$b.cues").writeText("stage")
        File(directory, "$c.part").writeText("partial")
        val removed = directory.listFiles()!!.sumOf { it.length() }
        val keep = listOf("$a.sgai", "other.mix", "user.flac").map { File(directory, it).apply { writeText("keep") } }

        assertEquals(removed, cache.clear())
        assertArrayEquals(samples, inUse.samples, 0f)
        assertTrue(keep.all { it.readText() == "keep" })
        assertEquals(keep.toSet(), directory.listFiles()!!.toSet())
        cache.write(a, mix, cacheRevision = old)
        cache.write(b, mix, ai = true, cacheRevision = old)
        cache.writeStems(c, parts, old)
        assertNull(cache.read(a))
        assertNull(cache.read(b, ai = true))
        assertFalse(cache.hasCachedStems())
        assertEquals(0L, cache.clear())

        cache.write(a, mix)
        cache.writeStems(c, parts)
        assertNotNull(cache.read(a))
        assertNull(cache.readStems(c, cacheRevision = old))
        assertNotNull(cache.readStems(c))
    }

    @Test fun cleanupKeepsUnrelatedFilesAndStorageFailureDoesNotEscape() {
        cache.setLimitMb(12)
        cache.write(a, mix)
        val stale = File(directory, "$b.part").apply { writeText("aborted") }
        val other = File(directory, "unrelated.txt").apply { writeText("keep") }
        cache.clear()
        assertFalse(stale.exists())
        assertTrue(other.exists())
        cache.write(a, mix)
        assertNotNull(cache.read(a))
        val unavailable = FusionDiskCache(other)
        unavailable.setLimitMb(12)
        unavailable.write(a, mix)
        assertNull(unavailable.read(a))
        assertNull(unavailable.clear())
        assertEquals("keep", other.readText())
    }

    @Test fun reviewedStandardMarkerIsScopedToEnhancedKeyPreservesSpanAndClearsWithAI() {
        val span = StemSpan(48_000, 720_000, 576_000, true, .87)
        val standard = FusionOffer(mix.time, mix.samples, span = span)
        cache.setLimitMb(12)
        cache.write(a, standard) // edit-27 standard entry
        cache.writeReviewedStandard(b) // stems-31 negative marker

        val reopened = FusionDiskCache(directory).apply { setLimitMb(12) }
        assertTrue(reopened.isReviewedStandard(b))
        assertFalse(reopened.isReviewedStandard(c)) // stems-32+ is NOT blocked
        assertNotNull(reopened.read(a)?.span) // edit-27 keeps its StemSpan intact

        // Key-swap and corruption are rejected.
        File(directory, "$b.rev").copyTo(File(directory, "$c.rev"))
        assertFalse(reopened.isReviewedStandard(c))
        assertFalse(File(directory, "$c.rev").exists())

        // clearAI removes .rev markers so AI can re-evaluate while preserving standard .mix + span.
        reopened.clearAI()
        assertFalse(reopened.isReviewedStandard(b))
        assertNotNull(reopened.read(a)?.span)
    }
}
