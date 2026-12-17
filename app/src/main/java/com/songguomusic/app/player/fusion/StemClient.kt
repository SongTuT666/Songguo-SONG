package com.songguomusic.app.player.fusion

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import android.os.Process
import androidx.annotation.RequiresApi
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicInteger

/** Local protocol, independent of exception messages and remote filenames. */
internal enum class StemStatus(val code: Int, val reason: String) {
    OK(0, ""),
    INVALID(1, "分轨请求无效"),
    BIND(2, "分轨服务绑定失败"),
    BIND_TIMEOUT(3, "分轨服务启动超时"),
    DISCONNECTED(4, "分轨服务已断开"),
    RESOURCE(5, "无法检查分轨资源"),
    LOW_RAM(6, "当前设备内存规格受限"),
    MEMORY(7, "分轨可用内存不足"),
    THERMAL(8, "设备温度过高"),
    MODEL_MISSING(9, "分轨模型文件缺失"),
    MODEL_CHECK(10, "分轨模型校验失败"),
    MODEL_LOAD(11, "分轨模型加载失败"),
    NATIVE(12, "分轨库加载失败"),
    INPUT(13, "分轨输入读取失败"),
    RUN(14, "分轨推理失败"),
    VERIFY(15, "分轨结果校验失败"),
    OUTPUT(16, "分轨输出传输失败"),
    PIPE(17, "分轨数据传输中断"),
    NO_REPLY(18, "分轨服务未回执"),
    UNKNOWN(19, "分轨服务执行失败");

    companion object {
        const val FAILURE_KEY = "failureStage"
        fun failure(code: Int) = entries.firstOrNull { it != OK && it.code == code } ?: UNKNOWN
    }
}

/** Isolated API 27+ SharedMemory helpers so API 26 ART never resolves android.os.SharedMemory. */
@RequiresApi(Build.VERSION_CODES.O_MR1)
internal object Api27StemShm {
    fun create(name: String, bytes: Int): Parcelable = SharedMemory.create(name, bytes)

    fun map(shm: Parcelable, minBytes: Int): ByteBuffer {
        val mem = shm as SharedMemory
        check(mem.size >= minBytes)
        return mem.mapReadWrite().order(ByteOrder.nativeOrder())
    }

    fun unmap(buf: ByteBuffer) {
        SharedMemory.unmap(buf)
    }

    fun close(shm: Parcelable) {
        (shm as SharedMemory).close()
    }
}

/** Pure SharedMemory float layout (2 ping-pong input slots + 4 output stem lanes). */
internal object StemSharedBuffer {
    const val INPUT_SLOTS = 2
    const val OUTPUT_SLOTS = 4
    const val TOTAL_SLOTS = INPUT_SLOTS + OUTPUT_SLOTS
    const val TOTAL_BYTES = TOTAL_SLOTS * StemBlocks.BYTES

    fun writeInput(buf: FloatBuffer, slot: Int, pcm: FloatArray) {
        require(slot in 0 until INPUT_SLOTS && pcm.size == StemBlocks.COUNT && pcm.all { it.isFinite() })
        buf.limit(buf.capacity())
        buf.position(slot * StemBlocks.COUNT)
        buf.put(pcm)
    }

    fun readInput(buf: FloatBuffer, slot: Int, dst: FloatArray) {
        require(slot in 0 until INPUT_SLOTS && dst.size == StemBlocks.COUNT)
        buf.limit(buf.capacity())
        buf.position(slot * StemBlocks.COUNT)
        buf.get(dst)
        require(dst.all { it.isFinite() })
    }

    fun writeOutputs(buf: FloatBuffer, stems: Array<FloatArray>) {
        require(stems.size == OUTPUT_SLOTS)
        buf.limit(buf.capacity())
        for (lane in 0 until OUTPUT_SLOTS) {
            val data = stems[lane]
            require(data.size == StemBlocks.COUNT)
            buf.position((INPUT_SLOTS + lane) * StemBlocks.COUNT)
            buf.put(data)
        }
    }

