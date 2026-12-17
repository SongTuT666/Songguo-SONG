package com.songguomusic.app.player.fusion

import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.os.*
import android.os.Process
import android.system.Os
import android.util.Log
import com.songguomusic.app.ai.StemEngine
import com.songguomusic.app.ai.StemModel
import com.songguomusic.app.ai.StemSignal
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Pure helper: scale down stereo PCM > 0.98f peak before JNI inference so float overshoots never hard-clip. */
internal fun stemPreScaleFactor(samples: FloatArray): Float {
    var peak = 0f
    for (v in samples) {
        val a = abs(v)
        if (!a.isFinite()) return 1f
        if (a > peak) peak = a
    }
    return if (peak > 0.98f) 0.98f / peak else 1f
}

private fun readCpuMaxFreqsKHz(cores: Int): IntArray? {
    if (cores <= 0) return null
    val freqs = IntArray(cores)
    var found = 0
    for (i in 0 until cores) {
        val text = runCatching {
            File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim()
        }.getOrNull()
        val khz = text?.toIntOrNull() ?: 0
        if (khz > 0) {
            freqs[i] = khz
            found++
        }
    }
    return if (found >= 4) freqs else null
}

/**
 * Pick intra-op thread count from CPU topology so all-big-core flagships (e.g. 2+6)
 * run 6 threads (keeping 2 cores free for ExoPlayer + UI) while big.LITTLE 4+4 chips
 * stay on their 4 fast cores and avoid slow efficiency-core stragglers.
 */
internal fun stemWorkerThreadCount(
    availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
    maxFreqsKHz: IntArray? = readCpuMaxFreqsKHz(availableProcessors),
): Int {
    if (availableProcessors <= 2) return availableProcessors.coerceAtLeast(1)
    val freqs = maxFreqsKHz?.filter { it > 0 }
    if (freqs != null && freqs.size >= 4) {
        val peak = freqs.max()
        val fastCores = freqs.count { it.toLong() * 100L >= peak.toLong() * 70L }
        if (fastCores >= 6 && availableProcessors >= 8) {
            return minOf(6, availableProcessors - 2)
        }
        if (fastCores in 2..5) {
            return fastCores.coerceIn(2, minOf(4, availableProcessors - 2).coerceAtLeast(2))
        }
    }
    return (availableProcessors / 2).coerceIn(2, 4)
}

private fun Messenger.replyStatus(token: Int, status: StemStatus) {
    // Keep the original success bit and request token for old clients.
    runCatching {
        send(Message.obtain(null, 2, if (status == StemStatus.OK) 1 else 0, token).apply {
            if (status != StemStatus.OK) data = Bundle().apply {
                putInt(StemStatus.FAILURE_KEY, status.code)
            }
        })
    }
}

/** Private, bound worker for :stems. Reuses its loaded session briefly between songs
 * while returning activation workspace pages immediately via madvise(MADV_DONTNEED). */
internal class StemService : Service() {
    // Android may destroy and recreate the bound Service while a native run
    // from the old instance is still unwinding. Never load two models in parallel.
    internal companion object {
        internal const val WARM_IDLE_MS = 360_000L
        private const val VERIFY_PREFS = "song_stem_service_verify"
        private const val VERIFY_STAMP_KEY = "verified_stamp"

        data class WarmStamp(val path: String, val length: Long, val lastModified: Long, val threads: Int)

        val executor = ThreadPoolExecutor(0, 1, 20L, TimeUnit.SECONDS, LinkedBlockingQueue()) { runnable ->
            Thread({
                // Yield CPU quanta to foreground UI/WebGL/AudioTrack without entering SP_BACKGROUND (>=10),
                // so ORT keeps full big-core speed while eliminating foreground immersive jank.
                runCatching { Process.setThreadPriority(5) }
                runnable.run()
            }, "SongStemWorker")
        }
        val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        @Volatile private var verifiedModelStamp: String? = null
        @Volatile private var warmEpoch = 0L

        // Accessed exclusively on SongStemWorker.
        private var warmEngine: StemEngine? = null
        private var warmStamp: WarmStamp? = null

        private val idleReleaseTask = Runnable {
            val expectedEpoch = warmEpoch
            executor.submit {
                if (warmEpoch == expectedEpoch) releaseWarmEngine()
            }
        }

        fun cancelIdleRelease() {
            warmEpoch++
            mainHandler.removeCallbacks(idleReleaseTask)
        }

        fun scheduleIdleRelease() {
            mainHandler.removeCallbacks(idleReleaseTask)
            mainHandler.postDelayed(idleReleaseTask, WARM_IDLE_MS)
        }

        fun releaseWarmEngine() {
            val engine = warmEngine
            warmEngine = null
            warmStamp = null
            runCatching { engine?.close() }
        }

        private fun modelStamp(file: File): String {
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            val inode = runCatching { Os.stat(canonical).st_ino }.getOrDefault(0L)
            val expectedSha = if (file.name == "stems-${StemModel.SCNET_REVISION}.ort") {
                StemModel.SCNET_SHA
            } else {
                StemModel.CORE_SHA
            }
            return "$canonical|${file.length()}|${file.lastModified()}|$inode|$expectedSha"
        }

        fun clearPersistedModelVerification(context: Context) {
            verifiedModelStamp = null
            runCatching {
                context.getSharedPreferences(VERIFY_PREFS, MODE_PRIVATE)
                    .edit().remove(VERIFY_STAMP_KEY).apply()
            }
        }

        fun isModelVerified(context: Context, file: File): Boolean {
            if (!file.isFile || file.length() != StemModel.expectedBytes(file)) return false
            val stamp = modelStamp(file)
            if (verifiedModelStamp == stamp) return true
            val prefs = runCatching { context.getSharedPreferences(VERIFY_PREFS, MODE_PRIVATE) }.getOrNull()
            if (prefs?.getString(VERIFY_STAMP_KEY, null) == stamp) {
                verifiedModelStamp = stamp
                return true
            }
            if (!StemModel.validAny(file)) {
                clearPersistedModelVerification(context)
                return false
            }
            verifiedModelStamp = stamp
            runCatching { prefs?.edit()?.putString(VERIFY_STAMP_KEY, stamp)?.apply() }
            return true
        }
    }

