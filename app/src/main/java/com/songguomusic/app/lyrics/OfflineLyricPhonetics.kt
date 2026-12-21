package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricRubySpan
import java.io.BufferedReader
import java.io.File

/**
 * Optional user-expandable Japanese Kanji->Kana TSV lexicon (`kanji\tkana` per line) merged on top
 * of [OfflineLyricPhonetics]'s built-in J-Pop core lexicon. Kept outside APK assets so APK size
 * stays lean while allowing unlimited offline Japanese Kanji coverage.
 */
internal object JapaneseLexiconStore {
    private const val MAX_EXTERNAL_ENTRIES = 120_000
    private const val MAX_FILE_BYTES = 8L * 1024L * 1024L
    private const val LEXICON_FILENAME = "jp-lexicon-v1.tsv"

    @Volatile private var externalMap: Map<String, String> = emptyMap()
    @Volatile private var externalMaxLen: Int = 0

    fun activeExternalEntryCount(): Int = externalMap.size

    fun lookupExternal(key: String): String? = externalMap[key]

    fun maxExternalKeyLength(): Int = externalMaxLen

    fun loadFromDirectory(noBackupFilesDir: File): Int {
        val file = File(noBackupFilesDir, LEXICON_FILENAME)
        if (!file.isFile || file.length() !in 4L..MAX_FILE_BYTES) return externalMap.size
        return runCatching {
            file.bufferedReader(Charsets.UTF_8).use(::installFromReader)
        }.getOrDefault(externalMap.size)
    }

    fun installFromReader(reader: BufferedReader): Int {
        val parsed = HashMap<String, String>(2048)
        var maxLen = 0
        var line = reader.readLine()
        while (line != null && parsed.size < MAX_EXTERNAL_ENTRIES) {
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith('#')) {
                val sep = trimmed.indexOf('\t').takeIf { it > 0 } ?: trimmed.indexOf(',').takeIf { it > 0 } ?: -1
                if (sep in 1..12 && sep < trimmed.lastIndex) {
                    val surface = trimmed.substring(0, sep).trim()
                    val reading = trimmed.substring(sep + 1).trim()
                    if (surface.length in 1..12 && reading.length in 1..24) {
                        parsed[surface] = reading
                        if (surface.length > maxLen) maxLen = surface.length
                    }
                }
            }
            line = reader.readLine()
        }
        externalMap = parsed
        externalMaxLen = maxLen
        return parsed.size
    }

    fun clearExternal() {
        externalMap = emptyMap()
        externalMaxLen = 0
    }
}

/**
 * Lightweight, zero-dependency offline phonetic transliterator for Japanese (Kana / TTML Ruby /
 * core J-Pop Kanji lexicon -> Hepburn Romaji) and Korean (Hangul -> Revised Romanization with
 * inter-syllable liaison).
 *
 * Non-destructive: only fills [LyricLine.romanization] when missing, never overwrites official
 * provider romanizations, and strictly gates Japanese Kanji lexicon matching to confirmed
 * Japanese documents so Chinese songs are never mis-romanized.
 */
internal object OfflineLyricPhonetics {
    private val MULTI_SPACE = Regex("""[ \t]{2,}""")

    private val KANA_DIGRAPHS = mapOf(
        "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
        "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho", "しぇ" to "she",
        "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho", "ちぇ" to "che",
        "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
        "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
        "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
        "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
        "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
        "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo", "じぇ" to "je",
        "ぢゃ" to "ja", "ぢゅ" to "ju", "ぢょ" to "jo",
        "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
        "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
        "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo", "ふゅ" to "fyu",
        "てぃ" to "ti", "でぃ" to "di", "とぅ" to "tu", "どぅ" to "du",
        "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo",
        "つぁ" to "tsa", "つぃ" to "tsi", "つぇ" to "tse", "つぉ" to "tso",
        "ゔぁ" to "va", "ゔぃ" to "vi", "ゔぇ" to "ve", "ゔぉ" to "vo", "ゔゅ" to "vyu",
    )

    private val KANA_SINGLE = mapOf(
        'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
        'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
        'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
        'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
        'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
        'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
        'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
        'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
        'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
        'ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo",
        'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
        'わ' to "wa", 'ゐ' to "wi", 'ゑ' to "we", 'を' to "o", 'ゎ' to "wa",
        'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
        'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
        'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
        'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
        'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
        'ゔ' to "vu", 'ん' to "n",
    )

