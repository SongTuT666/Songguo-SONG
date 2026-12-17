package com.songguomusic.app.data.cache

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

@Serializable
private data class MetadataFilePayload<T>(
    val schema: Int = 1,
    val source: String,
    val accountId: String,
    val resourceId: String,
    val updatedAtMs: Long,
    val value: T,
) {
    fun belongsTo(source: String, accountId: String, resourceId: String): Boolean =
        schema == 1 && this.source == source && this.accountId == accountId && this.resourceId == resourceId
}

/** Account-owned metadata only. Legacy directories are never read, adopted or trimmed here. */
internal class MetadataSnapshotFiles(
    private val directory: File,
    private val json: Json,
    private val maximumFiles: Int,
    private val maximumBytes: Int = 16 * 1024 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maximumTotalBytes: Long = maximumFiles.toLong() * maximumBytes,
) {
    private val lock = Mutex()

    init {
        require(maximumFiles > 0 && maximumBytes > 0 && maximumTotalBytes > 0L)
    }

    suspend fun <T> read(
        source: String, accountId: String, resourceId: String, serializer: KSerializer<T>,
        decodeValueDirectly: Boolean = true,
    ): MetadataSnapshot<T>? =
        withContext(Dispatchers.IO) {
            if (accountId.isBlank() || resourceId.isBlank()) return@withContext null
            lock.withLock {
                val target = file(source, accountId, resourceId)
                if (!target.isFile || target.length() > maximumBytes) return@withLock null
                try {
                    val contents = target.readText()
                    val snapshot = if (decodeValueDirectly) {
                        val payload = json.decodeFromString(MetadataFilePayload.serializer(serializer), contents)
                        if (!payload.belongsTo(source, accountId, resourceId)) return@withLock null
                        MetadataSnapshot(payload.value, payload.updatedAtMs)
                    } else {
                        val payload = json.decodeFromString<MetadataFilePayload<JsonElement>>(contents)
                        if (!payload.belongsTo(source, accountId, resourceId)) return@withLock null
                        MetadataSnapshot(json.decodeFromJsonElement(serializer, payload.value), payload.updatedAtMs)
                    }
                    snapshot.takeIf { it.isRetained(clock()) }
                } catch (_: IOException) {
                    null
                } catch (_: SerializationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        }

    suspend fun <T> write(
        source: String,
        accountId: String,
        resourceId: String,
        value: T,
        serializer: KSerializer<T>,
        updatedAtMs: Long = clock(),
        commit: ((() -> Unit) -> Boolean)? = null,
        isCurrent: suspend () -> Boolean = { true },
    ): Unit = withContext(Dispatchers.IO) {
        if (accountId.isBlank() || resourceId.isBlank() || updatedAtMs <= 0L) return@withContext
        lock.withLock {
            if (!isCurrent()) return@withLock
            var temporary: File? = null
            try {
                val payload = MetadataFilePayload(source = source, accountId = accountId, resourceId = resourceId,
                    updatedAtMs = updatedAtMs, value = value)
                val bytes = json.encodeToString(MetadataFilePayload.serializer(serializer), payload).toByteArray(Charsets.UTF_8)
                if (bytes.size > maximumBytes || bytes.size > maximumTotalBytes) return@withLock
                directory.mkdirs()
                val target = file(source, accountId, resourceId)
                val pending = File.createTempFile(target.name, ".tmp", directory)
                temporary = pending
                pending.outputStream().use { stream ->
                    stream.write(bytes)
                    stream.fd.sync()
                }
                if (!isCurrent()) {
                    return@withLock
                }
                currentCoroutineContext().ensureActive()
                val replace = {
                    Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    Unit
                }
                if (commit != null) {
                    if (!commit(replace)) return@withLock
                } else replace()
                trim(target)
            } catch (_: IOException) {
                // The prior successful snapshot remains available when the replacement fails.
            } catch (_: SerializationException) {
                // An unencodable value never replaces the prior snapshot.
            } catch (_: IllegalArgumentException) {
                // Keep the last valid snapshot if the provider's metadata cannot be encoded.
            } finally {
                temporary?.delete()
            }
        }
    }

    private fun trim(latest: File) {
        val files = directory.listFiles().orEmpty()
        val snapshots = files.filter { it.isFile && it.name.matches(SNAPSHOT_NAME) }
            .sortedWith(compareByDescending<File> { it == latest }.thenByDescending(File::lastModified))
        var retainedFiles = 0
        var retainedBytes = 0L
        snapshots.forEach { snapshot ->
            if (retainedFiles < maximumFiles && snapshot.length() <= maximumTotalBytes - retainedBytes) {
                retainedFiles++
                retainedBytes += snapshot.length()
            } else snapshot.delete()
        }
        files.filter { it.isFile && it.name.matches(TEMPORARY_NAME) &&
            clock() - it.lastModified() > 24 * 60 * 60_000L }.forEach(File::delete)
    }

    suspend fun remove(source: String, accountId: String, resourceId: String): Unit = withContext(Dispatchers.IO) {
        if (accountId.isBlank() || resourceId.isBlank()) return@withContext
        lock.withLock {
            val target = file(source, accountId, resourceId)
            target.delete()
        }
    }

    private fun file(source: String, accountId: String, resourceId: String): File {
        val key = json.encodeToString(listOf("1", source, accountId, resourceId))
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$digest.json")
    }

    private companion object {
        val SNAPSHOT_NAME = Regex("[0-9a-f]{64}\\.json")
        val TEMPORARY_NAME = Regex("[0-9a-f]{64}\\.json.*\\.tmp")
    }
}
