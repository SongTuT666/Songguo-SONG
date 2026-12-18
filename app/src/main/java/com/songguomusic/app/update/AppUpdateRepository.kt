package com.songguomusic.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.network.SongHttpClients
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Request

sealed interface UpdateCheckResult {
    data object Throttled : UpdateCheckResult
    data object NotPublished : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data class Available(val release: UpdateManifest, val installBlockReason: String?) : UpdateCheckResult
}

@Singleton
class AppUpdateRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val httpClients: SongHttpClients,
) {
    // Only uncredentialed connection resources are shared; account policies stay separate.
    // Creating this lazy role never starts an update request during startup.
    private val client by lazy { httpClients.updates }
    private val checkMutex = Mutex()
    @Volatile private var downloadCall: Call? = null

    suspend fun check(manual: Boolean): UpdateCheckResult = checkMutex.withLock {
        val now = System.currentTimeMillis()
        if (!manual && !UpdatePolicy.shouldCheckAutomatically(now, settings.lastUpdateCheckMs.first())) {
            return@withLock UpdateCheckResult.Throttled
        }
        // Rate-limit even failed automatic attempts. Explicit manual checks remain available.
        settings.setLastUpdateCheckMs(now)
        withContext(Dispatchers.IO) {
            val request = request(UPDATE_MANIFEST_URL)
            val call = client.newCall(request).apply { timeout().timeout(15, TimeUnit.SECONDS) }
            call.executeUpdateRequest().use { response ->
                if (response.code == 404) return@withContext UpdateCheckResult.NotPublished
                if (response.code == 403 || response.code == 429) throw UpdateNetworkException("更新服务暂时繁忙，请稍后重试")
                if (!response.isSuccessful) throw UpdateNetworkException("暂时无法连接更新服务，请稍后重试")
                require(response.request.url.isHttps) { "更新连接不安全" }
                val body = response.body ?: throw UpdateNetworkException("更新信息为空")
                val bytes = body.byteStream().use { it.readBytesBounded(64 * 1024) }
                currentCoroutineContext().ensureActive()
                val release = UpdatePolicy.parse(bytes.toString(Charsets.UTF_8))
                if (!UpdatePolicy.isNewer(release.versionCode, BuildConfig.VERSION_CODE.toLong())) {
                    pruneStaleUpdates(keepVersionCode = null)
                    UpdateCheckResult.UpToDate
                } else {
                    pruneStaleUpdates(keepVersionCode = release.versionCode)
                    val reason = when {
                        release.minSdk > Build.VERSION.SDK_INT -> "此版本需要 Android API ${release.minSdk} 或更高版本"
                        installedSigners() != setOf(RELEASE_CERTIFICATE_SHA256) ->
                            "当前安装的是测试签名版，不能直接覆盖正式版。请勿卸载，以免丢失数据。"
                        else -> null
                    }
                    UpdateCheckResult.Available(release, reason)
                }
            }
        }
    }

    private val downloadMutex = Mutex()
    @Volatile private var activeDownloadFile: File? = null
    @Volatile private var lastDownloadCancelledByUser: Boolean = false

    fun wasLastDownloadCancelledByUser(): Boolean = lastDownloadCancelledByUser

    suspend fun download(release: UpdateManifest, onProgress: (Int) -> Unit): File = downloadMutex.withLock {
        lastDownloadCancelledByUser = false
        withContext(Dispatchers.IO) {
        pruneStaleUpdates(keepVersionCode = release.versionCode)
        val folder = File(context.filesDir, "updates").apply { mkdirs() }
        val destination = File(folder, "SONG-${release.versionCode}.apk")
        if (destination.exists()) {
            if (runCatching { verifyFile(destination, release) }.isSuccess) return@withContext destination
            destination.delete() // Only this updater's invalid cached payload.
        }
        val temporary = File(folder, "SONG-${release.versionCode}-${java.util.UUID.randomUUID()}.apk.part")
        activeDownloadFile = temporary
        val call = client.newCall(request(release.apkUrl)).apply { timeout().timeout(8, TimeUnit.MINUTES) }
        downloadCall = call
        try {
            call.executeUpdateRequest().use { response ->
                if (!response.isSuccessful) throw UpdateNetworkException("安装包下载失败，请重试")
                require(response.request.url.isHttps) { "安装包连接不安全" }
                val body = response.body ?: throw UpdateNetworkException("安装包为空")
                val declaredSize = body.contentLength()
                require(declaredSize < 0 || declaredSize == release.sizeBytes) { "安装包大小与发布信息不一致" }
                body.byteStream().use { input ->
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var count = 0L
                        var lastPercent = -1
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val length = input.readUpdateBytes(buffer)
                            if (length < 0) break
                            count += length
                            require(count <= release.sizeBytes && count <= MAX_APK_BYTES) { "安装包大小超出预期" }
                            output.write(buffer, 0, length)
                            val percent = (count * 100 / release.sizeBytes).toInt()
                            if (percent != lastPercent) { lastPercent = percent; onProgress(percent) }
                        }
                        require(count == release.sizeBytes) { "安装包下载不完整，请重试" }
                    }
                }
            }
            val coroutineCtx = currentCoroutineContext()
            coroutineCtx.ensureActive()
            verifyFile(temporary, release) { coroutineCtx.ensureActive() }
            coroutineCtx.ensureActive()
            check(temporary.renameTo(destination)) { "无法保存安装包，请检查剩余空间" }
            destination
        } finally {
            call.cancel()
            if (downloadCall === call) downloadCall = null
            if (activeDownloadFile === temporary) activeDownloadFile = null
            temporary.delete()
        }
        }
    }

    fun cancelDownload() {
        lastDownloadCancelledByUser = true
        downloadCall?.cancel()
    }

    private fun pruneStaleUpdates(keepVersionCode: Long?) {
        val folder = File(context.filesDir, "updates")
        if (!folder.isDirectory) return
        val keepName = keepVersionCode?.let { "SONG-$it.apk" }
        val keepPart = keepVersionCode?.let { "SONG-$it.apk.part" }
        val activeFile = activeDownloadFile
        folder.listFiles()?.forEach { child ->
            if (!child.isFile) return@forEach
            if (activeFile != null && child.path == activeFile.path) return@forEach
            val name = child.name
            if ((name.startsWith("SONG-") && (name.endsWith(".apk") || name.endsWith(".apk.part"))) &&
                name != keepName && name != keepPart
            ) {
                runCatching { child.delete() }
            }
        }
    }

    /** Returns an already-downloaded and fully verified APK for [release], or null if missing/invalid. */
    suspend fun verifiedDownloadOrNull(release: UpdateManifest): File? = withContext(Dispatchers.IO) {
        val file = File(File(context.filesDir, "updates"), "SONG-${release.versionCode}.apk")
        if (!file.isFile) return@withContext null
        if (runCatching { verifyFile(file, release) }.isSuccess) file else null
    }

    /** Best-effort fetch of the complete GitHub Release body text; display-only, never gates updates. */
    suspend fun fetchReleaseNotesBody(versionName: String): String? = withContext(Dispatchers.IO) {
        if (!versionName.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) return@withContext null
        try {
            val req = Request.Builder()
                .url("$GITHUB_RELEASE_TAG_API_PREFIX$versionName")
                .header("User-Agent", "SongguoSONG/${BuildConfig.VERSION_NAME}")
                .header("Accept", "application/vnd.github+json")
                .build()
            val call = client.newCall(req).apply { timeout().timeout(8, TimeUnit.SECONDS) }
            call.execute().use { response ->
                if (!response.isSuccessful || !response.request.url.isHttps) return@use null
                val bytes = response.body?.byteStream()?.use { it.readBytesBounded(64 * 1024) } ?: return@use null
                currentCoroutineContext().ensureActive()
                val obj = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
                obj["body"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun installIntent(file: File, release: UpdateManifest): Intent = withContext(Dispatchers.IO) {
        // Recheck immediately before handing the file to Android; never install arbitrary paths.
        require(file.canonicalFile == File(context.filesDir, "updates/SONG-${release.versionCode}.apk").canonicalFile)
        verifyFile(file, release)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun verifyFile(file: File, release: UpdateManifest, checkActive: () -> Unit = {}) {
        require(file.length() == release.sizeBytes) { "安装包下载不完整，请重试" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        checkActive()
        require(digest.digest().hex().equals(release.sha256, true)) { "安装包校验失败，请重新下载" }
        @Suppress("DEPRECATION")
        val archive = context.packageManager.getPackageArchiveInfo(file.path, archiveSigningFlags())
            ?: throw IOException("安装包无法识别，请重新下载")
        require(archive.applicationInfo?.minSdkVersion == release.minSdk) { "安装包系统要求与发布信息不一致" }
        require(release.minSdk <= Build.VERSION.SDK_INT) { "当前系统版本不支持此更新" }
        val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val archiveSigners = signatures(archive).ifEmpty {
            if (Build.VERSION.SDK_INT >= 28) {
                context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES)
                    ?.let(::signatures).orEmpty()
            } else emptySet()
        }
        UpdatePolicy.verifyIdentity(release, archive.packageName, code, archiveSigners, installedSigners())
    }

    private fun installedSigners(): Set<String> = signatures(
        context.packageManager.getPackageInfo(context.packageName, signingFlags()),
    )

    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo): Set<String> {
        val values = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.let {
                if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory
            } ?: info.signatures
        } else {
            info.signatures
        }
        return values.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun signingFlags(): Int = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    // AOSP #159537841 (API 28-29) & #243324820 (API 33): getPackageArchiveInfo omits signingInfo unless GET_SIGNATURES is also set.
    @Suppress("DEPRECATION")
    private fun archiveSigningFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        else PackageManager.GET_SIGNATURES
    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun request(url: String): Request = Request.Builder().url(url)
        .header("User-Agent", "SongguoSONG/${BuildConfig.VERSION_NAME}").build()

    // Only transport errors may recommend a second source. Disk I/O and payload/identity
    // validation remain separate so the browser fallback never masks a security failure.
    private fun Call.executeUpdateRequest(): okhttp3.Response = try {
        execute()
    } catch (error: IOException) {
        if (error is javax.net.ssl.SSLException) throw error
        throw UpdateNetworkException("暂时无法连接 GitHub 更新服务", error)
    }

    private fun java.io.InputStream.readUpdateBytes(buffer: ByteArray): Int = try {
        read(buffer)
    } catch (error: IOException) {
        if (error is javax.net.ssl.SSLException) throw error
        throw UpdateNetworkException("GitHub 更新数据传输中断", error)
    }

    private fun java.io.InputStream.readBytesBounded(maximum: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val length = readUpdateBytes(buffer)
            if (length < 0) return output.toByteArray()
            require(output.size() + length <= maximum) { "更新说明过大" }
            output.write(buffer, 0, length)
        }
    }
}
