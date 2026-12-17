package com.songguomusic.app.data.plugins

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.songguomusic.app.network.SongHttpClients
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

/**
 * Code packages are immutable. Replacing the small AtomicFile index commits an install,
 * so interrupted downloads or upgrades cannot replace the currently usable package.
 * Account state lives separately and never comes from an imported package.
 */
@Singleton
class MusicPluginStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClients: SongHttpClients,
) {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val fileLock = Any()
    private val root = File(context.filesDir, "music_plugins_v1")
    private val packages = File(root, "packages")
    private val data = File(root, "data")
    private val staging = File(root, "staging")
    private val index = AtomicFile(File(root, "installed.json"))
    private val mutablePlugins = MutableStateFlow<List<InstalledMusicPlugin>>(emptyList())
    val plugins: StateFlow<List<InstalledMusicPlugin>> = mutablePlugins.asStateFlow()
    private var loaded = false
    private val storage = mutableMapOf<String, MutableMap<String, JsonElement>>()
    private val settings = mutableMapOf<String, MutableMap<String, JsonElement>>()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            loadLocked()
            val seeded = AtomicFile(File(root, "bundled-seeded.json"))
            val known = readObject(seeded).keys.toMutableSet()
            val assets = context.assets.list(BUNDLED_ASSETS).orEmpty().sorted()
            for (id in assets) {
                if (id in known || !validId(id)) continue
                if (mutablePlugins.value.none { it.manifest.id == id }) {
                    val temporary = newStagingDirectory()
                    try {
                        copyAssetTree("$BUNDLED_ASSETS/$id", temporary)
                        commitPreparedLocked(temporary)
                    } finally {
                        temporary.deleteRecursively()
                    }
                }
                known += id
                writeObject(seeded, known.associateWith { JsonPrimitive(true) })
            }
        }
    }

    suspend fun install(uri: Uri): InstalledMusicPlugin = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input -> installArchive(input) }
            ?: throw IllegalArgumentException("无法读取所选插件文件")
    }

    suspend fun installRepository(input: String): InstalledMusicPlugin = withContext(Dispatchers.IO) {
        val repository = parseRepository(input)
        val assetUrl = latestReleaseArchive(repository)
            ?: "https://codeload.github.com/$repository/zip/HEAD"
        val request = Request.Builder().url(assetUrl)
            .header("User-Agent", "SONG-Music-Plugins")
            .build()
        httpClients.updates.newCall(request).execute().use { response ->
            require(response.isSuccessful) { "插件下载失败（HTTP ${response.code}）" }
            val body = response.body ?: error("插件下载内容为空")
            require(body.contentLength() <= MAX_ARCHIVE_BYTES) { "插件压缩包超过32MB" }
            body.byteStream().use { installArchive(it) }
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            loadLocked()
            val current = requirePluginLocked(id)
            require(pluginDirectoryLocked(current).resolve(current.manifest.main).isFile) { "插件入口文件丢失，请重新导入" }
            replaceLocked(current.copy(enabled = enabled, error = null))
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            loadLocked()
            requirePluginLocked(id)
            publishLocked(mutablePlugins.value.filterNot { it.manifest.id == id })
            // Source accounts and user-created plugin state remain available on reinstall.
            child(packages, id).deleteRecursively()
        }
    }

    fun pluginDirectory(id: String): File = synchronized(fileLock) {
        loadLocked()
        pluginDirectoryLocked(requirePluginLocked(id))
    }

    fun storageGet(id: String, key: String): JsonElement? = synchronized(fileLock) {
        requireStorageKey(key)
        pluginMapLocked(id, storage, "storage.json")[key]
    }

    fun storageSet(id: String, key: String, value: JsonElement) = synchronized(fileLock) {
        requireStorageKey(key)
        savePluginValueLocked(id, key, value, storage, "storage.json")
    }

    fun storageRemove(id: String, key: String) = synchronized(fileLock) {
        requireStorageKey(key)
        savePluginValueLocked(id, key, null, storage, "storage.json")
    }

    fun setting(id: String, key: String): String = synchronized(fileLock) {
        requireStorageKey(key)
        loadLocked()
        val plugin = requirePluginLocked(id)
        val value = pluginMapLocked(id, settings, "settings.json")[key]
            ?: plugin.manifest.settings.firstOrNull { it.key == key }?.default
        if (value is JsonPrimitive) value.contentOrNull.orEmpty() else value?.toString().orEmpty()
    }

    suspend fun setSetting(id: String, key: String, value: String) = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            requireStorageKey(key)
            require(value.length <= MAX_SETTING_CHARS) { "插件设置内容过长" }
            savePluginValueLocked(id, key, JsonPrimitive(value), settings, "settings.json")
        }
    }

    fun updateRuntimeState(
        id: String,
        capabilities: Set<String>,
        error: String?,
        contentHash: String? = null,
    ) = synchronized(fileLock) {
        loadLocked()
        val current = mutablePlugins.value.firstOrNull { it.manifest.id == id } ?: return@synchronized
        if (contentHash != null && current.contentHash != contentHash) return@synchronized
        val updated = current.copy(capabilities = capabilities, error = error?.take(1000))
        if (updated != current) replaceLocked(updated)
    }

    private suspend fun installArchive(input: InputStream): InstalledMusicPlugin {
        val caller = currentCoroutineContext()
        val temporary = synchronized(fileLock) { loadLocked(); newStagingDirectory() }
        try {
            val archive = File(temporary, "package.zip")
            archive.outputStream().use { copyBounded(input, it, MAX_ARCHIVE_BYTES) }
            val extracted = File(temporary, "extracted").apply { mkdirs() }
            extractArchive(archive, extracted)
            val prepared = findPluginDirectory(extracted)
            return synchronized(fileLock) {
                caller.ensureActive()
                commitPreparedLocked(prepared)
            }
        } finally {
            temporary.deleteRecursively()
        }
    }

    private fun commitPreparedLocked(prepared: File): InstalledMusicPlugin {
        val manifestFile = File(prepared, "plugin.json")
        require(manifestFile.length() <= MAX_MANIFEST_BYTES) { "插件清单过大" }
        val manifest = json.decodeFromString(PluginManifest.serializer(), manifestFile.readText())
        validateManifest(manifest, prepared)
        // MyGo keeps these alongside plugin data. Packages only supply executable assets.
        for (name in listOf("storage.json", "settings.json", ".origin.json")) {
            File(prepared, name).takeIf { it.isFile }?.delete()
        }
        val hash = packageHash(prepared)
        val destination = child(child(packages, manifest.id), hash)
        if (!destination.exists()) {
            require(destination.parentFile?.mkdirs() == true || destination.parentFile?.isDirectory == true) {
                "无法创建插件目录"
            }
            check(prepared.renameTo(destination)) { "无法保存插件文件，请重试" }
        }
        val previous = mutablePlugins.value.firstOrNull { it.manifest.id == manifest.id }
        val changedPermissions = previous != null && (
            !previous.manifest.permissions.network.containsAll(manifest.permissions.network) ||
                !previous.manifest.permissions.process.containsAll(manifest.permissions.process)
            )
        val installed = InstalledMusicPlugin(
            manifest = manifest,
            enabled = previous?.enabled == true && !changedPermissions,
            capabilities = if (previous?.contentHash == hash) previous.capabilities else emptySet(),
            error = if (changedPermissions) "插件权限已变化，请查看权限后重新启用" else null,
            contentHash = hash,
        )
        replaceLocked(installed)
        return installed
    }

    private fun validateManifest(manifest: PluginManifest, directory: File) {
        require(validId(manifest.id)) { "插件ID只能使用小写字母、数字、点、下划线和短横线" }
        require(manifest.name.isNotBlank() && manifest.name.length <= 120) { "插件名称无效" }
        require(manifest.version.isNotBlank() && manifest.version.length <= 80) { "插件版本无效" }
        require(manifest.playback in setOf("stream", "remote")) { "不支持此插件播放类型" }
        val entry = child(directory, manifest.main)
        require(entry.isFile && (entry.extension == "js" || entry.extension == "ts" || entry.extension == "mjs")) {
            "插件需要有效的JavaScript或TypeScript入口"
        }
        require(manifest.permissions.network.size <= 128 && manifest.permissions.process.size <= 64) {
            "插件声明的权限过多"
        }
        require(manifest.settings.map { it.key }.distinct().size == manifest.settings.size) { "插件设置键重复" }
    }

    private fun loadLocked() {
        if (loaded) return
        require(root.mkdirs() || root.isDirectory) { "无法创建插件存储目录" }
        packages.mkdirs()
        data.mkdirs()
        staging.mkdirs()
        val installed = if (index.baseFile.exists() || File(index.baseFile.path + ".bak").exists()) {
            index.openRead().use { json.decodeFromString(ListSerializer(InstalledMusicPlugin.serializer()), it.reader().readText()) }
        } else emptyList()
        require(installed.map { it.manifest.id }.distinct().size == installed.size) { "插件索引包含重复ID" }
        for (plugin in installed) {
            require(validId(plugin.manifest.id) && plugin.contentHash.matches(HASH_PATTERN)) { "插件索引无效" }
        }
        mutablePlugins.value = installed
        loaded = true
    }

    private fun replaceLocked(plugin: InstalledMusicPlugin) {
        publishLocked((mutablePlugins.value.filterNot { it.manifest.id == plugin.manifest.id } + plugin)
            .sortedBy { it.manifest.name.lowercase() })
    }

    private fun publishLocked(plugins: List<InstalledMusicPlugin>) {
        writeAtomic(index, json.encodeToString(ListSerializer(InstalledMusicPlugin.serializer()), plugins))
        mutablePlugins.value = plugins
    }

    private fun pluginDirectoryLocked(plugin: InstalledMusicPlugin): File =
        child(child(packages, plugin.manifest.id), plugin.contentHash)

    private fun requirePluginLocked(id: String): InstalledMusicPlugin {
        require(validId(id)) { "插件ID无效" }
        return mutablePlugins.value.firstOrNull { it.manifest.id == id }
            ?: throw IllegalStateException("插件已移除")
    }

    private fun pluginMapLocked(
        id: String,
        cache: MutableMap<String, MutableMap<String, JsonElement>>,
        filename: String,
    ): MutableMap<String, JsonElement> {
        loadLocked()
        requirePluginLocked(id)
        return cache.getOrPut(id) { readObject(AtomicFile(File(child(data, id), filename))).toMutableMap() }
    }

    private fun savePluginValueLocked(
        id: String,
        key: String,
        value: JsonElement?,
        cache: MutableMap<String, MutableMap<String, JsonElement>>,
        filename: String,
    ) {
        val current = pluginMapLocked(id, cache, filename)
        if (value == null) {
            if (key !in current) return
        } else if (current[key] == value) {
            return
        }
        val next = current.toMutableMap()
        if (value == null) next.remove(key) else next[key] = value
        val bytes = JsonObject(next).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_STORAGE_BYTES) { "插件存储超过16MB" }
        writeAtomicBytes(AtomicFile(File(child(data, id), filename)), bytes)
        cache[id] = next
    }

    private fun readObject(file: AtomicFile): Map<String, JsonElement> {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return emptyMap()
        return file.openRead().use { json.parseToJsonElement(it.reader().readText()).jsonObject }
    }

    private fun writeObject(file: AtomicFile, value: Map<String, JsonElement>) =
        writeAtomic(file, JsonObject(value).toString())

    private fun writeAtomic(file: AtomicFile, value: String) =
        writeAtomicBytes(file, value.toByteArray(Charsets.UTF_8))

    private fun writeAtomicBytes(file: AtomicFile, bytes: ByteArray) {
        file.baseFile.parentFile?.let { check(it.mkdirs() || it.isDirectory) { "无法创建插件数据目录" } }
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    private fun extractArchive(archive: File, directory: File) {
        var files = 0
        var bytes = 0L
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                require(name.length <= 512) { "插件文件路径过长" }
                val destination = child(directory, name)
                if (entry.isDirectory) {
                    require(destination.mkdirs() || destination.isDirectory) { "无法解压插件目录" }
                } else {
                    require(++files <= MAX_FILES) { "插件文件数量过多" }
                    require(!destination.exists()) { "插件压缩包存在重复文件" }
                    require(destination.parentFile?.mkdirs() == true || destination.parentFile?.isDirectory == true) {
                        "无法解压插件目录"
                    }
                    destination.outputStream().use { output ->
                        bytes += copyBounded(zip, output, MAX_EXTRACTED_BYTES - bytes)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun findPluginDirectory(directory: File): File {
        val manifests = directory.walkTopDown().filter { it.isFile && it.name == "plugin.json" }.toList()
        val topLevel = manifests.filter { candidate ->
            manifests.none { other -> other != candidate && requireNotNull(candidate.parentFile).toPath().startsWith(requireNotNull(other.parentFile).toPath()) }
        }
        require(topLevel.size == 1) { "请选择只包含一个插件的ZIP文件" }
        return requireNotNull(topLevel.single().parentFile)
    }

    private fun copyAssetTree(assetPath: String, destination: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            require(destination.parentFile?.mkdirs() == true || destination.parentFile?.isDirectory == true)
            context.assets.open(assetPath).use { input -> destination.outputStream().use { input.copyTo(it) } }
        } else {
            require(destination.mkdirs() || destination.isDirectory)
            for (name in children) copyAssetTree("$assetPath/$name", child(destination, name))
        }
    }

    private fun packageHash(directory: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        directory.walkTopDown().filter(File::isFile).sortedBy { it.relativeTo(directory).invariantSeparatorsPath }.forEach { file ->
            digest.update(file.relativeTo(directory).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(java.nio.ByteBuffer.allocate(java.lang.Long.BYTES).putLong(file.length()).array())
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun newStagingDirectory(): File =
        child(staging, UUID.randomUUID().toString()).apply { check(mkdirs()) { "无法准备插件导入" } }

    private fun child(parent: File, path: String): File {
        require(path.isNotBlank() && !File(path).isAbsolute && !path.contains('\u0000') && !path.contains(':')) {
            "插件文件路径无效"
        }
        val rootPath = parent.canonicalFile.toPath()
        val target = File(parent, path).canonicalFile
        require(target.toPath().startsWith(rootPath) && target.toPath() != rootPath) { "插件文件路径超出目录" }
        return target
    }

    private fun requireStorageKey(key: String) {
        require(key.isNotEmpty() && key.length <= 512) { "插件数据键无效" }
    }

    private fun validId(id: String): Boolean = id.matches(ID_PATTERN)

    private fun parseRepository(input: String): String {
        val raw = input.trim().removeSuffix("/").removeSuffix(".git")
        val repository = if (raw.startsWith("https://github.com/")) raw.removePrefix("https://github.com/") else raw
        val pieces = repository.split('/')
        require(pieces.size == 2 && pieces.all { it.matches(REPOSITORY_PART) && it != "." && it != ".." }) {
            "请输入GitHub仓库地址或作者/仓库名"
        }
        return repository
    }

    private fun latestReleaseArchive(repository: String): String? {
        val request = Request.Builder().url("https://api.github.com/repos/$repository/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "SONG-Music-Plugins")
            .build()
        return try {
            httpClients.updates.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                if (body.contentLength() > MAX_RELEASE_METADATA_BYTES) return null
                val output = java.io.ByteArrayOutputStream()
                body.byteStream().use { copyBounded(it, output, MAX_RELEASE_METADATA_BYTES) }
                val metadata = json.parseToJsonElement(output.toString("UTF-8")).jsonObject
                metadata["assets"]?.jsonArray.orEmpty().firstNotNullOfOrNull { item ->
                    val asset = item.jsonObject
                    val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    url.takeIf { name.endsWith(".zip", ignoreCase = true) && it.startsWith("https://github.com/$repository/releases/download/") }
                }
            }
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long): Long {
        var total = 0L
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "插件文件大小超过允许范围" }
            output.write(buffer, 0, count)
        }
        return total
    }

    companion object {
        private const val BUNDLED_ASSETS = "music_plugins"
        private const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024
        private const val MAX_EXTRACTED_BYTES = 64L * 1024 * 1024
        private const val MAX_MANIFEST_BYTES = 256L * 1024
        private const val MAX_RELEASE_METADATA_BYTES = 1024L * 1024
        private const val MAX_STORAGE_BYTES = 16 * 1024 * 1024
        private const val MAX_SETTING_CHARS = 65536
        private const val MAX_FILES = 2000
        private val ID_PATTERN = Regex("[a-z0-9][a-z0-9._-]{0,63}")
        private val HASH_PATTERN = Regex("[a-f0-9]{64}")
        private val REPOSITORY_PART = Regex("[A-Za-z0-9_.-]{1,100}")
    }
}
