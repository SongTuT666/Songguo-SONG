package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricRubySpan
import com.songguomusic.app.data.model.LyricSinger
import com.songguomusic.app.data.model.LyricWord
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToLong
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/**
 * 本地和插件的音乐 TTML。按媒介绝对时钟解释 p / span，支持 Apple 与 AMLL
 * 两种副轨写法。所有正文、词和副行均来自同一个输入，不读取 XML 引用的外部资源。
 */
internal object TtmlLyricsParser {
    private const val MAX_CHARS = 1_048_576
    private const val MAX_ELEMENTS = 32_768
    private const val MAX_DEPTH = 32
    private val forbidden = Regex("""<!\s*(?:DOCTYPE|ENTITY)""", RegexOption.IGNORE_CASE)
    private val clock = Regex("""(?:(?:(\d{1,3}):)?(\d{1,3}):)?(\d{1,9}(?:\.\d{1,9})?)(ms|s)?""")

    private val whitespace = Regex("""\s+""")
    private val agentReference = Regex("""#?[\p{L}\p{M}\p{N}_.-]+""")

    /** Allow XML IDs and IDREF lists, never a URL or arbitrary markup in a cached role. */
    internal fun singerId(value: String?): String? {
        if (value == null || value.length !in 1..256) return null
        val ids = value.trim().split(whitespace)
        if (ids.any { !agentReference.matches(it) }) return null
        return ids.joinToString(" ") { it.removePrefix("#") }
    }

    internal fun looksLikeXml(raw: String): Boolean =
        raw.firstOrNull { it != '\uFEFF' && !it.isWhitespace() } == '<'

    internal fun timeMs(raw: String?): Long? {
        val match = raw?.trim()?.let(clock::matchEntire) ?: return null
        val (h, m, s, suffix) = match.destructured
        val seconds = s.toDouble()
        if (m.isNotEmpty() && (suffix.isNotEmpty() || seconds >= 60.0)) return null
        if (h.isNotEmpty() && m.toInt() >= 60) return null
        val ms = (h.toLongOrNull() ?: 0L) * 3_600_000 + (m.toLongOrNull() ?: 0L) * 60_000 +
            (seconds * if (suffix == "ms") 1 else 1000).roundToLong()
        return ms.takeIf { it <= 86_400_000L }
    }

    fun parse(raw: String): LyricDocument? {
        // SAX features vary by Android vendor. Reject DTD before parsing on every runtime,
        // even when the parser does not expose feature switches for external entities.
        if (raw.length !in 1..MAX_CHARS || forbidden.containsMatchIn(raw)) return null
        return try {
            val reader = Reader()
            val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
            parser.parse(InputSource(StringReader(raw.trimStart { it == '\uFEFF' || it.isWhitespace() }.trimEnd())), reader)
            val root = reader.root?.takeIf { it.tag == "tt" } ?: return null
            document(root)
        } catch (_: Exception) {
            null
        }
    }

    private class Node(val tag: String, attributes: Attributes) {
        val parts = ArrayList<Any>(2) // StringBuilder or child Node, in exact XML text order
        private val attrs = buildMap {
            for (i in 0 until attributes.length) {
                val name = attributes.getLocalName(i).ifEmpty { attributes.getQName(i).substringAfter(':') }
                put(name, attributes.getValue(i).trim())
            }
        }
        operator fun get(name: String) = attrs[name]?.takeIf(String::isNotEmpty)
        val singer = singerId(get("agent"))
        private val roles = get("role")?.split(whitespace)
        fun hasRole(role: String) = roles?.contains(role) == true
        val background = hasRole("x-bg")
        val translation = hasRole("x-translation")
        val pronunciation = hasRole("x-roman") || hasRole("x-transliteration")
        val rubyRole = get("ruby")
        val isRubyContainer = rubyRole == "container" || tag == "ruby"
        val isRubyBase = rubyRole == "base" || tag == "rb"
        val isRubyBaseContainer = rubyRole == "baseContainer" || tag == "rbc"
        val isRubyText = rubyRole == "text" || rubyRole == "textContainer" || tag == "rt" || tag == "rp" || tag == "rtc"
        val auxiliary = translation || pronunciation || isRubyText
        val begin get() = timeMs(get("begin"))
        fun end(start: Long) = timeMs(get("end")) ?: timeMs(get("dur"))?.plus(start)
        fun children() = parts.filterIsInstance<Node>()
    }

