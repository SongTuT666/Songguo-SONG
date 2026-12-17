package com.songguomusic.app.data.backup

import java.io.InputStream
import java.io.OutputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import com.songguomusic.app.data.listening.ListeningRecordBackup
import com.songguomusic.app.data.listening.ListeningRecordCodec
import com.songguomusic.app.data.musicarchive.MusicArchiveBackup
import com.songguomusic.app.data.musicarchive.MusicArchiveCodec

@Serializable
internal data class BackupValue(val type: String, val value: String)
@Serializable
internal data class BackupRow(val id: Long, val time: Long, val name: String = "", val song: Long = 0)
@Serializable
internal data class LocalBackup(
    val format: Int = 1,
    val appVersion: Int,
    val createdAt: Long,
    val device: String,
    val preferences: Map<String, Map<String, BackupValue>>,
    val favorites: List<BackupRow>,
    val playlists: List<BackupRow>,
    val playlistSongs: List<BackupRow>,
    val recent: List<BackupRow>,
    val listeningRecords: ListeningRecordBackup? = null,
    val musicArchive: MusicArchiveBackup? = null,
)

/** Portable password encryption. No Android device key or account secret is exported separately. */
internal object BackupCodec {
    const val MAX_BYTES = 32 * 1024 * 1024
    const val MAX_DECOMPRESSED_BYTES = 256 * 1024 * 1024
    const val MAX_STRING_BYTES = 32 * 1024 * 1024
    const val MIN_PASSWORD_LENGTH = 4
    const val MAX_PASSWORD_LENGTH = 256
    private val magic1 = "SONGBAK1".toByteArray(Charsets.US_ASCII)
    private val magic2 = "SONGBAK2".toByteArray(Charsets.US_ASCII)
    private val magic3 = "SONGBAK3".toByteArray(Charsets.US_ASCII)
    private val json = Json { ignoreUnknownKeys = false }
    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        require(password.size <= MAX_PASSWORD_LENGTH &&
            Character.codePointCount(password, 0, password.size) >= MIN_PASSWORD_LENGTH) {
            "备份密码需为 $MIN_PASSWORD_LENGTH–$MAX_PASSWORD_LENGTH 个字符"
        }
        val spec = PBEKeySpec(password, salt, 210_000, 256)
        return try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try { SecretKeySpec(raw, "AES") } finally { raw.fill(0) }
        } finally { spec.clearPassword() }
    }
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun encrypt(backup: LocalBackup, password: CharArray): ByteArray {
        validateContents(backup)
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val header = when (backup.format) { 1 -> magic1; 2 -> magic2; else -> magic3 } + salt + iv
        val clear = if (backup.format == 1) {
            json.encodeToString(backup).toByteArray(Charsets.UTF_8).also {
                require(it.size <= MAX_BYTES - 52) { "数据过大，暂不能生成备份" }
            }
        } else {
            val compressed = ByteArrayOutputStream()
            GZIPOutputStream(BoundedOutput(compressed, MAX_BYTES - 52)).use { gzip ->
                json.encodeToStream(backup, BoundedOutput(gzip, MAX_DECOMPRESSED_BYTES, checkJsonStrings = true))
            }
            compressed.toByteArray()
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv))
            cipher.updateAAD(header)
            val outSize = cipher.getOutputSize(clear.size)
            val result = ByteArray(header.size + outSize)
            header.copyInto(result, destinationOffset = 0)
            val written = cipher.doFinal(clear, 0, clear.size, result, header.size)
            if (written == outSize) result else result.copyOf(header.size + written)
        } finally { clear.fill(0) }
    }
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun decrypt(bytes: ByteArray, password: CharArray): LocalBackup {
        require(bytes.size in 52..MAX_BYTES) { "不是有效的松果SONG备份文件" }
        val format = when {
            bytes.copyOfRange(0, 8).contentEquals(magic1) -> 1
            bytes.copyOfRange(0, 8).contentEquals(magic2) -> 2
            bytes.copyOfRange(0, 8).contentEquals(magic3) -> 3
            else -> 0
        }
        require(format != 0) {
            "不是有效的松果SONG备份文件"
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(password, bytes.copyOfRange(8, 24)),
            GCMParameterSpec(128, bytes.copyOfRange(24, 36)))
        cipher.updateAAD(bytes.copyOfRange(0, 36))
        val clear = try { cipher.doFinal(bytes, 36, bytes.size - 36) }
        catch (_: java.security.GeneralSecurityException) { error("密码不正确或备份文件已损坏") }
        return try {
            val decoded = if (format == 1) json.decodeFromString<LocalBackup>(clear.toString(Charsets.UTF_8))
            else GZIPInputStream(clear.inputStream()).use { gzip ->
                val bounded = BoundedInput(gzip, MAX_DECOMPRESSED_BYTES)
                json.decodeFromStream<LocalBackup>(bounded).also {
                    // Finish the compressed member so its length and CRC are checked as well.
                    val buffer = ByteArray(8192)
                    while (bounded.read(buffer) != -1) { }
                }
            }
            decoded.also {
                require(it.format == format) { "请更新松果SONG后恢复此备份格式" }
                validateContents(it)
            }
        }
        finally { clear.fill(0) }
    }
    /** A format is complete only with every data family it promises; reject partial restores. */
    internal fun validateContents(backup: LocalBackup) {
        require(backup.format in 1..3) { "请更新松果SONG后处理此备份格式" }
        require((backup.format == 1 && backup.listeningRecords == null) ||
            (backup.format >= 2 && backup.listeningRecords != null)) { "备份聆听记录不完整" }
        require(backup.format == 1 || backup.listeningRecords?.state?.migrationCompleted == true) {
            "备份缺少完整的聆听迁移状态"
        }
        require((backup.format < 3 && backup.musicArchive == null) ||
            (backup.format == 3 && backup.musicArchive != null)) { "备份馆藏数据不完整或格式不兼容" }
        backup.listeningRecords?.let(ListeningRecordCodec::validateBackup)
        backup.musicArchive?.let(MusicArchiveCodec::validateBackup)
    }
    fun read(input: InputStream): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= MAX_BYTES) { "备份文件过大" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private class BoundedOutput(private val output: OutputStream, private val limit: Int,
        checkJsonStrings: Boolean = false) : OutputStream() {
        private var count = 0L
        private val strings = if (checkJsonStrings) JsonStringLimit() else null
        override fun write(value: Int) {
            require(++count <= limit) { "备份数据超过安全容量，未省略任何记录" }
            strings?.accept(value)
            output.write(value)
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            count += length
            require(count <= limit) { "备份数据超过安全容量，未省略任何记录" }
            strings?.let { for (index in offset until offset + length) it.accept(bytes[index].toInt() and 255) }
            output.write(bytes, offset, length)
        }
        override fun flush() = output.flush()
    }

    private class BoundedInput(private val input: InputStream, private val limit: Int) : InputStream() {
        private var count = 0L
        private val strings = JsonStringLimit()
        override fun read(): Int = input.read().also {
            if (it != -1) {
                count++; require(count <= limit) { "备份解压数据超过安全容量" }
                strings.accept(it)
            }
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = input.read(bytes, offset, length).also {
            if (it > 0) {
                count += it; require(count <= limit) { "备份解压数据超过安全容量" }
                for (index in offset until offset + it) strings.accept(bytes[index].toInt() and 255)
            }
        }
    }

    /** Bound raw UTF-8 string tokens before the JSON decoder builds one enormous String. */
    private class JsonStringLimit {
        private var quoted = false
        private var escaped = false
        private var bytes = 0L
        fun accept(value: Int) {
            if (!quoted) {
                if (value == 34) { quoted = true; escaped = false; bytes = 0 }
                return
            }
            require(++bytes <= MAX_STRING_BYTES) { "单项备份字段超过安全容量，未修改当前数据" }
            when {
                escaped -> escaped = false
                value == 92 -> escaped = true
                value == 34 -> quoted = false
            }
        }
    }
}
