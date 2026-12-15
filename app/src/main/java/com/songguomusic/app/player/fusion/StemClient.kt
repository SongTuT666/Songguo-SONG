package com.songguomusic.app.player.fusion

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import android.os.Process
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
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

/** One private bound worker, two bounded pipes, no transient PCM files. */
internal object StemClient {
    private val ids = AtomicInteger()
    private const val WARM_KEEP_MS = 90_000L

    // Low-priority idle binding kept briefly after a successful batch so consecutive
    // songs skip cold :stems process startup & 1s ORT session load while LMK can
    // still freely reclaim the idle worker (never uses BIND_IMPORTANT while idle).
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var warmAppContext: Context? = null
    @Volatile private var warmConn: ServiceConnection? = null
    private val warmReleaseRunnable = Runnable { unbindWarmOnMain() }

    private fun unbindWarmOnMain() {
        mainHandler.removeCallbacks(warmReleaseRunnable)
        val conn = warmConn ?: return
        val app = warmAppContext
        warmConn = null
        warmAppContext = null
        if (app != null) runCatching { app.unbindService(conn) }
    }

    private fun holdWarm(context: Context) {
        val app = context.applicationContext
        mainHandler.post {
            mainHandler.removeCallbacks(warmReleaseRunnable)
            if (warmConn == null) {
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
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
    }

    fun releaseWarm() {
        if (warmConn == null) return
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
        if (result == StemStatus.OK) {
            holdWarm(context)
        } else {
            if (result != StemStatus.DISCONNECTED) releaseWarm()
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
        // The optional control sockets of a reliable pipe would report local
        // endpoint closure as completion before the worker finishes its copy.
        val (toWorker, upload) = ParcelFileDescriptor.createPipe()
        try {
            val (download, fromWorker) = ParcelFileDescriptor.createPipe()
            try {
                // UNDISPATCHED enters the finally even if cancelled while binding.
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        request(context, toWorker, fromWorker, count)
                    } finally {
                        toWorker.close()
                        fromWorker.close()
                    }
                }
                try {
                    val output = Array(4) { FloatArray(StemBlocks.COUNT) }
                    val ioScratch = ByteArray(StemBlocks.BLOCK)
                    val pipeStatus = try {
                        DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(download)).use { reader ->
                            DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(upload)).use { writer ->
                                val completed = StemBlocks.transfer(count, overlap,
                                    active = { ensureActive(); current() },
                                    send = { i ->
                                        val pcm = input(i)
                                        ensureActive()
                                        StemBlocks.write(pcm, writer, ioScratch)
                                        writer.flush()
                                        pcm
                                    },
                                    receive = { for (lane in output) StemBlocks.read(reader, lane, ioScratch) },
                                    consume = { i, pcm -> consume(i, pcm, output) })
                                if (!completed) return@coroutineScope StemStatus.VERIFY
                            }
                            if (reader.read() != -1) return@coroutineScope StemStatus.OUTPUT
                        }
                        StemStatus.OK
                    } catch (_: IOException) {
                        // Close our pipe ends so the worker cannot block on a partial transfer,
                        // then wait for its authoritative Binder status reply.
                        ensureActive()
                        if (!current()) return@coroutineScope StemStatus.PIPE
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
    }

    private suspend fun request(context: Context, input: ParcelFileDescriptor, output: ParcelFileDescriptor,
                                count: Int): StemStatus = withContext(Dispatchers.Main.immediate) {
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
        try {
            bound = try {
                context.bindService(
                    Intent(context, StemService::class.java),
                    conn,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                )
            } catch (_: RuntimeException) { false }
            if (bound) done.await() else StemStatus.BIND
        } finally {
            connecting.cancel()
            if (!done.isCompleted) {
                runCatching { remote?.send(Message.obtain(null, 3, 0, id)) }
            }
            done.cancel()
            if (bound) runCatching { context.unbindService(conn) }
        }
    }
}
