package com.songguomusic.app.lyrics.alignment

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import dalvik.system.BaseDexClassLoader
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** The review build has no published download endpoint. Import and enabling are separate actions. */
internal class AlignmentResources private constructor(private val app: Context) {
    enum class State { UNSUPPORTED, CHECKING, ABSENT, FAILED, READY, ACTIVE, COPYING }
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val capable = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS
    private val status = MutableStateFlow(if (capable) State.CHECKING else State.UNSUPPORTED)
    val state = status.asStateFlow()
    // A quick off/on may be conflated by Compose. Old sessions must still lose their grant.
    private val activation = MutableStateFlow(Any())
    val generation = activation.asStateFlow()
    fun isActive(token: Any) = status.value == State.ACTIVE && token === activation.value
    private val directory by lazy { File(app.noBackupFilesDir, "lyric-alignment") }
    private val archive get() = File(directory, AlignmentArchive.NAME)
    private val enabled get() = File(directory, AlignmentArchive.HASH + ".enabled")
    private val source: HttpUrl? = null  // Set only alongside a separately approved, digest-pinned release.
    val downloadable: Boolean get() = source != null

    init {
        if (capable) worker.launch {
            // The system's preferred ABI is not necessarily the installed package ABI.
            // Check the running class loader on IO, without loading the ONNX runtime.
            val loader = app.classLoader as? BaseDexClassLoader
            if (loader == null || listOf("songalign", "songvocal", "onnxruntime").any {
                    runCatching { loader.findLibrary(it) }.getOrNull() == null
                }) {
                status.value = State.UNSUPPORTED
                return@launch
            }
            status.value = try {
                if (directory.isDirectory) directory.listFiles()?.forEach { file ->
                    if (file.name.startsWith("alignment-") && file.name.endsWith(".part")) file.delete()
                }
                if (!archive.isFile) State.ABSENT else {
                    verify()
                    if (enabled.isFile) State.ACTIVE else State.READY
                }
            } catch (_: Exception) { State.FAILED }
        }
    }

    private fun verify() = archive.inputStream().buffered().use(AlignmentArchive::read)

    /** IO worker only. Re-check the complete bundle before handing bytes to native code. */
    fun readActive(): AlignmentArchive? {
        if (status.value != State.ACTIVE) return null
        val value = try { verify() } catch (_: Exception) {
            status.compareAndSet(State.ACTIVE, State.FAILED)
            return null
        }
        return value.takeIf { status.value == State.ACTIVE }
    }

    fun enable(value: Boolean) {
        val from = if (value) State.READY else State.ACTIVE
        if (!status.compareAndSet(from, State.CHECKING)) return
        activation.value = Any()
        worker.launch {
            status.value = try {
                if (value) {
                    verify()
                    check(enabled.isFile || enabled.createNewFile())
                    State.ACTIVE
                } else {
                    check(!enabled.exists() || enabled.delete())
                    State.READY
                }
            } catch (_: Exception) { State.FAILED }
        }
    }

    fun remove() {
        val prior = state.value
        if (prior !in listOf(State.READY, State.FAILED) || !status.compareAndSet(prior, State.CHECKING)) return
        worker.launch {
            status.value = try {
                check(!enabled.exists() || enabled.delete())
                check(!archive.exists() || archive.delete())
                State.ABSENT
            } catch (_: Exception) { State.FAILED }
        }
    }

    fun importDocument(uri: Uri) {
        if (uri.scheme != "content") return
        install {
            requireNotNull(app.contentResolver.openInputStream(uri)).use { AlignmentArchive.install(it, directory) }
        }
    }

    /** One anonymous GET, only after an explicit action. Never accepts a URL from a song or plugin. */
    fun download() {
        val url = source ?: return
        install {
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null)
            val client = OkHttpClient.Builder().cache(null).cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(45, TimeUnit.SECONDS).build()
            try {
                client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                    check(response.code == 200)
                    val body = requireNotNull(response.body)
                    require(body.contentLength() == AlignmentArchive.BYTES.toLong())
                    body.byteStream().use { AlignmentArchive.install(it, directory) }
                }
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    private fun install(copy: () -> Unit) {
        val prior = state.value
        if (prior !in listOf(State.ABSENT, State.FAILED) || !status.compareAndSet(prior, State.COPYING)) return
        worker.launch {
            status.value = try {
                check(directory.isDirectory || directory.mkdirs())
                check(!enabled.exists() || enabled.delete())
                copy()
                State.READY
            } catch (_: Exception) { State.FAILED }
        }
    }

    companion object {
        @Volatile private var instance: AlignmentResources? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: AlignmentResources(context.applicationContext).also { instance = it }
        }
    }
}
