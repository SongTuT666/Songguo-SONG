package com.songguomusic.app.data.listening

import android.content.Context
import android.util.AtomicFile
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.data.prefs.StoredListeningDay
import com.songguomusic.app.data.prefs.statsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

@Singleton
class DataStoreListeningLegacySource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
) : ListeningLegacySource {
    private val lock = Mutex()

    override suspend fun readDays(): List<ListeningLegacyDay> {
        val prefs = context.statsDataStore.data.first()
        val raw = prefs[stringPreferencesKey("listen_history_v2")].orEmpty()
        val stored = if (raw.isBlank()) emptyList() else try { json.decodeFromString<List<StoredListeningDay>>(raw) }
            catch (_: Exception) { throw IllegalStateException("旧聆听统计无法读取，尚未切换记录存储") }
        stored.forEach { require(runCatching { LocalDate.parse(it.date) }.isSuccess && it.listenedMs >= 0) { "旧聆听统计日期或时长异常，尚未切换记录存储" } }
        val days = stored.distinctBy { it.date }
            .map { ListeningLegacyDay(it.date, it.listenedMs.coerceAtLeast(0), it.songKeys) }.toMutableList()
        val legacyDate = prefs[stringPreferencesKey("listen_date")].orEmpty()
        require(legacyDate.isBlank() || runCatching { LocalDate.parse(legacyDate) }.isSuccess) { "旧聆听统计日期异常，尚未切换记录存储" }
        if (runCatching { LocalDate.parse(legacyDate) }.isSuccess && days.none { it.date == legacyDate }) {
            val legacyMs = prefs[longPreferencesKey("listen_ms")] ?: 0
            require(legacyMs >= 0) { "旧聆听统计时长异常，尚未切换记录存储" }
            days += ListeningLegacyDay(legacyDate, legacyMs,
                prefs[stringPreferencesKey("listen_songs")].orEmpty().split(',').filter(String::isNotBlank))
        }
        return days
    }

    /** The current device's random identity survives restore locally but is never copied in a backup. */
    override suspend fun deviceScopeId(): String = lock.withLock {
        withContext(Dispatchers.IO) {
            val baseFile = File(context.noBackupFilesDir, "listening-device-scope")
            val backupFile = File(baseFile.path + ".bak")
            val file = AtomicFile(baseFile)
            val incompleteFirstWrite = !backupFile.exists() && baseFile.isFile && baseFile.length() == 0L
            if (!incompleteFirstWrite && (file.baseFile.exists() || backupFile.exists())) {
                file.openRead().use { it.readBytes().toString(Charsets.UTF_8).trim() }.also { require(it.isNotBlank()) }
            } else {
                val id = UUID.randomUUID().toString()
                val parent = baseFile.parentFile ?: context.noBackupFilesDir
                parent.mkdirs()
                val temp = File(parent, "listening-device-scope.tmp")
                try {
                    FileOutputStream(temp).use { out ->
                        out.write(id.toByteArray(Charsets.UTF_8))
                        out.flush()
                        out.fd.sync()
                    }
                    try {
                        Files.move(temp.toPath(), baseFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(temp.toPath(), baseFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } catch (error: Throwable) {
                    runCatching { temp.delete() }
                    throw error
                }
                id
            }
        }
    }

    override fun nowEpochMs(): Long = System.currentTimeMillis()
}