    fun readOutputs(buf: FloatBuffer, dst: Array<FloatArray>) {
        require(dst.size == OUTPUT_SLOTS)
        buf.limit(buf.capacity())
        for (lane in 0 until OUTPUT_SLOTS) {
            val target = dst[lane]
            require(target.size == StemBlocks.COUNT)
            buf.position((INPUT_SLOTS + lane) * StemBlocks.COUNT)
            buf.get(target)
        }
    }
}

/** One private bound worker, SharedMemory zero-copy (API 27+) with pipe fallback (API 26), no transient PCM files. */
internal object StemClient {
    private val ids = AtomicInteger()
    internal const val WARM_KEEP_MS = 360_000L

    // Low-priority idle binding kept across normal songs so consecutive tracks
    // skip cold :stems process startup & 1s ORT session load while LMK can
    // still freely reclaim the idle worker (never uses BIND_IMPORTANT while idle).
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var warmAppContext: Context? = null
    @Volatile private var warmConn: ServiceConnection? = null
    @Volatile private var warmMessenger: Messenger? = null
    private val warmReleaseRunnable = Runnable { unbindWarmOnMain() }

    private fun unbindWarmOnMain() {
        mainHandler.removeCallbacks(warmReleaseRunnable)
        val conn = warmConn ?: return
        val app = warmAppContext
        warmConn = null
        warmMessenger = null
        warmAppContext = null
        if (app != null) runCatching { app.unbindService(conn) }
    }