    private class Reader : DefaultHandler() {
        var root: Node? = null
        private var count = 0
        private val stack = ArrayDeque<Node>()

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("TTML 不允许引用外部实体")

        override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
            if (++count > MAX_ELEMENTS || stack.size >= MAX_DEPTH) throw SAXException("TTML 结构超限")
            val node = Node(localName.ifEmpty { qName.substringAfter(':') }, attributes)
            if (stack.isEmpty()) root = node else stack.last().parts.add(node)
            stack.addLast(node)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            val parts = stack.lastOrNull()?.parts ?: return
            val text = parts.lastOrNull() as? StringBuilder ?: StringBuilder().also { parts.add(it) }
            text.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String, qName: String) {
            stack.removeLast()
        }
    }

    private data class Annotation(val role: Node, val value: Node = role)

    private data class Track(val key: String, val background: Boolean, val pronunciation: Boolean)

    private fun document(root: Node): LyricDocument? {
        val singers = linkedSetOf<String>()
        val groups = mutableSetOf("v1000")
        val tracks = mutableMapOf<Track, String>()
        fun metadata(node: Node) {
            when (node.tag) {
                "agent" -> node["id"]?.let {
                    if (node["type"] == "group" || it in groups) groups.add(it) else singers.add(it)
                }
                "translation", "transliteration" -> {
                    if (node["type"] == "replacement") return
                    val pronunciation = node.tag == "transliteration"
                    val chinese = node["lang"]?.startsWith("zh", ignoreCase = true) == true
                    for (text in node.children().filter { it.tag == "text" }) {
                        val key = text["for"]?.removePrefix("#") ?: continue
                        fun store(lane: Node, background: Boolean) {
                            val track = Track(key, background, pronunciation)
                            if (track in tracks && !chinese) return
                            val value = content(lane, timed = false).text
                            if (value.isNotBlank()) tracks[track] = value
                        }
                        store(text, false)
                        text.children().firstOrNull(Node::background)?.let { store(it, true) }
                    }
                    return
                }
            }
            node.children().forEach(::metadata)
        }
        root.children().firstOrNull { it.tag == "head" }?.let(::metadata)
        val lines = mutableListOf<LyricLine>()
        fun register(agent: String?) {
            if (agent != null && ' ' !in agent && agent !in groups) singers.add(agent)
        }
        fun collect(node: Node, inheritedAgent: String?) {
            // A translation may itself contain a timed x-bg. It never starts a voice.
            if (node.auxiliary) return
            val agent = node.singer ?: inheritedAgent
            if (node.tag != "p") {
                node.children().forEach { collect(it, agent) }
                return
            }
            val key = node["key"] ?: node["id"]
            val backing = mutableListOf<Pair<Node, String?>>()
            val backingNotes = mutableListOf<Annotation>()
            fun add(lane: Node, background: Boolean, owner: String?) {
                val auxiliary = mutableListOf<Annotation>()
                // Stop at each annotation boundary. A formatting span between the
                // paragraph and an annotation can carry a different performer.
                fun visit(part: Node, inherited: String?) {
                    for (child in part.parts) {
                        if (child !is Node) continue
                        val voice = child.singer ?: inherited
                        when {
                            child.auxiliary && child.background && !background -> backingNotes.add(Annotation(child))
                            child.auxiliary -> {
                                auxiliary.add(Annotation(child))
                                if (!background && (child.translation || child.pronunciation)) {
                                    // An x-bg inside a translation annotates the backing lane.
                                    // Never recurse through the translation as sung content.
                                    child.children().singleOrNull(Node::background)?.let {
                                        backingNotes.add(Annotation(child, it))
                                    }
                                }
                            }
                            child.background && !background -> backing.add(child to voice)
                            !child.background -> visit(child, voice)
                        }
                    }
                }
                visit(lane, owner)
                if (background && backing.size == 1) auxiliary.addAll(backingNotes)
                val (text, words, solo, rubies) = content(lane, timed = true, parent = owner)
                if (text.isBlank()) return
                val start = lane.begin ?: words.minOfOrNull { it.timeMs } ?: node.begin ?: return
                val end = lane.end(start)?.takeIf { it > start } ?: words.maxOfOrNull { it.timeMs + it.durationMs }
                val singer = solo ?: owner
                if (!background) {
                    register(singer)
                    words.forEach { register(it.singer?.agent) }
                }
                fun track(pronunciation: Boolean): String? {
                    val inline = auxiliary.filter { if (pronunciation) it.role.pronunciation else it.role.translation }
                    val matching = inline.firstOrNull { it.role["lang"]?.startsWith("zh", true) == true }
                        ?: inline.firstOrNull()
                    matching?.let { content(it.value, timed = false).text }?.takeIf(String::isNotBlank)?.let { return it }
                    if (background && backing.size > 1) return null
                    return key?.let { tracks[Track(it, background, pronunciation)] }
                }
                lines += LyricLine(
                    timeMs = start, text = text, words = words,
                    durationMs = end?.minus(start)?.takeIf { it > 0L },
                    translation = track(false), romanization = track(true),
                    agent = singer, isBackground = background,
                    rubySpans = rubies,
                )
            }
            add(node, node.background, agent)
            backing.forEach { (lane, voice) -> add(lane, true, voice) }
        }
        val body = root.children().firstOrNull { it.tag == "body" } ?: return null
        collect(body, null)
        if (lines.isEmpty()) return null
        val second = singers.elementAtOrNull(1)
        val rows = lines.sortedBy(LyricLine::timeMs).map { line ->
            val words = if (second == null || line.words.none { it.singer != null }) line.words else {
                line.words.map { word ->
                    val part = word.singer
                    if (part != null && part.agent == second) word.copy(singer = part.copy(isDuet = true)) else word
                }
            }
            if (second == null || (words === line.words && line.agent != second)) line
            else line.copy(isDuet = line.agent == second, words = words)
        }
        return LyricDocument(rows, mapOf("format" to "ttml"))
    }

    private data class Content(
        val text: String,
        val words: List<LyricWord>,
        val solo: String?,
        val rubySpans: List<LyricRubySpan> = emptyList(),
    )

    private fun extractPlainText(node: Node): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            if (n.tag == "rp") return
            for (part in n.parts) when (part) {
                is StringBuilder -> sb.append(part)
                is Node -> walk(part)
            }
        }
        walk(node)
        return sb.toString().trim()
    }

    /** Construct ranges as the text is appended. Repeated words must never rely on indexOf. */
    private fun content(root: Node, timed: Boolean, parent: String? = null): Content {
        val value = StringBuilder()
        val cues = ArrayList<LyricWord>()
        val rubies = ArrayList<LyricRubySpan>()
        // Track actual text nodes. A timed span may contain a formatting span that
        // assigns the singer. A single cue shared by two people cannot be split.
        var fragments = 0
        var lastChange = 0
        var lastSinger: String? = null
        var sharedCue = false
        var pendingLatinBreak = false
        fun isLatinWordChar(ch: Char): Boolean =
            (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') ||
                (ch in '\u00C0'..'\u024F') || ch == '\'' || ch == '\u2019'
        fun isLatinTrailingJoiner(ch: Char): Boolean =
            isLatinWordChar(ch) || ch == ',' || ch == '.' || ch == '!' || ch == '?' || ch == ';' || ch == ':'
        fun firstVisibleChar(node: Node): Char? {
            for (part in node.parts) when (part) {
                is StringBuilder -> {
                    if ('\n' in part && part.isBlank()) continue
                    for (i in 0 until part.length) return part[i]
                }
                is Node -> {
                    if (part.background || part.auxiliary) continue
                    if (part.tag == "br") return '\n'
                    firstVisibleChar(part)?.let { return it }
                }
            }
            return null
        }
        fun append(node: Node, inherited: String?) {
            val singer = node.singer ?: inherited
            if (pendingLatinBreak) {
                val upcoming = firstVisibleChar(node)
                pendingLatinBreak = false
                if (upcoming != null && isLatinWordChar(upcoming) &&
                    value.isNotEmpty() && !value[value.lastIndex].isWhitespace()
                ) {
                    value.append(' ')
                }
            }
            val from = value.length
            val previous = cues.size
            val firstFragment = fragments
            if (node.isRubyContainer && node !== root) {
                val baseRanges = ArrayList<IntRange>(2)
                val rubyTexts = ArrayList<String>(2)
                for (part in node.parts) when (part) {
                    is StringBuilder -> {
                        if ('\n' in part && part.isBlank()) continue
                        val s = value.length
                        if (timed && part.isNotBlank()) {
                            if (lastSinger != singer) lastChange = fragments
                            lastSinger = singer
                            fragments++
                        }
                        value.append(part)
                        if (value.length > s) baseRanges += s until value.length
                    }
                    is Node -> when {
                        part.background -> Unit
                        part.isRubyBaseContainer -> {
                            for (b in part.children()) {
                                if (b.auxiliary || b.background) continue
                                val s = value.length
                                append(b, singer)
                                if (value.length > s) baseRanges += s until value.length
                            }
                        }
                        part.rubyRole == "textContainer" || part.tag == "rtc" -> {
                            for (t in part.children()) {
                                if (t.tag == "rp") continue
                                extractPlainText(t).takeIf(String::isNotBlank)?.let(rubyTexts::add)
                            }
                        }
                        part.rubyRole == "text" || part.tag == "rt" -> {
                            extractPlainText(part).takeIf(String::isNotBlank)?.let(rubyTexts::add)
                        }
                        part.tag == "rp" || part.auxiliary -> Unit
                        else -> {
                            val s = value.length
                            append(part, singer)
                            if (value.length > s) baseRanges += s until value.length
                        }
                    }
                }
                if (timed && rubyTexts.isNotEmpty() && value.length > from) {
                    if (baseRanges.size == rubyTexts.size) {
                        for (idx in baseRanges.indices) {
                            val r = baseRanges[idx]
                            if (r.first <= r.last) {
                                rubies += LyricRubySpan(r.first, r.last + 1, rubyTexts[idx])
                            }
                        }
                    } else {
                        rubies += LyricRubySpan(from, value.length, rubyTexts.joinToString(""))
                    }
                }
            } else {
                for (part in node.parts) when (part) {
                    is StringBuilder -> {
                        if ('\n' in part && part.isBlank()) {
                            // Preserve inter-word space across pretty-printed XML newlines for Latin scripts
                            // without inserting spaces into CJK formatted paragraphs.
                            if (value.isNotEmpty() && isLatinTrailingJoiner(value[value.lastIndex])) {
                                pendingLatinBreak = true
                            }
                            continue
                        }
                        if (pendingLatinBreak) {
                            pendingLatinBreak = false
                            if (part.isNotEmpty() && isLatinWordChar(part[0]) &&
                                value.isNotEmpty() && !value[value.lastIndex].isWhitespace()
                            ) {
                                value.append(' ')
                            }
                        }
                        if (timed && part.isNotBlank()) {
                            if (lastSinger != singer) lastChange = fragments
                            lastSinger = singer
                            fragments++
                        }
                        value.append(part)
                    }
                    is Node -> when {
                        part.background || part.auxiliary -> Unit
                        part.tag == "br" -> {
                            pendingLatinBreak = false
                            value.append('\n')
                        }
                        else -> append(part, singer)
                    }
                }
            }
            // A timed parent around timed children describes an interval, not an extra word.
            if (!timed || node === root || (node.tag != "span" && node.tag != "ruby") || cues.size != previous) return
            val start = node.begin ?: return
            val end = node.end(start)?.takeIf { it > start } ?: return
            val word = value.substring(from)
            if (word.isNotBlank()) {
                if (lastChange > firstFragment) sharedCue = true
                val part = lastSinger?.takeUnless { it == parent }?.let { LyricSinger(it) }
                cues += LyricWord(word, start, end - start, from, value.length, part)
            }
        }
        append(root, parent)
        val text = value.toString().trim()
        val solo = lastSinger.takeIf { lastChange == 0 }
        // Uniform overrides belong to the whole line. Never guess a change of role within one cue.
        if (sharedCue || (solo != null && solo != parent)) {
            for (i in cues.indices) if (cues[i].singer != null) cues[i] = cues[i].copy(singer = null)
        }
        if (value.length == text.length) return Content(text, cues, solo, rubies)
        val leading = value.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val remappedRubies = rubies.mapNotNull { span ->
            val from = (span.startChar - leading).coerceAtLeast(0)
            val to = (span.endChar - leading).coerceAtMost(text.length)
            if (to <= from) null else span.copy(startChar = from, endChar = to)
        }
        return Content(text, cues.mapNotNull { cue ->
            val from = (cue.startChar - leading).coerceAtLeast(0)
            val to = (cue.endChar - leading).coerceAtMost(text.length)
            if (to <= from) null else cue.copy(text = text.substring(from, to), startChar = from, endChar = to)
        }, solo, remappedRubies)
    }
}
