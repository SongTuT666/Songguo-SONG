package com.songguomusic.app.lyrics.alignment

import android.content.Context
import android.net.Uri
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.lyrics.JapaneseLexiconStore
import java.io.File
import java.lang.Character.UnicodeScript

/** Supported languages in 松果 SONG's extensible on-device forced-alignment & phonetics registry. */
internal enum class AlignmentLanguage(val code: String, val displayName: String) {
    MANDARIN("zh", "普通话"),
    ENGLISH("en", "英语"),
    JAPANESE("ja", "日语"),
    KOREAN("ko", "韩语"),
}

internal data class AlignmentLanguageCapability(
    val language: AlignmentLanguage,
    val neuralCtcInstalled: Boolean,
    val neuralCtcActive: Boolean,
    val prosodicAndPhoneticReady: Boolean,
    val summary: String,
)

/**
 * Unified registry coordinating on-device phoneme CTC bundles (currently Mandarin `SONG-mandarin-ctc04-v1.sgal`,
 * with standardized `.sgal` extension slots for `en`/`ja`/`ko`), SCNet dry-vocal enhancement,
 * and optional user-imported Japanese Kanji->Kana TSV lexicons.
 */
internal object MultilingualAlignmentRegistry {
    private const val LEXICON_FILENAME = "jp-lexicon-v1.tsv"
    private const val MAX_LEXICON_BYTES = 8L * 1024L * 1024L

    fun detectDominantLanguage(document: LyricDocument): AlignmentLanguage {
        var han = 0
        var kana = 0
        var hangul = 0
        var latin = 0
        for (line in document.lines) {
            for (ch in line.text) {
                val code = ch.code
                when {
                    code in 0x3041..0x3096 || code in 0x30A1..0x30FA -> kana++
                    code in 0xAC00..0xD7A3 -> hangul++
                    UnicodeScript.of(code) == UnicodeScript.HAN -> han++
                    ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
                }
            }
        }
        return when {
            hangul >= 4 && hangul >= kana -> AlignmentLanguage.KOREAN
            kana >= 4 -> AlignmentLanguage.JAPANESE
            han >= 4 && han * 2 >= latin -> AlignmentLanguage.MANDARIN
            else -> AlignmentLanguage.ENGLISH
        }
    }

    fun capabilities(context: Context): List<AlignmentLanguageCapability> {
        val mandarinState = AlignmentResources.get(context).state.value
        val mandarinInstalled = mandarinState == AlignmentResources.State.READY || mandarinState == AlignmentResources.State.ACTIVE
        val mandarinActive = mandarinState == AlignmentResources.State.ACTIVE
        val jpExtra = JapaneseLexiconStore.activeExternalEntryCount()
        val alignRoot = File(context.noBackupFilesDir, "lyric-alignment")
        fun hasOptionalPack(code: String): Boolean =
            File(alignRoot, "$code.sgal").isFile

        return listOf(
            AlignmentLanguageCapability(
                language = AlignmentLanguage.MANDARIN,
                neuralCtcInstalled = mandarinInstalled,
                neuralCtcActive = mandarinActive,
                prosodicAndPhoneticReady = true,
                summary = if (mandarinActive) "端侧音素 CTC 已启用" else if (mandarinInstalled) "端侧音素 CTC 已就绪" else "50Hz 人声校时 + 可下载 CTC 模型",
            ),
            AlignmentLanguageCapability(
                language = AlignmentLanguage.JAPANESE,
                neuralCtcInstalled = hasOptionalPack("ja"),
                neuralCtcActive = hasOptionalPack("ja"),
                prosodicAndPhoneticReady = true,
                summary = if (jpExtra > 0) "拍数韵律 DP + 核心/扩展词典（+$jpExtra 词）" else "拍数韵律 DP + 核心汉字离线音译",
            ),
            AlignmentLanguageCapability(
                language = AlignmentLanguage.KOREAN,
                neuralCtcInstalled = hasOptionalPack("ko"),
                neuralCtcActive = hasOptionalPack("ko"),
                prosodicAndPhoneticReady = true,
                summary = "收音权重 DP + 离线标准罗马音",
            ),
            AlignmentLanguageCapability(
                language = AlignmentLanguage.ENGLISH,
                neuralCtcInstalled = hasOptionalPack("en"),
                neuralCtcActive = hasOptionalPack("en"),
                prosodicAndPhoneticReady = true,
                summary = "音节与功能词韵律 DP + 50Hz 声学精修",
            ),
        )
    }

    /** Copies and hot-loads an external UTF-8 `kanji\tkana` TSV lexicon into `noBackupFilesDir`. */
    fun importJapaneseLexicon(context: Context, uri: Uri): Int {
        val target = File(context.noBackupFilesDir, LEXICON_FILENAME)
        val tmp = File(context.noBackupFilesDir, "$LEXICON_FILENAME.tmp")
        return try {
            val total = context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    var sum = 0L
                    var read = input.read(buf)
                    while (read >= 0) {
                        sum += read
                        if (sum > MAX_LEXICON_BYTES) return -1
                        out.write(buf, 0, read)
                        read = input.read(buf)
                    }
                    sum
                }
            } ?: return 0
            if (total < 4L) {
                tmp.delete()
                return 0
            }
            val count = tmp.bufferedReader(Charsets.UTF_8).use(JapaneseLexiconStore::installFromReader)
            if (count > 0) {
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } else {
                tmp.delete()
            }
            count
        } catch (_: Exception) {
            tmp.delete()
            0
        }
    }
}