    private fun holdWarmOnMain(context: Context) {
        val app = context.applicationContext
        mainHandler.removeCallbacks(warmReleaseRunnable)
        if (warmConn == null) {
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (warmConn === this) warmMessenger = Messenger(service)
                }
                override fun onServiceDisconnected(name: ComponentName) {
                    if (warmConn === this) unbindWarmOnMain()
                }
                override fun onBindingDied(name: ComponentName) {
                    if (warmConn === this) unbindWarmOnMain()
                }
                override fun onNullBinding(name: ComponentName) {
                    if (warmConn === this) unbindWarmOnMain()
                }
            }
            val bound = try {
                app.bindService(Intent(app, StemService::class.java), conn, Context.BIND_AUTO_CREATE)
            } catch (_: RuntimeException) {
                false
            }
            if (bound) {
                warmConn = conn
                warmAppContext = app
            } else {
                runCatching { app.unbindService(conn) }
            }
        }
        if (warmConn != null) mainHandler.postDelayed(warmReleaseRunnable, WARM_KEEP_MS)
    }

    private val warmEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastWarmTouchMs = java.util.concurrent.atomic.AtomicLong(0L)

    /** Extend an already-warm worker's idle lifetime during active playback without cold-starting :stems. */
    fun touchWarm() {
        if (warmConn == null) return
        val now = SystemClock.elapsedRealtime()
        val prev = lastWarmTouchMs.get()
        if (now - prev < 60_000L || !lastWarmTouchMs.compareAndSet(prev, now)) return
        mainHandler.post {
            if (warmConn == null) return@post
            mainHandler.removeCallbacks(warmReleaseRunnable)
            mainHandler.postDelayed(warmReleaseRunnable, WARM_KEEP_MS)
            runCatching { warmMessenger?.send(Message.obtain(null, 4)) }
        }
    }

    fun releaseWarm() {
        warmEpoch.incrementAndGet()
        lastWarmTouchMs.set(0L)
        mainHandler.post { unbindWarmOnMain() }
    }

    fun allowed(context: Context): Boolean = unavailable(context) == null

    fun unavailableReason(context: Context): String? = unavailable(context)?.reason

    fun unavailable(context: Context, minAvailBytes: Long = INITIAL_MIN_AVAIL_BYTES): StemStatus? {
        try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return StemStatus.RESOURCE
            if (manager.isLowRamDevice) return StemStatus.LOW_RAM
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            if (info.lowMemory || info.availMem - info.threshold < minAvailBytes) return StemStatus.MEMORY
            if (Build.VERSION.SDK_INT >= 29 &&
                (context.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_SEVERE)
                return StemStatus.THERMAL
            return null
        } catch (_: SecurityException) {
            return StemStatus.RESOURCE
        }
    }

    internal const val INITIAL_MIN_AVAIL_BYTES = 1_280L * 1024 * 1024
    // Once :stems has already loaded its own ~400 MiB model workspace, allow
    // remaining blocks in the same batch to finish unless headroom drops low.
    internal const val ACTIVE_MIN_AVAIL_BYTES = 768L * 1024 * 1024

    /** Only one native run and one returned set of lanes at once. Supply
     * the next input after the previous result has left the pipe. */
    suspend fun split(
        context: Context, count: Int,
        input: suspend (Int) -> FloatArray,
        overlap: Boolean = true, current: () -> Boolean = { true },
        onStatus: (StemStatus) -> Unit = {},
        failed: (String) -> Unit = {},
        consume: (Int, FloatArray, Array<FloatArray>) -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        require(count in 1..2 * StemWindows.MAX_PER_SIDE)
        if (!current()) return@withContext false
        val result = try {
            val precheck = unavailable(context, if (warmConn != null) ACTIVE_MIN_AVAIL_BYTES else INITIAL_MIN_AVAIL_BYTES)
            precheck ?: exchange(context, count, input, overlap, current, consume)
        } catch (_: IOException) {
            StemStatus.PIPE
        } catch (_: OutOfMemoryError) {
            StemStatus.MEMORY
        }
        ensureActive()
        if (result != StemStatus.OK) {
            if (current() && result != StemStatus.DISCONNECTED) releaseWarm()
            if (current()) {
                onStatus(result)
                failed(result.reason)
            }
        }
        result == StemStatus.OK
    }

    private suspend fun exchange(
        context: Context, count: Int, input: suspend (Int) -> FloatArray, overlap: Boolean,
        current: () -> Boolean, consume: (Int, FloatArray, Array<FloatArray>) -> Boolean,
    ): StemStatus = coroutineScope {
        // Binder owns the result and the declared number of bytes is exact.
        // On API 27+ SharedMemory transfers float arrays across processes with zero
        // pipe copies while the two tiny pipes act as a lock-step synchronization doorbell.
        val rawShm: Parcelable? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching { Api27StemShm.create("song-stems", StemSharedBuffer.TOTAL_BYTES) }.getOrNull()
        } else null
        var shmBuf: ByteBuffer? = null
        val shmFloats: FloatBuffer? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && rawShm != null) {
            runCatching {
                Api27StemShm.map(rawShm, StemSharedBuffer.TOTAL_BYTES).also { shmBuf = it }.asFloatBuffer()
            }.getOrNull()
        } else null
        val activeShm = if (shmFloats != null) rawShm else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && rawShm != null) {
                runCatching { Api27StemShm.close(rawShm) }
            }
            null
        }
        try {
            val (toWorker, upload) = ParcelFileDescriptor.createPipe()
            try {
                val (download, fromWorker) = ParcelFileDescriptor.createPipe()
                try {
                    // UNDISPATCHED enters the finally even if cancelled while binding.
                    val reply = async(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            request(context, toWorker, fromWorker, count, activeShm)
                        } finally {
                            toWorker.close()
                            fromWorker.close()
                        }
                    }
                    try {
                        val output = Array(4) { FloatArray(StemBlocks.COUNT) }
                        val ioScratch = if (shmFloats == null) ByteArray(StemBlocks.BLOCK) else ByteArray(0)
                        val pipeStatus = try {
                            DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(download)).use { reader ->
                                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(upload)).use { writer ->
                                    val completed = StemBlocks.transfer(count, overlap,
                                        active = { ensureActive(); current() },
                                        send = { i ->
                                            val pcm = input(i)
                                            ensureActive()
                                            if (shmFloats != null) {
                                                val slot = i % StemSharedBuffer.INPUT_SLOTS
                                                StemSharedBuffer.writeInput(shmFloats, slot, pcm)
                                                writer.write(slot)
                                            } else {
                                                StemBlocks.write(pcm, writer, ioScratch)
                                            }
                                            writer.flush()
                                            pcm
                                        },
                                        receive = {
                                            if (shmFloats != null) {
                                                val ack = reader.read()
                                                if (ack != 1) throw IOException("分轨共享内存回执异常")
                                                StemSharedBuffer.readOutputs(shmFloats, output)
                                            } else {
                                                for (lane in output) StemBlocks.read(reader, lane, ioScratch)
                                            }
                                        },
                                        consume = { i, pcm -> consume(i, pcm, output) })
                                    if (!completed) return@coroutineScope if (!current()) StemStatus.DISCONNECTED else StemStatus.VERIFY
                                }
                                if (reader.read() != -1) return@coroutineScope StemStatus.OUTPUT
                            }
                            StemStatus.OK
                        } catch (_: IOException) {
                            // Close our pipe ends so the worker cannot block on a partial transfer,
                            // then wait for its authoritative Binder status reply.
                            ensureActive()
                            if (!current()) return@coroutineScope StemStatus.DISCONNECTED
                            StemStatus.PIPE
                        }
                        val status = withTimeoutOrNull(1_500L) {
                            reply.await()
                        }
                        when (status) {
                            null -> if (pipeStatus == StemStatus.OK) StemStatus.NO_REPLY else pipeStatus
                            StemStatus.OK -> pipeStatus
                            else -> status
                        }
                    } finally {
                        reply.cancel()
                    }
                } finally {
                    download.close()
                    fromWorker.close()
                }
            } finally {
                upload.close()
                toWorker.close()
            }
        } finally {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                runCatching { shmBuf?.let { Api27StemShm.unmap(it) } }
                runCatching { activeShm?.let { Api27StemShm.close(it) } }
            }
        }
    }

    private suspend fun request(
        context: Context,
        input: ParcelFileDescriptor,
        output: ParcelFileDescriptor,
        count: Int,
        shm: Parcelable? = null,
    ): StemStatus = withContext(Dispatchers.Main.immediate) {
        val id = ids.incrementAndGet()
        val done = CompletableDeferred<StemStatus>()
        var remote: Messenger? = null
        val reply = Messenger(Handler(Looper.getMainLooper()) {
            if (it.what == 2 && it.arg2 == id && it.sendingUid == Process.myUid()) {
                done.complete(if (it.arg1 == 1) StemStatus.OK else
                    StemStatus.failure(it.peekData()?.getInt(StemStatus.FAILURE_KEY, -1) ?: -1))
            }
            true
        })
        // A successful bindService call need not yield a connected worker.
        // Bound only the connection, never a healthy native inference.
        val connecting = launch {
            delay(10_000L)
            done.complete(StemStatus.BIND_TIMEOUT)
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (done.isCompleted) return
                connecting.cancel()
                try {
                    val messenger = Messenger(service)
                    remote = messenger
                    messenger.send(Message.obtain(null, 1, count, id).apply {
                        replyTo = reply
                        data = Bundle().apply {
                            putParcelable("in", input)
                            putParcelable("out", output)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && shm != null) {
                                putParcelable("shm", shm)
                            }
                        }
                    })
                    // Binder duplicated these ends. Local copies would suppress EOF
                    // on a worker error or a process death.
                    input.close()
                    output.close()
                } catch (_: Exception) { done.complete(StemStatus.BIND) }
            }
            override fun onServiceDisconnected(name: ComponentName) { done.complete(StemStatus.DISCONNECTED) }
            override fun onBindingDied(name: ComponentName) { done.complete(StemStatus.DISCONNECTED) }
            override fun onNullBinding(name: ComponentName) { done.complete(StemStatus.BIND) }
        }
        var bound = false
        var status = StemStatus.BIND
        val epochAtStart = warmEpoch.get()
        try {
            bound = try {
                context.bindService(
                    Intent(context, StemService::class.java),
                    conn,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                )
            } catch (_: RuntimeException) { false }
            status = if (bound) done.await() else StemStatus.BIND
            status
        } finally {
            connecting.cancel()
            if (!done.isCompleted) {
                runCatching { remote?.send(Message.obtain(null, 3, 0, id)) }
            }
            done.cancel()
            // Establish/refresh the warm binding synchronously on Main BEFORE unbinding the
            // per-request connection so StemService's binding refcount never drops 1 -> 0.
            if (bound && status == StemStatus.OK && warmEpoch.get() == epochAtStart) {
                holdWarmOnMain(context)
            }
            if (bound) runCatching { context.unbindService(conn) }
        }
    }
}
