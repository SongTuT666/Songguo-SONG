package com.songguomusic.app.util

import java.net.URLDecoder
import java.security.MessageDigest

private val HEX_LOWER = "0123456789abcdef".toCharArray()
private val HEX_UPPER = "0123456789ABCDEF".toCharArray()

private val threadMd5 = ThreadLocal.withInitial { MessageDigest.getInstance("MD5") }
private val threadSha256 = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

internal fun ByteArray.toHexLower(): String {
    val chars = CharArray(size * 2)
    for (index in indices) {
        val v = this[index].toInt() and 0xff
        chars[index * 2] = HEX_LOWER[v ushr 4]
        chars[index * 2 + 1] = HEX_LOWER[v and 0x0f]
    }
    return String(chars)
}

internal fun ByteArray.toHexUpper(): String {
    val chars = CharArray(size * 2)
    for (index in indices) {
        val v = this[index].toInt() and 0xff
        chars[index * 2] = HEX_UPPER[v ushr 4]
        chars[index * 2 + 1] = HEX_UPPER[v and 0x0f]
    }
    return String(chars)
}

internal fun md5Bytes(value: String): ByteArray =
    threadMd5.get()!!.digest(value.toByteArray(Charsets.UTF_8))

internal fun md5Hex(value: String): String = md5Bytes(value).toHexLower()

internal fun stableMd5LongId(value: String): Long {
    val bytes = md5Bytes(value)
    var result = 0L
    for (index in 0 until 7) result = (result shl 8) or (bytes[index].toLong() and 0xffL)
    return (result shl 4) or ((bytes[7].toLong() ushr 4) and 0x0fL)
}

internal fun stableSha256Id(value: String): Long {
    val bytes = threadSha256.get()!!.digest(value.toByteArray(Charsets.UTF_8))
    var result = 0L
    for (index in 0 until 8) result = (result shl 8) or (bytes[index].toLong() and 0xff)
    return result and Long.MAX_VALUE
}

internal fun parseUrlDecodedCookieMap(cookie: String): Map<String, String> = buildMap {
    cookie.split(';').forEach { segment ->
        val index = segment.indexOf('=')
        if (index <= 0) return@forEach
        val key = segment.substring(0, index).trim()
        val rawValue = segment.substring(index + 1).trim()
        val decoded = if ('%' in rawValue) {
            runCatching { URLDecoder.decode(rawValue.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawValue)
        } else {
            rawValue
        }
        put(key, decoded)
    }
}
