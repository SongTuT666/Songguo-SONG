package com.songguomusic.app.lyrics.alignment

import java.io.DataInputStream
import java.io.InputStream

internal class Syllable(val startChar: Int, val endChar: Int, val phones: IntArray)

/** Compact lookup in the separate, verified model bundle. Never guess a reading for a missing syllable. */
internal class MandarinG2p private constructor(
    private val inventory: Array<IntArray>,
    private val points: IntArray,
    private val single: ShortArray,
    private val phrases: Map<Int, List<Reading>>,
) {
    private class Reading(val codes: IntArray, val ids: IntArray)

    fun pronounce(text: String): List<Syllable>? {
        if (text.isEmpty() || text.length > 512) return null
        val result = ArrayList<Syllable>()
        var pos = 0
        while (pos < text.length) {
            val cp = text.codePointAt(pos)
            if (Character.isWhitespace(cp) || Character.getType(cp) in punctuationTypes ||
                cp == 0x3000 || cp == 0xa0
            ) {
                pos += Character.charCount(cp)
                continue
            }
            val reading = phrases[cp]?.firstOrNull { phrase ->
                var i = pos
                phrase.codes.all { code ->
                    val same = i < text.length && text.codePointAt(i) == code
                    i += Character.charCount(code)
                    same
                }
            }
            if (reading != null) {
                for (i in reading.codes.indices) {
                    val end = pos + Character.charCount(reading.codes[i])
                    result.add(Syllable(pos,end,inventory[reading.ids[i]]))
                    pos = end
                }
            } else {
                val hit = points.binarySearch(cp)
                if (hit < 0) return null
                val end = pos + Character.charCount(cp)
                result.add(Syllable(pos,end,inventory[single[hit].toInt()]))
                pos = end
            }
            // Combining marks, ZWJ and variation sequences cannot split a highlight.
            if (pos < text.length && (Character.getType(text.codePointAt(pos)) in marks ||
                    text.codePointAt(pos) == 0x200d)) return null
            if (result.size > 64) return null
        }
        return result.takeIf { it.isNotEmpty() }
    }

    companion object {
        private val punctuationTypes = intArrayOf(
            Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(), Character.OTHER_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        )
        private val marks = intArrayOf(Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),Character.ENCLOSING_MARK.toInt())

        /** Read only on a worker, after the whole archive and each component passed their digests. */
        fun read(stream: InputStream): MandarinG2p {
            val source = DataInputStream(stream.buffered())
            require(source.readInt() == 0x53475031)
            val n = source.readUnsignedShort().also { require(it in 1..1024) }
            val entries = source.readInt().also { require(it in 1..65000) }
            val inventory = Array(n) {
                val length = source.readUnsignedByte().also { require(it in 1..4) }
                IntArray(length) { source.readUnsignedByte().also { require(it in 1 until PHONE_CLASSES) } }
            }
            val points = IntArray(entries)
            val ids = ShortArray(entries)
            val phrases = HashMap<Int, MutableList<Reading>>()
            var count = 0
            fun code() = source.readInt().also { require(Character.isValidCodePoint(it) && it !in 0xd800..0xdfff) }
            fun phone() = source.readUnsignedShort().also { require(it < n) }
            repeat(entries) {
                val length = source.readUnsignedByte().also { require(it in 1..8) }
                if (length == 1) {
                    val value = code()
                    require(count == 0 || points[count-1] < value)
                    points[count] = value
                    ids[count++] = phone().toShort()
                } else {
                    require(it - count < 2048)
                    val chars = IntArray(length)
                    val sequence = IntArray(length)
                    for (i in chars.indices) {
                        chars[i] = code()
                        sequence[i] = phone()
                    }
                    val list = phrases.getOrPut(chars[0]) { ArrayList() }
                    require(list.size < 128 && list.none { prior -> prior.codes.contentEquals(chars) })
                    list.add(Reading(chars,sequence))
                }
            }
            require(count > 0 && source.read() == -1)
            phrases.values.forEach { it.sortByDescending { reading -> reading.codes.size } }
            return MandarinG2p(inventory,points.copyOf(count),ids.copyOf(count),phrases)
        }
    }
}
