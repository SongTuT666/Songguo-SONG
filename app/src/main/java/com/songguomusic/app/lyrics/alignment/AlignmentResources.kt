package com.songguomusic.app.lyrics.alignment

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import dalvik.system.BaseDexClassLoader
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Manages the optional on-device Mandarin singing CTC alignment bundle (`SONG-mandarin-ctc04-v1.sgal`,
 * 2.1 MB, SHA-256 pinned in [AlignmentArchive]). Supports both one-tap HTTPS download with mirror
 * failover + progress reporting and offline `.sgal` import, while keeping APK size zero-weight.
 */
internal class AlignmentResources private constructor(private val app: Context) {
    enum class State { UNSUPPORTED, CHECKING, ABSENT, FAILED, READY, ACTIVE, COPYING }
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val capable = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS
    private val status = MutableStateFlow(if (capable) State.CHECKING else State.UNSUPPORTED)
    val state = status.asStateFlow()
    private val progress = MutableStateFlow(-1)
    /** Real-time download percentage (0..100), or -1 when idle/verifying. */
    val downloadProgress = progress.asStateFlow()
    private val lastError = MutableStateFlow<String?>(null)
    val errorDetail = lastError.asStateFlow()
    private val activeCall = AtomicReference<Call?>(null)
    private val cancelRequested = AtomicBoolean(false)
    // A quick off/on may be conflated by Compose. Old sessions must still lose their grant.
    private val activation = MutableStateFlow(Any())
    val generation = activation.asStateFlow()
    fun isActive(token: Any) = status.value == State.ACTIVE && token === activation.value
    private val directory by lazy { File(app.noBackupFilesDir, "lyric-alignment") }
    private val archive get() = File(directory, AlignmentArchive.NAME)
    private val enabled get() = File(directory, AlignmentArchive.HASH + ".enabled")
    val downloadable: Boolean = true
    val modelSizeLabel: String = "2.1 MB"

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
        lastError.value = null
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
            } catch (_: Exception) {
                lastError.value = "模型校验失败，请重新下载或导入"
                State.FAILED
            }
        }
    }

    fun remove() {
        val prior = state.value
        if (prior !in listOf(State.ACTIVE, State.READY, State.FAILED) ||
            !status.compareAndSet(prior, State.CHECKING)
        ) return
        lastError.value = null
        activation.value = Any()
        worker.launch {
            status.value = try {
                check(!enabled.exists() || enabled.delete())
                check(!archive.exists() || archive.delete())
                State.ABSENT
            } catch (_: Exception) {
                lastError.value = "移除失败，请重试"
                State.FAILED
            }
        }
    }

    fun importDocument(uri: Uri, autoEnable: Boolean = false) {
        if (uri.scheme != "content") return
        install(autoEnable = autoEnable, defaultError = "模型校验失败，请选择完整的 .sgal 文件") {
            requireNotNull(app.contentResolver.openInputStream(uri)).use { AlignmentArchive.install(it, directory) }
        }
    }

    fun cancelDownload() {
        cancelRequested.set(true)
        activeCall.getAndSet(null)?.cancel()
    }

    /**
     * Anonymous HTTPS download with CN mirror failover and strict exact-byte + SHA-256 pinning
     * against [AlignmentArchive.HASH]. Never sends user credentials or cookies.
     */
    fun download(autoEnable: Boolean = false) {
        install(autoEnable = autoEnable, defaultError = "下载失败，请检查网络或本地导入 .sgal") {
            val urls = buildMirrorUrls()
            val client = OkHttpClient.Builder()
                .cache(null)
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
            var lastFailure: Exception? = null
            try {
                for (entryUrl in urls) {
                    if (cancelRequested.get()) throw DownloadCancelledException()
                    try {
                        downloadSingle(client, entryUrl)
                        return@install
                    } catch (cancelled: DownloadCancelledException) {
                        throw cancelled
                    } catch (e: Exception) {
                        if (cancelRequested.get()) throw DownloadCancelledException()
                        lastFailure = e
                    }
                }
                if (cancelRequested.get()) throw DownloadCancelledException()
                throw lastFailure ?: IOException("download failed")
            } finally {
                activeCall.set(null)
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    private fun downloadSingle(client: OkHttpClient, initialUrl: HttpUrl) {
        var current = initialUrl
        repeat(6) {
            if (cancelRequested.get()) throw DownloadCancelledException()
            require(current.isHttps && current.username.isEmpty() && current.password.isEmpty())
            val req = Request.Builder()
                .url(current)
                .header("Accept-Encoding", "identity")
                .get()
                .build()
            val call = client.newCall(req)
            activeCall.set(call)
            call.execute().use { response ->
                when (response.code) {
                    301, 302, 303, 307, 308 -> {
                        val loc = response.header("Location") ?: throw IOException("missing redirect")
                        current = current.resolve(loc) ?: throw IOException("invalid redirect")
                    }
                    200 -> {
                        val body = response.body
                        val contentLen = body.contentLength()
                        if (contentLen > 0L && contentLen != AlignmentArchive.BYTES.toLong()) {
                            throw IOException("unexpected size $contentLen")
                        }
                        progress.value = 0
                        val tracked = ProgressStream(body.byteStream(), AlignmentArchive.BYTES.toLong()) { pct ->
                            if (cancelRequested.get()) throw DownloadCancelledException()
                            progress.value = pct
                        }
                        tracked.use { AlignmentArchive.install(it, directory) }
                        progress.value = 100
                        return
                    }
                    else -> throw IOException("HTTP ${response.code}")
                }
            }
        }
        throw IOException("too many redirects")
    }

    private fun install(autoEnable: Boolean, defaultError: String, copy: () -> Unit) {
        val prior = state.value
        if (prior !in listOf(State.ABSENT, State.FAILED) || !status.compareAndSet(prior, State.COPYING)) return
        cancelRequested.set(false)
        lastError.value = null
        progress.value = -1
        worker.launch {
            status.value = try {
                check(directory.isDirectory || directory.mkdirs())
                check(!enabled.exists() || enabled.delete())
                copy()
                if (autoEnable) {
                    check(enabled.isFile || enabled.createNewFile())
                    activation.value = Any()
                    State.ACTIVE
                } else {
                    State.READY
                }
            } catch (_: DownloadCancelledException) {
                lastError.value = null
                if (archive.isFile) {
                    if (runCatching { verify() }.isSuccess) State.READY else State.FAILED
                } else {
                    State.ABSENT
                }
            } catch (_: Exception) {
                lastError.value = defaultError
                State.FAILED
            } finally {
                progress.value = -1
                activeCall.set(null)
            }
        }
    }

    private class DownloadCancelledException : IOException()

    private class ProgressStream(
        input: InputStream,
        private val totalBytes: Long,
        private val onPercent: (Int) -> Unit,
    ) : FilterInputStream(input) {
        private var readSoFar = 0L
        private var lastPct = -1

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) advance(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) advance(count)
            return count
        }

        private fun advance(bytes: Int) {
            readSoFar += bytes
            val pct = ((readSoFar * 100L) / totalBytes).toInt().coerceIn(0, 99)
            if (pct != lastPct) {
                lastPct = pct
                onPercent(pct)
            }
        }
    }

    companion object {
        private const val DIRECT_RELEASE_URL =
            "https://github.com/SongTuT666/Songguo-SONG/releases/download/lyric-models-v1/${AlignmentArchive.NAME}"

        internal fun buildMirrorUrls(country: String = Locale.getDefault().country): List<HttpUrl> {
            val raw = if (country.equals("CN", ignoreCase = true)) {
                listOf(
                    "https://ghfast.top/$DIRECT_RELEASE_URL",
                    "https://gh-proxy.com/$DIRECT_RELEASE_URL",
                    DIRECT_RELEASE_URL,
                )
            } else {
                listOf(
                    DIRECT_RELEASE_URL,
                    "https://ghfast.top/$DIRECT_RELEASE_URL",
                )
            }
            return raw.mapNotNull { it.toHttpUrlOrNull() }
        }

        @Volatile private var instance: AlignmentResources? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: AlignmentResources(context.applicationContext).also { instance = it }
        }
    }
}
