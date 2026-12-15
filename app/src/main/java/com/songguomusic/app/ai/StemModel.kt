package com.songguomusic.app.ai

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.round

/** All supported imports and network data must resolve to one pinned local model. */
internal object StemModel {
    // Primary lightweight 4-stem model: SCNet (MIT, lossless FP32, 7.8 s stereo at 44.1 kHz).
    const val SCNET_REVISION = "sc1-b35dedc65dd9"
    const val SCNET_BYTES = 43_702_856L
    const val SCNET_SHA = "b35dedc65dd978d96b8ebd7d1ffa0e543e387520214da799a66592d7a1aabfe8"
    const val SCNET_CKPT_BYTES = 42_434_986L
    const val SCNET_CKPT_SHA = "1bc0d1abb20bfdf966dcd07637bafd03e4bc13653d09ef18bc9b3e342eafe2aa"
    const val SCNET_PACK_BYTES = 39_711_239L

    // Legacy HT-Demucs h2 model retained for zero-breakage upgrades and offline packs.
    const val REVISION = "h2-b7f95a11a1e8"
    const val CORE_BYTES = 54_524_032L
    const val CORE_SHA = "b7f95a11a1e8c61999e7dd6f438dac89feaf792ba09e172486ca6a5d347b74a9"
    const val PREVIOUS_BYTES = 54_345_464L
    const val PREVIOUS_PACK = 48_148_565L
    private const val PREVIOUS_ID = "h1-b9ad88bf6028"
    private const val PREVIOUS_SHA = "b9ad88bf60287500c47a57ec683779d87d208783d0dda9f6f91fdd61e4162338"
    const val ORIGINAL = 165_612_636L
    const val START = 81_364_931L
    const val RANGE = ORIGINAL - START
    const val PACK_BYTES = 48_203_647L
    private const val RANGE_SHA = "bc7ff2dc735545b4eed3bbdedb6c0ef76ef8957fbd90c68956c2f3698d97189c"
    private const val ORIGINAL_SHA = "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a"
    const val OLD_NAME = "htdemucs-d05c269d0178.onnx"

    class Invalid : IOException("Resource integrity check failed")

    val installedSize = "%.1f MB".format(java.util.Locale.ROOT, CORE_BYTES / 1_000_000.0)
    val scnetInstalledSize = "%.1f MB".format(java.util.Locale.ROOT, SCNET_BYTES / 1_000_000.0)
    val legacyInstalledSize = "%.1f MB".format(java.util.Locale.ROOT, CORE_BYTES / 1_000_000.0)

    fun scnetFile(dir: File) = File(dir, "stems-$SCNET_REVISION.ort")
    fun scnetPartial(dir: File) = File(dir, "stems-$SCNET_REVISION.part")
    fun file(dir: File) = File(dir, "stems-$REVISION.ort")
    fun previous(dir: File) = File(dir, "stems-$PREVIOUS_ID.ort")
    fun staging(dir: File) = File(dir, "stems-h1.import")
    // The remote source, cut point and digest have not changed.
    fun partial(dir: File) = File(dir, "stems-$PREVIOUS_ID.part")

    /** Prefer SCNet sc1 when installed; seamlessly fall back to existing HT-Demucs h2. */
    fun activeFile(dir: File): File {
        val sc = scnetFile(dir)
        return if (sc.isFile && sc.length() == SCNET_BYTES) sc else file(dir)
    }

    fun activeRevision(dir: File): String {
        val sc = scnetFile(dir)
        return if (sc.isFile && sc.length() == SCNET_BYTES) SCNET_REVISION else REVISION
    }

    fun expectedBytes(f: File): Long = if (f.name == "stems-$SCNET_REVISION.ort") SCNET_BYTES else CORE_BYTES

    fun isScnetSource(length: Long): Boolean =
        length == SCNET_PACK_BYTES || length == SCNET_BYTES || length == SCNET_CKPT_BYTES

    fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw CancellationException()
    }

    fun digest(input: InputStream): String {
        val h = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128*1024)
        while (true) {
            checkActive()
            val n = input.read(buf)
            if (n < 0) break
            h.update(buf,0,n)
        }
        return h.digest().joinToString("") { "%02x".format(it) }
    }

    fun scnetValid(f: File): Boolean = f.isFile && f.length() == SCNET_BYTES &&
        f.inputStream().use(::digest) == SCNET_SHA

    fun valid(f: File): Boolean = f.isFile && f.length() == CORE_BYTES &&
        f.inputStream().use(::digest) == CORE_SHA

    fun validAny(f: File): Boolean = when (f.name) {
        "stems-$SCNET_REVISION.ort" -> scnetValid(f)
        else -> valid(f)
    }

    fun copyLimited(source: InputStream, out: OutputStream, max: Long, progress: (Long) -> Unit = {}) {
        val buffer = ByteArray(128*1024)
        var done = 0L
        while (true) {
            checkActive()
            val n = source.read(buffer)
            if (n < 0) break
            done += n
            if (done > max) throw Invalid()
            out.write(buffer,0,n)
            progress(done)
        }
    }

    /** Commit only a complete verified compact model. Keep any installed version on failure. */
    fun install(dir: File, source: File, recipe: () -> InputStream, progress: (Int) -> Unit = {}): File {
        // v1 offline imports are expanded to a bounded, private staging file.
        // The installed v1 ORT already has the same bytes and needs no staging.
        if (source.length() == PREVIOUS_PACK) {
            val staging = staging(dir)
            try {
                GZIPInputStream(source.inputStream().buffered()).use { gzip ->
                    staging.outputStream().use { copyLimited(gzip,it,PREVIOUS_BYTES) }
                }
                if (staging.length()!=PREVIOUS_BYTES) throw Invalid()
                return install(dir,staging,recipe,progress)
            } finally { staging.delete() }
        }
        val dest = file(dir)
        val draft = File(dir, "stems-$REVISION.new")
        try {
            checkActive()
            FileOutputStream(draft).use { output ->
                when (source.length()) {
                    PACK_BYTES -> GZIPInputStream(source.inputStream().buffered()).use {
                        copyLimited(it,output,CORE_BYTES) { n -> progress((n*100/CORE_BYTES).toInt()) }
                    }
                    CORE_BYTES -> source.inputStream().use { copyLimited(it,output,CORE_BYTES) }
                    PREVIOUS_BYTES, ORIGINAL, RANGE -> {
                        val previous = source.length() == PREVIOUS_BYTES
                        val full = source.length() == ORIGINAL
                        val expected = when {
                            previous -> PREVIOUS_SHA
                            full -> ORIGINAL_SHA
                            else -> RANGE_SHA
                        }
                        if (source.inputStream().use(::digest) != expected) throw Invalid()
                        RandomAccessFile(source,"r").use { src ->
                            DataInputStream(GZIPInputStream(recipe()).buffered()).use { plan ->
                                expand(plan,src,if (full) START else 0,previous,output,progress)
                            }
                        }
                    }
                    else -> throw Invalid()
                }
                output.fd.sync()
            }
            checkActive()
            if (!valid(draft)) throw Invalid()
            checkActive()
            Files.move(draft.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            return dest
        } finally {
            draft.delete()
        }
    }

    private fun expand(plan: DataInputStream, src: RandomAccessFile, start: Long, previous: Boolean, out: OutputStream,
                       progress: (Int) -> Unit) {
        if (plan.readInt() != 0x53474d32) throw Invalid()
        var written = 0L
        var last = -1
        val copy = ByteArray(128*1024)
        while (true) {
            checkActive()
            var size = plan.readInt()
            require(size in 0..2_000_000)
            while (size > 0) {
                val count = minOf(size,copy.size)
                plan.readFully(copy,0,count)
                out.write(copy,0,count)
                written += count
                size -= count
            }
            val op = plan.readInt()
            if (op == 0) break
            val position = plan.readInt()
            val bytes = plan.readInt()
            val width = plan.readInt()
            require(bytes in 1..6_000_000 && position in 0..RANGE-bytes)
            val oldPosition = plan.readInt()
            val oldLength = plan.readInt()
            require(oldLength in 1..6_000_000 && oldPosition in 0..PREVIOUS_BYTES-oldLength)
            src.seek(if (previous) oldPosition.toLong() else start+position)
            when (if (previous) 1 else op) {
                1 -> {
                    val length = if (previous) oldLength else bytes
                    var left = length
                    while (left > 0) {
                        val count = minOf(left,copy.size)
                        src.readFully(copy,0,count)
                        out.write(copy,0,count)
                        left -= count
                    }
                    written += length
                }
                2,3 -> {
                    require(width in 1..2048 && bytes % (2*width) == 0)
                    val block = ByteArray(bytes)
                    src.readFully(block)
                    val compressed = quantize(block,width,op == 3)
                    out.write(compressed)
                    written += compressed.size
                }
                else -> throw Invalid()
            }
            require(written <= CORE_BYTES)
            val percent = (written*100/CORE_BYTES).toInt()
            if (percent != last) { progress(percent); last=percent }
        }
        if (written != CORE_BYTES || plan.read() != -1) throw Invalid()
    }

    // Exact float32 conversion, including signed zero and subnormals. A small lookup
    // also lets the JVM regression test rebuild the very same ORT byte for byte.
    private val halves by lazy {
        FloatArray(65536) { bits ->
            val e = (bits ushr 10) and 31
            val v = bits and 1023
            val a = if (e == 0) v/16777216f else Float.fromBits(((112+e) shl 23) or (v shl 13))
            if (bits and 32768 != 0) -a else a
        }
    }

    fun quantize(block: ByteArray, width: Int, scaleOnly: Boolean): ByteArray {
        val h = halves
        val table = FloatArray(width)
        fun read(i: Int) = h[(block[2*i].toInt() and 255) or ((block[2*i+1].toInt() and 255) shl 8)]
        for (row in 0 until block.size/2 step width)
            for (j in 0 until width) table[j] = maxOf(table[j],abs(read(row+j)))
        for (j in table.indices) table[j] = maxOf(table[j]/127f,1e-10f)
        if (scaleOnly) return ByteBuffer.allocate(width*4).order(ByteOrder.LITTLE_ENDIAN).apply {
            asFloatBuffer().put(table)
        }.array()
        val result = ByteArray(block.size/2)
        for (row in result.indices step width)
            for (j in 0 until width)
                result[row+j] = round(read(row+j)/table[j]).toInt().coerceIn(-127,127).toByte()
        return result
    }

    /** Commit a verified SCNet sc1 model from .sgai pack, raw .ort, or public MIT .ckpt + SGM3 recipe. */
    fun installScnet(dir: File, source: File, recipe: () -> InputStream, progress: (Int) -> Unit = {}): File {
        val dest = scnetFile(dir)
        val draft = File(dir, "stems-$SCNET_REVISION.new")
        try {
            checkActive()
            FileOutputStream(draft).use { output ->
                when (source.length()) {
                    SCNET_PACK_BYTES -> GZIPInputStream(source.inputStream().buffered()).use {
                        copyLimited(it, output, SCNET_BYTES) { n -> progress((n * 100 / SCNET_BYTES).toInt()) }
                    }
                    SCNET_BYTES -> source.inputStream().use {
                        copyLimited(it, output, SCNET_BYTES) { n -> progress((n * 100 / SCNET_BYTES).toInt()) }
                    }
                    SCNET_CKPT_BYTES -> {
                        if (source.inputStream().use(::digest) != SCNET_CKPT_SHA) throw Invalid()
                        RandomAccessFile(source, "r").use { src ->
                            DataInputStream(GZIPInputStream(recipe()).buffered()).use { plan ->
                                expandScnet(plan, src, output, progress)
                            }
                        }
                    }
                    else -> throw Invalid()
                }
                output.fd.sync()
            }
            checkActive()
            if (!scnetValid(draft)) throw Invalid()
            checkActive()
            Files.move(draft.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return dest
        } finally {
            draft.delete()
        }
    }

    private fun expandScnet(
        plan: DataInputStream,
        src: RandomAccessFile,
        out: OutputStream,
        progress: (Int) -> Unit,
    ) {
        if (plan.readInt() != 0x53474d33) throw Invalid()
        var written = 0L
        var last = -1
        val copy = ByteArray(128 * 1024)
        while (true) {
            checkActive()
            var lit = plan.readInt()
            require(lit in 0..2_000_000)
            while (lit > 0) {
                val count = minOf(lit, copy.size)
                plan.readFully(copy, 0, count)
                out.write(copy, 0, count)
                written += count
                lit -= count
            }
            val op = plan.readInt()
            if (op == 0) break
            when (op) {
                1 -> {
                    val srcOff = plan.readInt()
                    val length = plan.readInt()
                    require(length in 1..6_000_000 && srcOff >= 0 && srcOff.toLong() + length <= SCNET_CKPT_BYTES)
                    src.seek(srcOff.toLong())
                    var left = length
                    while (left > 0) {
                        val count = minOf(left, copy.size)
                        src.readFully(copy, 0, count)
                        out.write(copy, 0, count)
                        left -= count
                    }
                    written += length
                }
                2 -> {
                    val srcOff = plan.readInt()
                    val rows = plan.readInt()
                    val cols = plan.readInt()
                    require(rows in 1..4096 && cols in 1..4096)
                    val bytes = rows * cols * 4
                    require(srcOff >= 0 && srcOff.toLong() + bytes <= SCNET_CKPT_BYTES)
                    val raw = ByteArray(bytes)
                    src.seek(srcOff.toLong())
                    src.readFully(raw)
                    val trans = ByteArray(bytes)
                    for (r in 0 until rows) {
                        val rowBase = r * cols * 4
                        for (c in 0 until cols) {
                            val s = rowBase + c * 4
                            val d = (c * rows + r) * 4
                            trans[d] = raw[s]
                            trans[d + 1] = raw[s + 1]
                            trans[d + 2] = raw[s + 2]
                            trans[d + 3] = raw[s + 3]
                        }
                    }
                    out.write(trans)
                    written += bytes
                }
                3 -> {
                    val n = plan.readInt()
                    val k = plan.readInt()
                    val flags = plan.readInt()
                    require(n in 1..2048 && k in 1..2048 && flags in 0..1)
                    val lut = ByteArray(n * 4)
                    plan.readFully(lut)
                    val bytes = n * k * 4
                    val mat = ByteArray(bytes)
                    if (flags == 0) {
                        for (r in 0 until n) {
                            val rowBase = r * k * 4
                            for (c in 0 until k) {
                                val s = ((r * c) % n) * 4
                                val d = rowBase + c * 4
                                mat[d] = lut[s]
                                mat[d + 1] = lut[s + 1]
                                mat[d + 2] = lut[s + 2]
                                mat[d + 3] = lut[s + 3]
                            }
                        }
                    } else {
                        val lut2 = ByteArray(n * 4)
                        val inBuf = ByteBuffer.wrap(lut).order(ByteOrder.LITTLE_ENDIAN)
                        val outBuf = ByteBuffer.wrap(lut2).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until n) outBuf.putFloat(inBuf.getFloat(i * 4) * 2.0f)
                        for (r in 0 until k) {
                            val srcLut = if (r == 0 || r == k - 1) lut else lut2
                            val rowBase = r * n * 4
                            for (c in 0 until n) {
                                val s = ((r * c) % n) * 4
                                val d = rowBase + c * 4
                                mat[d] = srcLut[s]
                                mat[d + 1] = srcLut[s + 1]
                                mat[d + 2] = srcLut[s + 2]
                                mat[d + 3] = srcLut[s + 3]
                            }
                        }
                    }
                    out.write(mat)
                    written += bytes
                }
                else -> throw Invalid()
            }
            require(written <= SCNET_BYTES)
            val percent = (written * 100 / SCNET_BYTES).toInt()
            if (percent != last) {
                progress(percent)
                last = percent
            }
        }
        if (written != SCNET_BYTES || plan.read() != -1) throw Invalid()
    }
}
