package com.songguomusic.app.ai

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** Process lifetime owner, shared by the laboratory and player UIs. No song, account,
 * audio address or media metadata is ever sent by the model download client. */
internal class StemResources private constructor(context: Context) {
    data class State(
        val available: Boolean,
        val ready: Boolean = false,
        val enabled: Boolean = false,
        val busy: Boolean = false,
        val label: String = "",
        val percent: Int = -1,
        val partial: Long = 0L,
        val error: Boolean = false,
        val cancellable: Boolean = false,
        val modelLabel: String = "",
    )
    private val app = context.applicationContext
    private val dir by lazy { app.noBackupFilesDir }
    // Device-local state bound to the local ONNX model file in noBackupFilesDir and CPU ABI;
    // intentionally excluded from portable .songbackup archives.
    private val prefs by lazy { app.getSharedPreferences("song_stems", Context.MODE_PRIVATE) }
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "SongModel").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(State) -> Unit>()
    private val scnetFile by lazy { StemModel.scnetFile(dir) }
    private val scnetPartial by lazy { StemModel.scnetPartial(dir) }
    private val partial by lazy { StemModel.partial(dir) }
    private val legacy by lazy { File(dir, StemModel.OLD_NAME) }
    private val file by lazy { StemModel.file(dir) }
    private val previousModel by lazy { StemModel.previous(dir) }
    private val supported = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" && Process.is64Bit()
    @Volatile var state = State(supported)
        private set
    @Volatile private var cancelled = false
    @Volatile private var connection: HttpsURLConnection? = null
    @Volatile private var worker: Thread? = null

    private fun activeReadyFile(): File? = when {
        scnetFile.isFile && scnetFile.length() == StemModel.SCNET_BYTES -> scnetFile
        file.isFile && file.length() == StemModel.CORE_BYTES -> file
        else -> null
    }

    private fun activeModelLabel(): String = when {
        scnetFile.isFile && scnetFile.length() == StemModel.SCNET_BYTES -> StemModel.scnetInstalledSize
        file.isFile && file.length() == StemModel.CORE_BYTES -> StemModel.legacyInstalledSize
        else -> ""
    }

    private fun matchesVerifiedStamp(candidate: File): Boolean {
        val name = prefs.getString("verified_name", null) ?: return false
        val bytes = prefs.getLong("verified_bytes", -1L)
        val mtime = prefs.getLong("verified_mtime", -1L)
        return name == candidate.name && bytes == candidate.length() && mtime == candidate.lastModified()
    }

    private fun recordVerifiedStamp(candidate: File?) {
        val edit = prefs.edit()
        if (candidate != null && candidate.isFile) {
            edit.putString("verified_name", candidate.name)
                .putLong("verified_bytes", candidate.length())
                .putLong("verified_mtime", candidate.lastModified())
        } else {
            edit.remove("verified_name").remove("verified_bytes").remove("verified_mtime")
        }
        edit.apply()
    }

    init {
        if (supported) {
            // A previous process may have been evicted while copying an import or
            // expanding weights. Keep cold-start disk probing completely off the Main thread.
            executor.execute {
                File(dir,"stems-import.tmp").delete()
                StemModel.staging(dir).delete()
                File(dir,"stems-${StemModel.REVISION}.new").delete()
                File(dir,"stems-${StemModel.SCNET_REVISION}.new").delete()
                val fastReady = activeReadyFile()?.takeIf(::matchesVerifiedStamp)
                if (fastReady != null && !previousModel.isFile && !legacy.isFile) {
                    if (fastReady == scnetFile && file.isFile) file.delete()
                    val enabled = prefs.getBoolean("enabled", false)
                    publish(State(supported, ready = true, enabled = enabled, partial = 0L, modelLabel = activeModelLabel()))
                    return@execute
                }
                val hasModel = scnetFile.exists() || file.exists() || previousModel.isFile || legacy.isFile
                if (hasModel) {
                    begin("正在校验本地模型", prefs.getBoolean("enabled",false), cancellable = false) {
                        val scnetOk = scnetFile.exists() && StemModel.scnetValid(scnetFile)
                        if (scnetOk) {
                            if (file.isFile) file.delete()
                        } else {
                            if (scnetFile.exists()) scnetFile.delete()
                            if (!StemModel.valid(file)) {
                                if (dir.usableSpace < StemModel.CORE_BYTES + 4_194_304) throw Storage()
                                if (previousModel.isFile) convert(previousModel)
                                else if (legacy.isFile) convert(legacy)
                                else throw StemModel.Invalid()
                            }
                        }
                    }
                } else {
                    val partialBytes = scnetPartial.length()
                    synchronized(this) {
                        if (!state.busy && !state.ready && state.partial != partialBytes) {
                            publish(state.copy(partial = partialBytes))
                        }
                    }
                }
            }
        }
    }

    fun watch(callback: (State) -> Unit): () -> Unit {
        listeners.add(callback)
        callback(state)
        return { listeners.remove(callback) }
    }

    @Synchronized private fun publish(s: State) {
        state=s
        main.post { if (state === s) listeners.forEach { it(s) } }
    }

    @Synchronized fun enable(value: Boolean) {
        if (state.busy || (value && !state.ready)) return
        prefs.edit().putBoolean("enabled",value).apply()
        publish(state.copy(enabled=value,label="",error=false))
    }

    fun path(): File? = activeReadyFile().takeIf { state.ready }

    @Synchronized fun stop() {
        if (!state.busy || !state.cancellable) return
        cancelled=true
        worker?.interrupt()
        val current=connection
        if (current!=null) Thread({ runCatching { current.disconnect() } },"StopModel").start()
    }

    private fun checkActive() {
        if (cancelled) throw CancellationException()
        StemModel.checkActive()
    }

    private fun note(message: String, percent: Int = -1) {
        checkActive()
        if (state.percent != percent || state.label != message)
            publish(state.copy(label=message,percent=percent))
    }

    @Synchronized private fun begin(note: String, enableAfter: Boolean, cancellable: Boolean = true, job: () -> Unit) {
        if (!supported || state.busy) return
        cancelled=false
        val previous=state
        publish(state.copy(busy=true,label=note,percent=-1,error=false,cancellable=cancellable))
        executor.execute {
            worker=Thread.currentThread()
            var message=""
            var error=false
            var ok=false
            try {
                checkActive()
                job()
                ok=true
                if (legacy.isFile) legacy.delete()
                if (previousModel.isFile) previousModel.delete()
                partial.delete()
                scnetPartial.delete()
            } catch (e: Exception) {
                error=!cancelled && e !is CancellationException
                message=when {
                    !error -> "已暂停"
                    e is StemModel.Invalid -> "文件校验失败，请重新下载或导入原始资源"
                    e is Storage -> "可用空间不足，请释放空间后重试"
                    e is SecurityException -> "无法读取文件，请重新选择"
                    else -> "资源读取失败，可重试或导入离线包"
                }
            } catch (_: OutOfMemoryError) {
                error=true
                message="可用内存不足，请稍后重试"
            } finally {
                worker=null
                Thread.interrupted()
                val activeFile = activeReadyFile()
                val ready=(ok || previous.ready) && activeFile != null
                val enabled=ready && if (ok) enableAfter else previous.enabled
                if (ok) recordVerifiedStamp(activeFile)
                if (ok || previous.ready) prefs.edit().putBoolean("enabled",enabled).apply()
                publish(State(supported,ready,enabled,label=message,partial=scnetPartial.length(),error=error,
                    modelLabel=if (ready) activeModelLabel() else ""))
            }
        }
    }

    private fun convert(input: File) {
        note("正在校验并准备模型")
        if (StemModel.isScnetSource(input.length())) {
            StemModel.installScnet(dir,input,{app.assets.open("stems/scnet.recipe")}) { note("正在生成本地模型",it) }
            if (file.isFile) file.delete()
        } else {
            StemModel.install(dir,input,{app.assets.open("stems/stem.recipe")}) { note("正在生成本地模型",it) }
        }
    }

    @Synchronized fun delete() {
        if (state.busy) return
        prefs.edit().putBoolean("enabled", false).apply()
        recordVerifiedStamp(null)
        publish(state.copy(busy = true, enabled = false, label = "正在删除本地资源", percent = -1, error = false, cancellable = false))
        executor.execute {
            val failed = listOf(scnetFile,scnetPartial,file,partial,legacy,previousModel,StemModel.staging(dir),
                File(dir,"stems-import.tmp"),File(dir,"stems-${StemModel.REVISION}.new"),File(dir,"stems-${StemModel.SCNET_REVISION}.new"))
                .count { it.exists() && !it.delete() } != 0
            val readyNow = activeReadyFile() != null
            publish(State(supported, ready = readyNow, enabled = false, partial = scnetPartial.length(),
                label = if (failed) "资源删除失败，请重试" else "已删除", error = failed,
                modelLabel = if (readyNow) activeModelLabel() else ""))
        }
    }

    fun importModel(uri: Uri) {
        if (uri.scheme != "content") return
        begin("正在读取离线资源",true) {
            val tmp=File(dir,"stems-import.tmp")
            try {
                if (dir.usableSpace < StemModel.SCNET_PACK_BYTES + StemModel.SCNET_BYTES + 4_194_304) throw Storage()
                var copiedMb = 0L
                app.contentResolver.openInputStream(uri)?.use { source ->
                    tmp.outputStream().use { out -> StemModel.copyLimited(source,out,StemModel.ORIGINAL) { n ->
                        checkActive()
                        if (n/1_048_576 != copiedMb) {
                            copiedMb=n/1_048_576
                            if (dir.usableSpace<StemModel.SCNET_BYTES+4_194_304) throw Storage()
                        }
                    } }
                } ?: throw IOException()
                if (tmp.length() == StemModel.PREVIOUS_PACK &&
                    dir.usableSpace < StemModel.PREVIOUS_BYTES + StemModel.CORE_BYTES + 4_194_304) throw Storage()
                convert(tmp)
            } finally { tmp.delete() }
        }
    }

    private class Storage : IOException()

    fun download() {
        begin("正在连接资源服务器",true) {
            if (scnetPartial.length() > StemModel.SCNET_CKPT_BYTES) scnetPartial.delete()
            if (dir.usableSpace < StemModel.SCNET_CKPT_BYTES - scnetPartial.length() + StemModel.SCNET_BYTES + 8_388_608)
                throw Storage()
            val slug="/Sucial/MSST-WebUI/resolve/main/All_Models/multi_stem_models/scnet_checkpoint_musdb18.ckpt"
            val hosts=if (java.util.Locale.getDefault().country == "CN")
                listOf("hf-mirror.com","huggingface.co") else listOf("huggingface.co","hf-mirror.com")
            var failure: IOException?=null
            for (host in hosts) {
                checkActive()
                try {
                    if (scnetPartial.length() < StemModel.SCNET_CKPT_BYTES) fetchScnet(URL("https://$host$slug"))
                    if (scnetPartial.length() != StemModel.SCNET_CKPT_BYTES) throw IOException()
                    convert(scnetPartial)
                    return@begin
                } catch (e: IOException) {
                    if (e is StemModel.Invalid) scnetPartial.delete()
                    failure=e
                }
            }
            throw failure ?: IOException()
        }
    }

    // Resumable HTTPS download for the pinned MIT SCNet checkpoint (42.4 MB).
    private fun fetchScnet(url: URL) {
        val totalBytes = StemModel.SCNET_CKPT_BYTES
        val previous = scnetPartial.length()
        var next = url
        repeat(6) {
            checkActive()
            if (next.protocol != "https" || next.userInfo != null) throw IOException()
            val c = next.openConnection() as HttpsURLConnection
            connection = c
            try {
                c.connectTimeout = 10_000
                c.readTimeout = 20_000
                c.useCaches = false
                c.instanceFollowRedirects = false
                if (previous > 0L) c.setRequestProperty("Range", "bytes=$previous-${totalBytes - 1}")
                c.setRequestProperty("Accept-Encoding", "identity")
                when (c.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        next = URL(next, c.getHeaderField("Location") ?: throw IOException())
                        return@repeat
                    }
                    206 -> {
                        val expected = "bytes $previous-${totalBytes - 1}/$totalBytes"
                        if (c.getHeaderField("Content-Range") != expected) throw IOException()
                    }
                    200 -> if (c.contentLengthLong != totalBytes) throw IOException()
                    else -> throw IOException()
                }
                c.inputStream.buffered(128 * 1024).use { input ->
                    fun progress(total: Long) {
                        checkActive()
                        note("正在下载 AI 资源", (total * 100 / totalBytes).toInt())
                    }
                    if (c.responseCode == 200 && previous > 0L) {
                        scnetPartial.delete()
                    }
                    val startOffset = if (c.responseCode == 206) previous else 0L
                    java.io.FileOutputStream(scnetPartial, startOffset > 0L).use { out ->
                        StemModel.copyLimited(input, out, totalBytes - startOffset) { progress(startOffset + it) }
                    }
                }
                return
            } finally { connection = null; c.disconnect() }
        }
        throw IOException()
    }

    companion object {
        @Volatile private var instance: StemResources? = null
        fun get(context: Context): StemResources =
            instance ?: synchronized(this) { instance ?: StemResources(context).also { instance=it } }
    }
}