    // Curated high-frequency J-Pop / Anime / City-Pop Kanji->Kana core table (longest-match).
    // Strictly gated to confirmed Japanese lyric documents so Chinese tracks are never affected.
    private val CORE_JP_KANJI = mapOf(
        // Multi-char compounds & inflected stems
        "流れ星" to "ながれぼし", "三日月" to "みかづき", "夏休み" to "なつやすみ", "片想い" to "かたおもい",
        "両想い" to "りょうおもい", "抱きしめ" to "だきしめ", "物語" to "ものがたり", "旅立ち" to "たびだち",
        "世界" to "せかい", "未来" to "みらい", "永遠" to "えいえん", "時間" to "じかん",
        "記憶" to "きおく", "名前" to "なまえ", "季節" to "きせつ", "約束" to "やくそく",
        "笑顔" to "えがお", "言葉" to "ことば", "気持" to "きもち", "本当" to "ほんとう",
        "昨日" to "きのう", "今日" to "きょう", "明日" to "あした", "毎日" to "まいにち",
        "一人" to "ひとり", "二人" to "ふたり", "全部" to "ぜんぶ", "大事" to "だいじ",
        "大切" to "たいせつ", "綺麗" to "きれい", "真上" to "まうえ", "通過" to "つうか",
        "投影" to "とうえい", "宇宙" to "うちゅう", "地球" to "ちきゅう", "太陽" to "たいよう",
        "満月" to "まんげつ", "星座" to "せいざ", "奇跡" to "きせき", "運命" to "うんめい",
        "秘密" to "ひみつ", "孤独" to "こどく", "自由" to "じゆう", "希望" to "きぼう",
        "絶望" to "ぜつぼう", "後悔" to "こうかい", "理由" to "りゆう", "意味" to "いみ",
        "場所" to "ばしょ", "景色" to "けしき", "風景" to "ふうけい", "瞬間" to "しゅんかん",
        "天使" to "てんし", "悪魔" to "あくま", "時計" to "とけい", "写真" to "しゃしん",
        "手紙" to "てがみ", "映画" to "えいが", "舞台" to "ぶたい", "電車" to "でんしゃ",
        "公園" to "こうえん", "部屋" to "へや", "屋根" to "やね", "階段" to "かいだん",
        "教室" to "きょうしつ", "制服" to "せいふく", "花火" to "はなび", "浴衣" to "ゆかた",
        "初恋" to "はつこい", "再会" to "さいかい", "卒業" to "そつぎょう", "途中" to "とちゅう",
        "彼方" to "かなた", "背中" to "せなか", "此処" to "ここ", "其処" to "そこ",
        "何処" to "どこ", "全て" to "すべて", "何も" to "なにも", "誰も" to "だれも",
        "自分" to "じぶん", "仲間" to "なかま", "友達" to "ともだち", "恋人" to "こいびと",
        "家族" to "かぞく", "大人" to "おとな", "子供" to "こども", "少年" to "しょうねん",
        "少女" to "しょうじょ", "青春" to "せいしゅん", "思い出" to "おもいで", "想い出" to "おもいで",
        "心拍" to "しんぱく", "鼓動" to "こどう", "呼吸" to "こきゅう", "体温" to "たいおん",
        "魔法" to "まほう", "幻想" to "げんそう", "現実" to "げんじつ", "真実" to "しんじつ",
        "嘘つき" to "うそつき", "涙声" to "なみだごえ", "夜空" to "よぞら", "星空" to "ほしぞら",
        "青空" to "あおぞら", "夕暮れ" to "ゆうぐれ", "夕焼け" to "ゆうやけ", "朝日" to "あさひ",
        "朝焼け" to "あさやけ", "真夜中" to "まよなか", "夜明け" to "よあけ", "木漏れ日" to "こもれび",
        "雨音" to "あまおと", "足音" to "あしおと", "波音" to "なみおと", "歌声" to "うたごえ",
        "黒い" to "くろい", "白い" to "しろい", "青い" to "あおい", "赤い" to "あかい",
        "暗い" to "くらい", "明るい" to "あかるい", "遠い" to "とおい", "近い" to "ちかい",
        "深い" to "ふかい", "高い" to "たかい", "強い" to "つよい", "弱い" to "よわい",
        "長い" to "ながい", "短い" to "みじかい", "古い" to "ふるい", "新しい" to "あたらしい",
        "寂しい" to "さびしい", "悲しい" to "かなしい", "嬉しい" to "うれしい", "優しい" to "やさしい",
        "眩しい" to "まぶしい", "恋しい" to "こいしい", "愛しい" to "いとしい", "苦しい" to "くるしい",
        "切ない" to "せつない", "儚い" to "はかない", "痛い" to "いたい", "寒い" to "さむい",
        "熱い" to "あつい", "暖かい" to "あたたかい", "冷たい" to "つめたい", "甘い" to "あまい",
        "欠け" to "かけ", "唄う" to "うたう", "歌う" to "うたう", "笑う" to "わらう",
        "笑い" to "わらい", "泣く" to "なく", "泣い" to "ない", "歩く" to "あるく",
        "歩い" to "あるい", "走る" to "はしる", "走り" to "はしり", "飛ぶ" to "とぶ",
        "落ち" to "おち", "消え" to "きえ", "見え" to "みえ", "聞こえ" to "きこえ",
        "忘れ" to "わすれ", "覚え" to "おぼえ", "信じ" to "しんじ", "愛し" to "あいし",
        "守り" to "まもり", "探し" to "さがし", "見つけ" to "みつけ", "届け" to "とどけ",
        "響く" to "ひびく", "響い" to "ひびい", "光る" to "ひかる", "揺れる" to "ゆれる",
        "揺れ" to "ゆれ", "流れ" to "ながれ", "変わ" to "かわ", "終わ" to "おわ",
        "始ま" to "はじま", "戻" to "もど", "残" to "のこ", "眠" to "ねむ",
        "目覚め" to "めざめ", "触れ" to "ふれ", "離れ" to "はなれ", "繋" to "つな",
        "願" to "ねが", "祈" to "いの", "思" to "おも", "想" to "おも",
        "知" to "し", "待" to "ま", "会" to "あ", "逢" to "あ",
        "行" to "い", "来" to "く", "帰" to "かえ", "生" to "い",
        "死" to "し", "別れ" to "わかれ", "出会" to "であ", "答え" to "こたえ",
        "向こう" to "むこう", "続" to "つづ", "届" to "とど", "叫" to "さけ",
        "呼" to "よ", "抱" to "だ", "掴" to "つか", "握" to "にぎ",
        "咲" to "さ", "散" to "ち", "降" to "ふ", "照" to "て",
        "輝" to "かがや", "溶" to "と", "焦" to "こ", "燃" to "も",
        "描" to "えが", "綴" to "つづ", "刻" to "きざ", "越" to "こ",
        "超" to "こ", "渡" to "わた", "迷" to "まよ", "隠" to "かく",
        "閉" to "と", "開" to "ひら", "壊" to "こわ", "傷つ" to "きずつ",
        // High-frequency single Kanji nouns/pronouns
        "月" to "つき", "星" to "ほし", "空" to "そら", "雲" to "くも",
        "雨" to "あめ", "雪" to "ゆき", "風" to "かぜ", "波" to "なみ",
        "海" to "うみ", "川" to "かわ", "山" to "やま", "森" to "もり",
        "木" to "き", "花" to "はな", "桜" to "さくら", "光" to "ひかり",
        "影" to "かげ", "闇" to "やみ", "朝" to "あさ", "昼" to "ひる",
        "夕" to "ゆう", "夜" to "よる", "春" to "はる", "夏" to "なつ",
        "秋" to "あき", "冬" to "ふゆ", "心" to "こころ", "愛" to "あい",
        "恋" to "こい", "夢" to "ゆめ", "声" to "こえ", "音" to "おと",
        "歌" to "うた", "唄" to "うた", "色" to "いろ", "形" to "かたち",
        "道" to "みち", "街" to "まち", "町" to "まち", "窓" to "まど",
        "扉" to "とびら", "鍵" to "かぎ", "手" to "て", "指" to "ゆび",
        "瞳" to "ひとみ", "目" to "め", "耳" to "みみ", "胸" to "むね",
        "肩" to "かた", "翼" to "つばさ", "羽" to "はね", "鳥" to "とり",
        "猫" to "ねこ", "人" to "ひと", "君" to "きみ", "僕" to "ぼく",
        "私" to "わたし", "俺" to "おれ", "誰" to "だれ", "何" to "なに",
        "今" to "いま", "時" to "とき", "日" to "ひ", "年" to "とし",
        "秒" to "びょう", "丸" to "まる", "円" to "えん", "火" to "ひ",
        "炎" to "ほのお", "氷" to "こおり", "水" to "みず", "血" to "ち",
        "命" to "いのち", "魂" to "たましい", "傷" to "きず", "痛" to "いた",
        "嘘" to "うそ", "罪" to "つみ", "罰" to "ばつ", "神" to "かみ",
        "涙" to "なみだ", "虹" to "にじ", "雷" to "かみなり", "嵐" to "あらし",
        "霧" to "きり", "霞" to "かすみ", "雫" to "しずく", "泡" to "あわ",
        "砂" to "すな", "土" to "つち", "石" to "いし", "鏡" to "かがみ",
        "駅" to "えき", "橋" to "はし", "坂" to "さか", "壁" to "かべ",
        "床" to "ゆか", "祭" to "まつ", "恋" to "こい", "夏" to "なつ",
        "黒" to "くろ", "白" to "しろ", "青" to "あお", "赤" to "あか",
        "金" to "きん", "銀" to "ぎん", "紅" to "べに", "藍" to "あい",
        "蒼" to "あお", "碧" to "あお", "朱" to "あか", "紫" to "むらさき",
        "緑" to "みどり", "黄" to "き", "透明" to "とうめい", "無色" to "むしょく",
        "前" to "まえ", "後" to "あと", "上" to "うえ", "下" to "した",
        "中" to "なか", "外" to "そと", "右" to "みぎ", "左" to "ひだり",
        "奥" to "おく", "先" to "さき", "隣" to "となり", "側" to "そば",
        "傍" to "そば", "間" to "あいだ", "果" to "は", "端" to "はし",
        "一" to "いち", "二" to "に", "三" to "さん", "四" to "よん",
        "五" to "ご", "六" to "ろく", "七" to "なな", "八" to "はち",
        "九" to "きゅう", "十" to "じゅう", "百" to "ひゃく", "千" to "せん",
        "万" to "まん", "零" to "ぜろ",
    )
    private const val CORE_JP_MAX_LEN = 4

