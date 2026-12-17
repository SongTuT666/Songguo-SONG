package com.songguomusic.app.player.fusion

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

internal fun playbackFusionCache(cacheDir: File): FusionDiskCache =
    FusionDiskCache(File(cacheDir, "song-fusion-v3"))

/** Call on an IO worker. Only the previous cache's own hashed files are eligible. */
internal fun clearPreviousFusionCache(cacheDir: File) {
    val previous = File(cacheDir, "song-fusion-v2")
    if (Files.isDirectory(previous.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        FusionDiskCache(previous).clear()
    }
}

/** Blocking, single-owner cache. Use a dedicated app-private cache directory on an IO worker.
 * Authorization and rendition checks belong to the caller, including on hits. */
internal class FusionDiskCache(private val directory: File) {
    private var limit = 0L
    private var lastAccess = 0L

    @Synchronized
    fun setLimitMb(mb: Int) {
        limit = mb.coerceIn(0, 512) * 1024L * 1024L
        try {
            trim(limit)
        } catch (_: Exception) {
            // Storage is optional. A disabled cache still rejects all future reads.
        }
    }

    // A manual purge invalidates cache access, not the audio already owned by the sink.
    @Volatile var revision = 0L
        private set

    /** Bytes actually removed, or null if any managed file could not be cleared. */
    @Synchronized
    fun clear(): Long? {
        try {
            val path = directory.toPath()
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return 0L
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return null
            val files = directory.listFiles() ?: return null
            var deleted = 0L
            var failed = false
            for (file in files) {
                if (!owned(file)) continue
                val bytes = file.length()
                if (file.delete()) deleted += bytes
                else if (file.exists()) failed = true
            }
            return if (failed) null else deleted
        } catch (_: Exception) {
            return null
        } finally {
            revision++
        }
    }

    private fun owned(file: File): Boolean = file.extension in EXTENSIONS &&
        KEY.matches(file.nameWithoutExtension) && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    @Synchronized
    fun hasCachedEntry(key: String, ai: Boolean = false): Boolean =
        limit > 0L && KEY.matches(key) && File(directory, if (ai) "$key.aimix" else "$key.mix").isFile

    @Synchronized
    fun read(key: String, ai: Boolean = false): FusionOffer? {
        if (limit == 0L || !KEY.matches(key)) return null
        val file = File(directory, if (ai) "$key.aimix" else "$key.mix")
        return try {
            if (!file.isFile) return null
            val size = file.length()
            require(size in V4_OVERHEAD..minOf(limit, OVERHEAD + SPAN_BYTES + MAX_SAMPLES * 4L))
            val crc = checksum(key)
            val offer = DataInputStream(CheckedInputStream(file.inputStream().buffered(65_536), crc)).use { input ->
                require(input.readInt() == MAGIC)
                val format = input.readInt()
                val hasSpan = format and WITH_SPAN != 0
                // Low byte is the original format. Older AI entries have no label.
                val version = (format and 0xff) and WITH_SPAN.inv()
                val labelSize = format ushr 8
                require(labelSize == 0 || (ai && version >= VERSION && labelSize <= MAX_LABEL))
                require(!hasSpan || (!ai && version >= VERSION))
                val header = when (version) {
                    4 -> V4_OVERHEAD
                    5 -> V5_OVERHEAD
                    VERSION, HINGED_VERSION, EARLY, EARLY_HINGED -> OVERHEAD
                    else -> error("未知混音缓存版本")
                }
                val count = input.readInt()
                val extra = if (hasSpan) SPAN_BYTES else labelSize.toLong()
                require(count in 4..MAX_SAMPLES && count % 2 == 0 && size == header + extra + count * 4L)
                val time = FusionTimeline(
                    input.readLong(), input.readLong(), input.readLong(), input.readLong(),
                    input.readDouble(), input.readDouble(), input.readInt(),
                    if (version == 4) 0L else input.readLong(),
                    hinged = version == HINGED_VERSION || version == EARLY_HINGED,
                    early = version == EARLY || version == EARLY_HINGED,
                )
                var layers = if (version >= 6) {
                    FusionLayers(input.readInt(), input.readInt(), input.readInt()).takeUnless { it == NO_LAYERS }
                } else null
                require(valid(time, count, layers))
                // Only a standard print can be refined later. Preserve its exact edit
                // clock and the lead-overlap score used by the secondary review.
                val span = if (hasSpan) {
                    val enter = input.readInt()
                    val leave = input.readInt()
                    val pivot = input.readInt()
                    val flags = input.readInt()
                    val harmony = input.readDouble()
                    val overlap = input.readDouble()
                    require(flags>=0 && overlap.isFinite())
                    layers = layers?.copy(leadOverlap = overlap)
                    StemSpan(enter, leave, pivot, flags and 1 != 0, harmony, flags and 2 != 0,
                        (flags and RELEASE_ROOM.inv()) ushr 2, flags and RELEASE_ROOM != 0)
                        .also { require(validSpan(it, count, time)) }
                } else null
                val arrangement = if (labelSize == 0) null else {
                    val bytes = ByteArray(labelSize)
                    input.readFully(bytes)
                    String(bytes, Charsets.US_ASCII).takeIf { LABEL.matches(it) }
                }
                // Only the returned PCM and one small transfer buffer are allocated.
                val samples = try {
                    FloatArray(count)
                } catch (_: OutOfMemoryError) {
                    return null
                }
                val bytes = ByteArray(BLOCK)
                val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                for (pos in 0 until count step floats.capacity()) {
                    val n = minOf(count - pos, floats.capacity())
                    input.readFully(bytes, 0, n * 4)
                    floats.clear()
                    floats.get(samples, pos, n)
                }
                val actual = crc.value.toInt()
                require(input.readInt() == actual && input.read() == -1)
                require(samples.all { it in -1f..1f })
                val stage = if (ai) readTrace(key,actual,count) else null
                FusionOffer(time, samples, layers, span, stage, arrangement)
            }
            touch(file)
            offer
        } catch (_: Exception) {
            try { file.delete() } catch (_: SecurityException) { }
            null
        }
    }

    @Synchronized
    fun write(key: String, offer: FusionOffer, ai: Boolean = false, cacheRevision: Long = revision) {
        if (cacheRevision != revision) return
        val samples = offer.samples
        val trace = offer.trace?.takeIf { ai && StageTrace.valid(it.firstMs,it.data.size,samples.size) }
        val span = offer.span?.takeUnless { ai }
        if (span != null && (!validSpan(span, samples.size, offer.time) || offer.layers?.leadOverlap?.isFinite() == false)) return
        val label = offer.aiArrangement?.takeIf { ai && it.length <= MAX_LABEL && LABEL.matches(it) }
        val labelSize = label?.length ?: 0
        val size = OVERHEAD + samples.size * 4L + if (span == null) labelSize.toLong() else SPAN_BYTES
        if (size > limit || !KEY.matches(key) || !valid(offer.time, samples.size, offer.layers)) return
        if (!samples.all { it in -1f..1f }) return
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            val file = File(directory, if (ai) "$key.aimix" else "$key.mix")
            if (!trim(limit - size, replacing = file)) return
            val tmp = File(directory, "$key.part")
            try {
                val crc = checksum(key)
                val fingerprint: Int
                DataOutputStream(CheckedOutputStream(tmp.outputStream().buffered(65_536), crc)).use { output ->
                    output.writeInt(MAGIC)
                    val version = when {
                        offer.time.early && offer.time.hinged -> EARLY_HINGED
                        offer.time.early -> EARLY
                        offer.time.hinged -> HINGED_VERSION
                        else -> VERSION
                    }
                    output.writeInt(if (span == null) version or (labelSize shl 8) else version or WITH_SPAN)
                    output.writeInt(samples.size)
                    with(offer.time) {
                        output.writeLong(startUs)
                        output.writeLong(durationUs)
                        output.writeLong(resumeUs)
                        output.writeLong(lengthUs)
                        output.writeDouble(bpmA)
                        output.writeDouble(bpmB)
                        output.writeInt(splitBeat)
                        output.writeLong(nativeSplitUs)
                    }
                    with(offer.layers ?: NO_LAYERS) {
                        output.writeInt(firstMs)
                        output.writeInt(lastMs)
                        output.writeInt(dualMs)
                    }
                    if (span != null) {
                        output.writeInt(span.enter)
                        output.writeInt(span.leave)
                        output.writeInt(span.pivot)
                        output.writeInt((if (span.warp) 1 else 0) or (if (span.cycle) 2 else 0) or
                            (span.replies shl 2) or (if (span.releaseRoom) RELEASE_ROOM else 0))
                        output.writeDouble(span.harmony)
                        output.writeDouble(offer.layers?.leadOverlap ?: 0.0)
                    }
                    if (label != null) output.writeBytes(label)
                    val bytes = ByteArray(BLOCK)
                    val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    for (pos in samples.indices step floats.capacity()) {
                        val n = minOf(samples.size - pos, floats.capacity())
                        floats.clear()
                        floats.put(samples, pos, n)
                        output.write(bytes, 0, n * 4)
                    }
                    fingerprint = crc.value.toInt()
                    output.writeInt(fingerprint)
                }
                Files.move(tmp.toPath(), file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                touch(file)
                if (ai) {
                    // Optional sidecar. Audio layout, CRC and compatibility remain unchanged.
                    File(directory,"$key.cues").delete()
                    if (trace != null && size + trace.data.size + 12L <= limit)
                        writeTrace(key, fingerprint, trace)
                }
            } finally {
                tmp.delete()
            }
        } catch (_: Exception) {
            // Failed publication must not abort playback or leave a partial hit.
        }
    }

    private fun readTrace(key: String, fingerprint: Int, samples: Int): StageTrace? {
        val file = File(directory,"$key.cues")
        if (!file.isFile) return null
        return try {
            val count = file.length()-12L
            require(count in 8L..StageTrace.MAX_BYTES * 10L / 8L)
            val crc = checksum(key)
            val result = DataInputStream(CheckedInputStream(file.inputStream().buffered(16_384), crc)).use { input ->
                require(input.readInt()==fingerprint)
                // Only the optional sidecar changes. Legacy firstMs is always nonnegative.
                val header = input.readInt()
                val first = header and Int.MAX_VALUE
                val stride = if (header < 0) 10 else 8
                require(count % stride == 0L)
                val frames = count.toInt()/stride
                require(StageTrace.valid(first,frames*8,samples))
                val bytes = ByteArray(frames*8)
                input.readFully(bytes)
                val vocals = if (stride == 10) ByteArray(frames*2).also { input.readFully(it) } else null
                val saved = crc.value.toInt()
                require(input.readInt()==saved && input.read()==-1)
                StageTrace(first,bytes,vocals)
            }
            touch(file)
            result
        } catch (_: Exception) {
            runCatching { file.delete() }
            null
        }
    }

    private fun writeTrace(key: String, fingerprint: Int, trace: StageTrace) {
        // Never evict playable audio to make room for stage metadata.
        val used = directory.listFiles()?.sumOf { it.length() } ?: return
        if (used + trace.data.size + 12L > limit) return
        val vocals = trace.vocalLevels?.takeIf {
            it.size == trace.data.size / 4 && used + trace.data.size + it.size + 12L <= limit
        }
        val part = File(directory,"$key.part")
        val file = File(directory,"$key.cues")
        val crc = checksum(key)
        DataOutputStream(CheckedOutputStream(part.outputStream().buffered(16_384), crc)).use { output ->
            output.writeInt(fingerprint)
            output.writeInt(if (vocals == null) trace.firstMs else trace.firstMs or Int.MIN_VALUE)
            output.write(trace.data)
            if (vocals != null) output.write(vocals)
            output.writeInt(crc.value.toInt())
        }
        Files.move(part.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        touch(file)
    }

    // Model files live in noBackupFilesDir. Derived PCM and final mixes share a
    // single budget. Discard reconstructible working blocks before finished audio.
    @Synchronized
    fun hasCachedStems(): Boolean =
        limit >= STEM_SIZE && directory.isDirectory &&
            directory.listFiles()?.any { it.isFile && it.name.endsWith(".stem") } == true

    @Synchronized
    fun hasCachedStem(key: String, cacheRevision: Long = revision): Boolean {
        if (cacheRevision != revision || limit < STEM_SIZE || !KEY.matches(key)) return false
        val file = File(directory, "$key.stem")
        return file.isFile && file.length() == STEM_SIZE
    }

    @Synchronized
    fun readStems(key: String, reuse: Array<FloatArray>? = null, cacheRevision: Long = revision): Array<FloatArray>? {
        if (cacheRevision != revision) return null
        require(reuse==null || (reuse.size==4 && reuse.all { it.size==StemBlocks.COUNT }))
        if (limit==0L || !KEY.matches(key)) return null
        val file=File(directory,"$key.stem")
        if (!file.isFile) return null
        return try {
            require(file.length()==STEM_SIZE)
            val crc=checksum(key)
            val parts=DataInputStream(CheckedInputStream(file.inputStream().buffered(65_536), crc)).use { stream ->
                val data=reuse ?: Array(4) { FloatArray(StemBlocks.COUNT) }
                for (lane in data) StemBlocks.read(stream,lane)
                val value=crc.value.toInt()
                require(stream.readInt()==value && stream.read()==-1)
                data
            }
            touch(file)
            parts
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    @Synchronized
    fun writeStems(key: String, data: Array<FloatArray>, cacheRevision: Long = revision) {
        if (cacheRevision != revision) return
        if (limit<STEM_SIZE || !KEY.matches(key) || data.size!=4) return
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            val file=File(directory,"$key.stem")
            if (!trim(limit-STEM_SIZE, replacing = file, stemsOnly = true)) return
            val tmp=File(directory,"$key.part")
            try {
                val crc=checksum(key)
                DataOutputStream(CheckedOutputStream(tmp.outputStream().buffered(65_536), crc)).use { stream ->
                    data.forEach { StemBlocks.write(it,stream) }
                    stream.writeInt(crc.value.toInt())
                }
                Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                touch(file)
            } finally { tmp.delete() }
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Exception) {
            // A cache miss may cost CPU. It must never silence the player.
        }
    }

    @Synchronized
    fun isReviewedStandard(key: String, cacheRevision: Long = revision): Boolean {
        if (cacheRevision != revision || limit == 0L || !KEY.matches(key)) return false
        val file = File(directory, "$key.rev")
        if (!file.isFile) return false
        return try {
            require(file.length() == REV_SIZE)
            val crc = checksum(key)
            DataInputStream(CheckedInputStream(file.inputStream().buffered(1024), crc)).use { input ->
                require(input.readInt() == REV_MAGIC)
                require(input.readInt() == REV_VERSION)
                val expected = crc.value.toInt()
                require(input.readInt() == expected && input.read() == -1)
            }
            touch(file)
            true
        } catch (_: Exception) {
            runCatching { file.delete() }
            false
        }
    }

    @Synchronized
    fun writeReviewedStandard(key: String, cacheRevision: Long = revision) {
        if (cacheRevision != revision || limit < REV_SIZE || !KEY.matches(key)) return
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            val file = File(directory, "$key.rev")
            if (!trim(limit - REV_SIZE, replacing = file, stemsOnly = true)) return
            val tmp = File(directory, "$key.part")
            try {
                val crc = checksum(key)
                DataOutputStream(CheckedOutputStream(tmp.outputStream().buffered(1024), crc)).use { output ->
                    output.writeInt(REV_MAGIC)
                    output.writeInt(REV_VERSION)
                    output.writeInt(crc.value.toInt())
                }
                Files.move(tmp.toPath(), file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                touch(file)
            } finally { tmp.delete() }
        } catch (_: Exception) {
            // Best-effort negative marker; never block playback or fail silently on storage error.
        }
    }

    @Synchronized
    fun clearAI() {
        revision++
        directory.listFiles()?.filter {
            it.extension in setOf("stem","aimix","cues","rev") && KEY.matches(it.nameWithoutExtension)
        }?.forEach { it.delete() }
    }

    private fun touch(file: File) {
        lastAccess = maxOf(System.currentTimeMillis(), lastAccess + 1L)
        file.setLastModified(lastAccess)
    }

    private fun trim(budget: Long, replacing: File? = null, stemsOnly: Boolean = false): Boolean {
        if (!directory.exists()) return true
        val files = directory.listFiles() ?: return false
        var used = 0L
        val entries = files.filter { file ->
            if (file == replacing || !owned(file)) return@filter false
            if (file.extension == "part" && file.delete()) return@filter false
            used += file.length()
            true
        }
        if (budget > 0L && used <= budget) return true
        if (stemsOnly && entries.filter { it.extension !in EPHEMERAL_EXTENSIONS }.sumOf { it.length() } > budget) return false
        for (file in entries.sortedWith(compareBy<File> { it.extension !in EPHEMERAL_EXTENSIONS }.thenBy { it.lastModified() })) {
            if (budget > 0L && used <= budget) break
            if (stemsOnly && file.extension !in EPHEMERAL_EXTENSIONS) break
            val length = file.length()
            if (file.delete()) used -= length
        }
        return used <= budget
    }

    private companion object {
        const val STEM_SIZE=4L*StemBlocks.BYTES+4L
        const val MAGIC = 0x5347464D
        const val VERSION = 6
        // Same compact header, but splitBeat defines a two-part tempo ramp.
        // Keep writing v6 for linear offers, including ordinary non-AI playback.
        const val HINGED_VERSION = 7
        const val EARLY = 8
        const val EARLY_HINGED = 9
        const val WITH_SPAN = 0x10
        const val SPAN_BYTES = 32L
        // AI labels and standard edit spans are mutually exclusive and share the same size bound.
        const val MAX_LABEL = 32
        val LABEL = Regex("[a-z]+(?:[+][a-z]+)*")
        const val V4_OVERHEAD = 68L
        const val V5_OVERHEAD = V4_OVERHEAD + 8L // native split
        const val OVERHEAD = V5_OVERHEAD + 12L // three measured layer times
        val NO_LAYERS = FusionLayers(-1, -1, -1)
        const val MAX_SAMPLES = 32 * 48_000 * 2
        // Low two flags, 28 quarter-beat reply slots, then the release
        // flag. Keep the sign bit unused so malformed headers fail closed.
        const val RELEASE_ROOM = 1 shl 30
        const val REV_MAGIC = 0x53474652
        const val REV_VERSION = 1
        const val REV_SIZE = 12L
        const val BLOCK = 64 * 1024
        val EPHEMERAL_EXTENSIONS = setOf("stem", "rev")
        val EXTENSIONS = setOf("mix", "part", "stem", "aimix", "cues", "rev")
        val KEY = Regex("[a-f0-9]{64}")

        // Bind the file to its key without storing any source identifiers in the payload.
        fun checksum(key: String) = CRC32().apply { update(key.toByteArray(Charsets.US_ASCII)) }

        fun validSpan(span: StemSpan, count: Int, time: FusionTimeline) =
            span.enter in 0 until span.leave && span.leave <= count/2 && span.pivot in 0..count/2 &&
                span.harmony.isFinite() && !(span.warp && time.native) &&
                (!span.releaseRoom || (span.warp && !span.cycle && span.replies==0)) &&
                (span.replies==0 || (span.warp && !span.cycle && span.replies in 1 until (1 shl SharedHook.SLOTS)))

        fun valid(t: FusionTimeline, count: Int, layers: FusionLayers?) =
            count in 4..MAX_SAMPLES && count % 2 == 0 &&
            t.startUs in 1L until t.durationUs && t.durationUs <= 86_400_000_000L &&
            t.resumeUs in 1L..62_000_000L &&
            (t.early || t.resumeUs <= 32_000_000L || (!t.native && t.resumeUs <= (t.lengthUs-t.splitUs)*4.25)) && t.lengthUs == count * 1_000_000L / 96_000L &&
            (t.native || (t.bpmA in 60.0..170.0 && t.bpmB in 60.0..170.0)) && t.valid &&
            (layers == null || (layers.firstMs >= 0 && layers.firstMs < layers.lastMs &&
                layers.lastMs <= (t.lengthUs + 999L) / 1_000L &&
                layers.dualMs in 0..(layers.lastMs - layers.firstMs)))
    }
}
