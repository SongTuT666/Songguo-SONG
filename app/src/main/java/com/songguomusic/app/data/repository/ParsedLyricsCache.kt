package com.songguomusic.app.data.repository

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.remote.PlatformLyricsPayload
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.lyrics.TtmlLyricsParser
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import com.songguomusic.app.lyrics.withEstimatedWordTimings
import com.songguomusic.app.util.ZhConv
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Source routing precedes this key; every input affecting the parsed document is retained. */
internal data class ParsedLyricsKey(
    val sourceKey: String,
    val payload: PlatformLyricsPayload,
    val simplify: Boolean,
    val preserveEmptyCues: Boolean,
    val includeWordTimings: Boolean,
    val preferNativeWordLines: Boolean = false,
    val neteaseLrcTimeline: Boolean = false,
    val estimateWordTimingsForTrackDurationMs: Long? = null,
)

/** Process-local, bounded CPU result reuse; it does not fetch lyrics or decide source eligibility. */
internal class ParsedLyricsCache(
    private val maxEntries: Int = 24,
    private val maxEstimatedBytes: Long = 3L * 1024 * 1024,
) {
    init { require(maxEntries > 0 && maxEstimatedBytes > 0) }
    private data class Entry(val document: LyricDocument, val estimatedBytes: Long)
    private val entries = LinkedHashMap<ParsedLyricsKey, Entry>(32, 0.75f, true)
    private val stripes = Array(16) { Mutex() }
    private var estimatedBytes = 0L

    fun peek(key: ParsedLyricsKey): LyricDocument? = cached(key)

    suspend fun getOrParse(key: ParsedLyricsKey, parse: suspend () -> LyricDocument?): LyricDocument? {
        currentCoroutineContext().ensureActive()
        // The first key hash can scan the raw lyric strings. Keep lookup as well as cold
        // parsing, defensive snapshots and size accounting off the caller/UI thread.
        return withContext(Dispatchers.Default) {
            currentCoroutineContext().ensureActive()
            cached(key)?.let { return@withContext it }
            stripes[(key.hashCode() and Int.MAX_VALUE) % stripes.size].withLock {
                currentCoroutineContext().ensureActive()
                cached(key)?.let { return@withLock it }
                val document = parse() ?: return@withLock null
                val context = currentCoroutineContext()
                context.ensureActive()
                val weight = estimatedRetainedBytes(key, document)
                context.ensureActive()
                if (weight > maxEstimatedBytes) return@withLock document
                val retained = immutableDocument(document)
                synchronized(entries) {
                    context.ensureActive()
                    entries.put(key, Entry(retained, weight))?.let { estimatedBytes -= it.estimatedBytes }
                    estimatedBytes += weight
                    val iterator = entries.entries.iterator()
                    while (entries.size > maxEntries || estimatedBytes > maxEstimatedBytes) {
                        val evicted = iterator.next()
                        estimatedBytes -= evicted.value.estimatedBytes
                        iterator.remove()
                    }
                }
                retained
            }
        }
    }

    private fun cached(key: ParsedLyricsKey): LyricDocument? = synchronized(entries) { entries[key]?.document }

    private fun immutableDocument(document: LyricDocument): LyricDocument = document.copy(
        lines = Collections.unmodifiableList(document.lines.map { line ->
            line.copy(words = Collections.unmodifiableList(ArrayList(line.words)))
        }),
        metadata = Collections.unmodifiableMap(LinkedHashMap(document.metadata)),
    )

    private fun estimatedRetainedBytes(key: ParsedLyricsKey, document: LyricDocument): Long {
        // Conservative structural accounting rather than a claim about exact Android heap size.
        fun text(value: String?): Long = if (value == null) 0 else 40L + value.length.toLong() * 2
        var size = 256L + text(key.sourceKey) + text(key.payload.originalLrc) +
            text(key.payload.translationLrc) + text(key.payload.wordTimedLyrics) + text(key.payload.romanizationLrc)
        for ((name, value) in document.metadata) size += 64 + text(name) + text(value)
        for (line in document.lines) {
            size += 160 + text(line.text) + text(line.translation) + text(line.romanization) + text(line.agent)
            for (word in line.words) size += 96 + text(word.text) + (word.singer?.let { 32L + text(it.agent) } ?: 0L)
        }
        return size
    }
}

/** The existing same-source LRC/word parser path, shared by cold cache fills and parser tests. */
internal fun parseLyricPayload(key: ParsedLyricsKey): LyricDocument? {
    val payload = key.payload
    if (TtmlLyricsParser.looksLikeXml(payload.originalLrc)) {
        return TtmlLyricsParser.parse(payload.originalLrc)?.displayLyrics(
            key.simplify, key.preserveEmptyCues, key.includeWordTimings, key.estimateWordTimingsForTrackDurationMs,
        )
    }
    val lrc = if (key.simplify) ZhConv.toSimple(payload.originalLrc) else payload.originalLrc
    val document = LrcParser.parse(
        lrc,
        payload.translationLrc?.let { if (key.simplify) ZhConv.toSimple(it) else it },
        preserveEmptyCues = key.preserveEmptyCues,
        applyDeclaredOffset = !key.neteaseLrcTimeline,
        romanizationLrc = payload.romanizationLrc,
    ) ?: return null
    if (!key.includeWordTimings) return document
    val rawWords = payload.wordTimedLyrics
    val format = payload.wordTimingFormat
    val withNative = if (rawWords != null && format != null) {
        val wordLines = WordTimedLyricsParser.parse(
            if (key.simplify) ZhConv.toSimple(rawWords) else rawWords,
            format,
            offsetMs = WordTimedLyricsParser.declaredOffsetMs(rawWords)
                ?: if (key.neteaseLrcTimeline) 0L else WordTimedLyricsParser.offsetMs(lrc),
        )
        when {
            key.neteaseLrcTimeline && format == LyricWordTimingFormat.YRC ->
                WordTimedLyricsParser.attachNeteaseWords(document, wordLines)
            key.preferNativeWordLines -> WordTimedLyricsParser.preferNativeRows(document, wordLines)
            else -> WordTimedLyricsParser.attach(document, wordLines)
        }
    } else {
        document
    }
    return key.estimateWordTimingsForTrackDurationMs?.let(withNative::withEstimatedWordTimings) ?: withNative
}

/** 插件与 TTML 都先解析原文，繁简转换仅作用于显示文本，原始 XML 属性、ID 与词下标不变。 */
internal fun LyricDocument.displayLyrics(
    simplify: Boolean,
    preserveEmptyCues: Boolean,
    includeWords: Boolean,
    durationMs: Long?,
): LyricDocument {
    val selected = copy(lines = lines.mapNotNull { line ->
        if (!preserveEmptyCues && line.text.isBlank()) return@mapNotNull null
        val converted = if (simplify) ZhConv.toSimple(line.text) else line.text
        val text = if (includeWords && line.words.isNotEmpty() && converted.length != line.text.length) line.text else converted
        line.copy(
            text = text,
            translation = if (simplify) line.translation?.let(ZhConv::toSimple) else line.translation,
            words = when {
                !includeWords -> emptyList()
                text == line.text -> line.words
                else -> line.words.map { word ->
                    word.copy(text = text.substring(word.startChar, word.endChar))
                }
            },
        )
    })
    return if (durationMs != null && includeWords && metadata["format"] != "ttml")
        selected.withEstimatedWordTimings(durationMs) else selected
}