    private val HANGUL_INITIALS = arrayOf(
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h",
    )
    private val HANGUL_MEDIALS = arrayOf(
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo",
        "u", "wo", "we", "wi", "yu", "eu", "ui", "i",
    )
    private val HANGUL_FINALS = arrayOf(
        "", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "p", "l", "l", "p", "l",
        "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t",
    )
    // Liaison consonant sound when coda is followed immediately by silent ㅇ (lead index 11).
    private val HANGUL_LIAISON_FINALS = mapOf(
        1 to "g", 2 to "kk", 4 to "n", 7 to "d", 8 to "r",
        16 to "m", 17 to "b", 19 to "s", 20 to "ss",
        22 to "j", 23 to "ch", 24 to "k", 25 to "t", 26 to "p",
    )

    /** Detects whether [document] is genuinely Japanese by counting Kana across all sung lines. */
    internal fun isJapaneseDocument(document: LyricDocument): Boolean {
        var kana = 0
        for (line in document.lines) {
            for (ch in line.text) {
                if (isKana(ch)) {
                    kana++
                    if (kana >= 4) return true
                }
            }
        }
        return false
    }

    /** Non-destructively fills missing romanization on Korean or Japanese lyric lines. */
    fun enrichMissingRomanization(document: LyricDocument): LyricDocument {
        if (document.lines.isEmpty()) return document
        val isJapaneseSong = isJapaneseDocument(document)
        var changed = false
        val updated = document.lines.map { line ->
            if (!line.romanization.isNullOrBlank() || line.text.isBlank() || LrcParser.isLyricCreditLine(line.text)) {
                line
            } else {
                val generated = romanizeLine(line.text, line.rubySpans, allowJapaneseKanjiLexicon = isJapaneseSong)
                if (generated != null && !generated.equals(line.text, ignoreCase = true)) {
                    changed = true
                    line.copy(romanization = generated)
                } else {
                    line
                }
            }
        }
        return if (changed) document.copy(lines = updated) else document
    }