    @Volatile private var generation = 0
    @Volatile private var activeToken = 0

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.sendingUid != Process.myUid()) return@Handler true
        if (message.what == 3) {
            // Explicit per-request cancel from StemClient so warm bindings stay intact.
            if (message.arg2 == activeToken) generation++
            return@Handler true
        }
        if (message.what == 4) {
            // Playback-aware keep-warm ping: extend idle timeout without spinning up a new engine.
            if (warmEngine != null) scheduleIdleRelease()
            return@Handler true
        }
        val client = message.replyTo
        val count = message.arg1
        val token = message.arg2
        val bundle = message.data
        @Suppress("DEPRECATION") val input = bundle.getParcelable<ParcelFileDescriptor>("in")
        @Suppress("DEPRECATION") val output = bundle.getParcelable<ParcelFileDescriptor>("out")
        @Suppress("DEPRECATION") val shm: Parcelable? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            bundle.getParcelable("shm")
        } else null
        if (input == null || output == null || count !in 1..2 * StemWindows.MAX_PER_SIDE || client == null ||
            message.what != 1) {
            client?.replyStatus(token, StemStatus.INVALID)
            input?.close()
            output?.close()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && shm != null) {
                runCatching { Api27StemShm.close(shm) }
            }
            return@Handler true
        }
        // Complete or discard one ordered batch before starting the next. Always close
        // both FDs even if cancellation happened between Binder delivery and dispatch.
        cancelIdleRelease()
        val ticket = ++generation
        activeToken = token
        executor.submit {
            var completed = 0
            var stage = StemStatus.PIPE
            var reused = false
            var threads = 0
            var loadMs = 0L
            var totalAnaMs = 0L
            var totalOrtMs = 0L
            var totalSynMs = 0L
            var modelTag = "none"
            var keepWarm = false
            val useShm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && shm != null
            fun checkResources(loaded: Boolean) {
                check(ticket == generation)
                val minAvail = if (loaded) StemClient.ACTIVE_MIN_AVAIL_BYTES else StemClient.INITIAL_MIN_AVAIL_BYTES
                StemClient.unavailable(this, minAvail)?.let {
                    stage = it
                    error("Unavailable")
                }
            }
            val begin = SystemClock.elapsedRealtime()
            var reader: DataInputStream? = null
            var writer: DataOutputStream? = null
            var shmBuf: ByteBuffer? = null
            var shmFloats: FloatBuffer? = null
            try {
                reader = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(input))
                writer = DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(output))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && shm != null) {
                    val mapped = Api27StemShm.map(shm, StemSharedBuffer.TOTAL_BYTES)
                    shmBuf = mapped
                    shmFloats = mapped.asFloatBuffer()
                }
                checkResources(loaded = warmEngine != null)
                stage = StemStatus.MODEL_MISSING
                val file = StemModel.activeFile(noBackupFilesDir)
                modelTag = if (file.name.contains("-sc")) "sc1" else "h2"
                check(file.isFile)
                stage = StemStatus.MODEL_CHECK
                check(isModelVerified(this, file))
                stage = StemStatus.MODEL_LOAD
                threads = stemWorkerThreadCount()
                val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                val stamp = WarmStamp(canonical, file.length(), file.lastModified(), threads)
                val model = if (warmEngine != null && warmStamp == stamp) {
                    reused = true
                    checkNotNull(warmEngine)
                } else {
                    releaseWarmEngine()
                    try {
                        StemEngine(file.absolutePath, threads).also {
                            warmEngine = it
                            warmStamp = stamp
                            loadMs = StemEngine.loadMs
                        }
                    } catch (e: Exception) {
                        clearPersistedModelVerification(this)
                        throw e
                    }
                }
                val samples = FloatArray(StemBlocks.COUNT)
                val stems = Array(4) { FloatArray(StemBlocks.COUNT) }
                val ioScratch = if (shmFloats == null) ByteArray(StemBlocks.BLOCK) else ByteArray(0)
                repeat(count) {
                    checkResources(loaded = true)
                    stage = StemStatus.INPUT
                    if (shmFloats != null) {
                        val slot = reader.read()
                        check(slot in 0 until StemSharedBuffer.INPUT_SLOTS)
                        StemSharedBuffer.readInput(shmFloats, slot, samples)
                    } else {
                        StemBlocks.read(reader, samples, ioScratch)
                    }
                    check(ticket == generation)
                    stage = StemStatus.RUN
                    val preScale = stemPreScaleFactor(samples)
                    if (preScale < 1f) {
                        for (i in samples.indices) samples[i] *= preScale
                    }
                    model.runInto(samples, stems)
                    totalAnaMs += StemEngine.analyzeMs
                    totalOrtMs += StemEngine.ortMs
                    totalSynMs += StemEngine.synthMs
                    if (preScale < 1f) {
                        val inv = 1f / preScale
                        for (i in samples.indices) samples[i] *= inv
                        for (stem in stems) {
                            for (i in stem.indices) stem[i] *= inv
                        }
                    }
                    check(ticket == generation)
                    stage = StemStatus.VERIFY
                    val metrics = StemSignal.levels(samples, stems)
                    check(metrics.residualDb.isFinite() && metrics.residualDb < -9.0)
                    stage = StemStatus.OUTPUT
                    if (shmFloats != null) {
                        StemSharedBuffer.writeOutputs(shmFloats, stems)
                        writer.write(1)
                    } else {
                        stems.forEach { StemBlocks.write(it, writer, ioScratch) }
                    }
                    writer.flush()
                    completed++
                }
                stage = StemStatus.PIPE
                check(reader.read() == -1)
                stage = StemStatus.OK
                keepWarm = true
            } catch (_: Exception) {
                // Only the failing operation may cross the process boundary.
                if (ticket != generation) {
                    stage = StemStatus.DISCONNECTED
                    // A user track-skip cancellation does not taint a healthy warm session.
                    keepWarm = warmEngine != null
                }
            } catch (_: LinkageError) {
                stage = StemStatus.NATIVE
                keepWarm = false
            } catch (_: OutOfMemoryError) {
                stage = StemStatus.MEMORY
                keepWarm = false
            } finally {
                // Deliver authoritative Binder status BEFORE closing the pipes so EOF
                // does not race ahead and collapse real failures into StemStatus.PIPE.
                client.replyStatus(token, stage)
                runCatching { reader?.close() }
                runCatching { writer?.close() }
                runCatching { input.close() }
                runCatching { output.close() }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    runCatching { shmBuf?.let { Api27StemShm.unmap(it) } }
                    runCatching { shm?.let { Api27StemShm.close(it) } }
                }
                if (keepWarm && warmEngine != null) {
                    // Return the ~255 MiB transient activation pool immediately via madvise(MADV_DONTNEED).
                    runCatching { warmEngine?.trimMemory() }
                    scheduleIdleRelease()
                } else {
                    releaseWarmEngine()
                }
                Log.i(
                    "SongStems",
                    "model=$modelTag ipc=${if (useShm) "shm" else "pipe"} segments=$count completed=$completed stage=$stage success=${stage == StemStatus.OK} " +
                        "warm=$reused threads=$threads loadMs=$loadMs anaMs=$totalAnaMs ortMs=$totalOrtMs " +
                        "synMs=$totalSynMs ms=${SystemClock.elapsedRealtime() - begin}",
                )
            }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onUnbind(intent: Intent): Boolean {
        generation++
        cancelIdleRelease()
        executor.submit { releaseWarmEngine() }
        return false
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            cancelIdleRelease()
            executor.submit { releaseWarmEngine() }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        cancelIdleRelease()
        executor.submit { releaseWarmEngine() }
    }

    override fun onDestroy() {
        generation++
        cancelIdleRelease()
        executor.submit { releaseWarmEngine() }
        super.onDestroy()
    }
}