    /** Generates offline romanization for a single line when it is Korean Hangul or Japanese. */
    fun romanizeLine(
        text: String,
        rubySpans: List<LyricRubySpan> = emptyList(),
        allowJapaneseKanjiLexicon: Boolean = false,
    ): String? {
        if (text.isBlank()) return null
        var hangulCount = 0
        var kanaCount = 0
        var kanjiCount = 0
        for (ch in text) {
            val code = ch.code
            when {
                code in 0xAC00..0xD7A3 -> hangulCount++
                isKana(ch) -> kanaCount++
                isKanji(ch) -> kanjiCount++
            }
        }
        if (hangulCount >= 2) {
            return hangulToRevisedRomanization(text)
        }
        if (kanaCount >= 2 || rubySpans.isNotEmpty() || (allowJapaneseKanjiLexicon && (kanaCount >= 1 || kanjiCount >= 1))) {
            return japaneseToHepburnRomaji(text, rubySpans, allowKanjiLexicon = allowJapaneseKanjiLexicon)
        }
        return null
    }

    /** Converts Korean Hangul text to Revised Romanization of Korean with basic inter-syllable liaison. */
    fun hangulToRevisedRomanization(text: String): String? {
        var hangulCount = 0
        val out = StringBuilder(text.length * 3)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val code = ch.code
            if (code in 0xAC00..0xD7A3) {
                hangulCount++
                val s = code - 0xAC00
                val lead = s / 588
                val medial = (s % 588) / 28
                val tail = s % 28
                out.append(HANGUL_INITIALS[lead])
                out.append(HANGUL_MEDIALS[medial])
                if (tail != 0) {
                    val nextCode = text.getOrNull(i + 1)?.code ?: 0
                    val nextIsSilentIeung = nextCode in 0xAC00..0xD7A3 && ((nextCode - 0xAC00) / 588) == 11
                    val liaison = if (nextIsSilentIeung) HANGUL_LIAISON_FINALS[tail] else null
                    out.append(liaison ?: HANGUL_FINALS[tail])
                }
            } else {
                out.append(ch)
            }
            i++
        }
        if (hangulCount < 2) return null
        return out.toString().replace(MULTI_SPACE, " ").trim().takeIf(String::isNotBlank)
    }

    /**
     * Converts Japanese Kana (plus TTML Ruby spans and, for confirmed Japanese tracks, core +
     * optional external Kanji->Kana lexicon lookups) to Hepburn Romaji.
     * Refuses to emit messy partial output when unannotated Kanji remain unresolved.
     */
    fun japaneseToHepburnRomaji(
        text: String,
        rubySpans: List<LyricRubySpan> = emptyList(),
        allowKanjiLexicon: Boolean = false,
    ): String? {
        val afterRuby = expandRubyToReading(text, rubySpans)
        val expanded = if (allowKanjiLexicon) expandKanjiWithLexicon(afterRuby) else afterRuby
        var kanaCount = 0
        var unresolvedKanjiCount = 0
        for (ch in expanded) {
            when {
                isKana(ch) -> kanaCount++
                isKanji(ch) -> unresolvedKanjiCount++
            }
        }
        if (kanaCount < 2) return null
        if (unresolvedKanjiCount > 0 && (rubySpans.isEmpty() && unresolvedKanjiCount > 1 || unresolvedKanjiCount * 3 > kanaCount)) {
            return null
        }
        // Normalize Katakana to Hiragana for a unified lookup table.
        val hira = CharArray(expanded.length) { idx -> toHiragana(expanded[idx]) }
        val out = StringBuilder(expanded.length * 2)
        var i = 0
        while (i < hira.size) {
            val ch = hira[i]
            when {
                ch == 'っ' -> {
                    val nextSyl = peekKanaSyllable(hira, i + 1)
                    if (nextSyl != null) {
                        when {
                            nextSyl.startsWith("ch") -> out.append('t')
                            nextSyl[0] !in "aeiou" -> out.append(nextSyl[0])
                        }
                    }
                    i++
                }
                ch == 'ー' -> {
                    val lastVowel = lastEmittedVowel(out)
                    if (lastVowel != null) out.append(lastVowel)
                    i++
                }
                ch == 'ん' -> {
                    val nextSyl = peekKanaSyllable(hira, i + 1)
                    if (nextSyl != null && (nextSyl[0] in "aeiouy")) {
                        out.append("n'")
                    } else {
                        out.append('n')
                    }
                    i++
                }
                else -> {
                    val pair = if (i + 1 < hira.size) {
                        KANA_DIGRAPHS["${ch}${hira[i + 1]}"]
                    } else null
                    if (pair != null) {
                        out.append(pair)
                        i += 2
                    } else {
                        val single = KANA_SINGLE[ch]
                        if (single != null) {
                            out.append(single)
                        } else {
                            out.append(expanded[i])
                        }
                        i++
                    }
                }
            }
        }
        return out.toString().replace(MULTI_SPACE, " ").trim().takeIf(String::isNotBlank)
    }

    private fun expandKanjiWithLexicon(text: String): String {
        if (text.none(::isKanji)) return text
        val maxLen = maxOf(CORE_JP_MAX_LEN, JapaneseLexiconStore.maxExternalKeyLength())
        val sb = StringBuilder(text.length * 2)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (!isKanji(ch)) {
                sb.append(ch)
                i++
                continue
            }
            val limit = minOf(maxLen, text.length - i)
            var matchedLen = 0
            var matchedReading: String? = null
            for (len in limit downTo 1) {
                val sub = text.substring(i, i + len)
                val reading = JapaneseLexiconStore.lookupExternal(sub) ?: CORE_JP_KANJI[sub]
                if (reading != null) {
                    matchedLen = len
                    matchedReading = reading
                    break
                }
            }
            if (matchedReading != null) {
                if (sb.isNotEmpty() && !sb.last().isWhitespace() && isKana(sb.last())) {
                    sb.append(' ')
                }
                sb.append(matchedReading)
                val nextCh = text.getOrNull(i + matchedLen)
                if (nextCh != null) {
                    val afterNext = text.getOrNull(i + matchedLen + 1)
                    val isParticleBoundary = nextCh in "がのをとにへでも" && (
                        afterNext == null ||
                            afterNext.isWhitespace() ||
                            isKanji(afterNext) ||
                            isKatakana(afterNext) ||
                            !afterNext.isLetter()
                        )
                    if (isKanji(nextCh)) {
                        sb.append(' ')
                    } else if (isParticleBoundary) {
                        sb.append(' ').append(nextCh)
                        if (afterNext != null && !afterNext.isWhitespace()) {
                            sb.append(' ')
                        }
                        i += matchedLen + 1
                        continue
                    }
                }
                i += matchedLen
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun expandRubyToReading(text: String, rubySpans: List<LyricRubySpan>): String {
        if (rubySpans.isEmpty()) return text
        val valid = rubySpans
            .filter { it.startChar in 0 until text.length && it.endChar in (it.startChar + 1)..text.length && it.text.isNotBlank() }
            .sortedBy { it.startChar }
        if (valid.isEmpty()) return text
        val sb = StringBuilder(text.length + 16)
        var cursor = 0
        for (span in valid) {
            if (span.startChar < cursor) continue
            if (span.startChar > cursor) sb.append(text, cursor, span.startChar)
            if (sb.isNotEmpty() && !sb.last().isWhitespace() && isKana(span.text.first())) {
                val prev = sb.last()
                if (prev.isLetterOrDigit() && !isKana(prev)) sb.append(' ')
            }
            sb.append(span.text.trim())
            cursor = span.endChar
        }
        if (cursor < text.length) sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private fun peekKanaSyllable(hira: CharArray, index: Int): String? {
        if (index !in hira.indices) return null
        if (index + 1 < hira.size) {
            KANA_DIGRAPHS["${hira[index]}${hira[index + 1]}"]?.let { return it }
        }
        return KANA_SINGLE[hira[index]]
    }

    private fun lastEmittedVowel(sb: StringBuilder): Char? {
        for (idx in sb.lastIndex downTo 0) {
            val c = sb[idx]
            if (c in "aeiou") return c
            if (c.isWhitespace()) break
        }
        return null
    }

    private fun isKana(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3041..0x3096 || code in 0x30A1..0x30FA || ch == 'ー'
    }

    private fun isKatakana(ch: Char): Boolean = ch.code in 0x30A1..0x30FA || ch == 'ー'

    private fun isKanji(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || ch == '々'
    }

    private fun toHiragana(ch: Char): Char {
        val code = ch.code
        return when {
            code in 0x30A1..0x30F6 -> (code - 0x60).toChar()
            ch == 'ヴ' -> 'ゔ'
            else -> ch
        }
    }
}
